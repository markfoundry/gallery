//! Row 10 of docs/RUST_WIRING.md section 11: the purge (spec/CLOUD_DELETE.md section 6), the only code that takes anything
//! out of a bucket. Every case of `vectors/lines2/purge.json` as Kotlin's `Lines2VectorsTest` runs it, the purge cases of
//! `RemovalsTest` against `MemBucket` in each of the three ways a provider keeps versions, and the doubts that must keep an
//! object: a time that cannot be read, a listing that is not whole, a request that fails, a key that may not erase.
//! The tombstones and the marker are put into the bucket as another device's writer leaves them (the writer is row 9), and
//! `World` keeps the two records the writer keeps between runs (the ids gone, "this key cannot erase").

mod common;

use common::s3::{BUCKET, Cloud, HOST, code_of, master_of};
use common::s4::vectors;
use gcb_core::format::KIND_INDEX;
use gcb_core::json::{self, Value};
use gcb_core::repo::{Marker, read_marker};
use gcb_engine::backup::journal::{read_index, read_index_whole, segment_id_hex, tombstone_line};
use gcb_engine::bucket::client::S3Client;
use gcb_engine::bucket::erase::{ErasableKind, ObjectVersion, erasable_name};
use gcb_engine::cancel::Cancel;
use gcb_engine::entry::{self, repo};
use gcb_engine::error::CloudError;
use gcb_engine::index_view::{self, IndexView, Segment2, SegmentAt, Tombstone};
use gcb_engine::ports::{Call, Clock, Door, Method, NetError, Response};
use gcb_engine::purge;
use gcb_engine::purge::run::{BucketPurge, Erased, PurgeBucket, PurgeFailed, run};
use gcb_engine::purge::types::{PurgeAsk, PurgePause, PurgeResult};
use gcb_engine::testkit::{Fault, MemBucket, MemDoor, Seen};
use std::collections::{BTreeMap, HashMap, HashSet};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::Arc;

/// Kotlin `Removals.PER_ID_AT_MOST`: past this many ids the writer asks for the versions to be listed whole.
const PER_ID_AT_MOST: usize = 50;

const MINUTE: i64 = 60_000;
const HOUR: i64 = 60 * MINUTE;
const DAY: i64 = 24 * HOUR;

// ------------------------------------------------------------------------------------------------ the vectors

fn text<'a>(v: &'a Value, key: &str) -> &'a str {
    match v.get(key) {
        Some(Value::Str(x)) => x,
        other => panic!("{key} is not a text: {other:?}"),
    }
}

fn items<'a>(v: &'a Value, key: &str) -> &'a [Value] {
    match v.get(key) {
        Some(Value::Arr(a)) => a,
        other => panic!("{key} is not a list: {other:?}"),
    }
}

fn number(v: &Value, key: &str) -> i64 {
    text(v, key).parse().unwrap()
}

/// The versions a case lists under `name` in its field `field`; `None` when the case has no such field or no such name.
fn versions_in(case: &Value, field: &str, name: &str) -> Option<Vec<ObjectVersion>> {
    let Some(Value::Arr(list)) = case.get(field)?.get(name) else {
        return None;
    };
    let one = |v: &Value| ObjectVersion {
        id: match v.get("id") {
            Some(Value::Str(id)) => Some(id.clone()),
            _ => None,
        },
        modified_ms: number(v, "modified"),
        marker: v.get("marker") == Some(&Value::Bool(true)),
        latest: false,
    };
    Some(list.iter().map(one).collect())
}

/// What a listing would say, from a case (Kotlin `ListedBucket`): the first listing, then the look just before the erase
/// (`recheck`), then the one after it (`relist`).
struct ListedBucket<'a> {
    case: &'a Value,
    erased: Vec<String>,
    asked: HashMap<String, usize>,
    refuses: bool,
}

fn name_of(kind: ErasableKind, id: &str) -> String {
    erasable_name(kind, id).expect("the purge names an id only")
}

impl PurgeBucket for ListedBucket<'_> {
    fn listed(&mut self, kind: ErasableKind, id: &str) -> Result<Vec<ObjectVersion>, CloudError> {
        Ok(versions_in(self.case, "versions", &name_of(kind, id)).unwrap_or_default())
    }

    fn now(&mut self, kind: ErasableKind, id: &str) -> Result<Vec<ObjectVersion>, CloudError> {
        let name = name_of(kind, id);
        let n = self.asked.entry(name.clone()).or_insert(0);
        *n += 1;
        if *n == 1 {
            return match versions_in(self.case, "recheck", &name) {
                Some(v) => Ok(v),
                None => self.listed(kind, id),
            };
        }
        Ok(versions_in(self.case, "relist", &name).unwrap_or_default())
    }

    fn erase(&mut self, kind: ErasableKind, id: &str, version: Option<&str>) -> Result<Erased, CloudError> {
        if self.refuses && version.is_some() {
            return self.hide(kind, id);
        }
        self.erased.push(format!("{} {}", name_of(kind, id), version.unwrap_or("null-name")));
        Ok(Erased::Gone)
    }

    fn hide(&mut self, kind: ErasableKind, id: &str) -> Result<Erased, CloudError> {
        assert!(self.refuses, "this case hides nothing");
        self.erased.push(format!("{} hide", name_of(kind, id)));
        Ok(Erased::Hidden)
    }
}

/// A segment with the time the listing gave for it; with none, the earliest there is (as the index read gives it).
fn at_of(segment: &Segment2, modified_ms: Option<i64>) -> SegmentAt {
    SegmentAt { segment: segment.clone(), modified_ms: modified_ms.unwrap_or(i64::MIN) }
}

/// A segment that holds only these tombstones.
fn holding(seq: u32, replaces: &[u32], tombstones: &[Tombstone], modified_ms: i64) -> SegmentAt {
    let segment = Segment2 { seq, replaces: replaces.to_vec(), entries: Vec::new(), tombstones: tombstones.to_vec(), malformed: 0, damaged_tombstones: 0, newer: 0, raises_marker: true };
    SegmentAt { segment, modified_ms }
}

fn never() -> bool {
    false
}

fn parsed(lines: &[Value]) -> Option<Segment2> {
    let lines: Vec<&str> = lines.iter().map(|l| if let Value::Str(t) = l { t.as_str() } else { panic!("a line is a text") }).collect();
    index_view::parse_segment(lines.join("\n").as_bytes())
}

#[test]
fn every_purge_case_erases_exactly_what_the_rules_say() {
    let path = vectors().join("lines2").join("purge.json");
    let file = json::parse_bytes(&std::fs::read(&path).unwrap()).expect("strict JSON");
    let cases = items(&file, "cases");
    assert_eq!(cases.len(), 36, "a short file proves nothing");
    assert_eq!(cases.iter().filter(|c| c.get("refuses").is_some()).count(), 3, "the cases of a key that cannot erase");
    let mut failed = Vec::new();
    for c in cases {
        let clock = number(c, "phone").min(number(c, "bucket"));
        let raw = items(c, "segments");
        let segments: Vec<Option<Segment2>> = raw.iter().map(|s| parsed(items(s, "lines"))).collect();
        let at: Vec<SegmentAt> = raw.iter().zip(&segments).filter_map(|(s, p)| p.as_ref().map(|p| at_of(p, Some(number(s, "modified"))))).collect();
        let view = IndexView::of(&segments);
        let mut bucket = ListedBucket { case: c, erased: Vec::new(), asked: HashMap::new(), refuses: c.get("refuses").is_some() };
        let known = matches!(c.get("refuses"), Some(Value::Str(r)) if r == "known");
        let ask = PurgeAsk { clock_ms: Some(clock), marker: read_marker(text(c, "marker").as_bytes()).ok(), view: &view, segments: &at, already: &HashSet::new(), cannot_erase: known, stop: &never, preload: false };
        let r = run(&ask, &mut bucket).expect("a listing from a case never fails");
        let e = c.get("expect").unwrap();
        let texts = |k: &str| items(e, k).iter().map(|v| if let Value::Str(t) = v { t.clone() } else { panic!("{k}") }).collect::<Vec<_>>();
        let sent = |v: &Value| {
            let what = match (v.get("hide"), v.get("version")) {
                (Some(Value::Bool(true)), _) => "hide".to_owned(),
                (_, Some(Value::Str(version))) => version.clone(),
                _ => "null-name".to_owned(),
            };
            format!("{} {what}", text(v, "name"))
        };
        let paused = match e.get("paused") {
            Some(Value::Str(p)) => Some(p.clone()),
            _ => None,
        };
        // What a key that cannot erase leaves: hidden, still stored, and said so.
        let hidden = match (c.get("refuses"), e.get("hidden")) {
            (Some(_), Some(Value::Int(n))) => (u32::try_from(*n).unwrap(), true),
            (Some(_), other) => panic!("a case of a key that cannot erase says how many it hid: {other:?}"),
            (None, _) => (0, false),
        };
        let want = format!("{:?}", (items(e, "erase").iter().map(sent).collect::<Vec<_>>(), texts("kept"), texts("gone"), paused, hidden));
        let said = r.paused.map(|p| match p {
            PurgePause::Clock => "clock".to_owned(),
            PurgePause::Marker => "marker".to_owned(),
            PurgePause::Index => "index".to_owned(),
        });
        let got = format!("{:?}", (&bucket.erased, r.kept.keys().cloned().collect::<Vec<_>>(), &r.erased, said, (r.hidden, r.cannot_erase)));
        if want != got {
            failed.push(format!("{}:\n  expected {want}\n  got      {got}", text(c, "name")));
        }
        assert_eq!(r.requests as usize, bucket.erased.len(), "{}: every answered erase is counted", text(c, "name"));
    }
    assert!(failed.is_empty(), "{} of {} purge cases differ\n{}", failed.len(), cases.len(), failed.join("\n"));
}

// ------------------------------------------------------------------------------------------------ the rules, on a scripted bucket

fn hex(c: char) -> String {
    c.to_string().repeat(64)
}

fn version(id: Option<&str>, modified_ms: i64, marker: bool) -> ObjectVersion {
    ObjectVersion { id: id.map(str::to_owned), modified_ms, marker, latest: false }
}

