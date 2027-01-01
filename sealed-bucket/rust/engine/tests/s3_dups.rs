//! Kotlin DuplicatesTest: skipping files the bucket holds already (docs/DEDUP.md, docs/CLOUD_BACKUP.md 13.14), with the real
//! engine, target and client over `MemBucket` and the bucket's index as the content list. A twin is a file with exactly
//! another's bytes under another folder, name and time, so its id is another and only its hash finds the copy. The two
//! photo-location cases are not here: blanking a location is the platform reader's work, and the engine hashes what it reads.

mod common;

use common::s3::{Cloud, Latch, Opts};
use gcb_engine::backup::engine::{BackupEngine, BackupResult, Control, NoControl, NoNotes};
use gcb_engine::backup::target::BucketBackupTarget;
use gcb_engine::error::{BackupEnd, CloudWhy};
use gcb_engine::ports::{BackupSource, FileStat, Ledger, Method, PortError, SourceReader};
use gcb_engine::testkit::s3::{MemoryLedger, MemoryPhone};
use gcb_engine::testkit::Fault;
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};

const DAY: i64 = 24 * 3_600_000;

fn skipping(c: &Cloud, uploads: u32) -> BucketBackupTarget {
    c.target_with(Opts { uploads, contents: Some(c.contents()), ..c.opts() })
}

fn twin(c: &Cloud, id: i64, of: &BackupSource, path: &str) -> BackupSource {
    let s = c.phone.add_as(id, &format!("copy_{id}.jpg"), path, of.size_bytes as usize, 1_700_000_000_000 + id * 1000);
    c.phone.put(id, c.phone.content(Cloud::phone_id(of)));
    s
}

fn path_of(c: &Cloud, l: &MemoryLedger, s: &BackupSource) -> String {
    l.row(&c.target_id, &s.key).map(|r| r.dest_path).unwrap_or_else(|| panic!("no row"))
}

fn run_on(c: &Cloud, target: &BucketBackupTarget, l: &Arc<MemoryLedger>, sources: &[BackupSource]) -> BackupResult {
    c.engine_with(l.clone()).run(target, sources, &NoControl, &NoNotes, &c.cancel()).unwrap()
}

fn run_reading(c: &Cloud, target: &BucketBackupTarget, reader: Arc<dyn SourceReader>, sources: &[BackupSource], control: &dyn Control) -> BackupResult {
    let engine = BackupEngine { ledger: c.ledger.clone(), reader, clock: c.clock.clone() };
    engine.run(target, sources, control, &NoNotes, &c.cancel()).unwrap()
}

fn opens(c: &Cloud, id: i64) -> usize {
    c.phone.opened(id)
}

/// Reads the phone, counting reads and first reads, and calling `on_read` at each, before the read or once it has its bytes
/// (Kotlin's `Watched` reader, whose stream has the bytes of when it was opened).
struct Counted {
    phone: Arc<MemoryPhone>,
    on_read: Box<dyn Fn(&BackupSource, u64) + Send + Sync>,
    after: bool,
    opened: AtomicUsize,
    reads: AtomicUsize,
}

impl Counted {
    fn new(phone: Arc<MemoryPhone>, on_read: impl Fn(&BackupSource, u64) + Send + Sync + 'static) -> Arc<Counted> {
        Arc::new(Counted { phone, on_read: Box::new(on_read), after: false, opened: Default::default(), reads: Default::default() })
    }

    fn after(phone: Arc<MemoryPhone>, on_read: impl Fn(&BackupSource, u64) + Send + Sync + 'static) -> Arc<Counted> {
        Arc::new(Counted { phone, on_read: Box::new(on_read), after: true, opened: Default::default(), reads: Default::default() })
    }
}

impl SourceReader for Counted {
    fn read(&self, s: BackupSource, offset: u64, len: u64) -> Result<Option<Vec<u8>>, PortError> {
        if offset == 0 {
            self.opened.fetch_add(1, Ordering::SeqCst);
        }
        self.reads.fetch_add(1, Ordering::SeqCst);
        if !self.after {
            (self.on_read)(&s, offset);
        }
        let r = self.phone.read(s.clone(), offset, len);
        if self.after {
            (self.on_read)(&s, offset);
        }
        r
    }
    fn stat(&self, s: BackupSource) -> Option<FileStat> {
        self.phone.stat(s)
    }
}

struct Flags {
    stop: Arc<AtomicBool>,
    hold: Arc<AtomicBool>,
}

impl Control for Flags {
    fn stop(&self) -> bool {
        self.stop.load(Ordering::SeqCst)
    }
    fn hold(&self) -> bool {
        self.hold.load(Ordering::SeqCst)
    }
}

// ------------------------------------------------------------------------------------------------------------ across runs

