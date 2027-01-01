//! The engine pointed at a format 2 bucket (spec/CLOUD_DELETE.md sections 3, 4 and 5.3): a bucket this engine filled, then
//! another device deleted one of its files (a `del` line in a segment of its own, the marker raised to 2). The deleted id is
//! nowhere in the writer's index, the library's rows, copies and holders, and no run uploads or lists it again. The marker
//! is accepted at 2, refused above it, and a repair never writes a lower version than the bucket or this device said.

mod common;

use common::s3::Cloud;
use gcb_core::format::KIND_INDEX;
use gcb_engine::backup::engine::{BackupResult, NoControl, NoNotes};
use gcb_engine::backup::journal::segment_id_hex;
use gcb_engine::entry::{self, repo, CloudEntry};
use gcb_engine::error::{BackupEnd, CloudWhy};
use gcb_engine::library::index::{LibraryIndex, Visit};
use gcb_engine::library::rows::Marks;
use gcb_engine::library::segments::SegmentCache;
use gcb_engine::ports::{BackupSource, Clock, Method, NoLog};
use gcb_engine::setup::cloud_setup::{self, Created, Opened, Probe};
use gcb_engine::setup::code::CloudCode;
use gcb_engine::testkit::s3::MemoryLedger;
use gcb_engine::testkit::s4::LibRig;
use gcb_engine::testkit::{ManualClock, MemStore};
use std::sync::Arc;

const DAY: i64 = 86_400_000;

/// A bucket with three files of this phone, of which `gone` was deleted from the backup on another device.
struct Two {
    c: Cloud,
    kept: BackupSource,
    gone: BackupSource,
    other: BackupSource,
    gone_id: String,
    /// The marker as the other device left it, and the segment that holds its tombstone.
    marker: Vec<u8>,
    tombstones: String,
}

/// Stores a segment of `lines` under the number `seq`, as a writer of format 2 does: the first line, then one line each.
/// Answers the object's name.
fn put_lines(c: &Cloud, seq: u32, lines: &[String]) -> String {
    let name = format!("{:032x}", 0xd0_u32 + seq);
    let mut plain = String::from_utf8(entry::segment(seq, &[], &[])).unwrap().trim_end_matches('\n').to_owned();
    for l in lines {
        plain.push('\n');
        plain.push_str(l);
    }
    let sealed = gcb_core::container::seal(&c.master, KIND_INDEX, &segment_id_hex(&name).unwrap(), plain.as_bytes(), None).unwrap();
    c.bucket.put(&format!("x/{name}"), &sealed);
    format!("x/{name}")
}

fn del(id: &str, at: i64, pa: i64) -> String {
    format!("{{\"v\":2,\"k\":\"del\",\"id\":\"{id}\",\"at\":{at},\"pa\":{pa}}}")
}

fn two() -> Two {
    let c = Cloud::new();
    let (kept, gone, other) = (c.phone.add(1, 900), c.phone.add(2, 700), c.phone.add(3, 500));
    let r = c.run(&c.target(), &[kept.clone(), gone.clone(), other.clone()]);
    assert_eq!((r.end, r.copied), (BackupEnd::Complete, 3));
    let gone_id = c.id_of(&gone);
    let written = c.index_entries().into_iter().find(|e| e.id == gone_id).unwrap();
    let max = c.index().read().unwrap().max_seq;
    // Another device: the marker raised to 2 first, then the tombstone, later than the entry and held for 30 days.
    let at = written.at_ms + 60_000;
    let marker = repo::repo_json_of(&c.code, 2, Some(at)).unwrap();
    c.bucket.put("repo.json", &marker);
    let tombstones = put_lines(&c, max + 1, &[del(&gone_id, at, at + 30 * DAY)]);
    c.bucket.clear_requests();
    Two { c, kept, gone, other, gone_id, marker, tombstones }
}

impl Two {
    fn all(&self) -> Vec<BackupSource> {
        vec![self.kept.clone(), self.gone.clone(), self.other.clone()]
    }

    /// A run of a phone that lost its ledger (or a new phone with the same files).
    fn run_without_ledger(&self) -> (BackupResult, Arc<MemoryLedger>) {
        let ledger = Arc::new(MemoryLedger::new());
        self.c.new_run();
        let r = self.c.engine_with(ledger.clone()).run(&self.c.target(), &self.all(), &NoControl, &NoNotes, &self.c.cancel()).unwrap();
        (r, ledger)
    }

    fn writes_naming_gone(&self) -> usize {
        self.c.bucket.requests().iter().filter(|s| matches!(s.method, Method::Put | Method::Post) && s.key.contains(&self.gone_id)).count()
    }

