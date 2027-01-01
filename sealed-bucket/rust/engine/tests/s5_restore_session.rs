//! The session's one look at the phone (Kotlin PhoneCopiesTest, SessionPhone half, and its PhoneCopies cases): read
//! once, ids made once, an aged look answers at once while one read again replaces it, a failed look is not asked again
//! for twenty seconds, and the copies' tiers are LocalMatch's cheap ones on random libraries.

mod common;

use common::s5::{id_of, plain};
use gcb_engine::entry::Fingerprint;
use gcb_engine::ports::{BackupRecord, BackupSource, NoLog, PhoneRow, PhoneSide, PortError, View};
use gcb_engine::restore::local_match::{Background, IdOf, LocalMatch, PhoneCopies, SessionPhone, FRESH_MS};
use gcb_engine::testkit::s5::{Add, FakePhone};
use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};

/// The fake phone with its library reads counted, and a switch that makes a read panic (anything a thread can throw).
struct Counting {
    phone: Arc<FakePhone>,
    reads: AtomicUsize,
    panics: AtomicBool,
}

impl PhoneSide for Counting {
    fn sees_everything(&self) -> bool {
        self.phone.sees_everything()
    }
    fn reads_originals(&self) -> bool {
        self.phone.reads_originals()
    }
    fn library(&self) -> Result<Vec<BackupSource>, PortError> {
        assert!(!self.panics.load(Ordering::SeqCst), "the library read broke");
        self.reads.fetch_add(1, Ordering::SeqCst);
        self.phone.library()
    }
    fn same_size(&self, size_bytes: u64) -> Result<Vec<PhoneRow>, PortError> {
        self.phone.same_size(size_bytes)
    }
    fn row(&self, row: PhoneRow) -> Result<Option<PhoneRow>, PortError> {
        self.phone.row(row)
    }
    fn hash(&self, row: PhoneRow, view: View) -> Result<Fingerprint, PortError> {
        self.phone.hash(row, view)
    }
}

/// Reads again only when the test runs them.
#[derive(Default)]
struct Later(Mutex<Vec<Box<dyn FnOnce() + Send>>>);

impl Later {
    fn background(self: &Arc<Self>) -> Background {
        let me = self.clone();
        Arc::new(move |work| me.0.lock().unwrap().push(work))
    }

    fn waiting(&self) -> usize {
        self.0.lock().unwrap().len()
    }

    fn run_all(&self) {
        let now: Vec<_> = std::mem::take(&mut *self.0.lock().unwrap());
        for w in now {
            w();
        }
    }
}

struct World {
    phone: Arc<FakePhone>,
    counting: Arc<Counting>,
    records: Arc<Mutex<HashMap<String, BackupRecord>>>,
    clock: Arc<AtomicI64>,
    ids: Arc<AtomicUsize>,
    later: Arc<Later>,
}

impl World {
    fn new() -> World {
        let phone = Arc::new(FakePhone::new());
        let counting = Arc::new(Counting { phone: phone.clone(), reads: AtomicUsize::new(0), panics: AtomicBool::new(false) });
        World { phone, counting, records: Arc::default(), clock: Arc::new(AtomicI64::new(1_000)), ids: Arc::default(), later: Arc::default() }
    }

    fn session(&self) -> Arc<SessionPhone> {
        let records = self.records.clone();
        let clock = self.clock.clone();
        let ids = self.ids.clone();
        let base = id_of();
        let counted: IdOf = Arc::new(move |s: &BackupSource| {
            ids.fetch_add(1, Ordering::SeqCst);
            base(s)
        });
        SessionPhone::new(self.counting.clone(), Arc::new(move || records.lock().unwrap().clone()), counted, Arc::new(move || clock.load(Ordering::SeqCst)), self.later.background(), Arc::new(NoLog))
    }

    fn source_of(&self, media_id: i64) -> BackupSource {
        self.phone.with(|p| p.sources()).into_iter().find(|s| s.media_id == media_id).unwrap()
    }

