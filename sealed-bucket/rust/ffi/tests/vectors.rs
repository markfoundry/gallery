//! Every known answer the app's Kotlin proves (`vectors/`: repo, share, sigv4, code), reached only through the calls the
//! bindings export. Nothing key-shaped is copied into this file: the fixtures are read at runtime.

use gcb_core::hash::sha256_hex as sha;
use gcb_core::json::{self, Value};
use gcb_core::{b64, from_hex};
use gcb_ffi::*;
use std::path::PathBuf;

fn vectors() -> PathBuf {
    let dir = std::env::var_os("GCB_VECTORS").map(PathBuf::from).unwrap_or_else(|| PathBuf::from(env!("CARGO_MANIFEST_DIR")).join("../../vectors"));
    assert!(dir.join("README.md").is_file(), "no vectors at {} (set GCB_VECTORS)", dir.display());
    dir
}

fn read(rel: &str) -> Vec<u8> {
    std::fs::read(vectors().join(rel)).unwrap_or_else(|_| panic!("{rel} is missing from vectors/"))
}

fn load(rel: &str) -> Value {
    json::parse_bytes(&read(rel)).expect("strict JSON")
}

fn at<'a>(v: &'a Value, path: &[&str]) -> &'a Value {
    path.iter().fold(v, |v, k| v.get(k).unwrap_or_else(|| panic!("no {k}")))
}

fn s<'a>(v: &'a Value, path: &[&str]) -> &'a str {
    match at(v, path) {
        Value::Str(x) => x,
        other => panic!("not a string: {other:?}"),
    }
}

fn int(v: &Value, path: &[&str]) -> i64 {
    match at(v, path) {
        Value::Int(x) => *x,
        other => panic!("not an integer: {other:?}"),
    }
}

fn list<'a>(v: &'a Value, key: &str) -> &'a [Value] {
    match v.get(key) {
        Some(Value::Arr(a)) => a,
        _ => panic!("no list {key}"),
    }
}

fn unhex(text: &str) -> Vec<u8> {
    from_hex(text).unwrap()
}

/// A segment's or manifest's id field: its 16-byte name, then 16 zero bytes.
fn name_id(name: &str) -> Vec<u8> {
    [unhex(name), vec![0; 16]].concat()
}

fn code_raw() -> Vec<u8> {
    match code_parse(s(&load("repo/expected.json"), &["code"]).into()) {
        CodeRead::Ok { raw } => raw,
        other => panic!("the fixture's code reads as {other:?}"),
    }
}

fn master() -> Vec<u8> {
    open_key_object(code_raw(), read("repo/bucket/k")).unwrap()
}

#[test]
fn the_code_opens_k_and_matches_repo_json() {
    let e = load("repo/expected.json");
    let raw = code_raw();
    assert_eq!(code_format(raw.clone()).unwrap(), s(&e, &["code"]));
    assert_eq!(code_parse(s(&e, &["vaultCode"]).into()), CodeRead::VaultCode);
    assert_eq!(repo_check(raw.clone()).unwrap(), s(&e, &["check"]));
    let repo = json::parse_bytes(&read("repo/bucket/repo.json")).unwrap();
    assert!(repo_check_matches(raw.clone(), s(&repo, &["check"]).into()).unwrap());
    let mut other = raw.clone();
    other[15] ^= 1;
    assert!(!repo_check_matches(other.clone(), s(&repo, &["check"]).into()).unwrap());
    assert_eq!(open_key_object(other, read("repo/bucket/k")), Err(FfiError::Tag));
    // M wrapped again (a fresh salt) opens to the same M.
    let m = master();
    assert_eq!(open_key_object(raw.clone(), seal_key_object(raw.clone(), m.clone()).unwrap()).unwrap(), m);
    // As Kotlin's unwrapMaster (the oracle's K1): a key of zeros opens to its zeros, and the caller refuses it as an empty key.
    assert_eq!(open_key_object(raw.clone(), seal_key_object(raw, vec![0; 32]).unwrap()).unwrap(), vec![0u8; 32]);
}

