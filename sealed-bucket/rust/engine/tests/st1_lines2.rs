//! Every file of `vectors/lines2` (spec/CLOUD_DELETE.md section 15) through the readers the engine reads a bucket with, as
//! Kotlin's `Lines2VectorsTest` does: the line verdicts of section 3.2, the views of sections 3.3 to 3.5 with what a purge
//! may name, the marker of section 4 with its repairs, and `vectors/repo` by the format 2 rules. The cases of the writer and
//! of the purge (`writes.json`, `putback.json`, `purge.json`) are loaded and their lists are read into views; their rules
//! are not in this engine yet, so they are not judged here. A failure names its case.

mod common;

use common::s4::{format2_bad_lines, kotlin_master, kotlin_repo, vectors};
use gcb_core::json::{self, Value};
use gcb_core::repo::Marker;
use gcb_engine::backup::journal::read_index;
use gcb_engine::bucket::client::S3Client;
use gcb_engine::cancel::Cancel;
use gcb_engine::entry::{repo, CloudEntry};
use gcb_engine::index_view::{self, Deleted, IndexView, Segment2};
use gcb_engine::library::merge;
use gcb_engine::library::rows::Marks;
use gcb_engine::ports::NoLog;
use gcb_engine::testkit::ManualClock;
use std::collections::{BTreeSet, HashSet};
use std::sync::Arc;

const HEADER: &str = r#"{"seg":1,"seq":1,"replaces":[]}"#;

fn file(name: &str) -> Value {
    let path = vectors().join("lines2").join(name);
    json::parse_bytes(&std::fs::read(&path).unwrap_or_else(|_| panic!("no {}", path.display()))).expect("strict JSON")
}

fn list<'a>(v: &'a Value, key: &str) -> &'a [Value] {
    match v.get(key) {
        Some(Value::Arr(a)) => a,
        other => panic!("{key} is not a list: {other:?}"),
    }
}

fn cases(name: &str, key: &str) -> Vec<Value> {
    list(&file(name), key).to_vec()
}

fn s<'a>(v: &'a Value, key: &str) -> &'a str {
    match v.get(key) {
        Some(Value::Str(x)) => x,
        other => panic!("{key} is not a text: {other:?}"),
    }
}

/// A field that is a small JSON number or null.
fn small(v: &Value, key: &str) -> Option<i32> {
    match v.get(key) {
        Some(Value::Int(n)) => Some(i32::try_from(*n).unwrap()),
        Some(Value::Null) => None,
        other => panic!("{key} is not a number or null: {other:?}"),
    }
}

fn flag(v: &Value, key: &str) -> bool {
    matches!(v.get(key), Some(Value::Bool(true)))
}

fn texts(lines: &[Value]) -> Vec<&str> {
    lines.iter().map(|l| if let Value::Str(t) = l { t.as_str() } else { panic!("a line is a text") }).collect()
}

fn segment(lines: &[&str]) -> Option<Segment2> {
    index_view::parse_segment(lines.join("\n").as_bytes())
}

/// The segments of a case in the bucket's order: `null` (it did not open) and an unreadable one are `None`.
fn segments_of(all: &[Value]) -> Vec<Option<Segment2>> {
    all.iter()
        .map(|sg| match sg {
            Value::Null => None,
            Value::Arr(lines) => segment(&texts(lines)),
            // purge.json: `{modified, lines}`.
            o @ Value::Obj(_) => segment(&texts(list(o, "lines"))),
            _ => panic!("a segment is a list of lines, an object or null"),
        })
        .collect()
}

fn assert_none(failed: &[String], of: usize, what: &str) {
    assert!(failed.is_empty(), "{} differences in {of} {what} cases:\n{}", failed.len(), failed.join("\n"));
}

#[test]
fn every_line_case_gives_its_verdict() {
    let cases = cases("lines.json", "cases");
    assert_eq!(cases.len(), 81, "a short file proves nothing");
    let mut failed = Vec::new();
    for c in &cases {
        let want = match s(c, "verdict") {
            "tombstone" => format!("tombstone {} at={} pa={}", s(c, "id"), s(c, "at"), s(c, "pa")),
            "entry" => format!("entry {}", s(c, "id")),
            "damage" if flag(c, "tombstone") => "damaged tombstone".to_owned(),
            v => v.to_owned(),
        };
        let got = match segment(&[HEADER, s(c, "line")]) {
            None => "damage".to_owned(),
            Some(seg) if seg.tombstones.len() == 1 => format!("tombstone {} at={} pa={}", seg.tombstones[0].id, seg.tombstones[0].at_ms, seg.tombstones[0].purge_after_ms),
            Some(seg) if seg.entries.len() == 1 => format!("entry {}", seg.entries[0].id),
            Some(seg) if seg.newer == 1 => "newer".to_owned(),
            Some(seg) if seg.damaged_tombstones == 1 => "damaged tombstone".to_owned(),
            Some(seg) if seg.malformed == 1 => "damage".to_owned(),
            Some(_) => "nothing".to_owned(),
        };
        if want != got {
            failed.push(format!("{}: expected [{want}], got [{got}]", s(c, "name")));
        }
    }
    assert_none(&failed, cases.len(), "line");
}