    fn library(&self) -> LibraryIndex {
        let rig = LibRig { bucket: self.c.bucket.clone(), master: self.c.master, code: self.c.code, ..LibRig::new() };
        let reader = rig.reader();
        let cache = Arc::new(SegmentCache::new(Arc::new(MemStore::new()), &reader.stamp, Arc::new(NoLog)));
        LibraryIndex::new(reader, cache, Marks::None, Arc::new(ManualClock::new(self.c.clock.now_ms())), Arc::new(NoLog))
    }
}

#[test]
fn the_writers_index_names_a_deleted_id_as_deleted_and_not_as_an_entry() {
    let t = two();
    let read = t.c.index().read().unwrap();
    let mut live: Vec<String> = read.entries.iter().map(|e| e.id.clone()).collect();
    live.sort();
    let mut want = vec![t.c.id_of(&t.kept), t.c.id_of(&t.other)];
    want.sort();
    assert_eq!(live, want, "the entries of the live ids only");
    assert_eq!(read.deleted.len(), 1);
    assert_eq!(read.deleted[0].tombstone.id, t.gone_id);
    assert_eq!(read.deleted[0].entry.as_ref().map(|e| e.id.as_str()), Some(t.gone_id.as_str()), "the entry it had is kept with the deletion");
    assert!(read.raises_marker);
    assert_eq!((read.unreadable, read.gaps.len(), read.bad_lines, read.newer, read.damaged_tombstones), (0, 0, 0, 0, 0));
}

#[test]
fn the_library_has_no_row_copy_or_holder_for_a_deleted_id() {
    let t = two();
    // One more deleted id, which was a copy of a live file: the same folder and name as `kept`, and the hash of `other`.
    let entries = t.c.index_entries();
    let kept = entries.iter().find(|e| e.id == t.c.id_of(&t.kept)).unwrap();
    let other = entries.iter().find(|e| e.id == t.c.id_of(&t.other)).unwrap();
    let copy = CloudEntry { id: "5e".repeat(32), sha256: other.sha256.clone(), at_ms: kept.at_ms - 5, ..kept.clone() };
    let max = t.c.index().read().unwrap().max_seq;
    put_lines(&t.c, max + 1, &[copy.to_json(true), del(&copy.id, kept.at_ms + 1, kept.at_ms + 2)]);
    let idx = t.library();
    let Visit::Done { rows, health, .. } = idx.visit(false, &|_, _| {}, None) else { panic!("the list of a format 2 bucket is read") };
    assert_eq!((rows.size(), rows.entry_count()), (2, 2), "two live files, and no older copy");
    for gone in [&t.gone_id, &copy.id] {
        assert_eq!(rows.index_of(gone), -1, "no row");
        assert!(idx.entry(gone).is_none(), "no entry");
        assert!(idx.older_copies(gone).is_empty());
    }
    for live in [&t.kept, &t.other] {
        let row = rows.index_of(&t.c.id_of(live));
        assert!(row >= 0);
        assert_eq!(rows.older_count(row as u32), 0, "a deleted id is not a copy of a live one");
    }
    // Holders: only live ids, so a file with a deleted id's bytes is uploaded, never recorded against an object that goes.
    let contents = idx.contents().unwrap();
    let holders = |e: &CloudEntry| contents.holders(e.sha256.as_deref().unwrap()).into_iter().map(|(id, _)| id).collect::<Vec<_>>();
    let gone_entry = t.c.index().read().unwrap().deleted.into_iter().find(|d| d.tombstone.id == t.gone_id).unwrap().entry.unwrap();
    assert!(holders(&gone_entry).is_empty());
    assert_eq!(holders(other), vec![other.id.clone()]);
    let deleted = idx.deleted().unwrap();
    let mut ids: Vec<String> = deleted.keys().cloned().collect();
    ids.sort();
    let mut want = vec![copy.id.clone(), t.gone_id.clone()];
    want.sort();
    assert_eq!(ids, want, "the list says which ids were deleted");
    assert!(!health.damaged() && health.damaged_deletes == 0);
    // Offline, from the saved copies alone: the same rows.
    let saved = idx.saved().unwrap();
    assert_eq!((saved.rows.size(), saved.rows.index_of(&t.gone_id), saved.rows.index_of(&copy.id)), (2, -1, -1));
}

