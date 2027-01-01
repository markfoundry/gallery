//! Kotlin `LibraryObjectsCheckTest`: what is in the bucket is in the list (spec/LIBRARY_CHECK.md). A file whose object is
//! stored and whose entry is in no segment (a run killed before it stored one, a segment that is gone) must be shown and
//! restorable from the object's own record, and a look that could not be finished must never be called complete.

use gcb_core::index::Entry;
use gcb_engine::library::index::{Checked, LibraryIndex, Visit, MAX_OBJECT_PAGES, MAX_TOKEN, MAX_UNLISTED};
use gcb_engine::library::reader::CloudReader;
use gcb_engine::library::rows::{LibraryHealth, LibraryRestoreList, LibraryRows, Marks, ObjectsCheck};
use gcb_engine::library::segments::SegmentCache;
use gcb_engine::ports::{Clock, Link, Method, NoLog};
use gcb_engine::testkit::s4::{entry, id, name, plain, LibRig};
use gcb_engine::testkit::{Fault, ManualClock, MemStore, Seen};
use std::collections::HashSet;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};

const HEAD: u64 = gcb_engine::library::chunks::HEAD;

struct T {
    rig: LibRig,
    clock: Arc<ManualClock>,
}

struct Lib {
    index: LibraryIndex,
    reader: Arc<CloudReader>,
    cache: Arc<SegmentCache>,
}

impl T {
    fn new() -> T {
        T { rig: LibRig::new(), clock: Arc::new(ManualClock::new(1_800_000_000_000)) }
    }

    /// A library on a phone that kept nothing.
    fn library(&self) -> Lib {
        self.library_on(&Arc::new(MemStore::new()), gcb_engine::library::index::MAX_HEADS)
    }

    /// A library on the phone `keep` (the same one again, or a new one), reading `heads` records a look at most.
    fn library_on(&self, keep: &Arc<MemStore>, heads: usize) -> Lib {
        let reader = self.rig.reader();
        let cache = Arc::new(SegmentCache::new(keep.clone(), &reader.stamp, Arc::new(NoLog)));
        let index = LibraryIndex::new(reader.clone(), cache.clone(), Marks::None, self.clock.clone(), Arc::new(NoLog)).with_heads_at_most(heads);
        Lib { index, reader, cache }
    }

    /// Objects 1 to `n` of a few bytes each, in no segment (Kotlin `putObject(entry(k, size = 16, sha = null))`).
    fn put_small(&self, n: u32) {
        for k in 1..=n {
            self.rig.put_object(&small(k));
        }
    }
}

fn small(n: u32) -> Entry {
    Entry { size: 16 + u64::from(n % 7), sha256: None, ..entry(n) }
}

fn visited(l: &Lib) -> (LibraryRows, LibraryHealth) {
    match l.index.visit(false, &|_, _| {}, None) {
        Visit::Done { rows, health, .. } => (rows, health),
        other => panic!("not done: {other:?}"),
    }
}

fn checked(l: &Lib) -> Checked {
    l.index.check_objects(false, &|_, _| {}).expect("a look")
}

fn ids(rows: &LibraryRows) -> HashSet<String> {
    (0..rows.size()).map(|i| rows.id(i)).collect()
}

fn is_object_list(s: &Seen) -> bool {
    s.method == Method::Get && s.key.is_empty() && s.has("list-type") && s.param("prefix").is_some_and(|p| p == "o/" || p == "o%2F")
}

fn bare_404() -> Fault {
    Fault::Status { code: 404, error_code: None, headers: Vec::new() }
}

fn busy() -> Fault {
    Fault::status(503, "SlowDown")
}

// ------------------------------------------------------------------------------------------------ uploaded, not listed

