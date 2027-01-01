//! The run against a bucket that holds deletions (spec/CLOUD_DELETE.md sections 3.6, 3.7, 4, 5.3 and 5.4), as Kotlin's
//! `DeletedIdsTest` (the run and the ledger), `BucketListedTest`, `MarkerFormat2Test` (the raise) and the journal cases of
//! `CloudIndexTest` and `RemovalsTest` have it: the ledger is settled against the list before a file is sent, a deletion made
//! while the run goes on is looked for before each segment is stored, a tombstone that waits in the journal is kept and never
//! stored by a run, a journal that cannot be read is never an empty one, and a good marker of 1 over a deletion is raised.
//! The tombstones are put into the bucket as another device's writer leaves them: this engine writes none.

mod common;

use aes_gcm::aead::AeadInOut;
use aes_gcm::{Aes256Gcm, KeyInit};
use common::s3::{Cloud, IndexRig, Opts};
use gcb_core::format::KIND_INDEX;
use gcb_engine::backup::engine::{BackupResult, Control, NoControl, NoNotes};
use gcb_engine::backup::journal::{self, segment_id_hex, CloudIndex};
use gcb_engine::backup::state::CloudState;
use gcb_engine::backup::target::{BucketBackupTarget, KeyedTarget, TargetParts};
use gcb_engine::entry::{self, repo};
use gcb_engine::error::BackupEnd;
use gcb_engine::index_view::Tombstone;
use gcb_engine::ports::{BackupSource, Clock, Ledger, Log, Method, PortError, Rng, Store, StoreEntry};
use gcb_engine::testkit::s3::MemoryLedger;
use gcb_engine::testkit::{Fault, MemStore};
use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use zeroize::Zeroizing;

const DAY: i64 = 86_400_000;

/// A time later than every entry these tests write.
fn later(c: &Cloud) -> i64 {
    c.clock.now_ms() + 1000 * DAY
}

fn del(id: &str, at: i64, pa: i64) -> String {
    format!("{{\"v\":2,\"k\":\"del\",\"id\":\"{id}\",\"at\":{at},\"pa\":{pa}}}")
}

/// A segment of `lines` under the number `seq`, sealed as a writer of format 2 seals it: its object's name and bytes.
fn sealed_segment(master: &[u8; 32], seq: u32, lines: &[String]) -> (String, Vec<u8>) {
    let name = format!("{:032x}", 0xe0_u32 + seq);
    let mut plain = String::from_utf8(entry::segment(seq, &[], &[])).unwrap().trim_end_matches('\n').to_owned();
    for l in lines {
        plain.push('\n');
        plain.push_str(l);
    }
    let sealed = gcb_core::container::seal(master, KIND_INDEX, &segment_id_hex(&name).unwrap(), plain.as_bytes(), None).unwrap();
    (format!("x/{name}"), sealed)
}

/// Stores `lines` as the bucket's next segment, as another device does. Answers the object's name.
fn put_segment(c: &Cloud, lines: &[String]) -> String {
    let (name, sealed) = sealed_segment(&c.master, c.index().read().unwrap().max_seq + 1, lines);
    c.bucket.put(&name, &sealed);
    name
}

fn run_on(c: &Cloud, target: &dyn KeyedTarget, l: &Arc<MemoryLedger>, sources: &[BackupSource]) -> BackupResult {
    c.engine_with(l.clone()).run(target, sources, &NoControl, &NoNotes, &c.cancel()).unwrap()
}

fn copied(c: &Cloud, l: &MemoryLedger) -> HashSet<String> {
    l.records(c.target_id.clone()).into_iter().map(|r| r.key).collect()
}

fn removed(c: &Cloud, l: &MemoryLedger) -> HashMap<String, (String, i64)> {
    l.removed(c.target_id.clone()).into_iter().map(|g| (g.key, (g.dest_path, g.at_ms))).collect()
}

fn keys(sources: &[&BackupSource]) -> HashSet<String> {
    sources.iter().map(|s| s.key.clone()).collect()
}

fn puts(c: &Cloud) -> usize {
    c.bucket.count(Method::Put, "o/")
}

fn skipping(c: &Cloud) -> BucketBackupTarget {
    c.target_with(Opts { contents: Some(c.contents()), ..c.opts() })
}

fn twin(c: &Cloud, id: i64, of: &BackupSource) -> BackupSource {
    let s = c.phone.add_as(id, "copy.jpg", "Download/", of.size_bytes as usize, 1_700_000_000_000 + id * 1000);
    c.phone.put(id, c.phone.content(Cloud::phone_id(of)));
    s
}

// ------------------------------------------------------------------------------------------------ the run and the ledger

#[test]
fn a_phone_with_no_rows_uploads_none_of_the_deleted_files_and_keeps_them_as_removed() {
    let c = Cloud::new();
    let (a, b) = (c.phone.add(1, 400), c.phone.add(2, 400));
    c.run(&c.target(), &[a.clone(), b.clone()]);
    let at = later(&c);
    put_segment(&c, &[del(&c.id_of(&a), at, at + 30 * DAY)]);
    // A new phone with the same two files and one more: no ledger. One of them was deleted from the backup on another device.
    let fresh = Arc::new(MemoryLedger::new());
    let third = c.phone.add(3, 400);
    let all = [a.clone(), b.clone(), third.clone()];
    let before = puts(&c);
    let r = run_on(&c, &c.target(), &fresh, &all);
    assert_eq!(puts(&c), before + 1, "only the new file is sent");
    assert_eq!((r.copied, r.already_there, r.removed), (1, 1, 1));
    assert_eq!(copied(&c, &fresh), keys(&[&b, &third]));
    assert_eq!(removed(&c, &fresh)[&a.key], (format!("o/{}", c.id_of(&a)), at));
    let deleted: Vec<String> = c.index().read().unwrap().deleted.into_iter().map(|d| d.tombstone.id).collect();
    assert_eq!(deleted, vec![c.id_of(&a)], "no entry of it was written again");
    // The next run does not ask again: the row alone leaves it out.
    let again = run_on(&c, &c.target(), &fresh, &all);
    assert_eq!((again.copied, again.removed), (0, 1));
}

/// The carried finding P2-1: a file recorded as held by an object that was deleted and erased is never uploaded again.
#[test]
fn another_devices_delete_moves_the_row_and_every_file_held_by_that_object_and_nothing_of_them_is_sent_again() {
    let c = Cloud::new();
    let a = c.phone.add(1, 400);
    let copy = twin(&c, 2, &a);
    c.run(&skipping(&c), std::slice::from_ref(&a));
    c.run(&skipping(&c), &[a.clone(), copy.clone()]);
    let place = format!("o/{}", c.id_of(&a));
    assert_eq!(c.ledger.row(&c.target_id, &copy.key).unwrap().dest_path, place, "the twin is recorded as held by the first file's object");
    let at = later(&c);
    put_segment(&c, &[del(&c.id_of(&a), at, at)]);
    // Erased by that device's purge as well.
    c.bucket.remove(&place);
    c.bucket.remove(&format!("t/{}", c.id_of(&a)));
    let third = c.phone.add(3, 400);
    let all = [a.clone(), copy.clone(), third.clone()];
    let before = puts(&c);
    let r = c.run(&skipping(&c), &all);
    assert_eq!(puts(&c), before + 1);
    assert_eq!((r.copied, r.removed, r.lost), (1, 2, 0));
    assert_eq!(copied(&c, &c.ledger), keys(&[&third]));
    assert_eq!(removed(&c, &c.ledger).keys().cloned().collect::<HashSet<_>>(), keys(&[&a, &copy]));
    assert_eq!(removed(&c, &c.ledger)[&copy.key], (place, at), "the twin's row names the deleted object and its tombstone's time");
    // A week later the check finds the object gone: still no loss, still nothing sent, no row back.
    c.later(8 * DAY);
    let week = c.run(&skipping(&c), &all);
    assert_eq!((week.copied, week.removed, week.lost), (0, 2, 0));
    assert_eq!(puts(&c), before + 1);
    assert!(!c.object_keys().contains(&format!("o/{}", c.id_of(&copy))), "the twin was never sent under its own id");
}

