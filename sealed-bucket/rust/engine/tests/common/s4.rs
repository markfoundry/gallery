//! Stream S4's integration-test helpers (only S4 edits this file; its tests are `tests/s4_*.rs`).

use gcb_core::json::{self, Value};
use gcb_engine::testkit::MemBucket;
use std::path::PathBuf;

/// The shared `vectors/` folder (made by the app's Kotlin tests): `GCB_VECTORS`, else the repository's own.
pub fn vectors() -> PathBuf {
    std::env::var_os("GCB_VECTORS").map(PathBuf::from).unwrap_or_else(|| PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../vectors"))
}

/// `vectors/repo`: the bucket Kotlin's `WebFixturesTest` wrote, loaded into a `MemBucket`, and its `expected.json`.
pub fn kotlin_repo() -> (MemBucket, Value) {
    let root = vectors().join("repo");
    let bucket = MemBucket::new("s3.test.example", "kotlin-made");
    let loaded = super::bucket_dir::load(&bucket, &root.join("bucket")).expect("vectors/repo/bucket is missing");
    assert!(loaded >= 6, "the Kotlin bucket has its six objects");
    let expected = json::parse_bytes(&std::fs::read(root.join("expected.json")).expect("vectors/repo/expected.json is missing")).unwrap();
    (bucket, expected)
}

/// The master key `k` of `vectors/repo` opens to with the recovery code of `expected.json`.
pub fn kotlin_master(bucket: &MemBucket, expected: &Value) -> [u8; 32] {
    let Some(Value::Str(code)) = expected.get("code") else { panic!("no code in expected.json") };
    let raw = gcb_core::code::parse(code).unwrap();
    let key = gcb_core::container::open_key_object(&raw, &bucket.get("k").unwrap()).unwrap();
    let mut m = [0u8; 32];
    m.copy_from_slice(&key[..]);
    m
}

pub fn int(v: &Value, key: &str) -> i64 {
    match v.get(key) {
        Some(Value::Int(n)) => *n,
        other => panic!("{key} is not a number: {other:?}"),
    }
}

pub fn text(v: &Value, key: &str) -> String {
    match v.get(key) {
        Some(Value::Str(s)) => s.clone(),
        other => panic!("{key} is not a text: {other:?}"),
    }
}

pub fn list<'a>(v: &'a Value, key: &str) -> &'a [Value] {
    match v.get(key) {
        Some(Value::Arr(a)) => a,
        other => panic!("{key} is not a list: {other:?}"),
    }
}

/// The library's own rows of `vectors/repo` (Kotlin `IndexMerge`), each with the ids of its older copies, in the library's
/// order. `expected.json` pins **version 1's** fold, one row per folder and name; the library folds only the same bytes (the
/// same size and plaintext hash), so a copy with other bytes is a row of its own (Kotlin `WebFixturesTest` says the same).
pub fn app_rows(expected: &Value) -> Vec<(Value, Vec<String>)> {
    let bytes_of = |v: &Value| match v.get("sha256") {
        Some(Value::Str(h)) => Some((h.clone(), int(v, "size"))),
        _ => None,
    };
    let mut rows: Vec<(Value, Vec<String>)> = Vec::new();
    for e in list(expected, "entries") {
        let mut copies = Vec::new();
        for o in list(e, "older") {
            if bytes_of(o).is_some() && bytes_of(o) == bytes_of(e) {
                copies.push(text(o, "id"));
            } else {
                rows.push((o.clone(), Vec::new()));
            }
        }
        rows.push((e.clone(), copies));
    }
    // Newest date taken first, no date last, the smaller id first inside a date.
    rows.sort_by_key(|(v, _)| (int(v, "takenMs") == 0, std::cmp::Reverse(int(v, "takenMs")), text(v, "id")));
    rows
}

/// `stats.badLines` of `vectors/repo` as a format 2 reader counts it (`vectors/lines2/repo-format2.json`).
pub fn format2_bad_lines() -> i64 {
    let v = json::parse_bytes(&std::fs::read(vectors().join("lines2/repo-format2.json")).expect("vectors/lines2/repo-format2.json is missing")).unwrap();
    int(v.get("stats").expect("stats"), "badLines")
}