#[test]
fn a_run_never_uploads_a_deleted_file_again_or_writes_it_back_into_the_list() {
    let t = two();
    let segments = t.c.segments();
    // A lost ledger: every file is looked for. The two live ones are found; the deleted one is left out, not found again.
    let (r, ledger) = t.run_without_ledger();
    assert_eq!((r.end, r.copied, r.failed), (BackupEnd::Complete, 0, 0));
    assert_eq!(r.already_there, 2, "the live files are found; the deleted one is not counted as there");
    assert_eq!(t.writes_naming_gone(), 0, "nothing of the deleted id is written");
    assert!(ledger.row(&t.c.target_id, &t.gone.key).is_none(), "and it is not recorded as backed up");
    assert!(ledger.row(&t.c.target_id, &t.kept.key).is_some());
    assert_eq!(t.c.segments(), segments, "no segment was added: no entry for it, found or rebuilt from its object");
    assert_eq!(t.c.journal_count(), 0);
    // This phone's own ledger still has its row, and the purge took the object: the file is not queued as lost and sent.
    t.c.bucket.remove(&format!("o/{}", t.gone_id));
    t.c.bucket.remove(&format!("t/{}", t.gone_id));
    t.c.later(8 * DAY);
    t.c.bucket.clear_requests();
    t.c.new_run();
    let r = t.c.run(&t.c.target(), &t.all());
    assert_eq!((r.end, r.copied, r.lost), (BackupEnd::Complete, 0, 0), "a deleted id whose object is gone is no loss");
    assert_eq!(t.writes_naming_gone(), 0);
    assert!(t.c.bucket.get(&format!("o/{}", t.gone_id)).is_none());
    // And with no ledger again, now that the object is gone.
    t.c.bucket.clear_requests();
    let (r, _) = t.run_without_ledger();
    assert_eq!((r.end, r.copied), (BackupEnd::Complete, 0));
    assert_eq!(t.writes_naming_gone(), 0);
    let read = t.c.index().read().unwrap();
    assert!(read.entries.iter().all(|e| e.id != t.gone_id) && read.deleted.iter().any(|d| d.tombstone.id == t.gone_id), "still deleted after three runs");
}

#[test]
fn the_check_of_the_bucket_never_adopts_the_object_of_a_deleted_id() {
    let t = two();
    // The list lost the segment that named the files; the tombstone's segment is still there.
    for k in t.c.segments().into_iter().filter(|k| *k != t.tombstones) {
        t.c.bucket.remove(&k);
    }
    t.c.later(8 * DAY);
    t.c.new_run();
    let r = t.c.run(&t.c.target(), &[]);
    assert_eq!(r.end, BackupEnd::Complete);
    let read = t.c.index().read().unwrap();
    let mut adopted: Vec<&str> = read.entries.iter().filter(|e| e.rebuilt).map(|e| e.id.as_str()).collect();
    adopted.sort_unstable();
    let mut want = vec![t.c.id_of(&t.kept), t.c.id_of(&t.other)];
    want.sort();
    assert_eq!(adopted, want, "the two live objects are named again from their own blocks, the deleted one is not");
    assert_eq!(read.deleted.len(), 1);
    assert!(read.deleted[0].entry.is_none(), "nothing names the deleted id but its tombstone");
}

#[test]
fn a_marker_of_2_is_this_repository_to_a_run_a_setup_and_the_library() {
    let t = two();
    let code = CloudCode::of_secret(&t.c.code);
    let s3 = t.c.client();
    assert_eq!(cloud_setup::probe(&s3), Probe::Existing { check: repo::check(&t.c.code) });
    assert!(matches!(cloud_setup::open(&s3, &code), Opened::Ok(m) if m[..] == t.c.master[..]));
    assert_eq!(cloud_setup::create(&s3, &code, &t.c.master, &|| true), Created::Done, "this very repository, not an occupied folder");
    assert_eq!(cloud_setup::write_marker(&s3, &code, &t.c.master, &|| true), Created::Done);
    let (r, _) = t.run_without_ledger();
    assert_eq!(r.end, BackupEnd::Complete);
    assert!(matches!(t.library().visit(false, &|_, _| {}, None), Visit::Done { .. }));
    assert_eq!(t.c.bucket.count(Method::Put, "repo.json"), 0, "a good 2 is left as it is");
    assert_eq!(t.c.bucket.get("repo.json").unwrap(), t.marker);
    assert_eq!(t.c.state().format(), 2, "this device keeps the highest version it saw");
}

#[test]
fn a_marker_above_2_is_refused_everywhere_and_never_written_over() {
    let t = two();
    let three = format!("{{\"gcb\":3,\"check\":\"{}\"}}", repo::check(&t.c.code)).into_bytes();
    t.c.bucket.put("repo.json", &three);
    let code = CloudCode::of_secret(&t.c.code);
    let s3 = t.c.client();
    assert_eq!(cloud_setup::probe(&s3), Probe::Failed(Some(CloudWhy::NewerFormat)));
    assert_eq!(cloud_setup::create(&s3, &code, &t.c.master, &|| true), Created::Failed(Some(CloudWhy::NewerFormat)));
    assert_eq!(cloud_setup::write_marker(&s3, &code, &t.c.master, &|| true), Created::Failed(Some(CloudWhy::NewerFormat)));
    let (r, _) = t.run_without_ledger();
    assert_eq!(r.end, BackupEnd::Cloud(CloudWhy::NewerFormat));
    assert!(matches!(t.library().visit(false, &|_, _| {}, None), Visit::Refused(CloudWhy::NewerFormat)));
    assert!(t.c.bucket.requests().iter().all(|s| !matches!(s.method, Method::Put | Method::Post | Method::Delete)), "nothing is written");
    assert_eq!(t.c.bucket.get("repo.json").unwrap(), three);
    assert_eq!(t.c.state().format(), 1, "a version this build does not know is not kept as seen: still the 1 of the first run");
}

