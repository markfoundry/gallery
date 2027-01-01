//! Kotlin `LibraryObjectsCheckTest`'s drill and its neighbours, over the real target, client and library index: a lost
//! segment is seen at once by the library, shown whole from the objects' own records, and written back by the next backup
//! run, whose own check the library's note makes due; with no damage left once every object has an entry.

mod common;

use common::s3::Cloud;
use gcb_engine::backup::target::{BucketBackupTarget, KeyedTarget};
use gcb_engine::library::index::{LibraryIndex, Visit};
use gcb_engine::library::reader::{CloudReader, ReaderParts};
use gcb_engine::library::rows::{LibraryRows, Marks, ObjectsCheck};
use gcb_engine::library::segments::SegmentCache;
use gcb_engine::ports::{BackupSource, Clock, Link, LinkSource, Method, NoLog, Store};
use gcb_engine::testkit::s4::mem_reads;
use gcb_engine::testkit::Seen;
use std::collections::HashSet;
use std::sync::Arc;
use zeroize::Zeroizing;

struct Wifi;

impl LinkSource for Wifi {
    fn link(&self) -> Link {
        Link::Unmetered
    }
}

/// The library's saved list of this destination on this phone: the run's own `keep`, as `Repository` gives both.
fn cache(c: &Cloud) -> Arc<SegmentCache> {
    Arc::new(SegmentCache::new(c.keep.clone() as Arc<dyn Store>, &c.stamp, Arc::new(NoLog)))
}

fn library(c: &Cloud) -> (LibraryIndex, Arc<CloudReader>) {
    let reader = CloudReader::new(ReaderParts {
        make: mem_reads(&c.bucket, ""),
        master: Zeroizing::new(c.master),
        code: Zeroizing::new(c.code),
        stamp: c.stamp.clone(),
        target_id: c.target_id.clone(),
        link: Arc::new(Wifi),
        lost_ids: HashSet::new(),
        log: Arc::new(NoLog),
    });
    (LibraryIndex::new(reader.clone(), cache(c), Marks::None, c.clock.clone(), Arc::new(NoLog)), reader)
}

fn visited(i: &LibraryIndex) -> LibraryRows {
    match i.visit(false, &|_, _| {}, None) {
        Visit::Done { rows, .. } => rows,
        other => panic!("not done: {other:?}"),
    }
}

fn ids(rows: &LibraryRows) -> HashSet<String> {
    (0..rows.size()).map(|i| rows.id(i)).collect()
}

/// A target told when the library last saw files no segment names, as `Repository` makes it.
fn target(c: &Cloud) -> BucketBackupTarget {
    let saved = cache(c);
    c.target().with_unlisted_at(Arc::new(move || saved.manifest().map_or(0, |m| m.unlisted_at_ms)))
}

fn is_object_list(s: &Seen) -> bool {
    s.method == Method::Get && s.key.is_empty() && s.has("list-type") && s.param("prefix").is_some_and(|p| p.starts_with('o'))
}

fn seq_of(c: &Cloud, key: &str) -> u32 {
    let id = gcb_engine::backup::journal::segment_id_hex(key.strip_prefix("x/").unwrap()).unwrap();
    let plain = gcb_core::container::open_small(&c.master, gcb_core::format::KIND_INDEX, &id, &c.object(key)).unwrap();
    gcb_engine::entry::parse_segment(&plain).unwrap().seq
}

#[test]
fn a_lost_newest_segment_is_seen_at_once_shown_whole_and_written_back_by_the_next_backup_run_with_no_damage_left() {
    let c = Cloud::new();
    // 12 files in three segments of four.
    let sources: Vec<BackupSource> = (1..=12).map(|i| c.phone.add(i, 2000 + i as usize)).collect();
    for part in sources.chunks(4) {
        c.run(&c.target(), part);
        c.later(60_000);
    }
    assert_eq!(3, c.segments().len());
    // The middle one goes (a gap) and so does the newest (no gap says it was there).
    let doomed: Vec<String> = c.segments().into_iter().filter(|k| seq_of(&c, k) != 1).collect();
    assert_eq!(2, doomed.len());
    for k in &doomed {
        c.bucket.remove(k);
    }

    let (lib, reader) = library(&c);
    assert_eq!(4, visited(&lib).size(), "the list names four of the twelve");
    let checked = lib.check_objects(false, &|_, _| {}).unwrap();
    assert_eq!(sources.iter().map(|s| c.id_of(s)).collect::<HashSet<_>>(), ids(&checked.rows));
    assert_eq!((8, ObjectsCheck::Checked), (checked.health.unlisted, checked.health.objects));
    assert!(checked.health.complete());
    reader.close();

    // The next backup run, a minute later: its own check was made three runs ago and is not due for a week. The library's
    // note makes it due now.
    assert_eq!(c.clock.now_ms(), cache(&c).manifest().unwrap().unlisted_at_ms);
    let last = c.state().reconciled_at_ms();
    assert!(last > 0 && last < c.clock.now_ms(), "the run's last check is older than the library's look");
    c.bucket.clear_requests();
    c.later(60_000);
    let t = target(&c);
    let result = c.run(&t, &sources);
    assert_eq!(0, c.bucket.count(Method::Put, "o/"), "nothing is uploaded again");
    assert_eq!(0, result.copied);
    assert_eq!(1, c.bucket.count(Method::Put, "x/"), "the eight entries are written back as a segment");
    assert_eq!(0, t.damaged_count(), "every object has an entry again: nothing is called damaged");
    assert_eq!(0, result.damaged);
    assert_eq!(12, c.index_entries().len());

    // The library again: everything from the list, nothing left to repair, and the note is gone.
    let (after, reader) = library(&c);
    assert_eq!(12, visited(&after).size());
    let done = after.check_objects(false, &|_, _| {}).unwrap();
    assert_eq!(0, done.health.unlisted);
    assert!(done.health.complete());
    assert_eq!(0, cache(&c).manifest().unwrap().unlisted_at_ms);
    reader.close();
    // A run after that has no check to make.
    c.bucket.clear_requests();
    c.run(&target(&c), &sources);
    assert!(!c.bucket.requests().iter().any(|s| s.key.starts_with("x/") || is_object_list(s)));
}

#[test]
fn without_the_librarys_note_a_run_inside_the_week_makes_no_check_and_a_note_older_than_the_last_check_does_not_either() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=3).map(|i| c.phone.add(i, 300)).collect();
    c.run(&c.target(), &sources);
    let last = c.state().reconciled_at_ms();
    assert!(last > 0);
    c.later(60_000);
    c.bucket.clear_requests();
    c.run(&target(&c), &sources);
    assert!(!c.bucket.requests().iter().any(is_object_list), "a run with nothing new and no note makes no check");
    // A note the last check already answered (made at it, or before it) does not make another due.
    for at in [last, last - 1] {
        let t = c.target().with_unlisted_at(Arc::new(move || at));
        c.bucket.clear_requests();
        c.run(&t, &sources);
        assert!(!c.bucket.requests().iter().any(is_object_list), "a note of {at}");
    }
    // One later than it does, at once.
    let t = c.target().with_unlisted_at(Arc::new(move || last + 1));
    c.run(&t, &sources);
    assert_eq!(1, c.bucket.requests().iter().filter(|s| is_object_list(s)).count());
    assert_eq!(c.clock.now_ms(), c.state().reconciled_at_ms());
}