/// A bucket that keeps what a test gave it: every version of a name, an erase that takes one out, a hide that adds a
/// marker. `fails_at`: the erase request (counted from 1) that fails. `fails_listing`: the folder whose listings fail.
#[derive(Default)]
struct Script {
    stored: BTreeMap<String, Vec<ObjectVersion>>,
    sent: Vec<String>,
    asked: Vec<String>,
    fails_at: Option<usize>,
    refuses_versions: bool,
    refuses_names: bool,
    fails_listing: Option<&'static str>,
    /// What the listing made for the purge said, when that is not what the bucket holds by the time an id is reached.
    first: Option<BTreeMap<String, Vec<ObjectVersion>>>,
}

const BROKEN: CloudError = CloudError::BadAnswer("scripted");

impl Script {
    fn with(objects: &[(&str, Vec<ObjectVersion>)]) -> Script {
        Script { stored: objects.iter().map(|(n, v)| ((*n).to_owned(), v.clone())).collect(), ..Script::default() }
    }

    fn look(&mut self, how: &str, kind: ErasableKind, id: &str) -> Result<Vec<ObjectVersion>, CloudError> {
        let name = name_of(kind, id);
        self.asked.push(format!("{how} {name}"));
        if self.fails_listing.is_some_and(|prefix| name.starts_with(prefix)) {
            return Err(BROKEN);
        }
        Ok(self.stored.get(&name).cloned().unwrap_or_default())
    }

    fn request(&mut self, line: String) -> Result<(), CloudError> {
        if self.fails_at == Some(self.sent.len() + 1) {
            self.fails_at = None;
            return Err(BROKEN);
        }
        self.sent.push(line);
        Ok(())
    }
}

impl PurgeBucket for Script {
    fn listed(&mut self, kind: ErasableKind, id: &str) -> Result<Vec<ObjectVersion>, CloudError> {
        let now = self.look("listed", kind, id)?;
        Ok(match &self.first {
            Some(first) => first.get(&name_of(kind, id)).cloned().unwrap_or_default(),
            None => now,
        })
    }

    fn now(&mut self, kind: ErasableKind, id: &str) -> Result<Vec<ObjectVersion>, CloudError> {
        self.look("now", kind, id)
    }

    fn erase(&mut self, kind: ErasableKind, id: &str, v: Option<&str>) -> Result<Erased, CloudError> {
        let name = name_of(kind, id);
        if v.is_some() && self.refuses_versions {
            return self.hide(kind, id);
        }
        if v.is_none() && self.refuses_names {
            return Ok(Erased::Refused);
        }
        self.request(format!("{name} {}", v.unwrap_or("by-name")))?;
        let list = self.stored.entry(name).or_default();
        match v {
            Some(v) => list.retain(|x| x.id.as_deref() != Some(v)),
            None => list.clear(),
        }
        Ok(Erased::Gone)
    }

    fn hide(&mut self, kind: ErasableKind, id: &str) -> Result<Erased, CloudError> {
        if self.refuses_names {
            return Ok(Erased::Refused);
        }
        let name = name_of(kind, id);
        self.request(format!("{name} hide"))?;
        self.stored.entry(name).or_default().insert(0, ObjectVersion { id: Some("m".to_owned()), modified_ms: 9_000_000, marker: true, latest: true });
        Ok(Erased::Hidden)
    }
}

/// One segment with an entry of each id written at 100 and one with their tombstones (`at` 200, due at 300), stored at
/// `tombstones_at`. The purge clock of these tests is 200,000,000 and the marker was raised at 0.
fn index_of(ids: &[&str], tombstones_at: Option<i64>) -> (IndexView, Vec<SegmentAt>) {
    let entries: Vec<String> = ids.iter().map(|id| format!("{{\"v\":1,\"id\":\"{id}\",\"n\":\"a.jpg\",\"s\":10,\"at\":100}}")).collect();
    let dels: Vec<String> = ids.iter().map(|id| format!("{{\"v\":2,\"k\":\"del\",\"id\":\"{id}\",\"at\":200,\"pa\":300}}")).collect();
    let seg = |seq: u32, lines: &[String]| index_view::parse_segment(format!("{{\"seg\":1,\"seq\":{seq},\"replaces\":[]}}\n{}", lines.join("\n")).as_bytes()).unwrap();
    let (first, second) = (seg(1, &entries), seg(2, &dels));
    let at = vec![at_of(&first, Some(1000)), at_of(&second, tombstones_at)];
    (IndexView::of(&[Some(first), Some(second)]), at)
}

const CLOCK: i64 = 200_000_000;
const TWO: Marker = Marker::Accepted { version: 2, raised_ms: Some(0) };

fn purge_with(view: &IndexView, at: &[SegmentAt], bucket: &mut dyn PurgeBucket, already: &HashSet<String>, cannot_erase: bool) -> Result<PurgeResult, PurgeFailed> {
    run(&PurgeAsk { clock_ms: Some(CLOCK), marker: Some(TWO), view, segments: at, already, cannot_erase, stop: &never, preload: false }, bucket)
}

fn purge_of(view: &IndexView, at: &[SegmentAt], bucket: &mut dyn PurgeBucket) -> PurgeResult {
    purge_with(view, at, bucket, &HashSet::new(), false).unwrap()
}

#[test]
fn the_thumbnail_goes_before_the_original_and_every_version_by_its_own_id_the_null_one_too() {
    let a = hex('a');
    let (view, at) = index_of(&[&a], Some(5000));
    // A bucket that began to keep versions later: the version "null" under newer ones, and a delete marker over them.
    let mut b = Script::with(&[
        (&format!("o/{a}"), vec![version(Some("m2"), 7000, true), version(Some("o2"), 900, false), version(Some("null"), 800, false)]),
        (&format!("t/{a}"), vec![version(Some("null"), 800, false)]),
    ]);
    let r = purge_of(&view, &at, &mut b);
    assert_eq!(b.sent, vec![format!("t/{a} null"), format!("o/{a} m2"), format!("o/{a} o2"), format!("o/{a} null")]);
    assert_eq!((r.erased, r.hidden, r.cannot_erase, r.requests), (vec![a.clone()], 0, false, 4));
    assert!(r.kept.is_empty() && b.stored.values().all(Vec::is_empty), "nothing of it is left, no marker either");
    assert_eq!(b.asked, vec![format!("listed o/{a}"), format!("listed t/{a}"), format!("now t/{a}"), format!("now t/{a}")], "the thumbnail is looked at again before and after its erase");
}

#[test]
fn a_version_as_late_as_the_tombstones_segment_or_with_no_readable_time_keeps_the_id_whole() {
    let a = hex('a');
    let (view, at) = index_of(&[&a], Some(5000));
    let old = |name: &str| (name.to_owned(), vec![version(Some("v1"), 900, false)]);
    for (what, late) in [
        ("a newer original after the tombstone", (format!("o/{a}"), vec![version(Some("o2"), 5000, false), version(Some("v1"), 900, false)])),
        ("a newer thumbnail", (format!("t/{a}"), vec![version(Some("t2"), 6000, false), version(Some("v1"), 900, false)])),
        ("the same second as the segment", (format!("t/{a}"), vec![version(Some("v1"), 5999, false)])),
        ("a time that cannot be read is written now", (format!("o/{a}"), vec![version(Some("v1"), i64::MAX, false)])),
        ("a version with no id and no time", (format!("t/{a}"), vec![version(None, i64::MAX, false)])),
    ] {
        let other = if late.0.starts_with("o/") { old(&format!("t/{a}")) } else { old(&format!("o/{a}")) };
        let mut b = Script::with(&[(&late.0, late.1.clone()), (&other.0, other.1.clone())]);
        let r = purge_of(&view, &at, &mut b);
        assert_eq!(b.sent, Vec::<String>::new(), "{what}: nothing of the id is erased");
        assert_eq!(r.kept.get(&a), Some(&Tombstone { id: a.clone(), at_ms: 200, purge_after_ms: 300 }), "{what}");
        assert!(r.erased.is_empty() && r.requests == 0, "{what}");
    }
    // Just before the segment's second: erased. A delete marker after it is a hide, not a write, and goes too.
    let mut b = Script::with(&[(&format!("o/{a}"), vec![version(Some("m1"), 9000, true), version(Some("v1"), 4999, false)]), (&format!("t/{a}"), vec![version(Some("v1"), 4999, false)])]);
    assert_eq!(purge_of(&view, &at, &mut b).erased, vec![a.clone()]);
    assert_eq!(b.sent.len(), 3);
}

#[test]
fn only_a_segment_that_holds_the_winning_line_of_this_very_id_dates_the_deletion() {
    let (a, b_id) = (hex('a'), hex('b'));
    let seg = |seq: u32, lines: &[String]| index_view::parse_segment(format!("{{\"seg\":1,\"seq\":{seq},\"replaces\":[]}}\n{}", lines.join("\n")).as_bytes()).unwrap();
    let entry = |id: &str, at: i64| format!("{{\"v\":1,\"id\":\"{id}\",\"n\":\"a.jpg\",\"s\":10,\"at\":{at}}}");
    let del = |id: &str, at: i64, pa: i64| format!("{{\"v\":2,\"k\":\"del\",\"id\":\"{id}\",\"at\":{at},\"pa\":{pa}}}");
    // a was deleted (segment 2, stored at 500), put back and written again at 900, then deleted again (segment 4, at 5000).
    // b was deleted with the very times of a's winning line, in a segment stored at 400.
    let segments = [seg(1, &[entry(&a, 100), entry(&b_id, 100)]), seg(2, &[del(&a, 200, 300)]), seg(3, &[entry(&a, 400), del(&b_id, 600, 700)]), seg(4, &[del(&a, 600, 700)])];
    let times = [100, 500, 400, 5000];
    let at: Vec<SegmentAt> = segments.iter().zip(times).map(|(s, t)| at_of(s, Some(t))).collect();
    let view = IndexView::of(&segments.iter().cloned().map(Some).collect::<Vec<_>>());
    assert_eq!(view.of_id(&a).tombstone.unwrap().at_ms, 600);
    let mut bucket = Script::with(&[(&format!("o/{a}"), vec![version(Some("o2"), 900, false)]), (&format!("t/{a}"), vec![version(Some("t2"), 900, false)])]);
    let r = purge_with(&view, &at, &mut bucket, &HashSet::from([b_id.clone()]), false).unwrap();
    assert_eq!(r.erased, vec![a.clone()], "written at 900, before the segment of the line that decides (5000): neither an older line of the id nor another id's line dates it");
    assert!(r.kept.is_empty() && bucket.sent.len() == 2);
}

