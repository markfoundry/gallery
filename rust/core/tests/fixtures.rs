//! Known answers made by the Android app's own Kotlin (WebFixturesTest, WebShareFixturesTest), read at runtime from the fixture
//! folder the viewer and the iPhone core also read. Nothing key-shaped is copied into this file.

mod common;

use common::{expected, int, read, s};
use gcb_core::container::{self, Opener, Sealer};
use gcb_core::format::{self, KIND_INDEX, KIND_KEY, KIND_ORIGINAL, KIND_SHARE, KIND_THUMB, NO_ID};
use gcb_core::hash::sha256_hex as sha;
use gcb_core::json::Value;
use gcb_core::share::{self, Link, Manifest, Tier};
use gcb_core::sigv4::{self, Credentials};
use gcb_core::{Error, b64, code, hex_array, index, keys, view};

fn id32(hex: &str) -> [u8; 32] {
    hex_array(hex).unwrap()
}

fn key32(text: &str) -> [u8; 32] {
    *b64::decode32(text).unwrap()
}

fn secret() -> [u8; 16] {
    *code::parse(s(&expected("expected.json"), &["code"])).unwrap()
}

fn master() -> [u8; 32] {
    *container::open_key_object(&secret(), &read("bucket/k")).unwrap()
}

/// The same plaintext sealed again with the salt in the fixture's own header must give the fixture's bytes exactly.
fn reseal(ikm: &[u8], kind: u8, id: &[u8; 32], plain: &[u8], meta: Option<&[u8]>, fixture: &[u8]) {
    let salt: [u8; 16] = fixture[8..24].try_into().unwrap();
    let mut sl = Sealer::with_fixed_salt(ikm, kind, id, &salt, meta, Some(plain.len() as u64)).unwrap();
    let mut out = Vec::new();
    for piece in plain.chunks(1000) {
        sl.push(piece, &mut out).unwrap();
    }
    sl.finish(&mut out).unwrap();
    assert!(out == fixture, "kind {kind}: the reseal differs from the Kotlin bytes");
}

#[test]
fn the_code_parses_formats_and_checks_as_the_app() {
    let e = expected("expected.json");
    let sec = secret();
    assert_eq!(code::format(&sec).as_str(), s(&e, &["code"]));
    assert_eq!(*code::parse(&s(&e, &["code"]).to_lowercase().replace('-', " ")).unwrap(), sec);
    assert_eq!(code::parse(s(&e, &["vaultCode"])), Err(Error::VaultCode));
    assert_eq!(keys::repo_check(&sec), s(&e, &["check"]));
    let repo = gcb_core::json::parse_bytes(&read("bucket/repo.json")).unwrap();
    assert_eq!(repo.get("gcb"), Some(&Value::Int(1)));
    assert!(keys::repo_check_matches(&sec, s(&repo, &["check"])));
    let mut other = sec;
    other[15] ^= 1;
    assert!(!keys::repo_check_matches(&other, s(&repo, &["check"])));
}

#[test]
fn kind4_the_key_object_opens_and_reseals_byte_for_byte() {
    let k = read("bucket/k");
    let m = master();
    reseal(&secret(), KIND_KEY, &NO_ID, &[&[1u8][..], &m].concat(), None, &k);
    assert_eq!(container::open_small(&secret(), KIND_KEY, &[1u8; 32], &k), Err(Error::Tag));
    let mut wrong = secret();
    wrong[0] ^= 1;
    assert_eq!(container::open_key_object(&wrong, &k), Err(Error::Tag));
    // A key of zeros: the core's own reader refuses it; unwrap_master, the app's reading behind the bindings, returns it.
    let zeros = container::seal_key_object(&secret(), &[0u8; 32]).unwrap();
    assert_eq!(container::open_key_object(&secret(), &zeros), Err(Error::Damaged("a key of zeros")));
    assert_eq!(*container::unwrap_master(&secret(), &zeros).unwrap(), [0u8; 32]);
}

