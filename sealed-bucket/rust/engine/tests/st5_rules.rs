//! The rules of the writer of deletions (spec/CLOUD_DELETE.md section 3.7) held to the Kotlin-made vectors, as Kotlin's
//! `Lines2VectorsTest` holds `RemovalRules` to them: every case of `vectors/lines2/writes.json` (what a delete, an Erase
//! now, a put back and an upload write, or why nothing) and of `putback.json` (what a put back's look at its two objects
//! says), and the edges of the 64-bit range. A failure names its case.

mod common;

use common::s4::vectors;
use gcb_core::json::{self, Value};
use gcb_engine::index_view::{self, IdView, IndexView, Segment2, Tombstone};
use gcb_engine::removals::rules::{self, Check, SkipWhy, DAY_MS, PUT_BACK_MARGIN_MS};

fn cases(name: &str) -> Vec<Value> {
    let path = vectors().join("lines2").join(name);
    let file = json::parse_bytes(&std::fs::read(&path).unwrap_or_else(|_| panic!("no {}", path.display()))).expect("strict JSON");
    match file.get("cases") {
        Some(Value::Arr(a)) => a.clone(),
        other => panic!("cases is not a list: {other:?}"),
    }
}

fn s<'a>(v: &'a Value, key: &str) -> &'a str {
    match v.get(key) {
        Some(Value::Str(x)) => x,
        other => panic!("{key} is not a text: {other:?}"),
    }
}

fn long(v: &Value, key: &str) -> i64 {
    s(v, key).parse().unwrap_or_else(|_| panic!("{key} is not a number"))
}

fn tombstone_of(c: &Value, key: &str, id: &str) -> Option<Tombstone> {
    c.get(key).filter(|v| matches!(v, Value::Obj(_))).map(|t| Tombstone { id: id.to_owned(), at_ms: long(t, "at"), purge_after_ms: long(t, "pa") })
}

fn view_of(c: &Value) -> IndexView {
    let Some(Value::Arr(all)) = c.get("segments") else { panic!("segments is a list") };
    let segments: Vec<Option<Segment2>> = all
        .iter()
        .map(|sg| match sg {
            Value::Null => None,
            Value::Arr(lines) => index_view::parse_segment(lines.iter().map(|l| if let Value::Str(t) = l { t.as_str() } else { panic!("a line is a text") }).collect::<Vec<_>>().join("\n").as_bytes()),
            _ => panic!("a segment is a list of lines or null"),
        })
        .collect();
    IndexView::of(&segments)
}

fn said_tombstone(w: Result<Tombstone, SkipWhy>) -> String {
    match w {
        Ok(t) => format!("tombstone at={} pa={}", t.at_ms, t.purge_after_ms),
        Err(why) => format!("skip {}", why.name()),
    }
}

#[test]
fn every_write_case_writes_what_the_rules_say() {
    let cases = cases("writes.json");
    assert_eq!(cases.len(), 40, "a short file proves nothing");
    let (mut failed, mut actions) = (Vec::new(), std::collections::BTreeMap::<String, usize>::new());
    for c in &cases {
        let (id, clock) = (s(c, "id"), long(c, "bucket"));
        let x = view_of(c).of_id(id);
        let kept = matches!(c.get("kept"), Some(Value::Bool(true)));
        let action = s(c, "action");
        *actions.entry(action.to_owned()).or_default() += 1;
        let got = match action {
            "delete" => {
                let Some(Value::Int(hold)) = c.get("hold") else { panic!("hold is a number") };
                said_tombstone(rules::delete(&x, id, clock, u32::try_from(*hold).unwrap(), tombstone_of(c, "wrote", id).as_ref()))
            }
            "eraseNow" => said_tombstone(rules::erase_now(&x, id, clock, tombstone_of(c, "seen", id).as_ref(), kept)),
            "putBack" => match rules::put_back(&x, clock, tombstone_of(c, "seen", id).as_ref(), kept, 0) {
                Ok(e) => format!("entry at={} n={} h256={} rb={}", e.at_ms, e.name, e.sha256.as_deref().unwrap_or("null"), e.rebuilt),
                Err(why) => format!("skip {}", why.name()),
            },
            "upload" => rules::upload_at(&x, long(c, "phone"), Some(clock)).map_or("skip atMax".to_owned(), |at| format!("entry at={at}")),
            other => format!("unknown {other}"),
        };
        let e = c.get("expect").unwrap();
        let want = match (e.get("skip"), e.get("write")) {
            (Some(Value::Str(why)), _) => format!("skip {why}"),
            (_, Some(w)) if s(w, "kind") == "tombstone" => format!("tombstone at={} pa={}", s(w, "at"), s(w, "pa")),
            (_, Some(w)) if w.get("n").is_some() => {
                let hash = match w.get("h256") {
                    Some(Value::Str(h)) => h.as_str(),
                    _ => "null",
                };
                format!("entry at={} n={} h256={hash} rb={}", s(w, "at"), s(w, "n"), matches!(w.get("rb"), Some(Value::Bool(true))))
            }
            (_, Some(w)) => format!("entry at={}", s(w, "at")),
            _ => panic!("a case expects a write or a skip"),
        };
        if want != got {
            failed.push(format!("{}: expected [{want}], got [{got}]", s(c, "name")));
        }
    }
    assert!(failed.is_empty(), "{} of {} write cases differ:\n{}", failed.len(), cases.len(), failed.join("\n"));
    assert!(["delete", "eraseNow", "putBack", "upload"].iter().all(|a| actions.get(*a).is_some_and(|n| *n >= 3)), "every action has its cases: {actions:?}");
}

