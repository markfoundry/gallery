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