    fn tick(&self, ms: i64) {
        self.clock.fetch_add(ms, Ordering::SeqCst);
    }

    /// A file a restore put on the phone with today's modified time, and the ledger row naming `object_id`.
    fn restore(&self, name: &str, n: u32, object_id: &str) -> PhoneRow {
        let row = self.phone.add(Add { modified_ms: 1_800_000_000_000 + i64::from(n) * 1000, ..Add::new(name, &plain(100, n)) });
        let s = self.source_of(row.media_id);
        self.records.lock().unwrap().insert(s.key.clone(), BackupRecord { key: s.key.clone(), size_bytes: s.size_bytes, modified_ms: s.modified_ms, dest_path: format!("o/{object_id}"), at_ms: 1, sha256: None, copy_tag: None });
        row
    }
}

fn hex(n: u64) -> String {
    format!("{n:064x}")
}

fn cheap(session: &Arc<SessionPhone>, id: &str) -> bool {
    session.matcher().expect("a look").lock().unwrap().is_here_cheaply(id)
}

#[test]
fn a_session_looks_at_the_library_once_and_makes_each_id_once_for_its_copies_and_its_marks() {
    let w = World::new();
    let rows: Vec<PhoneRow> = (1..=5).map(|n| w.phone.add(Add::new(&format!("IMG_{n}.jpg"), &plain(100, 10 + n)))).collect();
    let session = w.session();
    let s = w.source_of(rows[2].media_id);
    let id = (id_of())(&s);
    assert_eq!(session.uri_of(&id), Some(s.uri));
    assert!(cheap(&session, &id));
    assert_eq!(w.counting.reads.load(Ordering::SeqCst), 1, "one read of the library a look");
    assert_eq!(w.ids.load(Ordering::SeqCst), 5, "one id a file");
}

#[test]
fn an_aged_look_still_answers_at_once_while_one_read_again_replaces_it() {
    let w = World::new();
    let kept = w.phone.add(Add::new("IMG_1.jpg", &plain(100, 31)));
    let ks = w.source_of(kept.media_id);
    let kept_id = (id_of())(&ks);
    let session = w.session();
    let object_id = hex(77);
    assert_eq!(session.uri_of(&object_id), None);
    assert!(!cheap(&session, &object_id));
    let restored = w.restore("IMG_2.jpg", 32, &object_id);
    w.tick(FRESH_MS - 1);
    assert_eq!(session.uri_of(&object_id), None, "the look is not 20 s old yet");
    assert_eq!(w.later.waiting(), 0);
    w.tick(1);
    // Due: the question answers from the look in use, at once, and one read again is started elsewhere.
    assert_eq!(session.uri_of(&object_id), None);
    assert_eq!(session.uri_of(&kept_id), Some(ks.uri));
    assert_eq!(w.later.waiting(), 1, "one read again");
    // The marks never wait for a read they did not start: the look in use answers.
    assert!(!cheap(&session, &object_id));
    // A read again that takes longer than another 20 s is still the one.
    w.tick(FRESH_MS);
    assert_eq!(session.uri_of(&object_id), None);
    assert_eq!(w.later.waiting(), 1);
    assert_eq!(w.counting.reads.load(Ordering::SeqCst), 1, "nothing read on the questions' threads");
    w.later.run_all();
    assert_eq!(session.uri_of(&object_id), Some(w.source_of(restored.media_id).uri));
    assert!(cheap(&session, &object_id));
    assert_eq!(w.counting.reads.load(Ordering::SeqCst), 2);
    assert_eq!(w.ids.load(Ordering::SeqCst), 2, "each file's id is made once across the looks");
}

