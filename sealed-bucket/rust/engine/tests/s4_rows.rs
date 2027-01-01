//! Kotlin `LibraryContentsTest` and `LibraryRestoreListTest`: the run-side readers of the library's index; and the library half of
//! `CloudLibraryApiTest`.

use gcb_engine::backup::content_ids::ContentSource;
use gcb_engine::error::{CloudWhy, OpenWhy};
use gcb_engine::library::index::{EntryError, LibraryIndex};
use gcb_engine::library::reader::CloudReader;
use gcb_engine::library::rows::{LibraryContents, LibraryHealth, LibraryRestoreList, LibraryRows, ListError, Marks};
use gcb_engine::library::segments::SegmentCache;
use gcb_engine::ports::{Link, Method, NoLog, Store};
use gcb_engine::testkit::s4::{entry, id, name, plain, sha, LibRig, TRIES};
use gcb_engine::testkit::{Fault, ManualClock, MemStore};
use gcb_core::index::Entry;
use gcb_engine::library::merge::build;
use std::collections::{BTreeMap, HashSet};
use std::sync::{Arc, Mutex};
use std::time::Instant;

struct T {
    rig: LibRig,
    keep: Arc<MemStore>,
    reader: Arc<CloudReader>,
}

impl T {
    fn new() -> T {
        let rig = LibRig::new();
        let reader = rig.reader();
        T { rig, keep: Arc::new(MemStore::new()), reader }
    }

    fn index_of(&self, reader: Arc<CloudReader>) -> LibraryIndex {
        let cache = Arc::new(SegmentCache::new(self.keep.clone(), &reader.stamp, Arc::new(NoLog)));
        LibraryIndex::new(reader, cache, Marks::None, Arc::new(ManualClock::new(10)), Arc::new(NoLog))
    }

    fn index(&self) -> LibraryIndex {
        self.index_of(self.reader.clone())
    }

    fn contents(&self) -> LibraryContents {
        LibraryContents::new(self.index_of(self.rig.reader()), Arc::new(NoLog))
    }

    fn gets(&self) -> Vec<String> {
        self.rig.bucket.requests().into_iter().filter(|s| s.method == Method::Get && s.key.starts_with("x/")).map(|s| s.key).collect()
    }
}

fn e(n: u32, at: i64, hash: Option<&str>) -> gcb_core::index::Entry {
    let mut x = entry(n);
    x.at_ms = at;
    x.sha256 = hash.map(sha);
    x
}

fn h(n: u32) -> String {
    format!("h{n}")
}

#[test]
fn every_hash_is_the_one_the_index_merge_of_version_one_keeps() {
    let t = T::new();
    let mut rebuilt5 = e(5, 5, None);
    rebuilt5.rebuilt = true;
    let mut same6 = e(6, 6, Some(&h(6)));
    same6.name = "IMG_same.jpg".into();
    let mut same7 = e(7, 7, Some(&h(7)));
    same7.name = "IMG_same.jpg".into();
    t.rig.put_segment(&name(1), &plain(1, &[e(1, 1, Some(&h(1))), e(2, 2, None), e(3, 5, Some("old 3")), e(4, 4, Some(&h(4))), rebuilt5, same6, same7], &[], &[]));
    let mut rebuilt4 = e(4, 70, None);
    rebuilt4.rebuilt = true;
    t.rig.put_segment(&name(2), &plain(2, &[e(1, 50, None), e(3, 9, Some("new 3")), e(5, 60, Some(&h(5))), rebuilt4], &[], &[]));
    t.rig.put_segment(&name(3), &plain(3, &[e(8, 8, Some(&h(8)))], &[], &[]));
    t.rig.put_segment(&name(4), &plain(4, &[e(9, 9, Some(&h(9)))], &[3], &[]));
    let map = t.contents().read().unwrap();
    // Two copies of one file (same folder and name, other ids) are both objects with bytes: both are found.
    let want = [(1, h(1)), (3, "new 3".to_owned()), (4, h(4)), (5, h(5)), (6, h(6)), (7, h(7)), (9, h(9))];
    assert_eq!(want.len(), map.len(), "one map entry for each hashed entry of the merge, and no other");
    for (n, text) in want {
        assert_eq!(vec![(id(n), 1000 + u64::from(n))], map.holders(&sha(&text)), "file {n}");
    }
    assert!(map.holders(&sha("old 3")).is_empty());
    assert!(map.holders(&sha("h2")).is_empty(), "an entry with no hash is not there");
    assert!(map.holders(&sha("h8")).is_empty(), "a replaced segment's entry is not there");
}

