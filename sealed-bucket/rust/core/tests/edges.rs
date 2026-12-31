//! The format's edges with random keys made at runtime: every size around a chunk boundary, tampering, truncation, the
//! headers a kind may have, strict JSON, dates and Content-Range spellings.

mod common;

use common::{bytes, random};
use gcb_core::container::{self, Sealer};
use gcb_core::format::{self, KIND_INDEX, KIND_ORIGINAL, KIND_THUMB};
use gcb_core::json::{self, Value};
use gcb_core::{Error, index, keys, sigv4, to_hex};

fn meta(id: &[u8; 32], size: usize) -> String {
    format!("{{\"v\":1,\"id\":\"{}\",\"n\":\"V.mp4\",\"s\":{size}}}", to_hex(id))
}

fn seal(m: &[u8; 32], kind: u8, id: &[u8; 32], plain: &[u8]) -> Vec<u8> {
    let json = meta(id, plain.len());
    let mut s = Sealer::fresh(m, kind, id, (kind == KIND_ORIGINAL).then_some(json.as_bytes()), Some(plain.len() as u64)).unwrap();
    let mut out = Vec::new();
    for p in plain.chunks(4093) {
        s.push(p, &mut out).unwrap();
    }
    s.finish(&mut out).unwrap();
    out
}

fn open(m: &[u8; 32], kind: u8, id: &[u8; 32], sealed: &[u8]) -> gcb_core::Result<Vec<u8>> {
    if kind == KIND_ORIGINAL { container::open_original(m, id, sealed).map(|(_, c)| c) } else { container::open_small(m, kind, id, sealed) }
}

#[test]
fn every_size_around_a_chunk_boundary_round_trips_at_the_length_the_spec_says() {
    let (m, id) = (random::<32>(), random::<32>());
    for kind in [KIND_THUMB, KIND_ORIGINAL] {
        let c = format::chunk_size(kind).unwrap() as usize;
        for n in [0, 1, c - 1, c, c + 1, 2 * c, 2 * c + 1] {
            let plain = bytes(n);
            let sealed = seal(&m, kind, &id, &plain);
            assert_eq!(sealed.len() as u64, format::object_length(kind, n as u64).unwrap(), "kind {kind} size {n}");
            let json = meta(&id, n);
            let whole = container::seal(&m, kind, &id, &plain, (kind == KIND_ORIGINAL).then_some(json.as_bytes())).unwrap();
            assert_eq!(whole.len(), sealed.len());
            assert_eq!(open(&m, kind, &id, &whole).unwrap(), plain);
            if kind != KIND_ORIGINAL {
                assert_eq!(format::plain_length(kind, sealed.len() as u64), Ok(n as u64));
            }
            assert_eq!(open(&m, kind, &id, &sealed).unwrap(), plain, "kind {kind} size {n}");
        }
    }
    // An empty file is one empty last chunk; an exact multiple ends on a full chunk, never an extra empty one.
    assert_eq!(format::object_length(KIND_THUMB, 0).unwrap(), 24 + 16);
    assert_eq!(format::object_length(KIND_THUMB, 65_536).unwrap(), 24 + 65_536 + 16);
    assert!(format::plain_length(KIND_THUMB, 24 + 65_536 + 16 + 16).is_err(), "a full chunk then an empty one is not canonical");
    assert!(format::plain_length(KIND_THUMB, 24 + 15).is_err());
}

#[test]
fn a_changed_cut_swapped_or_moved_object_does_not_open() {
    let (m, id) = (random::<32>(), random::<32>());
    let plain = bytes(3 * 65_536 + 5);
    let sealed = seal(&m, KIND_INDEX, &id, &plain);
    for at in [8, 24, 24 + 65_536 + 3, sealed.len() - 1] {
        let mut x = sealed.clone();
        x[at] ^= 1;
        assert!(open(&m, KIND_INDEX, &id, &x).is_err(), "byte {at}");
    }
    let step = 65_536 + 16;
    assert!(open(&m, KIND_INDEX, &id, &sealed[..24 + 2 * step]).is_err(), "cut at a chunk boundary");
    let mut swapped = sealed.clone();
    let (a, b) = (24..24 + step, 24 + step..24 + 2 * step);
    let first = swapped[a.clone()].to_vec();
    swapped.copy_within(b.clone(), a.start);
    swapped[b].copy_from_slice(&first);
    assert_eq!(open(&m, KIND_INDEX, &id, &swapped), Err(Error::Tag));
    let mut other = id;
    other[31] ^= 1;
    assert_eq!(open(&m, KIND_INDEX, &other, &sealed), Err(Error::Tag), "another id");
    assert!(open(&random::<32>(), KIND_INDEX, &id, &sealed).is_err(), "another key");
    let orig = seal(&m, KIND_ORIGINAL, &id, &bytes(1 << 20 | 1));
    assert!(open(&m, KIND_ORIGINAL, &id, &orig[..orig.len() - 1]).is_err());
}

