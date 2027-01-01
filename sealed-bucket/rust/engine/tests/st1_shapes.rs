//! What main's Kotlin gained in the ledger and the run's progress (docs/RUST_WIRING.md section 11, rows 7, 8 and 14), with the
//! real engine, target and client over `MemBucket`: the ledger row of an own upload keeps the hash of what was sealed and the
//! bucket's tag (Kotlin BucketBackupEngineTest, "what the ledger keeps of an upload"), a file deleted from the backup on
//! purpose is left out of a run and counted, and the progress says which bytes were never sent.

mod common;

use common::s3::{Cloud, Opts};
use gcb_engine::backup::endings;
use gcb_engine::backup::engine::{BackupEngine, BackupResult, Control, NoNotes, Progress};
use gcb_engine::backup::keyed_uploads::{Attempt, Halt};
use gcb_engine::backup::plan::LedgerFacts;
use gcb_engine::backup::target::KeyedTarget;
use gcb_engine::error::BackupEnd;
use gcb_engine::ports::{BackupRecord, BackupRemoved, BackupSkip, BackupSource, FileStat, Ledger, Method, PortError, SourceReader};
use gcb_engine::testkit::s3::MemoryLedger;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};

fn row(c: &Cloud, s: &BackupSource) -> BackupRecord {
    c.ledger.row(&c.target_id, &s.key).unwrap_or_else(|| panic!("no row"))
}

fn md5_hex(bytes: &[u8]) -> String {
    gcb_core::to_hex(&gcb_engine::md5::md5(bytes))
}

fn head_tag(c: &Cloud, id: &str) -> Option<String> {
    c.client().head(&format!("o/{id}")).unwrap().and_then(|h| h.etag).map(|t| t.trim_matches('"').to_owned())
}

// ------------------------------------------------------------------------------- row 7: what the ledger keeps of an upload

#[test]
fn the_ledger_row_of_an_upload_keeps_the_hash_of_what_was_sealed_and_the_tag_the_bucket_gave_it() {
    let c = Cloud::new();
    let a = c.phone.add(1, 3000);
    let empty = c.phone.add(2, 0);
    assert_eq!(c.run(&c.target(), &[a.clone(), empty.clone()]).end, BackupEnd::Complete);
    for s in [&a, &empty] {
        let id = c.id_of(s);
        let row = row(&c, s);
        // The hash is of the plain bytes the object really holds, and the tag is the bucket's own of the sealed bytes it stored.
        assert_eq!(row.sha256, Some(gcb_core::hash::sha256_hex(&c.open_original(&id))));
        assert_eq!(row.copy_tag, Some(md5_hex(&c.object(&format!("o/{id}")))));
        assert_eq!(row.copy_tag, head_tag(&c, &id));
    }
}

/// Answers `other` for every file, whatever the phone holds.
struct Other(Vec<u8>);

impl SourceReader for Other {
    fn read(&self, _: BackupSource, offset: u64, len: u64) -> Result<Option<Vec<u8>>, PortError> {
        let from = (offset as usize).min(self.0.len());
        Ok(Some(self.0[from..(from + len as usize).min(self.0.len())].to_vec()))
    }

    fn stat(&self, _: BackupSource) -> Option<FileStat> {
        None
    }
}

#[test]
fn the_hash_kept_is_of_the_bytes_that_were_sent_not_of_the_file_as_it_was_planned() {
    let c = Cloud::new();
    let a = c.phone.add(1, 5000);
    let planned = c.phone.content(1);
    // The file's bytes are other ones by the time it is read for the upload (same size, same time).
    let other: Vec<u8> = (0..5000usize).map(|i| (i * 7 + 3) as u8).collect();
    let engine = BackupEngine { ledger: c.ledger.clone(), reader: Arc::new(Other(other.clone())), clock: c.clock.clone() };
    assert_eq!(engine.run(&c.target(), std::slice::from_ref(&a), &gcb_engine::backup::engine::NoControl, &NoNotes, &c.cancel()).unwrap().end, BackupEnd::Complete);
    let row = row(&c, &a);
    assert_eq!(row.sha256, Some(gcb_core::hash::sha256_hex(&other)));
    assert_ne!(row.sha256, Some(gcb_core::hash::sha256_hex(&planned)));
    assert_eq!(c.open_original(&c.id_of(&a)), other);
}

