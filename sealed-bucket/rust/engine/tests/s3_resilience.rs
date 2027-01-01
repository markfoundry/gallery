//! Kotlin CloudResilienceTest's bucket-side cases at the backup level: what a provider stores or answers wrong, a bucket that
//! encrypts with its own key, a key object of another master, and a run killed between an object and its index entry.
//! The client owns the ETag checks (S1); these say what the run makes of them: a file the bucket did not store right is
//! never recorded, and the next try or run puts it right.

mod common;

use common::s3::{master_of, Cloud, Opts};
use gcb_engine::backup::engine::BackupEngine;
use gcb_engine::error::{BackupEnd, CloudWhy};
use gcb_engine::ports::{BackupSource, Clock, Ledger, Method};
use gcb_engine::testkit::s3::MemoryLedger;
use std::sync::Arc;

fn indexed(c: &Cloud, s: &BackupSource) -> bool {
    c.index_entries().iter().any(|e| e.id == c.id_of(s))
}

#[test]
fn one_bad_etag_among_good_ones_does_not_fail_the_file() {
    let c = Cloud::new();
    c.bucket.quirks(|q| q.stores_wrong = 1);
    let a = c.phone.add(1, 300);
    let r = c.run(&c.target(), std::slice::from_ref(&a));
    assert_eq!((r.failed, r.copied), (0, 1));
    assert_eq!(c.open_original(&c.id_of(&a)), c.phone.content(1));
}

#[test]
fn an_etag_that_is_not_the_md5_of_what_was_sent_fails_the_file_instead_of_believing_the_provider() {
    let c = Cloud::new();
    c.bucket.quirks(|q| q.stores_wrong = usize::MAX);
    let a = c.phone.add(1, 300);
    let r = c.run(&c.target(), std::slice::from_ref(&a));
    assert_eq!((r.failed, r.copied), (1, 0));
    assert!(!indexed(&c, &a));
    assert!(c.ledger.row(&c.target_id, &a.key).is_none());
    // The bucket stores right again: the next run puts it right.
    c.bucket.quirks(|q| q.stores_wrong = 0);
    let r = c.run(&c.target(), std::slice::from_ref(&a));
    assert_eq!((r.failed, r.copied), (0, 1));
    assert!(indexed(&c, &a));
    assert_eq!(c.open_original(&c.id_of(&a)), c.phone.content(1));
}

#[test]
fn a_bit_the_bucket_flips_once_is_sent_again_and_one_it_always_flips_ends_the_run_unrecorded() {
    let c = Cloud::new();
    c.bucket.quirks(|q| q.flips_bit = 1);
    let a = c.phone.add(1, 500);
    let r = c.run(&c.target(), std::slice::from_ref(&a));
    assert_eq!((r.failed, r.copied), (0, 1));
    assert_eq!(c.open_original(&c.id_of(&a)), c.phone.content(1), "what the bucket holds is what was sent");
    // A flip in another place each time: no ETag form explains it, the length is right, so the run ends (S1's check).
    c.bucket.quirks(|q| q.flips_bit = usize::MAX);
    let b = c.phone.add(2, 500);
    let r = c.run(&c.target(), std::slice::from_ref(&b));
    assert_eq!(r.end, BackupEnd::Cloud(CloudWhy::UnverifiableEtag));
    assert_eq!((r.failed, r.copied), (0, 0));
    assert!(!indexed(&c, &b));
    assert!(c.ledger.row(&c.target_id, &b.key).is_none());
    c.bucket.quirks(|q| q.flips_bit = 0);
    let r = c.run(&c.target(), std::slice::from_ref(&b));
    assert_eq!((r.failed, r.copied), (0, 1));
    assert_eq!(c.open_original(&c.id_of(&b)), c.phone.content(2));
}

#[test]
fn a_bit_flipped_in_a_part_fails_that_part_and_the_object_comes_out_whole() {
    let c = Cloud::new();
    let v = c.phone.add(1, 20 * 1024 * 1024);
    c.bucket.quirks(|q| q.flips_bit = 1);
    let r = c.run(&c.target(), std::slice::from_ref(&v));
    assert_eq!((r.failed, r.copied), (0, 1));
    assert_eq!(c.open_original(&c.id_of(&v)), c.phone.content(1));
    assert_eq!(c.bucket.open_uploads(), 0);
}

#[test]
fn a_provider_whose_etag_is_not_an_md5_still_backs_up_every_file() {
    let c = Cloud::new();
    c.bucket.quirks(|q| q.wrong_etags = usize::MAX);
    let sources: Vec<BackupSource> = (1..=3).map(|i| c.phone.add(i, 300)).collect();
    let r = c.run(&c.target(), &sources);
    assert_eq!((r.end, r.copied, r.failed), (BackupEnd::Complete, 3, 0));
    assert_eq!(c.open_original(&c.id_of(&sources[1])), c.phone.content(2));
}

#[test]
fn a_bucket_that_encrypts_with_its_own_key_backs_up_every_file() {
    let c = Cloud::new();
    let kms = ["aws", ":", "kms"].concat();
    c.bucket.quirks(|q| {
        q.encryption_headers = vec![("x-amz-server-side-encryption".to_owned(), kms.clone()), ("x-amz-server-side-encryption-aws-kms-key-id".to_owned(), "key-example".to_owned())]
    });
    let sources: Vec<BackupSource> = (1..=3).map(|i| c.phone.add(i, 300)).collect();
    let r = c.run(&c.target(), &sources);
    assert_eq!((r.end, r.copied, r.failed), (BackupEnd::Complete, 3, 0));
    assert_eq!(c.open_original(&c.id_of(&sources[1])), c.phone.content(2));
}

#[test]
fn a_key_object_of_another_master_ends_the_run_as_a_wrong_code_before_any_upload() {
    let c = Cloud::new();
    c.bucket.put("k", &gcb_engine::entry::repo::wrap_master(&c.code, &master_of(77)).unwrap());
    let r = c.run(&c.target(), &[c.phone.add(1, 300)]);
    assert_eq!(r.end, BackupEnd::Cloud(CloudWhy::WrongCode));
    assert_eq!(c.bucket.count(Method::Put, "o/"), 0);
}

#[test]
fn a_run_killed_between_an_object_and_its_entry_is_found_by_the_next_and_its_entry_rebuilt_from_the_block() {
    let c = Cloud::new();
    let a = c.phone.add(1, 2000);
    // The first run stores the object and is gone before its entry reaches the journal (a kill): no row, no entry.
    c.run(&c.target(), std::slice::from_ref(&a));
    for k in c.segments() {
        c.bucket.remove(&k);
    }
    gcb_engine::ports::Store::replace(&*c.keep, gcb_engine::backup::journal::FILE.to_owned(), Vec::new()).unwrap();
    let fresh = Arc::new(MemoryLedger::new());
    let engine = BackupEngine { ledger: fresh.clone(), reader: c.phone.clone(), clock: c.clock.clone() };
    let puts = c.bucket.count(Method::Put, "o/");
    let r = engine.run(&c.target(), std::slice::from_ref(&a), &gcb_engine::backup::engine::NoControl, &gcb_engine::backup::engine::NoNotes, &c.cancel()).unwrap();
    assert_eq!((r.end, r.copied, r.already_there), (BackupEnd::Complete, 0, 1), "found there, not sent again");
    assert_eq!(c.bucket.count(Method::Put, "o/"), puts);
    assert_eq!(fresh.records(c.target_id.clone()).len(), 1);
    assert!(indexed(&c, &a), "its entry is made again from the object's block");
}

// ------------------------------------------------------------------------------------------------ the order of a commit

const DAY: i64 = 24 * 3_600_000;

fn seq_of(c: &Cloud, key: &str) -> u32 {
    let name = key.strip_prefix("x/").unwrap();
    let id = gcb_engine::backup::journal::segment_id_hex(name).unwrap();
    let plain = gcb_core::container::open_small(&c.master, gcb_core::format::KIND_INDEX, &id, &c.object(key)).unwrap();
    gcb_engine::entry::parse_segment(&plain).unwrap().seq
}

