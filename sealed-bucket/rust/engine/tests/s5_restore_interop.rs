//! The restore over originals sealed by `gcb_core` exactly as a backup writes them, read through `ChunkBucket` (S4's
//! reader and chunks over a `MemBucket`): the bytes come back exactly, a changed chunk fails its file alone, a server that
//! ignores `Range` stops the queue, a dropped connection pauses it with the synced part kept, and a bucket of another code
//! is refused before anything is made on the phone. Kotlin RestoreEngineTest's cases, over the real reader.

mod common;

use common::s5::{entry, plain, Env, C, TARGET};
use gcb_engine::entry::CloudEntry;
use gcb_engine::error::{RestoreStatus};
use gcb_engine::restore::queue::RestoreWhy;
use gcb_engine::library::chunks::HEAD;
use gcb_engine::error::OpenWhy;
use gcb_engine::restore::bucket::{session_of, ChunkBucket};
use gcb_engine::restore::engine::{BucketReader, WindowError};
use gcb_engine::library::index::LibraryIndex;
use gcb_engine::library::rows::{LibraryRestoreList, Marks};
use gcb_engine::library::segments::SegmentCache;
use gcb_engine::ports::{NoLog, PhoneSide};
use gcb_engine::restore::engine::{ListError, RestoreEngine, RestoreStop, RestoreStops, Running};
use gcb_engine::restore::queue::{QueueData, QueuedItem, Step};
use gcb_engine::testkit::s5::Add;
use gcb_engine::testkit::{ManualClock, MemStore};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;
use gcb_engine::restore::job::{RestoreSession, RestoreState};
use gcb_engine::testkit::Fault;
use gcb_engine::testkit::s4::{self as kit, LibRig, TRIES};
use std::collections::HashMap;

const TAG: u64 = 16;

/// Where chunk `i` of an original starts in its object.
fn chunk_at(i: u64) -> u64 {
    HEAD + i * (C + TAG)
}

/// A restore whose bucket and ids are the session's over `rig`'s bucket; the phone, ledger, list and queue are `env`'s.
struct Interop {
    env: Env,
    rig: LibRig,
    session: RestoreSession,
}

impl Interop {
    fn new() -> Interop {
        Interop::over(LibRig::new())
    }

    fn over(rig: LibRig) -> Interop {
        let env = Env::new();
        let session = session_of(rig.reader(), env.list.clone());
        Interop { env, rig, session }
    }

    fn engine(&self) -> RestoreEngine {
        let mut e = self.env.engine();
        e.bucket = self.session.bucket.clone();
        e.id_of = self.session.id_of.clone();
        e
    }

    fn run(&self) -> RestoreState {
        self.engine().run()
    }

    fn again(&self) -> RestoreState {
        self.env.queue().continue_now().expect("saved");
        self.run()
    }

    /// `o/<id>` sealed from `bytes` as a backup writes it, and its entry in the list.
    fn put(&mut self, n: u32, bytes: Vec<u8>) -> CloudEntry {
        let id = self.rig.put_original(n, &bytes);
        let e = entry(&id, &format!("IMG_{n}.jpg"), "DCIM/Camera/", &bytes, 1_690_000_000_000 + i64::from(n), true);
        self.env.list.entries.lock().unwrap().insert(id.clone(), e.clone());
        self.env.plains.insert(id, bytes);
        e
    }

    fn starts_of(&self, e: &CloudEntry) -> Vec<u64> {
        let key = format!("o/{}", e.id);
        self.rig
            .bucket
            .requests()
            .iter()
            .filter(|s| s.key == key)
            .filter_map(|s| s.header("Range")?.strip_prefix("bytes=")?.split('-').next()?.parse().ok())
            .collect()
    }
}

fn failed(list: &[(RestoreWhy, u32)]) -> HashMap<RestoreWhy, u32> {
    list.iter().copied().collect()
}

