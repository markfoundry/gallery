//! S3Client on MemBucket: the happy path every stream builds on (put, get, ranges, head, listing with continuation, delete,
//! multipart) and the ports of the Kotlin S3ClientTest.

mod common;

use common::s1::ClientRig;
use gcb_engine::bucket::client::{Listed, RangedAnswer, TAG_HEADER};
use gcb_engine::error::{CloudError, CloudWhy};
use gcb_engine::md5;
use gcb_engine::ports::Method;

fn meta(tag: &str) -> Vec<(String, String)> {
    vec![(TAG_HEADER.to_owned(), tag.to_owned())]
}

#[test]
fn a_put_is_read_back_whole_by_range_and_by_head_under_the_folder() {
    let rig = ClientRig::new("pre/");
    let s3 = rig.s3();
    let bytes: Vec<u8> = (0..5000u32).map(|i| (i % 251) as u8).collect();
    let w = s3.put("o/a", bytes.clone(), &meta("t1")).unwrap();
    assert_eq!(w.etag, Some(md5::etag(&bytes)));
    assert!(!w.encrypted);
    assert_eq!(rig.bucket.get("pre/o/a").unwrap(), bytes, "the folder prefix is put before the key");
    assert_eq!(s3.get("o/a").unwrap(), bytes);
    assert_eq!(s3.get_range("o/a", 100, 10).unwrap(), bytes[100..110].to_vec());
    let head = s3.head("o/a").unwrap().unwrap();
    assert_eq!((head.size, head.tag(), head.etag.clone()), (5000, Some("t1"), Some(md5::etag(&bytes))));
    assert_eq!(s3.head("o/none").unwrap(), None);
    assert_eq!(s3.get("o/none"), Err(CloudError::Missing));
    assert_eq!(s3.first_bytes("o/a", 24, Some(5000)).unwrap(), Some(bytes[..24].to_vec()));
    let a = s3.get_ranged("o/a", 10, 19).unwrap();
    assert_eq!(a, RangedAnswer { status: 206, content_range: Some("bytes 10-19/5000".to_owned()), bytes: bytes[10..20].to_vec() });
    s3.check_bucket().unwrap();
}

#[test]
fn a_delete_removes_and_a_missing_one_is_fine() {
    let rig = ClientRig::new("");
    let s3 = rig.s3();
    s3.put("o/x", b"abc".to_vec(), &[]).unwrap();
    s3.delete("o/x").unwrap();
    assert_eq!(rig.bucket.get("o/x"), None);
    s3.delete("o/x").unwrap();
}

#[test]
fn a_listing_pages_through_every_object_under_a_prefix_and_hands_back_keys_without_it() {
    let rig = ClientRig::new("pre/");
    for n in 1..=25 {
        rig.bucket.put(&format!("pre/o/{n:03}"), &vec![0; n]);
    }
    rig.bucket.put("pre/x/other", b"1");
    rig.bucket.put("elsewhere/o/zzz", b"1");
    let s3 = rig.s3();
    let page = s3.list_page("o/", 10, None).unwrap();
    assert_eq!(page.keys.len(), 10);
    assert_eq!(page.keys[0], Listed { key: "o/001".to_owned(), size: 1 });
    assert!(page.next.is_some());
    rig.bucket.quirks(|q| q.list_page_size = Some(7));
    let all = s3.list("o/").unwrap();
    assert_eq!(all.len(), 25);
    assert_eq!(all.last().unwrap(), &Listed { key: "o/025".to_owned(), size: 25 });
    assert_eq!(rig.bucket.count(Method::Get, ""), 1 + 4, "one page of ten, then four of seven");
}

#[test]
fn a_key_with_symbols_in_it_survives_the_xml_of_a_listing() {
    let rig = ClientRig::new("pre/");
    rig.bucket.put("pre/o/a&b<c>", b"abc");
    assert_eq!(rig.s3().list("o/").unwrap(), vec![Listed { key: "o/a&b<c>".to_owned(), size: 3 }]);
}