#[test]
fn files_uploaded_by_a_run_that_stored_no_segment_are_shown_from_their_own_records_on_a_new_phone() {
    let t = T::new();
    let es: Vec<Entry> = (1..=3).map(entry).collect();
    for e in &es {
        t.rig.put_object(e);
    }
    // The new phone: nothing saved, only the bucket and the key.
    let lib = t.library();
    let (rows, health) = visited(&lib);
    assert_eq!(0, rows.size(), "the list itself names nothing");
    assert!(!health.complete(), "a list nobody set beside the objects is never complete");
    assert_eq!(ObjectsCheck::NotChecked, health.objects);

    let c = checked(&lib);
    assert_eq!(es.iter().map(|e| e.id.clone()).collect::<HashSet<_>>(), ids(&c.rows));
    assert_eq!(LibraryHealth { objects: ObjectsCheck::Checked, unlisted: 3, ..LibraryHealth::default() }, c.health);
    assert!(c.health.complete());
    assert_eq!(1, t.rig.lists_of("o/"), "one listing of o/ for under 1,000 objects");
    let reads: Vec<Seen> = t.rig.bucket.requests().into_iter().filter(|s| s.method == Method::Get && s.key.starts_with("o/")).collect();
    assert_eq!(3, reads.len(), "one small ranged read an object");
    let range = format!("bytes=0-{}", HEAD - 1);
    assert!(reads.iter().all(|s| s.header("Range") == Some(range.as_str())));
    assert_eq!(0, t.rig.writes(), "the library never writes");
    // The name and the folder come from the object's own block; no hash, and marked rebuilt.
    let e = lib.index.entry(&es[0].id).expect("its entry");
    assert_eq!((es[0].name.as_str(), es[0].folder.as_str(), es[0].size), (e.name.as_str(), e.folder.as_str(), e.size));
    assert!(e.rebuilt);
    assert_eq!(None, e.sha256, "the block's own hash is not taken: nothing read the bytes");
    assert_eq!(Some(false), lib.index.read_whole().map(|w| !w), "the list itself was read whole");
}

#[test]
fn a_second_look_reads_the_saved_records_and_asks_for_none_again() {
    let t = T::new();
    t.put_small(4);
    let keep = Arc::new(MemStore::new());
    let first = t.library_on(&keep, 2_000);
    visited(&first);
    assert_eq!(4, checked(&first).rows.size());
    assert_eq!(4, keep.names().iter().filter(|n| n.starts_with("cloud-library/h/")).count(), "the records are on the phone, still sealed");
    t.rig.bucket.clear_requests();
    let again = t.library_on(&keep, 2_000);
    visited(&again);
    let c = checked(&again);
    assert_eq!((4, 4), (c.rows.size(), c.health.unlisted));
    assert_eq!(0, t.rig.head_reads().len(), "no record is asked for again");
    assert_eq!(1, t.rig.lists_of("o/"));
}

#[test]
fn a_restore_names_a_file_no_segment_holds_from_its_own_record_and_says_missing_only_for_what_the_bucket_does_not_hold() {
    let t = T::new();
    let es: Vec<Entry> = (1..=2).map(entry).collect();
    for e in &es {
        t.rig.put_object(e);
    }
    let list = LibraryRestoreList::new(t.library().index, false);
    assert_eq!(es[1].name, list.entry(&es[1].id).unwrap().unwrap().name);
    assert_eq!(Ok(None), list.entry(&id(99)), "every object was compared, and none has this id");
    assert_eq!(0, t.rig.writes());
}

#[test]
fn what_the_list_names_and_what_only_the_bucket_holds_are_one_list() {
    // Phone A stored its segment of three; phone B's two objects are there and its segment is not.
    let t = T::new();
    let a: Vec<Entry> = (1..=3).map(entry).collect();
    for e in &a {
        t.rig.put_object(e);
    }
    t.rig.put_segment(&name(1), &plain(1, &a, &[], &[]));
    let b: Vec<Entry> = (11..=12).map(|n| Entry { folder: "Pictures/B/".to_owned(), ..entry(n) }).collect();
    for e in &b {
        t.rig.put_object(e);
    }
    let lib = t.library();
    assert_eq!(a.iter().map(|e| e.id.clone()).collect::<HashSet<_>>(), ids(&visited(&lib).0));
    let c = checked(&lib);
    assert_eq!(a.iter().chain(&b).map(|e| e.id.clone()).collect::<HashSet<_>>(), ids(&c.rows));
    assert_eq!(2, c.health.unlisted);
    assert!(c.health.complete());
    assert_eq!("Pictures/B/", lib.index.entry(&b[0].id).unwrap().folder);
    // A full entry is read from its segment as before, with its hash.
    assert_eq!(a[0].sha256, lib.index.entry(&a[0].id).unwrap().sha256);
    assert_eq!(2, t.rig.head_reads().len(), "only the two no entry names are read");
}