#[test]
fn sealed_originals_come_back_byte_for_byte_with_one_ledger_row_under_the_sessions_own_ids() {
    let mut t = Interop::new();
    let es: Vec<CloudEntry> = [1, C - 1, C, 2 * C + 3].iter().enumerate().map(|(k, &size)| t.put(k as u32 + 1, plain(size, k as u32 + 1))).collect();
    let refs: Vec<&CloudEntry> = es.iter().collect();
    t.env.begin(&refs, false);
    let end = t.run();
    assert_eq!(end.status, RestoreStatus::Done);
    assert_eq!(end.restored, 4);
    assert!(end.failed.is_empty());
    assert!(t.env.shown_only(&refs), "every publish held the bytes a backup sealed");
    let keys = gcb_core::keys::CloudKeys::new(&t.rig.master);
    for e in &es {
        let row = t.env.phone.with(|p| p.copies_of(&t.env.plains[&e.id])).pop().expect("restored");
        assert_eq!((row.relative_path.as_str(), row.name.as_str()), (e.folder.as_str(), e.name.as_str()));
        let s = t.env.phone.with(|p| p.sources()).into_iter().find(|s| s.media_id == row.media_id).unwrap();
        let rows = t.env.rows_for(e);
        assert_eq!(rows.len(), 1, "one ledger row a file");
        assert_eq!((rows[0].key.as_str(), rows[0].size_bytes), (s.key.as_str(), s.size_bytes));
        // The session's ids are a backup's under the bucket's own key: the new file is already backed up.
        let want = gcb_core::to_hex(&keys.id(&s.key, s.size_bytes, s.modified_ms).unwrap());
        assert_eq!((t.session.id_of)(&s), want);
        let chunks = e.size.div_ceil(C).max(1);
        assert_eq!(t.starts_of(e), [0].into_iter().chain((0..chunks).map(chunk_at)).collect::<Vec<_>>(), "the head, then one read a window");
    }
    assert!(t.env.phone.with(|p| p.pending.is_empty()), "no hidden row is left");
    assert_eq!(t.env.ledger.rows_of(TARGET).len(), 4);
    assert_eq!(t.rig.writes(), 0, "a restore writes nothing to the bucket");
}

#[test]
fn a_changed_chunk_or_a_missing_object_fails_that_file_alone_and_leaves_nothing_behind() {
    let mut t = Interop::new();
    let ok = t.put(1, plain(2 * C + 10, 1));
    let tampered = t.put(2, plain(2 * C + 10, 2));
    let key = format!("o/{}", tampered.id);
    let mut sealed = t.rig.object(&key);
    sealed[(chunk_at(1) + 5) as usize] ^= 1;
    t.rig.put(&key, &sealed);
    let gone = t.put(3, plain(400, 3));
    t.rig.remove(&format!("o/{}", gone.id));
    t.env.begin(&[&ok, &tampered, &gone], false);
    let end = t.run();
    assert_eq!(end.status, RestoreStatus::Done);
    assert_eq!(end.restored, 1);
    assert_eq!(end.failed, failed(&[(RestoreWhy::Damaged, 1), (RestoreWhy::Missing, 1)]));
    assert_eq!(end.failed_ids, vec![tampered.id.clone(), gone.id.clone()]);
    assert!(t.env.shown_only(&[&ok]), "only the good file was ever shown");
    assert_eq!(t.env.phone.with(|p| p.publishes.len()), 1);
    assert!(t.env.phone.with(|p| p.pending.is_empty()), "the changed file's hidden row went");
    assert_eq!(t.env.ledger.rows_of(TARGET).len(), 1);
}

#[test]
fn a_server_that_ignores_range_stops_the_queue_as_bad_answers_and_it_goes_on_once_the_answers_are_right() {
    let mut t = Interop::new();
    let a = t.put(1, plain(C + 7, 1));
    t.env.begin(&[&a], false);
    t.rig.bucket.quirks(|q| q.ignores_range = true);
    let end = t.run();
    assert_eq!(end.status, RestoreStatus::BadAnswers);
    assert!(end.failed.is_empty(), "not the file's fault");
    assert!(t.env.phone.with(|p| p.publishes.is_empty()));
    t.rig.bucket.quirks(|q| q.ignores_range = false);
    assert_eq!(t.again().status, RestoreStatus::Done);
    assert!(t.env.shown_only(&[&a]));
}