#[test]
fn a_row_is_settled_only_by_a_run_that_has_something_to_send() {
    let c = Cloud::new();
    let a = c.phone.add(1, 400);
    c.run(&c.target(), std::slice::from_ref(&a));
    let at = later(&c);
    put_segment(&c, &[del(&c.id_of(&a), at, at + 30 * DAY)]);
    c.bucket.clear_requests();
    c.run(&c.target(), std::slice::from_ref(&a));
    assert_eq!(copied(&c, &c.ledger), keys(&[&a]), "nothing to send: the list is not read, the row stays");
    assert!(c.bucket.requests().is_empty());
}

#[test]
fn an_edited_file_is_a_new_item_and_is_backed_up() {
    let c = Cloud::new();
    let a = c.phone.add(1, 400);
    c.run(&c.target(), std::slice::from_ref(&a));
    let at = later(&c);
    put_segment(&c, &[del(&c.id_of(&a), at, at + 30 * DAY)]);
    let other = c.phone.add(2, 400);
    c.run(&c.target(), &[a.clone(), other.clone()]);
    assert_eq!(removed(&c, &c.ledger).keys().cloned().collect::<HashSet<_>>(), keys(&[&a]));
    // The same path, other bytes and another time: another id.
    let edited = c.phone.add_as(1, &a.name, &a.relative_path, 450, a.modified_ms + 5_000);
    let r = c.run(&c.target(), &[edited.clone(), other]);
    assert_eq!((r.copied, r.removed), (1, 0));
    assert_eq!(c.ledger.row(&c.target_id, &a.key).unwrap().dest_path, format!("o/{}", c.id_of(&edited)));
    assert!(removed(&c, &c.ledger).is_empty(), "the row of the deleted copy goes with the new one");
}

#[test]
fn a_put_back_on_another_device_brings_the_row_back_to_the_copied_files() {
    let c = Cloud::new();
    let a = c.phone.add(1, 400);
    c.run(&c.target(), std::slice::from_ref(&a));
    let written = c.index_entries().remove(0);
    let line = |at: i64| String::from_utf8(entry::CloudEntry { at_ms: at, ..written.clone() }.to_line()).unwrap().trim_end().to_owned();
    let at = later(&c);
    put_segment(&c, &[del(&c.id_of(&a), at, at + 30 * DAY)]);
    let mut all = vec![a.clone(), c.phone.add(2, 400)];
    c.run(&c.target(), &all);
    assert_eq!(removed(&c, &c.ledger).keys().cloned().collect::<HashSet<_>>(), keys(&[&a]));
    // An entry no later than the tombstone puts nothing back; one later does (the put back's rule, section 3.7).
    put_segment(&c, &[line(at)]);
    all.push(c.phone.add(3, 400));
    c.run(&c.target(), &all);
    assert_eq!(removed(&c, &c.ledger).len(), 1, "a tie goes to the entry in the view, but the row needs an entry later than its tombstone");
    put_segment(&c, &[line(at + 1)]);
    all.push(c.phone.add(4, 400));
    let before = puts(&c);
    let r = c.run(&c.target(), &all);
    assert!(removed(&c, &c.ledger).is_empty());
    assert_eq!(c.ledger.row(&c.target_id, &a.key).unwrap().dest_path, format!("o/{}", c.id_of(&a)));
    assert_eq!((puts(&c), r.removed), (before + 1, 0), "and it is not sent again");
}

#[test]
fn a_list_that_cannot_be_fetched_sends_nothing_and_a_damaged_one_does_not_stop_the_run() {
    let c = Cloud::new();
    let a = c.phone.add(1, 400);
    c.run(&c.target(), std::slice::from_ref(&a));
    let b = c.phone.add(2, 400);
    // One part of the list no longer opens: damage, which may never repair itself. The run goes on.
    let damaged = put_segment(&c, &["{}".to_owned()]);
    c.bucket.put(&damaged, &[0u8; 80]);
    assert_eq!(c.run(&c.target(), &[a.clone(), b.clone()]).copied, 1);
    // A part that is listed and cannot be downloaded: a tombstone may be in it.
    let at = later(&c);
    put_segment(&c, &[del(&c.id_of(&a), at, at)]);
    c.bucket.inject(1000, Fault::status(503, "SlowDown"), |s| s.method == Method::Get && s.key.starts_with("x/"));
    let third = c.phone.add(3, 400);
    let before = puts(&c);
    let r = c.run(&c.target(), &[a.clone(), b.clone(), third]);
    assert!(matches!(r.end, BackupEnd::Cloud(_)), "the run ends as the cloud not reached: {:?}", r.end);
    assert_eq!((r.copied, puts(&c)), (0, before));
    assert_eq!(copied(&c, &c.ledger), keys(&[&a, &b]));
}

/// The carried finding P2-2: a deletion made while the run goes on is looked for before the run's segment is stored.
#[test]
fn an_entry_whose_id_gains_a_tombstone_while_the_run_goes_on_is_dropped_before_its_segment_is_stored() {
    let c = Cloud::new();
    let (a, b) = (c.phone.add(1, 400), c.phone.add(2, 400));
    let at = later(&c);
    // The other device deletes the first file's id after this run read the list and before it stores its segment: as its object arrives.
    let (name, sealed) = sealed_segment(&c.master, 1, &[del(&c.id_of(&a), at, at + 30 * DAY)]);
    let planted = Arc::new(AtomicBool::new(false));
    let (bucket, flag, object) = (c.bucket.clone(), planted.clone(), format!("o/{}", c.id_of(&a)));
    c.bucket.on_request(move |s| {
        if s.method == Method::Put && s.key == object && !flag.swap(true, Ordering::SeqCst) {
            bucket.put(&name, &sealed);
        }
    });
    let r = c.run(&c.target_with(Opts { uploads: 1, ..c.opts() }), &[a.clone(), b.clone()]);
    c.bucket.clear_on_request();
    assert!(planted.load(Ordering::SeqCst));
    assert_eq!((r.end, r.copied), (BackupEnd::Complete, 2));
    let read = c.index().read().unwrap();
    assert_eq!(read.entries.iter().map(|e| e.id.clone()).collect::<Vec<_>>(), vec![c.id_of(&b)], "only the other file's entry was stored");
    assert_eq!(c.index().pending_count().unwrap(), 0);
    assert_eq!(read.deleted.len(), 1);
    assert!(read.deleted[0].entry.is_none(), "its entries are the tombstone alone: this run wrote no line for it");
    // The ledger says so at the end of this very run: the file it sent is a removed row, not a copied one that no list names.
    assert_eq!(copied(&c, &c.ledger), keys(&[&b]));
    assert_eq!(removed(&c, &c.ledger)[&a.key], (format!("o/{}", c.id_of(&a)), at));
    assert!(c.log.all().iter().any(|l| l.contains("flush: entries left out for ids deleted meanwhile=1")));
}

