//! A listing page that says more names follow and gives no token for them (`IsTruncated` true, no continuation token) is
//! not the end of the list. Every reader that decides something from "I saw everything" (a list that is complete, a file
//! that is lost, a list with no damage, a copy that is whole, an id that was deleted) must not decide it from such a page.
//! Twins of Kotlin's cases over `FakeS3Server`'s dropped token; `MemBucket::quirks().list_drops_token` is that quirk here.

mod common;

use common::s3::{Cloud, Opts};
use gcb_core::index::Entry;
use gcb_engine::bucket::client::LIST_UNFINISHED;
use gcb_engine::bucket::gateway::AccessKeys;
use gcb_engine::cancel::Cancel;
use gcb_engine::error::{BackupEnd, CloudError, CloudWhy};
use gcb_engine::library::copy_check::{BucketLook, Cannot, CopyCheck, CopyCheckWhy, CopyReadBack, WholeCopy};
use gcb_engine::library::index::{Checked, LibraryIndex, Visit};
use gcb_engine::library::rows::{LibraryHealth, LibraryRestoreList, LibraryRows, ListError, Marks, ObjectsCheck};
use gcb_engine::library::segments::SegmentCache;
use gcb_engine::ports::{BackupSource, Clock, Method, NoLog};
use gcb_engine::repository::Repository;
use gcb_engine::setup::code::CloudCode;
use gcb_engine::setup::secrets::CloudSecrets;
use gcb_engine::testkit::s4::{entry, id, name, noise, orig_entry, plain, LibRig};
use gcb_engine::testkit::{Fault, ManualClock, MemBucket, MemStore, Rig};
use std::collections::{HashMap, HashSet};
use std::sync::Arc;

const DAY: i64 = 24 * 3_600_000;

/// Pages of `size` names, and a page that says more follow names no token for them.
fn short_pages(bucket: &MemBucket, size: usize) {
    bucket.quirks(|q| {
        q.list_page_size = Some(size);
        q.list_drops_token = true;
    });
}

fn whole_pages(bucket: &MemBucket) {
    bucket.quirks(|q| {
        q.list_page_size = None;
        q.list_drops_token = false;
    });
}

// ------------------------------------------------------------------------------------------------ the library's list

fn library(rig: &LibRig) -> LibraryIndex {
    let reader = rig.reader();
    let cache = Arc::new(SegmentCache::new(Arc::new(MemStore::new()), &reader.stamp, Arc::new(NoLog)));
    LibraryIndex::new(reader, cache, Marks::None, Arc::new(ManualClock::new(1_800_000_000_000)), Arc::new(NoLog))
}

fn visited(i: &LibraryIndex) -> (LibraryRows, LibraryHealth) {
    match i.visit(false, &|_, _| {}, None) {
        Visit::Done { rows, health, .. } => (rows, health),
        other => panic!("not done: {other:?}"),
    }
}

fn checked(i: &LibraryIndex) -> Checked {
    i.check_objects(false, &|_, _| {}).expect("a look")
}

fn ids(rows: &LibraryRows) -> HashSet<String> {
    (0..rows.size()).map(|i| rows.id(i)).collect()
}

#[test]
fn a_look_at_the_objects_that_ends_at_a_page_with_no_token_is_not_complete_and_calls_nothing_missing() {
    let rig = LibRig::new();
    let es: Vec<Entry> = (1..=3).map(entry).collect();
    for e in &es {
        rig.put_object(e);
    }
    rig.put_segment(&name(1), &plain(1, &es, &[], &[]));
    // One segment fits a page of two; the three objects do not.
    short_pages(&rig.bucket, 2);
    let lib = library(&rig);
    let (rows, health) = visited(&lib);
    assert_eq!((3, 0), (rows.size(), health.unreadable), "the list itself was read to its end");
    let c = checked(&lib);
    assert_eq!(ObjectsCheck::Partial, c.health.objects, "two of three objects were seen: the look did not finish");
    assert!(!c.health.complete());

    // The restore: an id nothing names is not called missing from a part of the bucket's objects.
    let list = LibraryRestoreList::new(library(&rig), false);
    assert_eq!(es[0].name, list.entry(&es[0].id).unwrap().unwrap().name);
    assert_eq!(Err(ListError::NotWhole), list.entry(&id(99)));
    // The same bucket listed whole: now it is.
    whole_pages(&rig.bucket);
    let list = LibraryRestoreList::new(library(&rig), false);
    assert_eq!(Ok(None), list.entry(&id(99)));
}