fn version_of(c: &Cloud) -> (i32, bool) {
    let r = repo::parse_repo(&c.bucket.get("repo.json").unwrap()).unwrap();
    (r.version, r.is_for(&c.code))
}

#[test]
fn a_run_that_repairs_the_marker_never_lowers_it() {
    // The list holds a line of format 2: a missing marker, a damaged one, and one that is another code's, are written as 2.
    for damage in [None, Some(&b"damaged"[..]), Some(&br#"{"gcb":1,"check":"another"}"#[..])] {
        let t = two();
        match damage {
            None => t.c.bucket.remove("repo.json"),
            Some(text) => t.c.bucket.put("repo.json", text),
        }
        let (r, _) = t.run_without_ledger();
        assert_eq!(r.end, BackupEnd::Complete);
        assert_eq!(version_of(&t.c), (2, true), "{damage:?}");
        assert_eq!(t.c.state().format(), 2);
    }
    // No such line, and a damaged marker whose text still says 2: 2.
    let c = Cloud::new();
    c.bucket.put("repo.json", br#"{"gcb":"2"}"#);
    assert_eq!(c.run(&c.target(), &[c.phone.add(1, 300)]).end, BackupEnd::Complete);
    assert_eq!(version_of(&c), (2, true));
    // No such line and no marker, on a device that saw the marker say 2 before: 2.
    let c = Cloud::new();
    c.state().saw_format(2).unwrap();
    c.bucket.remove("repo.json");
    assert_eq!(c.run(&c.target(), &[c.phone.add(1, 300)]).end, BackupEnd::Complete);
    assert_eq!(version_of(&c), (2, true));
    // No part of it says 2: the marker of version 1, byte for byte as a setup writes it.
    let c = Cloud::new();
    c.bucket.remove("repo.json");
    assert_eq!(c.run(&c.target(), &[c.phone.add(1, 300)]).end, BackupEnd::Complete);
    assert_eq!(c.bucket.get("repo.json").unwrap(), repo::repo_json(&c.code));
    assert_eq!(c.state().format(), 1);
}

#[test]
fn a_setup_that_writes_the_marker_again_reads_the_list_first_and_never_lowers_it() {
    let t = two();
    let code = CloudCode::of_secret(&t.c.code);
    for damage in [None, Some(&b"damaged"[..])] {
        match damage {
            None => t.c.bucket.remove("repo.json"),
            Some(text) => t.c.bucket.put("repo.json", text),
        }
        assert_eq!(cloud_setup::probe(&t.c.client()), Probe::Partial);
        assert_eq!(cloud_setup::write_marker(&t.c.client(), &code, &t.c.master, &|| true), Created::Done);
        assert_eq!(version_of(&t.c), (2, true), "{damage:?}: the list holds a deletion");
    }
    // A list that cannot be read: nothing is written on a guess.
    t.c.bucket.remove("repo.json");
    t.c.bucket.inject(1000, gcb_engine::testkit::Fault::status(500, "InternalError"), |s| s.method == Method::Get && s.key.starts_with("x/") && !s.has("list-type"));
    assert!(matches!(cloud_setup::write_marker(&t.c.client(), &code, &t.c.master, &|| true), Created::Failed(_)));
    assert!(t.c.bucket.get("repo.json").is_none());
    // A list of version 1 lines only: version 1, byte for byte; and a damaged marker that says 2 stays 2.
    let c = Cloud::new();
    let code = CloudCode::of_secret(&c.code);
    assert_eq!(c.run(&c.target(), &[c.phone.add(1, 300)]).end, BackupEnd::Complete);
    c.bucket.remove("repo.json");
    assert_eq!(cloud_setup::write_marker(&c.client(), &code, &c.master, &|| true), Created::Done);
    assert_eq!(c.bucket.get("repo.json").unwrap(), repo::repo_json(&c.code));
    c.bucket.put("repo.json", br#"{'gcb': 2}"#);
    assert_eq!(cloud_setup::write_marker(&c.client(), &code, &c.master, &|| true), Created::Done);
    assert_eq!(version_of(&c), (2, true));
}