/// Twin of Kotlin `anIdDeletedBeforeItsUploadEndsStaysDeletedThoughItsSegmentWasLookedAtAlready` (13b955bf): a flush drops
/// the entries of every id deleted since the list was read, whichever look read the tombstone. The tombstone is dated
/// earlier than this phone's clock, so an entry stored for the id would make it live again by time alone.
#[test]
fn an_id_deleted_before_its_upload_ends_stays_deleted_though_its_segment_was_looked_at_already() {
    let c = Cloud::new();
    // A run sends its files in their own order: the one that is deleted is the later of the two.
    let b = c.phone.add(1, 400);
    let a = c.phone.add(2, 400);
    c.run(&c.target(), std::slice::from_ref(&a));
    // Its object is lost, and a week later the check says so: this run sends it again.
    c.bucket.remove(&format!("o/{}", c.id_of(&a)));
    c.later(8 * DAY);
    // The other device deletes it while the other file is sent, by a bucket clock behind this phone's. The look before the
    // other file's segment reads the tombstone while the deleted file has no entry yet.
    let deleted_at = c.clock.now_ms() - 1;
    let (name, sealed) = sealed_segment(&c.master, 7, &[del(&c.id_of(&a), deleted_at, deleted_at + 30 * DAY)]);
    let planted = Arc::new(AtomicBool::new(false));
    let (bucket, flag, object) = (c.bucket.clone(), planted.clone(), format!("o/{}", c.id_of(&b)));
    c.bucket.on_request(move |s| {
        if s.method == Method::Put && s.key == object && !flag.swap(true, Ordering::SeqCst) {
            bucket.put(&name, &sealed);
        }
    });
    let r = c.run(&c.target_with(Opts { uploads: 1, flush_every: 1, ..c.opts() }), &[b.clone(), a.clone()]);
    c.bucket.clear_on_request();
    assert!(planted.load(Ordering::SeqCst));
    let sent: Vec<String> = c.bucket.requests().into_iter().filter(|s| s.method == Method::Put && s.key.starts_with("o/")).map(|s| s.key).collect();
    assert_eq!((r.copied, sent.last()), (2, Some(&format!("o/{}", c.id_of(&a)))), "both were sent, the deleted one after the look that read its tombstone");
    let read = c.index().read().unwrap();
    assert_eq!(read.deleted.iter().map(|d| d.tombstone.id.clone()).collect::<Vec<_>>(), vec![c.id_of(&a)], "the deleted id is not live again");
    assert_eq!(read.entries.iter().map(|e| e.id.clone()).collect::<Vec<_>>(), vec![c.id_of(&b)]);
    assert_eq!(c.index().pending_count().unwrap(), 0);
    assert_eq!(removed(&c, &c.ledger)[&a.key], (format!("o/{}", c.id_of(&a)), deleted_at));
    // The next run does not bring the row back, and sends nothing.
    let before = puts(&c);
    let next = c.run(&c.target(), &[a.clone(), b.clone()]);
    assert_eq!((next.copied, next.removed, puts(&c)), (0, 1, before));
    assert_eq!(copied(&c, &c.ledger), keys(&[&b]));
    assert_eq!(removed(&c, &c.ledger).keys().cloned().collect::<HashSet<_>>(), keys(&[&a]));
}

/// Twin of Kotlin `aFileBackedUpAgainIsStoredThoughALookOfThisRunReadItsTombstone`: the exemption. A copy this run sent
/// anew, later than its tombstone, is not left out for a deletion a look of the run read.
#[test]
fn a_file_backed_up_again_is_stored_though_a_look_of_this_run_read_its_tombstone() {
    let c = Cloud::new();
    let b = c.phone.add(1, 400);
    let a = c.phone.add(2, 400);
    c.run(&c.target(), &[a.clone(), b.clone()]);
    let at = later(&c);
    put_segment(&c, &[del(&c.id_of(&a), at, at + 30 * DAY)]);
    // The run that settles the deletion cannot store its segment: the new file's entry waits in the journal.
    let third = c.phone.add(3, 400);
    let refusing = Arc::new(AtomicBool::new(true));
    let on = refusing.clone();
    c.bucket.inject(100_000, Fault::status(503, "SlowDown"), move |s| on.load(Ordering::SeqCst) && s.method == Method::Put && s.key.starts_with("x/"));
    let all = [a.clone(), b.clone(), third.clone()];
    c.run(&c.target(), &all);
    refusing.store(false, Ordering::SeqCst);
    assert_eq!(c.index().pending_count().unwrap(), 1);
    let row = c.ledger.removed(c.target_id.clone()).into_iter().find(|g| g.key == a.key).expect("the deletion was settled");
    c.ledger.record_removed(c.target_id.clone(), gcb_engine::ports::BackupRemoved { again: true, ..row }).unwrap();
    // The next run's first look (for the entry that waits) reads every tombstone, this file's too, before its new copy is sent.
    let r = c.run(&c.target(), &all);
    assert_eq!(r.copied, 1);
    let read = c.index().read().unwrap();
    let listed: HashSet<String> = read.entries.iter().map(|e| e.id.clone()).collect();
    assert_eq!(listed, [c.id_of(&a), c.id_of(&b), c.id_of(&third)].into_iter().collect(), "the new copy is listed: its entry was not left out");
    assert!(read.deleted.is_empty());
    assert_eq!(c.index().pending_count().unwrap(), 0);
}

/// A tombstone dated earlier than this phone's clock, as every real one is: the id is deleted or live by the times of its
/// lines alone. An entry earlier than the tombstone leaves it deleted, one later makes it live again and brings the row back.
#[test]
fn with_a_tombstone_earlier_than_this_phones_clock_a_later_entry_alone_makes_the_item_live_again() {
    let c = Cloud::new();
    let a = c.phone.add(1, 400);
    c.run(&c.target(), std::slice::from_ref(&a));
    let written = c.index_entries().remove(0);
    let line = |at: i64| String::from_utf8(entry::CloudEntry { at_ms: at, ..written.clone() }.to_line()).unwrap().trim_end().to_owned();
    c.later(DAY);
    // Deleted an hour ago on another device: later than the entry, earlier than now.
    let at = c.clock.now_ms() - HOUR;
    assert!(written.at_ms < at && at < c.clock.now_ms());
    put_segment(&c, &[del(&c.id_of(&a), at, at + 30 * DAY)]);
    let mut all = vec![a.clone(), c.phone.add(2, 400)];
    let before = puts(&c);
    let r = c.run(&c.target(), &all);
    assert_eq!((r.copied, puts(&c)), (1, before + 1), "only the new file is sent");
    assert_eq!(removed(&c, &c.ledger)[&a.key], (format!("o/{}", c.id_of(&a)), at));
    assert_eq!(latest_entry(&c, &c.id_of(&a)), (None, true));
    // Another line of the id that is earlier than the tombstone changes nothing, though it is written after it.
    put_segment(&c, &[line(at - 1)]);
    all.push(c.phone.add(3, 400));
    c.run(&c.target(), &all);
    assert_eq!(latest_entry(&c, &c.id_of(&a)), (None, true));
    assert_eq!(removed(&c, &c.ledger).len(), 1);
    // A put back on the other device a minute after the delete, still in this phone's past: live again by its time alone.
    put_segment(&c, &[line(at + 60_000)]);
    all.push(c.phone.add(4, 400));
    let before = puts(&c);
    let r = c.run(&c.target(), &all);
    assert_eq!(latest_entry(&c, &c.id_of(&a)), (Some(at + 60_000), false));
    assert!(removed(&c, &c.ledger).is_empty(), "the row is a copied file again");
    assert_eq!(c.ledger.row(&c.target_id, &a.key).unwrap().dest_path, format!("o/{}", c.id_of(&a)));
    assert_eq!((puts(&c), r.removed), (before + 1, 0), "and it is not sent again");
}