#[test]
fn a_list_whose_listing_ends_at_a_page_with_no_token_is_cut_and_was_not_read_whole() {
    let rig = LibRig::new();
    for n in 1..=3 {
        rig.put_segment(&name(n), &plain(n, &[entry(n)], &[], &[]));
    }
    short_pages(&rig.bucket, 2);
    let lib = library(&rig);
    let (rows, health) = visited(&lib);
    assert_eq!(2, rows.size());
    assert_eq!(1, health.unreadable, "a cut listing counts as one part that cannot be read");
    assert_eq!(Some(false), lib.read_whole());
    whole_pages(&rig.bucket);
    let lib = library(&rig);
    assert_eq!((3, 0), (visited(&lib).0.size(), visited(&lib).1.unreadable));
    assert_eq!(Some(true), lib.read_whole());
}

// ---------------------------------------------------------------------------------- a file put back, in a part not read

/// `del` of file 1 in segment 1, and its later put-back entry in segment 2; the object is held.
fn put_back(rig: &LibRig) -> Entry {
    let again = Entry { at_ms: 2_000, ..entry(1) };
    rig.put_object(&again);
    rig.put_object(&entry(2));
    let del = format!(r#"{{"v":2,"k":"del","id":"{}","at":500,"pa":900}}"#, id(1));
    rig.put_segment(&name(1), &plain(1, &[entry(2)], &[], &[&del]));
    rig.put_segment(&name(2), &plain(2, std::slice::from_ref(&again), &[], &[]));
    again
}

#[test]
fn a_file_put_back_in_a_segment_that_does_not_open_is_not_called_deleted_and_the_list_is_not_complete() {
    let rig = LibRig::new();
    let again = put_back(&rig);
    // With every segment read, the put back wins: the file is a row.
    let lib = library(&rig);
    assert_eq!(HashSet::from([id(1), id(2)]), ids(&visited(&lib).0));
    assert!(checked(&lib).health.complete());

    // The segment that holds the put back no longer opens: the tombstone is all that is read of file 1.
    rig.put(&format!("x/{}", name(2)), &[7; 200]);
    let lib = library(&rig);
    assert_eq!(HashSet::from([id(2)]), ids(&visited(&lib).0));
    assert_eq!(Some(false), lib.read_whole());
    let c = checked(&lib);
    assert_eq!(HashSet::from([id(2)]), ids(&c.rows), "never shown from its own record: a tombstone names it");
    assert_eq!((ObjectsCheck::Checked, 1), (c.health.objects, c.health.hidden), "its held object is a file that may be missing from the rows");
    assert!(!c.health.complete());
    let list = LibraryRestoreList::new(library(&rig), false);
    assert_eq!(Err(ListError::NotWhole), list.entry(&again.id), "not missing: the part not read may name it");
    assert!(!list.deleted(&again.id), "and not deleted on purpose, for the same reason");
}

#[test]
fn a_look_that_stops_part_way_still_counts_the_held_object_of_a_deleted_id() {
    let rig = LibRig::new();
    put_back(&rig);
    rig.put(&format!("x/{}", name(2)), &[7; 200]);
    // Both objects come on the first page; the request for the second page fails.
    rig.put("o/zz", &[1; 10]);
    rig.bucket.quirks(|q| q.list_page_size = Some(2));
    rig.bucket.inject(100_000, Fault::status(503, "SlowDown"), |s| s.method == Method::Get && s.key.is_empty() && s.has("continuation-token") && s.param("prefix").is_some_and(|p| p.starts_with('o')));
    let lib = library(&rig);
    visited(&lib);
    let c = checked(&lib);
    assert_eq!((ObjectsCheck::Partial, 1), (c.health.objects, c.health.hidden));
}

#[test]
fn an_id_is_called_deleted_only_from_a_list_read_whole() {
    let rig = LibRig::new();
    rig.put_object(&entry(2));
    let del = format!(r#"{{"v":2,"k":"del","id":"{}","at":500,"pa":900}}"#, id(1));
    rig.put_segment(&name(1), &plain(1, &[entry(1), entry(2)], &[], &[&del]));
    let list = LibraryRestoreList::new(library(&rig), false);
    assert_eq!(Ok(None), list.entry(&id(1)));
    assert!(list.deleted(&id(1)), "read whole, its object gone: deleted from the backup");

    // A second segment that does not open may hold a later line. The object is gone, so every object is named and the look
    // is complete: the file is missing, and that it was deleted on purpose is not said.
    rig.put(&format!("x/{}", name(2)), &[7; 200]);
    let list = LibraryRestoreList::new(library(&rig), false);
    assert_eq!(Ok(None), list.entry(&id(1)));
    assert!(!list.deleted(&id(1)));
}

// ------------------------------------------------------------------------------------------------ Free up space

fn sha(b: &[u8]) -> String {
    gcb_core::hash::sha256_hex(b)
}

struct Kit {
    lib: LibRig,
    rig: Rig,
    repo: Arc<Repository>,
}

impl Kit {
    fn new() -> Kit {
        let lib = LibRig::new();
        let rig = Rig::new(&lib.bucket);
        let repo = Repository::new(rig.host.clone(), rig.spot.clone());
        let access = AccessKeys { key_id: format!("KEYID-{}", 1), sk: format!("application-{}", "key").into() };
        let place = repo.destination().unwrap();
        CloudSecrets::new(rig.keep.clone(), rig.wrap.clone()).save(&access, &CloudCode::of_secret(&lib.code), &lib.master, &place.target_id()).unwrap();
        Kit { lib, rig, repo }
    }

    fn open(&self) -> Result<CopyCheck, Cannot> {
        CopyCheck::of(&self.repo, self.lib.link.clone(), Cancel::new(), None, self.rig.log.clone(), CopyReadBack::default())
    }

    /// File `n` in the bucket and its entry in segment `n`.
    fn backed_up(&self, n: u32) -> (String, WholeCopy) {
        let bytes = noise(3000, u64::from(n));
        let id = self.lib.put_original(n, &bytes);
        let mut e = orig_entry(&id, 3000);
        e.sha256 = Some(sha(&bytes));
        self.lib.put_segment(&name(n), &plain(n, &[e], &[], &[]));
        (format!("o/{id}"), WholeCopy { sha256: sha(&bytes), size: 3000 })
    }
}

#[test]
fn a_segment_listing_that_ends_at_a_page_with_no_token_pauses_the_check() {
    let k = Kit::new();
    k.backed_up(1);
    k.backed_up(2);
    short_pages(&k.lib.bucket, 1);
    assert_eq!(CopyCheckWhy::ListDamaged, k.open().err().expect("the check must not open").why, "a deletion may be in the segment not listed");
    whole_pages(&k.lib.bucket);
    assert!(k.open().is_ok());
}

#[test]
fn a_look_over_a_segment_listing_that_ends_at_a_page_with_no_token_vouches_for_nothing() {
    let k = Kit::new();
    let (place, copy) = k.backed_up(1);
    let check = k.open().unwrap();
    let expected = HashMap::from([(place.clone(), copy)]);
    assert_eq!(Some(&BucketLook::There), check.look(&expected, &HashMap::new(), false).get(&place));
    // A segment written since (it may delete the file), and a listing that no longer reaches it.
    k.backed_up(2);
    short_pages(&k.lib.bucket, 1);
    assert_eq!(Some(&BucketLook::NotChecked), check.look(&expected, &HashMap::new(), false).get(&place));
}

// ------------------------------------------------------------------------------------------------ the backup's own check

fn three_backed_up(c: &Cloud) -> Vec<BackupSource> {
    let sources: Vec<BackupSource> = (1..=3).map(|i| c.phone.add(i, 300)).collect();
    assert_eq!(c.run(&c.target(), &sources).copied, 3);
    sources
}

#[test]
fn a_check_over_an_object_listing_that_ends_early_calls_no_file_lost_and_is_made_again() {
    let c = Cloud::new();
    let sources = three_backed_up(&c);
    let checked_at = c.state().reconciled_at_ms();
    c.later(8 * DAY);
    short_pages(&c.bucket, 2);
    let r = c.run(&c.target(), &sources);
    assert_eq!((r.end, r.lost, r.damaged, r.copied), (BackupEnd::Complete, 0, 0, 0), "the third object was not listed, and is not lost");
    assert!(c.state().lost_ids().is_empty());
    assert_eq!(checked_at, c.state().reconciled_at_ms(), "the check was not made: it is due at the next run still");
    whole_pages(&c.bucket);
    assert_eq!(c.run(&c.target(), &sources).lost, 0);
    assert!(c.state().reconciled_at_ms() > checked_at);
}

#[test]
fn a_check_over_an_object_listing_that_ends_early_keeps_the_loss_and_the_damage_said_before() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=3).map(|i| c.phone.add(i, 300)).collect();
    c.run(&c.target_with(Opts { flush_every: 1, uploads: 1, ..c.opts() }), &sources);
    // One file's object is gone (a loss), and a stray object nothing names does not open while a segment is gone (damage).
    c.bucket.remove(&format!("o/{}", c.id_of(&sources[0])));
    let gone = c.segments().into_iter().find(|k| holds(&c, k, &c.id_of(&sources[1]))).unwrap();
    c.bucket.remove(&gone);
    let key = format!("o/{}", c.id_of(&sources[1]));
    let mut bytes = c.object(&key);
    bytes[gcb_core::format::HEADER + 5] = bytes[gcb_core::format::HEADER + 5].wrapping_add(1);
    c.bucket.put(&key, &bytes);
    c.later(8 * DAY);
    let r = c.run(&c.target(), &sources[2..]);
    assert_eq!((r.lost, r.damaged), (1, 1));

    // The next check lists one object of two and stops: neither "nothing unnamed, so no damage" nor a second loss. (The
    // segments are listed as short, so the run itself ends there; what it says of the bucket is the point.)
    c.later(8 * DAY);
    short_pages(&c.bucket, 1);
    let r = c.run(&c.target(), &sources[2..]);
    assert_eq!((r.lost, r.damaged), (1, 1), "what the last whole check wrote down stands");
    assert_eq!((c.state().lost_ids().len(), c.state().damaged_segments()), (1, 1));
}