#[test]
fn the_id_is_the_apps() {
    let e = expected("expected.json");
    let ck = keys::CloudKeys::new(&master());
    let id = ck.id(s(&e, &["idCheck", "source"]), int(&e, &["idCheck", "size"]) as u64, int(&e, &["idCheck", "modifiedMs"])).unwrap();
    assert_eq!(gcb_core::to_hex(&id), s(&e, &["idCheck", "id"]));
}

#[test]
fn kind2_the_thumbnail_opens_and_reseals() {
    let e = expected("expected.json");
    let id_hex = s(&e, &["thumbnail", "id"]);
    let t = read(&format!("bucket/t/{id_hex}"));
    let plain = container::open_small(&master(), KIND_THUMB, &id32(id_hex), &t).unwrap();
    assert_eq!(plain.len() as i64, int(&e, &["thumbnail", "size"]));
    assert_eq!(sha(&plain), s(&e, &["thumbnail", "sha256"]));
    reseal(&master(), KIND_THUMB, &id32(id_hex), &plain, None, &t);
    assert!(container::open_small(&master(), KIND_THUMB, &id32(id_hex), &t[..t.len() - 1]).is_err());
}

#[test]
fn kind1_the_original_opens_whole_and_by_range_and_reseals() {
    let e = expected("expected.json");
    let o = e.get("original").unwrap();
    let id_hex = s(o, &["id"]);
    let id = id32(id_hex);
    let bytes = read(&format!("bucket/o/{id_hex}"));
    assert_eq!(bytes.len() as i64, int(o, &["objectLength"]));
    let m = master();
    let (meta, whole) = container::open_original(&m, &id, &bytes).unwrap();
    assert_eq!(sha(&whole), s(o, &["sha256"]));
    let index::Line::Entry(entry) = index::parse_line(std::str::from_utf8(&meta).unwrap()) else { panic!("block is an entry") };
    assert_eq!(entry.size as i64, int(o, &["size"]));
    // The streaming opener, fed in uneven pieces, gives the same.
    let header = format::header_of(&bytes).unwrap();
    let key = keys::object_key_of(&m, KIND_ORIGINAL, &id, &header).unwrap();
    let mut opener = Opener::new(&key, KIND_ORIGINAL, &header, &id, entry.size).unwrap();
    let mut plain = Vec::new();
    for piece in bytes[format::data_start(KIND_ORIGINAL) as usize..].chunks(77_777) {
        opener.push(piece, &mut plain).unwrap();
    }
    opener.finish().unwrap();
    assert!(plain == whole);
    let Some(Value::Arr(ranges)) = o.get("ranges") else { panic!() };
    for r in ranges {
        let (a, b) = (int(r, &["from"]) as u64, int(r, &["to"]) as u64);
        let plan = container::plan_range(entry.size, a, b).unwrap();
        let got = container::decrypt_range(&key, &header, &id, &plan, &bytes[plan.from() as usize..=plan.to_inclusive() as usize]).unwrap();
        assert_eq!(sha(&got), s(r, &["sha256"]), "{a}-{b}");
    }
    reseal(&m, KIND_ORIGINAL, &id, &plain, Some(&meta), &bytes);
}

#[test]
fn kind3_the_segments_open_parse_count_and_reseal() {
    let e = expected("expected.json");
    let Some(Value::Arr(segs)) = e.get("segments") else { panic!() };
    let m = master();
    for sg in segs {
        let name = s(sg, &["name"]);
        let bytes = read(&format!("bucket/x/{name}"));
        let id = format::name_id(name).unwrap();
        let plain = container::open_small(&m, KIND_INDEX, &id, &bytes).unwrap();
        let seg = index::parse_segment(&plain).expect("readable");
        assert_eq!((seg.seq as i64, seg.entries.len() as i64, seg.damaged as i64), (int(sg, &["seq"]), int(sg, &["entries"]), int(sg, &["badLines"])), "{name}");
        reseal(&m, KIND_INDEX, &id, &plain, None, &bytes);
        // A segment copied under another name does not open.
        let mut other = id;
        other[0] ^= 1;
        assert_eq!(container::open_small(&m, KIND_INDEX, &other, &bytes), Err(Error::Tag));
    }
}