#[test]
fn a_new_phone_with_the_same_files_uploads_none_of_them_and_one_listing_answers_for_every() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=4).map(|i| c.phone.add(i, 1000 + i as usize)).collect();
    c.run(&skipping(&c, 3), &sources);
    let objects = c.object_keys();
    // The second phone: its own ledger, the same photos copied over (other folder, name and time).
    let copies: Vec<BackupSource> = sources.iter().enumerate().map(|(i, s)| twin(&c, 10 + i as i64, s, "DCIM/FromOldPhone/")).collect();
    let second = Arc::new(MemoryLedger::new());
    let heads = c.bucket.count(Method::Head, "o/");
    let r = run_on(&c, &skipping(&c, 3), &second, &copies);
    assert_eq!((r.end, r.duplicates, r.copied), (BackupEnd::Complete, 4, 0));
    assert_eq!(c.object_keys(), objects);
    assert_eq!(c.bucket.count(Method::Head, "o/"), heads, "a phone with no rows lists the objects once: no HEAD");
    for (s, k) in sources.iter().zip(&copies) {
        assert_eq!(path_of(&c, &second, k), format!("o/{}", c.id_of(s)));
    }
}

// ------------------------------------------------------------------------------------------------------------ in one run

#[test]
fn identical_files_in_one_run_at_three_uploads_wait_for_the_first_off_the_slots_and_make_one_object() {
    let c = Cloud::new();
    let a = c.phone.add(1, 5000);
    let twins = vec![a.clone(), twin(&c, 2, &a, "Download/"), twin(&c, 3, &a, "Pictures/")];
    let other = c.phone.add(4, 4000);
    let twin_objects: Vec<String> = twins.iter().map(|t| format!("o/{}", c.id_of(t))).collect();
    let other_object = format!("o/{}", c.id_of(&other));
    let held = Arc::new(AtomicBool::new(false));
    let other_in = Arc::new(Latch::new(1));
    let other_while_held = Arc::new(AtomicBool::new(false));
    // The first twin's object is held at the bucket until the other file is in: the two twins that wait gave their slots back.
    let (tw, h, oi, owh) = (twin_objects.clone(), held.clone(), other_in.clone(), other_while_held.clone());
    c.bucket.on_request(move |s| {
        if s.method == Method::Head && s.key == other_object {
            oi.count_down();
        }
        if s.method == Method::Put && tw.contains(&s.key) && !h.swap(true, Ordering::SeqCst) {
            owh.store(oi.wait(10), Ordering::SeqCst);
        }
    });
    let mut all = twins.clone();
    all.push(other);
    let r = c.run(&skipping(&c, 3), &all);
    assert_eq!(r.end, BackupEnd::Complete);
    assert!(other_while_held.load(Ordering::SeqCst), "the other file went while the first twin was held");
    assert_eq!((r.copied, r.duplicates, r.duplicate_bytes), (2, 2, 10_000));
    assert_eq!(c.object_keys().len(), 2);
    let paths: std::collections::HashSet<String> = twins.iter().map(|t| path_of(&c, &c.ledger, t)).collect();
    assert_eq!(paths.len(), 1, "every twin's row names the one object");
    let only = paths.into_iter().next().unwrap();
    assert!(twin_objects.contains(&only));
    assert_eq!(c.open_original(only.strip_prefix("o/").unwrap()), c.phone.content(1));
    let thumbs = c.bucket.requests().iter().filter(|s| s.method == Method::Put && s.key.starts_with("t/") && twin_objects.iter().any(|o| o[2..] == s.key[2..])).count();
    assert_eq!(thumbs, 1, "one object and one thumbnail for the three");
}

#[test]
fn a_twin_whose_first_copy_fails_is_uploaded_itself() {
    let c = Cloud::new();
    let a = c.phone.add(1, 2000);
    let b = twin(&c, 2, &a, "Download/");
    // Every write of the first object asked for fails, so that file fails; its twin then finds no copy and goes itself.
    let objects = [format!("o/{}", c.id_of(&a)), format!("o/{}", c.id_of(&b))];
    let first: Arc<Mutex<Option<String>>> = Arc::new(Mutex::new(None));
    let f = first.clone();
    c.bucket.on_request(move |s| {
        if s.method == Method::Put && objects.contains(&s.key) {
            f.lock().unwrap().get_or_insert(s.key.clone());
        }
    });
    let f = first.clone();
    c.bucket.inject(1000, Fault::status(500, "InternalError"), move |s| s.method == Method::Put && f.lock().unwrap().as_deref() == Some(s.key.as_str()));
    let r = c.run(&skipping(&c, 2), &[a.clone(), b.clone()]);
    assert_eq!((r.failed, r.copied, r.duplicates), (1, 1, 0));
    assert_eq!(c.object_keys().len(), 1);
    let done: Vec<BackupSource> = [a, b].into_iter().filter(|s| c.ledger.row(&c.target_id, &s.key).is_some()).collect();
    assert_eq!(done.len(), 1);
    assert_eq!(path_of(&c, &c.ledger, &done[0]), format!("o/{}", c.id_of(&done[0])));
}

// ------------------------------------------------------------------------------------------------------------ the safety rules