#[test]
fn a_stream_that_is_not_finished_or_not_the_promised_length_never_comes_out_valid() {
    let (m, id) = (random::<32>(), random::<32>());
    let mut s = Sealer::fresh(&m, KIND_THUMB, &id, None, Some(10)).unwrap();
    let mut out = Vec::new();
    s.push(&[1; 9], &mut out).unwrap();
    assert_eq!(s.finish(&mut out), Err(Error::Refused("the content is not the length it was said to be")));
    let mut s = Sealer::fresh(&m, KIND_THUMB, &id, None, None).unwrap();
    let mut out = Vec::new();
    s.push(&bytes(70_000), &mut out).unwrap();
    drop(s);
    assert!(container::open_small(&m, KIND_THUMB, &id, &out).is_err(), "dropped before finish");
    assert!(Sealer::fresh(&m, KIND_ORIGINAL, &id, None, None).is_err(), "an original needs its block");
    assert!(Sealer::fresh(&m, KIND_THUMB, &id, Some(b"{}"), None).is_err());
    assert!(Sealer::fresh(&m, KIND_ORIGINAL, &id, Some(&[b' '; 2047]), None).is_err(), "a block past 2046 bytes");
}

/// A block sealed by hand (no writer makes one with padding that is not zero, or a length past 2046), with the plain AEAD.
fn block(m: &[u8; 32], id: &[u8; 32], header: &[u8; 24], plain: &[u8]) -> Vec<u8> {
    use aes_gcm::aead::AeadInOut;
    use aes_gcm::{Aes256Gcm, KeyInit};
    let key = keys::meta_key(m, KIND_ORIGINAL, id, header[8..].try_into().unwrap());
    let k = Aes256Gcm::new((&*key).into());
    let mut out = plain.to_vec();
    let aad = [&b"gcb1/meta"[..], &format::aad(header, id)].concat();
    let tag = k.encrypt_inout_detached(&[0u8; 12].into(), &aad, out.as_mut_slice().into()).unwrap();
    out.extend_from_slice(&tag);
    [&header[..], &out].concat()
}

#[test]
fn a_metadata_block_with_padding_that_is_not_zero_or_a_length_past_2046_is_refused() {
    let (m, id) = (random::<32>(), random::<32>());
    let header = format::header(KIND_ORIGINAL, &random::<16>()).unwrap();
    let json = meta(&id, 5);
    let mut plain = vec![0u8; 2048];
    plain[..2].copy_from_slice(&(json.len() as u16).to_be_bytes());
    plain[2..2 + json.len()].copy_from_slice(json.as_bytes());
    assert_eq!(container::open_meta(&m, &id, &block(&m, &id, &header, &plain)).unwrap(), json.as_bytes());
    let mut padded = plain.clone();
    padded[2047] = 1;
    assert_eq!(container::open_meta(&m, &id, &block(&m, &id, &header, &padded)), Err(Error::Damaged("metadata block damaged")));
    for n in [2047u16, 2048, u16::MAX] {
        let mut long = plain.clone();
        long[..2].copy_from_slice(&n.to_be_bytes());
        assert!(container::open_meta(&m, &id, &block(&m, &id, &header, &long)).is_err(), "length {n}");
    }
}

#[test]
fn only_the_headers_a_kind_may_have_are_accepted() {
    let salt = random::<16>();
    let good = format::header(KIND_THUMB, &salt).unwrap();
    assert_eq!(format::parse_header(&good, KIND_THUMB).unwrap(), salt);
    for (at, v) in [(0, b'X'), (3, 2), (4, 3), (5, 20), (6, 1), (7, 1)] {
        let mut h = good;
        h[at] = v;
        assert!(format::parse_header(&h, KIND_THUMB).is_err(), "byte {at} = {v}");
    }
    // A thumbnail's header is not a batch of user data's (kind 6), and the first kind the format does not have is 7.
    assert!(format::parse_header(&good, 6).is_err());
    let six = format::header(6, &salt).unwrap();
    assert_eq!(&six[..8], &[b'G', b'C', b'B', 1, 6, 16, 0, 0]);
    assert_eq!(format::parse_header(&six, 6).unwrap(), salt);
    assert!(format::parse_header(&six, KIND_THUMB).is_err());
    assert!(format::parse_header(&good, 7).is_err());
    assert!(format::header(7, &salt).is_err());
    assert!(format::parse_header(&good[..23], KIND_THUMB).is_err());
}