/// Kotlin fills `late` before it drops: a drop the journal's file does not take ends the flush, and the run still tells the
/// ledger of the deletion it read.
#[test]
fn a_deletion_read_by_a_flush_whose_journal_rewrite_fails_is_still_told_to_the_ledger() {
    let c = Cloud::new();
    let (a, b) = (c.phone.add(1, 400), c.phone.add(2, 400));
    let keep = Arc::new(Shut::default());
    let at = later(&c);
    let (name, sealed) = sealed_segment(&c.master, 1, &[del(&c.id_of(&a), at, at + 30 * DAY)]);
    let planted = Arc::new(AtomicBool::new(false));
    let (bucket, flag, object, shut) = (c.bucket.clone(), planted.clone(), format!("o/{}", c.id_of(&a)), keep.clone());
    c.bucket.on_request(move |s| {
        if s.method == Method::Put && s.key == object && !flag.swap(true, Ordering::SeqCst) {
            bucket.put(&name, &sealed);
            // From here the journal's file takes no rewrite (a full disk): appends go through.
            shut.no_replace.store(true, Ordering::SeqCst);
        }
    });
    let target = target_over(&c, keep.clone());
    let r = c.run(&target, &[a.clone(), b.clone()]);
    c.bucket.clear_on_request();
    assert!(planted.load(Ordering::SeqCst));
    assert_eq!(r.copied, 2);
    assert!(c.segments().len() == 1 && c.index().read().unwrap().entries.is_empty(), "the flush ended at the drop: nothing of this run was stored");
    assert_eq!(target.deleted_meanwhile(), [(format!("o/{}", c.id_of(&a)), at)].into_iter().collect(), "the deletion was kept before the drop was tried");
    assert_eq!(removed(&c, &c.ledger)[&a.key], (format!("o/{}", c.id_of(&a)), at), "and the ledger was told at the end of this run");
    assert_eq!(copied(&c, &c.ledger), keys(&[&b]));
    // Once the file can be written the same target stores the other file's entry and not the deleted one's.
    keep.no_replace.store(false, Ordering::SeqCst);
    assert!(target.listed());
    let read = c.index().read().unwrap();
    assert_eq!(read.entries.iter().map(|e| e.id.clone()).collect::<Vec<_>>(), vec![c.id_of(&b)]);
    assert!(read.deleted.len() == 1 && read.deleted[0].entry.is_none());
}

// ------------------------------------------------------------------------------------------------ the ledger's refusals

/// What a run fails with when the ledger refused a write and the phone has room: the typed error, its word fixed.
fn ledger_refused() -> PortError {
    PortError::Failed { what: gcb_engine::backup::engine::LEDGER_REFUSED.to_owned() }
}

/// Kotlin ends a run `PhoneFull` only for `LedgerFull`. Any other throw of a ledger write leaves `run` as thrown, after the
/// target was put down (`finally`): here the run fails with a typed error of a fixed word (never a panic: a host whose
/// library aborts on one would not outlive it) and is never taken for a full phone.
#[test]
fn a_ledger_that_refuses_a_write_while_the_phone_has_room_fails_the_run_and_is_not_a_full_phone() {
    let c = Cloud::new();
    let a = c.phone.add(1, 400);
    c.ledger.refusing.store(true, Ordering::SeqCst);
    let target = c.target();
    let ended = c.try_run(&target, std::slice::from_ref(&a), &NoControl);
    assert_eq!(ended.err(), Some(ledger_refused()), "no ending of a run says it: not PhoneFull, not Complete, and not the ledger's own words");
    // The target was put down first, as Kotlin's `finally` does: the object's entry is in the list, not only in the journal.
    assert_eq!(c.index_entries().len(), 1);
    assert_eq!(c.index().pending_count().unwrap(), 0);
    assert!(copied(&c, &c.ledger).is_empty());
    assert!(c.ledger.last_run(c.target_id.clone()).is_none(), "Kotlin's throw leaves `run` before `result()`: no last run is written");
    // A ledger with no room is still the run's own ending.
    c.ledger.refusing.store(false, Ordering::SeqCst);
    *c.ledger.full_after_records.lock().unwrap() = Some(0);
    let r = c.run(&c.target(), &[a.clone(), c.phone.add(2, 400)]);
    assert_eq!(r.end, BackupEnd::PhoneFull);
    // And once it takes writes the file is found in the bucket, not sent twice.
    *c.ledger.full_after_records.lock().unwrap() = None;
    let before = c.bucket.count(Method::Put, &format!("o/{}", c.id_of(&a)));
    let r = c.run(&c.target(), std::slice::from_ref(&a));
    assert_eq!((r.end, r.copied + r.already_there, c.bucket.count(Method::Put, &format!("o/{}", c.id_of(&a)))), (BackupEnd::Complete, 1, before));
}

/// The same for the rows settled against the list, and for the late deletions written after the run.
#[test]
fn a_ledger_that_refuses_to_settle_a_deletion_fails_the_run_and_is_not_a_full_phone() {
    let c = Cloud::new();
    let (a, b) = (c.phone.add(1, 400), c.phone.add(2, 400));
    c.run(&c.target(), std::slice::from_ref(&a));
    let at = later(&c);
    put_segment(&c, &[del(&c.id_of(&a), at, at + 30 * DAY)]);
    c.ledger.refusing.store(true, Ordering::SeqCst);
    let before = puts(&c);
    let target = c.target();
    let ended = c.try_run(&target, &[a.clone(), b.clone()], &NoControl);
    assert_eq!(ended.err(), Some(ledger_refused()), "the row could not be moved and the phone is not full");
    assert_eq!(puts(&c), before, "nothing was sent by a run that could not settle its ledger");
    c.ledger.refusing.store(false, Ordering::SeqCst);
    let r = c.run(&c.target(), &[a.clone(), b.clone()]);
    assert_eq!((r.end, r.copied, r.removed), (BackupEnd::Complete, 1, 1));
}

