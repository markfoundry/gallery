//! The folder checks over the client, and interop with a bucket the Kotlin tests wrote (vectors/repo/bucket): Rust reads
//! Kotlin's marker and key object, and writes the marker Kotlin writes, byte for byte.

mod common;

use common::s1::ClientRig;
use gcb_engine::bucket::repo_check::{Folder, read_folder};
use gcb_engine::entry::repo::{parse_repo, repo_json};
use gcb_engine::error::{CloudError, CloudWhy};
use std::path::PathBuf;

fn vectors() -> PathBuf {
    PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../vectors/repo")
}

fn kotlin_code() -> String {
    let text = String::from_utf8(std::fs::read(vectors().join("expected.json")).unwrap()).unwrap();
    let v = gcb_core::json::parse(&text).unwrap();
    match v.get("code") {
        Some(gcb_core::json::Value::Str(c)) => c.clone(),
        other => panic!("no code in expected.json: {other:?}"),
    }
}

#[test]
fn a_bucket_kotlin_wrote_reads_as_its_backup_and_its_marker_is_the_one_rust_writes() {
    let rig = ClientRig::new("");
    let n = common::bucket_dir::load(&rig.bucket, &vectors().join("bucket")).unwrap();
    assert!(n > 3, "{n} objects");
    let s3 = rig.s3();
    let code = gcb_core::code::parse(&kotlin_code()).unwrap();
    let marker = s3.marker().unwrap().unwrap();
    assert_eq!(marker, repo_json(&code), "Rust writes the marker Kotlin wrote, byte for byte");
    let repo = parse_repo(&marker).unwrap();
    assert!(repo.is_for(&code));
    assert_eq!(read_folder(&s3).unwrap(), Folder::Existing { check: repo.check.clone().unwrap() });
    let master = gcb_core::container::open_key_object(&code, &s3.key_object().unwrap().unwrap()).unwrap();
    assert!(master.iter().any(|b| *b != 0), "Kotlin's key object opens to its code");
}

#[test]
fn a_folder_is_empty_partial_not_empty_or_newer() {
    let rig = ClientRig::new("phone/");
    let s3 = rig.s3();
    rig.bucket.put("other/x", b"1");
    rig.bucket.put("phone/.bzEmpty", b"");
    assert_eq!(read_folder(&s3).unwrap(), Folder::Empty, "B2's folder placeholder is no file");
    rig.bucket.put("phone/k", &[1; 100]);
    assert_eq!(read_folder(&s3).unwrap(), Folder::Partial, "a key object and no marker");
    rig.bucket.put("phone/repo.json", b"damaged");
    assert_eq!(read_folder(&s3).unwrap(), Folder::Partial, "a damaged marker next to a key object");
    rig.bucket.remove("phone/k");
    assert_eq!(read_folder(&s3).unwrap(), Folder::NotEmpty);
    rig.bucket.remove("phone/repo.json");
    rig.bucket.put("phone/photo.jpg", b"1");
    assert_eq!(read_folder(&s3).unwrap(), Folder::NotEmpty, "someone's files");
    rig.bucket.put("phone/repo.json", b"{\"gcb\":2,\"check\":\"x\"}");
    assert_eq!(read_folder(&s3), Err(CloudError::Unavailable(CloudWhy::NewerFormat)));
    rig.bucket.put("phone/repo.json", &repo_json(&[3; 16]));
    assert!(matches!(read_folder(&s3).unwrap(), Folder::Existing { .. }));
    rig.bucket.put("phone/k", &[1; 5000]);
    rig.bucket.remove("phone/repo.json");
    assert_eq!(read_folder(&s3), Err(CloudError::Unavailable(CloudWhy::BadRepository)), "a k far larger than a key object");
}