#[test]
fn ranged_reads_decrypt_only_the_chunks_asked() {
    let (m, id) = (random::<32>(), random::<32>());
    let c = 1usize << 20;
    let plain = bytes(3 * c + 100);
    let sealed = seal(&m, KIND_ORIGINAL, &id, &plain);
    let header = format::header_of(&sealed).unwrap();
    let key = keys::object_key_of(&m, KIND_ORIGINAL, &id, &header).unwrap();
    for (a, b) in [(0, 0), (0, c - 1), (c - 1, c), (c + 5, 3 * c + 99), (3 * c, 3 * c + 99)] {
        let p = container::plan_range(plain.len() as u64, a as u64, b as u64).unwrap();
        let got = container::decrypt_range(&key, &header, &id, &p, &sealed[p.from() as usize..=p.to_inclusive() as usize]).unwrap();
        assert_eq!(got, &plain[a..=b]);
        assert!(container::decrypt_range(&key, &header, &id, &p, &sealed[p.from() as usize..p.to_inclusive() as usize]).is_err(), "one byte short");
    }
    assert!(container::plan_range(10, 5, 10).is_err());
    assert!(container::plan_range(10, 6, 5).is_err());
    assert!(container::content_range_is("bytes 0-2087/5000", 0, 2087, 5000));
    assert!(container::content_range_is("  BYTES   0-2087/5000 ", 0, 2087, 5000));
    for bad in ["bytes 0-2087/*", "bytes 00-2087/5000", "bytes\t0-2087/5000", "bytes 0-2087/5000\t", "bytes0-2087/5000", "bytes 0-2086/5000", "byt\u{e9}s 0-1/2"] {
        assert!(!container::content_range_is(bad, 0, 2087, 5000), "{bad:?}");
    }
}

/// Kotlin's contentRangeStarts: bytes 0 to count - 1, of exactly `total` when it is known and of any total written as a
/// number when it is not (even one no u64 holds); never for a count of 0 or a missing header.
#[test]
fn a_content_range_start_is_read_as_kotlin_read_it() {
    use container::content_range_starts as starts;
    assert!(starts(Some("bytes 0-23/5000"), 24, Some(5000)));
    assert!(starts(Some("  BYTES   0-23/5000 "), 24, None));
    assert!(starts(Some("bytes 0-0/1"), 1, Some(1)));
    assert!(starts(Some("bytes 0-23/99999999999999999999999"), 24, None), "any total, however big, when it is not known");
    assert!(!starts(Some("bytes 0-23/99999999999999999999999"), 24, Some(u64::MAX)));
    assert!(starts(Some("bytes 0-23/18446744073709551615"), 24, Some(u64::MAX)));
    for (header, count, total) in [
        (None, 24, None),
        (Some("bytes 0-23/5000"), 24, Some(5001)),
        (Some("bytes 0-23/5000"), 23, None),
        (Some("bytes 0-23/5000"), 25, Some(5000)),
        (Some("bytes 1-24/5000"), 24, None),
        (Some("bytes 00-23/5000"), 24, None),
        (Some("bytes 0-023/5000"), 24, None),
        (Some("bytes 0-23/05000"), 24, None),
        (Some("bytes 0-23/*"), 24, None),
        (Some("bytes 0-23/"), 24, None),
        (Some("bytes\t0-23/5000"), 24, None),
        (Some("bytes 0-23/5000\t"), 24, None),
        (Some("bytes 0--1/5000"), 0, None),
        (Some("bytes 0-0/5000"), 0, None),
        (Some("bytes 0-18446744073709551615/5000"), 0, None),
        (Some("bytes 0-23/50 00"), 24, None),
        (Some("bytes 0-2\u{663}/5000"), 24, None),
    ] {
        assert!(!starts(header, count, total), "{header:?} {count} {total:?}");
    }
}