/// The late deletions are written after the run ended (Kotlin's `finally`, after `result()` wrote "last run"): a ledger
/// that took every write of the run and refuses these fails the run all the same, with its "last run" written, and the
/// next run's read of the list settles the row.
#[test]
fn a_ledger_that_takes_the_runs_writes_and_refuses_the_late_deletions_fails_the_run_after_its_last_run_was_written() {
    let c = Cloud::new();
    let (a, b) = (c.phone.add(1, 400), c.phone.add(2, 400));
    let at = later(&c);
    // Another device deletes the first file's id while this run goes on (as its object arrives).
    let (name, sealed) = sealed_segment(&c.master, 1, &[del(&c.id_of(&a), at, at + 30 * DAY)]);
    let (bucket, ledger, object) = (c.bucket.clone(), c.ledger.clone(), format!("o/{}", c.id_of(&a)));
    let planted = Arc::new(AtomicBool::new(false));
    let flag = planted.clone();
    c.bucket.on_request(move |s| {
        if s.method == Method::Put && s.key == object && !flag.swap(true, Ordering::SeqCst) {
            bucket.put(&name, &sealed);
        }
        // The run's own segment is stored when the run ends, after every file's row was written: from here the ledger refuses.
        if s.method == Method::Put && s.key.starts_with("x/") {
            ledger.refusing.store(true, Ordering::SeqCst);
        }
    });
    let ended = c.try_run(&c.target_with(Opts { uploads: 1, ..c.opts() }), &[a.clone(), b.clone()], &NoControl);
    c.bucket.clear_on_request();
    assert!(planted.load(Ordering::SeqCst));
    assert_eq!(ended.err(), Some(ledger_refused()), "not Complete: a row names a file no list names, and the phone is not full");
    assert_eq!(copied(&c, &c.ledger), keys(&[&a, &b]), "both rows were written by the run, and the first could not be moved");
    let last = c.ledger.last_run(c.target_id.clone()).expect("the run's own ending was made before the refusal");
    assert_eq!((last.copied, last.complete), (2, true));
    assert_eq!(c.index().read().unwrap().entries.iter().map(|e| e.id.clone()).collect::<Vec<_>>(), vec![c.id_of(&b)], "the target was put down first");
    // The next run that has a file to send reads the list and settles the row.
    c.ledger.refusing.store(false, Ordering::SeqCst);
    let r = c.run(&c.target(), &[a.clone(), b.clone(), c.phone.add(3, 400)]);
    assert_eq!((r.end, r.copied, r.removed), (BackupEnd::Complete, 1, 1));
    assert_eq!(removed(&c, &c.ledger)[&a.key], (format!("o/{}", c.id_of(&a)), at));
}

#[test]
fn entries_an_earlier_run_left_in_the_journal_are_looked_at_before_they_are_stored() {
    let c = Cloud::new();
    let (a, b) = (c.phone.add(1, 400), c.phone.add(2, 400));
    // The run's segments cannot be stored: both entries wait in the journal.
    let refusing = Arc::new(AtomicBool::new(true));
    let on = refusing.clone();
    c.bucket.inject(100_000, Fault::status(503, "SlowDown"), move |s| on.load(Ordering::SeqCst) && s.method == Method::Put && s.key.starts_with("x/"));
    c.run(&c.target(), &[a.clone(), b.clone()]);
    assert_eq!(c.index().pending_count().unwrap(), 2);
    refusing.store(false, Ordering::SeqCst);
    let at = later(&c);
    put_segment(&c, &[del(&c.id_of(&a), at, at + 30 * DAY)]);
    let third = c.phone.add(3, 400);
    c.run(&c.target(), &[a.clone(), b.clone(), third.clone()]);
    let read = c.index().read().unwrap();
    let stored: HashSet<String> = read.entries.iter().map(|e| e.id.clone()).collect();
    assert_eq!(stored, [c.id_of(&b), c.id_of(&third)].into_iter().collect());
    assert!(read.deleted.len() == 1 && read.deleted[0].entry.is_none(), "the entry that waited for the deleted id was dropped, not stored");
    assert_eq!(c.index().pending_count().unwrap(), 0);
    assert_eq!(removed(&c, &c.ledger)[&a.key], (format!("o/{}", c.id_of(&a)), at));
}

#[test]
fn a_look_at_the_new_segments_that_fails_part_way_marks_none_as_looked_at() {
    let c = Cloud::new();
    let at = later(&c);
    let (ab, cd) = ("ab".repeat(32), "cd".repeat(32));
    let first = put_segment(&c, &[del(&ab, at, at + 30 * DAY)]);
    let second = put_segment(&c, &[del(&cd, at + 5, at + 30 * DAY), del(&ab, at + 9, at + 30 * DAY)]);
    assert!(first < second);
    let (failing, key) = (Arc::new(AtomicBool::new(true)), second.clone());
    let on = failing.clone();
    c.bucket.inject(100_000, Fault::status(503, "SlowDown"), move |s| on.load(Ordering::SeqCst) && s.method == Method::Get && s.key == key);
    let mut seen = HashSet::new();
    assert!(c.index().new_tombstones(&mut seen).is_err(), "a segment could not be read");
    assert!(seen.is_empty(), "nothing is marked: the first segment's deletion would be lost with it");
    failing.store(false, Ordering::SeqCst);
    let found = c.index().new_tombstones(&mut seen).unwrap();
    assert_eq!(found, [(ab, at + 9), (cd, at + 5)].into_iter().collect());
    let names: HashSet<String> = [first, second].iter().map(|n| n.trim_start_matches("x/").to_owned()).collect();
    assert_eq!(seen, names);
    assert!(c.index().new_tombstones(&mut seen).unwrap().is_empty(), "and a look after that reads nothing again");
}

struct Told(Mutex<Vec<u64>>);

impl Control for Told {
    fn list_read(&self, bytes: u64) {
        self.0.lock().unwrap().push(bytes);
    }
}

#[test]
fn the_bytes_of_the_list_read_before_a_file_is_sent_are_told_to_the_host() {
    let c = Cloud::new();
    let told = Told(Mutex::new(Vec::new()));
    c.run_with(&c.target(), &[c.phone.add(11, 400)], &told);
    assert!(told.0.lock().unwrap().is_empty(), "an empty list costs nothing");
    let segments: u64 = c.segments().iter().map(|k| c.object(k).len() as u64).sum();
    assert!(segments > 0);
    c.run_with(&c.target(), &[c.phone.add(12, 400)], &told);
    assert_eq!(*told.0.lock().unwrap(), vec![segments], "the segments it fetched, once");
    // A run with nothing to send reads no list and tells nothing.
    c.run_with(&c.target(), &[], &told);
    assert_eq!(told.0.lock().unwrap().len(), 1);
}

/// The carried finding P3-5: a target cannot pass the question by. The trait gives no answer of its own, so every target
/// says what its list holds, or says that nothing is ever deleted from it.
#[test]
fn a_target_must_answer_what_was_deleted_the_trait_has_no_answer_of_its_own() {
    let source = include_str!("../src/backup/target.rs");
    assert!(source.contains("fn deletions(&self, asked: &HashSet<String>) -> Result<Option<Deletions>, Fail>;"));
    assert!(!source.contains("fn deletions(&self, _asked"), "a default would turn the filter off without a word");
}

// ---------------------------------------------------------------------------------------------------------- back up again

const BUCKET_NOW: i64 = 1_900_000_000_000;
const HOUR: i64 = 3_600_000;

/// A bucket whose file `a` was deleted (tombstone at `deleted_at`, its objects still held) and a ledger that has settled it
/// and whose removed row is marked "Back up again". The phone's clock is 300 days behind the bucket's.
fn marked_again(deleted_at: i64) -> (Cloud, BackupSource, BackupSource) {
    let c = Cloud::new();
    c.bucket.set_now_ms(BUCKET_NOW);
    c.clock.set(BUCKET_NOW - 300 * DAY);
    let a = c.phone.add(1, 400);
    c.run(&c.target(), std::slice::from_ref(&a));
    put_segment(&c, &[del(&c.id_of(&a), deleted_at, deleted_at)]);
    let b = c.phone.add(2, 400);
    c.run(&c.target(), &[a.clone(), b.clone()]);
    let row = c.ledger.removed(c.target_id.clone()).remove(0);
    assert_eq!((row.key.as_str(), row.at_ms, row.again), (a.key.as_str(), deleted_at, false));
    c.ledger.record_removed(c.target_id.clone(), gcb_engine::ports::BackupRemoved { again: true, ..row }).unwrap();
    c.bucket.clear_requests();
    (c, a, b)
}