/// vectors/lines2/repo-format2.json: the same bucket read by format 2 counts one more bad line (a `v` 2 line with no `k`), and every
/// other value is the one of expected.json, the entries shown included.
#[test]
fn kind3_the_segments_read_by_format_2_as_repo_format2_says() {
    let e = expected("expected.json");
    let f2 = gcb_core::json::parse_bytes(&std::fs::read(common::vectors().join("lines2/repo-format2.json")).unwrap()).unwrap();
    let Some(Value::Arr(listing)) = e.get("listing") else { panic!() };
    let m = master();
    let segments: Vec<_> = listing
        .iter()
        .filter_map(|k| if let Value::Str(k) = k { k.strip_prefix("x/") } else { None })
        .map(|name| index::parse_segment2(&container::open_small(&m, KIND_INDEX, &format::name_id(name).unwrap(), &read(&format!("bucket/x/{name}"))).unwrap()).ok())
        .collect();
    assert_eq!(segments.len(), 2);
    let v = view::view(&segments, 0);
    let d = v.damage;
    assert_eq!((d.bad_lines as i64, d.unreadable as i64, d.gaps as i64), (int(&f2, &["stats", "badLines"]), int(&e, &["stats", "unreadable"]), int(&e, &["stats", "gaps"])));
    assert_eq!(d.bad_lines as i64, int(&e, &["stats", "badLines"]) + 1, "one more than version 1");
    assert_eq!((d.damaged_tombstones, d.newer, v.raises_marker, v.held.len() + v.due.len()), (0, 0, true, 0));
    let Some(Value::Arr(why)) = f2.get("why") else { panic!() };
    for w in why {
        let line = s(w, &["line"]);
        assert_eq!((index::parse_line(line), s(w, &["v1"])), (index::Line::Newer, "newer"));
        assert!(matches!(index::parse_line2(line), index::Line2::Damaged { tombstone: false, .. }) && s(w, &["format2"]) == "damage");
    }
    let Some(Value::Arr(entries)) = e.get("entries") else { panic!() };
    let row = |id: &str, n: &str, h: Option<&str>, at: i64, rb: bool| format!("{id} {n} {h:?} {at} {rb}");
    // The library folds an older version of a file under `older`; the view shows every id.
    let older = |x: &Value| match x.get("older") {
        Some(Value::Arr(a)) => a.clone(),
        _ => Vec::new(),
    };
    let mut want: Vec<String> = entries
        .iter()
        .flat_map(|x| std::iter::once(x.clone()).chain(older(x)))
        .map(|x| {
            let h = match x.get("sha256") {
                Some(Value::Str(h)) => Some(h.as_str()),
                _ => None,
            };
            row(s(&x, &["id"]), s(&x, &["name"]), h, int(&x, &["atMs"]), matches!(x.get("rebuilt"), Some(Value::Bool(true))))
        })
        .collect();
    want.sort();
    let got: Vec<String> = v.live.iter().map(|x| row(&x.id, &x.name, x.sha256.as_deref(), x.at_ms, x.rebuilt)).collect();
    assert_eq!(got, want);
}