#[test]
fn an_object_of_an_id_deleted_from_the_backup_is_not_unnamed_and_is_never_shown_from_its_own_record() {
    let t = T::new();
    for n in 1..=3 {
        t.rig.put_object(&entry(n));
    }
    let del = format!(r#"{{"v":2,"k":"del","id":"{}","at":500,"pa":900}}"#, id(1));
    t.rig.put_segment(&name(1), &plain(1, &[entry(1), entry(2)], &[], &[&del]));
    let lib = t.library();
    assert_eq!(HashSet::from([id(2)]), ids(&visited(&lib).0));
    let c = checked(&lib);
    assert_eq!(HashSet::from([id(2), id(3)]), ids(&c.rows), "the held object of the deleted id stays out");
    assert_eq!(LibraryHealth { objects: ObjectsCheck::Checked, unlisted: 1, ..LibraryHealth::default() }, c.health);
    assert_eq!(vec![format!("o/{}", id(3))], t.rig.head_reads(), "its record is not even read");
}

// ------------------------------------------------------------------------------------------------ bounds and failures

#[test]
fn many_unnamed_objects_are_read_a_bounded_number_a_look_and_the_list_is_complete_only_once_all_are_shown() {
    let t = T::new();
    let n = 2_300u32;
    t.put_small(n);
    let lib = t.library_on(&Arc::new(MemStore::new()), 1_000);
    visited(&lib);
    let progress = Mutex::new((0u32, 0u32));
    let first = lib.index.check_objects(false, &|d, total| *progress.lock().unwrap() = (d, total)).unwrap();
    assert_eq!(3, t.rig.lists_of("o/"), "three pages of 1,000 names");
    assert_eq!(1_000, first.rows.size());
    assert_eq!(LibraryHealth { objects: ObjectsCheck::Checked, unlisted: 1_000, hidden: 1_300, more_to_read: true, ..LibraryHealth::default() }, first.health);
    assert!(!first.health.complete(), "1,300 files of the bucket are not shown yet");
    assert_eq!((1_000, 1_000), *progress.lock().unwrap());
    assert_eq!(1_000, t.rig.head_reads().len());
    // The next looks go on from the saved records, a thousand more each.
    let second = checked(&lib);
    assert_eq!((2_000, 300), (second.rows.size(), second.health.hidden));
    let third = checked(&lib);
    assert_eq!(n, third.rows.size());
    assert_eq!(LibraryHealth { objects: ObjectsCheck::Checked, unlisted: n, ..LibraryHealth::default() }, third.health);
    assert!(third.health.complete());
    assert_eq!(n as usize, t.rig.head_reads().len(), "each record was asked for once");
    assert_eq!(0, t.rig.writes());
}

#[test]
fn a_listing_that_fails_part_way_is_a_partial_look_and_never_a_complete_list() {
    let t = T::new();
    t.put_small(1_200);
    t.rig.put_segment(&name(1), &plain(1, &[entry(5_000)], &[], &[]));
    let lib = t.library();
    assert_eq!(1, visited(&lib).0.size());
    // The second page of o/ does not come.
    let broken = Arc::new(AtomicBool::new(true));
    let b = broken.clone();
    t.rig.bucket.inject(100, busy(), move |s| b.load(Ordering::SeqCst) && is_object_list(s) && s.has("continuation-token"));
    let c = checked(&lib);
    assert_eq!(ObjectsCheck::Partial, c.health.objects);
    assert!(!c.health.complete());
    assert_eq!(1_000, c.health.hidden, "what the first page found unnamed is counted, and more may be");
    assert!(c.health.more_to_read);
    assert_eq!(1, c.rows.size(), "the rows stay what the list named");
    assert_eq!(t.clock.now_ms(), lib.cache.manifest().unwrap().unlisted_at_ms, "what was seen unnamed makes the backup's check due");
    // The bucket answers again: the same library completes its look.
    broken.store(false, Ordering::SeqCst);
    let again = checked(&lib);
    assert_eq!(1_201, again.rows.size());
    assert!(again.health.complete());
}

#[test]
fn a_record_that_cannot_be_read_now_leaves_its_file_out_and_the_list_incomplete() {
    let t = T::new();
    t.put_small(6);
    let lost = id(3);
    let key = format!("o/{lost}");
    t.rig.bucket.inject(100, busy(), move |s| s.method == Method::Get && s.key == key);
    let lib = t.library();
    visited(&lib);
    let c = checked(&lib);
    assert_eq!(ObjectsCheck::Partial, c.health.objects);
    assert!(!c.health.complete());
    assert!(c.health.hidden >= 1, "at least the file whose record did not come is counted as not shown");
    assert!(c.health.more_to_read, "a read failed: another look may show it");
    assert!(!ids(&c.rows).contains(&lost));
    assert_eq!(6, c.rows.size() + c.health.hidden);
}

#[test]
fn offline_or_on_mobile_data_nothing_is_asked_and_the_list_is_not_called_complete() {
    let t = T::new();
    t.put_small(2);
    let lib = t.library();
    visited(&lib);
    t.rig.bucket.clear_requests();
    for now in [Link::Metered, Link::Offline] {
        t.rig.link.set(now);
        let c = checked(&lib);
        assert_eq!(ObjectsCheck::Partial, c.health.objects);
        assert!(!c.health.complete());
    }
    assert!(t.rig.bucket.requests().is_empty(), "no request without a network the visit may use");
    t.rig.link.set(Link::Metered);
    assert!(lib.index.check_objects(true, &|_, _| {}).unwrap().health.complete(), "the visit's tap for mobile data is the look's too");
}

#[test]
fn objects_that_are_not_ours_or_do_not_open_are_left_alone_and_do_not_keep_the_list_incomplete() {
    let t = T::new();
    let real = t.rig.put_object(&Entry { size: 40, sha256: None, ..entry(1) });
    // A stray name, an object too short to be an original, one of another key, and one whose record names another object.
    t.rig.put("o/notes.txt", &[0; 5000]);
    t.rig.put(&format!("o/{}", id(2)), &[0; 100]);
    t.rig.put(&format!("o/{}", id(3)), &[9; 5000]);
    t.rig.put(&format!("o/{}", id(4)), &t.rig.object(&format!("o/{real}")));
    let lib = t.library();
    visited(&lib);
    let c = checked(&lib);
    assert_eq!(HashSet::from([real.clone()]), ids(&c.rows));
    assert_eq!(LibraryHealth { objects: ObjectsCheck::Checked, unlisted: 1, ..LibraryHealth::default() }, c.health);
    let read: HashSet<String> = t.rig.head_reads().into_iter().collect();
    assert_eq!(HashSet::from([format!("o/{real}"), format!("o/{}", id(3)), format!("o/{}", id(4))]), read, "the stray and the short one are not read at all");
    assert_eq!(0, lib.cache.manifest().unwrap().unlisted_at_ms - t.clock.now_ms(), "one file is shown from its record: the backup's check is due");
}

#[test]
fn a_saved_part_of_the_list_that_is_gone_when_the_look_merges_again_never_leaves_the_list_complete() {
    let t = T::new();
    // One segment names three files; two more objects are in no segment.
    let named: Vec<Entry> = (1..=3).map(small).collect();
    t.put_small(5);
    t.rig.put_segment(&name(1), &plain(1, &named, &[], &[]));
    let lib = t.library();
    assert_eq!(named.iter().map(|e| e.id.clone()).collect::<HashSet<_>>(), ids(&visited(&lib).0));
    // Another reader's whole listing (a restore's, the duplicate check's) or a store error takes the saved copy before the
    // look merges again.
    lib.cache.drop_copy(&name(1));
    let c = checked(&lib);
    assert!(!c.health.complete(), "three files the look counted as named are not in the rows");
    assert_eq!(ObjectsCheck::Partial, c.health.objects);
    assert!(c.health.damaged());
}

#[test]
fn one_part_of_the_list_lost_while_another_becomes_readable_is_still_a_look_that_lost_files() {
    let t = T::new();
    // S1 names three files, S2 two more; two objects are in no segment. At the visit S2 does not open (its bytes are damaged).
    let s1: Vec<Entry> = (1..=3).map(small).collect();
    let s2: Vec<Entry> = (4..=5).map(small).collect();
    t.put_small(7);
    t.rig.put_segment(&name(1), &plain(1, &s1, &[], &[]));
    let good = t.rig.sealed_segment(&name(2), &plain(2, &s2, &[], &[]));
    let mut bad = good.clone();
    *bad.last_mut().unwrap() = bad.last().unwrap().wrapping_add(1);
    t.rig.put(&format!("x/{}", name(2)), &bad);
    let lib = t.library();
    let (rows, health) = visited(&lib);
    assert_eq!(s1.iter().map(|e| e.id.clone()).collect::<HashSet<_>>(), ids(&rows));
    assert_eq!(1, health.unreadable);
    // Before the look merges again the saved copy of S2 is whole and the one of S1 is gone: one part cannot be read, as
    // before, and it is another one.
    assert!(lib.cache.save(&name(2), &good));
    lib.cache.drop_copy(&name(1));
    let c = checked(&lib);
    assert!(!s1.iter().any(|e| ids(&c.rows).contains(&e.id)), "the three files of S1 are not in the rows");
    assert_eq!(1, c.health.unreadable, "the count of unreadable parts did not change, the files did");
    assert_eq!(ObjectsCheck::Partial, c.health.objects);
    assert!(!c.health.complete());
}

#[test]
fn a_not_found_that_does_not_say_the_key_is_gone_is_a_failed_read_and_only_no_such_key_is_an_object_that_went() {
    let t = T::new();
    t.put_small(3);
    let one = id(2);
    let how = Arc::new(Mutex::new("bare"));
    let (h1, h2, k1, k2) = (how.clone(), how.clone(), format!("o/{one}"), format!("o/{one}"));
    t.rig.bucket.inject(100, bare_404(), move |s| *h1.lock().unwrap() == "bare" && s.method == Method::Get && s.key == k1);
    t.rig.bucket.inject(100, Fault::status(404, "NoSuchKey"), move |s| *h2.lock().unwrap() == "gone" && s.method == Method::Get && s.key == k2);
    let lib = t.library();
    visited(&lib);
    let bare = checked(&lib);
    assert_eq!(ObjectsCheck::Partial, bare.health.objects, "a 404 a proxy or a gateway made says nothing of the object");
    assert!(!bare.health.complete());
    assert!(!ids(&bare.rows).contains(&one));
    // The bucket itself says the key is not there: deleted since the listing, nothing to show.
    *how.lock().unwrap() = "gone";
    let gone = checked(&lib);
    assert_eq!(ObjectsCheck::Checked, gone.health.objects);
    assert_eq!(2, gone.rows.size());
    *how.lock().unwrap() = "there";
    assert_eq!(3, checked(&lib).rows.size());
}

#[test]
fn a_record_answered_with_the_whole_object_or_another_range_is_a_failed_read_not_an_object_left_alone() {
    let t = T::new();
    t.put_small(3);
    let keys: Vec<String> = (1..=3).map(|n| format!("o/{}", id(n))).collect();
    let stars = keys.clone();
    let bads: Vec<Box<dyn Fn(&LibRig)>> = vec![
        Box::new(|r| r.bucket.quirks(|q| q.ignores_range = true)),
        Box::new(|r| r.bucket.quirks(|q| q.range_shift = 1)),
        Box::new(move |r| r.bucket.quirks(|q| q.content_range_totals = stars.iter().map(|k| (k.clone(), "*".to_owned())).collect())),
    ];
    for bad in &bads {
        let lib = t.library();
        visited(&lib);
        bad(&t.rig);
        let c = checked(&lib);
        assert_eq!(ObjectsCheck::Partial, c.health.objects, "an answer that is not the range asked says nothing of the object");
        assert!(!c.health.complete());
        assert_eq!(3, c.rows.size() + c.health.hidden);
        t.rig.bucket.quirks(|q| {
            q.ignores_range = false;
            q.range_shift = 0;
            q.content_range_totals.clear();
        });
    }
    // An object of another length than the listing says is that object's damage: left alone, and the look is whole.
    t.rig.bucket.quirks(|q| q.content_range_total_shift = 7);
    let lib = t.library();
    visited(&lib);
    let c = checked(&lib);
    assert_eq!(ObjectsCheck::Checked, c.health.objects);
    assert_eq!(0, c.rows.size());
}

#[test]
fn a_listing_of_objects_that_goes_round_or_sends_a_token_too_long_is_cut_and_the_partial_look_says_so() {
    let t = T::new();
    t.put_small(1_500);
    // A token seen before is not sent again, one too long is not sent at all, and pages that never end stop at the cap.
    let cases: Vec<(usize, Box<dyn Fn(&LibRig)>)> = vec![
        (2, Box::new(|r| r.bucket.quirks(|q| q.list_goes_round = true))),
        (1, Box::new(|r| r.bucket.quirks(|q| q.list_token_padding = 2 * MAX_TOKEN))),
        (MAX_OBJECT_PAGES as usize, Box::new(|r| r.bucket.quirks(|q| q.list_empty_forever = true))),
    ];
    for (pages, bad) in &cases {
        let lib = t.library_on(&Arc::new(MemStore::new()), 0);
        visited(&lib);
        t.rig.bucket.clear_requests();
        bad(&t.rig);
        let c = checked(&lib);
        assert_eq!(ObjectsCheck::Partial, c.health.objects);
        assert!(!c.health.complete());
        assert_eq!(*pages, t.rig.lists_of("o/"));
        t.rig.bucket.quirks(|q| {
            q.list_goes_round = false;
            q.list_token_padding = 0;
            q.list_empty_forever = false;
        });
    }
}

#[test]
fn unnamed_objects_past_the_names_one_look_keeps_are_counted_as_not_shown() {
    let t = T::new();
    // The same bytes under many names: nothing is read of them here (no record a look), only the listing counts.
    let one = vec![0u8; HEAD as usize + 32];
    let n = MAX_UNLISTED + 150;
    t.rig.bucket.load((1..=n as u32).map(|k| (format!("o/{}", id(k)), one.clone())));
    let lib = t.library_on(&Arc::new(MemStore::new()), 0);
    visited(&lib);
    let c = checked(&lib);
    assert_eq!(n as u32, c.health.hidden, "every unnamed object is counted, the ones past the cap too");
    assert!(!c.health.complete());
    assert!(!c.health.more_to_read, "a phone that keeps no record would read the same ones again");
}

#[test]
fn past_the_names_one_look_keeps_every_kept_record_is_shown_and_no_further_look_is_offered() {
    let t = T::new();
    let n = MAX_UNLISTED as u32 + 150;
    t.put_small(n);
    let lib = t.library_on(&Arc::new(MemStore::new()), 8_000);
    visited(&lib);
    let first = checked(&lib);
    assert_eq!(8_000, first.rows.size());
    assert!(first.health.more_to_read, "records were kept: the next look goes on");
    assert!(checked(&lib).health.more_to_read);
    let third = checked(&lib);
    assert_eq!(MAX_UNLISTED as u32, third.rows.size());
    assert_eq!(LibraryHealth { objects: ObjectsCheck::Checked, unlisted: MAX_UNLISTED as u32, hidden: 150, ..LibraryHealth::default() }, third.health);
    assert!(!third.health.more_to_read, "the 150 past the cap are never read by a look");
    assert!(!third.health.complete());
    t.rig.bucket.clear_requests();
    checked(&lib);
    assert_eq!(0, t.rig.head_reads().len(), "and a further look reads no record again");
}

#[test]
fn a_look_before_any_visit_or_after_the_screen_was_left_or_the_read_was_stopped_answers_nothing() {
    let t = T::new();
    t.put_small(2);
    let lib = t.library();
    assert!(lib.index.check_objects(false, &|_, _| {}).is_none());
    visited(&lib);
    // A read stopped since it began (a new read, Clear) ends its look too; a later look of its own runs.
    let mark = lib.index.stop_mark();
    lib.index.stop_read();
    assert!(lib.index.check_objects_since(mark, false, &|_, _| {}).is_none());
    assert!(t.rig.bucket.requests().iter().all(|s| !is_object_list(s)), "a stopped look asks nothing");
    assert_eq!(2, checked(&lib).rows.size());
    lib.reader.close();
    assert!(lib.index.check_objects(false, &|_, _| {}).is_none());
}

// ------------------------------------------------------------------------------------------------ what the look leaves behind

#[test]
fn the_time_unnamed_files_were_seen_outlives_the_next_visit_and_goes_once_every_object_is_named() {
    let t = T::new();
    let es: Vec<Entry> = (1..=2).map(small).collect();
    t.put_small(2);
    let keep = Arc::new(MemStore::new());
    let lib = t.library_on(&keep, 2_000);
    visited(&lib);
    assert_eq!(0, lib.cache.manifest().unwrap().unlisted_at_ms);
    checked(&lib);
    let seen_at = t.clock.now_ms();
    assert_eq!(seen_at, lib.cache.manifest().unwrap().unlisted_at_ms);
    // A visit writes the listing again: the note a backup run reads is not lost with it.
    t.clock.advance(60_000);
    visited(&lib);
    assert_eq!(seen_at, lib.cache.manifest().unwrap().unlisted_at_ms);
    // The backup's check wrote the entries: nothing is unnamed, the note goes and so do the kept records.
    t.rig.put_segment(&name(1), &plain(1, &es, &[], &[]));
    let after = t.library_on(&keep, 2_000);
    visited(&after);
    let c = checked(&after);
    assert_eq!((0, true), (c.health.unlisted, c.health.complete()));
    assert_eq!(0, after.cache.manifest().unwrap().unlisted_at_ms);
    assert!(!keep.names().iter().any(|n| n.starts_with("cloud-library/h/")), "a record of a file the list names now is not kept");
}

#[test]
fn what_a_visit_on_mobile_data_weighs_counts_the_listing_of_the_objects_and_what_it_fetched_is_told() {
    let t = T::new();
    t.rig.fill(2, 3, 1);
    let lib = t.library();
    visited(&lib);
    let sealed: u64 = (1..=2).map(|n| t.rig.object(&format!("x/{}", name(n))).len() as u64).sum();
    assert_eq!(sealed, lib.index.fetched_bytes(), "the segments it had no saved copy of");
    assert_eq!(Some(HashSet::from([name(1), name(2)])), lib.index.segment_names());
    assert_eq!((Some(true), false), (lib.index.read_whole(), lib.index.format2_lines()));
    visited(&lib);
    assert_eq!(0, lib.index.fetched_bytes(), "a second visit fetched nothing");
    // A part that does not open: the list read last is not all of the bucket's list.
    t.rig.put(&format!("x/{}", name(3)), &[7; 64]);
    visited(&lib);
    assert_eq!(Some(false), lib.index.read_whole());
}