#[test]
fn an_object_the_weekly_check_finds_lost_puts_its_duplicate_rows_back_and_they_are_uploaded_under_their_own_id() {
    let c = Cloud::new();
    let a = c.phone.add(1, 2500);
    run_on(&c, &skipping(&c, 3), &Arc::new(MemoryLedger::new()), std::slice::from_ref(&a));
    let id_a = c.id_of(&a);
    let b = twin(&c, 2, &a, "Download/");
    assert_eq!(c.run(&skipping(&c, 3), std::slice::from_ref(&b)).duplicates, 1);
    assert_eq!(path_of(&c, &c.ledger, &b), format!("o/{id_a}"));
    // The object goes (deleted in the provider's console); a week later the check finds it missing.
    c.bucket.remove(&format!("o/{id_a}"));
    c.later(8 * DAY);
    let before = opens(&c, 2);
    let r = c.run(&skipping(&c, 3), std::slice::from_ref(&b));
    assert_eq!(r.end, BackupEnd::Complete);
    assert_eq!(r.copied, 1, "the row is not believed over the check");
    assert_eq!(opens(&c, 2), before + 2, "hashed again, never by what it was: read for its hash, then for the upload");
    assert_eq!(r.duplicates, 0, "the lost object is never taken as a copy again");
    let id_b = c.id_of(&b);
    assert_eq!(path_of(&c, &c.ledger, &b), format!("o/{id_b}"));
    assert_eq!(c.open_original(&id_b), c.phone.content(2));
    assert_eq!(r.lost, 1, "what is still missing (the first phone's file) is still said");
}

#[test]
fn a_duplicate_whose_object_was_found_lost_stays_queued_in_the_runs_after_the_check_and_that_object_is_not_asked_for_again() {
    let c = Cloud::new();
    let a = c.phone.add(1, 2400);
    run_on(&c, &skipping(&c, 3), &Arc::new(MemoryLedger::new()), std::slice::from_ref(&a));
    let id_a = c.id_of(&a);
    let b = twin(&c, 2, &a, "Download/");
    assert_eq!(c.run(&skipping(&c, 3), std::slice::from_ref(&b)).duplicates, 1);
    c.bucket.remove(&format!("o/{id_a}"));
    c.later(8 * DAY);
    // The run of the check cannot read the file; the next one has no listing to go by, only what the check found.
    c.phone.unreadable.lock().unwrap().insert(2);
    assert_eq!(c.run(&skipping(&c, 3), std::slice::from_ref(&b)).failed, 1);
    c.phone.unreadable.lock().unwrap().clear();
    let heads = c.bucket.count(Method::Head, &format!("o/{id_a}"));
    let r = c.run(&skipping(&c, 3), std::slice::from_ref(&b));
    assert_eq!(r.copied, 1, "the row is still not believed");
    assert_eq!(r.duplicates, 0);
    assert_eq!(path_of(&c, &c.ledger, &b), format!("o/{}", c.id_of(&b)));
    assert_eq!(c.bucket.count(Method::Head, &format!("o/{id_a}")), heads, "an object known lost is not looked at for a copy");
}

#[test]
fn an_id_this_run_writes_again_is_never_taken_for_what_the_list_said_it_held_before() {
    let c = Cloud::new();
    let a = c.phone.add(1, 2300);
    let b = twin(&c, 2, &a, "Download/");
    c.run(&skipping(&c, 3), std::slice::from_ref(&a));
    assert_eq!(c.run(&skipping(&c, 3), &[a.clone(), b.clone()]).duplicates, 1);
    let id_a = c.id_of(&a);
    c.phone.flip_first(1);
    c.bucket.remove(&format!("o/{id_a}"));
    c.later(8 * DAY);
    c.phone.unreadable.lock().unwrap().extend([1, 2]);
    assert_eq!(c.run(&skipping(&c, 3), &[a.clone(), b.clone()]).failed, 2);
    c.phone.unreadable.lock().unwrap().clear();
    // One upload at a time, so a (first in the plan) has written its id again with its new bytes before b is looked up.
    let r = c.run(&skipping(&c, 1), &[a.clone(), b.clone()]);
    assert_eq!(r.end, BackupEnd::Complete);
    assert_eq!(r.duplicates, 0, "b is not held by a's object, which now holds a's new bytes");
    assert_eq!(r.copied, 2);
    assert_eq!(c.open_original(&id_a), c.phone.content(1));
    assert_eq!(path_of(&c, &c.ledger, &b), format!("o/{}", c.id_of(&b)));
    assert_eq!(c.open_original(&c.id_of(&b)), c.phone.content(2));
}

#[test]
fn a_file_whose_own_object_is_lost_is_uploaded_under_its_own_id_even_with_another_copy_there() {
    let c = Cloud::new();
    let a = c.phone.add(1, 2600);
    c.run(&skipping(&c, 3), std::slice::from_ref(&a));
    let id_a = c.id_of(&a);
    // Another phone, with the switch off, stored the same bytes under its own id.
    let b = twin(&c, 2, &a, "Download/");
    run_on(&c, &c.target(), &Arc::new(MemoryLedger::new()), std::slice::from_ref(&b));
    c.bucket.remove(&format!("o/{id_a}"));
    c.later(8 * DAY);
    let r = c.run(&skipping(&c, 3), std::slice::from_ref(&a));
    assert_eq!(r.end, BackupEnd::Complete);
    assert_eq!(r.copied, 1, "the loss is put right, not covered by the other copy");
    assert_eq!((r.duplicates, r.lost), (0, 0));
    assert_eq!(path_of(&c, &c.ledger, &a), format!("o/{id_a}"));
    assert_eq!(c.open_original(&id_a), c.phone.content(1));
}

