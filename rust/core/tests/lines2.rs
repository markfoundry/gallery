//! Every case of vectors/lines2 (CLOUD_DELETE.md sections 3.2 to 3.5) through the real readers. A failure names its case.

mod common;

use common::{int, s, vectors};
use gcb_core::index::{self, Line, Line2, Segment2};
use gcb_core::json::{self, Value};
use gcb_core::view::{self, View};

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

fn list<'a>(v: &'a Value, key: &str) -> &'a [Value] {
    match v.get(key) {
        Some(Value::Arr(a)) => a,
        _ => panic!("no list {key}"),
    }
}

/// Each segment's lines joined with one `\n`, read by format 2; `null` (it did not open) and an unreadable one are `None`.
fn segments_of(c: &Value) -> Vec<Option<Segment2>> {
    let text = |lines: &[Value]| lines.iter().map(|l| if let Value::Str(t) = l { t.as_str() } else { panic!("a line is a string") }).collect::<Vec<_>>().join("\n");
    list(c, "segments")
        .iter()
        .map(|sg| match sg {
            Value::Null => None,
            Value::Arr(lines) => index::parse_segment2(text(lines).as_bytes()).ok(),
            _ => panic!("a segment is a list of lines or null"),
        })
        .collect()
}

/// A view as the vectors write it, field by field, integers as decimal text.
fn shown(v: &View, c: &Value) -> Vec<(&'static str, String)> {
    let live = v.live.iter().map(|e| format!("{} at={} n={:?} h256={}", e.id, e.at_ms, e.name, e.sha256.as_deref().unwrap_or("null")));
    let tomb = |ts: &[index::Tombstone]| ts.iter().map(|t| format!("{} at={} pa={}", t.id, t.at_ms, t.purge_after_ms)).collect::<Vec<_>>().join(", ");
    let d = v.damage;
    let mut out = vec![
        ("live", live.collect::<Vec<_>>().join(", ")),
        ("held", tomb(&v.held)),
        ("due", tomb(&v.due)),
        ("damage", format!("unreadable={} gaps={} badLines={}", d.unreadable, d.gaps, d.bad_lines)),
        ("purgeable", v.purgeable().join(", ")),
    ];
    if let Some(Value::Obj(h)) = c.get("holders") {
        out.push(("holders", h.iter().map(|(hash, _)| format!("{hash}: {}", v.holders(hash).join(" "))).collect::<Vec<_>>().join(", ")));
    }
    out
}

fn expected_view(c: &Value) -> Vec<(&'static str, String)> {
    let live = list(c, "live").iter().map(|e| {
        let h256 = match e.get("h256") {
            Some(Value::Null) => "null",
            _ => s(e, &["h256"]),
        };
        format!("{} at={} n={:?} h256={h256}", s(e, &["id"]), s(e, &["at"]), s(e, &["n"]))
    });
    let tomb = |key| list(c, key).iter().map(|t| format!("{} at={} pa={}", s(t, &["id"]), s(t, &["at"]), s(t, &["pa"]))).collect::<Vec<_>>().join(", ");
    let damage = |k| int(c, &["damage", k]);
    let mut out = vec![
        ("live", live.collect::<Vec<_>>().join(", ")),
        ("held", tomb("held")),
        ("due", tomb("due")),
        ("damage", format!("unreadable={} gaps={} badLines={}", damage("unreadable"), damage("gaps"), damage("badLines"))),
        ("purgeable", ids(list(c, "purgeable")).join(", ")),
    ];
    if let Some(Value::Obj(h)) = c.get("holders") {
        let holders = h.iter().map(|(hash, xs)| match xs {
            Value::Arr(a) => format!("{hash}: {}", ids(a).join(" ")),
            _ => panic!("holders are lists of ids"),
        });
        out.push(("holders", holders.collect::<Vec<_>>().join(", ")));
    }
    out
}

fn ids(xs: &[Value]) -> Vec<&str> {
    xs.iter().map(|x| if let Value::Str(t) = x { t.as_str() } else { panic!("an id is a string") }).collect()
}

#[test]
fn every_merge_case_gives_its_view_at_its_clock() {
    let cases = cases("merge.json");
    assert_eq!(cases.len(), 41, "a short file proves nothing");
    let mut failed = Vec::new();
    for c in &cases {
        let now: i64 = s(c, &["now"]).parse().expect("now is a decimal string");
        let got = shown(&view::view(&segments_of(c), now), c);
        for ((field, want), (_, have)) in expected_view(c).iter().zip(&got) {
            if want != have {
                failed.push(format!("{}: {field}: expected [{want}], got [{have}]", s(c, &["name"])));
            }
        }
    }
    assert!(failed.is_empty(), "{} differences in {} merge cases:\n{}", failed.len(), cases.len(), failed.join("\n"));
}

/// Two version 1 rules the view keeps that no case of merge.json holds (CLOUD_BACKUP.md section 5).
#[test]
fn a_segment_never_replaces_itself_and_a_replaced_number_past_the_highest_is_no_gap() {
    let id = "a".repeat(64);
    let seg = |head: &str, line: &str| index::parse_segment2(format!("{head}\n{line}").as_bytes()).ok();
    let tomb = format!("{{\"v\":2,\"k\":\"del\",\"id\":\"{id}\",\"at\":200,\"pa\":300}}");
    let entry = format!("{{\"id\":\"{id}\",\"n\":\"a.jpg\",\"s\":10,\"at\":100}}");
    let v = view::view(&[seg("{\"seg\":1,\"seq\":1}", &entry), seg("{\"seg\":1,\"seq\":2,\"replaces\":[2]}", &tomb)], 1000);
    assert_eq!((v.live.len(), v.due.len(), v.damage), (0, 1, view::Damage::default()), "its own number: still read");
    let v = view::view(&[seg("{\"seg\":1,\"seq\":1}", &entry), seg("{\"seg\":1,\"seq\":3,\"replaces\":[5]}", &tomb)], 1000);
    assert_eq!((v.damage.gaps, v.purgeable().len()), (1, 0), "2 is a gap; 5 is past the highest and says nothing");
}