#[test]
fn a_multipart_upload_is_made_of_its_parts_in_order() {
    let rig = ClientRig::new("pre/");
    let s3 = rig.s3();
    let one = vec![1u8; gcb_engine::testkit::MIN_PART];
    let two = vec![2u8; 10];
    let id = s3.create_upload("o/big", &meta("t")).unwrap();
    assert_eq!(s3.list_uploads("o/").unwrap().iter().map(|u| (u.key.as_str(), u.upload_id.as_str(), u.initiated_ms)).collect::<Vec<_>>(), [("o/big", id.as_str(), rig.bucket.now_ms())]);
    let e1 = s3.put_part("o/big", &id, 1, one.clone()).unwrap().etag.unwrap();
    let e2 = s3.put_part("o/big", &id, 2, two.clone()).unwrap().etag.unwrap();
    assert_eq!(e1, md5::etag(&one));
    let listed = s3.list_parts("o/big", &id).unwrap();
    assert_eq!(listed, vec![(1, e1.clone(), one.len() as u64), (2, e2.clone(), 10)]);
    s3.complete_upload("o/big", &id, &[(1, e1), (2, e2)]).unwrap();
    let mut whole = one;
    whole.extend_from_slice(&two);
    assert_eq!(rig.bucket.get("pre/o/big").unwrap(), whole);
    assert_eq!(s3.head("o/big").unwrap().unwrap().tag(), Some("t"));
    assert_eq!(rig.bucket.open_uploads(), 0);
    let gone = s3.create_upload("o/other", &[]).unwrap();
    s3.abort_upload("o/other", &gone).unwrap();
    assert_eq!(rig.bucket.open_uploads(), 0);
}

#[test]
fn an_abort_of_an_upload_that_is_gone_is_fine() {
    ClientRig::new("pre/").s3().abort_upload("o/x", "no-such-upload").unwrap();
}

#[test]
fn the_marker_and_the_key_object_are_read_up_to_4_kib() {
    let rig = ClientRig::new("pre/");
    let s3 = rig.s3();
    assert_eq!((s3.marker().unwrap(), s3.key_object().unwrap()), (None, None));
    rig.bucket.put("pre/repo.json", b"{\"gcb\":1}");
    rig.bucket.put("pre/k", &[7; 100]);
    assert_eq!(s3.marker().unwrap(), Some(b"{\"gcb\":1}".to_vec()));
    assert_eq!(s3.key_object().unwrap(), Some(vec![7; 100]));
    rig.bucket.put("pre/repo.json", &[b' '; 4097]);
    rig.bucket.put("pre/k", &[7; 4097]);
    assert_eq!(s3.marker().unwrap(), Some(Vec::new()), "a damaged marker, never a failure of the bucket");
    assert_eq!(s3.key_object(), Err(CloudError::Unavailable(CloudWhy::BadRepository)));
    assert_eq!(s3.get_capped("k", 4096), Err(CloudError::TooLarge));
    assert_eq!(rig.bucket.count(Method::Get, "pre/k"), 4, "a body too large is not asked for again");
}

// ------------------------------------------------------------------------------------------------ the ETag (S3ClientTest)

use gcb_engine::bucket::errors::CHECKSUM_MISMATCH;
use gcb_engine::testkit::{Fault, Seen};

const MISMATCH: CloudError = CloudError::BadAnswer(CHECKSUM_MISMATCH);

fn part_puts(rig: &ClientRig) -> usize {
    rig.bucket.requests().iter().filter(|s| s.method == Method::Put && s.has("partNumber")).count()
}

fn puts_of(rig: &ClientRig, key: &str) -> usize {
    rig.bucket.requests().iter().filter(|s| s.method == Method::Put && s.key == key && !s.has("partNumber")).count()
}

fn heads(rig: &ClientRig) -> usize {
    rig.bucket.count(Method::Head, "")
}

fn part_size_asks(rig: &ClientRig) -> usize {
    rig.bucket.requests().iter().filter(|s| s.method == Method::Get && s.has("part-number-marker")).count()
}

#[test]
fn a_bucket_that_encrypts_with_a_key_of_its_own_answers_an_etag_that_is_not_the_md5_and_nothing_is_failed_for_it() {
    let signs = [
        ("x-amz-server-side-encryption", "aws:kms"),
        ("x-amz-server-side-encryption", "aws:kms:dsse"),
        ("x-amz-server-side-encryption-aws-kms-key-id", "arn:aws:kms:eu-central-1:000000000000:key/example"),
        ("x-amz-server-side-encryption-customer-algorithm", "AES256"),
        ("x-amz-server-side-encryption-customer-key-md5", "AAAAAAAAAAAAAAAAAAAAAA=="),
    ];
    for (name, value) in signs {
        let rig = ClientRig::new("pre/");
        rig.bucket.quirks(|q| q.encryption_headers = vec![(name.to_owned(), value.to_owned())]);
        let s3 = rig.s3();
        let bytes: Vec<u8> = (0..1000u32).map(|i| i as u8).collect();
        assert!(s3.put("o/kms", bytes.clone(), &[]).unwrap().encrypted, "{name}");
        assert_eq!(s3.get("o/kms").unwrap(), bytes, "{name}");
        let upload = s3.create_upload("o/big", &[]).unwrap();
        let w = s3.put_part("o/big", &upload, 1, bytes.clone()).unwrap();
        assert!(w.etag.is_some_and(|e| !e.is_empty()), "{name}");
        assert_eq!(part_puts(&rig), 1, "{name}: no retry for an ETag that cannot be compared");
        assert_eq!(puts_of(&rig, "pre/o/kms"), 1, "{name}");
    }
}

