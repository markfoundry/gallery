//! The readers as Kotlin and Swift see them, without UniFFI: every field of an entry where it belongs, each verdict typed,
//! and numbers a host may pass that the format has no use for (negative, zero) answered as "no", never refused.

use gcb_ffi::{
    HeaderRead, IndexEntry, IndexTombstone, LineRead, MarkerRead, content_range_is, content_range_starts, is_object_url, parse_header, parse_line, parse_segment, parse_segment2,
    read_marker, repair_version,
};

const ID: &str = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

/// Every field a value no other field has, so a field read into another's place shows.
fn line() -> String {
    format!(
        "{{\"v\":1,\"id\":\"{ID}\",\"n\":\"IMG_1.jpg\",\"d\":\"DCIM/\",\"m\":\"image/jpeg\",\"s\":11,\"mod\":22,\"t\":33,\"w\":44,\"h\":55,\"p\":true,\"h256\":\"{}\",\"th\":false,\"at\":66,\"rb\":true}}",
        "ab".repeat(32)
    )
}

fn entry() -> IndexEntry {
    IndexEntry {
        id: ID.into(),
        name: "IMG_1.jpg".into(),
        folder: "DCIM/".into(),
        mime: "image/jpeg".into(),
        size: 11,
        modified_ms: 22,
        taken_ms: 33,
        width: 44,
        height: 55,
        private_folder: true,
        sha256: Some("ab".repeat(32)),
        thumbnail: false,
        at_ms: 66,
        rebuilt: true,
    }
}

#[test]
fn a_line_crosses_with_every_field_in_its_place() {
    assert_eq!(parse_line(line().into_bytes()), LineRead::Entry { entry: entry() });
    let flipped = line().replace("\"p\":true", "\"p\":false").replace("\"th\":false", "\"th\":true").replace(",\"rb\":true", "");
    let LineRead::Entry { entry: e } = parse_line(flipped.into_bytes()) else { panic!("an entry") };
    assert_eq!((e.private_folder, e.thumbnail, e.rebuilt), (false, true, false));
    let bare = parse_line(format!("{{\"id\":\"{ID}\",\"n\":\"a\",\"s\":0,\"h256\":null}}").into_bytes());
    let LineRead::Entry { entry: e } = bare else { panic!("an entry") };
    assert_eq!((e.folder.as_str(), e.mime.as_str(), e.size, e.modified_ms, e.width, e.sha256, e.at_ms), ("", "", 0, 0, 0, None, 0));
    assert_eq!(parse_line(b"{\"v\":2,\"id\":5}".to_vec()), LineRead::Newer);
    for bad in [&b"not json"[..], b"", b"{\"id\":\"x\",\"n\":\"a\",\"s\":1}", b"\xc0\x80", b"{\"n\":\"\xff\"}"] {
        assert_eq!(parse_line(bad.to_vec()), LineRead::Damaged, "{bad:?}");
    }
    let big = line().replace("\"s\":11", &format!("\"s\":{}", i64::MAX));
    let LineRead::Entry { entry: e } = parse_line(big.into_bytes()) else { panic!("an entry") };
    assert_eq!(e.size, i64::MAX);
}

#[test]
fn a_segment_crosses_whole_in_one_call() {
    let other = line().replace(ID, &"f".repeat(64));
    let text = format!("{{\"seg\":1,\"seq\":7,\"replaces\":[3,5]}}\n{}\nnot json\n{{\"v\":2}}\n\n{other}\n{{\"id\":5}}", line());
    let s = parse_segment(text.into_bytes()).expect("readable");
    assert_eq!((s.seq, s.replaces.as_slice(), s.damaged), (7, &[3, 5][..], 2));
    assert_eq!(s.entries.len(), 2);
    assert_eq!(s.entries[0], entry());
    assert_eq!(s.entries[1].id, "f".repeat(64));
    let max = parse_segment(format!("{{\"seg\":1,\"seq\":{}}}", i32::MAX).into_bytes()).expect("readable");
    assert_eq!((max.seq, max.entries.len(), max.damaged), (i32::MAX, 0, 0));
    for bad in [&b""[..], b"\n \n", b"{\"seg\":1,\"seq\":0}", b"{\"seg\":2,\"seq\":1}", b"{\"seg\":1,\"seq\":1}\n\xc0\x80", b"not json\n{\"seg\":1,\"seq\":1}"] {
        assert_eq!(parse_segment(bad.to_vec()), None, "{bad:?}");
    }
}

#[test]
fn a_header_is_refused_by_the_check_that_failed() {
    let salt: Vec<u8> = (1..=16).collect();
    let header = |b: [u8; 8]| [&b[..], &salt].concat();
    assert_eq!(parse_header(header(*b"GCB\x01\x02\x10\x00\x00"), 2), HeaderRead::Ok { salt: salt.clone() });
    assert_eq!(parse_header([header(*b"GCB\x01\x01\x14\x00\x00"), vec![9; 40]].concat(), 1), HeaderRead::Ok { salt: salt.clone() });
    for (bytes, kind) in [(header(*b"GCC\x01\x02\x10\x00\x00"), 2), (header(*b"GCB\x01\x02\x10\x00\x00")[..23].to_vec(), 2), (Vec::new(), 2)] {
        assert_eq!(parse_header(bytes, kind), HeaderRead::NotOurs);
    }
    for v in [0u8, 2, 0x81] {
        assert_eq!(parse_header(header([b'G', b'C', b'B', v, 2, 16, 0, 0]), 2), HeaderRead::OtherVersion, "version {v}");
    }
    for (b, kind) in [(*b"GCB\x01\x02\x10\x00\x00", 3), (*b"GCB\x01\x02\x14\x00\x00", 2), (*b"GCB\x01\x02\x10\x01\x00", 2), (*b"GCB\x01\x02\x10\x00\x01", 2), (*b"GCB\x01\x07\x10\x00\x00", 7)] {
        assert_eq!(parse_header(header(b), kind), HeaderRead::OtherKind, "{b:?} as {kind}");
    }
}