/// Whether segment `key` holds the entry of `id`.
fn holds(c: &Cloud, key: &str, id: &str) -> bool {
    let seg = gcb_engine::backup::journal::segment_id_hex(key.strip_prefix("x/").unwrap()).unwrap();
    let plain = gcb_core::container::open_small(&c.master, gcb_core::format::KIND_INDEX, &seg, &c.object(key)).unwrap();
    String::from_utf8_lossy(&plain).contains(id)
}

#[test]
fn a_segment_listing_that_ends_early_is_no_read_of_the_list_and_nothing_is_sent_on_it() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=3).map(|i| c.phone.add(i, 300)).collect();
    c.run(&c.target_with(Opts { flush_every: 1, uploads: 1, ..c.opts() }), &sources);
    assert_eq!(3, c.segments().len());
    short_pages(&c.bucket, 2);
    // Two of three segments: the third may hold a deletion, and the highest number seen is not the list's.
    assert_eq!(Some(CloudError::BadAnswer(LIST_UNFINISHED)), c.index().read().err());
    assert_eq!(Some(CloudError::BadAnswer(LIST_UNFINISHED)), c.index().new_tombstones(&mut HashSet::new()).err());
    let new = c.phone.add(4, 300);
    let r = c.run(&c.target(), std::slice::from_ref(&new));
    assert_eq!((r.end, r.copied), (BackupEnd::Cloud(CloudWhy::NoConnection), 0), "what was deleted cannot be read: nothing is uploaded on a guess");
    assert!(!c.object_keys().iter().any(|k| k.ends_with(&c.id_of(&new))));
    whole_pages(&c.bucket);
    c.new_run();
    assert_eq!(c.run(&c.target(), std::slice::from_ref(&new)).copied, 1);
}