#[test]
fn a_second_run_fetches_only_the_segments_that_are_new_and_each_read_closes_its_session() {
    let t = T::new();
    for k in 1..=5 {
        t.rig.put_segment(&name(k), &plain(k, &[entry(k)], &[], &[]));
    }
    assert_eq!(5, t.contents().read().unwrap().len());
    assert_eq!(5, t.gets().len());
    t.rig.bucket.clear_requests();
    assert_eq!(5, t.contents().read().unwrap().len());
    assert_eq!(0, t.gets().len(), "the saved copies answer");
    t.rig.put_segment(&name(6), &plain(6, &[entry(6)], &[], &[]));
    t.rig.bucket.clear_requests();
    assert_eq!(6, t.contents().read().unwrap().len());
    assert_eq!(vec![format!("x/{}", name(6))], t.gets());
    let reader = t.rig.reader();
    LibraryContents::new(t.index_of(reader.clone()), Arc::new(NoLog)).read();
    assert!(reader.closed(), "the session is closed once it is read");
}

#[test]
fn a_rebuilt_entry_that_carries_a_hash_is_never_a_holder_a_file_is_skipped_against() {
    let t = T::new();
    // An entry made again from an object's block, whose line carries a hash all the same: nothing read those bytes.
    let mut again = e(2, 5, Some("two"));
    again.rebuilt = true;
    t.rig.put_segment(&name(1), &plain(1, &[e(1, 5, Some("one")), again], &[], &[]));
    let map = t.contents().read().unwrap();
    assert_eq!(1, map.len());
    assert!(map.holders(&sha("two")).is_empty(), "no file is skipped against it");
    assert_eq!(vec![(id(1), entry(1).size)], map.holders(&sha("one")));
}

#[test]
fn a_closed_session_or_a_bucket_that_refuses_gives_no_map() {
    let t = T::new();
    t.rig.put_segment(&name(1), &plain(1, &[entry(1)], &[], &[]));
    let reader = t.rig.reader();
    reader.close();
    assert!(LibraryContents::new(t.index_of(reader), Arc::new(NoLog)).read().is_none());
    let other: [u8; 32] = core::array::from_fn(|i| i as u8 + 90);
    t.rig.put("k", &gcb_core::container::seal_key_object(&t.rig.code, &other).unwrap());
    assert!(t.contents().read().is_none());
}

fn fill(t: &T) {
    t.rig.fill(3, 3, 1);
}

fn not_decided(list: &LibraryRestoreList, id: &str) {
    match list.entry(id) {
        Err(ListError::Closed) => panic!("a pause, not a stop"),
        Err(_) => {}
        Ok(e) => panic!("an id a list that is not whole does not name must not read as missing: {e:?}"),
    }
}

#[test]
fn a_list_read_whole_names_what_it_holds_and_says_missing_for_the_rest() {
    let t = T::new();
    fill(&t);
    let list = LibraryRestoreList::new(t.index(), false);
    assert_eq!("IMG_4.jpg", list.entry(&id(4)).unwrap().unwrap().name);
    assert_eq!(Ok(None), list.entry(&id(99)), "not in a whole list: missing");
    assert_eq!(1, t.rig.lists_of("x/"), "the bucket's list is read once a run");
    assert_eq!(1, t.rig.lists_of("o/"), "and its objects are listed once, to compare");
    assert_eq!(0, t.rig.writes());
}