#[test]
fn keys_give_the_apps_id_and_open_the_thumbnail_and_the_segments() {
    let e = load("repo/expected.json");
    let keys = Keys::new(master()).unwrap();
    let id = keys.id(s(&e, &["idCheck", "source"]).as_bytes().to_vec(), int(&e, &["idCheck", "size"]), int(&e, &["idCheck", "modifiedMs"])).unwrap();
    assert_eq!(gcb_core::to_hex(&id), s(&e, &["idCheck", "id"]));
    let thumb_id = s(&e, &["thumbnail", "id"]);
    let plain = keys.open(2, unhex(thumb_id), read(&format!("repo/bucket/t/{thumb_id}"))).unwrap();
    assert_eq!((plain.len() as i64, sha(&plain)), (int(&e, &["thumbnail", "size"]), s(&e, &["thumbnail", "sha256"]).into()));
    assert_eq!(open_object(master(), 2, unhex(thumb_id), read(&format!("repo/bucket/t/{thumb_id}"))).unwrap(), plain);
    let segs = list(&e, "segments");
    for sg in segs {
        let name = s(sg, &["name"]);
        let bytes = read(&format!("repo/bucket/x/{name}"));
        let plain = keys.open(3, name_id(name), bytes.clone()).unwrap();
        let seg = gcb_core::index::parse_segment(&plain).expect("readable");
        assert_eq!((seg.seq as i64, seg.entries.len() as i64), (int(sg, &["seq"]), int(sg, &["entries"])), "{name}");
        let mut other = name_id(name);
        other[0] ^= 1;
        assert_eq!(keys.open(3, other, bytes), Err(FfiError::Tag));
    }
    assert_eq!(segs.len(), 2);
}

#[test]
fn the_original_opens_by_its_block_chunk_by_chunk_and_by_range() {
    let e = load("repo/expected.json");
    let o = at(&e, &["original"]);
    let id_hex = s(o, &["id"]);
    let (id, bytes) = (unhex(id_hex), read(&format!("repo/bucket/o/{id_hex}")));
    let size = int(o, &["size"]);
    assert_eq!(bytes.len() as i64, int(o, &["objectLength"]));
    let keys = Keys::new(master()).unwrap();
    let header = bytes[..24].to_vec();
    // The block: an entry for this id and this size.
    let meta = keys.open_meta(id.clone(), bytes[..24 + 2064].to_vec()).unwrap();
    let gcb_core::index::Line::Entry(entry) = gcb_core::index::parse_line(std::str::from_utf8(&meta).unwrap()) else { panic!("an entry") };
    assert_eq!((entry.id.as_str(), entry.size as i64), (id_hex, size));
    assert_eq!(open_meta(master(), id.clone(), bytes[..24 + 2064].to_vec()).unwrap(), meta);
    // Chunk by chunk, with the key kept in Rust and with a copy of it: the content's hash.
    let key = keys.object_key(1, id.clone(), header.clone()).unwrap();
    let (step, start) = (1usize << 20, 24 + 2064);
    let chunks = (size as usize).div_ceil(step).max(1);
    assert_eq!(chunks, 3, "the fixture is an original of three chunks");
    let (mut kept, mut copied) = (Vec::new(), Vec::new());
    for i in 0..chunks {
        let from = start + i * (step + 16);
        let piece = bytes[from..(from + step + 16).min(bytes.len())].to_vec();
        kept.extend(keys.open_chunk(1, id.clone(), header.clone(), size, i as i64, piece.clone()).unwrap());
        copied.extend(open_chunk(key.clone(), 1, id.clone(), header.clone(), size, i as i64, piece).unwrap());
    }
    assert_eq!((sha(&kept), sha(&copied)), (s(o, &["sha256"]).into(), s(o, &["sha256"]).into()));
    assert_eq!(sha(&open_object(master(), 1, id.clone(), bytes.clone()).unwrap()), s(o, &["sha256"]));
    // Every ranged read the app proves.
    let ranges = list(o, "ranges");
    for r in ranges {
        let (a, b) = (int(r, &["from"]), int(r, &["to"]));
        let plan = plan_range(size, a, b).unwrap();
        let answer = bytes[plan.from as usize..=plan.to_inclusive as usize].to_vec();
        let got = decrypt_range(key.clone(), id.clone(), header.clone(), size, a, b, answer).unwrap();
        assert_eq!(sha(&got), s(r, &["sha256"]), "{a}-{b}");
    }
    assert_eq!(ranges.len(), 5);
}