#[test]
fn an_etag_that_is_an_md5_stays_compared_when_the_bucket_only_uses_its_own_plain_encryption() {
    let rig = ClientRig::new("pre/");
    rig.bucket.quirks(|q| {
        q.encryption_headers = vec![("x-amz-server-side-encryption".to_owned(), "AES256".to_owned())];
        q.stores_wrong = usize::MAX;
    });
    assert_eq!(rig.s3().put("o/plain", vec![0; 10], &[]), Err(MISMATCH));
}

#[test]
fn an_etag_that_is_an_md5_but_the_wrong_one_is_still_an_error_when_the_bucket_is_not_encrypted() {
    let rig = ClientRig::new("pre/");
    rig.bucket.quirks(|q| q.stores_wrong = usize::MAX);
    assert_eq!(rig.s3().put("o/bad", vec![0; 10], &[]), Err(MISMATCH));
    assert_eq!(puts_of(&rig, "pre/o/bad"), 5, "asked for again five times before it was given up");
}

#[test]
fn one_bad_answer_is_asked_for_again_inside_the_request_and_the_call_succeeds() {
    let rig = ClientRig::new("pre/");
    let s3 = rig.s3();
    rig.bucket.quirks(|q| q.stores_wrong = 1);
    let bytes = vec![7u8; 50];
    s3.put("o/once", bytes.clone(), &[]).unwrap();
    assert_eq!(puts_of(&rig, "pre/o/once"), 2);
    assert_eq!(s3.get("o/once").unwrap(), bytes);
    let upload = s3.create_upload("o/parts", &[]).unwrap();
    rig.bucket.quirks(|q| q.stores_wrong = 1);
    let etag = s3.put_part("o/parts", &upload, 1, bytes.clone()).unwrap().etag;
    assert_eq!(part_puts(&rig), 2);
    assert_eq!(etag, Some(md5::etag(&bytes)));
}

#[test]
fn a_providers_etag_that_is_not_the_md5_but_stored_the_right_bytes_is_accepted_and_not_compared_again() {
    let rig = ClientRig::new("pre/");
    rig.bucket.quirks(|q| q.wrong_etags = usize::MAX);
    let s3 = rig.s3();
    let bytes = vec![7u8; 50];
    s3.put("o/first", bytes.clone(), &[]).unwrap();
    assert_eq!(puts_of(&rig, "pre/o/first"), 2, "the first answer of that form is asked for again; the same ETag again is the provider's form");
    assert_eq!(rig.bucket.count(Method::Head, "pre/o/first"), 1, "one HEAD, on the second answer only");
    assert!(!s3.etags_comparable(), "not compared again in this run");
    s3.put("o/second", bytes.clone(), &[]).unwrap();
    assert_eq!(rig.bucket.count(Method::Head, "pre/o/second"), 0, "no HEAD to ask any more");
    assert_eq!(s3.get("o/second").unwrap(), bytes);
    let upload = s3.create_upload("o/big", &[]).unwrap();
    s3.put_part("o/big", &upload, 1, vec![9; 80]).unwrap();
    assert_eq!(part_puts(&rig), 1, "a part is sent once: the comparison is off");
}

#[test]
fn a_first_big_file_of_a_run_with_an_etag_that_is_not_the_md5_is_asked_about_its_part_once_and_then_uploads() {
    let rig = ClientRig::new("pre/");
    rig.bucket.quirks(|q| q.wrong_etags = usize::MAX);
    let s3 = rig.s3();
    let upload = s3.create_upload("o/big", &[]).unwrap();
    assert!(s3.etags_comparable());
    s3.put_part("o/big", &upload, 1, vec![3; 80]).unwrap();
    s3.put_part("o/big", &upload, 2, vec![3; 80]).unwrap();
    assert_eq!(part_size_asks(&rig), 1, "a part's size is read from the listing of parts, once, on the second answer");
    assert_eq!(part_puts(&rig), 3, "the first part twice, the second once");
    assert!(!s3.etags_comparable());
}

