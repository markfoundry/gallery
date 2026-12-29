//! Kotlin CloudResilienceTest's bucket-side cases at the backup level: what a provider stores or answers wrong, a bucket that
//! encrypts with its own key, a key object of another master, and a run killed between an object and its index entry.
//! The client owns the ETag checks (S1); these say what the run makes of them: a file the bucket did not store right is
//! never recorded, and the next try or run puts it right.

mod common;

use common::s3::{master_of, Cloud};
use gcb_engine::backup::engine::BackupEngine;
use gcb_engine::error::{BackupEnd, CloudWhy};
use gcb_engine::ports::{BackupSource, Ledger, Method};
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
    let r = engine.run(&c.target(), std::slice::from_ref(&a), &gcb_engine::backup::engine::NoControl, &gcb_engine::backup::engine::NoNotes, &c.cancel());
    assert_eq!((r.end, r.copied, r.already_there), (BackupEnd::Complete, 0, 1), "found there, not sent again");
    assert_eq!(c.bucket.count(Method::Put, "o/"), puts);
    assert_eq!(fresh.records(c.target_id.clone()).len(), 1);
    assert!(indexed(&c, &a), "its entry is made again from the object's block");
}