fn forget_phone_files(c: &Cloud) {
    use gcb_engine::ports::Store;
    let _ = c.keep.delete(gcb_engine::backup::journal::FILE.to_owned());
    let _ = c.keep.delete(gcb_engine::repository::files::STATE.to_owned());
}

#[test]
fn a_kill_between_the_last_byte_and_the_entry_leaves_an_object_the_next_run_finds_again() {
    let c = Cloud::new();
    let a = c.phone.add(1, 400);
    let heads_dead = Arc::new(std::sync::atomic::AtomicBool::new(true));
    let (h, key) = (heads_dead.clone(), format!("o/{}", c.id_of(&a)));
    // The length check after the object is complete never gets an answer: the object is stored, no entry names it, no row.
    c.bucket.inject(1000, gcb_engine::testkit::Fault::Drop, move |s| h.load(std::sync::atomic::Ordering::SeqCst) && s.method == Method::Head && s.key == key);
    let first = c.run(&c.target(), std::slice::from_ref(&a));
    assert_eq!(first.failed, 1);
    assert!(c.object_keys().contains(&format!("o/{}", c.id_of(&a))));
    assert!(c.index_entries().is_empty(), "no entry before the length is known");
    assert!(c.ledger.records(c.target_id.clone()).is_empty());
    heads_dead.store(false, std::sync::atomic::Ordering::SeqCst);
    let puts = c.bucket.count(Method::Put, "o/");
    let second = c.run(&c.target(), std::slice::from_ref(&a));
    assert_eq!((second.already_there, second.copied), (1, 0));
    assert_eq!(c.bucket.count(Method::Put, "o/"), puts, "the object is not uploaded again");
    assert_eq!(c.index_entries().iter().map(|e| e.id.clone()).collect::<Vec<_>>(), vec![c.id_of(&a)]);
}

#[test]
fn an_object_no_entry_names_is_added_back_from_its_own_metadata_block_even_when_the_file_is_gone_from_the_phone() {
    let c = Cloud::new();
    let a = c.phone.add_as(1, "IMG_77.jpg", "DCIM/Camera/", 400, 1_700_000_001_000);
    let key = format!("o/{}", c.id_of(&a));
    c.bucket.inject(1000, gcb_engine::testkit::Fault::Drop, move |s| s.method == Method::Head && s.key == key);
    assert_eq!(c.run(&c.target(), std::slice::from_ref(&a)).failed, 1);
    assert!(c.index_entries().is_empty());
    for k in c.bucket.keys().into_iter().filter(|k| k.starts_with("t/")) {
        c.bucket.remove(&k);
    }
    c.later(8 * DAY);
    let r = c.run(&c.target(), &[]);
    assert_eq!(r.end, BackupEnd::Complete);
    let e = c.index_entries();
    assert_eq!(e.len(), 1);
    assert_eq!((e[0].name.as_str(), e[0].id.clone(), e[0].size), ("IMG_77.jpg", c.id_of(&a), 400));
    assert!(e[0].rebuilt, "made again from the object's own block, and marked so");
}

// ----------------------------------------------------------------------------------------------- a stale upload id

fn stale_id_of_ours(c: &Cloud) {
    c.state().add(&format!("o/{}", "a".repeat(64)), "stale-upload-id").unwrap();
}

#[test]
fn a_stale_upload_id_the_bucket_calls_bad_or_may_not_abort_is_let_go_and_the_run_goes_on() {
    for (status, code) in [(400, "InvalidArgument"), (403, "AccessDenied")] {
        let c = Cloud::new();
        stale_id_of_ours(&c);
        c.bucket.inject(100, gcb_engine::testkit::Fault::status(status, code), |s| s.method == Method::Delete && s.has("uploadId"));
        let r = c.run(&c.target(), &[c.phone.add(1, 400)]);
        assert_eq!((r.end, r.copied), (BackupEnd::Complete, 1), "{code}: the key works for everything else");
        assert!(c.state().all().is_empty(), "{code}: the id is not kept to fail again");
    }
}

#[test]
fn a_busy_bucket_keeps_the_id_for_a_few_runs_and_then_lets_it_go_and_a_rate_limit_is_not_a_gone_id() {
    for status in [503, 429] {
        let c = Cloud::new();
        stale_id_of_ours(&c);
        c.bucket.inject(1000, gcb_engine::testkit::Fault::status(status, "SlowDown"), |s| s.method == Method::Delete && s.has("uploadId"));
        let mut files = Vec::new();
        for n in 0..4 {
            files.push(c.phone.add(n + 1, 400));
            let r = c.run(&c.target(), &files);
            assert_eq!(r.end, BackupEnd::Complete, "{status}: run {n} goes on though the abort failed");
            assert_eq!(c.state().all().len(), 1, "{status}: kept for the next run (run {n})");
            assert_eq!(r.copied, 1);
        }
        files.push(c.phone.add(9, 400));
        c.run(&c.target(), &files);
        assert!(c.state().all().is_empty(), "{status}: after five failed tries the id is let go");
    }
}

#[test]
fn consent_withdrawn_at_the_abort_ends_the_run_and_is_not_counted_against_the_stale_id() {
    let c = Cloud::new();
    stale_id_of_ours(&c);
    // Checked a moment ago, so the key object is the request just before the abort: consent goes as it is answered.
    c.state().set_reconciled(c.clock.now_ms(), 1, &[], 0, true, "").unwrap();
    let bucket = c.bucket.clone();
    c.bucket.on_request(move |s| {
        if s.method == Method::Get && s.key == "k" {
            bucket.set_allowed(false);
        }
    });
    let r = c.run(&c.target(), &[c.phone.add(1, 400)]);
    assert_eq!(r.end, BackupEnd::Cloud(CloudWhy::NotAllowed));
    assert_eq!(c.bucket.count(Method::Delete, ""), 0, "the abort was refused before it was sent");
    assert_eq!(c.state().all(), vec![(format!("o/{}", "a".repeat(64)), "stale-upload-id".to_owned())], "the id waits");
    let text = String::from_utf8(c.keep.get(gcb_engine::repository::files::STATE).unwrap()).unwrap();
    assert!(!text.contains("stale-upload-id 1"), "with no failed try against it");
}

#[test]
fn an_upload_list_that_cannot_be_read_does_not_stop_the_run() {
    let c = Cloud::new();
    c.bucket.inject(100, gcb_engine::testkit::Fault::status(501, "NotImplemented"), |s| s.method == Method::Get && s.has("uploads"));
    let r = c.run(&c.target(), &[c.phone.add(1, 400)]);
    assert_eq!((r.end, r.copied), (BackupEnd::Complete, 1));
}

// ------------------------------------------------------------------------------------------------------------ loss

#[test]
fn a_ledger_from_an_older_repository_does_not_make_a_new_one_skip_every_file() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=3).map(|i| c.phone.add(i, 300)).collect();
    assert_eq!(c.run(&c.target(), &sources).copied, 3);
    // The bucket's objects and index are gone and a new repository was made in the same place, on a phone whose state and
    // journal were cleared by the setup.
    for k in c.bucket.keys() {
        c.bucket.remove(&k);
    }
    c.write_repo();
    forget_phone_files(&c);
    let r = c.run(&c.target(), &sources);
    assert_eq!((r.end, r.copied), (BackupEnd::Complete, 3), "every file is uploaded again, none is skipped as backed up");
    assert_eq!(c.open_original(&c.id_of(&sources[1])), c.phone.content(2));
    assert_eq!(c.index_entries().len(), 3);
}

#[test]
fn a_ledger_row_whose_object_is_missing_or_the_wrong_length_is_queued_again_even_when_no_index_entry_names_it() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=3).map(|i| c.phone.add(i, 300)).collect();
    c.run(&c.target(), &sources);
    for k in c.segments() {
        c.bucket.remove(&k);
    }
    forget_phone_files(&c);
    let a = format!("o/{}", c.id_of(&sources[0]));
    let cut = c.object(&a)[..100].to_vec();
    c.bucket.put(&a, &cut);
    c.bucket.remove(&format!("o/{}", c.id_of(&sources[1])));
    let r = c.run(&c.target(), &sources);
    assert_eq!((r.copied, r.lost), (2, 0), "the cut one and the missing one are written again, the good one is not");
    assert_eq!(c.open_original(&c.id_of(&sources[0])), c.phone.content(1));
    assert_eq!(c.open_original(&c.id_of(&sources[1])), c.phone.content(2));
    assert_eq!(c.index_entries().len(), 3, "the good object is named in the list again");
}