#[test]
fn a_file_of_a_part_that_does_not_open_is_named_from_its_own_record_and_never_said_missing() {
    let t = T::new();
    fill(&t);
    // Part 2 (files 4 to 6) does not open; their objects are in the bucket.
    t.rig.put(&format!("x/{}", name(2)), &[7; 64]);
    for n in 4..=6 {
        t.rig.put_object(&entry(n));
    }
    let list = LibraryRestoreList::new(t.index(), false);
    assert_eq!("IMG_1.jpg", list.entry(&id(1)).unwrap().unwrap().name);
    assert_eq!("IMG_4.jpg", list.entry(&id(4)).unwrap().unwrap().name, "from the object's own block");
    assert_eq!(Ok(None), list.entry(&id(99)), "every object was compared and none has this id: it is missing, whatever the damaged part named");
}

#[test]
fn while_the_buckets_objects_cannot_be_compared_nothing_is_said_missing() {
    let t = T::new();
    fill(&t);
    t.rig.put(&format!("x/{}", name(2)), &[7; 64]);
    for n in 4..=6 {
        t.rig.put_object(&entry(n));
    }
    // The listing of o/ does not come: what the damaged part named cannot be told from what is gone.
    t.rig.bucket.inject(100, Fault::status(503, "SlowDown"), |s| s.method == Method::Get && s.key.is_empty() && s.param("prefix").is_some_and(|p| p.starts_with('o')));
    let list = LibraryRestoreList::new(t.index(), false);
    assert_eq!("IMG_1.jpg", list.entry(&id(1)).unwrap().unwrap().name);
    not_decided(&list, &id(4));
    not_decided(&list, &id(99));
}

#[test]
fn a_bucket_that_does_not_answer_serves_the_saved_list_and_decides_nothing_missing() {
    let t = T::new();
    fill(&t);
    t.index().visit(false, &|_, _| {}, None);
    t.rig.bucket.inject(10, Fault::status(503, "SlowDown"), |s| s.method == Method::Get && s.key.is_empty() && s.has("list-type"));
    let list = LibraryRestoreList::new(t.index(), false);
    assert_eq!("IMG_8.jpg", list.entry(&id(8)).unwrap().unwrap().name);
    assert_eq!(Err(ListError::Network(OpenWhy::Unreachable)), list.entry(&id(99)));
}

#[test]
fn on_mobile_data_the_list_is_read_only_when_this_restore_allowed_it() {
    let t = T::new();
    fill(&t);
    t.rig.link.set(Link::Metered);
    assert_eq!(Err(ListError::Network(OpenWhy::NeedsMetered)), LibraryRestoreList::new(t.index(), false).entry(&id(1)));
    assert!(t.rig.bucket.requests().is_empty(), "nothing asked on mobile data without the restore's switch");
    assert_eq!("IMG_1.jpg", LibraryRestoreList::new(t.index(), true).entry(&id(1)).unwrap().unwrap().name);
}

#[test]
fn a_refusal_stops_with_its_reason_and_a_list_the_network_withholds_pauses_for_the_network() {
    let t = T::new();
    fill(&t);
    t.rig.bucket.set_allowed(false);
    assert_eq!(Err(ListError::Refused(CloudWhy::NotAllowed)), LibraryRestoreList::new(t.index_of(t.rig.reader()), false).entry(&id(1)));
    t.rig.bucket.set_allowed(true);
    for (now, why) in [(Link::Offline, OpenWhy::Offline), (Link::Metered, OpenWhy::NeedsMetered)] {
        t.rig.link.set(now);
        assert_eq!(Err(ListError::Network(why)), LibraryRestoreList::new(t.index(), false).entry(&id(1)));
    }
    t.rig.link.set(Link::Unmetered);
    t.rig.bucket.inject(TRIES, Fault::status(503, "SlowDown"), |s| s.method == Method::Get && s.key.is_empty() && s.has("list-type"));
    assert_eq!(Err(ListError::Network(OpenWhy::Unreachable)), LibraryRestoreList::new(t.index(), false).entry(&id(1)));
    t.index().visit(false, &|_, _| {}, None);
    t.rig.link.set(Link::Offline);
    assert_eq!(Err(ListError::Network(OpenWhy::Offline)), LibraryRestoreList::new(t.index(), false).entry(&id(99)), "not whole: nothing decided");
}