#[test]
fn the_marks_read_a_due_look_again_themselves_and_the_copies_share_it() {
    let w = World::new();
    w.phone.add(Add::new("IMG_1.jpg", &plain(100, 41)));
    let session = w.session();
    let object_id = hex(78);
    assert!(!cheap(&session, &object_id));
    let restored = w.restore("IMG_2.jpg", 42, &object_id);
    w.tick(FRESH_MS);
    assert!(cheap(&session, &object_id), "the phone as it is now");
    assert_eq!(w.later.waiting(), 0, "on the marks' own thread");
    assert_eq!(session.uri_of(&object_id), Some(w.source_of(restored.media_id).uri));
    assert_eq!(w.later.waiting(), 0);
}

#[test]
fn a_read_again_that_fails_keeps_the_look_in_use_and_is_tried_once_due_again() {
    let w = World::new();
    let kept = w.phone.add(Add::new("IMG_1.jpg", &plain(100, 51)));
    let ks = w.source_of(kept.media_id);
    let kept_id = (id_of())(&ks);
    let session = w.session();
    assert_eq!(session.uri_of(&kept_id), Some(ks.uri.clone()));
    w.phone.with(|p| p.library_fails = true);
    w.tick(FRESH_MS);
    session.uri_of(&kept_id);
    w.later.run_all();
    assert_eq!(session.uri_of(&kept_id), Some(ks.uri.clone()), "the look in use stays");
    assert_eq!(w.later.waiting(), 0, "not tried again before it is due again");
    // The marks' own read again fails the same way: the look in use answers, never none.
    w.tick(FRESH_MS);
    assert!(cheap(&session, &kept_id));
    let object_id = hex(79);
    w.phone.with(|p| p.library_fails = false);
    let restored = w.restore("IMG_2.jpg", 52, &object_id);
    w.tick(FRESH_MS);
    assert_eq!(session.uri_of(&object_id), None);
    assert_eq!(w.later.waiting(), 1, "tried again once due");
    w.later.run_all();
    assert_eq!(session.uri_of(&object_id), Some(w.source_of(restored.media_id).uri));
}

#[test]
fn a_read_again_that_breaks_its_thread_leaves_the_session_able_to_read_again() {
    let w = World::new();
    let kept = w.phone.add(Add::new("IMG_1.jpg", &plain(100, 61)));
    let ks = w.source_of(kept.media_id);
    let kept_id = (id_of())(&ks);
    let session = w.session();
    assert!(session.uri_of(&kept_id).is_some());
    w.counting.panics.store(true, Ordering::SeqCst);
    w.tick(FRESH_MS);
    session.uri_of(&kept_id);
    let work: Vec<_> = std::mem::take(&mut *w.later.0.lock().unwrap());
    for job in work {
        assert!(std::panic::catch_unwind(std::panic::AssertUnwindSafe(job)).is_err());
    }
    w.counting.panics.store(false, Ordering::SeqCst);
    assert_eq!(session.uri_of(&kept_id), Some(ks.uri), "the look in use stays");
    w.tick(FRESH_MS);
    session.uri_of(&kept_id);
    assert_eq!(w.later.waiting(), 1, "the claim was let go, so a read again starts once due");
}

#[test]
fn a_first_look_that_failed_is_not_asked_again_for_twenty_seconds() {
    let w = World::new();
    let row = w.phone.add(Add::new("IMG_7.jpg", &plain(100, 17)));
    let s = w.source_of(row.media_id);
    let id = (id_of())(&s);
    w.phone.with(|p| p.library_fails = true);
    let session = w.session();
    // Every tile of the visit asks: one read of the library, and the rest answer at once (not known).
    for _ in 0..5 {
        assert_eq!(session.uri_of(&id), None);
    }
    assert!(session.matcher().is_none());
    assert_eq!(w.counting.reads.load(Ordering::SeqCst), 1);
    w.phone.with(|p| p.library_fails = false);
    w.tick(FRESH_MS - 1);
    assert_eq!(session.uri_of(&id), None);
    assert_eq!(w.counting.reads.load(Ordering::SeqCst), 1);
    w.tick(1);
    assert_eq!(session.uri_of(&id), Some(s.uri));
    assert_eq!(w.counting.reads.load(Ordering::SeqCst), 2);
}