#[test]
fn a_duplicate_is_recorded_only_while_its_object_is_whole_and_a_missing_or_cut_one_makes_the_file_upload_again() {
    for cut in [false, true] {
        let c = Cloud::new();
        let l = Arc::new(MemoryLedger::new());
        let a = c.phone.add(1, 3000);
        run_on(&c, &skipping(&c, 3), &Arc::new(MemoryLedger::new()), std::slice::from_ref(&a));
        let id_a = c.id_of(&a);
        // The second phone has a row already (so no listing answers for it): only a HEAD can say the object is whole.
        run_on(&c, &c.target(), &l, &[c.phone.add(9, 50)]);
        let key = format!("o/{id_a}");
        let stored = c.bucket.get(&key).unwrap();
        if cut {
            c.bucket.put(&key, &stored[..stored.len() - 16]);
        } else {
            c.bucket.remove(&key);
        }
        let b = twin(&c, 2, &a, "Download/");
        let r = run_on(&c, &skipping(&c, 3), &l, std::slice::from_ref(&b));
        assert_eq!(r.duplicates, 0, "cut={cut}");
        assert_eq!(r.copied, 1);
        assert!(c.bucket.count(Method::Head, &key) > 0, "its object was asked for");
        assert_eq!(path_of(&c, &l, &b), format!("o/{}", c.id_of(&b)));
    }
}

#[test]
fn a_look_at_the_holding_object_that_fails_is_no_match() {
    let c = Cloud::new();
    let a = c.phone.add(1, 2100);
    run_on(&c, &skipping(&c, 3), &Arc::new(MemoryLedger::new()), std::slice::from_ref(&a));
    let key = format!("o/{}", c.id_of(&a));
    // A phone with rows already, so no listing answers for the object: only its HEAD can, and every try of it fails.
    c.run(&c.target(), &[c.phone.add(9, 60)]);
    let k = key.clone();
    c.bucket.inject(1000, Fault::status(500, "InternalError"), move |s| s.method == Method::Head && s.key == k);
    let b = twin(&c, 2, &a, "Download/");
    let r = c.run(&skipping(&c, 3), std::slice::from_ref(&b));
    assert_eq!(r.end, BackupEnd::Complete);
    assert!(c.bucket.count(Method::Head, &key) > 0, "its object was asked for");
    assert_eq!((r.duplicates, r.copied), (0, 1));
    assert_eq!(path_of(&c, &c.ledger, &b), format!("o/{}", c.id_of(&b)));
}

#[test]
fn a_listing_that_has_the_object_short_is_no_match() {
    let c = Cloud::new();
    let a = c.phone.add(1, 2500);
    run_on(&c, &skipping(&c, 3), &Arc::new(MemoryLedger::new()), std::slice::from_ref(&a));
    let key = format!("o/{}", c.id_of(&a));
    // Cut after the last check, which is not due again. A phone with no rows lists the objects: the listing has it, short.
    let st = c.bucket.get(&key).unwrap();
    c.bucket.put(&key, &st[..st.len() - 16]);
    let b = twin(&c, 2, &a, "Download/");
    let heads = c.bucket.count(Method::Head, &key);
    let r = c.run(&skipping(&c, 3), std::slice::from_ref(&b));
    assert_eq!((r.duplicates, r.copied), (0, 1));
    assert_eq!(c.bucket.count(Method::Head, &key), heads, "the listing answered for it: no HEAD");
}

#[test]
fn a_twin_is_vouched_for_only_by_an_object_whose_length_its_commit_checked() {
    let c = Cloud::new();
    let a = c.phone.add(1, 2700);
    let b = twin(&c, 2, &a, "Download/");
    let twin_objects = [format!("o/{}", c.id_of(&a)), format!("o/{}", c.id_of(&b))];
    let first: Arc<Mutex<Option<String>>> = Arc::new(Mutex::new(None));
    // The first twin's PUT is taken, but every look at it after gives a cut object (a provider that lost its tail): it fails,
    // and the other goes itself.
    let (f, bucket) = (first.clone(), c.bucket.clone());
    c.bucket.on_request(move |s| {
        let mut f = f.lock().unwrap();
        if s.method == Method::Put && twin_objects.contains(&s.key) && f.is_none() {
            *f = Some(s.key.clone());
        }
        if s.method == Method::Head && f.as_deref() == Some(s.key.as_str()) {
            if let Some(st) = bucket.get(&s.key) {
                bucket.put(&s.key, &st[..st.len() - 16]);
            }
        }
    });
    let r = c.run(&skipping(&c, 2), &[a.clone(), b.clone()]);
    assert_eq!((r.failed, r.copied), (1, 1));
    assert_eq!(r.duplicates, 0, "not held by the object that failed its check");
    let done: Vec<BackupSource> = [a, b].into_iter().filter(|s| c.ledger.row(&c.target_id, &s.key).is_some()).collect();
    assert_eq!(done.len(), 1);
    let own = format!("o/{}", c.id_of(&done[0]));
    assert_eq!(path_of(&c, &c.ledger, &done[0]), own);
    assert_ne!(Some(own), first.lock().unwrap().clone());
}

