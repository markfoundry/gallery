//! Every case of vectors/lines2 (CLOUD_DELETE.md sections 3.2 to 3.5) through the real readers. A failure names its case.

mod common;

use common::{int, s, vectors};
use gcb_core::index::{self, Entry, Line, Line2, Segment2};
use gcb_core::json::{self, Value};
use gcb_core::view::{self, Deleted, View};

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
        Line2::Damaged { tombstone: false, .. } => vec!["damage".into()],
        Line2::Damaged { tombstone: true, .. } => vec!["damage".into(), "tombstone".into()],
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
    let mut out: Vec<String> = std::iter::once(verdict).chain(fields.iter().map(|f| s(c, &[f]))).map(String::from).collect();
    match c.get("tombstone") {
        None => {}
        Some(Value::Bool(true)) if verdict == "damage" => out.push("tombstone".into()),
        Some(other) => panic!("tombstone is true on a damage case or absent, not {other:?}"),
    }
    out
}

#[test]
fn every_line_case_has_its_verdict() {
    let cases = cases("lines.json");
    assert_eq!(cases.len(), 81, "a short file proves nothing");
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
    // A `v` 2 line with no kind: skipped by version 1, damage by format 2 (not a damaged tombstone), and it raises the marker.
    assert_eq!((index::parse_line("{\"v\":2,\"id\":5}"), index::parse_line2("{\"v\":2,\"id\":5}")), (Line::Newer, Line2::Damaged { tombstone: false, v2: true }));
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

/// An entry shown as the vectors write it: `{at, n, h256}`, the hash null when there is none.
fn entry_text(at: &str, n: &str, h256: Option<&str>) -> String {
    format!("at={at} n={n:?} h256={}", h256.unwrap_or("null"))
}

/// A view as the vectors write it, field by field, integers as decimal text.
fn shown(v: &View, c: &Value) -> Vec<(&'static str, String)> {
    let live = v.live.iter().map(|e| format!("{} {}", e.id, entry_text(&e.at_ms.to_string(), &e.name, e.sha256.as_deref())));
    let deleted = |ds: &[Deleted]| {
        let entry = |e: &Option<Entry>| e.as_ref().map_or("null".into(), |e| entry_text(&e.at_ms.to_string(), &e.name, e.sha256.as_deref()));
        let one = |d: &Deleted| format!("{} at={} pa={} entry={}", d.tombstone.id, d.tombstone.at_ms, d.tombstone.purge_after_ms, entry(&d.entry));
        ds.iter().map(one).collect::<Vec<_>>().join(", ")
    };
    let d = v.damage;
    let mut out = vec![
        ("live", live.collect::<Vec<_>>().join(", ")),
        ("held", deleted(&v.held)),
        ("due", deleted(&v.due)),
        ("damage", format!("unreadable={} gaps={} badLines={} damagedTombstones={} newer={}", d.unreadable, d.gaps, d.bad_lines, d.damaged_tombstones, d.newer)),
        ("purgeable", v.purgeable().join(", ")),
        ("raisesMarker", v.raises_marker.to_string()),
    ];
    if let Some(Value::Obj(h)) = c.get("holders") {
        out.push(("holders", h.iter().map(|(hash, _)| format!("{hash}: {}", v.holders(hash).join(" "))).collect::<Vec<_>>().join(", ")));
    }
    out
}

fn expected_entry(e: &Value) -> String {
    let h256 = match e.get("h256") {
        Some(Value::Null) => None,
        _ => Some(s(e, &["h256"])),
    };
    entry_text(s(e, &["at"]), s(e, &["n"]), h256)
}

fn expected_view(c: &Value) -> Vec<(&'static str, String)> {
    let live = list(c, "live").iter().map(|e| format!("{} {}", s(e, &["id"]), expected_entry(e)));
    let deleted = |key| {
        let entry = |t: &Value| match t.get("entry") {
            Some(Value::Null) => "null".to_string(),
            Some(e) => expected_entry(e),
            None => panic!("a held or due item has an entry or null"),
        };
        list(c, key).iter().map(|t| format!("{} at={} pa={} entry={}", s(t, &["id"]), s(t, &["at"]), s(t, &["pa"]), entry(t))).collect::<Vec<_>>().join(", ")
    };
    let damage = |k| int(c, &["damage", k]);
    let raises = match c.get("raisesMarker") {
        Some(Value::Bool(b)) => b.to_string(),
        _ => panic!("raisesMarker is a boolean"),
    };
    let mut out = vec![
        ("live", live.collect::<Vec<_>>().join(", ")),
        ("held", deleted("held")),
        ("due", deleted("due")),
        (
            "damage",
            format!(
                "unreadable={} gaps={} badLines={} damagedTombstones={} newer={}",
                damage("unreadable"),
                damage("gaps"),
                damage("badLines"),
                damage("damagedTombstones"),
                damage("newer")
            ),
        ),
        ("purgeable", ids(list(c, "purgeable")).join(", ")),
        ("raisesMarker", raises),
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
    assert_eq!(cases.len(), 50, "a short file proves nothing");
    let mut failed = Vec::new();
    for c in &cases {
        let now: i64 = s(c, &["now"]).parse().expect("now is a decimal string");
        let (want, got) = (expected_view(c), shown(&view::view(&segments_of(c), now), c));
        assert_eq!(want.len(), got.len());
        for ((field, want), (_, have)) in want.iter().zip(&got) {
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
    // Due for a whole day, so only damage keeps an id from `purgeable`.
    let now = 300 + view::DAY_MS;
    let v = view::view(&[seg("{\"seg\":1,\"seq\":1}", &entry), seg("{\"seg\":1,\"seq\":2,\"replaces\":[2]}", &tomb)], now);
    assert_eq!((v.live.len(), v.purgeable(), v.damage), (0, vec![id.as_str()], view::Damage::default()), "its own number: still read");
    let v = view::view(&[seg("{\"seg\":1,\"seq\":1}", &entry), seg("{\"seg\":1,\"seq\":3,\"replaces\":[5]}", &tomb)], now);
    assert_eq!((v.damage.gaps, v.due.len(), v.purgeable().len()), (1, 1, 0), "2 is a gap; 5 is past the highest and says nothing");
}