#[test]
fn a_closed_session_is_the_runs_stop() {
    let t = T::new();
    fill(&t);
    let list = LibraryRestoreList::new(t.index(), false);
    t.reader.close();
    assert_eq!(Err(ListError::Closed), list.entry(&id(1)));
}

#[test]
fn a_saved_part_that_went_after_the_list_was_read_never_says_missing_and_is_read_again_once_it_is_back() {
    let t = T::new();
    fill(&t);
    let index = t.index();
    let list = LibraryRestoreList::new(t.index(), false);
    assert_eq!("IMG_1.jpg", list.entry(&id(1)).unwrap().unwrap().name);
    index.visit(false, &|_, _| {}, None);
    let part = format!("cloud-library/x/{}", name(2));
    let bytes = t.keep.get(&part).unwrap();
    // "Clear saved copies" on the library screen while the restore runs: the screen's own index over the same store.
    t.index().clear();
    assert!(t.keep.get(&part).is_none());
    not_decided(&list, &id(4));
    not_decided(&list, &id(7));
    assert_eq!(None, index.entry(&id(5)), "a screen gets nothing for it now");
    t.keep.replace(part, bytes).unwrap();
    assert_eq!("IMG_5.jpg", index.entry(&id(5)).unwrap().name, "nothing was remembered for the part that could not be read");
    assert_eq!("IMG_4.jpg", list.entry(&id(4)).unwrap().unwrap().name);
}

#[test]
fn with_the_part_of_the_newest_write_or_of_the_hash_gone_no_older_or_hashless_entry_is_handed_out() {
    let t = T::new();
    t.rig.put_segment(&name(1), &plain(1, &[e(1, 1, Some("h1"))], &[], &[]));
    let mut edited = e(1, 2, None);
    edited.name = "IMG_1 edited.jpg".into();
    t.rig.put_segment(&name(2), &plain(2, &[edited], &[], &[]));
    let whole = LibraryRestoreList::new(t.index(), false).entry(&id(1)).unwrap().unwrap();
    assert_eq!(("IMG_1 edited.jpg".to_owned(), Some(sha("h1"))), (whole.name.clone(), whole.sha256.clone()), "the newest write, with the hash of the older one");
    for gone in [2, 1] {
        let fresh = t.index();
        fresh.visit(false, &|_, _| {}, None);
        let part = format!("cloud-library/x/{}", name(gone));
        let bytes = t.keep.get(&part).unwrap();
        t.keep.delete(part.clone()).unwrap();
        assert_eq!(Err(EntryError::Unreadable), fresh.entry_or_err(&id(1)), "part {gone} gone: nothing may be handed out for the file");
        t.keep.replace(part, bytes).unwrap();
        assert_eq!(Ok(Some(whole.clone())), fresh.entry_or_err(&id(1)));
    }
    let changed = t.index();
    changed.visit(false, &|_, _| {}, None);
    t.keep.replace(format!("cloud-library/x/{}", name(2)), t.rig.sealed_segment(&name(2), &plain(2, &[entry(9)], &[], &[]))).unwrap();
    assert_eq!(Err(EntryError::Unreadable), changed.entry_or_err(&id(1)), "a part that no longer names the file");
    assert_eq!(Err(EntryError::NoList), t.index().entry_or_err(&id(1)), "no list read yet: nothing is decided");
}

#[test]
fn a_session_closed_after_the_list_was_read_is_the_runs_stop_never_missing() {
    let t = T::new();
    fill(&t);
    let list = LibraryRestoreList::new(t.index(), false);
    assert_eq!("IMG_1.jpg", list.entry(&id(1)).unwrap().unwrap().name);
    t.reader.close();
    assert_eq!(Err(ListError::Closed), list.entry(&id(4)));
}