#[test]
fn the_vault_hold_during_a_hash_ends_it_at_the_next_read_and_records_nothing() {
    let c = Cloud::new();
    let big = c.phone.add(1, 3 * 1024 * 1024);
    run_on(&c, &skipping(&c, 3), &Arc::new(MemoryLedger::new()), std::slice::from_ref(&big));
    // The bucket holds its bytes, so a whole hash would find them; the Vault import opens at the first read.
    let copy = twin(&c, 2, &big, "Download/");
    let held = Arc::new(AtomicBool::new(false));
    let h = held.clone();
    let reader = Counted::new(c.phone.clone(), move |_, _| h.store(true, Ordering::SeqCst));
    let control = Flags { stop: Default::default(), hold: held };
    let r = run_reading(&c, &skipping(&c, 3), reader.clone(), std::slice::from_ref(&copy), &control);
    assert_eq!(r.end, BackupEnd::Held);
    assert_eq!(reader.reads.load(Ordering::SeqCst), 1, "stopped after its first 1 MiB");
    assert!(c.ledger.records(c.target_id.clone()).is_empty(), "no row written during the hold");
}

/// The first twin's object PUT waits until the other twin (hashed, waiting) has been read, then the waiter is changed.
fn edit_the_waiter(c: &Cloud, a: &BackupSource, b: &BackupSource, change: impl Fn(&MemoryPhone, &BackupSource) + Send + Sync + 'static) -> Arc<Mutex<Option<BackupSource>>> {
    let waiters = [(format!("o/{}", c.id_of(a)), b.clone()), (format!("o/{}", c.id_of(b)), a.clone())];
    let edited: Arc<Mutex<Option<BackupSource>>> = Arc::new(Mutex::new(None));
    let (e, phone) = (edited.clone(), c.phone.clone());
    c.bucket.on_request(move |s| {
        let Some((_, waiter)) = waiters.iter().find(|(k, _)| *k == s.key) else { return };
        if s.method != Method::Put || e.lock().unwrap().is_some() {
            return;
        }
        *e.lock().unwrap() = Some(waiter.clone());
        let id = Cloud::phone_id(waiter);
        let until = std::time::Instant::now() + std::time::Duration::from_secs(5);
        while phone.opened(id) < 1 && std::time::Instant::now() < until {
            std::thread::sleep(std::time::Duration::from_millis(5));
        }
        std::thread::sleep(std::time::Duration::from_millis(200));
        change(&phone, waiter);
    });
    edited
}

#[test]
fn a_file_edited_while_it_waits_for_its_twin_is_never_recorded_on_the_old_hash_and_is_hashed_again_next_run() {
    let c = Cloud::new();
    let a = c.phone.add(1, 4000);
    let b = twin(&c, 2, &a, "Download/");
    // Bigger, newer.
    let edited = edit_the_waiter(&c, &a, &b, |phone, w| {
        let id = Cloud::phone_id(w);
        let mut bytes = phone.content(id);
        bytes.extend([7, 7, 7]);
        phone.edit(id, bytes, w.modified_ms + 60_000);
    });
    let r = c.run(&skipping(&c, 2), &[a.clone(), b.clone()]);
    let w = edited.lock().unwrap().clone().expect("a twin waited");
    assert_eq!(r.copied, 1);
    assert_eq!(r.duplicates, 0, "the edited file is not taken for its twin");
    assert_eq!(r.failed, 1, "it no longer matches what the library said: it fails, as a file changed during a run always did");
    assert!(c.ledger.row(&c.target_id, &w.key).is_none());
    // The next run sees it as it is now, hashes it again, finds no copy of the new bytes and uploads it.
    c.bucket.clear_on_request();
    let now = BackupSource { size_bytes: w.size_bytes + 3, modified_ms: w.modified_ms + 60_000, ..w.clone() };
    let before = opens(&c, Cloud::phone_id(&w));
    let next = c.run(&skipping(&c, 3), std::slice::from_ref(&now));
    assert_eq!(next.copied, 1);
    assert!(opens(&c, Cloud::phone_id(&w)) >= before + 2, "read again for its hash, then for the upload");
    assert_eq!(c.open_original(&c.id_of(&now)), c.phone.content(Cloud::phone_id(&w)), "its bytes as they are now");
    assert_eq!(path_of(&c, &c.ledger, &now), format!("o/{}", c.id_of(&now)));
}

#[test]
fn a_waiting_twin_written_over_in_place_is_hashed_again_and_uploaded_as_it_is_now() {
    let c = Cloud::new();
    let a = c.phone.add(1, 4000);
    let b = twin(&c, 2, &a, "Download/");
    let edited = edit_the_waiter(&c, &a, &b, |phone, w| phone.flip_first(Cloud::phone_id(w)));
    let r = c.run(&skipping(&c, 2), &[a.clone(), b.clone()]);
    let w = edited.lock().unwrap().clone().expect("a twin waited");
    assert_eq!(r.copied, 2, "its hash of before is not used: read again, no copy of the new bytes, uploaded");
    assert_eq!((r.duplicates, r.failed), (0, 0));
    assert_eq!(path_of(&c, &c.ledger, &w), format!("o/{}", c.id_of(&w)));
    assert_eq!(c.open_original(&c.id_of(&w)), c.phone.content(Cloud::phone_id(&w)));
}

