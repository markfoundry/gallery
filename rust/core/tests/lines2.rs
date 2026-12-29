//! Every case of vectors/lines2 (CLOUD_DELETE.md sections 3.2 to 3.5) through the real readers. A failure names its case.

mod common;

use common::{s, vectors};
use gcb_core::index::{self, Line, Line2};
use gcb_core::json::{self, Value};

fn cases(file: &str) -> Vec<Value> {
    let path = vectors().join("lines2").join(file);
    let v = json::parse_bytes(&std::fs::read(&path).unwrap_or_else(|_| panic!("no {}", path.display()))).expect("strict JSON");
    match v.get("cases") {
        Some(Value::Arr(a)) => a.clone(),
        _ => panic!("{file} has no cases"),
    }
}

/// The verdict of a line as the vectors write it: the kind, then the id, `at` and `pa` that kind carries.
fn line_verdict(l: &Line2) -> Vec<String> {
    match l {
        Line2::Tombstone(t) => vec!["tombstone".into(), t.id.clone(), t.at_ms.to_string(), t.purge_after_ms.to_string()],
        Line2::Entry(e) => vec!["entry".into(), e.id.clone()],
        Line2::Newer => vec!["newer".into()],
        Line2::Damaged => vec!["damage".into()],
    }
}

fn expected_verdict(c: &Value) -> Vec<String> {
    let verdict = s(c, &["verdict"]);
    let fields: &[&str] = match verdict {
        "tombstone" => &["id", "at", "pa"],
        "entry" => &["id"],
        "newer" | "damage" => &[],
        other => panic!("unknown verdict {other}"),
    };
    std::iter::once(verdict).chain(fields.iter().map(|f| s(c, &[f]))).map(String::from).collect()
}

#[test]
fn every_line_case_has_its_verdict() {
    let cases = cases("lines.json");
    assert_eq!(cases.len(), 73, "a short file proves nothing");
    let mut failed = Vec::new();
    for c in &cases {
        let (want, got) = (expected_verdict(c), line_verdict(&index::parse_line2(s(c, &["line"]))));
        if want != got {
            failed.push(format!("{}: expected {want:?}, got {got:?}", s(c, &["name"])));
        }
    }
    assert!(failed.is_empty(), "{} of {} line cases failed:\n{}", failed.len(), cases.len(), failed.join("\n"));
}

/// Section 4: a version 1 reader skips every tombstone (not damage), so it would keep showing the entry; that is why the
/// marker is raised. Its entries read the same.
#[test]
fn the_version_1_reader_is_unchanged_and_skips_every_tombstone() {
    for c in &cases("lines.json") {
        let (name, line) = (s(c, &["name"]), s(c, &["line"]));
        match (s(c, &["verdict"]), index::parse_line(line)) {
            ("tombstone", v1) => assert_eq!(v1, Line::Newer, "{name}"),
            ("entry", Line::Entry(e)) => assert_eq!(e.id, s(c, &["id"]), "{name}"),
            ("entry", v1) => panic!("{name}: version 1 read {v1:?}"),
            _ => {}
        }
    }
    // A `v` 2 line with no kind: skipped by version 1, damage by format 2.
    assert_eq!((index::parse_line("{\"v\":2,\"id\":5}"), index::parse_line2("{\"v\":2,\"id\":5}")), (Line::Newer, Line2::Damaged));
    assert_eq!((index::parse_line("{\"v\":3,\"id\":5}"), index::parse_line2("{\"v\":3,\"id\":5}")), (Line::Newer, Line2::Newer));
}