fn entry_text(at: &str, name: &str, sha256: Option<&str>) -> String {
    format!("at={at} n={name} h256={}", sha256.unwrap_or("null"))
}

fn wanted_entry(e: &Value) -> String {
    let h = if e.get("h256") == Some(&Value::Null) { None } else { Some(s(e, "h256")) };
    entry_text(s(e, "at"), s(e, "n"), h)
}

fn shown_entry(e: &CloudEntry) -> String {
    entry_text(&e.at_ms.to_string(), &e.name, e.sha256.as_deref())
}

fn deleted_text(mut ds: Vec<&Deleted>) -> String {
    ds.sort_by(|a, b| a.tombstone.id.cmp(&b.tombstone.id));
    let one = |d: &&Deleted| format!("{} at={} pa={} entry={}", d.tombstone.id, d.tombstone.at_ms, d.tombstone.purge_after_ms, d.entry.as_ref().map_or("null".to_owned(), shown_entry));
    ds.iter().map(one).collect::<Vec<_>>().join(", ")
}

fn wanted_deleted(c: &Value, key: &str) -> String {
    let entry = |t: &Value| if t.get("entry") == Some(&Value::Null) { "null".to_owned() } else { wanted_entry(t.get("entry").unwrap()) };
    list(c, key).iter().map(|t| format!("{} at={} pa={} entry={}", s(t, "id"), s(t, "at"), s(t, "pa"), entry(t))).collect::<Vec<_>>().join(", ")
}

fn count(d: &Value, key: &str) -> i64 {
    match d.get(key) {
        Some(Value::Int(n)) => *n,
        other => panic!("{key} is not a count: {other:?}"),
    }
}

#[test]
fn every_merge_case_gives_its_view_at_its_clock() {
    let cases = cases("merge.json", "cases");
    assert_eq!(cases.len(), 50, "a short file proves nothing");
    let mut failed = Vec::new();
    for c in &cases {
        let now: i64 = s(c, "now").parse().unwrap();
        let v = IndexView::of(&segments_of(list(c, "segments")));
        let d = c.get("damage").unwrap();
        let mut live: Vec<&CloudEntry> = v.live.iter().collect();
        live.sort_by(|a, b| a.id.cmp(&b.id));
        let mut purgeable = v.purgeable(now);
        purgeable.sort_unstable();
        let mut pairs = vec![
            ("live", list(c, "live").iter().map(|e| format!("{} {}", s(e, "id"), wanted_entry(e))).collect::<Vec<_>>().join(", "), live.iter().map(|e| format!("{} {}", e.id, shown_entry(e))).collect::<Vec<_>>().join(", ")),
            ("held", wanted_deleted(c, "held"), deleted_text(v.held(now))),
            ("due", wanted_deleted(c, "due"), deleted_text(v.due(now))),
            (
                "damage",
                ["unreadable", "gaps", "badLines", "damagedTombstones", "newer"].iter().map(|k| format!("{k}={}", count(d, k))).collect::<Vec<_>>().join(" "),
                format!("unreadable={} gaps={} badLines={} damagedTombstones={} newer={}", v.unreadable, v.gaps, v.bad_lines, v.damaged_tombstones, v.newer),
            ),
            ("purgeable", texts(list(c, "purgeable")).join(", "), purgeable.join(", ")),
            ("raisesMarker", flag(c, "raisesMarker").to_string(), v.raises_marker.to_string()),
        ];
        if let Some(Value::Obj(h)) = c.get("holders") {
            let mut hashes: Vec<&String> = h.iter().map(|(k, _)| k).collect();
            hashes.sort();
            let want = hashes.iter().map(|hash| format!("{hash}: {}", texts(list(c.get("holders").unwrap(), hash)).join(" "))).collect::<Vec<_>>().join(", ");
            let got = hashes
                .iter()
                .map(|hash| {
                    let mut ids = v.holders(hash);
                    ids.sort_unstable();
                    format!("{hash}: {}", ids.join(" "))
                })
                .collect::<Vec<_>>()
                .join(", ");
            pairs.push(("holders", want, got));
        }
        for (field, want, got) in pairs {
            if want != got {
                failed.push(format!("{}: {field}: expected [{want}], got [{got}]", s(c, "name")));
            }
        }
    }
    assert_none(&failed, cases.len(), "merge");
}