#[test]
fn a_file_written_over_while_it_is_hashed_is_never_taken_for_a_copy_of_what_was_read() {
    let c = Cloud::new();
    let a = c.phone.add(1, 2048);
    c.run(&skipping(&c, 3), std::slice::from_ref(&a));
    // The read has the old bytes (a's); the file is written over as it is read: in place (same size and time), or a minute newer.
    for (id, later) in [(2i64, 0i64), (3, 60_000)] {
        let b = twin(&c, id, &a, "Download/");
        let once = AtomicBool::new(false);
        let (phone, at) = (c.phone.clone(), b.modified_ms + later);
        // What the first read gives is the old bytes; the file changes once they are read.
        let reader = Counted::after(c.phone.clone(), move |_, _| {
            if !once.swap(true, Ordering::SeqCst) {
                let mut bytes = phone.content(id);
                bytes[0] = bytes[0].wrapping_add(1);
                phone.edit(id, bytes, at);
            }
        });
        let r = run_reading(&c, &skipping(&c, 3), reader, std::slice::from_ref(&b), &NoControl);
        assert_eq!(r.duplicates, 0, "later={later}");
        assert_eq!(r.copied, 1, "it goes as before");
        assert_eq!(path_of(&c, &c.ledger, &b), format!("o/{}", c.id_of(&b)));
        assert_eq!(c.open_original(&c.id_of(&b)), c.phone.content(id));
    }
}

#[test]
fn a_file_touched_after_the_plan_was_made_is_not_hashed_for_it() {
    let c = Cloud::new();
    let a = c.phone.add(1, 1600);
    c.run(&skipping(&c, 3), std::slice::from_ref(&a));
    // The plan has b as it was; before its turn its time moves on (same bytes, a's): what is read now is not the plan's file.
    let b = twin(&c, 2, &a, "Download/");
    c.phone.edit(2, c.phone.content(2), b.modified_ms + 60_000);
    let r = c.run(&skipping(&c, 3), std::slice::from_ref(&b));
    assert_eq!(r.duplicates, 0);
    assert_eq!(r.copied, 1, "it goes as before");
}

#[test]
fn a_file_written_over_between_its_hash_and_its_upload_never_vouches_for_its_twin() {
    let c = Cloud::new();
    let a = c.phone.add(1, 3000);
    let b = twin(&c, 2, &a, "Download/");
    // The first of the two to be opened a second time is the one uploading (its twin cannot start until it ends): it is
    // written over in place just before that read, so it sends other bytes than the ones it was hashed by.
    let uploader = Arc::new(AtomicI64::new(0));
    let (u, phone) = (uploader.clone(), c.phone.clone());
    let reader = Counted::new(c.phone.clone(), move |s, offset| {
        let id = Cloud::phone_id(s);
        if offset == 0 && phone.opened(id) == 1 && u.compare_exchange(0, id, Ordering::SeqCst, Ordering::SeqCst).is_ok() {
            phone.flip_first(id);
        }
    });
    let r = run_reading(&c, &skipping(&c, 2), reader, &[a.clone(), b.clone()], &NoControl);
    assert_eq!((r.copied, r.failed), (2, 0));
    assert_eq!(r.duplicates, 0, "the twin is not recorded as held by an object of other bytes");
    for s in [&a, &b] {
        assert_eq!(path_of(&c, &c.ledger, s), format!("o/{}", c.id_of(s)));
        assert_eq!(c.open_original(&c.id_of(s)), c.phone.content(Cloud::phone_id(s)));
    }
}

#[test]
fn a_duplicate_edited_later_is_hashed_again_and_uploaded_as_it_is_now() {
    let c = Cloud::new();
    let a = c.phone.add(1, 1500);
    c.run(&skipping(&c, 3), std::slice::from_ref(&a));
    let b = twin(&c, 2, &a, "Download/");
    assert_eq!(c.run(&skipping(&c, 3), &[a.clone(), b.clone()]).duplicates, 1);
    let mut bytes = c.phone.content(2);
    bytes[0] = bytes[0].wrapping_add(1);
    c.phone.edit(2, bytes, b.modified_ms + 5_000);
    let now = BackupSource { modified_ms: b.modified_ms + 5_000, ..b.clone() };
    let r = c.run(&skipping(&c, 3), &[a.clone(), now.clone()]);
    assert_eq!((r.copied, r.duplicates), (1, 0));
    assert_eq!(path_of(&c, &c.ledger, &now), format!("o/{}", c.id_of(&now)));
    assert_eq!(c.open_original(&c.id_of(&now)), c.phone.content(2));
}