#[test]
fn a_listing_of_parts_that_ignores_the_marker_and_names_another_part_is_not_taken_for_the_size_of_this_one() {
    let rig = ClientRig::new("pre/");
    let s3 = rig.s3();
    let upload = s3.create_upload("o/big", &[]).unwrap();
    s3.put_part("o/big", &upload, 1, vec![1; 80]).unwrap();
    rig.bucket.quirks(|q| {
        q.wrong_etags = usize::MAX;
        q.list_parts_from_start = true;
    });
    assert_eq!(s3.put_part("o/big", &upload, 2, vec![2; 80]), Err(MISMATCH), "a size that belongs to another part was believed");
    assert!(s3.etags_comparable());
}

#[test]
fn the_first_bytes_of_an_object_are_only_read_from_a_206_that_names_them() {
    let rig = ClientRig::new("pre/");
    let bytes: Vec<u8> = (0..5000u32).map(|i| (i % 251) as u8).collect();
    rig.bucket.put("pre/o/big", &bytes);
    rig.bucket.put("pre/o/small", &[0; 100]);
    let s3 = rig.s3();
    assert_eq!(s3.first_bytes("o/big", 2088, None).unwrap(), Some(bytes[..2088].to_vec()));
    assert_eq!(s3.first_bytes("o/small", 2088, None).unwrap(), None, "shorter than asked: not an original of ours");
    assert_eq!(s3.first_bytes("o/none", 2088, None).unwrap(), None, "not there");
    assert_eq!(s3.first_bytes("o/big", 2088, Some(4999)).unwrap(), None, "a total that is not the listed length");
    // A server that ignores Range sends the whole object with a 200: nothing is taken from that.
    rig.bucket.quirks(|q| q.ignores_range = true);
    assert_eq!(s3.first_bytes("o/big", 2088, None).unwrap(), None);
    rig.bucket.quirks(|q| {
        q.ignores_range = false;
        q.range_shift = 3;
    });
    assert_eq!(s3.first_bytes("o/big", 2088, None).unwrap(), None, "a 206 of another range");
}

#[test]
fn a_ranged_read_takes_only_a_206_of_the_range_asked() {
    let rig = ClientRig::new("pre/");
    let bytes: Vec<u8> = (0..1000u32).map(|i| i as u8).collect();
    rig.bucket.put("pre/o/r", &bytes);
    let s3 = rig.s3();
    assert_eq!(s3.get_range("o/r", 100, 10).unwrap(), bytes[100..110].to_vec());
    rig.bucket.quirks(|q| q.ignores_range = true);
    assert_eq!(s3.get_range("o/r", 100, 10), Err(CloudError::BadAnswer("not the range that was asked")), "a 200 is never cut to the range");
    let whole = s3.get_ranged("o/r", 100, 109).unwrap();
    assert_eq!((whole.status, whole.bytes.len()), (200, 0), "nothing is read from a 200");
    rig.bucket.quirks(|q| {
        q.ignores_range = false;
        q.range_shift = 3;
    });
    assert_eq!(s3.get_range("o/r", 100, 10), Err(CloudError::BadAnswer("not the range that was asked")));
    rig.bucket.quirks(|q| q.range_shift = 0);
    assert_eq!(s3.get_ranged("o/r", 2000, 2009), Err(CloudError::Refused { status: 416, code: Some("InvalidRange".to_owned()) }));
    assert_eq!(s3.get_ranged("o/none", 0, 9), Err(CloudError::Missing));
}

#[test]
fn a_bit_flipped_on_the_way_with_the_length_kept_is_asked_for_again_and_the_right_write_is_the_one_believed() {
    let rig = ClientRig::new("pre/");
    let s3 = rig.s3();
    let bytes = vec![7u8; 50];
    rig.bucket.quirks(|q| q.flips_bit = 1);
    s3.put("o/flip", bytes.clone(), &[]).unwrap();
    assert_eq!(puts_of(&rig, "pre/o/flip"), 2, "the flipped write was not accepted for its length");
    assert_eq!(heads(&rig), 0, "no question about the length was needed");
    assert!(s3.etags_comparable());
    assert_eq!(s3.get("o/flip").unwrap(), bytes);
    let upload = s3.create_upload("o/parts", &[]).unwrap();
    rig.bucket.quirks(|q| q.flips_bit = 1);
    s3.put_part("o/parts", &upload, 1, bytes.clone()).unwrap();
    assert_eq!(part_puts(&rig), 2);
    assert!(s3.etags_comparable());
    rig.bucket.quirks(|q| q.flips_bit = 1);
    s3.put("o/flip2", bytes, &[]).unwrap();
    assert_eq!(puts_of(&rig, "pre/o/flip2"), 2, "a later damaged write is still caught");
}