// ------------------------------------------------------------------------- the backup's check and a file put back

#[test]
fn a_held_object_of_a_deleted_id_keeps_the_damage_said_while_a_part_of_the_list_cannot_be_read() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=2).map(|i| c.phone.add(i, 300)).collect();
    c.run(&c.target_with(Opts { flush_every: 1, uploads: 1, ..c.opts() }), &sources);
    // A tombstone of file 1 in a segment that opens, its object still held, and a segment (the put back's) that does not.
    let del = format!(r#"{{"v":2,"k":"del","id":"{}","at":{},"pa":{}}}"#, c.id_of(&sources[0]), c.clock.now_ms() + 1, c.clock.now_ms() + 90 * DAY);
    put_lines(&c, 3, &[&del]);
    c.later(8 * DAY);
    assert_eq!(c.run(&c.target(), &sources[1..]).damaged, 0, "every segment opens: the deletion stands, nothing may be missing");
    put_garbage(&c, 4);
    c.later(8 * DAY);
    let r = c.run(&c.target(), &sources[1..]);
    assert_eq!((r.lost, r.damaged), (0, 1), "the part that does not open may put the held file back");
    // The object erased (the purge's work): nothing is held that a lost line could name.
    c.bucket.remove(&format!("o/{}", c.id_of(&sources[0])));
    c.later(8 * DAY);
    assert_eq!(c.run(&c.target(), &sources[1..]).damaged, 0);
}

fn segment_name(n: u8) -> [u8; 16] {
    [0xe0 | n; 16]
}

/// Segment number `seq` holding `lines`, sealed as a backup seals it.
fn put_lines(c: &Cloud, seq: u32, lines: &[&str]) {
    let name = segment_name(seq as u8);
    let body = gcb_engine::testkit::s4::plain(seq, &[], &[], lines);
    let sealed = gcb_core::container::seal(&c.master, gcb_core::format::KIND_INDEX, &gcb_engine::backup::journal::segment_id(&name), &body, None).unwrap();
    c.bucket.put(&format!("x/{}", gcb_core::to_hex(&name)), &sealed);
}

fn put_garbage(c: &Cloud, n: u8) {
    c.bucket.put(&format!("x/{}", gcb_core::to_hex(&segment_name(n))), &[7; 200]);
}