/// The same cases through the library's own merge (`IndexMerge`), which folds the lines into rows without a view: the same
/// ids are deleted, none of them is a row, every live id is an entry of the rows, and the same damage is counted.
#[test]
fn every_merge_case_gives_the_library_the_same_live_and_deleted_ids() {
    let cases = cases("merge.json", "cases");
    let mut failed = Vec::new();
    for c in &cases {
        let plains: Vec<Option<Vec<u8>>> = list(c, "segments").iter().map(|sg| if let Value::Arr(l) = sg { Some(texts(l).join("\n").into_bytes()) } else { None }).collect();
        let names: Vec<String> = (0..plains.len()).map(|i| format!("{i:032x}")).collect();
        let plain = |name: &str| plains[usize::from_str_radix(name, 16).unwrap()].clone();
        let built = merge::build(&names, &plain, 0, &HashSet::new(), Marks::None, &|| true).unwrap();
        let ids = |key: &str| list(c, key).iter().map(|t| s(t, "id").to_owned()).collect::<BTreeSet<String>>();
        let gone: BTreeSet<String> = ids("held").union(&ids("due")).cloned().collect();
        let d = c.get("damage").unwrap();
        let st = built.stats;
        let pairs = [
            ("deleted", format!("{gone:?}"), format!("{:?}", built.deleted.keys().cloned().collect::<BTreeSet<String>>())),
            ("entries", ids("live").len().to_string(), built.rows.entry_count().to_string()),
            ("a deleted id that is a row", String::new(), gone.iter().filter(|id| built.rows.index_of(id) >= 0).cloned().collect::<Vec<_>>().join(" ")),
            (
                "damage",
                ["unreadable", "gaps", "badLines", "damagedTombstones", "newer"].iter().map(|k| count(d, k).to_string()).collect::<Vec<_>>().join(" "),
                format!("{} {} {} {} {}", st.unreadable, st.gaps, st.bad_lines, st.damaged_tombstones, st.newer),
            ),
        ];
        for (field, want, got) in pairs {
            if want != got {
                failed.push(format!("{}: {field}: expected [{want}], got [{got}]", s(c, "name")));
            }
        }
        for t in list(c, "held").iter().chain(list(c, "due")) {
            let w = &built.deleted[s(t, "id")];
            if (w.at_ms.to_string(), w.purge_after_ms.to_string()) != (s(t, "at").to_owned(), s(t, "pa").to_owned()) {
                failed.push(format!("{}: the winning tombstone of {}", s(c, "name"), s(t, "id")));
            }
        }
    }
    assert_none(&failed, cases.len(), "merge (library)");
}

fn marker_bytes(c: &Value) -> Vec<u8> {
    match c.get("hex") {
        Some(Value::Str(h)) => gcb_core::from_hex(h).unwrap(),
        _ => s(c, "text").as_bytes().to_vec(),
    }
}

#[test]
fn every_marker_case_gives_its_verdict() {
    let cases = cases("markers.json", "cases");
    assert_eq!(cases.len(), 26, "a short file proves nothing");
    let mut failed = Vec::new();
    for c in &cases {
        let num = |k: &str| match c.get(k) {
            Some(Value::Null) | None => "null".to_owned(),
            Some(Value::Int(n)) => n.to_string(),
            Some(Value::Str(t)) => t.clone(),
            other => panic!("{k}: {other:?}"),
        };
        let want = match s(c, "verdict") {
            "accepted" => format!("accepted {} r={}", num("version"), num("r")),
            "damaged" => format!("damaged says={}", num("says")),
            v => v.to_owned(),
        };
        let opt = |n: Option<i64>| n.map_or("null".to_owned(), |n| n.to_string());
        let got = match gcb_core::repo::read_marker(&marker_bytes(c)) {
            Ok(Marker::Accepted { version, raised_ms }) => format!("accepted {version} r={}", opt(raised_ms)),
            Ok(Marker::Damaged { says }) => format!("damaged says={}", opt(says.map(i64::from))),
            Err(_) => "newer".to_owned(),
        };
        if want != got {
            failed.push(format!("{}: expected [{want}], got [{got}]", s(c, "name")));
        }
    }
    assert_none(&failed, cases.len(), "marker");
}