#[test]
fn a_file_that_went_or_changed_or_went_to_trash_since_the_library_was_read_is_not_the_object() {
    let w = World::new();
    let row = w.phone.add(Add::new("IMG_3.jpg", &plain(100, 4)));
    let s = w.source_of(row.media_id);
    let id = (id_of())(&s);
    let c = PhoneCopies::new(w.phone.clone(), Arc::new(HashMap::new), id_of());
    assert_eq!(c.uri_of(&id), Some(s.uri.clone()));
    // The library was read once; each look reads the row again.
    let set = |r: PhoneRow| w.phone.with(|p| p.items.get_mut(&row.media_id).unwrap().row = r);
    set(PhoneRow { modified_ms: row.modified_ms + 1000, ..row.clone() });
    assert_eq!(c.uri_of(&id), None, "its time changed");
    set(PhoneRow { size_bytes: row.size_bytes + 1, ..row.clone() });
    assert_eq!(c.uri_of(&id), None, "its size changed");
    set(PhoneRow { trashed: true, ..row.clone() });
    assert_eq!(c.uri_of(&id), None, "in Trash");
    set(row.clone());
    assert_eq!(c.uri_of(&id), Some(s.uri), "back as it was");
    w.phone.with(|p| p.items.remove(&row.media_id));
    assert_eq!(c.uri_of(&id), None, "gone");
}

#[test]
fn the_tiers_are_local_matchs_cheap_ones_on_random_libraries_and_ledgers() {
    let id_of = id_of();
    for round in 0..200u32 {
        let mut x = round.wrapping_mul(2_654_435_761) | 1;
        let mut rnd = |n: u32| {
            x ^= x << 13;
            x ^= x >> 17;
            x ^= x << 5;
            x % n
        };
        let p = Arc::new(FakePhone::new());
        let n = 1 + rnd(12);
        for i in 0..n {
            let name = if rnd(4) == 0 { "IMG_dup.jpg".to_owned() } else { format!("IMG_{i}.jpg") };
            let folder = if rnd(2) == 0 { "DCIM/Camera/" } else { "Pictures/" };
            p.add(Add { folder: folder.into(), modified_ms: 1_700_000_000_000 + i64::from(rnd(3)) * 1000, ..Add::new(&name, &plain(u64::from(10 + rnd(3)), round * 100 + i)) });
        }
        let mut records = HashMap::new();
        let mut ids = HashSet::new();
        for s in p.with(|s| s.sources()) {
            ids.insert(id_of(&s));
            let row = |size: u64, to: String| BackupRecord { key: s.key.clone(), size_bytes: size, modified_ms: s.modified_ms, dest_path: format!("o/{to}"), at_ms: 1, sha256: None, copy_tag: None };
            match rnd(4) {
                // A row as the file is now, of its own object or of another one (a restored file).
                0 => records.insert(s.key.clone(), row(s.size_bytes, id_of(&s))),
                1 => records.insert(s.key.clone(), row(s.size_bytes, hex(u64::from(round * 1000 + rnd(5))))),
                // A row of the file as it was before an edit.
                2 => records.insert(s.key.clone(), row(s.size_bytes + 1, hex(u64::from(round * 1000 + 10 + rnd(5))))),
                _ => None,
            };
        }
        ids.extend(records.values().map(|r| r.dest_path.trim_start_matches("o/").to_owned()));
        ids.extend((0..3).map(|_| hex(u64::from(rnd(u32::MAX)) + 1)));
        let mut m = LocalMatch::new(p.clone(), records.clone(), id_of.clone());
        let r2 = records.clone();
        let c = PhoneCopies::new(p.clone(), Arc::new(move || r2.clone()), id_of.clone());
        for id in &ids {
            assert_eq!(m.is_here_cheaply(id), c.source_of(id).is_some(), "round {round}, {id}");
        }
    }
}