#[test]
fn a_connection_dropped_mid_file_pauses_with_the_synced_part_kept_and_it_is_not_fetched_again() {
    let mut t = Interop::new();
    let a = t.put(1, plain(3 * C, 1));
    t.env.begin(&[&a], false);
    let (key, second) = (format!("o/{}", a.id), format!("bytes={}-", chunk_at(1)));
    // Every try of the client (S1's, as a session makes it) meets the dropped connection.
    t.rig.bucket.inject(TRIES, Fault::Drop, move |s| s.key == key && s.header("Range").is_some_and(|r| r.starts_with(&second)));
    let paused = t.run();
    assert_eq!(paused.status, RestoreStatus::PausedNetwork);
    assert!(paused.failed.is_empty());
    assert_eq!(t.env.phone.with(|p| p.pending.values().next().unwrap().synced) as u64, C, "chunk 0 is kept, synced");
    let end = t.again();
    assert_eq!(end.status, RestoreStatus::Done);
    assert_eq!(t.starts_of(&a).iter().filter(|f| **f == chunk_at(0)).count(), 1, "chunk 0 was not fetched again");
    assert!(t.env.shown_only(&[&a]));
    assert_eq!(t.env.ledger.rows_of(TARGET).len(), 1);
}

#[test]
fn a_phone_that_fills_inside_a_window_stops_with_no_room_and_the_rest_of_that_window_is_not_written() {
    let mut t = Interop::new();
    t.env.window = 3;
    let a = t.put(1, plain(3 * C, 1));
    t.env.begin(&[&a], false);
    t.env.phone.with(|p| p.full_at = Some(C + 1));
    let full = t.run();
    assert_eq!(full.status, RestoreStatus::NoRoom, "the phone's own failure, not the bucket's");
    assert!(full.failed.is_empty(), "not failed");
    assert_eq!(t.starts_of(&a), vec![0, chunk_at(0)], "the head and one window of three");
    let writes = t.env.phone.with(|p| p.events.iter().filter(|e| *e == "write").count());
    assert!(writes <= 2, "no chunk after the one the phone refused: {writes} writes");
    // A sync comes only between windows: the hidden row stays, with nothing synced to keep.
    assert_eq!(t.env.phone.with(|p| p.pending.values().next().unwrap().synced), 0);
    t.env.phone.with(|p| p.full_at = None);
    assert_eq!(t.again().status, RestoreStatus::Done);
    assert!(t.env.shown_only(&[&a]));
}

#[test]
fn a_bucket_made_under_another_code_is_refused_before_anything_is_made_on_the_phone() {
    let mut rig = LibRig::new();
    rig.code[0] ^= 1;
    let mut t = Interop::over(rig);
    let a = t.put(1, plain(500, 1));
    t.env.begin(&[&a], false);
    let end = t.run();
    assert_eq!(end.status, RestoreStatus::Refused);
    assert!(end.refused.is_some(), "with its words");
    assert!(t.env.phone.with(|p| p.events.is_empty()), "no hidden row, no write");
    assert!(t.starts_of(&a).is_empty(), "no object was read");
}

/// The user's Stop, once pressed.
struct Pressed(Arc<AtomicBool>);

impl RestoreStops for Pressed {
    fn stop(&self) -> Option<RestoreStop> {
        self.0.load(Ordering::SeqCst).then_some(RestoreStop::User)
    }
}

#[test]
fn a_session_closed_or_a_list_that_fails_during_a_look_up_ends_the_run_saved_never_going() {
    let mut t = Interop::new();
    let a = t.put(1, plain(500, 1));
    t.env.phone.add(Add::new("other.jpg", &plain(300, 2)));
    t.env.begin(&[&a], false);
    // The user's Stop closes the worker's session while the restore works out the ids of the library's files.
    let own = t.rig.reader();
    let session = session_of(own.clone(), t.env.list.clone());
    let pressed = Arc::new(AtomicBool::new(false));
    let (p, ids) = (pressed.clone(), session.id_of.clone());
    let mut closing = t.env.engine();
    closing.bucket = session.bucket.clone();
    closing.id_of = Arc::new(move |s| {
        p.store(true, Ordering::SeqCst);
        own.close();
        ids(s)
    });
    closing.stop = Arc::new(Pressed(pressed));
    assert_eq!(closing.run().status, RestoreStatus::Stopped);
    assert_eq!(t.env.queue().load().unwrap().status, RestoreStatus::Stopped, "saved, never going");
    assert!(t.env.running.try_enter(), "and it let go");
    t.env.running.exit();
    t.env.queue().continue_now().unwrap();
    *t.env.list.fails.lock().unwrap() = Some(ListError::NotWhole);
    assert_eq!(t.engine().run().status, RestoreStatus::PausedSystem);
    assert_eq!(t.env.queue().load().unwrap().status, RestoreStatus::PausedSystem);
    assert!(t.env.phone.with(|p| p.events.is_empty()), "nothing was made on the phone");
}