#[test]
fn a_late_version_in_the_first_listing_keeps_the_id_though_it_is_gone_at_the_look_before_the_erase() {
    let a = hex('a');
    let (view, at) = index_of(&[&a], Some(5000));
    for late in ["o/", "t/"] {
        let old = [(format!("o/{a}"), vec![version(Some("o1"), 900, false)]), (format!("t/{a}"), vec![version(Some("t1"), 800, false)])];
        let mut b = Script::with(&[(old[0].0.as_str(), old[0].1.clone()), (old[1].0.as_str(), old[1].1.clone())]);
        let mut first: BTreeMap<String, Vec<ObjectVersion>> = old.iter().cloned().collect();
        first.get_mut(&format!("{late}{a}")).unwrap().insert(0, version(Some("new"), 6000, false));
        b.first = Some(first);
        let r = purge_of(&view, &at, &mut b);
        assert!(b.sent.is_empty() && r.kept.contains_key(&a), "{late}");
    }
}

#[test]
fn a_tombstone_whose_segment_has_no_time_or_is_not_among_those_read_keeps_the_id() {
    let a = hex('a');
    let objects = [(format!("o/{a}"), vec![version(Some("v1"), 900, false)]), (format!("t/{a}"), vec![version(Some("v1"), 900, false)])];
    let given: Vec<(&str, Vec<ObjectVersion>)> = objects.iter().map(|(n, v)| (n.as_str(), v.clone())).collect();
    // The listing gave no time for the segment: every version counts as written as late as it.
    let (view, at) = index_of(&[&a], None);
    assert_eq!(at[1].modified_ms, i64::MIN);
    let mut b = Script::with(&given);
    let r = purge_of(&view, &at, &mut b);
    assert!(b.sent.is_empty() && r.kept.contains_key(&a) && r.erased.is_empty());
    // No segment handed over holds the line (the list of times is short): kept, and the bucket is not even asked.
    let (view, at) = index_of(&[&a], Some(5000));
    let mut b = Script::with(&given);
    let r = purge_of(&view, &at[..1], &mut b);
    assert!(b.sent.is_empty() && b.asked.is_empty() && r.kept.contains_key(&a));
    // The line is only in a segment another one replaces, whose time is not the line's: kept.
    let replacing = holding(3, &[2], &[], 9000);
    let mut b = Script::with(&given);
    let r = purge_of(&view, &[at[0].clone(), at[1].clone(), replacing], &mut b);
    assert!(b.sent.is_empty() && r.kept.contains_key(&a));
    // The earliest of two segments that hold the very line decides.
    let copy = holding(3, &[], &at[1].segment.tombstones, 500);
    let mut b = Script::with(&given);
    let r = purge_of(&view, &[at[0].clone(), at[1].clone(), copy], &mut b);
    assert!(b.sent.is_empty() && r.kept.contains_key(&a), "written at 900, the earliest segment at 500");
}