#[test]
fn without_a_list_of_objects_the_ledger_is_still_believed_between_checks() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=2).map(|i| c.phone.add(i, 300)).collect();
    c.run(&c.target(), &sources);
    c.bucket.remove(&format!("o/{}", c.id_of(&sources[0])));
    c.later(DAY);
    let before = c.bucket.requests().len();
    let r = c.run(&c.target(), &sources);
    assert_eq!(r.copied, 0);
    assert!(c.bucket.requests()[before..].iter().all(|s| s.method != Method::Head && !s.key.starts_with("o/")), "nothing asks the bucket about each file");
}

struct Always {
    stop: bool,
}

impl gcb_engine::backup::engine::Control for Always {
    fn stop(&self) -> bool {
        self.stop
    }
    fn hold(&self) -> bool {
        !self.stop
    }
}

#[test]
fn a_run_that_ends_before_it_looks_neither_forgets_a_recorded_loss_nor_says_nothing_is_lost() {
    let c = Cloud::new();
    let (a, b) = (c.phone.add(1, 400), c.phone.add(2, 400));
    c.run(&c.target(), &[a.clone(), b.clone()]);
    c.bucket.remove(&format!("o/{}", c.id_of(&a)));
    c.later(8 * DAY);
    assert_eq!(c.run(&c.target(), std::slice::from_ref(&b)).lost, 1);
    // Stopped before the first file, so before the bucket was looked at.
    let stopped = c.run_with(&c.target(), std::slice::from_ref(&b), &Always { stop: true });
    assert_eq!((stopped.end, stopped.lost), (BackupEnd::Stopped, 1), "the loss is still said");
    assert_eq!(c.state().lost_ids().len(), 1, "and still written down");
    let held = c.run_with(&c.target(), std::slice::from_ref(&b), &Always { stop: false });
    assert_eq!((held.end, held.lost), (BackupEnd::Held, 1));
    assert_eq!(c.run(&c.target(), std::slice::from_ref(&b)).lost, 1, "the next run that looks still reports it");
}

#[test]
fn an_object_of_the_wrong_length_is_lost_too() {
    let c = Cloud::new();
    let a = c.phone.add(1, 400);
    c.run(&c.target(), std::slice::from_ref(&a));
    let key = format!("o/{}", c.id_of(&a));
    let mut longer = c.object(&key);
    longer.resize(longer.len() + 20, 0);
    c.bucket.put(&key, &longer);
    c.later(8 * DAY);
    assert_eq!(c.run(&c.target(), &[]).lost, 1);
}

#[test]
fn a_segment_that_is_gone_shows_as_a_gap_and_one_that_does_not_open_is_counted_and_the_files_are_still_found() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=4).map(|i| c.phone.add(i, 300)).collect();
    c.run(&c.target_with(Opts { flush_every: 1, uploads: 1, ..c.opts() }), &sources);
    let numbers: std::collections::HashMap<u32, String> = c.segments().into_iter().map(|k| (seq_of(&c, &k), k)).collect();
    let mut seen: Vec<u32> = numbers.keys().copied().collect();
    seen.sort();
    assert_eq!(seen, vec![1, 2, 3, 4]);
    c.bucket.remove(&numbers[&2]);
    c.bucket.put(&numbers[&3], &[0u8; 80]);
    c.later(8 * DAY);
    let read = c.index().read().unwrap();
    assert_eq!(read.gaps, vec![2, 3], "2 is gone, and 3 cannot be read so its number is not seen either");
    assert_eq!((read.unreadable, read.max_seq), (1, 4));
    let r = c.run(&c.target(), &sources);
    assert_eq!((r.lost, r.copied), (0, 0), "no file is missing, only the list has a hole");
    assert_eq!(c.index_entries().len(), 4, "every file is in the list again");
    // The holes stay in the numbers for good, and nothing is missing with them: every object the bucket holds has an
    // entry, so no run calls the list damaged.
    assert_eq!(c.index().read().unwrap().gaps, vec![2, 3]);
    assert_eq!(r.damaged, 0);
    assert_eq!(c.run_with(&c.target(), &sources, &Always { stop: true }).damaged, 0, "a run that ends before it looks says the same");
}

#[test]
fn a_hole_in_the_list_is_damage_while_an_object_no_entry_names_is_left() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=3).map(|i| c.phone.add(i, 300)).collect();
    c.run(&c.target_with(Opts { flush_every: 1, uploads: 1, ..c.opts() }), &sources);
    let numbers: std::collections::HashMap<u32, String> = c.segments().into_iter().map(|k| (seq_of(&c, &k), k)).collect();
    c.bucket.remove(&numbers[&2]);
    // The object the lost segment named no longer opens (its block is damaged): it cannot be given an entry, so a file may
    // be missing from the list.
    let named: Vec<String> = c.index_entries().into_iter().map(|e| e.id).collect();
    let orphans: Vec<String> = c.object_keys().into_iter().filter(|k| !named.iter().any(|id| k.ends_with(id.as_str()))).collect();
    assert_eq!(orphans.len(), 1);
    let mut bytes = c.object(&orphans[0]);
    bytes[gcb_core::format::HEADER + 5] = bytes[gcb_core::format::HEADER + 5].wrapping_add(1);
    c.bucket.put(&orphans[0], &bytes);
    c.later(8 * DAY);
    let r = c.run(&c.target(), &sources);
    assert_eq!(r.damaged, 1, "the gap is said while that object has no entry");
    assert_eq!(c.index_entries().len(), 2);
    assert_eq!(c.state().damaged_segments(), 1, "what the next run's words say is what the check wrote down");
}

#[test]
fn damaged_lines_are_counted_only_while_an_object_nothing_names_is_there() {
    // Kotlin `CloudReaderChecksTest.everyDamagedLineOfASegmentThatOpens...`: three lines that are no entries.
    let c = Cloud::new();
    let a = c.phone.add(1, 300);
    c.run(&c.target(), std::slice::from_ref(&a));
    let key = c.segments().remove(0);
    let name = key.strip_prefix("x/").unwrap();
    let id = gcb_engine::backup::journal::segment_id_hex(name).unwrap();
    let mut plain = gcb_core::container::open_small(&c.master, gcb_core::format::KIND_INDEX, &id, &c.object(&key)).unwrap();
    plain.extend_from_slice("\nnot json\n{\"id\":5}\n\u{a0}".as_bytes());
    c.bucket.put(&key, &gcb_core::container::seal(&c.master, gcb_core::format::KIND_INDEX, &id, &plain, None).unwrap());
    // Every object has its entry: the lines are counted by the read and are no damage a file could be missing with.
    c.later(8 * DAY);
    assert_eq!(c.index().read().unwrap().bad_lines, 3);
    assert_eq!(c.run(&c.target(), std::slice::from_ref(&a)).damaged, 0);
    // An object nothing names and that does not open (it may be the file of a damaged line): while there is one, the
    // damage is said.
    c.bucket.put(&format!("o/{:064x}", 77), &[3u8; 5000]);
    c.later(8 * DAY);
    let target = c.target();
    assert_eq!(c.run(&target, std::slice::from_ref(&a)).damaged, 3);
    assert_eq!(c.state().damaged_segments(), 3);
}