#[test]
fn a_share_item_and_both_manifests_open_with_the_links_keys() {
    let e = load("share/expected.json");
    let item = at(&e, &["item"]);
    let id_hex = s(item, &["id"]);
    let id = unhex(id_hex);
    let (o, t) = (read(&format!("share/bucket/phone/o/{id_hex}")), read(&format!("share/bucket/phone/t/{id_hex}")));
    let keys = Keys::new(b64::decode(s(&e, &["master"])).unwrap()).unwrap();
    // The salts the app sealed with, read from the headers the keys are made from.
    assert_eq!((&o[8..24], &t[8..24]), (&b64::decode(s(item, &["salt"])).unwrap()[..], &b64::decode(s(item, &["thumbSalt"])).unwrap()[..]));
    let ik = keys.item_keys(id.clone(), o[..24].to_vec(), Some(t[..24].to_vec())).unwrap();
    assert_eq!(b64::encode(&ik.original), s(item, &["ko"]));
    assert_eq!(b64::encode(ik.thumb.as_ref().unwrap()), s(item, &["kt"]));
    assert_eq!(derive_key(b64::decode(s(&e, &["master"])).unwrap(), 2, id.clone(), t[..24].to_vec()).unwrap(), *ik.thumb.as_ref().unwrap());
    // A recipient's view: the original with K_o a chunk at a time (the block skipped), the thumbnail with K_t.
    let size = int(item, &["size"]);
    let (step, start) = (1usize << 20, 24 + 2064);
    let mut plain = Vec::new();
    for i in 0..(size as usize).div_ceil(step).max(1) {
        let from = start + i * (step + 16);
        plain.extend(open_chunk(ik.original.clone(), 1, id.clone(), o[..24].to_vec(), size, i as i64, o[from..(from + step + 16).min(o.len())].to_vec()).unwrap());
    }
    assert_eq!(sha(&plain), s(item, &["sha256"]));
    let thumb = open_chunk(ik.thumb.clone().unwrap(), 2, id.clone(), t[..24].to_vec(), (t.len() - 24 - 16) as i64, 0, t[24..].to_vec()).unwrap();
    assert_eq!(sha(&thumb), s(item, &["thumbSha256"]));
    for which in ["tier1", "tier2"] {
        let x = at(&e, &[which]);
        let share_id = s(x, &["shareId"]);
        let bytes = read(&format!("share/bucket/phone/s/{share_id}"));
        let sk = b64::decode(s(x, &["s"])).unwrap();
        let plain = open_object(sk.clone(), 5, name_id(share_id), bytes.clone()).unwrap();
        assert_eq!(sha(&plain), s(x, &["manifestSha256"]), "{which}");
        // K_s, the manifest's own key, from S and the header's salt.
        assert_eq!(bytes[8..24], b64::decode(s(x, &["salt"])).unwrap()[..], "{which}");
        assert_eq!(derive_key(sk.clone(), 5, name_id(share_id), bytes[..24].to_vec()).unwrap(), b64::decode(s(x, &["ks"])).unwrap(), "{which}");
        assert_eq!(open_object(sk, 5, vec![0; 32], bytes), Err(FfiError::Tag), "{which} under another name");
    }
}

fn joined(v: &Value) -> String {
    match v {
        Value::Arr(parts) => parts.iter().map(|p| if let Value::Str(x) = p { x.as_str() } else { panic!("a part") }).collect(),
        _ => panic!("parts"),
    }
}

fn fields(v: &Value, key: &str) -> Vec<Field> {
    list(v, key)
        .iter()
        .map(|p| match p {
            Value::Arr(kv) => match kv.as_slice() {
                [Value::Str(name), Value::Str(value)] => Field { name: name.clone(), value: value.clone() },
                _ => panic!("pair"),
            },
            _ => panic!("pair"),
        })
        .collect()
}