#[test]
fn a_content_range_number_the_format_cannot_have_is_never_the_range() {
    let h = || Some("bytes 0-23/5000".to_string());
    assert!(content_range_is(h(), 0, 23, 5000));
    assert!(!content_range_is(None, 0, 23, 5000));
    for (a, b, t) in [(-1, 23, 5000), (0, -1, 5000), (0, 23, -1), (0, 23, 5001)] {
        assert!(!content_range_is(h(), a, b, t), "{a} {b} {t}");
    }
    assert!(content_range_starts(h(), 24, Some(5000)));
    assert!(content_range_starts(h(), 24, None));
    assert!(content_range_starts(Some("bytes 0-23/99999999999999999999".into()), 24, None));
    for (count, total) in [(0, None), (-24, None), (23, None), (24, Some(-1)), (24, Some(4999)), (i64::MIN, Some(i64::MIN))] {
        assert!(!content_range_starts(h(), count, total), "{count} {total:?}");
    }
    assert!(!content_range_starts(None, 24, None));
}

#[test]
fn an_object_address_crosses_to_the_core_check() {
    let name = format!("o/{}", "a".repeat(32));
    assert!(is_object_url(format!("https://h.example.org/b/{name}?X-Amz-Signature=00"), name.clone()));
    assert!(is_object_url(format!("https://127.0.0.1:4000/b/{name}"), name.clone()));
    for bad in ["https://h_x.example.org/b/", "https://h.example.org/%zz/", "https://u@h.example.org/b/", "http://h.example.org/b/", "https://[::1]/b/"] {
        assert!(!is_object_url(format!("{bad}{name}"), name.clone()), "{bad}");
    }
    assert!(!is_object_url(format!("https://h.example.org/b/{name}"), format!("t/{}", "a".repeat(32))));
}

#[test]
fn a_format_2_segment_crosses_with_its_tombstones_and_counts() {
    let del = format!("{{\"v\":2,\"k\":\"del\",\"id\":\"{ID}\",\"at\":7,\"pa\":9}}");
    let bad_del = format!("{{\"v\":2,\"k\":\"del\",\"id\":\"{ID}\",\"at\":7,\"pa\":6}}");
    let plain = ["{\"seg\":1,\"seq\":3,\"replaces\":[2]}", &line(), &del, &bad_del, "{\"v\":3}", "{\"v\":2,\"k\":\"other\"}", "not json"].join("\n");
    let s = parse_segment2(plain.clone().into_bytes()).expect("a readable segment");
    assert_eq!((s.seq, s.replaces.clone(), s.entries.clone()), (3, vec![2], vec![entry()]));
    assert_eq!(s.tombstones, vec![IndexTombstone { id: ID.into(), at_ms: 7, purge_after_ms: 9 }]);
    assert_eq!((s.damaged, s.damaged_tombstones, s.newer, s.raises_marker), (2, 1, 2, true));
    // The version 1 reader of the same bytes skips every `v` 2 line: no tombstone, one damaged line.
    let one = parse_segment(plain.into_bytes()).expect("a readable segment");
    assert_eq!((one.entries.len(), one.damaged), (1, 1));
    let plain_one = format!("{{\"seg\":1,\"seq\":1}}\n{}", line());
    assert!(!parse_segment2(plain_one.into_bytes()).expect("a readable segment").raises_marker);
    assert_eq!(parse_segment2(b"no header".to_vec()), None);
}

#[test]
fn a_marker_crosses_with_its_verdict_typed() {
    let read = |t: &str| read_marker(t.as_bytes().to_vec());
    assert_eq!(read("{\"gcb\":1,\"check\":\"x\"}"), MarkerRead::Accepted { version: 1, raised_ms: None });
    assert_eq!(read("{\"gcb\":2,\"check\":\"x\",\"r\":5}"), MarkerRead::Accepted { version: 2, raised_ms: Some(5) });
    assert_eq!(read("{\"gcb\":2}"), MarkerRead::Accepted { version: 2, raised_ms: None });
    assert_eq!(read("{\"gcb\":3}"), MarkerRead::Newer);
    assert_eq!(read("{\"gcb\":\"3\"}"), MarkerRead::Newer);
    assert_eq!(read("{\"gcb\":\"2\"}"), MarkerRead::Damaged { says: Some(2) });
    assert_eq!(read(""), MarkerRead::Damaged { says: None });
    assert_eq!((repair_version(None, None, false), repair_version(Some(1), None, true), repair_version(None, Some(2), false)), (1, 2, 2));
}