#[test]
fn a_selections_look_ups_open_each_segment_once() {
    let t = T::new();
    t.rig.fill(4, 3, 1);
    let index = t.index();
    index.visit(false, &|_, _| {}, None);
    let before = index.segments_parsed();
    for n in 1..=12 {
        assert_eq!(format!("IMG_{n}.jpg"), index.entry(&id(n)).unwrap().name);
    }
    assert_eq!(4, index.segments_parsed() - before, "12 names from 4 segments");
    index.visit(false, &|_, _| {}, None);
    index.entry(&id(1));
    assert_eq!(5, index.segments_parsed() - before, "a new list is a new snapshot");
}

#[test]
fn a_list_is_complete_only_once_every_object_was_compared_and_none_is_left_out() {
    use gcb_engine::library::rows::ObjectsCheck;
    let checked = LibraryHealth { objects: ObjectsCheck::Checked, ..LibraryHealth::default() };
    assert!(checked.complete());
    // A damaged part of the list does not take it away once every object is named.
    assert!(LibraryHealth { unreadable: 1, gaps: 1, bad_lines: 1, lost: 3, key_object_missing: true, ..checked }.complete());
    assert!(LibraryHealth { unreadable: 1, ..checked }.damaged() && LibraryHealth { gaps: 1, ..checked }.damaged() && LibraryHealth { bad_lines: 1, ..checked }.damaged());
    assert!(!checked.damaged() && !LibraryHealth { lost: 3, key_object_missing: true, damaged_deletes: 1, ..checked }.damaged());
    // A look that was not made, is going on, or was not finished, or that left files out, always does.
    for objects in [ObjectsCheck::NotChecked, ObjectsCheck::Checking, ObjectsCheck::Partial] {
        assert!(!LibraryHealth { objects, ..LibraryHealth::default() }.complete(), "{objects:?}");
    }
    assert!(!LibraryHealth { hidden: 1, ..checked }.complete());
    assert!(LibraryHealth { unlisted: 4, ..checked }.complete());
    assert_eq!(ObjectsCheck::NotChecked, LibraryHealth::default().objects);
    assert_eq!((0, 0, 0), (LibraryRows::empty().size(), LibraryRows::empty().entry_count(), LibraryRows::empty().entry_bytes()));
}

/// Kotlin `IndexMergeTest`'s speed case, here because nothing under `engine/src` reads a clock.
#[test]
fn a_million_looks_at_a_hundred_thousand_rows_in_five_thousand_folders_are_quick_and_small() {
    let (n, folders) = (100_000u32, 5_000u32);
    let segs: BTreeMap<String, Vec<u8>> = (0..n / 256 + 1)
        .map(|s| {
            let es: Vec<Entry> = (s * 256..n.min((s + 1) * 256))
                .map(|i| {
                    let mut x = entry(i + 1);
                    (x.folder, x.taken_ms) = (format!("Folder {}/", i % folders), 1_000 + i64::from(i));
                    x
                })
                .collect();
            (name(s + 1), plain(s + 1, &es, &[], &[]))
        })
        .collect();
    let names: Vec<String> = segs.keys().cloned().collect();
    let current: Arc<Mutex<Arc<HashSet<String>>>> = Arc::new(Mutex::new(Arc::new(HashSet::from(["Folder 7/".to_owned()]))));
    let cur = current.clone();
    let marks = Marks::Set(Arc::new(move || cur.lock().unwrap().clone()));
    let rows = build(&names, &|k| segs.get(k).cloned(), 0, &HashSet::new(), marks, &|| true).unwrap().rows;
    assert_eq!(n, rows.size());
    assert!(rows.memory_bytes() < 16 * 1024 * 1024, "the rows weigh {} bytes", rows.memory_bytes());
    let started = Instant::now();
    let mut private = 0;
    for _ in 0..10 {
        for i in 0..n {
            if rows.is_private(i) {
                private += 1;
            }
        }
    }
    assert_eq!(10 * n / folders, private);
    assert!(started.elapsed().as_millis() < 4_000, "a million looks took {:?}", started.elapsed());
    *current.lock().unwrap() = Arc::new(HashSet::from(["Folder 7/".to_owned(), "Folder 8/".to_owned()]));
    assert_eq!(2 * n / folders, (0..n).filter(|i| rows.is_private(*i)).count() as u32);
}