#[test]
fn every_sigv4_vector_signs_to_its_answer() {
    let v = load("sigv4/sigv4.json");
    let signer = |c: &Value| {
        let who = at(&v, &["signers", s(c, &["signer"])]);
        (joined(at(who, &["id"])), joined(at(who, &["value"])))
    };
    let header = list(&v, "header");
    for c in header {
        let (key_id, value) = signer(c);
        let r = HttpRequest { method: s(c, &["method"]).into(), path: s(c, &["path"]).into(), query: fields(c, "query"), headers: fields(c, "headers"), payload_sha256: s(c, &["payload"]).into() };
        let got = sign_request_at(key_id, value, s(c, &["region"]).into(), r, s(c, &["date"]).into()).unwrap();
        assert_eq!((got.signed_headers.as_str(), got.signature.as_str()), (s(c, &["signedHeaders"]), s(c, &["signature"])), "{}", s(c, &["name"]));
        assert!(got.headers[2].value.ends_with(&format!("Signature={}", got.signature)));
    }
    let presigned = list(&v, "presigned");
    for c in presigned {
        let (key_id, value) = signer(c);
        let got = presign_url(key_id, value, s(c, &["region"]).into(), s(c, &["host"]).into(), s(c, &["path"]).into(), s(c, &["date"]).into(), int(c, &["expires"])).unwrap();
        assert_eq!(got.signature, s(c, &["signature"]), "{}", s(c, &["name"]));
        assert_eq!(got.url.as_bytes(), b64::decode(s(c, &["url"])).unwrap(), "{}", s(c, &["name"]));
    }
    assert_eq!((header.len(), presigned.len()), (9, 5));
}

#[test]
fn the_tier1_links_address_is_the_one_presign_url_makes() {
    let e = load("share/expected.json");
    let t = at(&e, &["tier1"]);
    let (bucket, prefix, share_id) = (s(&e, &["bucket", "bucket"]), s(&e, &["bucket", "prefix"]), s(t, &["shareId"]));
    let life = (int(t, &["endMs"]) - int(&e, &["signing", "atMs"])) / 1000;
    let got = presign_url(
        s(&e, &["signing", "id"]).into(),
        s(&e, &["signing", "value"]).into(),
        s(&e, &["bucket", "region"]).into(),
        s(&e, &["bucket", "host"]).into(),
        format!("/{bucket}/{prefix}s/{share_id}"),
        s(&e, &["signing", "amzDate"]).into(),
        life,
    )
    .unwrap();
    let link = String::from_utf8(read("share/link-tier1.txt")).unwrap();
    let address = link.trim().rsplit('.').next().unwrap();
    assert_eq!(got.url.as_bytes(), b64::decode(address).unwrap());
}

#[test]
fn every_code_vector_gives_the_apps_verdict() {
    let v = load("code/codes.json");
    for c in list(&v, "codes") {
        let raw = unhex(s(c, &["raw"]));
        assert_eq!(code_format(raw.clone()).unwrap(), s(c, &["text"]));
        assert_eq!(code_parse(s(c, &["text"]).into()), CodeRead::Ok { raw: raw.clone() });
        assert_eq!(code_parse(s(c, &["vault"]).into()), CodeRead::VaultCode);
    }
    for c in list(&v, "typed") {
        assert_eq!(code_parse(s(c, &["text"]).into()), CodeRead::Ok { raw: unhex(s(c, &["raw"])) }, "{}", s(c, &["text"]));
    }
    let refused = list(&v, "refused");
    for c in refused {
        let want = match s(c, &["why"]) {
            "checksum" => CodeRead::BadChecksum,
            "vault" => CodeRead::VaultCode,
            "length" => CodeRead::WrongLength { characters: int(c, &["count"]) as u32 },
            "character" => CodeRead::BadCharacter { character: s(c, &["char"]).into() },
            other => panic!("verdict {other}"),
        };
        assert_eq!(code_parse(s(c, &["text"]).into()), want, "{:?}", s(c, &["text"]));
    }
    assert!(!refused.is_empty());
}
