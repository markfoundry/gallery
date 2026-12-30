//! Kind 6, a batch of user data under `u/` (vectors/userdata, made by the Kotlin UserDataFixturesTest): the container of a segment
//! with its own kind byte. The core has no reader of what a batch holds; this is the format layer only.

mod common;

use common::{expected, int, read, s, vectors};
use gcb_core::container::{self, Sealer};
use gcb_core::format::{self, KIND_INDEX, KIND_KEY, KIND_SHARE, KIND_THUMB, KIND_USER_DATA};
use gcb_core::hash::sha256_hex as sha;
use gcb_core::json::{self, Value};
use gcb_core::{Error, code};

fn master() -> [u8; 32] {
    let secret: [u8; 16] = *code::parse(s(&expected("expected.json"), &["code"])).unwrap();
    *container::open_key_object(&secret, &read("bucket/k")).unwrap()
}

fn known() -> Value {
    json::parse_bytes(&std::fs::read(vectors().join("userdata/expected.json")).expect("userdata/expected.json")).expect("strict JSON")
}

fn batch(name: &str) -> Vec<u8> {
    std::fs::read(vectors().join("userdata/bucket/u").join(name)).unwrap_or_else(|_| panic!("batch {name}"))
}

fn batches(v: &Value) -> &[Value] {
    match v.get("batches") {
        Some(Value::Arr(a)) => a,
        other => panic!("no batches: {other:?}"),
    }
}

#[test]
fn kind6_has_the_exponent_of_a_segment() {
    assert_eq!(KIND_USER_DATA, 6);
    assert_eq!(format::chunk_log2(KIND_USER_DATA).unwrap(), 16);
    assert_eq!(format::chunk_log2(KIND_USER_DATA).unwrap(), format::chunk_log2(KIND_INDEX).unwrap());
    let k = known();
    assert_eq!(int(&k, &["kind"]), 6);
    assert_eq!(int(&k, &["chunkLog2"]), 16);
    assert!(format::chunk_log2(7).is_err());
}

#[test]
fn every_batch_of_the_vectors_opens_and_reseals_byte_for_byte() {
    let m = master();
    let k = known();
    assert_eq!(batches(&k).len(), 3);
    for b in batches(&k) {
        let (label, name) = (s(b, &["label"]), s(b, &["name"]));
        let id = format::name_id(name).unwrap();
        let bytes = batch(name);
        assert_eq!(bytes.len() as i64, int(b, &["objectLength"]), "{label}");
        assert_eq!(&bytes[..8], &[b'G', b'C', b'B', 1, 6, 16, 0, 0], "{label}");
        let plain = container::open_small(&m, KIND_USER_DATA, &id, &bytes).unwrap();
        assert_eq!(plain.len() as i64, int(b, &["size"]), "{label}");
        assert_eq!(sha(&plain), s(b, &["sha256"]), "{label}");
        // The same plaintext sealed again with the salt of the vector's own header gives the vector's bytes.
        let salt: [u8; 16] = bytes[8..24].try_into().unwrap();
        let mut sl = Sealer::with_fixed_salt(&m, KIND_USER_DATA, &id, &salt, None, Some(plain.len() as u64)).unwrap();
        let mut out = Vec::new();
        for piece in plain.chunks(1000) {
            sl.push(piece, &mut out).unwrap();
        }
        sl.finish(&mut out).unwrap();
        assert!(out == bytes, "{label}: the reseal differs from the Kotlin bytes");
    }
}

#[test]
fn a_batch_opens_as_no_other_kind_and_under_no_other_name() {
    let m = master();
    let k = known();
    let all = batches(&k);
    let small = all.iter().find(|b| s(b, &["label"]) == "small").unwrap();
    let other = all.iter().find(|b| s(b, &["label"]) == "empty").unwrap();
    let id = format::name_id(s(small, &["name"])).unwrap();
    let bytes = batch(s(small, &["name"]));
    for kind in [KIND_THUMB, KIND_INDEX, KIND_KEY, KIND_SHARE] {
        assert!(container::open_small(&m, kind, &id, &bytes).is_err(), "as kind {kind}");
    }
    assert_eq!(container::open_small(&m, KIND_USER_DATA, &format::name_id(s(other, &["name"])).unwrap(), &bytes), Err(Error::Tag));
    let mut wrong = m;
    wrong[0] ^= 1;
    assert_eq!(container::open_small(&wrong, KIND_USER_DATA, &id, &bytes), Err(Error::Tag));
    assert!(container::open_small(&m, KIND_USER_DATA, &id, &bytes[..bytes.len() - 1]).is_err());
    // A segment of vectors/repo is no batch.
    let listing = expected("expected.json");
    let seg = match listing.get("segments") {
        Some(Value::Arr(a)) => s(&a[0], &["name"]).to_string(),
        other => panic!("no segments: {other:?}"),
    };
    assert!(container::open_small(&m, KIND_USER_DATA, &format::name_id(&seg).unwrap(), &read(&format!("bucket/x/{seg}"))).is_err());
}