#[test]
fn more_objects_than_one_check_adopts_leave_the_check_not_done_and_the_next_run_adopts_the_rest() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=3).map(|i| c.phone.add(i, 300)).collect();
    c.run(&c.target(), &sources);
    for k in c.segments() {
        c.bucket.remove(&k);
    }
    use gcb_engine::ports::Store;
    let _ = c.keep.delete(gcb_engine::backup::journal::FILE.to_owned());
    let before = c.state().reconciled_at_ms();
    c.later(8 * DAY);
    c.run(&c.target_with(Opts { adopt_at_most: 2, ..c.opts() }), &[]);
    assert_eq!(c.index_entries().len(), 2, "two of three adopted");
    assert_eq!(c.state().reconciled_at_ms(), before, "the check is not marked done: it is due again at the next run");
    c.run(&c.target_with(Opts { adopt_at_most: 2, ..c.opts() }), &[]);
    let ids: std::collections::HashSet<String> = c.index_entries().into_iter().map(|e| e.id).collect();
    assert_eq!(ids.len(), 3, "the next run adopts the one that is left");
    assert_eq!(c.state().reconciled_at_ms(), c.clock.now_ms(), "and now it is done");
}

#[test]
fn a_check_that_adopted_exactly_as_many_as_it_may_is_done() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=2).map(|i| c.phone.add(i, 300)).collect();
    c.run(&c.target(), &sources);
    for k in c.segments() {
        c.bucket.remove(&k);
    }
    use gcb_engine::ports::Store;
    let _ = c.keep.delete(gcb_engine::backup::journal::FILE.to_owned());
    c.later(8 * DAY);
    c.run(&c.target_with(Opts { adopt_at_most: 2, ..c.opts() }), &[]);
    assert_eq!(c.index_entries().len(), 2);
    assert_eq!(c.state().reconciled_at_ms(), c.clock.now_ms(), "nothing is left to adopt: the weekly pause starts");
}

#[test]
fn a_new_phone_continues_the_segment_numbers_of_the_bucket_and_never_starts_from_one() {
    for listing_fails in [false, true] {
        let c = Cloud::new();
        let sources: Vec<BackupSource> = (1..=3).map(|i| c.phone.add(i, 300)).collect();
        c.run(&c.target_with(Opts { flush_every: 1, uploads: 1, ..c.opts() }), &sources);
        // The phone lost its state file (a reinstall, a new phone with the same key and code).
        forget_phone_files(&c);
        if listing_fails {
            // The listing of the objects fails, so the check is skipped: the segments are still read before one is written.
            c.bucket.inject(1000, gcb_engine::testkit::Fault::Drop, |s| s.method == Method::Get && s.has("list-type") && s.param("prefix") == Some("o/"));
        }
        let mut all = sources.clone();
        all.push(c.phone.add(9, 300));
        c.run(&c.target_with(Opts { flush_every: 1, ..c.opts() }), &all);
        let mut seqs: Vec<u32> = c.segments().iter().map(|k| seq_of(&c, k)).collect();
        seqs.sort();
        assert_eq!(seqs, vec![1, 2, 3, 4], "listing_fails={listing_fails}: every number once");
        let read = c.index().read().unwrap();
        assert_eq!((read.gaps.len(), read.unreadable, read.max_seq), (0, 0, 4));
    }
}

#[test]
fn the_check_is_made_every_few_days_and_not_every_run_and_an_offline_check_is_tried_again() {
    let c = Cloud::new();
    let lists = || c.bucket.requests().iter().filter(|s| s.method == Method::Get && s.has("list-type")).count();
    let a = c.phone.add(1, 300);
    c.run(&c.target(), std::slice::from_ref(&a));
    let first = lists();
    assert_eq!(first, 5, "the first run listed the folder at its start, then the objects, the thumbnails and the segments, and the segments once more before it stored its own");
    let checked = c.state().reconciled_at_ms();
    c.run(&c.target(), std::slice::from_ref(&a));
    assert_eq!(lists(), first, "a second run the same day lists nothing");
    c.later(8 * DAY);
    let offline = Arc::new(std::sync::atomic::AtomicBool::new(true));
    let o = offline.clone();
    c.bucket.inject(1000, gcb_engine::testkit::Fault::Drop, move |s| {
        o.load(std::sync::atomic::Ordering::SeqCst) && s.method == Method::Get && s.has("list-type") && !s.param("prefix").unwrap_or("").is_empty()
    });
    let b = c.phone.add(2, 300);
    let r = c.run(&c.target(), &[a.clone(), b.clone()]);
    // The check is skipped, not fatal; the list itself must be read before a file is sent, and it cannot be: nothing is sent this time.
    assert_eq!((r.end, r.copied), (BackupEnd::Cloud(CloudWhy::NoConnection), 0));
    assert_eq!(c.state().reconciled_at_ms(), checked, "not done, so not marked as done");
    offline.store(false, std::sync::atomic::Ordering::SeqCst);
    assert_eq!(c.run(&c.target(), &[a, b]).copied, 1);
    assert_eq!(c.state().reconciled_at_ms(), c.clock.now_ms());
}

// ------------------------------------------------------------------------------------------- the key object and the repo

fn waiting_entry(c: &Cloud) -> gcb_engine::entry::CloudEntry {
    gcb_engine::entry::CloudEntry {
        id: gcb_core::to_hex(&c.keys.cloud.id("k1", 1, 1).unwrap()),
        name: "IMG_1.jpg".to_owned(),
        folder: "DCIM/".to_owned(),
        mime: "image/jpeg".to_owned(),
        size: 100,
        modified_ms: 1,
        taken_ms: 1,
        width: 10,
        height: 10,
        private_folder: false,
        sha256: None,
        thumbnail: true,
        at_ms: 1,
        rebuilt: false,
    }
}

fn writes(c: &Cloud) -> Vec<String> {
    c.bucket.requests().into_iter().filter(|s| matches!(s.method, Method::Put | Method::Post | Method::Delete)).map(|s| s.key).collect()
}

#[test]
fn a_bucket_that_cannot_be_asked_at_the_start_ends_the_run_as_no_connection_and_a_stop_is_a_stop() {
    let c = Cloud::new();
    let a = c.phone.add(1, 300);
    c.bucket.inject(1000, gcb_engine::testkit::Fault::Drop, |s| s.method == Method::Get && s.has("list-type"));
    assert_eq!(c.run(&c.target(), std::slice::from_ref(&a)).end, BackupEnd::Cloud(CloudWhy::NoConnection));
    c.cancel().cancel();
    assert_eq!(c.run(&c.target(), std::slice::from_ref(&a)).end, BackupEnd::Stopped, "a stop asked while the bucket is looked at");
}

#[test]
fn a_bucket_of_someone_else_is_refused_before_its_index_or_its_objects_are_read() {
    let c = Cloud::new();
    c.bucket.put("k", &gcb_engine::entry::repo::wrap_master(&c.code, &master_of(55)).unwrap());
    for i in 0..30 {
        c.bucket.put(&format!("o/{i:064x}"), &(0..3000).map(|b| b as u8).collect::<Vec<u8>>());
    }
    for i in 0..5 {
        c.bucket.put(&format!("x/{i:032x}"), &(0..500).map(|b| b as u8).collect::<Vec<u8>>());
    }
    c.bucket.clear_requests();
    let r = c.run(&c.target(), &[c.phone.add(1, 100)]);
    assert_eq!(r.end, BackupEnd::Cloud(CloudWhy::WrongCode));
    let touched: Vec<String> = c
        .bucket
        .requests()
        .into_iter()
        .filter(|s| s.key.starts_with("o/") || s.key.starts_with("x/") || s.param("prefix").is_some_and(|p| p.starts_with('o') || p.starts_with('x')))
        .map(|s| s.key)
        .collect();
    assert!(touched.is_empty(), "nothing of the bucket's objects or index was listed or read: {touched:?}");
    assert!(c.bucket.requests().len() <= 3, "it cost the listing of one key, repo.json and the key object");
}

#[test]
fn a_repository_refused_for_its_key_object_being_far_too_big_is_left_as_found_even_by_the_index_in_the_journal() {
    let c = Cloud::new();
    c.index().add(waiting_entry(&c)).unwrap();
    c.bucket.put("k", &[0u8; 10_000]);
    assert_eq!(c.run(&c.target(), &[c.phone.add(1, 100)]).end, BackupEnd::Cloud(CloudWhy::BadRepository));
    assert!(writes(&c).is_empty(), "nothing at all was written");
    assert_eq!(c.journal_count(), 1, "the entry waits in the journal");
}