#[test]
fn a_bit_flip_that_keeps_happening_in_another_place_each_time_ends_the_run_after_the_last_try_and_never_switches_the_check_off() {
    let rig = ClientRig::new("pre/");
    rig.bucket.quirks(|q| q.flips_bit = usize::MAX);
    let s3 = rig.s3();
    assert_eq!(s3.put("o/flips", vec![7; 50], &[]), Err(CloudError::Unavailable(CloudWhy::UnverifiableEtag)));
    assert!(s3.etags_comparable());
    assert_eq!(puts_of(&rig, "pre/o/flips"), 5, "asked for again five times before it was given up");
    assert_eq!(heads(&rig), 1, "the length is asked once, after the last try and not before");
    assert_eq!(rig.bucket.requests().iter().position(|s| s.method == Method::Head), Some(5), "and it is the one that tells");
}

#[test]
fn a_provider_whose_etag_is_another_one_every_time_ends_the_run_after_the_last_try_of_the_plain_write_and_of_a_part() {
    let rig = ClientRig::new("pre/");
    rig.bucket.quirks(|q| q.random_etags = true);
    let s3 = rig.s3();
    let bytes = vec![7u8; 50];
    assert_eq!(s3.put("o/random", bytes.clone(), &[]), Err(CloudError::Unavailable(CloudWhy::UnverifiableEtag)));
    assert_eq!(puts_of(&rig, "pre/o/random"), 5);
    assert_eq!(rig.bucket.count(Method::Head, "pre/o/random"), 1, "the stored length was asked once");
    assert!(s3.etags_comparable(), "never the same twice, so never a form of its own");
    let upload = s3.create_upload("o/big", &[]).unwrap();
    assert_eq!(s3.put_part("o/big", &upload, 1, bytes), Err(CloudError::Unavailable(CloudWhy::UnverifiableEtag)));
    assert_eq!(part_puts(&rig), 5);
    assert_eq!(part_size_asks(&rig), 1);
}

#[test]
fn a_write_that_kept_failing_for_another_reason_never_ends_the_run_even_when_an_object_of_the_right_length_is_there() {
    let rig = ClientRig::new("pre/");
    let bytes = vec![7u8; 50];
    rig.bucket.put("pre/o/there", &bytes);
    rig.bucket.inject(100, Fault::status(500, "InternalError"), |s: &Seen| s.method == Method::Put && s.key == "pre/o/there");
    assert_eq!(rig.s3().put("o/there", bytes, &[]), Err(CloudError::Transient(gcb_engine::ports::NetError::HttpStatus { code: 500 })));
    assert_eq!(heads(&rig), 0, "no question about the length for an error that is not a checksum's");
}

#[test]
fn a_wrong_length_after_the_last_try_is_only_that_files_failure_and_never_ends_the_run() {
    let rig = ClientRig::new("pre/");
    rig.bucket.quirks(|q| q.stores_wrong = usize::MAX);
    assert_eq!(rig.s3().put("o/short", vec![7; 50], &[]), Err(MISMATCH));
    assert_eq!(heads(&rig), 5, "asked on every repeat (four) and once after the last try, always wrong");
}

#[test]
fn a_single_wrong_etag_among_right_ones_is_asked_for_again_and_not_taken_for_a_providers_form() {
    let rig = ClientRig::new("pre/");
    rig.bucket.quirks(|q| q.wrong_etags = 1);
    let s3 = rig.s3();
    s3.put("o/one", vec![7; 50], &[]).unwrap();
    assert_eq!(puts_of(&rig, "pre/o/one"), 2);
    assert!(s3.etags_comparable());
    assert_eq!(heads(&rig), 0);
}

#[test]
fn a_mismatch_whose_stored_length_is_wrong_is_still_retried_and_the_comparison_stays_on() {
    let rig = ClientRig::new("pre/");
    rig.bucket.quirks(|q| q.stores_wrong = 1);
    let s3 = rig.s3();
    s3.put("o/once", vec![7; 50], &[]).unwrap();
    assert!(s3.etags_comparable(), "a real bad write does not switch the check off");
    assert_eq!(puts_of(&rig, "pre/o/once"), 2);
}

#[test]
fn answers_with_a_wrong_checksum_do_not_count_as_a_connection_that_keeps_failing() {
    let rig = ClientRig::new("pre/");
    rig.bucket.quirks(|q| q.stores_wrong = usize::MAX);
    let s3 = rig.s3();
    for n in 0..4 {
        assert_eq!(s3.put(&format!("o/bad{n}"), vec![0; 10], &[]), Err(MISMATCH));
    }
    assert_eq!(s3.failed_in_a_row(), 0, "a bucket that answers, even wrongly, is reachable");
}

// ------------------------------------------------------------------------------------------------ answers and retries