#[test]
fn the_saved_list_cleared_while_a_restore_runs_pauses_it_and_keeps_the_hidden_row_never_missing() {
    let mut t = Interop::new();
    let a = t.put(1, plain(500, 1));
    let b = t.put(2, plain(2 * C, 2));
    // The bucket's own list: a segment for each.
    for (n, e) in [(1u32, &a), (2, &b)] {
        let mut x = kit::entry(n);
        x.id = e.id.clone();
        x.name = e.name.clone();
        x.folder = e.folder.clone();
        x.size = e.size;
        x.taken_ms = e.taken_ms;
        x.sha256 = e.sha256.clone();
        t.rig.put_segment(&kit::name(n), &kit::plain(n, &[x], &[], &[]));
    }
    let reader = t.rig.reader();
    let saved = Arc::new(MemStore::new());
    let list = || {
        let cache = Arc::new(SegmentCache::new(saved.clone(), &reader.stamp, Arc::new(NoLog)));
        let index = LibraryIndex::new(reader.clone(), cache, Marks::None, Arc::new(ManualClock::new(1)), Arc::new(NoLog));
        Arc::new(LibraryRestoreList::new(index, false))
    };
    // b is part way: its hidden row is made, nothing synced yet.
    let uri = t.env.phone.create(b.clone()).unwrap();
    t.env.begin(&[&a, &b], false);
    let q = t.env.queue();
    let d = q.load().unwrap();
    let items = vec![d.items[0].clone(), QueuedItem { step: Step::Writing, uri: Some(uri.clone()), done: 0, ..d.items[1].clone() }];
    q.save(&QueueData { items, ..d }).unwrap();
    // "Clear saved copies" on the library screen while a is shown: the list this run read is gone from the disk.
    let s = saved.clone();
    t.env.phone.with(|p| {
        p.on_event = Some(Box::new(move |what| {
            if what == "publish" {
                SegmentCache::forget(&*s);
            }
            false
        }))
    });
    let mut paused = t.engine();
    paused.list = list();
    let end = paused.run();
    assert!(end.status != RestoreStatus::Done && end.status != RestoreStatus::Going, "paused, not done: {:?}", end.status);
    assert!(end.failed.is_empty(), "b is not failed, never Missing");
    assert_eq!(end.restored, 1);
    assert_eq!(t.env.phone.with(|p| p.pending.keys().cloned().collect::<Vec<_>>()), vec![uri], "b's hidden row is kept");
    // Continue: the next run reads the list again and b is restored into the same row.
    t.env.phone.with(|p| p.on_event = None);
    t.env.queue().continue_now().unwrap();
    let mut again = t.engine();
    again.list = list();
    let end = again.run();
    assert_eq!((end.status, end.restored), (RestoreStatus::Done, 2));
    assert_eq!(t.env.phone.with(|p| p.copies_of(&t.env.plains[&b.id])).len(), 1);
    assert!(t.env.shown_only(&[&a, &b]));
}

#[test]
fn only_the_file_in_hand_keeps_its_head_so_a_long_run_holds_one_never_all() {
    let mut t = Interop::new();
    let a = t.put(1, plain(500, 1));
    let b = t.put(2, plain(500, 2));
    let bucket = ChunkBucket::new(t.rig.reader());
    let oa = bucket.head(&a.id, a.size).unwrap();
    let ob = bucket.head(&b.id, b.size).unwrap();
    let mut got = Vec::new();
    bucket.window(&ob, 0, 1, &mut |_, p| Ok(got.extend_from_slice(p))).unwrap();
    assert_eq!(got, t.env.plains[&b.id]);
    // a's head went when b's came (review B R8): a window of a now asks for its head first, as the engine does per file.
    let gone = bucket.window(&oa, 0, 1, &mut |_, _| Ok(()));
    assert!(matches!(gone, Err(WindowError::Bucket(ref f)) if f.why == OpenWhy::Damaged), "{gone:?}");
    let oa = bucket.head(&a.id, a.size).unwrap();
    got.clear();
    bucket.window(&oa, 0, 1, &mut |_, p| Ok(got.extend_from_slice(p))).unwrap();
    assert_eq!(got, t.env.plains[&a.id]);
}