#[test]
fn a_duplicate_written_over_in_place_whose_object_is_then_lost_is_read_again_and_not_taken_for_a_surviving_copy_of_its_old_bytes() {
    let c = Cloud::new();
    let a = c.phone.add(1, 1700);
    run_on(&c, &skipping(&c, 3), &Arc::new(MemoryLedger::new()), std::slice::from_ref(&a));
    let id_a = c.id_of(&a);
    let b = twin(&c, 2, &a, "Download/");
    assert_eq!(c.run(&skipping(&c, 3), std::slice::from_ref(&b)).duplicates, 1);
    // Another phone, switch off, keeps a copy of the old bytes; b is then written over with the same size and time, and a's
    // object goes.
    let third = twin(&c, 3, &a, "Pictures/");
    run_on(&c, &c.target(), &Arc::new(MemoryLedger::new()), &[third]);
    c.phone.flip_first(2);
    c.bucket.remove(&format!("o/{id_a}"));
    c.later(8 * DAY);
    let r = c.run(&skipping(&c, 3), std::slice::from_ref(&b));
    assert_eq!((r.duplicates, r.copied), (0, 1));
    assert_eq!(path_of(&c, &c.ledger, &b), format!("o/{}", c.id_of(&b)));
    assert_eq!(c.open_original(&c.id_of(&b)), c.phone.content(2));
}

#[test]
fn a_file_whose_upload_failed_and_that_is_written_over_before_the_next_run_is_read_again() {
    let c = Cloud::new();
    let f = c.phone.add(4, 1900);
    // Hashed, then every write of its object fails: nothing of the hash outlives the run.
    let failing = Arc::new(AtomicBool::new(true));
    let (fl, key) = (failing.clone(), format!("o/{}", c.id_of(&f)));
    c.bucket.inject(1000, Fault::status(500, "InternalError"), move |s| fl.load(Ordering::SeqCst) && s.method == Method::Put && s.key == key);
    assert_eq!(c.run(&skipping(&c, 3), std::slice::from_ref(&f)).failed, 1);
    failing.store(false, Ordering::SeqCst);
    assert!(c.object_keys().is_empty());
    // Another phone stores its bytes as they were; it is written over in place.
    let old = twin(&c, 5, &f, "Pictures/");
    run_on(&c, &c.target(), &Arc::new(MemoryLedger::new()), &[old]);
    c.phone.flip_first(4);
    let r = c.run(&skipping(&c, 3), std::slice::from_ref(&f));
    assert_eq!((r.duplicates, r.copied), (0, 1));
    assert_eq!(c.open_original(&c.id_of(&f)), c.phone.content(4));
}

#[test]
fn a_key_that_another_file_takes_over_is_never_answered_by_what_was_read_of_the_first() {
    let c = Cloud::new();
    // A file alone under its key is read for its hash and its upload fails; another phone then stores its bytes. A different
    // file comes to have that key with the same size and time: it is read for itself.
    let first = c.phone.add_as(5, "IMG_same.jpg", "DCIM/", 1500, 1_700_000_005_000);
    let failing = Arc::new(AtomicBool::new(true));
    let (fl, key) = (failing.clone(), format!("o/{}", c.id_of(&first)));
    c.bucket.inject(1000, Fault::status(500, "InternalError"), move |s| fl.load(Ordering::SeqCst) && s.method == Method::Put && s.key == key);
    assert_eq!(c.run(&skipping(&c, 3), std::slice::from_ref(&first)).failed, 1);
    failing.store(false, Ordering::SeqCst);
    let copy = twin(&c, 7, &first, "Pictures/");
    run_on(&c, &c.target(), &Arc::new(MemoryLedger::new()), &[copy]);
    let other = c.phone.add_as(6, "IMG_same.jpg", "DCIM/", 1500, first.modified_ms);
    assert_eq!(first.key, other.key);
    let r = c.run(&skipping(&c, 3), std::slice::from_ref(&other));
    assert_eq!((r.duplicates, r.copied), (0, 1));
    assert_eq!(c.open_original(&c.id_of(&other)), c.phone.content(6));
}

#[test]
fn a_lost_ledger_reads_and_hashes_again_and_finds_the_same_duplicates_with_no_new_object() {
    let c = Cloud::new();
    let a = c.phone.add(1, 2200);
    let b = twin(&c, 2, &a, "Download/");
    c.run(&skipping(&c, 3), std::slice::from_ref(&a));
    assert_eq!(c.run(&skipping(&c, 3), &[a.clone(), b.clone()]).duplicates, 1);
    let objects = c.object_keys();
    let writes = c.bucket.count(Method::Put, "o/");
    let before = opens(&c, 2);
    let fresh = Arc::new(MemoryLedger::new());
    let r = run_on(&c, &skipping(&c, 3), &fresh, &[a.clone(), b.clone()]);
    assert_eq!(r.end, BackupEnd::Complete);
    assert_eq!((r.already_there, r.duplicates, r.copied), (1, 1, 0));
    assert_eq!(c.object_keys(), objects);
    assert_eq!(c.bucket.count(Method::Put, "o/"), writes);
    assert_eq!(path_of(&c, &fresh, &b), format!("o/{}", c.id_of(&a)));
    assert_eq!(opens(&c, 2), before + 1, "one more read of the file, for its hash");
}