fn put_prefixes(c: &Cloud) -> Vec<String> {
    c.bucket.requests().iter().filter(|s| s.method == Method::Put).map(|s| s.key.chars().take(2).collect()).collect()
}

/// The greatest time of any entry of `id`, and whether a tombstone decides it.
fn latest_entry(c: &Cloud, id: &str) -> (Option<i64>, bool) {
    let read = c.index().read().unwrap();
    let live = read.entries.iter().find(|e| e.id == id).map(|e| e.at_ms);
    (live, read.deleted.iter().any(|d| d.tombstone.id == id))
}

#[test]
fn back_up_again_sends_a_new_copy_later_than_the_tombstone_at_once() {
    // Deleted an hour ago by the bucket's time, and deleted by a writer whose time is ahead of the bucket's.
    for (deleted_at, entry_at) in [(BUCKET_NOW - HOUR, BUCKET_NOW), (BUCKET_NOW + 5 * DAY, BUCKET_NOW + 5 * DAY + 1)] {
        let (c, a, b) = marked_again(deleted_at);
        let id = c.id_of(&a);
        assert!(c.object_keys().contains(&format!("o/{id}")), "held: its old object is still there");
        // A file that gives no thumbnail, and a second new file behind it, one at a time.
        let third = c.phone.add(3, 400);
        let target = c.target_with(Opts { uploads: 1, thumbnails: Arc::new(gcb_engine::testkit::s3::Thumbs(None)), ..c.opts() });
        let r = c.run(&target, &[a.clone(), b.clone(), third.clone()]);
        assert_eq!((r.end, r.copied, r.already_there, r.removed), (BackupEnd::Complete, 2, 0, 0));
        assert_eq!(put_prefixes(&c), ["t/", "o/", "x/", "o/", "x/"], "the thumbnail, the original, and its segment at once; then the other file");
        assert!(c.open_thumb(&id).is_empty(), "an empty thumbnail when the file gives none");
        // The phone's clock is far behind: the entry is later than the tombstone all the same, by the bucket's clock.
        assert_eq!(latest_entry(&c, &id), (Some(entry_at), false));
        assert_eq!(latest_entry(&c, &c.id_of(&third)).0, Some(c.clock.now_ms()), "an id no tombstone names is dated by the phone, as ever");
        assert!(removed(&c, &c.ledger).is_empty());
        assert_eq!(copied(&c, &c.ledger), keys(&[&a, &b, &third]));
    }
}

#[test]
fn with_no_time_from_the_bucket_a_copy_sent_again_gets_no_entry_and_the_file_fails() {
    let (c, a, b) = marked_again(BUCKET_NOW - HOUR);
    c.bucket.quirks(|q| q.no_date = true);
    let r = c.run(&c.target(), &[a.clone(), b.clone()]);
    assert_eq!((r.end, r.copied, r.failed), (BackupEnd::Complete, 0, 1));
    assert_eq!(latest_entry(&c, &c.id_of(&a)), (None, true), "no entry was dated by the phone in the bucket's place");
    assert_eq!(c.index().pending_count().unwrap(), 0);
    assert_eq!(removed(&c, &c.ledger).len(), 1, "the row waits, marked as it was");
    // The next run, with the bucket's time again, sends it.
    c.bucket.quirks(|q| q.no_date = false);
    assert_eq!(c.run(&c.target(), &[a.clone(), b]).copied, 1);
    assert_eq!(latest_entry(&c, &c.id_of(&a)), (Some(BUCKET_NOW), false));
}

// ------------------------------------------------------------------------------------------------------------ the marker

fn marker_puts(c: &Cloud) -> usize {
    c.bucket.requests().iter().filter(|s| s.method == Method::Put && s.key == "repo.json").count()
}

fn version(c: &Cloud) -> i32 {
    let r = repo::parse_repo(&c.object("repo.json")).unwrap();
    assert!(r.is_for(&c.code), "it is this code's marker");
    r.version
}

/// A run that has one new file to send.
fn run_one(c: &Cloud, id: i64) -> BackupEnd {
    c.run(&c.target(), &[c.phone.add(id, 400)]).end
}

#[test]
fn a_good_marker_of_version_one_over_a_deletion_is_raised_by_a_run_after_the_index_was_read() {
    let c = Cloud::new();
    // The phone's clock is three days off the bucket's.
    c.bucket.set_now_ms(BUCKET_NOW);
    c.clock.set(BUCKET_NOW + 3 * DAY);
    let at = later(&c);
    let segment = put_segment(&c, &[del(&"ab".repeat(32), at, at + 1)]);
    c.bucket.clear_requests();
    assert_eq!(run_one(&c, 1), BackupEnd::Complete);
    assert_eq!((marker_puts(&c), version(&c)), (1, 2));
    let mine = c.bucket.requests();
    let put = mine.iter().position(|s| s.method == Method::Put && s.key == "repo.json").unwrap();
    assert!(mine[..put].iter().any(|s| s.method == Method::Get && s.key == segment), "the segment was read before it");
    assert_eq!(c.object("repo.json"), repo::repo_json_of(&c.code, 2, Some(BUCKET_NOW)).unwrap(), "with the time of the raise, by the bucket's clock");
    // Raised once: the next run finds 2 and leaves it.
    assert_eq!(run_one(&c, 2), BackupEnd::Complete);
    assert_eq!(marker_puts(&c), 1);
}

#[test]
fn a_run_that_reads_the_list_only_for_its_deletions_raises_the_marker_too() {
    let c = Cloud::new();
    // The weekly check is not due in the second run: the list is read only to settle the deletions.
    assert_eq!(run_one(&c, 1), BackupEnd::Complete);
    let at = later(&c);
    put_segment(&c, &[del(&"ab".repeat(32), at, at + 1)]);
    c.bucket.clear_requests();
    assert_eq!(run_one(&c, 2), BackupEnd::Complete);
    assert_eq!((marker_puts(&c), version(&c)), (1, 2));
}

#[test]
fn a_good_marker_of_version_one_over_plain_entries_is_left_as_it_is() {
    let c = Cloud::new();
    let before = c.object("repo.json");
    assert_eq!(run_one(&c, 1), BackupEnd::Complete);
    assert_eq!(run_one(&c, 2), BackupEnd::Complete);
    assert_eq!(marker_puts(&c), 0);
    assert_eq!(c.object("repo.json"), before);
}

#[test]
fn a_device_that_saw_the_marker_say_two_raises_a_good_one_again_over_plain_entries() {
    let c = Cloud::new();
    assert_eq!(run_one(&c, 1), BackupEnd::Complete);
    // A version 1 app wrote its marker over the bucket since this device saw it say 2.
    c.state().saw_format(2).unwrap();
    assert_eq!(run_one(&c, 2), BackupEnd::Complete);
    assert_eq!((marker_puts(&c), version(&c)), (1, 2));
}