#[test]
fn a_marker_far_over_the_size_of_one_is_a_damaged_marker_and_is_written_again_once_the_key_object_opens() {
    let c = Cloud::new();
    c.bucket.put("repo.json", &[b'{'; 10_000]);
    let r = c.run(&c.target(), &[c.phone.add(1, 300)]);
    assert_eq!((r.end, r.copied), (BackupEnd::Complete, 1));
    let marker = c.object("repo.json");
    assert!(gcb_engine::entry::repo::parse_repo(&marker).is_some_and(|m| m.is_for(&c.code)), "the marker is ours again: {} bytes", marker.len());
}

#[test]
fn the_repository_is_looked_at_once_a_run_even_when_the_index_check_and_the_uploads_both_need_it() {
    let c = Cloud::new();
    let r = c.run(&c.target(), &[c.phone.add(1, 400)]);
    assert_eq!(r.copied, 1);
    assert_eq!(c.bucket.count(Method::Get, "repo.json"), 1);
    assert_eq!(c.bucket.requests().iter().filter(|s| s.method == Method::Get && s.key == "k").count(), 1);
}

#[test]
fn a_run_that_never_looked_at_the_bucket_does_not_write_the_waiting_index_entries_into_it() {
    let c = Cloud::new();
    c.index().add(waiting_entry(&c)).unwrap();
    c.state().set_reconciled(c.clock.now_ms(), 1, &[], 0, true, "").unwrap();
    c.bucket.put("repo.json", br#"{"gcb":3,"check":"x"}"#);
    let r = c.run(&c.target(), &[]);
    assert_eq!(r.end, BackupEnd::Complete);
    assert!(writes(&c).is_empty(), "not a single write into a bucket nobody looked at");
    assert_eq!(c.journal_count(), 1, "the entry waits for the next run's preflight");
}

#[test]
fn a_refused_repository_is_not_written_to_even_by_the_index_that_waits_in_the_journal() {
    let c = Cloud::new();
    c.index().add(waiting_entry(&c)).unwrap();
    c.bucket.put("repo.json", br#"{"gcb":3,"check":"x"}"#);
    assert_eq!(c.run(&c.target(), &[c.phone.add(1, 100)]).end, BackupEnd::Cloud(CloudWhy::NewerFormat));
    assert!(writes(&c).is_empty(), "nothing at all was written, the index segment too");
    assert_eq!(c.journal_count(), 1, "the entry waits in the journal for a version that can use it");
    // The same goes for a key object that is someone else's.
    c.bucket.put("repo.json", &gcb_engine::entry::repo::repo_json(&c.code));
    c.bucket.put("k", &gcb_engine::entry::repo::wrap_master(&c.code, &master_of(56)).unwrap());
    c.bucket.clear_requests();
    assert_eq!(c.run(&c.target(), &[c.phone.add(2, 100)]).end, BackupEnd::Cloud(CloudWhy::WrongCode));
    assert_eq!(c.bucket.count(Method::Put, ""), 0);
    assert_eq!(c.journal_count(), 1);
}

#[test]
fn a_key_object_that_does_not_open_at_all_ends_the_run_too() {
    let c = Cloud::new();
    let mut k = c.object("k");
    let last = k.len() - 1;
    k[last] ^= 1;
    c.bucket.put("k", &k);
    c.bucket.clear_requests();
    assert_eq!(c.run(&c.target(), &[c.phone.add(1, 100)]).end, BackupEnd::Cloud(CloudWhy::WrongCode));
    assert_eq!(c.bucket.count(Method::Put, ""), 0);
}

#[test]
fn a_stored_master_of_zeros_uploads_nothing_names_the_key_and_never_writes_a_key_object_around_zeros() {
    // A phone that ran the first build: the key object wraps 32 zero bytes and so does the phone's copy.
    let c = Cloud::with_keys([0; 32], common::s3::code_of(5));
    c.write_repo();
    c.bucket.clear_requests();
    let r = c.run(&c.target(), &[c.phone.add(1, 300)]);
    assert_eq!((r.end, r.copied), (BackupEnd::Cloud(CloudWhy::NoSecrets), 0));
    assert!(writes(&c).is_empty(), "nothing was written");
    assert!(c.bucket.requests().iter().all(|s| !s.key.starts_with("o/") && !s.key.starts_with("x/")));
    assert!(c.ledger.records(c.target_id.clone()).is_empty(), "no file counts as backed up");
    // The one in the bucket is gone: none wrapping zeros is written.
    c.bucket.remove("k");
    assert_eq!(c.run(&c.target(), &[c.phone.add(2, 300)]).end, BackupEnd::Cloud(CloudWhy::NoSecrets));
    assert!(c.bucket.get("k").is_none(), "no key object wrapping zeros was written");
}

#[test]
fn the_bucket_keeps_the_count_of_runs_that_could_not_reach_it_across_restarts_and_a_file_copied_starts_it_again() {
    let c = Cloud::new();
    let a = c.phone.add(1, 300);
    let down = Arc::new(std::sync::atomic::AtomicBool::new(true));
    let d = down.clone();
    c.bucket.inject(100_000, gcb_engine::testkit::Fault::Drop, move |s| d.load(std::sync::atomic::Ordering::SeqCst) && s.method == Method::Get && s.has("list-type"));
    let dropped = || {
        let target = c.target();
        let r = c.run(&target, std::slice::from_ref(&a));
        assert_eq!(r.end, BackupEnd::Cloud(CloudWhy::NoConnection));
        gcb_engine::backup::target::KeyedTarget::note_end(&target, &r)
    };
    assert_eq!(dropped(), 1);
    assert_eq!(dropped(), 2, "a restart (a new target, the state read from its file) goes on counting");
    assert_eq!(dropped(), 3);
    assert_eq!(c.state().unreachable_runs(), 3, "the file kept it");
    down.store(false, std::sync::atomic::Ordering::SeqCst);
    let target = c.target();
    let ok = c.run(&target, std::slice::from_ref(&a));
    assert_eq!(ok.copied, 1);
    assert_eq!(gcb_engine::backup::target::KeyedTarget::note_end(&target, &ok), 0, "a run that copied a file ends the series");
    assert_eq!(c.state().unreachable_runs(), 0);
}

#[test]
fn after_the_six_retries_are_used_and_the_message_shown_the_next_press_starts_a_new_series() {
    use gcb_engine::backup::endings::{cloud_retry_minutes, CLOUD_RETRIES, CLOUD_RETRY_MINUTES};
    let c = Cloud::new();
    let a = c.phone.add(1, 300);
    c.bucket.inject(100_000, gcb_engine::testkit::Fault::Drop, |s| s.method == Method::Get && s.has("list-type"));
    let mut minutes = Vec::new();
    for _ in 0..CLOUD_RETRIES + 2 {
        let target = c.target();
        let r = c.run(&target, std::slice::from_ref(&a));
        minutes.push(cloud_retry_minutes(&r, gcb_engine::backup::target::KeyedTarget::note_end(&target, &r)));
    }
    let mut expected: Vec<Option<u64>> = CLOUD_RETRY_MINUTES.iter().map(|m| Some(*m)).collect();
    expected.extend([None, Some(CLOUD_RETRY_MINUTES[0])]);
    assert_eq!(minutes, expected, "six waits, the message, and then a first run again with its short wait");
    assert_eq!(c.state().unreachable_runs(), 1, "what the file kept is the count of the new series");
}

#[test]
fn a_folder_that_was_wiped_is_checked_in_the_same_run_not_a_week_later() {
    let c = Cloud::new();
    let a = c.phone.add(1, 300);
    assert_eq!(c.run(&c.target(), std::slice::from_ref(&a)).copied, 1);
    assert!(c.state().reconciled_at_ms() > 0, "the index was checked a moment ago");
    // The folder is emptied in the provider's own page: k, repo.json, the object, the index, all gone.
    for k in c.bucket.keys() {
        c.bucket.remove(&k);
    }
    let b = c.phone.add(2, 300);
    let due = Arc::new(std::sync::atomic::AtomicI64::new(-1));
    let (dd, keep, stamp) = (due.clone(), c.keep.clone(), c.stamp.clone());
    // The check is due before the key object is written, not after: a run killed in between must leave it due.
    c.bucket.on_request(move |s| {
        if s.method == Method::Put && s.key == "k" {
            let state = gcb_engine::backup::state::CloudState::new(Some(keep.clone() as Arc<dyn gcb_engine::ports::Store>), Some(stamp.clone()));
            dd.store(state.reconciled_at_ms(), std::sync::atomic::Ordering::SeqCst);
        }
    });
    let r = c.run(&c.target(), &[a.clone(), b.clone()]);
    assert_eq!(due.load(std::sync::atomic::Ordering::SeqCst), 0, "due when the key object was written");
    assert_eq!((r.end, r.copied), (BackupEnd::Complete, 2), "the new file and the one the ledger called backed up: both in this run");
    assert!(c.bucket.get(&format!("o/{}", c.id_of(&a))).is_some() && c.bucket.get(&format!("o/{}", c.id_of(&b))).is_some());
    assert_eq!(*gcb_engine::entry::repo::unwrap_master(&c.code, &c.object("k")).unwrap(), c.master);
    let ids: std::collections::HashSet<String> = c.index_entries().into_iter().map(|e| e.id).collect();
    assert_eq!(ids, [c.id_of(&a), c.id_of(&b)].into_iter().collect());
}

#[test]
fn a_wiped_folder_numbers_its_new_index_from_one_so_the_list_is_not_called_incomplete_for_ever() {
    let c = Cloud::new();
    let files: Vec<BackupSource> = (1..=3).map(|i| c.phone.add(i, 300)).collect();
    c.run(&c.target_with(Opts { flush_every: 1, uploads: 1, ..c.opts() }), &files);
    assert!(c.state().next_seq() >= 4, "segments 1 to 3 are written: the next one is 4 or later");
    for k in c.bucket.keys() {
        c.bucket.remove(&k);
    }
    let mut all = files.clone();
    all.push(c.phone.add(4, 300));
    assert_eq!(c.run(&c.target_with(Opts { flush_every: 1, ..c.opts() }), &all).copied, 4);
    let read = c.index().read().unwrap();
    assert!(read.gaps.is_empty(), "no number is missing: {:?}", read.gaps);
    assert!(read.max_seq >= 1);
    c.later(8 * DAY);
    let later = c.target();
    c.run(&later, &[]);
    assert_eq!(gcb_engine::backup::target::KeyedTarget::damaged_count(&later), 0, "the weekly check says nothing is wrong with the list");
}

#[test]
fn a_folder_whose_segments_and_objects_were_deleted_but_not_its_key_object_numbers_its_new_index_from_one_too() {
    let c = Cloud::new();
    let files: Vec<BackupSource> = (1..=3).map(|i| c.phone.add(i, 300)).collect();
    c.run(&c.target_with(Opts { flush_every: 1, uploads: 1, ..c.opts() }), &files);
    assert!(c.state().next_seq() >= 4);
    for k in c.bucket.keys().into_iter().filter(|k| k.starts_with("o/") || k.starts_with("t/") || k.starts_with("x/")) {
        c.bucket.remove(&k);
    }
    assert!(c.bucket.get("k").is_some());
    let d = c.phone.add(4, 300);
    let mut all = files.clone();
    all.push(d.clone());
    assert_eq!(c.run(&c.target_with(Opts { flush_every: 1, ..c.opts() }), &all).copied, 1);
    let read = c.index().read().unwrap();
    assert_eq!(read.max_seq, 1, "the new segment is number 1");
    assert!(read.gaps.is_empty());
    assert_eq!(read.entries.iter().map(|e| e.id.clone()).collect::<Vec<_>>(), vec![c.id_of(&d)]);
    // A folder that still holds a segment goes on from its own numbers.
    all.push(c.phone.add(5, 300));
    assert_eq!(c.run(&c.target_with(Opts { flush_every: 1, ..c.opts() }), &all).copied, 1);
    let read = c.index().read().unwrap();
    assert_eq!((read.max_seq, read.gaps.len()), (2, 0));
}

#[test]
fn restarting_the_sequence_forgets_the_number_the_damage_and_the_cursor_but_not_what_was_lost() {
    let c = Cloud::new();
    let state = c.state();
    state.set_reconciled(1_000, 12, &["a".repeat(64)], 3, false, &"b".repeat(64)).unwrap();
    assert_eq!(state.next_seq(), 12);
    assert!(state.seq_known());
    state.restart_sequence().unwrap();
    assert_eq!(state.next_seq(), 1);
    assert!(!state.seq_known(), "the number is worked out from the bucket again before a segment is written");
    assert_eq!(state.damaged_segments(), 0);
    assert_eq!(state.adopted_up_to(), "");
    assert_eq!(state.lost_ids(), vec!["a".repeat(64)], "what is lost stays until a check says otherwise");
    let again = c.state();
    assert_eq!(again.next_seq(), 1);
    assert!(!again.seq_known());
    // A state file that only holds an upload id does not claim to know the next segment number.
    let d = Cloud::new();
    d.state().add(&format!("o/{}", "a".repeat(64)), "upload-id").unwrap();
    assert!(!d.state().seq_known());
}

// ------------------------------------------------------------------------------------------- what the bucket holds now

#[test]
fn a_key_object_that_was_only_deleted_keeps_the_numbering_of_the_segments_that_are_still_there() {
    let c = Cloud::new();
    let files: Vec<BackupSource> = (1..=3).map(|i| c.phone.add(i, 300)).collect();
    c.run(&c.target_with(Opts { flush_every: 1, ..c.opts() }), &files);
    let before = c.index().read().unwrap().max_seq;
    c.bucket.remove("k");
    let mut all = files.clone();
    all.push(c.phone.add(4, 300));
    c.run(&c.target_with(Opts { flush_every: 1, ..c.opts() }), &all);
    let read = c.index().read().unwrap();
    assert_eq!(read.max_seq, before + 1, "the new segment goes after the last one that is there");
    assert!(read.gaps.is_empty());
    assert_eq!(read.duplicate_seqs, 0);
}

#[test]
fn a_check_that_left_alien_objects_alone_goes_on_after_them_and_is_done_instead_of_reading_them_again_for_ever() {
    let c = Cloud::new();
    let a = c.phone.add(1, 300);
    c.run(&c.target(), std::slice::from_ref(&a));
    // Three objects of someone else's under o/ (they sort before ours), and no segment names ours any more.
    for k in c.segments() {
        c.bucket.remove(&k);
    }
    use gcb_engine::ports::Store;
    let _ = c.keep.delete(gcb_engine::backup::journal::FILE.to_owned());
    let aliens: Vec<String> = (1..=3).map(|n| format!("o/{}0{n}", "0".repeat(62))).collect();
    for k in &aliens {
        c.bucket.put(k, &vec![0u8; 100_000]);
    }
    let checked_before = c.state().reconciled_at_ms();
    c.later(8 * DAY);
    let at_most_two = || c.target_with(Opts { adopt_at_most: 2, ..c.opts() });
    c.run(&at_most_two(), &[]);
    assert!(c.index_entries().is_empty(), "two objects were looked at and none was ours");
    assert_eq!(c.state().reconciled_at_ms(), checked_before, "the check is not done: an object it did not reach is left");
    c.run(&at_most_two(), &[]);
    assert_eq!(c.index_entries().iter().map(|e| e.id.clone()).collect::<Vec<_>>(), vec![c.id_of(&a)], "the next check goes on after the two it left alone");
    assert_eq!(c.state().reconciled_at_ms(), c.clock.now_ms(), "and it is done now, though the alien objects are still there");
    for k in &aliens[..2] {
        assert_eq!(c.bucket.requests().iter().filter(|s| s.method == Method::Get && &s.key == k).count(), 1, "an object left alone is not read again");
    }
    let reads = c.bucket.requests().iter().filter(|s| s.method == Method::Get).count();
    c.later(DAY);
    c.run(&at_most_two(), &[]);
    assert_eq!(c.bucket.requests().iter().filter(|s| s.method == Method::Get).count(), reads, "a check that is done is not made again the next day");
}

#[test]
fn a_wiped_folder_makes_the_check_due_even_when_the_run_is_cut_before_its_plan() {
    use gcb_engine::backup::target::KeyedTarget;
    let c = Cloud::new();
    c.state().set_reconciled(c.clock.now_ms(), 1, &[], 0, true, "").unwrap();
    c.bucket.remove("k");
    let target = c.target();
    target.preflight().unwrap();
    assert!(target.needs_replan(), "the engine is told to plan again");
    assert_eq!(c.state().reconciled_at_ms(), 0, "due now: a run killed here leaves the next one to check");
    target.prepare(5).unwrap();
    assert!(!target.needs_replan(), "planned from the bucket's own list now");
    assert_eq!(c.state().reconciled_at_ms(), c.clock.now_ms());
}

#[test]
fn a_folder_that_keeps_its_key_object_is_not_replanned_and_an_empty_run_makes_no_request() {
    use gcb_engine::backup::target::KeyedTarget;
    let c = Cloud::new();
    c.state().set_reconciled(c.clock.now_ms(), 1, &[], 0, true, "").unwrap();
    let target = c.target();
    target.preflight().unwrap();
    assert!(!target.needs_replan());
    assert_eq!(c.state().reconciled_at_ms(), c.clock.now_ms());
    let before = c.bucket.requests().len();
    c.run(&c.target(), &[]);
    assert_eq!(c.bucket.requests().len(), before, "nothing to copy and nothing due: no request at all");
}

#[test]
fn a_file_found_again_on_the_phone_gets_a_full_entry_over_the_one_made_from_its_block() {
    let c = Cloud::new();
    let a = c.phone.add_as(1, "IMG_55.jpg", "DCIM/Camera/", 300, 1_700_000_001_000);
    assert_eq!(c.run(&c.target(), std::slice::from_ref(&a)).copied, 1);
    let full = c.index_entries().remove(0);
    for k in c.segments() {
        c.bucket.remove(&k);
    }
    use gcb_engine::ports::Store;
    let _ = c.keep.delete(gcb_engine::backup::journal::FILE.to_owned());
    let index = c.index();
    index.add(gcb_engine::entry::CloudEntry { name: "IMG_".to_owned(), folder: String::new(), rebuilt: true, sha256: None, ..full.clone() }).unwrap();
    index.flush().unwrap();
    assert_eq!(c.index_entries()[0].name, "IMG_");
    c.later(8 * DAY);
    let fresh = Arc::new(MemoryLedger::new());
    let engine = BackupEngine { ledger: fresh, reader: c.phone.clone(), clock: c.clock.clone() };
    let r = engine.run(&c.target(), std::slice::from_ref(&a), &gcb_engine::backup::engine::NoControl, &gcb_engine::backup::engine::NoNotes, &c.cancel()).unwrap();
    assert_eq!(r.already_there, 1);
    let merged = c.index_entries();
    assert_eq!(merged.len(), 1);
    assert_eq!((merged[0].name.as_str(), merged[0].rebuilt, merged[0].id.clone()), ("IMG_55.jpg", false, full.id));
}

#[test]
fn an_object_too_short_to_hold_a_header_and_a_block_is_left_alone_without_a_read() {
    let c = Cloud::new();
    c.bucket.put(&format!("o/{}", "ab".repeat(32)), &[]);
    c.bucket.put(&format!("o/{}", "cd".repeat(32)), &[0u8; 300]);
    let r = c.run(&c.target(), &[]);
    assert_eq!(r.end, BackupEnd::Complete);
    assert!(c.bucket.requests().iter().all(|s| !(s.method == Method::Get && s.key.starts_with("o/"))), "no ranged read of an object shorter than a header and a block");
    assert!(c.index_entries().is_empty());
}

#[test]
fn a_key_object_that_went_missing_is_written_again_from_the_phones_own_key_and_read_back() {
    let c = Cloud::new();
    c.bucket.remove("k");
    let r = c.run(&c.target(), &[c.phone.add(1, 100)]);
    assert_eq!((r.end, r.copied), (BackupEnd::Complete, 1));
    assert_eq!(*gcb_engine::entry::repo::unwrap_master(&c.code, &c.object("k")).unwrap(), c.master);
    let req = c.bucket.requests();
    let k = req.iter().position(|s| s.method == Method::Put && s.key == "k").unwrap();
    let o = req.iter().position(|s| s.method == Method::Put && s.key.starts_with("o/")).unwrap();
    assert!(k < o, "it was written before the first upload");
}

#[test]
fn a_repo_json_whose_check_does_not_match_never_blocks_a_backup_whose_key_object_opens() {
    let c = Cloud::new();
    for (i, text) in [r#"{"gcb":1,"check":"tampered"}"#, r#"{"gcb":1}"#, "not json at all"].into_iter().enumerate() {
        c.bucket.put("repo.json", text.as_bytes());
        let r = c.run(&c.target(), &[c.phone.add(i as i64 + 1, 200)]);
        assert_eq!((r.end, r.copied), (BackupEnd::Complete, 1), "{text}");
    }
    // The key object is what decides: another one ends the run, whatever repo.json says.
    c.bucket.put("repo.json", &gcb_engine::entry::repo::repo_json(&c.code));
    c.bucket.put("k", &gcb_engine::entry::repo::wrap_master(&c.code, &master_of(57)).unwrap());
    assert_eq!(c.run(&c.target(), &[c.phone.add(99, 200)]).end, BackupEnd::Cloud(CloudWhy::WrongCode));
}

#[test]
fn a_repo_json_that_is_missing_hidden_or_damaged_is_written_again_once_the_key_object_opens_and_read_back() {
    let c = Cloud::new();
    let check = gcb_engine::entry::repo::check(&c.code);
    let zero = format!(r#"{{"gcb":0,"check":"{check}"}}"#);
    let damaged: [Option<&str>; 7] = [None, Some("not json at all"), Some(r#"{"gcb":1}"#), Some(r#"{"gcb":"1","check":"x"}"#), Some(r#"{"gcb":1,"check":"tampered"}"#), Some("[]"), Some(&zero)];
    for (i, text) in damaged.iter().enumerate() {
        match text {
            None => c.bucket.remove("repo.json"),
            Some(t) => c.bucket.put("repo.json", t.as_bytes()),
        }
        let before = c.bucket.requests().len();
        let r = c.run(&c.target(), &[c.phone.add(10 + i as i64, 200)]);
        assert_eq!(r.end, BackupEnd::Complete, "{text:?}");
        let mine = c.bucket.requests()[before..].to_vec();
        let put = mine.iter().position(|s| s.method == Method::Put && s.key == "repo.json").unwrap_or_else(|| panic!("{text:?}: repo.json was written"));
        let read = mine.iter().rposition(|s| s.method == Method::Get && s.key == "repo.json").unwrap();
        assert!(read > put, "{text:?}: and read back after the write");
        assert!(mine.iter().all(|s| !(s.method == Method::Put && s.key == "k")), "{text:?}: the key object was not touched");
        assert_eq!(gcb_engine::entry::repo::parse_repo(&c.object("repo.json")).unwrap().check.as_deref(), Some(check.as_str()));
    }
    // A good one is left alone: no write.
    let before = c.bucket.requests().len();
    c.run(&c.target(), &[c.phone.add(99, 200)]);
    assert!(c.bucket.requests()[before..].iter().all(|s| !(s.key == "repo.json" && s.method == Method::Put)));
}

#[test]
fn a_marker_that_reads_back_as_the_old_text_is_not_a_reason_to_stop_the_backup() {
    let c = Cloud::new();
    let stale = b"not json at all".to_vec();
    c.bucket.put("repo.json", &stale);
    // A caching proxy: once the marker was written, a read answers the text it had before.
    let written = Arc::new(std::sync::atomic::AtomicBool::new(false));
    let (w, bucket, old) = (written.clone(), c.bucket.clone(), stale.clone());
    c.bucket.on_request(move |s| {
        if s.method == Method::Put && s.key == "repo.json" {
            w.store(true, std::sync::atomic::Ordering::SeqCst);
        }
        if s.method == Method::Get && s.key == "repo.json" && w.load(std::sync::atomic::Ordering::SeqCst) {
            bucket.put("repo.json", &old);
        }
    });
    let r = c.run(&c.target(), &[c.phone.add(1, 300)]);
    assert_eq!((r.end, r.copied), (BackupEnd::Complete, 1), "the marker is informational, never a gate");
    assert!(written.load(std::sync::atomic::Ordering::SeqCst), "it was written");
}

#[test]
fn a_marker_that_says_it_is_newer_is_never_written_over_however_it_is_spelled() {
    let mut not_utf8 = vec![b'{', b'"', b'n', b'"', b':', b'"', 0xFF, b'"', b','];
    not_utf8.extend_from_slice(br#""gcb":3}"#);
    let nested = format!(r#"{{"gcb":3,"x":{}{}}}"#, "[".repeat(20), "]".repeat(20));
    let markers: Vec<(&str, Vec<u8>)> = vec![
        ("a byte-order mark", "\u{FEFF}{\"gcb\":3}".as_bytes().to_vec()),
        ("a key twice", br#"{"gcb":3,"gcb":3,"check":"x"}"#.to_vec()),
        ("nested too deep", nested.into_bytes()),
        ("past Int", br#"{"gcb":3000000000}"#.to_vec()),
        ("the largest Long", br#"{"gcb":9223372036854775807}"#.to_vec()),
        ("past Long", br#"{"gcb":99999999999999999999}"#.to_vec()),
        ("a text for the number", br#"{"gcb":"3"}"#.to_vec()),
        ("a comment", br#"{"gcb":3} // newer"#.to_vec()),
        ("single quotes", br#"{'gcb':3}"#.to_vec()),
        ("an equals sign", br#"{"gcb"=3}"#.to_vec()),
        ("an arrow", br#"{"gcb"=>3}"#.to_vec()),
        ("a plus sign", br#"{"gcb":+3}"#.to_vec()),
        ("bytes that are not UTF-8", not_utf8),
    ];
    let c = Cloud::new();
    for (what, bytes) in markers {
        c.bucket.put("repo.json", &bytes);
        let before = c.bucket.requests().len();
        let r = c.run(&c.target(), &[c.phone.add(500 + what.len() as i64, 200)]);
        assert_eq!(r.end, BackupEnd::Cloud(CloudWhy::NewerFormat), "{what}");
        assert_eq!(c.object("repo.json"), bytes, "{what}: the marker is as it was");
        assert!(c.bucket.requests()[before..].iter().all(|s| !matches!(s.method, Method::Put | Method::Delete | Method::Post)), "{what}: nothing was written");
    }
}

#[test]
fn a_marker_that_says_nothing_newer_is_still_repaired_once_the_key_object_opens() {
    let c = Cloud::new();
    for text in [r#"{"gcb":1,"gcb":1,"check":"x"}"#, r#"{"gcb":"1"}"#, "\u{FEFF}{\"gcb\":1}", "garbage", "", r#"{"gcb":0}"#] {
        c.bucket.put("repo.json", text.as_bytes());
        let r = c.run(&c.target(), &[c.phone.add(600 + text.len() as i64, 200)]);
        assert_eq!(r.end, BackupEnd::Complete, "[{text}]");
        assert!(gcb_engine::entry::repo::parse_repo(&c.object("repo.json")).is_some_and(|m| m.is_for(&c.code)), "[{text}] was written again");
    }
}

#[test]
fn a_repo_json_of_a_newer_version_is_refused_whatever_else_it_holds_or_lacks_and_one_with_unknown_fields_is_ours() {
    let c = Cloud::new();
    let check = gcb_engine::entry::repo::check(&c.code);
    for text in [r#"{"gcb":3}"#.to_owned(), r#"{"gcb":9,"check":5}"#.to_owned(), format!(r#"{{"gcb":3,"check":"{check}"}}"#)] {
        c.bucket.put("repo.json", text.as_bytes());
        let r = c.run(&c.target(), &[c.phone.add(text.len() as i64, 200)]);
        assert_eq!(r.end, BackupEnd::Cloud(CloudWhy::NewerFormat), "{text}");
    }
    assert!(writes(&c).is_empty(), "nothing was written to it");
    c.bucket.put("repo.json", format!(r#"{{"gcb":1,"check":"{check}","note":"x","list":[1,2]}}"#).as_bytes());
    assert_eq!(c.run(&c.target(), &[c.phone.add(1, 100)]).end, BackupEnd::Complete);
}

// ------------------------------------------------------------------------------------------------ is it really ours

#[test]
fn an_object_of_the_right_length_that_is_not_this_files_or_holds_garbage_is_not_taken_for_it_and_is_replaced() {
    let c = Cloud::new();
    let (a, b) = (c.phone.add(1, 400), c.phone.add(2, 400));
    c.run(&c.target(), std::slice::from_ref(&a));
    // b's name holds a's whole object: the same length, a valid object, but its metadata block belongs to another id.
    c.bucket.put(&format!("o/{}", c.id_of(&b)), &c.object(&format!("o/{}", c.id_of(&a))));
    let engine = BackupEngine { ledger: Arc::new(MemoryLedger::new()), reader: c.phone.clone(), clock: c.clock.clone() };
    let r = engine.run(&c.target(), std::slice::from_ref(&b), &gcb_engine::backup::engine::NoControl, &gcb_engine::backup::engine::NoNotes, &c.cancel()).unwrap();
    assert_eq!((r.copied, r.already_there), (1, 0));
    assert_eq!(c.open_original(&c.id_of(&b)), c.phone.content(2));
    let g = c.phone.add(3, 400);
    c.bucket.put(&format!("o/{}", c.id_of(&g)), &vec![0u8; Cloud::object_length(400) as usize]);
    let r = c.run(&c.target(), std::slice::from_ref(&g));
    assert_eq!(r.copied, 1);
    assert_eq!(c.open_original(&c.id_of(&g)), c.phone.content(3));
}

#[test]
fn the_same_file_uploaded_twice_never_shares_a_header_or_a_key() {
    let c = Cloud::new();
    let a = c.phone.add(1, 400);
    c.run(&c.target(), std::slice::from_ref(&a));
    let key = format!("o/{}", c.id_of(&a));
    let first = c.object(&key)[..gcb_core::format::HEADER].to_vec();
    c.bucket.remove(&key);
    let engine = BackupEngine { ledger: Arc::new(MemoryLedger::new()), reader: c.phone.clone(), clock: c.clock.clone() };
    let r = engine.run(&c.target(), std::slice::from_ref(&a), &gcb_engine::backup::engine::NoControl, &gcb_engine::backup::engine::NoNotes, &c.cancel()).unwrap();
    assert_eq!(r.copied, 1);
    let second = c.object(&key)[..gcb_core::format::HEADER].to_vec();
    assert_ne!(first, second, "the header holds the random salt: a repeated header means a repeated key with the same counters");
    assert_eq!(c.open_original(&c.id_of(&a)), c.phone.content(1));
}

// ----------------------------------------------------------------------------------------------- clock and provider

#[test]
fn a_phone_clock_an_hour_off_is_corrected_from_the_buckets_own_time_and_the_run_goes_on() {
    for code in [None, Some("SignatureDoesNotMatch"), Some("RequestExpired"), Some("AccessDenied")] {
        let c = Cloud::new();
        c.bucket.quirks(|q| {
            q.max_skew_ms = Some(15 * 60_000);
            q.skew_code = code.map(str::to_owned);
        });
        c.bucket.set_phone_skew_ms(-3_600_000);
        let r = c.run(&c.target(), &[c.phone.add(1, 300)]);
        assert_eq!((r.end, r.copied), (BackupEnd::Complete, 1), "{code:?}");
    }
}