#[test]
fn a_thumbnail_there_again_after_its_erase_keeps_the_original() {
    let a = hex('a');
    let (view, at) = index_of(&[&a], Some(5000));
    /// A put back on another device writes the thumbnail between this purge's erase of it and its look after.
    struct PutBack(Script, Option<&'static str>);
    impl PurgeBucket for PutBack {
        fn listed(&mut self, kind: ErasableKind, id: &str) -> Result<Vec<ObjectVersion>, CloudError> {
            self.0.listed(kind, id)
        }
        fn now(&mut self, kind: ErasableKind, id: &str) -> Result<Vec<ObjectVersion>, CloudError> {
            self.0.now(kind, id)
        }
        fn erase(&mut self, kind: ErasableKind, id: &str, v: Option<&str>) -> Result<Erased, CloudError> {
            let did = self.0.erase(kind, id, v)?;
            if kind == ErasableKind::Thumb {
                self.0.stored.insert(name_of(kind, id), vec![version(self.1, 9_000_000, false)]);
            }
            Ok(did)
        }
        fn hide(&mut self, kind: ErasableKind, id: &str) -> Result<Erased, CloudError> {
            self.0.hide(kind, id)
        }
    }
    // Written under a new id, under the id "null" it had before, and with no id at all: each is "there again".
    for (had, again) in [(Some("t1"), Some("t2")), (Some("null"), Some("null")), (None, None)] {
        let script = Script::with(&[(&format!("o/{a}"), vec![version(had, 900, false)]), (&format!("t/{a}"), vec![version(had, 800, false)])]);
        let mut b = PutBack(script, again);
        let r = purge_of(&view, &at, &mut b);
        assert_eq!(b.0.sent.len(), 1, "{had:?}: the old thumbnail went");
        assert!(b.0.sent[0].starts_with("t/"), "{had:?}");
        assert!(r.erased.is_empty() && r.kept.contains_key(&a), "{had:?}: the original stays and the id is kept");
        assert_eq!(b.0.stored[&format!("o/{a}")].len(), 1);
    }
}

#[test]
fn a_request_that_fails_ends_the_purge_with_what_it_had_done_and_the_next_one_takes_only_what_is_left() {
    let (a, b_id, c_id) = (hex('a'), hex('b'), hex('c'));
    let (view, at) = index_of(&[&a, &b_id, &c_id], Some(5000));
    let two = |x: &str| vec![version(Some(&format!("{x}2")), 900, false), version(Some(&format!("{x}1")), 800, false)];
    let mut b = Script::with(&[
        (&format!("o/{a}"), two("o")),
        (&format!("t/{a}"), two("t")),
        (&format!("o/{b_id}"), two("o")),
        (&format!("t/{b_id}"), two("t")),
        (&format!("o/{c_id}"), two("o")),
        (&format!("t/{c_id}"), two("t")),
    ]);
    // The erase of the second version of b's original fails: requests 1 to 4 are a's, 5 and 6 b's thumbnail, 7 b's first.
    b.fails_at = Some(8);
    let failed = purge_with(&view, &at, &mut b, &HashSet::new(), false).unwrap_err();
    assert_eq!(failed.error, BROKEN);
    assert_eq!(failed.so_far.erased, vec![a.clone()], "what was wholly gone is said; the id it was at is in no list");
    assert_eq!((failed.so_far.requests, failed.so_far.hidden, failed.so_far.kept.len()), (7, 0, 0));
    assert_eq!(b.sent.len(), 7, "nothing was sent after the failure");
    assert_eq!(b.stored[&format!("o/{b_id}")], vec![version(Some("o1"), 800, false)], "the first is gone, the second is there");
    assert_eq!(b.stored[&format!("o/{c_id}")].len() + b.stored[&format!("t/{c_id}")].len(), 4, "the id after it was not reached");
    // The next purge, told what the first said: it asks nothing about a, and takes out exactly what is left.
    let already: HashSet<String> = failed.so_far.erased.iter().cloned().collect();
    b.asked.clear();
    let r = purge_with(&view, &at, &mut b, &already, false).unwrap();
    assert_eq!(r.erased, vec![b_id.clone(), c_id.clone()]);
    assert_eq!(b.sent[7..], [format!("o/{b_id} o1"), format!("t/{c_id} t2"), format!("t/{c_id} t1"), format!("o/{c_id} o2"), format!("o/{c_id} o1")]);
    assert!(b.asked.iter().all(|l| !l.ends_with(&a)), "nothing is asked about what is gone");
    // A listing that fails ends it too, before anything of that id is sent.
    let mut b = Script::with(&[(&format!("o/{a}"), two("o")), (&format!("t/{a}"), two("t"))]);
    b.fails_listing = Some("t/");
    let failed = purge_with(&view, &at, &mut b, &HashSet::new(), false).unwrap_err();
    assert!(b.sent.is_empty() && failed.so_far == PurgeResult::default());
}

#[test]
fn a_key_that_may_not_erase_hides_once_and_a_key_that_may_do_neither_changes_nothing() {
    let (a, b_id) = (hex('a'), hex('b'));
    let (view, at) = index_of(&[&a, &b_id], Some(5000));
    let objects = |ids: &[&str]| ids.iter().flat_map(|id| [(format!("o/{id}"), vec![version(Some("o1"), 900, false)]), (format!("t/{id}"), vec![version(Some("t1"), 800, false)])]).collect::<Vec<_>>();
    let given = objects(&[&a, &b_id]);
    let given: Vec<(&str, Vec<ObjectVersion>)> = given.iter().map(|(n, v)| (n.as_str(), v.clone())).collect();
    // Found in this purge: each name is hidden once, the ids are neither gone nor kept.
    let mut b = Script::with(&given);
    b.refuses_versions = true;
    let r = purge_of(&view, &at, &mut b);
    assert_eq!(b.sent, vec![format!("t/{a} hide"), format!("o/{a} hide"), format!("t/{b_id} hide"), format!("o/{b_id} hide")]);
    assert_eq!((r.erased.len(), r.kept.len(), r.hidden, r.cannot_erase), (0, 0, 2, true));
    assert!(b.stored.values().all(|v| v.iter().any(|x| !x.marker)), "the bytes are still stored");
    // Known at the next purge: a name hidden already is left alone and nothing is sent.
    let before = b.sent.len();
    let r = purge_with(&view, &at, &mut b, &HashSet::new(), true).unwrap();
    assert_eq!((b.sent.len(), r.hidden, r.cannot_erase, r.erased.len()), (before, 2, true, 0));
    // A key that may not even hide: the first id is stuck at its first request and nothing changes, for any id.
    let mut b = Script::with(&given);
    (b.refuses_versions, b.refuses_names) = (true, true);
    let r = purge_of(&view, &at, &mut b);
    assert!(b.sent.is_empty(), "a refusal is no request that did anything");
    assert_eq!((r.erased.len(), r.kept.len(), r.hidden, r.cannot_erase, r.requests), (0, 0, 2, true, 2));
    assert_eq!(b.stored.values().map(Vec::len).sum::<usize>(), 4, "every version is still there, and no marker was added");
    // An original that was hidden before, under a thumbnail that is hidden now: hidden, never said to be gone.
    let mut b = Script::with(&[(&format!("o/{a}"), vec![version(Some("m1"), 9000, true)]), (&format!("t/{a}"), vec![version(Some("t1"), 800, false)])]);
    b.refuses_versions = true;
    let r = purge_with(&view, &at, &mut b, &HashSet::from([b_id.clone()]), false).unwrap();
    assert_eq!(b.sent, vec![format!("t/{a} hide")], "the marker over the original is left as it is");
    assert_eq!((r.erased.len(), r.hidden, r.cannot_erase), (0, 1, true));
}

#[test]
fn a_name_counts_as_hidden_by_its_latest_version_or_the_first_of_the_newest() {
    let a = hex('a');
    let (view, at) = index_of(&[&a], Some(5000));
    let marker_first = vec![version(Some("m1"), 900, true), version(Some("o1"), 900, false)];
    let data_first = vec![version(Some("o1"), 900, false), version(Some("m1"), 900, true)];
    for (o, hidden) in [(marker_first, true), (data_first, false)] {
        let mut b = Script::with(&[(&format!("o/{a}"), o)]);
        b.refuses_versions = true;
        let r = purge_with(&view, &at, &mut b, &HashSet::new(), true).unwrap();
        assert_eq!(b.sent.is_empty(), hidden, "two versions of one time: the first listed says whether the name is hidden");
        assert_eq!(r.hidden, 1);
    }
    // The one marked latest decides, whatever the times say.
    let mut latest_data = vec![version(Some("m1"), 9000, true), version(Some("o1"), 900, false)];
    latest_data[1].latest = true;
    let mut b = Script::with(&[(&format!("o/{a}"), latest_data)]);
    b.refuses_versions = true;
    purge_with(&view, &at, &mut b, &HashSet::new(), true).unwrap();
    assert_eq!(b.sent, vec![format!("o/{a} hide")]);
}

#[test]
fn nothing_is_asked_about_an_id_on_record_and_a_stop_ends_it_before_the_next_id() {
    let (a, b_id, c_id) = (hex('a'), hex('b'), hex('c'));
    let (view, at) = index_of(&[&c_id, &a, &b_id], Some(5000));
    let given: Vec<(String, Vec<ObjectVersion>)> = [&a, &b_id, &c_id].iter().flat_map(|id| [(format!("o/{id}"), vec![version(Some("o1"), 900, false)]), (format!("t/{id}"), vec![version(Some("t1"), 800, false)])]).collect();
    let given: Vec<(&str, Vec<ObjectVersion>)> = given.iter().map(|(n, v)| (n.as_str(), v.clone())).collect();
    // A put back of b waits in the queue (the writer hands its id over as one to leave alone).
    let mut b = Script::with(&given);
    let r = purge_with(&view, &at, &mut b, &HashSet::from([b_id.clone()]), false).unwrap();
    assert_eq!(r.erased, vec![a.clone(), c_id.clone()], "in the order of the ids");
    assert!(b.asked.iter().all(|l| !l.ends_with(&b_id)) && b.stored[&format!("o/{b_id}")].len() == 1);
    // A stop is asked before each id: what was done stands, nothing of the next id is touched.
    let mut b = Script::with(&given);
    let asked = AtomicUsize::new(0);
    let stop = || asked.fetch_add(1, Ordering::SeqCst) >= 1;
    let ask = PurgeAsk { clock_ms: Some(CLOCK), marker: Some(TWO), view: &view, segments: &at, already: &HashSet::new(), cannot_erase: false, stop: &stop, preload: false };
    let r = run(&ask, &mut b).unwrap();
    assert_eq!((r.erased, r.paused, b.sent.len()), (vec![a.clone()], None, 2));
}

#[test]
fn the_three_pauses_ask_the_bucket_nothing() {
    let a = hex('a');
    let (view, at) = index_of(&[&a], Some(5000));
    let given = [(format!("o/{a}"), vec![version(Some("o1"), 900, false)])];
    let go = |clock_ms: Option<i64>, marker: Option<Marker>, view: &IndexView| {
        let mut b = Script::with(&[(given[0].0.as_str(), given[0].1.clone())]);
        let r = run(&PurgeAsk { clock_ms, marker, view, segments: &at, already: &HashSet::new(), cannot_erase: false, stop: &never, preload: false }, &mut b).unwrap();
        assert!(b.asked.is_empty() && b.sent.is_empty() || r.paused.is_none());
        (r.paused, r.erased.len())
    };
    assert_eq!(go(Some(CLOCK), Some(TWO), &view), (None, 1), "the base case erases");
    assert_eq!(go(None, Some(TWO), &view), (Some(PurgePause::Clock), 0), "no time from the bucket: never the phone's alone");
    let two = |raised_ms| Some(Marker::Accepted { version: 2, raised_ms });
    for marker in [None, Some(Marker::Accepted { version: 1, raised_ms: None }), Some(Marker::Damaged { says: Some(2) }), two(None), two(Some(CLOCK - DAY + 1)), two(Some(CLOCK + 1)), two(Some(i64::MIN)), two(Some(i64::MAX))] {
        assert_eq!(go(Some(CLOCK), marker, &view), (Some(PurgePause::Marker), 0), "{marker:?}");
    }
    assert_eq!(go(Some(CLOCK), two(Some(CLOCK - DAY)), &view), (None, 1), "a whole day after the raise");
    // The day the id has been due, by the same clock: one ms short of it nothing is named.
    assert_eq!(go(Some(300 + DAY - 1), two(Some(-DAY)), &view), (None, 0));
    assert_eq!(go(Some(300 + DAY), two(Some(-DAY)), &view), (None, 1));
    // Any damage in the list: an unreadable segment, a gap, a bad line, a line of a later format.
    let seg = |text: &str| index_view::parse_segment(text.as_bytes());
    let entry = format!("{{\"v\":1,\"id\":\"{a}\",\"n\":\"a.jpg\",\"s\":10,\"at\":100}}");
    let del = format!("{{\"v\":2,\"k\":\"del\",\"id\":\"{a}\",\"at\":200,\"pa\":300}}");
    let good = |seq: u32| seg(&format!("{{\"seg\":1,\"seq\":{seq},\"replaces\":[]}}\n{entry}\n{del}"));
    for (what, segments) in [
        ("a segment that did not open", vec![good(1), None]),
        ("a gap", vec![good(2)]),
        ("a bad line", vec![seg(&format!("{{\"seg\":1,\"seq\":1,\"replaces\":[]}}\n{entry}\n{del}\n{{\"v\":2,\"k\":\"del\",\"id\":\"{a}\"}}"))]),
        ("a line of a later format", vec![seg(&format!("{{\"seg\":1,\"seq\":1,\"replaces\":[]}}\n{entry}\n{del}\n{{\"v\":3,\"k\":\"later\"}}"))]),
    ] {
        let damaged = IndexView::of(&segments);
        assert!(damaged.paused(), "{what}");
        assert_eq!(go(Some(CLOCK), Some(TWO), &damaged), (Some(PurgePause::Index), 0), "{what}");
    }
}

#[test]
fn a_tombstone_of_something_that_is_no_id_names_nothing() {
    // No reader of the engine makes such a view (a `del` line with a bad id is damage); one made by hand is still refused.
    let a = hex('a');
    for bad in ["k".to_owned(), "repo.json".to_owned(), "../k".to_owned(), "A".repeat(64), format!("{a}/x"), a[..62].to_owned()] {
        let t = Tombstone { id: bad.clone(), at_ms: 200, purge_after_ms: 300 };
        let seg = Segment2 { seq: 1, replaces: Vec::new(), entries: Vec::new(), tombstones: vec![t], malformed: 0, damaged_tombstones: 0, newer: 0, raises_marker: true };
        let view = IndexView::of(&[Some(seg.clone())]);
        assert_eq!(view.purgeable(CLOCK), vec![bad.as_str()], "the view alone would name it");
        let mut b = Script::default();
        let r = purge_of(&view, &[at_of(&seg, Some(5000))], &mut b);
        assert!(b.asked.is_empty() && b.sent.is_empty() && r == PurgeResult::default(), "{bad}");
    }
}

// ------------------------------------------------------------------------------------------------ against a bucket

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
enum Versioning {
    Off,
    On,
    NotImplemented,
}

const MODES: [Versioning; 3] = [Versioning::Off, Versioning::On, Versioning::NotImplemented];

/// A door that lets a test change an answer on its way back (a listing whose time cannot be read, a page cut short).
struct Tamper {
    inner: Arc<MemDoor>,
    change: Box<dyn Fn(&Call, &mut Response) + Send + Sync>,
}

impl Door for Tamper {
    fn host(&self) -> String {
        self.inner.host()
    }
    fn bucket(&self) -> String {
        self.inner.bucket()
    }
    fn send(&self, call: Call) -> Result<Response, NetError> {
        let mut r = self.inner.send(call.clone())?;
        (self.change)(&call, &mut r);
        Ok(r)
    }
    fn now_ms(&self) -> i64 {
        self.inner.now_ms()
    }
    fn adjust_clock(&self, server_ms: i64) {
        self.inner.adjust_clock(server_ms);
    }
    fn cancel(&self) {
        self.inner.cancel();
    }
}

fn swap(r: &mut Response, from: &str, to: &str) {
    let text = String::from_utf8(std::mem::take(&mut r.body)).unwrap();
    assert!(text.contains(from), "the answer has what the test changes");
    r.body = text.replace(from, to).into_bytes();
}

/// Kotlin `RemovalsTest.World` as far as the purge goes: a backed-up bucket, deletions as another device's writer leaves
/// them, and step 6 of the writer's run (the marker and the list read fresh, then the purge, then the two records).
struct World {
    c: Cloud,
    n: i64,
    gone: HashSet<String>,
    cannot_erase: bool,
    tries: u32,
    change: Option<Arc<dyn Fn(&Call, &mut Response) + Send + Sync>>,
}

impl World {
    fn new(mode: Versioning) -> World {
        let base = Cloud::with_keys(master_of(3), code_of(5));
        let bucket = if mode == Versioning::On { MemBucket::versioned(HOST, BUCKET) } else { MemBucket::new(HOST, BUCKET) };
        bucket.quirks(|q| q.versions_not_implemented = mode == Versioning::NotImplemented);
        let c = Cloud { bucket, ..base };
        c.write_repo();
        World { c, n: 0, gone: HashSet::new(), cannot_erase: false, tries: 4, change: None }
    }

    fn backup(&mut self, count: usize) -> Vec<String> {
        let made: Vec<_> = (0..count)
            .map(|_| {
                self.n += 1;
                self.c.phone.add(self.n, 200)
            })
            .collect();
        self.c.run(&self.c.target(), &made);
        made.iter().map(|s| self.c.id_of(s)).collect()
    }

    fn pass(&self, ms: i64) {
        self.c.later(ms);
    }

    fn s3(&self) -> S3Client {
        let inner = self.c.bucket.door();
        let door: Arc<dyn Door> = match &self.change {
            Some(change) => {
                let change = change.clone();
                Arc::new(Tamper { inner, change: Box::new(move |call, r| change(call, r)) })
            }
            None => inner,
        };
        S3Client::new(door, "", self.c.clock.clone(), self.c.log.clone(), Cancel::new()).with_tries(self.tries)
    }

    /// Stores `lines` as the bucket's next segment, written now. Answers the object's name.
    fn put_segment(&self, lines: &[String]) -> String {
        let seq = read_index(&self.s3(), &self.c.master).unwrap().max_seq + 1;
        let name = format!("{:032x}", 0xe0_u32 + seq);
        let mut plain = String::from_utf8(entry::segment(seq, &[], &[])).unwrap().trim_end_matches('\n').to_owned();
        for l in lines {
            plain.push('\n');
            plain.push_str(l);
        }
        let sealed = gcb_core::container::seal(&self.c.master, KIND_INDEX, &segment_id_hex(&name).unwrap(), plain.as_bytes(), None).unwrap();
        self.c.bucket.put(&format!("x/{name}"), &sealed);
        format!("x/{name}")
    }

    fn marker(&self) -> Marker {
        read_marker(&self.c.bucket.get("repo.json").unwrap()).unwrap()
    }

    /// What a writer's run leaves of a delete with a hold of `hold` days: the marker raised to 2 by the bucket's time when
    /// it said 1, and one segment with the tombstones, each by the bucket's clock and later than the id's entries.
    fn delete(&self, ids: &[&String], hold: i64) -> Vec<Tombstone> {
        let now = self.c.bucket.now_ms();
        if matches!(self.marker(), Marker::Accepted { version: 1, .. }) {
            self.c.bucket.put("repo.json", &repo::repo_json_of(&self.c.code, 2, Some(now)).unwrap());
        }
        let made: Vec<Tombstone> = ids.iter().map(|id| Tombstone { id: (*id).clone(), at_ms: now, purge_after_ms: now + hold * DAY }).collect();
        self.put_segment(&made.iter().map(tombstone_line).collect::<Vec<_>>());
        made
    }

    /// Step 6 as the writer runs it (Kotlin `Removals.run`): `repo.json` and the whole list read in this run, the purge
    /// clock the earlier of the bucket's and the phone's, the versions listed whole past `PER_ID_AT_MOST` ids, then the
    /// purge through `purge::step()`, then its records. A purge that failed is on no record.
    fn try_purge(&mut self) -> Result<PurgeResult, CloudError> {
        let s3 = self.s3();
        let marker = s3.marker()?;
        let whole = read_index_whole(&s3, &self.c.master)?;
        let clock_ms = s3.bucket_clock.now_ms().map(|bucket| bucket.min(self.c.clock.now_ms()));
        let preload = clock_ms.is_some_and(|c| whole.view.purgeable(c).into_iter().filter(|id| !self.gone.contains(*id)).count() > PER_ID_AT_MOST);
        let ask = PurgeAsk {
            clock_ms,
            marker: marker.as_deref().and_then(|m| read_marker(m).ok()),
            view: &whole.view,
            segments: &whole.segments_at,
            already: &self.gone,
            cannot_erase: self.cannot_erase,
            stop: &never,
            preload,
        };
        let r = purge::step().run(&s3, &ask)?;
        if r.paused.is_none() {
            self.gone.extend(r.erased.iter().cloned());
            self.cannot_erase = r.cannot_erase;
        }
        Ok(r)
    }

    fn purged(&mut self) -> PurgeResult {
        self.try_purge().expect("the purge was answered")
    }

    fn has(&self, name: &str) -> bool {
        self.c.bucket.get(name).is_some()
    }

    fn both(&self, id: &str) -> bool {
        self.has(&format!("o/{id}")) && self.has(&format!("t/{id}"))
    }

    fn neither(&self, id: &str) -> bool {
        !self.has(&format!("o/{id}")) && !self.has(&format!("t/{id}"))
    }

    fn erases(&self) -> Vec<Seen> {
        self.c.bucket.requests().into_iter().filter(|s| s.method == Method::Delete).collect()
    }

    fn erased_names(&self) -> Vec<String> {
        self.erases().into_iter().map(|s| s.key).collect()
    }

    /// Everything but reads that reached the bucket.
    fn writes(&self) -> usize {
        self.c.bucket.requests().iter().filter(|s| !matches!(s.method, Method::Get | Method::Head)).count()
    }
}

#[test]
fn the_purge_erases_exactly_what_has_been_due_for_a_day_however_the_bucket_keeps_versions() {
    for mode in MODES {
        let mut w = World::new(mode);
        let ids = w.backup(5);
        let (week, month, live, back, now) = (&ids[0], &ids[1], &ids[2], &ids[3], &ids[4]);
        w.pass(HOUR);
        w.delete(&[week, back], 7);
        w.delete(&[month], 30);
        w.delete(&[now], 0);
        // Put back on another device: its entry again, later than the tombstone.
        let mut again = w.c.open_meta(back);
        again.at_ms = w.c.bucket.now_ms() + 1;
        w.put_segment(&[again.to_json(true)]);
        w.c.bucket.clear_requests();
        assert!(ids.iter().all(|id| w.both(id)), "{mode:?}: nothing yet");
        w.pass(DAY + HOUR);
        assert_eq!(w.purged().erased, vec![now.clone()], "{mode:?}");
        w.pass(7 * DAY - HOUR - MINUTE);
        assert_eq!(w.purged().erased, Vec::<String>::new(), "{mode:?}: a week and a day, less a minute");
        w.pass(2 * MINUTE);
        let purge = w.purged();
        assert_eq!(purge.erased, vec![week.clone()], "{mode:?}");
        assert!(!purge.cannot_erase && purge.hidden == 0 && purge.kept.is_empty());
        assert!(w.neither(week) && w.neither(now), "{mode:?}");
        assert!(w.both(month) && w.both(live) && w.both(back), "{mode:?}");
        assert_eq!(w.erased_names(), vec![format!("t/{now}"), format!("o/{now}"), format!("t/{week}"), format!("o/{week}")], "{mode:?}: the thumbnail before the original, and no other name");
        assert_eq!(w.writes(), 4, "{mode:?}: a purge sends nothing but its erases");
        match mode {
            Versioning::On => {
                assert!(w.erases().iter().all(|s| s.has("versionId") && s.param("versionId") != Some("null")), "every erase names its version");
                assert_eq!(w.c.bucket.versions(&format!("o/{week}")) + w.c.bucket.versions(&format!("t/{week}")), 0, "no version is left, no marker either");
            }
            Versioning::Off => assert!(w.erases().iter().all(|s| s.param("versionId") == Some("null")), "the version null by its name"),
            Versioning::NotImplemented => assert!(w.erases().iter().all(|s| !s.has("versionId")), "by name where no versions are listed"),
        }
        // Asked again: nothing more to do, and nothing more is asked about what is gone.
        w.c.bucket.clear_requests();
        assert_eq!(w.purged().erased, Vec::<String>::new());
        assert!(w.c.bucket.requests().iter().all(|s| s.method != Method::Delete && !s.key.ends_with(week.as_str()) && !s.query.iter().any(|(_, v)| v.ends_with(week.as_str()))));
    }
}

#[test]
fn nothing_is_erased_within_a_day_of_the_markers_raise_or_under_a_marker_without_its_time() {
    let mut w = World::new(Versioning::Off);
    let ids = w.backup(1);
    w.pass(HOUR);
    // Due long ago by its own line, under a marker raised only now.
    let long_ago = Tombstone { id: ids[0].clone(), at_ms: w.c.bucket.now_ms(), purge_after_ms: w.c.bucket.now_ms() };
    w.put_segment(&[tombstone_line(&long_ago)]);
    w.pass(100 * DAY);
    assert_eq!(w.purged().paused, Some(PurgePause::Marker), "a marker that says 1");
    let code = w.c.code;
    w.c.bucket.put("repo.json", &repo::repo_json_of(&code, 2, None).unwrap());
    assert_eq!(w.purged().paused, Some(PurgePause::Marker), "a 2 with no raise time: the purge waits for the writer to give it one");
    w.c.bucket.put("repo.json", &repo::repo_json_of(&code, 2, Some(w.c.bucket.now_ms())).unwrap());
    w.pass(23 * HOUR);
    assert_eq!(w.purged().paused, Some(PurgePause::Marker));
    assert!(w.both(&ids[0]) && w.erases().is_empty());
    // A marker of a later format is no marker to purge under.
    let two = w.c.bucket.get("repo.json").unwrap();
    w.pass(2 * HOUR);
    w.c.bucket.put("repo.json", br#"{"gcb":3,"check":"x","r":0}"#);
    assert_eq!(w.purged().paused, Some(PurgePause::Marker));
    w.c.bucket.remove("repo.json");
    assert_eq!(w.purged().paused, Some(PurgePause::Marker), "no marker at all");
    assert!(w.both(&ids[0]) && w.erases().is_empty());
    w.c.bucket.put("repo.json", &two);
    assert_eq!(w.purged().erased, vec![ids[0].clone()]);
}

#[test]
fn a_line_of_a_later_format_a_segment_that_does_not_open_or_a_list_that_is_not_whole_stops_the_purge() {
    let mut w = World::new(Versioning::Off);
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&[&ids[0]], 0);
    w.pass(3 * DAY);
    let later = w.put_segment(&[r#"{"v":3,"k":"later"}"#.to_owned()]);
    assert_eq!(w.purged().paused, Some(PurgePause::Index));
    w.c.bucket.remove(&later);
    // A segment that does not open.
    let name = w.c.segments()[0].clone();
    let whole = w.c.object(&name);
    w.c.bucket.put(&name, &whole[..whole.len() - 1]);
    assert_eq!(w.purged().paused, Some(PurgePause::Index));
    w.c.bucket.put(&name, &whole);
    // A segment that went: a gap.
    let extra = w.put_segment(&[]);
    w.put_segment(&[]);
    w.c.bucket.remove(&extra);
    assert_eq!(w.purged().paused, Some(PurgePause::Index), "a gap");
    assert!(w.both(&ids[0]) && w.erases().is_empty());
    // The listing of the index says more follow and gives no token: the list was not read whole, and there is no purge.
    w.c.bucket.quirks(|q| (q.list_page_size, q.list_drops_token) = (Some(1), true));
    assert!(matches!(w.try_purge().unwrap_err(), CloudError::BadAnswer(_)));
    w.c.bucket.quirks(|q| (q.list_page_size, q.list_drops_token) = (None, false));
    // A listing that comes round to a page it gave before has no end either.
    w.c.bucket.quirks(|q| (q.list_page_size, q.list_goes_round) = (Some(1), true));
    assert!(matches!(w.try_purge().unwrap_err(), CloudError::BadAnswer(_)));
    assert!(w.both(&ids[0]) && w.erases().is_empty());
}

/// NOTE for the review of the writer (row 9): the earlier of the two clocks is NOT taken in the purge. The writer's step 6
/// takes it and hands it over as `PurgeAsk::clock_ms`; here `World::try_purge` takes it in the writer's place, so this
/// test proves only what the purge does with the clock it is given (an earlier clock erases nothing, no clock is a
/// pause that asks the bucket nothing). That the real min is taken, and never the phone's clock alone, must be held by
/// a test of `removals/writer.rs` (Kotlin `RemovalsTest.thePurgeGoesByTheEarlierOfTheTwoClocks`).
#[test]
fn the_purge_goes_by_the_earlier_of_the_two_clocks_and_waits_without_a_time_from_the_bucket() {
    for behind in ["phone", "bucket"] {
        let mut w = World::new(Versioning::Off);
        let ids = w.backup(1);
        w.pass(HOUR);
        w.delete(&[&ids[0]], 7);
        // One clock says nine days on, the other only two.
        let (bucket, phone) = if behind == "phone" { (9 * DAY, 2 * DAY) } else { (2 * DAY, 9 * DAY) };
        let (bucket_then, phone_then) = (w.c.bucket.now_ms(), w.c.clock.now_ms());
        w.c.bucket.set_now_ms(bucket_then + bucket);
        w.c.clock.set(phone_then + phone);
        let r = w.purged();
        assert_eq!((r.erased.len(), r.paused), (0, None), "{behind}");
        assert!(w.both(&ids[0]) && w.erases().is_empty(), "{behind}");
        // Both nine days on: it goes.
        w.c.bucket.set_now_ms(bucket_then + 9 * DAY);
        w.c.clock.set(phone_then + 9 * DAY);
        assert_eq!(w.purged().erased, ids, "{behind}");
    }
    // The bucket gives no time that can be read: however late the phone says it is, nothing is asked and nothing goes.
    let mut w = World::new(Versioning::Off);
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&[&ids[0]], 0);
    w.c.bucket.quirks(|q| q.no_date = true);
    w.c.clock.set(w.c.clock.now_ms() + 400 * DAY);
    w.c.bucket.clear_requests();
    assert_eq!(w.purged().paused, Some(PurgePause::Clock));
    assert!(w.both(&ids[0]) && w.c.bucket.requests().iter().all(|s| !s.has("versions") && s.method != Method::Delete));
}

#[test]
fn an_object_written_as_late_as_the_tombstones_segment_is_kept() {
    for mode in MODES {
        for rewritten in ["t/", "o/"] {
            let mut w = World::new(mode);
            let ids = w.backup(2);
            w.pass(HOUR);
            let made = w.delete(&[&ids[0], &ids[1]], 0);
            // Something wrote the first one's thumbnail (a put back whose entry was lost) or its original (an upload whose
            // entry never reached the list) after the deletion.
            w.pass(HOUR);
            let name = format!("{rewritten}{}", ids[0]);
            w.s3().put(&name, w.c.object(&name), &[]).unwrap();
            w.pass(3 * DAY);
            w.c.bucket.clear_requests();
            let purge = w.purged();
            assert_eq!(purge.erased, vec![ids[1].clone()], "{mode:?} {rewritten}");
            assert_eq!(purge.kept.get(&ids[0]), made.first(), "{mode:?} {rewritten}: kept under the tombstone that decides it");
            assert!(w.both(&ids[0]), "{mode:?} {rewritten}: nothing of it goes, the other object neither");
            assert_eq!(w.erased_names(), vec![format!("t/{}", ids[1]), format!("o/{}", ids[1])], "{mode:?} {rewritten}");
            // Run after run it stays.
            w.pass(30 * DAY);
            assert!(w.purged().kept.contains_key(&ids[0]) && w.both(&ids[0]));
        }
    }
}

#[test]
fn a_purge_of_many_ids_lists_the_versions_whole_and_erases_the_same() {
    for mode in MODES {
        let mut w = World::new(mode);
        let ids = w.backup(54);
        let chosen: Vec<&String> = ids.iter().take(52).collect();
        assert!(chosen.len() > PER_ID_AT_MOST);
        w.pass(HOUR);
        let mut all = chosen.clone();
        all.push(&ids[53]);
        w.delete(&all, 0);
        // One of them is written again after the deletion: the listing made at the start must not be the last word on it.
        w.pass(HOUR);
        let name = format!("t/{}", ids[53]);
        w.s3().put(&name, w.c.object(&name), &[]).unwrap();
        w.pass(3 * DAY);
        w.c.bucket.clear_requests();
        let purge = w.purged();
        let mut want: Vec<String> = chosen.iter().map(|s| (*s).clone()).collect();
        want.sort();
        assert_eq!(purge.erased, want, "{mode:?}");
        assert_eq!(purge.kept.keys().collect::<Vec<_>>(), vec![&ids[53]], "{mode:?}");
        assert!(chosen.iter().all(|id| w.neither(id)), "{mode:?}");
        assert!(w.both(&ids[52]) && w.both(&ids[53]), "{mode:?}");
        let mut names: Vec<String> = chosen.iter().flat_map(|id| [format!("o/{id}"), format!("t/{id}")]).collect();
        names.sort();
        let mut sent = w.erased_names();
        sent.sort();
        assert_eq!(sent, names, "{mode:?}");
        let listings = w.c.bucket.requests().iter().filter(|s| s.method == Method::Get && s.has("versions")).count();
        match mode {
            Versioning::NotImplemented => assert_eq!(listings, 2, "asked under each folder, answered that there are none"),
            _ => assert!(listings <= 2 * 53 + 4, "{mode:?}: two listings of everything and two looks an id, not four ({listings})"),
        }
    }
}

#[test]
fn an_original_that_appears_after_the_listing_of_everything_keeps_its_id_and_its_thumbnail() {
    for mode in MODES {
        let mut w = World::new(mode);
        let ids = w.backup(PER_ID_AT_MOST + 2);
        w.pass(HOUR);
        w.delete(&ids.iter().collect::<Vec<_>>(), 0);
        w.pass(3 * DAY);
        // One original is not there when everything is listed, and is there (an upload that is going on) once the ids are
        // looked at one by one: the listing has nothing for a name a plain read answers.
        let name = format!("o/{}", ids[7]);
        let bytes = w.c.object(&name);
        w.c.bucket.remove(&name);
        let (listed, done) = (Arc::new(AtomicBool::new(false)), Arc::new(AtomicBool::new(false)));
        let (bucket, l, d, put) = (w.c.bucket.clone(), listed.clone(), done.clone(), name.clone());
        w.c.bucket.on_request(move |s: &Seen| {
            if s.param("prefix") == Some("t/") {
                l.store(true, Ordering::SeqCst);
            } else if l.load(Ordering::SeqCst) && !d.swap(true, Ordering::SeqCst) {
                bucket.put(&put, &bytes);
            }
        });
        let purge = w.purged();
        w.c.bucket.clear_on_request();
        assert!(done.load(Ordering::SeqCst), "{mode:?}");
        assert_eq!(purge.kept.keys().collect::<Vec<_>>(), vec![&ids[7]], "{mode:?}");
        assert_eq!(purge.erased.len(), PER_ID_AT_MOST + 1, "{mode:?}");
        assert!(w.both(&ids[7]), "{mode:?}: the new original and the old thumbnail are both there");
    }
}

#[test]
fn a_thumbnail_written_between_its_erase_and_the_originals_keeps_the_original() {
    for mode in MODES {
        let mut w = World::new(mode);
        let ids = w.backup(1);
        w.pass(HOUR);
        w.delete(&[&ids[0]], 0);
        w.pass(3 * DAY);
        // A put back on another device writes its thumbnail just as this purge erases the old one.
        let (erasing, done) = (Arc::new(AtomicBool::new(false)), Arc::new(AtomicBool::new(false)));
        let (bucket, name, bytes) = (w.c.bucket.clone(), format!("t/{}", ids[0]), w.c.object(&format!("t/{}", ids[0])));
        let (e, d) = (erasing.clone(), done.clone());
        w.c.bucket.on_request(move |s: &Seen| {
            if s.method == Method::Delete && s.key.starts_with("t/") {
                e.store(true, Ordering::SeqCst);
            } else if e.load(Ordering::SeqCst) && !d.swap(true, Ordering::SeqCst) {
                bucket.put(&name, &bytes);
            }
        });
        let purge = w.purged();
        w.c.bucket.clear_on_request();
        assert!(done.load(Ordering::SeqCst), "{mode:?}");
        assert_eq!(purge.erased, Vec::<String>::new(), "{mode:?}");
        assert_eq!(purge.kept.keys().collect::<Vec<_>>(), vec![&ids[0]], "{mode:?}");
        assert!(w.both(&ids[0]), "{mode:?}: the original stays, with the new thumbnail");
        assert!(w.erased_names().iter().all(|n| n.starts_with("t/")), "{mode:?}");
    }
}

#[test]
fn a_key_that_may_not_erase_a_version_hides_the_name_and_says_so_once() {
    let mut w = World::new(Versioning::On);
    let ids = w.backup(2);
    w.pass(HOUR);
    w.delete(&[&ids[0]], 0);
    w.pass(3 * DAY);
    w.c.bucket.quirks(|q| q.cannot_erase_versions = true);
    let purge = w.purged();
    assert!(purge.cannot_erase);
    assert_eq!((purge.erased.len(), purge.hidden, purge.kept.len()), (0, 1, 0));
    assert!(w.neither(&ids[0]), "hidden");
    assert_eq!(w.c.bucket.versions(&format!("o/{}", ids[0])), 2, "and still stored, under its marker");
    assert!(w.gone.is_empty(), "the words never say erased");
    // The next run does not try again with this key.
    let from = w.erases().len();
    let next = w.purged();
    assert!(next.cannot_erase && next.erased.is_empty() && next.hidden == 1);
    assert_eq!(w.erases().len(), from);
    assert!(w.both(&ids[1]));
    // Another id comes due under the same key: each name is hidden once, and no erase of a version is even tried.
    w.delete(&[&ids[1]], 0);
    w.pass(3 * DAY);
    let next = w.purged();
    assert_eq!((next.hidden, next.erased.len(), next.requests), (2, 0, 2));
    let sent = &w.erases()[from..];
    assert_eq!(sent.iter().map(|s| s.key.clone()).collect::<Vec<_>>(), vec![format!("t/{}", ids[1]), format!("o/{}", ids[1])]);
    assert!(sent.iter().all(|s| !s.has("versionId")), "a key known to be unable to erase hides by name");
    // A key that may neither erase nor hide: a 403 on the erase, nothing changes, and the id is kept as it is.
    let mut w = World::new(Versioning::NotImplemented);
    let ids = w.backup(2);
    w.pass(HOUR);
    w.delete(&[&ids[0], &ids[1]], 0);
    w.pass(3 * DAY);
    w.c.bucket.quirks(|q| q.cannot_delete_by_name = true);
    let purge = w.purged();
    assert_eq!((purge.erased.len(), purge.hidden, purge.cannot_erase), (0, 2, true));
    assert!(w.both(&ids[0]) && w.both(&ids[1]), "nothing went");
    assert!(w.erased_names().iter().all(|n| n.starts_with("t/")), "each id stops at its first refusal: no original is asked for");
}

#[test]
fn a_second_purger_finds_nothing_left_and_erases_nothing_else() {
    for mode in MODES {
        let mut w = World::new(mode);
        let ids = w.backup(2);
        w.pass(HOUR);
        w.delete(&[&ids[0]], 0);
        w.pass(3 * DAY);
        assert_eq!(w.purged().erased, vec![ids[0].clone()]);
        // Another phone (no record of what is gone) purges the same bucket.
        w.gone.clear();
        let from = w.erases().len();
        assert_eq!(w.purged().erased, vec![ids[0].clone()], "{mode:?}: found with nothing left, counted gone");
        assert_eq!(w.erases().len(), from, "{mode:?}");
        assert!(w.both(&ids[1]), "{mode:?}");
    }
}

#[test]
fn a_purge_killed_at_any_request_erases_exactly_what_was_due_in_the_end() {
    for mode in MODES {
        let mut at = 1;
        loop {
            let mut killed_any = false;
            for landed in [false, true] {
                let mut w = World::new(mode);
                w.tries = 1;
                let ids = w.backup(3);
                w.pass(HOUR);
                w.delete(&[&ids[0], &ids[1]], 7);
                w.pass(9 * DAY);
                w.c.bucket.clear_requests();
                // Nothing after the request `at` reaches the bucket (and not that one either, unless it `landed`).
                let (count, dead) = (Arc::new(AtomicUsize::new(0)), Arc::new(AtomicBool::new(true)));
                let (n, on) = (count.clone(), dead.clone());
                w.c.bucket.inject(usize::MAX, Fault::Drop, move |_: &Seen| {
                    let seen = n.fetch_add(1, Ordering::SeqCst) + 1;
                    on.load(Ordering::SeqCst) && (seen > at || (seen == at && !landed))
                });
                let killed = w.try_purge().is_err();
                dead.store(false, Ordering::SeqCst);
                let said = format!("{mode:?} killed at request {at}, {}", if landed { "answered" } else { "not sent" });
                if killed {
                    killed_any = true;
                    assert!(w.gone.is_empty(), "{said}: a purge that failed is on no record");
                    let again = w.purged();
                    assert_eq!(again.paused, None, "{said}");
                }
                assert!(w.neither(&ids[0]) && w.neither(&ids[1]), "{said}");
                assert!(w.both(&ids[2]), "{said}: what was not chosen stays");
                let names: HashSet<String> = ids.iter().take(2).flat_map(|id| [format!("o/{id}"), format!("t/{id}")]).collect();
                assert!(w.erased_names().iter().all(|n| names.contains(n)), "{said}");
                assert_eq!(w.gone, ids.iter().take(2).cloned().collect::<HashSet<_>>(), "{said}");
            }
            if !killed_any {
                assert!(at > 8, "{mode:?}: the scene makes requests ({at})");
                break;
            }
            at += 1;
        }
    }
}

#[test]
fn a_listing_of_versions_that_is_cut_or_does_not_answer_erases_nothing() {
    for many in [false, true] {
        let mut w = World::new(Versioning::On);
        let ids = w.backup(if many { PER_ID_AT_MOST + 2 } else { 2 });
        // Each original has two versions, both older than the deletion.
        for id in &ids {
            w.s3().put(&format!("o/{id}"), w.c.object(&format!("o/{id}")), &[]).unwrap();
        }
        w.pass(HOUR);
        w.delete(&ids.iter().collect::<Vec<_>>(), 0);
        w.pass(3 * DAY);
        // More versions follow and nothing names where: the listing was not read to its end.
        w.c.bucket.quirks(|q| (q.versions_page_size, q.versions_drop_marker) = (Some(1), true));
        assert_eq!(w.try_purge().unwrap_err(), CloudError::BadAnswer("the version listing ended before its end"), "many: {many}");
        w.c.bucket.quirks(|q| (q.versions_page_size, q.versions_drop_marker) = (None, false));
        // The listing is refused (this key may not list versions): nothing is guessed from a plain listing in its place.
        w.c.bucket.inject(usize::MAX, Fault::status(403, "AccessDenied"), |s: &Seen| s.has("versions"));
        assert!(w.try_purge().is_err(), "many: {many}");
        assert!(ids.iter().all(|id| w.both(id)) && w.erases().is_empty(), "many: {many}");
    }
    // A bucket with no versions, many ids: the plain listing of a folder says more follow and gives no token.
    let mut w = World::new(Versioning::NotImplemented);
    let ids = w.backup(PER_ID_AT_MOST + 2);
    w.pass(HOUR);
    w.delete(&ids.iter().collect::<Vec<_>>(), 0);
    w.pass(3 * DAY);
    w.change = Some(Arc::new(|call: &Call, r: &mut Response| {
        if call.param("list-type").is_some() && call.param("prefix") == Some("t/") {
            swap(r, "<IsTruncated>false</IsTruncated>", "<IsTruncated>true</IsTruncated>");
        }
    }));
    assert!(matches!(w.try_purge().unwrap_err(), CloudError::BadAnswer(_)));
    assert!(ids.iter().all(|id| w.both(id)) && w.erases().is_empty());
}

#[test]
fn a_name_whose_time_cannot_be_read_or_that_no_version_listing_shows_is_kept() {
    // The version listing gives a time for the thumbnail that cannot be read: written now.
    for mode in [Versioning::On, Versioning::Off] {
        let mut w = World::new(mode);
        let ids = w.backup(2);
        w.pass(HOUR);
        w.delete(&[&ids[0], &ids[1]], 0);
        w.pass(3 * DAY);
        let name = format!("t/{}", ids[0]);
        w.change = Some(Arc::new(move |call: &Call, r: &mut Response| {
            if call.has_param("versions") && call.param("prefix") == Some(name.as_str()) {
                let text = String::from_utf8(std::mem::take(&mut r.body)).unwrap();
                let (from, to) = (text.find("<LastModified>").unwrap(), text.find("</LastModified>").unwrap());
                r.body = format!("{}<LastModified>yesterday{}", &text[..from], &text[to..]).into_bytes();
            }
        }));
        let purge = w.purged();
        assert_eq!(purge.erased, vec![ids[1].clone()], "{mode:?}");
        assert!(purge.kept.contains_key(&ids[0]) && w.both(&ids[0]), "{mode:?}");
    }
    // No versions are listed and the plain listing gives no time that can be read.
    let mut w = World::new(Versioning::NotImplemented);
    let ids = w.backup(2);
    w.pass(HOUR);
    w.delete(&[&ids[0], &ids[1]], 0);
    w.pass(3 * DAY);
    let name = format!("o/{}", ids[0]);
    w.change = Some(Arc::new(move |call: &Call, r: &mut Response| {
        if call.param("list-type").is_some() && call.param("prefix") == Some(name.as_str()) {
            let text = String::from_utf8(std::mem::take(&mut r.body)).unwrap();
            let (from, to) = (text.find("<LastModified>").unwrap(), text.find("</LastModified>").unwrap());
            r.body = format!("{}{}", &text[..from], &text[to + "</LastModified>".len()..]).into_bytes();
        }
    }));
    let purge = w.purged();
    assert_eq!(purge.erased, vec![ids[1].clone()]);
    assert!(purge.kept.contains_key(&ids[0]) && w.both(&ids[0]));
    // The version listing has nothing for a name that a plain read answers: not understood, so written now.
    let mut w = World::new(Versioning::On);
    let ids = w.backup(2);
    w.pass(HOUR);
    w.delete(&[&ids[0], &ids[1]], 0);
    w.pass(3 * DAY);
    let name = format!("o/{}", ids[0]);
    w.change = Some(Arc::new(move |call: &Call, r: &mut Response| {
        if call.has_param("versions") && call.param("prefix") == Some(name.as_str()) {
            r.body = b"<ListVersionsResult><IsTruncated>false</IsTruncated></ListVersionsResult>".to_vec();
        }
    }));
    let purge = w.purged();
    assert_eq!(purge.erased, vec![ids[1].clone()]);
    assert!(purge.kept.contains_key(&ids[0]) && w.both(&ids[0]));
}

#[test]
fn an_original_with_no_readable_time_in_the_plain_listing_of_everything_is_kept() {
    // No versions are listed and more ids than are asked about one by one: each folder is listed whole, once (Kotlin
    // `BucketPurge.preload`, `o.modifiedMs ?: Long.MAX_VALUE`).
    let mut w = World::new(Versioning::NotImplemented);
    let ids = w.backup(PER_ID_AT_MOST + 2);
    w.pass(HOUR);
    w.delete(&ids.iter().collect::<Vec<_>>(), 0);
    // One original is written again after the deletion, and the listing of `o/` gives no time for it that can be read.
    w.pass(HOUR);
    let name = format!("o/{}", ids[5]);
    w.s3().put(&name, w.c.object(&name), &[]).unwrap();
    w.pass(3 * DAY);
    let key = format!("<Key>{name}</Key>");
    let whole = Arc::new(AtomicUsize::new(0));
    let seen = whole.clone();
    w.change = Some(Arc::new(move |call: &Call, r: &mut Response| {
        if call.param("list-type").is_some() && call.param("prefix") == Some("o/") {
            seen.fetch_add(1, Ordering::SeqCst);
            let text = String::from_utf8(std::mem::take(&mut r.body)).unwrap();
            let at = text.find(&key).expect("the listing of everything names it") + key.len();
            let end = at + text[at..].find("</LastModified>").unwrap() + "</LastModified>".len();
            assert!(text[at..].starts_with("<LastModified>"));
            r.body = format!("{}<LastModified>not a time</LastModified>{}", &text[..at], &text[end..]).into_bytes();
        }
    }));
    let purge = w.purged();
    assert_eq!(whole.load(Ordering::SeqCst), 1, "the folder was listed whole, and its answer is what was weighed");
    assert_eq!(purge.kept.keys().collect::<Vec<_>>(), vec![&ids[5]], "a time that cannot be read is written now");
    assert_eq!(purge.erased.len(), PER_ID_AT_MOST + 1);
    assert!(w.both(&ids[5]), "nothing of it went, the thumbnail neither");
    assert!(w.erased_names().iter().all(|n| !n.ends_with(ids[5].as_str())));
}

#[test]
fn a_plain_listing_of_one_name_that_says_more_follow_and_gives_no_token_erases_nothing() {
    let mut w = World::new(Versioning::NotImplemented);
    let ids = w.backup(1);
    w.pass(HOUR);
    w.delete(&[&ids[0]], 0);
    w.pass(3 * DAY);
    let name = format!("t/{}", ids[0]);
    w.change = Some(Arc::new(move |call: &Call, r: &mut Response| {
        if call.param("list-type").is_some() && call.param("prefix") == Some(name.as_str()) {
            swap(r, "<IsTruncated>false</IsTruncated>", "<IsTruncated>true</IsTruncated>");
        }
    }));
    assert_eq!(w.try_purge().unwrap_err(), CloudError::BadAnswer("the listing ended before its end"));
    assert!(w.both(&ids[0]) && w.erases().is_empty());
    w.change = None;
    // A stranger's object whose name begins with the thumbnail's is no version of it: it is not weighed and not touched.
    let stranger = format!("t/{}.copy", ids[0]);
    w.c.bucket.put(&stranger, b"not ours");
    assert_eq!(w.purged().erased, ids);
    assert!(w.has(&stranger) && w.neither(&ids[0]));
    assert_eq!(w.erased_names(), vec![format!("t/{}", ids[0]), format!("o/{}", ids[0])]);
}

#[test]
fn the_bucket_of_a_purge_names_an_id_or_nothing() {
    let w = World::new(Versioning::Off);
    let s3 = w.s3();
    let mut bucket = BucketPurge::new(&s3);
    w.c.bucket.clear_requests();
    for bad in [String::new(), "k".to_owned(), "repo.json".to_owned(), "../k".to_owned(), "AB".repeat(32), format!("{}/x", "ab".repeat(32))] {
        let bad = bad.as_str();
        for kind in [ErasableKind::Original, ErasableKind::Thumb] {
            assert_eq!(bucket.listed(kind, bad), Err(CloudError::BadAnswer("not an object id")));
            assert_eq!(bucket.now(kind, bad), Err(CloudError::BadAnswer("not an object id")));
            assert_eq!(bucket.erase(kind, bad, None), Err(CloudError::BadAnswer("not an object id")));
            assert_eq!(bucket.hide(kind, bad), Err(CloudError::BadAnswer("not an object id")));
        }
    }
    assert!(w.c.bucket.requests().is_empty(), "refused before any request");
    assert!(w.has("repo.json") && w.has("k"));
}

#[test]
fn a_purge_in_a_folder_of_a_bucket_takes_nothing_from_outside_it() {
    for (mode, many) in MODES.into_iter().flat_map(|m| [(m, false), (m, true)]) {
        let bucket = if mode == Versioning::On { MemBucket::versioned(HOST, BUCKET) } else { MemBucket::new(HOST, BUCKET) };
        bucket.quirks(|q| q.versions_not_implemented = mode == Versioning::NotImplemented);
        let c = Cloud::with_keys(master_of(3), code_of(5));
        let s3 = S3Client::new(bucket.door(), "phone/backup/", c.clock.clone(), c.log.clone(), Cancel::new());
        let id = hex('a');
        // The same names in the folder, at the bucket's root, in a folder whose name begins the same and one level down.
        for name in [format!("o/{id}"), format!("t/{id}")] {
            for place in ["phone/backup/", "", "phone/backup-old/", "phone/backup/x/"] {
                bucket.put(&format!("{place}{name}"), b"sealed");
            }
        }
        let (view, at) = index_of(&[&id], Some(bucket.now_ms() + 5000));
        let mut purge = BucketPurge::new(&s3);
        if many {
            purge.preload().unwrap();
        }
        let ask = PurgeAsk { clock_ms: Some(bucket.now_ms() + 10 * DAY), marker: Some(TWO), view: &view, segments: &at, already: &HashSet::new(), cannot_erase: false, stop: &never, preload: many };
        let r = run(&ask, &mut purge).unwrap();
        assert_eq!((r.erased, r.requests), (vec![id.clone()], 2), "{mode:?} (many: {many})");
        let left: Vec<String> = bucket.keys();
        assert_eq!(left.len(), 6, "{mode:?} (many: {many}): only the two names in the folder went: {left:?}");
        assert!(left.iter().all(|k| *k != format!("phone/backup/o/{id}") && *k != format!("phone/backup/t/{id}")), "{mode:?} (many: {many})");
        let sent: Vec<String> = bucket.requests().into_iter().filter(|s| s.method == Method::Delete).map(|s| s.key).collect();
        assert_eq!(sent, vec![format!("phone/backup/t/{id}"), format!("phone/backup/o/{id}")], "{mode:?} (many: {many})");
    }
}

// ------------------------------------------------------------------------------------------------ the read and the source

#[test]
fn the_read_for_a_purge_is_the_runs_read_with_the_view_and_each_segments_time() {
    let mut w = World::new(Versioning::Off);
    let ids = w.backup(2);
    w.pass(HOUR);
    let stored_at = w.c.bucket.now_ms();
    let made = w.delete(&[&ids[0]], 0);
    let s3 = w.s3();
    let plain = read_index(&s3, &w.c.master).unwrap();
    let whole = read_index_whole(&s3, &w.c.master).unwrap();
    assert_eq!(whole.read, plain, "the same counts, entries and deleted ids as a run reads");
    assert_eq!((&whole.view.live, &whole.view.deleted), (&plain.entries, &plain.deleted));
    assert_eq!(whole.view.of_id(&ids[0]).tombstone.as_ref(), made.first());
    assert_eq!(whole.segments_at.len(), 2, "every segment that opened");
    let holding: Vec<&SegmentAt> = whole.segments_at.iter().filter(|s| !s.segment.tombstones.is_empty()).collect();
    assert_eq!((holding.len(), holding[0].modified_ms, &holding[0].segment.tombstones), (1, stored_at, &made));
    // A segment that does not open has no time to go by and is no part of the list of times.
    let name = w.put_segment(&[]);
    w.c.bucket.put(&name, b"not a segment");
    let whole = read_index_whole(&s3, &w.c.master).unwrap();
    assert_eq!((whole.read.unreadable, whole.view.unreadable, whole.segments_at.len()), (1, 1, 2));
    assert!(whole.view.paused());
    w.c.bucket.remove(&name);
    // The listing gives no time for the segments: each is given the earliest time there is, and the purge keeps the id.
    w.pass(3 * DAY);
    w.change = Some(Arc::new(|call: &Call, r: &mut Response| {
        if call.param("list-type").is_some() && call.param("prefix") == Some("x/") {
            let text = String::from_utf8(std::mem::take(&mut r.body)).unwrap();
            assert!(text.contains("<LastModified>"));
            r.body = text.replace("<LastModified>", "<Modified>").replace("</LastModified>", "</Modified>").into_bytes();
        }
    }));
    let whole = read_index_whole(&w.s3(), &w.c.master).unwrap();
    assert!(whole.segments_at.len() == 2 && whole.segments_at.iter().all(|s| s.modified_ms == i64::MIN));
    let purge = w.purged();
    assert_eq!((purge.kept.get(&ids[0]), purge.erased.len()), (made.first(), 0));
    assert!(w.both(&ids[0]) && w.erases().is_empty());
    w.change = None;
    assert_eq!(w.purged().erased, vec![ids[0].clone()], "with the segment's time it goes");
}

#[test]
fn the_purges_file_reaches_the_bucket_by_five_calls_and_only_one_of_them_changes_it() {
    let src = std::fs::read_to_string(std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("src/purge/run.rs")).unwrap();
    let code: String = src.lines().filter(|l| !l.trim_start().starts_with("//")).collect::<Vec<_>>().join("\n");
    let mut calls: Vec<&str> = code.match_indices("self.s3.").map(|(at, m)| &code[at + m.len()..]).map(|rest| &rest[..rest.find('(').unwrap()]).collect();
    calls.sort_unstable();
    assert_eq!(calls, vec!["erase", "erase", "head", "list", "list_page", "versions", "versions"]);
    assert_eq!(code.matches("s3.").count(), code.matches("self.s3.").count(), "the client is used nowhere else");
    assert!(code.contains("let mut bucket = BucketPurge::new(client);") && !code.contains("client."), "the step hands the writer's client to the purge's bucket and asks it nothing itself");
    for never in [".put(", ".put_part(", "copy_back", "complete_upload", "create_upload", "Method::", "Call {", "now_ms", "elapsed_ms", "bucket_clock"] {
        assert!(!code.contains(never), "{never}");
    }
    // The purge has no clock of its own (the writer hands it the earlier of the two), and the two other files of the module
    // reach no bucket at all.
    for file in ["src/purge/mod.rs", "src/purge/types.rs"] {
        let text = std::fs::read_to_string(std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join(file)).unwrap();
        let code: String = text.lines().filter(|l| !l.trim_start().starts_with("//")).collect::<Vec<_>>().join("\n");
        assert!(!code.contains("s3.") && !code.contains(".erase("), "{file}");
    }
}