#[test]
fn strict_json_refuses_what_a_lenient_reader_takes() {
    for bad in [
        "{\"s\":1,\"s\":2}",
        "{\"s\":1,\"\\u0073\":2}",
        "\u{feff}{}",
        "{\"a\":010}",
        "{'a':1}",
        "{a:1}",
        "{\"a\":1};",
        "{\"a\":\"\\ud800\"}",
        "{\"a\":\"\\udc00\"}",
        "{\"a\":\"\t\"}",
        "[1,]",
        "",
        "-",
        "1.",
        "1e",
        "tru",
    ] {
        assert!(json::parse(bad).is_err(), "{bad:?}");
    }
    let nest = |n: usize| format!("{}{}", "[".repeat(n), "]".repeat(n));
    assert!(json::parse(&nest(16)).is_ok());
    assert!(json::parse(&nest(17)).is_err());
    assert_eq!(json::parse("3.0"), Ok(Value::Num("3.0".into())));
    assert_eq!(json::parse("1e2"), Ok(Value::Num("1e2".into())));
    assert_eq!(json::parse("9223372036854775808"), Ok(Value::Num("9223372036854775808".into())));
    assert_eq!(json::parse("-0"), Ok(Value::Int(0)));
    assert_eq!(json::parse(" {\"a\":\"\\ud83d\\ude00\\/\"} "), Ok(Value::Obj(vec![("a".into(), Value::Str("\u{1f600}/".into()))])));
    assert!(json::parse_bytes(b"{\"a\":\"\xc0\x80\"}").is_err(), "an overlong form is not UTF-8");
}

#[test]
fn entries_check_types_and_never_coerce() {
    let id = "a".repeat(64);
    let ok = format!("{{\"id\":\"{id}\",\"n\":\"x\",\"s\":5}}");
    assert!(matches!(index::parse_line(&ok), index::Line::Entry(_)));
    assert_eq!(index::parse_line("{\"v\":2,\"id\":5}"), index::Line::Newer);
    for bad in [
        format!("{{\"id\":\"{id}\",\"n\":\"x\",\"s\":5.0}}"),
        format!("{{\"id\":\"{id}\",\"n\":\"x\",\"s\":\"5\"}}"),
        format!("{{\"id\":\"{id}\",\"n\":\"x\",\"s\":-1}}"),
        format!("{{\"id\":\"{}\",\"n\":\"x\",\"s\":5}}", "A".repeat(64)),
        format!("{{\"id\":\"{id}\",\"n\":\"x\",\"s\":5,\"w\":2147483648}}"),
        format!("{{\"id\":\"{id}\",\"n\":\"x\",\"s\":5,\"h256\":\"\"}}"),
        format!("{{\"id\":\"{id}\",\"n\":\"x\",\"s\":5,\"p\":0}}"),
        format!("{{\"id\":\"{id}\",\"s\":5}}"),
    ] {
        assert_eq!(index::parse_line(&bad), index::Line::Damaged, "{bad}");
    }
    let null_hash = format!("{{\"id\":\"{id}\",\"n\":\"x\",\"s\":5,\"h256\":null}}");
    let index::Line::Entry(e) = index::parse_line(&null_hash) else { panic!() };
    assert_eq!(e.sha256, None);
    let seg = format!("\n \r\n{{\"seq\":2,\"seg\":1}}\n{ok}\r\nnot json\n\n{{\"v\":3}}");
    let s = index::parse_segment(seg.as_bytes()).unwrap();
    assert_eq!((s.seq, s.entries.len(), s.damaged), (2, 1, 1));
    assert!(index::parse_segment(b"{\"seg\":2,\"seq\":1}").is_err());
    assert!(index::parse_segment(b"{\"seg\":1,\"seq\":0}").is_err());
    assert!(index::parse_segment(b"{\"seg\":1,\"seq\":2147483648}").is_err());
    assert!(index::parse_segment(b"{\"seg\":1,\"seq\":1,\"replaces\":[0]}").is_err());
    assert!(index::parse_segment(b"{\"seg\":1,\"seq\":1}\n\xc0\x80").is_err(), "an overlong form is not UTF-8");
}

#[test]
fn dates_are_formatted_from_the_hosts_clock_and_bad_ones_refused() {
    assert_eq!(sigv4::amz_date(0), "19700101T000000Z");
    assert_eq!(sigv4::amz_date(951_782_400_000), "20000229T000000Z");
    assert_eq!(sigv4::amz_date(1_798_540_200_999), "20261229T103000Z");
    let c = sigv4::Credentials::new("id", "value");
    for bad in ["2026-12-29T10:30:00Z", "20261229T103000", "2026122AT103000Z", "20261229T10300\u{e9}"] {
        assert!(sigv4::presign(&c, "r1", "h.example", "/b/k", bad, 60).is_err(), "{bad}");
    }
    for life in [0, 604_801] {
        assert!(sigv4::presign(&c, "r1", "h.example", "/b/k", "20261229T103000Z", life).is_err());
    }
    assert!(sigv4::presign(&c, "r1", "h.example", "b/k", "20261229T103000Z", 60).is_err(), "a path without /");
    assert_eq!(format!("{c:?}"), "Credentials(hidden)");
}