#[test]
fn a_raise_the_bucket_loses_is_logged_and_the_run_goes_on_and_the_next_run_raises() {
    let c = Cloud::new();
    let at = later(&c);
    put_segment(&c, &[del(&"ab".repeat(32), at, at + 1)]);
    let losing = Arc::new(AtomicBool::new(true));
    let on = losing.clone();
    c.bucket.inject(100_000, Fault::status(503, "SlowDown"), move |s| on.load(Ordering::SeqCst) && s.method == Method::Put && s.key == "repo.json");
    let r = c.run(&c.target(), &[c.phone.add(1, 400)]);
    assert_eq!((r.end, r.copied), (BackupEnd::Complete, 1));
    assert_eq!(version(&c), 1);
    assert!(c.log.all().iter().any(|l| l.contains("raise: the marker could not be raised now, the run goes on")));
    losing.store(false, Ordering::SeqCst);
    assert_eq!(run_one(&c, 2), BackupEnd::Complete);
    assert_eq!(version(&c), 2);
}

#[test]
fn a_marker_another_device_wrote_while_the_list_was_read_is_not_written_over_by_the_raise() {
    let c = Cloud::new();
    let at = later(&c);
    let segment = put_segment(&c, &[del(&"ab".repeat(32), at, at + 1)]);
    // Another device raises the marker (with its own raise time) while this run reads the segment.
    let theirs = repo::repo_json_of(&c.code, 2, Some(at)).unwrap();
    let (bucket, text) = (c.bucket.clone(), theirs.clone());
    c.bucket.on_request(move |s| {
        if s.method == Method::Get && s.key == segment {
            bucket.put("repo.json", &text);
        }
    });
    c.bucket.clear_requests();
    assert_eq!(run_one(&c, 1), BackupEnd::Complete);
    c.bucket.clear_on_request();
    assert_eq!(marker_puts(&c), 0);
    assert_eq!(c.object("repo.json"), theirs);
}

// ----------------------------------------------------------------------------------------------------------- the journal

/// A keep whose reads fail while `unreadable` is set (a file whose mode forbids it): writes go through. While `no_replace`
/// is set a file is not written whole (appends still go through).
#[derive(Default)]
struct Shut {
    inner: MemStore,
    unreadable: AtomicBool,
    no_replace: AtomicBool,
}

