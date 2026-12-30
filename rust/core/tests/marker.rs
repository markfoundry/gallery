//! repo.json for a reader of format 2 (CLOUD_DELETE.md section 4): every case of vectors/lines2/markers.json, and a few spellings
//! that file does not hold.

mod common;

use common::{s, vectors};
use gcb_core::Error;
use gcb_core::json::{self, Value};
use gcb_core::repo::{self, MARKER_MAX, Marker};

fn file() -> Value {
    json::parse_bytes(&std::fs::read(vectors().join("lines2/markers.json")).expect("markers.json")).expect("strict JSON")
}

fn list<'a>(v: &'a Value, key: &str) -> &'a [Value] {
    match v.get(key) {
        Some(Value::Arr(a)) => a,
        _ => panic!("no list {key}"),
    }
}

/// A small count, or null.
fn small(v: &Value, key: &str) -> Option<i32> {
    match v.get(key) {
        Some(Value::Int(n)) => Some(i32::try_from(*n).expect("small")),
        Some(Value::Null) => None,
        other => panic!("{key} is a number or null, not {other:?}"),
    }
}

/// The verdict as markers.json writes it.
fn verdict(m: &gcb_core::Result<Marker>) -> String {
    match m {
        Ok(Marker::Accepted { version, raised_ms }) => format!("accepted {version} r={}", raised_ms.map_or("null".into(), |r| r.to_string())),
        Ok(Marker::Damaged { says }) => format!("damaged says={}", says.map_or("null".into(), |n| n.to_string())),
        Err(Error::Newer) => "newer".into(),
        Err(e) => format!("error {e}"),
    }
}

fn expected(c: &Value) -> String {
    match s(c, &["verdict"]) {
        "accepted" => {
            let r = match c.get("r") {
                Some(Value::Null) => "null",
                _ => s(c, &["r"]),
            };
            format!("accepted {} r={r}", small(c, "version").expect("a version"))
        }
        "damaged" => format!("damaged says={}", small(c, "says").map_or("null".into(), |n| n.to_string())),
        "newer" => "newer".into(),
        other => panic!("unknown verdict {other}"),
    }
}

#[test]
fn every_marker_case_has_its_verdict() {
    let f = file();
    let cases = list(&f, "cases");
    assert_eq!(cases.len(), 26, "a short file proves nothing");
    let failed: Vec<String> = cases
        .iter()
        .filter_map(|c| {
            let (want, got) = (expected(c), verdict(&repo::read_marker(s(c, &["text"]).as_bytes())));
            (want != got).then(|| format!("{}: expected [{want}], got [{got}]", s(c, &["name"])))
        })
        .collect();
    assert!(failed.is_empty(), "{} of {} marker cases failed:\n{}", failed.len(), cases.len(), failed.join("\n"));
}

#[test]
fn every_repair_writes_the_highest_version_seen() {
    let f = file();
    let repairs = list(&f, "repairs");
    assert_eq!(repairs.len(), 7, "a short file proves nothing");
    for r in repairs {
        let raises = matches!(r.get("raises"), Some(Value::Bool(true)));
        let want = small(r, "write").expect("a version");
        assert_eq!(repo::repair_version(small(r, "says"), small(r, "saved"), raises), want, "{}", s(r, &["name"]));
    }
}

#[test]
fn spellings_the_file_does_not_hold() {
    assert_eq!(MARKER_MAX, 2);
    let m = |t: &[u8]| verdict(&repo::read_marker(t));
    // Bytes that are not UTF-8 still say their version.
    assert_eq!(m(b"\xff{\"gcb\":3}"), "newer");
    assert_eq!(m(b"\xff{\"gcb\":2}"), "damaged says=2");
    for newer in ["{\"gcb\"=>3}", "{\"gcb\":03}", "{\"gcb\":\t\n7", "{\"gcb\":9223372036854775807}", "{\"gcb\":00000000000000000000003}"] {
        assert_eq!(m(newer.as_bytes()), "newer", "{newer}");
    }
    for (text, want) in [
        ("{\"gcb\":2,\"r\":-0}", "accepted 2 r=0"),
        ("{\"gcb\":2,\"r\":9223372036854775808}", "accepted 2 r=null"),
        ("{\"gcb\":2,\"r\":1.5}", "accepted 2 r=null"),
        ("{\"gcb\":1,\"r\":5}", "accepted 1 r=null"),
        (" {\"check\":\"x\", \"gcb\" : 2} ", "accepted 2 r=null"),
        ("{\"gcb\":-0}", "damaged says=null"),
        ("{\"gcb\":-9223372036854775809}", "damaged says=null"),
        ("{\"gcb\":02}", "damaged says=2"),
        ("{'gcb':1}", "damaged says=1"),
        ("{\"gcb\":\"\"}", "damaged says=null"),
    ] {
        assert_eq!(m(text.as_bytes()), want, "{text}");
    }
    assert!(repo::is_newer(b"{'gcb':3}") && !repo::is_newer(b"{\"gcb\":2}"));
    assert_eq!(repo::marker_version(b"nothing"), None);
}