#[test]
fn a_bucket_whose_tag_is_not_the_checksum_of_the_bytes_sent_keeps_no_hash_and_no_tag() {
    let c = Cloud::new();
    // A bucket that encrypts with a key of its own: its ETag looks like an MD5 and is not one.
    c.bucket.quirks(|q| q.encryption_headers = vec![("x-amz-server-side-encryption".to_owned(), "aws:kms".to_owned())]);
    let a = c.phone.add(1, 3000);
    assert_eq!(c.run(&c.target(), std::slice::from_ref(&a)).end, BackupEnd::Complete);
    let row = row(&c, &a);
    assert_eq!((row.sha256, row.copy_tag), (None, None));
}

#[test]
fn a_file_found_already_in_the_bucket_gets_a_row_with_no_hash_and_no_tag() {
    let c = Cloud::new();
    let a = c.phone.add(1, 3000);
    assert_eq!(c.run(&c.target(), std::slice::from_ref(&a)).end, BackupEnd::Complete);
    // The ledger is lost: the next run finds the object by its id and writes the row again, with nothing of an upload it did not make.
    let fresh = Arc::new(MemoryLedger::new());
    let r = c.engine_with(fresh.clone()).run(&c.target(), std::slice::from_ref(&a), &gcb_engine::backup::engine::NoControl, &NoNotes, &c.cancel()).unwrap();
    assert_eq!((r.end, r.copied, r.already_there), (BackupEnd::Complete, 0, 1));
    let row = fresh.row(&c.target_id, &a.key).unwrap();
    assert_eq!(row.dest_path, format!("o/{}", c.id_of(&a)));
    assert_eq!((row.sha256, row.copy_tag), (None, None));
}

#[test]
fn a_duplicate_gets_a_row_with_no_hash_and_no_tag_and_the_progress_says_its_bytes_were_not_sent() {
    let c = Cloud::new();
    let a = c.phone.add(1, 3000);
    assert_eq!(c.run(&c.target(), std::slice::from_ref(&a)).end, BackupEnd::Complete);
    // The same bytes under another folder, name and time: another id, found by its hash alone.
    let twin = c.phone.add_as(2, "copy_2.jpg", "Pictures/", 3000, 1_700_000_002_000);
    c.phone.put(2, c.phone.content(1));
    let new = c.phone.add(3, 700);
    let seen = Seen::default();
    let target = c.target_with(Opts { uploads: 1, contents: Some(c.contents()), ..c.opts() });
    let r = c.run_with(&target, &[twin.clone(), new.clone()], &seen);
    assert_eq!((r.end, r.copied, r.duplicates, r.duplicate_bytes), (BackupEnd::Complete, 1, 1, 3000));
    let held = row(&c, &twin);
    assert_eq!(held.dest_path, format!("o/{}", c.id_of(&a)));
    assert_eq!((held.sha256, held.copy_tag), (None, None));
    assert!(row(&c, &new).sha256.is_some(), "the file this run uploaded keeps its own");
    // Row 14: the bar counts the duplicate's bytes, and says they are bytes that were not sent.
    let last = seen.0.lock().unwrap().last().cloned().unwrap();
    assert_eq!((last.done, last.bytes_done, last.bytes_skipped), (2, 3700, 3000));
    assert!(seen.0.lock().unwrap().iter().all(|p| p.bytes_skipped <= p.bytes_done));
}

#[derive(Default)]
struct Seen(Mutex<Vec<Progress>>);

impl Control for Seen {
    fn progress(&self, p: Progress) {
        self.0.lock().unwrap().push(p);
    }
}

#[test]
fn a_run_with_no_duplicate_says_no_bytes_were_skipped() {
    let c = Cloud::new();
    let seen = Seen::default();
    assert_eq!(c.run_with(&c.target(), &[c.phone.add(1, 400), c.phone.add(2, 600)], &seen).end, BackupEnd::Complete);
    let all = seen.0.lock().unwrap().clone();
    assert_eq!(all.last().map(|p| (p.bytes_done, p.bytes_skipped)), Some((1000, 0)));
    assert!(all.iter().all(|p| p.bytes_skipped == 0));
}

/// Stops the copy once `on` is set.
struct StopWhen(AtomicBool);

impl Halt for StopWhen {
    fn hold(&self) -> bool {
        false
    }

    fn stop(&self) -> bool {
        self.0.load(Ordering::SeqCst)
    }
}