impl Store for Shut {
    fn read(&self, name: String) -> Result<Option<Vec<u8>>, PortError> {
        if self.unreadable.load(Ordering::SeqCst) {
            return Err(PortError::Failed { what: "read".to_owned() });
        }
        self.inner.read(name)
    }
    fn read_range(&self, name: String, offset: u64, len: u64) -> Result<Option<Vec<u8>>, PortError> {
        self.inner.read_range(name, offset, len)
    }
    fn replace(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError> {
        if self.no_replace.load(Ordering::SeqCst) {
            return Err(PortError::Full);
        }
        self.inner.replace(name, bytes)
    }
    fn append(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError> {
        self.inner.append(name, bytes)
    }
    fn delete(&self, name: String) -> Result<(), PortError> {
        self.inner.delete(name)
    }
    fn list(&self, prefix: String) -> Result<Vec<StoreEntry>, PortError> {
        self.inner.list(prefix)
    }
    fn touch(&self, name: String) -> Result<(), PortError> {
        self.inner.touch(name)
    }
    fn free_bytes(&self) -> u64 {
        self.inner.free_bytes()
    }
    fn locate(&self, name: String) -> Option<String> {
        self.inner.locate(name)
    }
}

fn index_over(rig: &IndexRig, keep: &Arc<Shut>) -> CloudIndex {
    CloudIndex::new(rig.client(), rig.keys.clone(), Some(keep.clone() as Arc<dyn Store>), Arc::new(CloudState::memory()), rig.rng.clone() as Arc<dyn Rng>, &rig.stamp)
}

#[test]
fn a_journal_that_cannot_be_read_is_never_taken_for_an_empty_one_and_its_entries_are_stored_once_it_can_be() {
    let rig = IndexRig::new();
    let keep = Arc::new(Shut::default());
    let first = index_over(&rig, &keep);
    for n in 1..=3 {
        first.add(rig.entry(n, i64::from(n))).unwrap();
    }
    keep.unreadable.store(true, Ordering::SeqCst);
    let index = index_over(&rig, &keep);
    for ask in 1..=2 {
        assert!(index.pending_count().is_err(), "ask {ask}: an unread journal answered how many entries wait");
    }
    assert!(index.flush().is_err(), "a flush went on over a journal that was not read");
    assert!(index.add(rig.entry(4, 4)).is_err(), "an entry was put beside records that were not read");
    assert!(index.drop_ids(&HashSet::new()).is_err() && index.graves().is_err() && index.seed(Vec::new()).is_err());
    assert!(rig.segments().is_empty());
    keep.unreadable.store(false, Ordering::SeqCst);
    assert_eq!(index.pending_count().unwrap(), 3, "the same index, once the file can be read");
    index.flush().unwrap();
    let stored: HashSet<String> = rig.index_entries().into_iter().map(|e| e.id).collect();
    assert_eq!(stored, (1..=3).map(|n| rig.entry(n, 0).id).collect());
    assert_eq!(index_over(&rig, &keep).pending_count().unwrap(), 0);
}

/// One journal record of `line`, sealed as the removal writer's `bury` seals it (this engine has no such call yet).
fn journal_record(keys: &gcb_engine::backup::journal::RunKeys, stamp: &str, line: &str) -> Vec<u8> {
    let nonce = [9u8; 12];
    let mut buf = line.as_bytes().to_vec();
    let ad = format!("gcb1/journal/{stamp}");
    let tag = Aes256Gcm::new(keys.cloud.journal_key().into()).encrypt_inout_detached((&nonce).into(), ad.as_bytes(), buf.as_mut_slice().into()).unwrap();
    let blob = [&nonce[..], &buf, &tag[..]].concat();
    [&(blob.len() as u32).to_be_bytes()[..], &blob].concat()
}

#[test]
fn a_tombstone_that_waits_in_the_journal_is_kept_by_a_run_and_never_stored_by_it() {
    let c = Cloud::new();
    let a = c.phone.add(1, 400);
    c.run(&c.target(), std::slice::from_ref(&a));
    // What a removal killed before its segment leaves.
    let now = c.clock.now_ms();
    let t = Tombstone { id: c.id_of(&a), at_ms: now + 5, purge_after_ms: now + 5 };
    assert_eq!(journal::tombstone_line(&t), del(&t.id, t.at_ms, t.purge_after_ms));
    c.keep.append(journal::FILE.to_owned(), journal_record(&c.keys, &c.stamp, &journal::tombstone_line(&t))).unwrap();
    assert_eq!(c.index().graves().unwrap(), vec![t.clone()], "it is there after a restart");
    assert_eq!(c.index().pending_count().unwrap(), 0, "and it is no entry that waits");
    // A run with two files: its entries go into the journal beside it, and its flush writes the journal again.
    let r = c.run(&c.target(), &[a.clone(), c.phone.add(2, 400), c.phone.add(3, 400)]);
    assert_eq!((r.end, r.copied), (BackupEnd::Complete, 2));
    let read = c.index().read().unwrap();
    assert!(read.deleted.is_empty() && !read.raises_marker, "a run's own segment does not carry it");
    assert_eq!(read.entries.len(), 3);
    assert_eq!(c.index().graves().unwrap(), vec![t.clone()]);
    assert_eq!(version(&c), 1);
    // Dropping entries writes the journal again too, and so does a later flush: the tombstone stays through both.
    let index = c.index();
    index.add(c.index_entries().remove(0)).unwrap();
    assert_eq!(index.drop_ids(&[c.id_of(&a)].into_iter().collect()).unwrap() + index.pending_count().unwrap(), 1);
    index.flush().unwrap();
    assert_eq!(c.index().graves().unwrap(), vec![t]);
    // What was read is given up on `reopen`: a tombstone another holder left since is seen.
    let later_one = Tombstone { id: "cd".repeat(32), at_ms: now + 7, purge_after_ms: now + 9 };
    c.keep.append(journal::FILE.to_owned(), journal_record(&c.keys, &c.stamp, &journal::tombstone_line(&later_one))).unwrap();
    assert_eq!(index.graves().unwrap().len(), 1);
    index.reopen();
    assert_eq!(index.graves().unwrap().len(), 2);
}

#[test]
fn a_journal_record_is_a_tombstone_only_when_it_is_one_whole_del_line() {
    let id = "ab".repeat(32);
    assert_eq!(journal::tombstone_of_line(&del(&id, 5, 9)), Some(Tombstone { id: id.clone(), at_ms: 5, purge_after_ms: 9 }));
    // A purge time before the deletion is a damaged tombstone; an entry, a newer kind and two lines in one record are none.
    for line in [del(&id, 9, 5), "{}".to_owned(), format!("{{\"v\":2,\"k\":\"other\",\"id\":\"{id}\"}}"), format!("{}\n{}", del(&id, 5, 9), del(&id, 6, 9))] {
        assert_eq!(journal::tombstone_of_line(&line), None, "{line}");
    }
}

// ------------------------------------------------------------------------------------------------------------- listed

fn target_over(c: &Cloud, keep: Arc<dyn Store>) -> BucketBackupTarget {
    let o = c.opts();
    BucketBackupTarget::new(TargetParts {
        client: c.client(),
        keys: c.keys.clone(),
        code: Zeroizing::new(o.code),
        keep: Some(keep),
        stamp: c.stamp.clone(),
        target_id: c.target_id.clone(),
        thumbnails: o.thumbnails,
        is_private: Arc::new(|_: &BackupSource| false),
        clock: c.clock.clone() as Arc<dyn Clock>,
        rng: c.rng.clone() as Arc<dyn Rng>,
        log: c.log.clone() as Arc<dyn Log>,
        uploads_at_once: o.uploads,
        contents: None,
        flush_every: o.flush_every,
        adopt_at_most: o.adopt_at_most,
    })
}

fn three(c: &Cloud) -> Vec<BackupSource> {
    (1..=3).map(|n| c.phone.add(n, 700 + n as usize)).collect()
}

#[test]
fn a_run_whose_index_reached_the_bucket_is_listed() {
    let c = Cloud::new();
    let target = c.target();
    assert_eq!(c.run(&target, &three(&c)).copied, 3);
    assert!(target.listed());
    assert_eq!(c.index_entries().len(), 3);
}

#[test]
fn a_run_whose_segment_could_not_be_stored_is_not_listed_and_is_once_it_can_be() {
    let c = Cloud::new();
    let refusing = Arc::new(AtomicBool::new(true));
    let on = refusing.clone();
    c.bucket.inject(100_000, Fault::status(500, "InternalError"), move |s| on.load(Ordering::SeqCst) && s.method == Method::Put && s.key.starts_with("x/"));
    let target = c.target();
    let r = c.run(&target, &three(&c));
    assert_eq!((r.end, r.copied), (BackupEnd::Complete, 3), "the run's ending does not say it");
    assert!(!target.listed());
    assert!(c.segments().is_empty());
    assert_eq!(c.journal_count(), 3);
    // Asked again once the bucket takes the segment: it is stored by the question itself, with nothing uploaded again.
    refusing.store(false, Ordering::SeqCst);
    let originals = c.object_keys().len();
    assert!(target.listed());
    assert_eq!((c.index_entries().len(), c.journal_count(), c.object_keys().len()), (3, 0, originals));
    // A new target after a restart stores the journal when asked without a run: here there is nothing left, and it says so.
    assert!(c.target().listed());
}

#[test]
fn a_journal_that_cannot_be_read_is_not_listed_and_is_stored_whole_once_it_can_be() {
    let c = Cloud::new();
    let keep = Arc::new(Shut::default());
    let refusing = Arc::new(AtomicBool::new(true));
    let on = refusing.clone();
    c.bucket.inject(100_000, Fault::status(500, "InternalError"), move |s| on.load(Ordering::SeqCst) && s.method == Method::Put && s.key.starts_with("x/"));
    c.run(&target_over(&c, keep.clone()), &three(&c));
    refusing.store(false, Ordering::SeqCst);
    // After a restart the journal cannot be read: its three entries are not known, and that is not "nothing waits".
    keep.unreadable.store(true, Ordering::SeqCst);
    let later = target_over(&c, keep.clone());
    assert!(!later.listed(), "an unread journal is not an empty one");
    assert!(!later.listed());
    assert!(c.segments().is_empty(), "nothing was stored from a journal that was not read");
    // The end of a run that looked at the bucket stores the journal (`finish_run` leaves it alone otherwise, so the run has
    // to have looked for this to say anything): over a journal it cannot read it stores nothing and drops nothing.
    assert!(later.preflight().is_err(), "the look went through and its flush did not: the journal is not read");
    later.finish_run();
    assert!(c.segments().is_empty());
    keep.unreadable.store(false, Ordering::SeqCst);
    assert_eq!(later.index().pending_count().unwrap(), 3, "no entry was dropped meanwhile");
    // The same call on the same target, once the file can be read: it is the run's end that stores them.
    later.finish_run();
    assert_eq!(c.index_entries().len(), 3);
    assert!(later.listed());
    assert!(later.index().pending_count().unwrap() == 0);
}

#[test]
fn a_bucket_that_was_refused_is_not_listed_while_entries_wait_and_nothing_is_written_into_it() {
    let c = Cloud::new();
    let refusing = Arc::new(AtomicBool::new(true));
    let on = refusing.clone();
    c.bucket.inject(100_000, Fault::status(500, "InternalError"), move |s| on.load(Ordering::SeqCst) && s.method == Method::Put && s.key.starts_with("x/"));
    c.run(&c.target(), &three(&c));
    refusing.store(false, Ordering::SeqCst);
    assert_eq!(c.journal_count(), 3);
    // Another app of a later format took the bucket over since: the run is refused, and the question does not look again.
    c.bucket.put("repo.json", format!("{{\"gcb\":3,\"check\":\"{}\"}}", repo::check(&c.code)).as_bytes());
    c.bucket.clear_requests();
    let target = c.target();
    assert_eq!(c.run(&target, &[c.phone.add(4, 700)]).end, BackupEnd::Cloud(gcb_engine::error::CloudWhy::NewerFormat));
    let asked = c.bucket.requests().len();
    assert!(!target.listed(), "three entries are in no list a restore reads");
    assert_eq!(c.bucket.requests().len(), asked, "a refused bucket is not asked again");
    assert!(c.bucket.requests().iter().all(|s| !matches!(s.method, Method::Put | Method::Post | Method::Delete)), "nothing is written");
    assert_eq!(c.journal_count(), 3);
}