#[test]
fn a_stop_while_a_file_is_hashed_leaves_nothing_of_it_recorded() {
    let c = Cloud::new();
    let big = c.phone.add(1, 3 * 1024 * 1024);
    let stopped = Arc::new(AtomicBool::new(false));
    let s = stopped.clone();
    let reader = Counted::new(c.phone.clone(), move |_, _| s.store(true, Ordering::SeqCst));
    let control = Flags { stop: stopped, hold: Default::default() };
    let r = run_reading(&c, &skipping(&c, 3), reader.clone(), std::slice::from_ref(&big), &control);
    assert_eq!(r.end, BackupEnd::Stopped);
    assert_eq!(reader.opened.load(Ordering::SeqCst), 1, "the hash read was the only open");
    assert_eq!(reader.reads.load(Ordering::SeqCst), 1, "stopped after its first 1 MiB");
    assert!(c.ledger.records(c.target_id.clone()).is_empty());
    let id = c.id_of(&big);
    assert!(c.bucket.requests().iter().filter(|q| q.key.contains(&id)).all(|q| q.method == Method::Head), "nothing of it was sent");
    assert!(c.object_keys().is_empty());
}

// ------------------------------------------------------------------------------------------------------------ as before

#[test]
fn a_list_that_cannot_be_read_through_its_saved_copies_hashes_no_file_and_one_that_cannot_be_fetched_at_all_sends_none() {
    for offline in [true, false] {
        let c = Cloud::new();
        let a = c.phone.add(1, 1200);
        run_on(&c, &c.target(), &Arc::new(MemoryLedger::new()), std::slice::from_ref(&a));
        run_on(&c, &c.target(), &Arc::new(MemoryLedger::new()), &[c.phone.add(3, 700)]);
        let b = twin(&c, 2, &a, "Download/");
        let contents = c.contents();
        if offline {
            contents.fail.store(true, Ordering::SeqCst);
        } else {
            c.bucket.inject(1000, Fault::status(500, "InternalError"), |s| s.method == Method::Get && s.key.starts_with("x/") && !s.has("list-type"));
        }
        let l = Arc::new(MemoryLedger::new());
        let before = c.phone.opens.lock().unwrap().len();
        let r = run_on(&c, &c.target_with(Opts { contents: Some(contents), ..c.opts() }), &l, std::slice::from_ref(&b));
        assert_eq!(r.duplicates, 0);
        if offline {
            // The library's list cannot be read; the run's own client reads the list for what was deleted, and uploads as before.
            assert_eq!(r.end, BackupEnd::Complete);
            assert_eq!(r.copied, 1);
            assert_eq!(c.object_keys().len(), 3);
            assert_eq!(c.phone.opens.lock().unwrap().len(), before + 1, "read once, for the upload: none hashed");
        } else {
            // No part of the list can be downloaded: a file deleted on another device could be sent again, so nothing is.
            assert_eq!(r.end, BackupEnd::Cloud(CloudWhy::NoConnection));
            assert_eq!(r.copied, 0);
            assert_eq!(c.object_keys().len(), 2);
            assert_eq!(c.phone.opens.lock().unwrap().len(), before, "not opened at all");
        }
    }
}

#[test]
fn an_entry_without_a_hash_never_matches() {
    let c = Cloud::new();
    let a = c.phone.add(1, 1800);
    run_on(&c, &skipping(&c, 3), &Arc::new(MemoryLedger::new()), std::slice::from_ref(&a));
    // The bucket's list names the object without its hash (an entry rebuilt from its own block, or written for a file found
    // again).
    let entries = c.index_entries();
    assert_eq!(entries.len(), 1);
    for k in c.segments() {
        c.bucket.remove(&k);
    }
    let index = c.index();
    index.add(gcb_engine::entry::CloudEntry { sha256: None, ..entries[0].clone() }).unwrap();
    index.flush().unwrap();
    assert!(c.index_entries()[0].sha256.is_none());
    let b = twin(&c, 2, &a, "Download/");
    let r = c.run(&skipping(&c, 3), std::slice::from_ref(&b));
    assert_eq!((r.copied, r.duplicates), (1, 0));
    assert_eq!(path_of(&c, &c.ledger, &b), format!("o/{}", c.id_of(&b)));
}

#[test]
fn with_the_switch_off_nothing_is_hashed_and_every_file_is_uploaded() {
    let c = Cloud::new();
    let a = c.phone.add(1, 1300);
    c.run(&c.target(), std::slice::from_ref(&a));
    let b = twin(&c, 2, &a, "Download/");
    let r = c.run(&c.target(), &[a.clone(), b.clone()]);
    assert_eq!((r.copied, r.duplicates), (1, 0));
    assert_eq!(c.object_keys().len(), 2);
    assert_eq!(*c.phone.opens.lock().unwrap(), vec![1, 2], "each file read once, for its upload");
    // The list is read all the same, for what was deleted from the backup: never to look for copies.
    assert!(c.bucket.requests().iter().any(|s| s.method == Method::Get && s.key.starts_with("x/") && !s.has("list-type")));
}

#[test]
fn a_file_whose_size_and_time_the_library_cannot_say_is_uploaded_as_before() {
    let c = Cloud::new();
    let a = c.phone.add(1, 1600);
    c.run(&skipping(&c, 3), std::slice::from_ref(&a));
    let b = twin(&c, 2, &a, "Download/");
    c.phone.unknown.lock().unwrap().insert(2);
    let r = c.run(&skipping(&c, 3), std::slice::from_ref(&b));
    assert_eq!((r.copied, r.duplicates), (1, 0));
}