/// The same cases through `entry::repo`, which is what a run, a setup and a reader call: the verdict they act on, and the
/// version a repair of each would write.
#[test]
fn every_marker_case_gives_its_verdict_through_the_reader_a_run_uses() {
    let cases = cases("markers.json", "cases");
    let mut failed = Vec::new();
    for c in &cases {
        let bytes = marker_bytes(c);
        let parsed = repo::parse_repo(&bytes);
        let got = if repo::is_newer(&bytes) {
            "newer".to_owned()
        } else if let Some(r) = parsed.filter(|r| r.accepted()) {
            format!("accepted {}", r.version)
        } else {
            format!("damaged repaired to {}", repo::repair_version(Some(&bytes), false, None))
        };
        let want = match s(c, "verdict") {
            "accepted" => format!("accepted {}", small(c, "version").unwrap()),
            "damaged" => format!("damaged repaired to {}", small(c, "says").unwrap_or(1)),
            v => v.to_owned(),
        };
        if want != got {
            failed.push(format!("{}: expected [{want}], got [{got}]", s(c, "name")));
        }
        // The library's reader refuses the same markers and no other.
        if gcb_engine::library::reader::marker_is_newer(&bytes) != (s(c, "verdict") == "newer") {
            failed.push(format!("{}: the library's reader", s(c, "name")));
        }
    }
    assert_none(&failed, cases.len(), "marker (engine)");
}

#[test]
fn every_repair_writes_the_highest_version_seen() {
    let cases = cases("markers.json", "repairs");
    assert_eq!(cases.len(), 7);
    for c in &cases {
        let write = small(c, "write").unwrap();
        assert_eq!(gcb_core::repo::repair_version(small(c, "says"), small(c, "saved"), flag(c, "raises")), write, "{}", s(c, "name"));
        // Through the engine: what the marker's text says, what this device saved, what the index holds.
        let marker = small(c, "says").map(|v| format!("{{\"gcb\":\"{v}\"}}").into_bytes());
        assert_eq!(repo::repair_version(marker.as_deref(), flag(c, "raises"), small(c, "saved")), write, "{} (engine)", s(c, "name"));
        // The marker a repair then writes says that version, and is one this reader accepts.
        let text = repo::repo_json_of(&[7; 16], write, None).unwrap();
        assert_eq!(gcb_core::repo::read_marker(&text), Ok(Marker::Accepted { version: write, raised_ms: None }), "{}", s(c, "name"));
    }
    assert_eq!(repo::repo_json_of(&[7; 16], 3, None), None, "never a version this build does not know");
    assert_eq!(repo::repo_json_of(&[7; 16], 0, None), None);
}

/// `repo-format2.json`: the Kotlin-made bucket of `vectors/repo`, read by the writer's index with the key its code opens.
#[test]
fn the_kotlin_bucket_reads_by_the_format_2_rules_through_the_writers_index() {
    let (bucket, expected) = kotlin_repo();
    let master = kotlin_master(&bucket, &expected);
    let client = S3Client::new(bucket.door(), "", Arc::new(ManualClock::new(bucket.now_ms())), Arc::new(NoLog), Cancel::new());
    let read = read_index(&client, &master).unwrap();
    let stats = expected.get("stats").unwrap();
    assert_eq!(read.bad_lines as i64, format2_bad_lines(), "the `v` 2 line with no kind is damage");
    assert_eq!(read.bad_lines as i64, count(stats, "badLines") + 1, "one more than version 1 counted");
    assert_eq!((read.unreadable as i64, read.gaps.len() as i64, i64::from(read.max_seq)), (count(stats, "unreadable"), count(stats, "gaps"), count(stats, "maxSeq")));
    assert_eq!((read.deleted.len(), read.newer, read.damaged_tombstones), (0, 0, 0), "a version 1 bucket holds no deletion");
    assert!(read.raises_marker, "that line's `v` is 2: a repair of this bucket's marker writes 2");
    let why = cases("repo-format2.json", "why");
    assert_eq!(why.len(), 1);
    assert_eq!(segment(&[HEADER, s(&why[0], "line")]).map(|sg| (sg.malformed, sg.damaged_tombstones, sg.newer, sg.raises_marker)), Some((1, 0, 0, true)));
}

/// The writer's and the purge's cases: every file is there with its cases, and every list in them reads into a view (their
/// `expect` is for the delete writer and the purge, which this engine does not have yet).
#[test]
fn the_writers_and_the_purges_files_are_whole_and_their_lists_read() {
    let writes = cases("writes.json", "cases");
    assert_eq!(writes.len(), 40);
    for c in &writes {
        let v = IndexView::of(&segments_of(list(c, "segments")));
        let x = v.of_id(s(c, "id"));
        // What the view says of the id agrees with itself: deleted only with a tombstone strictly later than every entry.
        assert_eq!(x.deleted(), v.deleted.iter().any(|d| d.tombstone.id == s(c, "id")), "{}", s(c, "name"));
        assert_eq!(x.entry.is_some() && !x.deleted(), v.live.iter().any(|e| e.id == s(c, "id")), "{}", s(c, "name"));
    }
    let purge = cases("purge.json", "cases");
    assert_eq!(purge.len(), 36);
    for c in &purge {
        let v = IndexView::of(&segments_of(list(c, "segments")));
        assert!(v.live.iter().all(|e| v.of_id(&e.id).entry.is_some()), "{}", s(c, "name"));
    }
    assert_eq!(cases("putback.json", "cases").len(), 15);
}