#[test]
fn kind5_the_share_manifests_and_their_items_open_with_the_links_keys() {
    let e = expected("share/expected.json");
    let item = e.get("item").unwrap();
    let id_hex = s(item, &["id"]);
    let id = id32(id_hex);
    let m = key32(s(&e, &["master"]));
    let o = read(&format!("share/bucket/phone/o/{id_hex}"));
    let t = read(&format!("share/bucket/phone/t/{id_hex}"));
    let (ko, kt) = share::item_keys(&m, &id, &o, Some(&t)).unwrap();
    assert_eq!(b64::encode(&ko[..]), s(item, &["ko"]));
    assert_eq!(b64::encode(&kt.unwrap()[..]), s(item, &["kt"]));
    for (tier, which) in [(Tier::Presigned, "tier1"), (Tier::Service, "tier2")] {
        let x = e.get(which).unwrap();
        let share_id = s(x, &["shareId"]);
        let sk = key32(s(x, &["s"]));
        let bytes = read(&format!("share/bucket/phone/s/{share_id}"));
        let plain = share::open_manifest(&sk, share_id, &bytes).unwrap();
        assert_eq!(sha(&plain), s(x, &["manifestSha256"]));
        assert_eq!(b64::encode(&plain), s(x, &["manifest"]).trim_end_matches('=').replace('+', "-").replace('/', "_"));
        // Read, then written again: the app's bytes exactly (its fixed field order and escaping).
        let man = Manifest::read(&plain, tier).unwrap();
        assert_eq!(b64::encode(&man.items[0].original[..]), s(item, &["ko"]));
        assert!(*man.to_bytes().unwrap() == *plain, "{which}: the manifest written again differs");
        let other = if tier == Tier::Presigned { Tier::Service } else { Tier::Presigned };
        assert!(Manifest::read(&plain, other).is_err(), "{which} read as the other tier");
        reseal(&sk, KIND_SHARE, &format::name_id(share_id).unwrap(), &plain, None, &bytes);
        // The link's S opens nothing else: not under another name.
        assert!(share::open_manifest(&sk, "00000000000000000000000000000000", &bytes).is_err());
        // The link text written by the app parses to this share, and is written back the same.
        let text = String::from_utf8(read(&format!("share/link-{which}.txt"))).unwrap();
        let fragment = text.trim().split_once('#').unwrap().1;
        let link = Link::parse_fragment(fragment).unwrap();
        assert_eq!((link.tier, link.share_id.as_str(), *link.s()), (tier, share_id, sk));
        assert_eq!(link.fragment().as_str(), fragment);
    }
    // A recipient opens the original with K_o alone (the block skipped, the size from the manifest) and the thumbnail with K_t.
    let plain = container::open_original_with_key(&ko, &id, int(item, &["size"]) as u64, &o).unwrap();
    assert_eq!(sha(&plain), s(item, &["sha256"]));
    let thumb = container::open_small_with_key(&key32(s(item, &["kt"])), KIND_THUMB, &id, &t).unwrap();
    assert_eq!(sha(&thumb), s(item, &["thumbSha256"]));
}

#[test]
fn the_tier1_links_presigned_addresses_are_the_apps() {
    let e = expected("share/expected.json");
    let t = e.get("tier1").unwrap();
    let creds = Credentials::new(s(&e, &["signing", "id"]), s(&e, &["signing", "value"]));
    let (host, bucket, prefix, region) = (s(&e, &["bucket", "host"]), s(&e, &["bucket", "bucket"]), s(&e, &["bucket", "prefix"]), s(&e, &["bucket", "region"]));
    let date = s(&e, &["signing", "amzDate"]);
    let life = ((int(t, &["endMs"]) - int(&e, &["signing", "atMs"])) / 1000) as u64;
    let share_id = s(t, &["shareId"]);
    let link = String::from_utf8(read("share/link-tier1.txt")).unwrap();
    let parsed = Link::parse_fragment(link.trim().split_once('#').unwrap().1).unwrap();
    let (mine, _) = sigv4::presign(&creds, region, host, &format!("/{bucket}/{prefix}s/{share_id}"), date, life).unwrap();
    assert_eq!(Some(mine), parsed.manifest_url);
    // And every item address inside the sealed manifest.
    let plain = share::open_manifest(&key32(s(t, &["s"])), share_id, &read(&format!("share/bucket/phone/s/{share_id}"))).unwrap();
    let man = Manifest::read(&plain, Tier::Presigned).unwrap();
    let item = &man.items[0];
    let urls = item.urls.as_ref().unwrap();
    for (got, folder) in [(Some(&urls.original), "o"), (urls.thumb.as_ref(), "t")] {
        let (mine, _) = sigv4::presign(&creds, region, host, &format!("/{bucket}/{prefix}{folder}/{}", item.id), date, life).unwrap();
        assert_eq!(Some(&mine), got);
    }
}