#[test]
fn a_complete_that_answers_200_with_an_error_in_the_body_is_an_error() {
    let rig = ClientRig::new("pre/");
    let s3 = rig.s3();
    let id = s3.create_upload("o/x", &[]).unwrap();
    rig.bucket.inject(100, Fault::status(200, "InternalError"), |s: &Seen| s.method == Method::Post && s.has("uploadId"));
    assert_eq!(s3.complete_upload("o/x", &id, &[(1, "\"x\"".to_owned())]), Err(CloudError::Transient(gcb_engine::ports::NetError::HttpStatus { code: 500 })));
    assert_eq!(rig.bucket.requests().iter().filter(|s| s.method == Method::Post && s.has("uploadId")).count(), 5, "an error that may pass is asked for again, five times in all");
}

#[test]
fn the_key_of_an_object_in_a_missing_bucket_is_told_from_a_missing_object() {
    let rig = ClientRig::new("pre/");
    let s3 = rig.s3();
    assert_eq!(s3.head("o/nothing").unwrap(), None);
    assert_eq!(s3.get("o/nothing"), Err(CloudError::Missing));
    rig.bucket.inject(1, Fault::status(404, "NoSuchBucket"), |s: &Seen| s.method == Method::Get);
    assert_eq!(s3.get("o/nothing"), Err(CloudError::Unavailable(CloudWhy::NoBucket)));
    rig.bucket.quirks(|q| q.no_bucket = true);
    assert_eq!(s3.check_bucket(), Err(CloudError::Unavailable(CloudWhy::NoBucket)), "a HEAD of the bucket has no text: its 404 is the bucket's");
}

/// A clock that waits without sleeping and presses Stop once `after` ms were waited (Kotlin's `stop = { slept >= 400 }`).
struct StopAfter {
    inner: gcb_engine::testkit::ManualClock,
    after: u64,
}

impl gcb_engine::ports::Clock for StopAfter {
    fn now_ms(&self) -> i64 {
        self.inner.now_ms()
    }

    fn elapsed_ms(&self) -> i64 {
        self.inner.elapsed_ms()
    }

    fn sleep_ms(&self, ms: u64, cancel: std::sync::Arc<gcb_engine::cancel::Cancel>) -> bool {
        let ok = self.inner.sleep_ms(ms, cancel.clone());
        if self.inner.slept_ms.load(std::sync::atomic::Ordering::SeqCst) >= self.after {
            cancel.cancel();
        }
        ok
    }
}

#[test]
fn a_stop_during_the_back_off_ends_the_wait_at_once() {
    let rig = ClientRig::new("pre/");
    rig.bucket.inject(100, Fault::Status { code: 503, error_code: Some("SlowDown".to_owned()), headers: vec![("Retry-After".to_owned(), "60".to_owned())] }, |_| true);
    let clock = std::sync::Arc::new(StopAfter { inner: gcb_engine::testkit::ManualClock::new(rig.bucket.now_ms()), after: 400 });
    let s3 = rig.s3_on(rig.bucket.door(), clock.clone());
    assert_eq!(s3.head("o/x"), Err(CloudError::Stopped));
    let slept = clock.inner.slept_ms.load(std::sync::atomic::Ordering::SeqCst);
    assert!((400..=600).contains(&slept), "slept {slept} ms of 60,000");
    assert_eq!(rig.bucket.requests().len(), 1);
}

#[test]
fn a_halt_ends_the_wait_like_a_stop_and_the_client_works_again_after() {
    let rig = ClientRig::new("pre/");
    rig.bucket.inject(1, Fault::status(500, "InternalError"), |_| true);
    let s3 = std::sync::Arc::new(rig.s3());
    s3.halt(true);
    assert_eq!(s3.head("o/x"), Err(CloudError::Stopped), "no call while halted");
    assert_eq!(rig.bucket.requests().len(), 0);
    s3.halt(false);
    assert_eq!(s3.head("o/x").unwrap(), None);
    assert_eq!(rig.bucket.requests().len(), 2);
}

#[test]
fn the_last_slow_down_a_request_gets_still_holds_back_the_next_one() {
    let rig = ClientRig::new("pre/");
    rig.bucket.inject(5, Fault::Status { code: 503, error_code: Some("SlowDown".to_owned()), headers: vec![("Retry-After".to_owned(), "30".to_owned())] }, |s: &Seen| s.key == "pre/o/x");
    let s3 = rig.s3();
    assert_eq!(s3.head("o/x"), Err(CloudError::Transient(gcb_engine::ports::NetError::HttpStatus { code: 503 })));
    assert_eq!(rig.slept(), 4 * 30_000, "four waits between five tries");
    s3.put("o/y", vec![0; 10], &[]).unwrap();
    let after = rig.slept() - 120_000;
    assert!((29_000..=30_000).contains(&after), "waited {after} ms: another call waits it out instead of running into it");
}