#[test]
fn a_try_that_is_thrown_away_leaves_no_record_for_a_later_row_of_the_same_file() {
    let c = Cloud::new();
    let a = c.phone.add(1, 3000);
    let target = c.target();
    target.preflight().unwrap();
    let copy = |stop: bool| target.copy(&a, &*c.phone, &StopWhen(AtomicBool::new(stop)), &|_| {}).unwrap();
    // An upload that committed left its record; a later try of the same file that is thrown away takes it with it, so a row
    // written for the file afterwards (found already there) keeps nothing of an upload that is not its own.
    assert_eq!(copy(false), Attempt::Copied(3000));
    assert_eq!(copy(true), Attempt::Stopped);
    assert_eq!(target.stored_as(&a), None);
    // And a committed upload's record is given once.
    assert_eq!(copy(false), Attempt::Copied(3000));
    assert_eq!(target.stored_as(&a).map(|s| s.sha256), Some(gcb_core::hash::sha256_hex(&c.phone.content(1))));
    assert_eq!(target.stored_as(&a), None);
}

#[test]
fn an_upload_in_parts_keeps_its_tag_only_when_the_buckets_tag_is_the_one_its_parts_make() {
    let c = Cloud::new();
    let size = 9 * 1024 * 1024;
    // S3's own form for parts (the MD5 of the parts' MD5s and their count): kept, and it is what a HEAD answers.
    c.bucket.quirks(|q| q.multipart_etags_of_parts = true);
    let a = c.phone.add_as(1, "VID_1.mp4", "DCIM/Camera/", size, 1_700_000_001_000);
    assert_eq!(c.run(&c.target(), std::slice::from_ref(&a)).end, BackupEnd::Complete);
    assert!(c.bucket.count(Method::Put, "o/") >= 2, "sent in parts");
    let first = row(&c, &a);
    assert_eq!(first.sha256, Some(gcb_core::hash::sha256_hex(&c.phone.content(1))));
    assert!(first.copy_tag.as_deref().unwrap_or("").ends_with("-2"));
    assert_eq!(first.copy_tag, head_tag(&c, &c.id_of(&a)));
    // A bucket with a tag of another form for parts (here the MD5 of the whole): none is kept, so nothing is taken on trust.
    c.bucket.quirks(|q| q.multipart_etags_of_parts = false);
    let b = c.phone.add_as(2, "VID_2.mp4", "DCIM/Camera/", size, 1_700_000_002_000);
    assert_eq!(c.run(&c.target(), std::slice::from_ref(&b)).end, BackupEnd::Complete);
    let other = row(&c, &b);
    assert_eq!((other.sha256, other.copy_tag), (None, None));
}

// ------------------------------------------------------------------- row 8: files deleted from the backup on purpose

fn gone(s: &BackupSource, dest: &str, again: bool) -> BackupRemoved {
    BackupRemoved { key: s.key.clone(), size_bytes: s.size_bytes, modified_ms: s.modified_ms, dest_path: dest.to_owned(), at_ms: 77, again }
}

fn run(c: &Cloud, sources: &[BackupSource]) -> BackupResult {
    c.run(&c.target(), sources)
}

#[test]
fn a_file_deleted_from_the_backup_is_left_out_of_the_run_counted_and_never_sent() {
    let c = Cloud::new();
    let (a, b) = (c.phone.add(1, 3000), c.phone.add(2, 500));
    c.ledger.record_removed(c.target_id.clone(), gone(&a, "o/ab", false)).unwrap();
    let r = run(&c, &[a.clone(), b.clone()]);
    assert_eq!((r.end, r.copied, r.removed, r.remaining), (BackupEnd::Complete, 1, 1, 0));
    assert_eq!(c.object_keys(), vec![format!("o/{}", c.id_of(&b))], "nothing of the deleted file is in the bucket");
    assert!(c.ledger.row(&c.target_id, &a.key).is_none(), "a deleted file is never among the copied ones");
    assert_eq!(c.ledger.removed(c.target_id.clone()), vec![gone(&a, "o/ab", false)]);
    // The next run leaves it out again, and says so again: the count is of this run's plan.
    assert_eq!(run(&c, &[a.clone(), b]).removed, 1);
    // Only deleted files: nothing to write, so the bucket is not even asked.
    c.bucket.clear_requests();
    let only = run(&c, std::slice::from_ref(&a));
    assert_eq!((only.end, only.copied, only.removed), (BackupEnd::Complete, 0, 1));
    assert!(c.bucket.requests().iter().all(|s| s.method != Method::Put));
}