#[test]
fn every_put_back_check_says_what_to_do() {
    let cases = cases("putback.json");
    assert_eq!(cases.len(), 15);
    let mut failed = Vec::new();
    for c in &cases {
        let status = |k: &str| s(c, k).parse::<u16>().unwrap_or(0);
        let got = rules::check(s(c, "when") == "before", status("o"), status("t"), matches!(c.get("left"), Some(Value::Bool(true)))).name();
        let want = s(c.get("expect").unwrap(), "check");
        if want != got {
            failed.push(format!("{}: expected [{want}], got [{got}]", s(c, "name")));
        }
    }
    assert!(failed.is_empty(), "{}", failed.join("\n"));
}

fn id() -> String {
    "ab".repeat(32)
}

fn deleted_under(t: &Tombstone, entry_at: i64) -> IdView {
    let line = format!("{{\"v\":1,\"id\":\"{}\",\"n\":\"a.jpg\",\"s\":10,\"at\":{entry_at}}}", t.id);
    let del = format!("{{\"v\":2,\"k\":\"del\",\"id\":\"{}\",\"at\":{},\"pa\":{}}}", t.id, t.at_ms, t.purge_after_ms);
    let seg = index_view::parse_segment(format!("{{\"seg\":1,\"seq\":1,\"replaces\":[]}}\n{line}\n{del}").as_bytes()).unwrap();
    IndexView::of(&[Some(seg)]).of_id(&t.id)
}

#[test]
fn a_hold_is_whole_days_from_the_tombstones_own_time_and_stops_at_the_end_of_the_range() {
    let none = IdView::default();
    for (hold, days) in [(0, 0), (7, 7), (30, 30), (90, 90)] {
        let t = rules::delete(&none, &id(), 1_000, hold, None).unwrap();
        assert_eq!((t.at_ms, t.purge_after_ms - t.at_ms), (1_000, days * DAY_MS), "{hold}");
    }
    // A clock near the end of the range: the purge time stops at the largest time, it never wraps to a time long past.
    let late = rules::delete(&none, &id(), i64::MAX - 5, 90, None).unwrap();
    assert_eq!((late.at_ms, late.purge_after_ms), (i64::MAX - 5, i64::MAX));
    // A tombstone stops two below the end, so a put back after it still fits; an entry one below.
    assert_eq!(rules::delete(&none, &id(), i64::MAX - 2, 0, None).unwrap().at_ms, i64::MAX - 2);
    assert_eq!(rules::delete(&none, &id(), i64::MAX - 1, 0, None), Err(SkipWhy::AtMax));
    assert_eq!(rules::delete(&none, &id(), i64::MAX, 0, None), Err(SkipWhy::AtMax));
    let t = Tombstone { id: id(), at_ms: i64::MAX - 2, purge_after_ms: i64::MAX };
    let x = deleted_under(&t, 5);
    assert!(x.deleted());
    assert_eq!(rules::put_back(&x, 9, Some(&t), false, 0).unwrap().at_ms, i64::MAX - 1);
    assert_eq!(rules::erase_now(&x, &id(), 9, Some(&t), false), Err(SkipWhy::AtMax));
    assert_eq!(rules::upload_at(&x, 9, Some(9)), Some(i64::MAX - 1));
    assert_eq!(rules::upload_at(&x, 9, None), None, "no bucket time, no entry over a tombstone");
    assert_eq!(rules::upload_at(&none, 9, None), Some(9), "the phone's own time when no tombstone names the id");
}