#[test]
fn every_retry_is_logged_with_its_status_and_number_and_nothing_that_names_the_bucket_the_key_or_the_address() {
    let rig = ClientRig::new("pre/");
    rig.bucket.inject(100, Fault::status(500, "InternalError"), |_| true);
    assert!(rig.s3().head("o/secret-name").is_err());
    assert_eq!(
        rig.lines(),
        [
            "exec: HEAD will be tried again, status=500, retry 1 of 5, waiting 1 s",
            "exec: HEAD will be tried again, status=500, retry 2 of 5, waiting 2 s",
            "exec: HEAD will be tried again, status=500, retry 3 of 5, waiting 4 s",
            "exec: HEAD will be tried again, status=500, retry 4 of 5, waiting 8 s",
            "exec: HEAD failed for good, status=500, tries=5",
        ]
    );
    let all = rig.log.all().join("\n");
    for private in ["secret-name", "pre/", "s3.example.test", "InternalError", "photos-test"] {
        assert!(!all.contains(private), "{private}");
    }
    assert!(rig.log.all().iter().all(|l| l.starts_with("W S3Client ")));
}

#[test]
fn a_connection_that_keeps_dropping_is_logged_by_a_fixed_word_for_what_broke() {
    let rig = ClientRig::new("pre/");
    rig.bucket.inject(100, Fault::Drop, |_| true);
    let s3 = rig.s3();
    assert_eq!(s3.head("o/x"), Err(CloudError::Transient(gcb_engine::ports::NetError::Unreachable)));
    let lines = rig.lines();
    assert_eq!(lines.len(), 5);
    assert_eq!(lines[0], "exec: HEAD will be tried again, error=Unreachable, retry 1 of 5, waiting 1 s");
    assert_eq!(lines[4], "exec: HEAD failed for good, error=Unreachable, tries=5");
    assert_eq!(s3.failed_in_a_row(), 1, "and it counts toward 'could not reach the bucket'");
}

#[test]
fn the_back_off_is_one_two_four_eight_seconds_and_five_tries_are_made() {
    let rig = ClientRig::new("pre/");
    rig.bucket.inject(100, Fault::status(500, "InternalError"), |_| true);
    assert_eq!(rig.s3().head("o/x"), Err(CloudError::Transient(gcb_engine::ports::NetError::HttpStatus { code: 500 })));
    assert_eq!(rig.bucket.requests().len(), 5);
    assert_eq!(rig.slept(), 1000 + 2000 + 4000 + 8000);
}

#[test]
fn fewer_tries_are_made_when_the_client_is_told_so() {
    let rig = ClientRig::new("pre/");
    rig.bucket.inject(100, Fault::status(503, "SlowDown"), |_| true);
    assert!(rig.s3().with_tries(2).head("o/x").is_err());
    assert_eq!(rig.bucket.requests().len(), 2);
}

#[test]
fn a_refusal_is_not_retried() {
    let rig = ClientRig::new("pre/");
    rig.bucket.inject(100, Fault::status(403, "AccessDenied"), |_| true);
    assert_eq!(rig.s3().head("o/x"), Err(CloudError::Unavailable(CloudWhy::WrongKey)));
    assert_eq!(rig.bucket.requests().len(), 1);
    assert_eq!(rig.slept(), 0);
    let other = ClientRig::new("pre/");
    other.bucket.inject(100, Fault::status(403, "Forbidden"), |_| true);
    assert_eq!(other.s3().get("o/x"), Err(CloudError::Refused { status: 403, code: Some("Forbidden".to_owned()) }), "a 403 of no key code fails this call only");
    assert_eq!(other.s3().head("o/x"), Err(CloudError::Unavailable(CloudWhy::WrongKey)), "a HEAD has no error text: a plain 403 is the key");
}

#[test]
fn every_kind_of_read_is_asked_for_again_after_a_dropped_connection() {
    let rig = ClientRig::new("pre/");
    rig.bucket.put("pre/o/x", &[7; 10]);
    let s3 = rig.s3();
    let reads: Vec<Box<dyn Fn() -> bool>> = vec![
        Box::new(|| s3.first_bytes("o/x", 2, None).unwrap().is_some()),
        Box::new(|| s3.get_ranged("o/x", 0, 1).unwrap().status == 206),
        Box::new(|| s3.list_page("o/", 10, None).is_ok()),
        Box::new(|| s3.list_uploads("o/").is_ok()),
        Box::new(|| s3.create_upload("o/y", &[]).is_ok()),
        Box::new(|| s3.get("o/x").is_ok()),
    ];
    for (n, read) in reads.iter().enumerate() {
        rig.bucket.clear_requests();
        rig.bucket.inject(1, Fault::Drop, |_| true);
        assert!(read(), "read {n}");
        assert_eq!(rig.bucket.requests().len(), 2, "read {n}");
    }
    assert_eq!(s3.failed_in_a_row(), 0);
}