#[test]
fn a_deleted_file_that_changed_or_is_marked_again_is_sent_and_its_new_row_ends_the_removed_one() {
    let c = Cloud::new();
    let a = c.phone.add(1, 3000);
    c.ledger.record_removed(c.target_id.clone(), gone(&a, "o/ab", true)).unwrap();
    let r = run(&c, std::slice::from_ref(&a));
    assert_eq!((r.copied, r.removed), (1, 0), "Back up again lets exactly this file past");
    assert!(c.ledger.removed(c.target_id.clone()).is_empty());
    // An edited file is a new one.
    let b = c.phone.add(2, 800);
    let mut was = gone(&b, "o/cd", false);
    was.modified_ms -= 1;
    c.ledger.record_removed(c.target_id.clone(), was).unwrap();
    let r = run(&c, std::slice::from_ref(&b));
    assert_eq!((r.copied, r.removed), (1, 0));
}

#[test]
fn the_ledgers_facts_are_read_together_and_a_plan_from_them_counts_the_deleted() {
    let c = Cloud::new();
    let (a, b, big) = (c.phone.add(1, 100), c.phone.add(2, 200), c.phone.add(3, 300));
    let id = c.target_id.clone();
    c.ledger.record(id.clone(), BackupRecord { key: b.key.clone(), size_bytes: 200, modified_ms: b.modified_ms, dest_path: "o/b".to_owned(), at_ms: 1, sha256: None, copy_tag: None }).unwrap();
    c.ledger.skip(id.clone(), BackupSkip { key: big.key.clone(), size_bytes: 300, modified_ms: big.modified_ms, reason: "too_big".to_owned(), at_ms: 2 });
    c.ledger.record_removed(id.clone(), gone(&a, "o/a", false)).unwrap();
    let facts = LedgerFacts::of(&*c.ledger, &id);
    assert_eq!((facts.records.len(), facts.skipped.len(), facts.removed.len()), (1, 1, 1));
    let new = c.phone.add(4, 400);
    let p = facts.plan(&[a, b, big, new.clone()], |_| true);
    assert_eq!((p.pending, p.done, p.skipped, p.missing, p.removed), (vec![new], 1, 1, 0, 1));
}

#[test]
fn the_ledger_moves_rows_between_copied_and_removed_in_one_step_by_their_place() {
    let l = MemoryLedger::new();
    let t = "cloud:h/b/".to_owned();
    let rec = |key: &str, dest: &str| BackupRecord { key: key.to_owned(), size_bytes: 5, modified_ms: 6, dest_path: dest.to_owned(), at_ms: 1, sha256: Some("aa".to_owned()), copy_tag: Some("bb".to_owned()) };
    // The file itself and a file recorded as held by its object, and one at another place.
    for r in [rec("a", "o/1"), rec("twin", "o/1"), rec("c", "o/2")] {
        l.record(t.clone(), r).unwrap();
    }
    assert_eq!(l.mark_removed(t.clone(), "o/1".to_owned(), 99), Ok(2));
    assert_eq!(l.records(t.clone()).iter().map(|r| r.key.as_str()).collect::<Vec<_>>(), vec!["c"]);
    let removed = l.removed(t.clone());
    assert_eq!(removed.iter().map(|g| (g.key.as_str(), g.dest_path.as_str(), g.at_ms, g.again)).collect::<Vec<_>>(), vec![("a", "o/1", 99, false), ("twin", "o/1", 99, false)]);
    assert_eq!(l.mark_removed(t.clone(), "o/1".to_owned(), 100), Ok(0), "nothing is left at that place");
    // Put back on another device: copied files again, but a key backed up as a new file meanwhile keeps that row.
    l.record(t.clone(), rec("a", "o/9")).unwrap();
    assert_eq!(l.unremove(t.clone(), "o/1".to_owned()), Ok(1));
    let rows = l.records(t.clone());
    assert_eq!(rows.iter().map(|r| (r.key.as_str(), r.dest_path.as_str())).collect::<Vec<_>>(), vec![("a", "o/9"), ("c", "o/2"), ("twin", "o/1")]);
    assert!(l.removed(t.clone()).is_empty());
    l.clear(t.clone());
    assert!(l.records(t.clone()).is_empty() && l.removed(t).is_empty());
}

#[test]
fn the_saved_ending_of_a_run_carries_no_count_of_deleted_files_as_kotlins() {
    // Kotlin's `BackupFinishCodec` names no `removed`: the bytes a rollback build reads are the same with or without it.
    let with = BackupResult { copied: 2, removed: 3, ..BackupResult::default() };
    let without = BackupResult { copied: 2, ..BackupResult::default() };
    let bytes = endings::encode(&endings::BackupFinish::new(with, 9));
    assert_eq!(bytes, endings::encode(&endings::BackupFinish::new(without.clone(), 9)));
    assert!(!String::from_utf8(bytes.clone()).unwrap().contains("removed"));
    assert_eq!(endings::decode(&bytes, "t").map(|f| f.result), Some(without));
}