#[test]
fn a_put_back_is_in_time_while_held_and_for_a_day_less_the_margin_after() {
    let t = Tombstone { id: id(), at_ms: 1_000, purge_after_ms: 10 * DAY_MS };
    let x = deleted_under(&t, 5);
    let at = |clock: i64, margin: i64, kept: bool| rules::put_back(&x, clock, Some(&t), kept, margin).map(|e| e.at_ms);
    assert_eq!(at(9 * DAY_MS, PUT_BACK_MARGIN_MS, false), Ok(9 * DAY_MS), "held");
    assert_eq!(at(10 * DAY_MS, PUT_BACK_MARGIN_MS, false), Ok(10 * DAY_MS), "due this moment");
    assert_eq!(at(11 * DAY_MS - PUT_BACK_MARGIN_MS - 1, PUT_BACK_MARGIN_MS, false), Ok(11 * DAY_MS - PUT_BACK_MARGIN_MS - 1));
    assert_eq!(at(11 * DAY_MS - PUT_BACK_MARGIN_MS, PUT_BACK_MARGIN_MS, false), Err(SkipWhy::NotHeld), "the last hour of the day the purge waits");
    assert_eq!(at(11 * DAY_MS - 1, 0, false), Ok(11 * DAY_MS - 1), "the rule itself, without a writer's margin");
    assert_eq!(at(11 * DAY_MS, 0, false), Err(SkipWhy::NotHeld));
    assert_eq!(at(400 * DAY_MS, PUT_BACK_MARGIN_MS, true), Ok(400 * DAY_MS), "kept by this phone's purge: however late");
    assert!(rules::in_time(&t, i64::MIN, 0) && !rules::in_time(&t, i64::MAX, 0), "no clock overflows it");
    // Over another tombstone than the one seen, nothing: kept or not.
    let other = Tombstone { purge_after_ms: t.purge_after_ms + 1, ..t.clone() };
    assert_eq!(rules::put_back(&x, 9, Some(&other), true, 0).map(|e| e.at_ms), Err(SkipWhy::Changed));
    assert_eq!(rules::put_back(&x, 9, None, true, 0).map(|e| e.at_ms), Err(SkipWhy::Changed));
    assert_eq!(rules::erase_now(&x, &id(), 9, None, true), Err(SkipWhy::Changed));
}

#[test]
fn only_a_known_answer_for_the_original_decides_and_a_hide_is_never_said_before_the_entry() {
    for o in [0, 100, 201, 204, 301, 403, 500, 503] {
        for before in [true, false] {
            for left in [true, false] {
                assert_eq!(rules::check(before, o, 404, left), Check::Retry, "{o}");
            }
        }
    }
    for t in [0, 200, 404, 500] {
        assert_eq!(rules::check(true, 404, t, false), Check::Erased);
        assert_eq!(rules::check(false, 404, t, false), Check::Hide);
        assert_eq!(rules::check(true, 404, t, true), Check::CopyBack);
        assert_eq!(rules::check(false, 404, t, true), Check::CopyBack);
    }
    assert_eq!((rules::check(true, 200, 200, false), rules::check(false, 200, 200, false)), (Check::Go, Check::Done));
    assert_eq!((rules::check(true, 200, 404, false), rules::check(false, 200, 404, true)), (Check::EmptyThumb, Check::EmptyThumb));
    assert_eq!(rules::check(false, 200, 500, false), Check::Retry);
}

#[test]
fn an_id_is_64_lower_case_hex_characters_and_nothing_else() {
    assert!(rules::is_id(&id()) && rules::is_id(&"0".repeat(64)) && rules::is_id(&"f".repeat(64)));
    for bad in [String::new(), "ab".repeat(31), "ab".repeat(33), "AB".repeat(32), "ag".repeat(32), format!("../{}", "a".repeat(61)), format!("{}/", "a".repeat(63)), "\u{e9}".repeat(32), "repo.json".to_owned()] {
        assert!(!rules::is_id(&bad), "{bad}");
    }
}