// ------------------------------------------------------------------------------------------------ the phone's clock

#[test]
fn a_clock_the_bucket_calls_skewed_is_set_to_the_buckets_date_and_the_call_made_once_more() {
    for code in ["RequestTimeTooSkewed", "RequestExpired", "SignatureDoesNotMatch", "AccessDenied"] {
        let rig = ClientRig::new("pre/");
        rig.bucket.quirks(|q| {
            q.max_skew_ms = Some(15 * 60_000);
            q.skew_code = Some(code.to_owned());
        });
        rig.bucket.set_phone_skew_ms(-3_600_000);
        let s3 = rig.s3();
        s3.put("o/a", vec![1; 10], &[]).unwrap();
        s3.put("o/b", vec![1; 10], &[]).unwrap();
        assert_eq!(rig.bucket.count(Method::Put, "pre/o/"), 3, "{code}: only the first call was signed with the phone's own clock");
        assert_eq!(rig.slept(), 1000, "{code}: the call made again is not a try; it waits only for the second PUT of a name");
    }
}

#[test]
fn a_provider_that_says_skewed_at_three_minutes_is_believed_even_when_the_date_is_within_five() {
    let rig = ClientRig::new("pre/");
    rig.bucket.quirks(|q| {
        q.max_skew_ms = Some(60_000);
        q.skew_code = Some("RequestTimeTooSkewed".to_owned());
    });
    rig.bucket.set_phone_skew_ms(-180_000);
    rig.s3().put("o/a", vec![1; 10], &[]).unwrap();
}

#[test]
fn a_plain_forbidden_at_one_minute_off_is_left_as_a_key_problem() {
    let rig = ClientRig::new("pre/");
    rig.bucket.quirks(|q| {
        q.max_skew_ms = Some(30_000);
        q.skew_code = Some("AccessDenied".to_owned());
    });
    rig.bucket.set_phone_skew_ms(-60_000);
    assert_eq!(rig.s3().list_page("", 1, None), Err(CloudError::Unavailable(CloudWhy::WrongKey)));
    assert_eq!(rig.bucket.requests().len(), 1, "a minute is not blamed: refused once, not tried again");
}

#[test]
fn a_clock_that_stays_skewed_after_one_correction_is_the_clock() {
    let rig = ClientRig::new("pre/");
    rig.bucket.inject(100, Fault::status(403, "RequestTimeTooSkewed"), |_| true);
    assert_eq!(rig.s3().get("o/x"), Err(CloudError::Unavailable(CloudWhy::Clock)));
    assert_eq!(rig.bucket.requests().len(), 2, "corrected once per call");
}

fn send_sync<T: Send + Sync>() {}

#[test]
fn one_client_is_shared_by_every_upload_thread_of_a_run() {
    send_sync::<gcb_engine::bucket::client::S3Client>();
    send_sync::<gcb_engine::bucket::gateway::Gateway>();
    let rig = ClientRig::new("pre/");
    let s3 = std::sync::Arc::new(rig.s3());
    let threads: Vec<_> = (0..4)
        .map(|n| {
            let s3 = s3.clone();
            std::thread::spawn(move || s3.put(&format!("o/{n}"), vec![n as u8; 100], &[]).map(|w| w.etag))
        })
        .collect();
    for t in threads {
        assert!(t.join().unwrap().unwrap().is_some());
    }
    assert_eq!(s3.list("o/").unwrap().len(), 4);
}

#[test]
fn a_bucket_level_check_tells_a_wrong_key_from_a_missing_bucket() {
    let rig = ClientRig::new("pre/");
    rig.bucket.quirks(|q| q.refuses_key = true);
    assert_eq!(rig.s3().check_bucket(), Err(CloudError::Unavailable(CloudWhy::WrongKey)));
    rig.bucket.quirks(|q| {
        q.refuses_key = false;
        q.no_bucket = true;
    });
    assert_eq!(rig.s3().check_bucket(), Err(CloudError::Unavailable(CloudWhy::NoBucket)));
    assert_eq!(rig.s3().list_page("o/", 1, None), Err(CloudError::Unavailable(CloudWhy::NoBucket)));
}
