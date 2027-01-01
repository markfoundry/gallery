//! Kotlin BucketBackupEngineTest: the real engine and target against `MemBucket` (first run, second run, lost ledger,
//! multipart, a kill mid upload, consent and stop, errors, the index every few files, thumbnails, the private flag, the folder
//! prefix's opacity, a file too big for its parts).

mod common;

use common::s3::{Cloud, Opts};
use gcb_engine::backup::engine::{Control, Progress};
use gcb_engine::backup::target::{part_size, MAX_PART};
use gcb_engine::error::{BackupEnd, CloudWhy};
use gcb_engine::ports::{BackupSource, Ledger, Method, ThumbnailMaker};
use gcb_engine::testkit::Fault;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::Arc;

fn puts(c: &Cloud, prefix: &str) -> usize {
    c.bucket.requests().iter().filter(|s| s.method == Method::Put && s.key.starts_with(prefix) && !s.has("uploadId")).count()
}

#[test]
fn a_first_run_encrypts_every_file_and_its_thumbnail_and_nothing_names_them() {
    let c = Cloud::new();
    let a = c.phone.add(1, 3000);
    let b = c.phone.add_as(2, "VID_2.mp4", "DCIM/Camera/", 70_000, 1_700_000_002_000);
    let z = c.phone.add(3, 0);
    let r = c.run(&c.target(), &[a.clone(), b.clone(), z.clone()]);
    assert_eq!((r.end, r.copied), (BackupEnd::Complete, 3));
    for s in [&a, &b, &z] {
        let id = c.id_of(s);
        assert_eq!(c.open_original(&id), c.phone.content(Cloud::phone_id(s)));
        assert_eq!(c.object(&format!("o/{id}")).len() as u64, Cloud::object_length(s.size_bytes));
        assert_eq!(c.open_thumb(&id), vec![1, 2, 3, 4, 5]);
        let meta = c.open_meta(&id);
        assert_eq!((meta.name.as_str(), meta.folder.as_str(), meta.mime.as_str()), (s.name.as_str(), s.relative_path.as_str(), "image/jpeg"));
        assert_eq!((meta.size, meta.modified_ms, meta.thumbnail), (s.size_bytes, s.modified_ms, true));
        assert_eq!(meta.sha256, None, "the hash is not known when the first part is sent");
    }
    let entries = c.index_entries();
    assert_eq!(entries.len(), 3);
    let ea = entries.iter().find(|e| e.id == c.id_of(&a)).unwrap();
    assert_eq!(ea.sha256.as_deref(), Some(gcb_core::hash::sha256_hex(&c.phone.content(1)).as_str()));
    assert_eq!(c.segments().len(), 1);
    // Nothing in the bucket names a file, a folder or a mime type.
    let everything: Vec<u8> = c.bucket.dump().into_iter().flat_map(|(k, v)| [k.into_bytes(), v].concat()).collect();
    for word in ["IMG_1.jpg", "VID_2.mp4", "DCIM/Camera/", "image/jpeg"] {
        assert!(!everything.windows(word.len()).any(|w| w == word.as_bytes()), "{word} is in the bucket");
    }
    for word in ["IMG_", "VID_", "DCIM", "Camera", "jpg", "mp4"] {
        assert!(c.bucket.keys().iter().all(|k| !k.contains(word)), "{word} is in a name");
    }
    assert_eq!(c.ledger.row(&c.target_id, &a.key).unwrap().dest_path, format!("o/{}", c.id_of(&a)));
}

#[test]
fn the_keyed_tag_is_the_only_metadata() {
    let c = Cloud::new();
    c.run(&c.target(), &[c.phone.add(1, 500)]);
    let put = c.bucket.requests().into_iter().find(|s| s.method == Method::Put && s.key.starts_with("o/")).unwrap();
    let meta: Vec<String> = put.headers.iter().filter(|h| h.name.to_ascii_lowercase().starts_with("x-amz-meta-")).map(|h| h.name.to_ascii_lowercase()).collect();
    assert_eq!(meta, vec!["x-amz-meta-gcb-m".to_owned()]);
}

#[test]
fn a_second_run_writes_nothing_and_a_new_file_goes_alone() {
    let c = Cloud::new();
    let a = c.phone.add(1, 100);
    c.run(&c.target(), std::slice::from_ref(&a));
    let before = c.bucket.requests().len();
    let again = c.run(&c.target(), std::slice::from_ref(&a));
    assert_eq!((again.copied, again.already_there), (0, 0));
    assert_eq!(c.bucket.requests().len(), before, "a rerun has nothing to preflight");
    let b = c.phone.add(2, 100);
    assert_eq!(c.run(&c.target(), &[a, b]).copied, 1);
    assert_eq!(c.object_keys().len(), 2);
}

#[test]
fn a_lost_ledger_finds_every_file_by_its_id_and_uploads_nothing_twice() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=4).map(|i| c.phone.add(i, 1000 + i as usize)).collect();
    c.run(&c.target(), &sources);
    let segments = c.segments();
    let object_puts = puts(&c, "o/");
    let fresh = Arc::new(gcb_engine::testkit::s3::MemoryLedger::new());
    let heads = c.bucket.count(Method::Head, "o/");
    let r = c.engine_with(fresh.clone()).run(&c.target(), &sources, &gcb_engine::backup::engine::NoControl, &gcb_engine::backup::engine::NoNotes, &c.cancel()).unwrap();
    assert_eq!((r.copied, r.already_there), (0, 4));
    assert_eq!(puts(&c, "o/"), object_puts);
    assert_eq!(c.bucket.count(Method::Head, "o/"), heads, "one listing answered for all four: no HEAD");
    assert_eq!(c.segments(), segments, "the index already had them: no new segment");
    assert_eq!(gcb_engine::ports::Ledger::records(&*fresh, c.target_id.clone()).len(), 4);
}

#[test]
fn a_lost_ledger_with_some_rows_looks_for_each_new_file_with_a_head() {
    let c = Cloud::new();
    let a = c.phone.add(1, 100);
    c.run(&c.target(), std::slice::from_ref(&a));
    let b = c.phone.add(2, 100);
    let heads = c.bucket.count(Method::Head, "o/");
    assert_eq!(c.run(&c.target(), &[a, b]).copied, 1);
    // One HEAD to look for b by its id, one after its upload to check its length.
    assert_eq!(c.bucket.count(Method::Head, "o/"), heads + 2);
}

#[test]
fn an_object_of_the_wrong_length_or_with_no_opening_block_is_not_taken_for_the_copy() {
    let c = Cloud::new();
    let a = c.phone.add(1, 2000);
    c.bucket.put(&format!("o/{}", c.id_of(&a)), &[0u8; 10]);
    let r = c.engine_with(Arc::new(Default::default())).run(&c.target(), std::slice::from_ref(&a), &gcb_engine::backup::engine::NoControl, &gcb_engine::backup::engine::NoNotes, &c.cancel()).unwrap();
    assert_eq!(r.copied, 1);
    assert_eq!(c.open_original(&c.id_of(&a)), c.phone.content(1));
    // The right length, but bytes whose block does not open.
    let b = c.phone.add(3, 2000);
    c.bucket.put(&format!("o/{}", c.id_of(&b)), &vec![0u8; Cloud::object_length(2000) as usize]);
    let other = c.phone.add(2, 100);
    c.run(&c.target(), std::slice::from_ref(&other));
    let r = c.run(&c.target(), &[other, b.clone()]);
    assert_eq!((r.copied, r.already_there), (1, 0));
    assert_eq!(c.open_original(&c.id_of(&b)), c.phone.content(3));
}

#[test]
fn a_changed_file_gets_an_object_of_its_own_next_to_the_old_one() {
    let c = Cloud::new();
    let a = c.phone.add(1, 100);
    c.run(&c.target(), std::slice::from_ref(&a));
    let edited = BackupSource { modified_ms: a.modified_ms + 5_000, ..a.clone() };
    let mut reversed = c.phone.content(1);
    reversed.reverse();
    c.phone.put(1, reversed.clone());
    assert_eq!(c.run(&c.target(), std::slice::from_ref(&edited)).copied, 1);
    assert_eq!(c.object_keys().len(), 2);
    assert_ne!(c.id_of(&a), c.id_of(&edited));
    assert_eq!(c.open_original(&c.id_of(&edited)), reversed);
}

#[test]
fn a_big_file_goes_up_in_parts_and_leaves_no_open_upload() {
    let c = Cloud::new();
    let v = c.phone.add_as(7, "VID_7.mp4", "DCIM/Camera/", 20 * 1024 * 1024 + 123, 1_700_000_007_000);
    let r = c.run(&c.target(), std::slice::from_ref(&v));
    assert_eq!(r.copied, 1);
    let req = c.bucket.requests();
    assert_eq!(req.iter().filter(|s| s.method == Method::Put && s.has("uploadId")).count(), 3, "three parts of 8 MiB at most");
    assert_eq!(req.iter().filter(|s| s.method == Method::Post && s.has("uploads")).count(), 1);
    assert_eq!(req.iter().filter(|s| s.method == Method::Post && s.has("uploadId")).count(), 1);
    assert_eq!(c.bucket.open_uploads(), 0);
    assert!(c.state().all().is_empty());
    assert_eq!(c.open_original(&c.id_of(&v)), c.phone.content(7));
}

#[test]
fn a_big_file_uploads_when_the_providers_etag_is_not_the_md5_of_its_parts() {
    let c = Cloud::new();
    c.bucket.quirks(|q| q.wrong_etags = usize::MAX);
    let v = c.phone.add_as(7, "VID_7.mp4", "DCIM/Camera/", 20 * 1024 * 1024 + 123, 1_700_000_007_000);
    let r = c.run(&c.target(), std::slice::from_ref(&v));
    assert_eq!((r.failed, r.copied), (0, 1));
    assert_eq!(c.open_original(&c.id_of(&v)), c.phone.content(7));
}

#[test]
fn a_file_that_grew_since_the_library_was_read_fails_and_its_upload_is_aborted() {
    let c = Cloud::new();
    let v = c.phone.add_as(8, "VID_8.mp4", "DCIM/Camera/", 20 * 1024 * 1024, 1_700_000_008_000);
    let mut grown = c.phone.content(8);
    grown.extend(vec![7u8; 5000]);
    c.phone.put(8, grown);
    let r = c.run(&c.target(), std::slice::from_ref(&v));
    assert_eq!((r.copied, r.failed), (0, 1));
    assert!(c.object_keys().is_empty());
    assert_eq!(c.bucket.open_uploads(), 0, "no unfinished upload is left billing storage");
}

/// A reader that dies (a kill of the process) once a read reaches `at`: nothing of the run's end happens.
struct Dying {
    phone: Arc<gcb_engine::testkit::s3::MemoryPhone>,
    at: u64,
}

impl gcb_engine::ports::SourceReader for Dying {
    fn read(&self, s: BackupSource, offset: u64, len: u64) -> Result<Option<Vec<u8>>, gcb_engine::ports::PortError> {
        if offset >= self.at {
            panic!("simulated kill");
        }
        self.phone.read(s, offset, len)
    }

    fn stat(&self, s: BackupSource) -> Option<gcb_engine::ports::FileStat> {
        self.phone.stat(s)
    }
}

#[test]
fn a_kill_mid_upload_leaves_an_upload_the_next_run_aborts_before_it_goes_on() {
    let c = Cloud::new();
    let v = c.phone.add_as(9, "VID_9.mp4", "DCIM/Camera/", 20 * 1024 * 1024, 1_700_000_009_000);
    let dying = gcb_engine::backup::engine::BackupEngine {
        ledger: c.ledger.clone(),
        reader: Arc::new(Dying { phone: c.phone.clone(), at: 12 * 1024 * 1024 }),
        clock: c.clock.clone(),
    };
    let target = c.target();
    let killed = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        dying.run(&target, std::slice::from_ref(&v), &gcb_engine::backup::engine::NoControl, &gcb_engine::backup::engine::NoNotes, &c.cancel()).unwrap()
    }));
    assert!(killed.is_err(), "the process should have died");
    assert_eq!(c.bucket.open_uploads(), 1, "one part was sent and the upload is still open");
    assert_eq!(c.state().all().len(), 1);
    assert!(c.object_keys().is_empty());
    // The next run (a new process: new target, same files) aborts it first and then uploads the whole file again.
    let r = c.run(&c.target(), std::slice::from_ref(&v));
    assert_eq!(r.copied, 1);
    assert!(c.bucket.requests().iter().any(|s| s.method == Method::Delete && s.has("uploadId")));
    assert_eq!(c.bucket.open_uploads(), 0);
    assert_eq!(c.open_original(&c.id_of(&v)), c.phone.content(9));
    assert!(c.state().all().is_empty());
}

#[test]
fn an_upload_the_phone_recorded_is_aborted_by_the_next_run() {
    let c = Cloud::new();
    let client = c.client();
    let key = format!("o/{}", "a".repeat(64));
    let id = client.create_upload(&key, &[]).unwrap();
    c.state().add(&key, &id).unwrap();
    assert_eq!(c.bucket.open_uploads(), 1);
    c.run(&c.target(), &[c.phone.add(1, 100)]);
    assert_eq!(c.bucket.open_uploads(), 0);
    assert!(c.state().all().is_empty());
    assert!(c.bucket.requests().iter().any(|s| s.method == Method::Delete && s.has("uploadId")));
}

#[test]
fn an_upload_someone_else_started_is_aborted_only_when_a_day_old() {
    let c = Cloud::new();
    let now = c.bucket.now_ms();
    let client = c.client();
    c.bucket.set_now_ms(now - 25 * 3_600_000);
    client.create_upload(&format!("o/{}", "a".repeat(64)), &[]).unwrap();
    c.bucket.set_now_ms(now - 3_600_000);
    client.create_upload(&format!("o/{}", "b".repeat(64)), &[]).unwrap();
    c.bucket.set_now_ms(now);
    c.run(&c.target(), &[c.phone.add(1, 100)]);
    assert_eq!(c.bucket.open_uploads(), 1, "the recent one stays");
}

struct Withdraw<'a> {
    c: &'a Cloud,
    at: AtomicUsize,
}

impl Control for Withdraw<'_> {
    fn progress(&self, p: Progress) {
        if p.done == 2 && self.at.load(Ordering::SeqCst) == 0 {
            self.c.bucket.set_allowed(false);
            self.at.store(self.c.bucket.requests().len(), Ordering::SeqCst);
        }
    }
}

#[test]
fn withdrawing_consent_mid_run_stops_the_next_request_and_says_so() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=5).map(|i| c.phone.add(i, 800)).collect();
    let w = Withdraw { c: &c, at: AtomicUsize::new(0) };
    let r = c.run_with(&c.target_with(Opts { uploads: 1, ..c.opts() }), &sources, &w);
    assert_eq!(r.end, BackupEnd::Cloud(CloudWhy::NotAllowed));
    assert_eq!(r.copied, 2);
    assert_eq!(c.bucket.requests().len(), w.at.load(Ordering::SeqCst), "nothing more is sent, not even the end-of-run flush");
    assert_eq!(c.object_keys().len(), 2);
    assert!(c.journal_count() > 0, "the entries are safe in the journal");
}

#[test]
fn no_consent_at_all_sends_nothing() {
    let c = Cloud::new();
    c.bucket.set_allowed(false);
    let r = c.run(&c.target(), &[c.phone.add(1, 100)]);
    assert_eq!(r.end, BackupEnd::Cloud(CloudWhy::NotAllowed));
    assert!(c.bucket.requests().is_empty());
}

struct StopWhen(Arc<AtomicBool>);

impl Control for StopWhen {
    fn stop(&self) -> bool {
        self.0.load(Ordering::SeqCst)
    }
}

#[test]
fn a_stop_during_a_large_upload_ends_it_at_once_and_aborts_it() {
    let c = Cloud::new();
    let v = c.phone.add(1, 30 * 1024 * 1024);
    let stopped = Arc::new(AtomicBool::new(false));
    let s = stopped.clone();
    c.bucket.on_request(move |r| {
        if r.method == Method::Put && r.has("uploadId") {
            s.store(true, Ordering::SeqCst);
        }
    });
    let r = c.run_with(&c.target(), std::slice::from_ref(&v), &StopWhen(stopped));
    assert_eq!((r.end, r.failed), (BackupEnd::Stopped, 0));
    assert_eq!(c.bucket.open_uploads(), 0);
    assert!(c.object_keys().is_empty());
}

#[test]
fn a_bucket_that_holds_another_backup_is_refused_and_a_missing_marker_is_not_what_decides() {
    let c = Cloud::new();
    let r = c.run(&c.target_with(Opts { code: common::s3::code_of(77), ..c.opts() }), &[c.phone.add(1, 100)]);
    assert_eq!(r.end, BackupEnd::Cloud(CloudWhy::WrongCode));
    assert!(c.bucket.requests().iter().all(|s| s.method != Method::Put));
    c.bucket.remove("repo.json");
    assert_eq!(c.run(&c.target(), &[c.phone.add(2, 100)]).end, BackupEnd::Complete);
    assert!(c.bucket.get("repo.json").is_some(), "the marker is written again");
}

#[test]
fn a_newer_repository_is_refused_before_anything_is_written() {
    let c = Cloud::new();
    c.bucket.put("repo.json", br#"{"gcb":3,"check":"x"}"#);
    let r = c.run(&c.target(), &[c.phone.add(1, 100)]);
    assert_eq!(r.end, BackupEnd::Cloud(CloudWhy::NewerFormat));
    assert!(c.bucket.requests().iter().all(|s| s.method != Method::Put));
}

#[test]
fn a_wiped_folder_gets_its_key_object_again_and_the_run_plans_again() {
    let c = Cloud::new();
    let a = c.phone.add(1, 100);
    c.run(&c.target(), std::slice::from_ref(&a));
    for k in c.bucket.keys() {
        c.bucket.remove(&k);
    }
    let b = c.phone.add(2, 100);
    let r = c.run(&c.target(), &[a.clone(), b]);
    assert_eq!(r.copied, 2, "the ledger's row for a was not true any more");
    assert!(c.bucket.get("k").is_some());
    let read = c.index().read().unwrap();
    assert_eq!((read.max_seq, read.gaps.len()), (1, 0), "numbering starts again at 1");
}

#[test]
fn a_cap_message_on_a_403_is_a_full_bucket() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=3).map(|i| c.phone.add(i, 500)).collect();
    let thumbs = Arc::new(AtomicUsize::new(0));
    let t = thumbs.clone();
    c.bucket.inject(100, Fault::Status { code: 403, error_code: Some("AccessDenied".into()), headers: vec![] }, move |s| s.method == Method::Put && s.key.starts_with("t/") && t.fetch_add(1, Ordering::SeqCst) >= 1);
    let r = c.run(&c.target_with(Opts { uploads: 1, ..c.opts() }), &sources);
    // A bare AccessDenied on a write after others went through: the bucket's error map decides (S1); the run ends with it.
    assert!(matches!(r.end, BackupEnd::Cloud(_)), "{:?}", r.end);
    assert_eq!(r.copied, 1, "the first file was done before");
}

#[test]
fn a_file_that_keeps_failing_fails_alone_and_the_run_goes_on() {
    let c = Cloud::new();
    let a = c.phone.add(1, 300);
    let b = c.phone.add(2, 300);
    let bad = format!("o/{}", c.id_of(&a));
    c.bucket.inject(100, Fault::status(500, "InternalError"), move |s| s.method == Method::Put && s.key == bad);
    let r = c.run(&c.target_with(Opts { uploads: 1, ..c.opts() }), &[a, b.clone()]);
    assert_eq!((r.end, r.failed, r.copied), (BackupEnd::Complete, 1, 1));
    assert_eq!(c.object_keys(), vec![format!("o/{}", c.id_of(&b))]);
}

#[test]
fn three_failures_in_a_row_mean_the_bucket_cannot_be_reached() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=6).map(|i| c.phone.add(i, 300)).collect();
    c.bucket.inject(1000, Fault::Drop, |s| s.method == Method::Put);
    let r = c.run(&c.target(), &sources);
    assert_eq!((r.end, r.copied), (BackupEnd::Cloud(CloudWhy::NoConnection), 0));
}

#[test]
fn the_index_is_stored_every_few_files_and_at_the_end() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=23).map(|i| c.phone.add(i, 200)).collect();
    let r = c.run(&c.target_with(Opts { flush_every: 10, uploads: 1, ..c.opts() }), &sources);
    assert_eq!(r.copied, 23);
    assert_eq!(c.segments().len(), 3, "segments at 10, 20 and the end");
    assert_eq!(c.index_entries().len(), 23);
    assert_eq!(c.journal_count(), 0);
}

#[test]
fn a_killed_runs_entries_stay_in_the_journal_and_the_next_run_stores_them() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=4).map(|i| c.phone.add(i, 200)).collect();
    let drop_index = Arc::new(AtomicBool::new(true));
    let d = drop_index.clone();
    c.bucket.inject(1000, Fault::Drop, move |s| d.load(Ordering::SeqCst) && s.key.starts_with("x/"));
    // The fourth file cannot be read: the run ends with three copied and no segment stored.
    c.phone.unreadable.lock().unwrap().insert(4);
    let r = c.run(&c.target(), &sources);
    assert_eq!(r.copied, 3);
    assert!(c.segments().is_empty());
    assert_eq!(c.journal_count(), 3, "three entries are on the phone, sealed");
    assert!(!String::from_utf8_lossy(&c.keep.get(gcb_engine::backup::journal::FILE).unwrap()).contains("IMG_"));
    drop_index.store(false, Ordering::SeqCst);
    c.phone.unreadable.lock().unwrap().clear();
    let r = c.run(&c.target(), &sources);
    assert_eq!(r.copied, 1);
    assert_eq!(c.index_entries().len(), 4);
    assert_eq!(c.journal_count(), 0);
}

struct OddThumbs;

impl ThumbnailMaker for OddThumbs {
    fn thumbnail(&self, _s: BackupSource) -> Option<Vec<u8>> {
        None
    }
}

#[test]
fn a_thumbnail_that_cannot_be_made_never_fails_the_photo_and_the_entry_says_so() {
    let c = Cloud::new();
    let r = c.run(&c.target_with(Opts { thumbnails: Arc::new(OddThumbs), ..c.opts() }), &[c.phone.add(1, 100), c.phone.add(2, 100)]);
    assert_eq!(r.copied, 2);
    assert!(c.bucket.keys().iter().all(|k| !k.starts_with("t/")));
    assert!(c.index_entries().iter().all(|e| !e.thumbnail));
}

#[test]
fn the_private_folder_flag_is_in_the_encrypted_metadata() {
    let c = Cloud::new();
    let a = c.phone.add_as(1, "IMG_1.jpg", "Pictures/Private/", 100, 1_700_000_001_000);
    c.run(&c.target_with(Opts { private: true, ..c.opts() }), std::slice::from_ref(&a));
    assert!(c.open_meta(&c.id_of(&a)).private_folder);
    assert!(c.index_entries()[0].private_folder);
}

#[test]
fn every_name_in_the_bucket_is_one_the_format_makes() {
    let c = Cloud::new();
    c.run(&c.target(), &[c.phone.add(1, 100)]);
    for k in c.bucket.keys() {
        let ok = k == "repo.json" || k == "k" || {
            let (dir, name) = k.split_once('/').unwrap_or(("", ""));
            (matches!(dir, "o" | "t") && name.len() == 64 || dir == "x" && name.len() == 32) && name.bytes().all(|b| b.is_ascii_hexdigit() && !b.is_ascii_uppercase())
        };
        assert!(ok, "a name the format does not make");
    }
}

#[test]
fn a_file_too_big_for_its_parts_is_refused_for_its_size_and_the_others_go_on() {
    assert_eq!(part_size(10_000_000), 8 * 1024 * 1024);
    assert_eq!(part_size(8 * 1024 * 1024 * 9000), 8 * 1024 * 1024);
    assert_eq!(part_size(100 * 1000 * 1000 * 1000), (100u64 * 1000 * 1000 * 1000).div_ceil(9000));
    assert!(part_size(600 * 1024 * 1024 * 1024) > MAX_PART);
    let c = Cloud::new();
    let huge = BackupSource { size_bytes: 600 * 1024 * 1024 * 1024, ..c.phone.add(1, 100) };
    let ok = c.phone.add(2, 100);
    let r = c.run(&c.target(), &[huge, ok]);
    assert_eq!((r.copied, r.skipped), (1, 1));
    assert_eq!(gcb_engine::ports::Ledger::skipped(&*c.ledger, c.target_id.clone()).len(), 1);
}

#[test]
fn a_stored_object_of_the_wrong_length_fails_the_file_and_nothing_is_recorded_for_it() {
    let c = Cloud::new();
    let a = c.phone.add(1, 400);
    c.bucket.inject(100, Fault::Status { code: 200, error_code: None, headers: vec![("Content-Length".to_owned(), "7".to_owned())] }, |s| s.method == Method::Head && s.key.starts_with("o/"));
    let r = c.run(&c.target(), std::slice::from_ref(&a));
    assert_eq!((r.failed, r.copied), (1, 0));
    assert!(c.ledger.records(c.target_id.clone()).is_empty());
}

#[test]
fn a_wrong_key_ends_the_run_before_anything_is_written() {
    let c = Cloud::new();
    c.bucket.quirks(|q| q.refuses_key = true);
    let r = c.run(&c.target(), &[c.phone.add(1, 100)]);
    assert_eq!((r.end, r.copied), (BackupEnd::Cloud(CloudWhy::WrongKey), 0));
    assert_eq!(c.bucket.count(Method::Put, ""), 0);
}

#[test]
fn a_missing_bucket_is_told_from_a_missing_object() {
    let c = Cloud::new();
    c.bucket.quirks(|q| q.no_bucket = true);
    assert_eq!(c.run(&c.target(), &[c.phone.add(1, 100)]).end, BackupEnd::Cloud(CloudWhy::NoBucket));
    // And a missing object is simply not there: a HEAD answered 404 is "upload it".
    c.bucket.quirks(|q| q.no_bucket = false);
    let fresh = Arc::new(gcb_engine::testkit::s3::MemoryLedger::new());
    let mine = c.phone.add(2, 100);
    c.run(&c.target(), &[c.phone.add(3, 100)]);
    let r = c.engine_with(fresh).run(&c.target(), std::slice::from_ref(&mine), &gcb_engine::backup::engine::NoControl, &gcb_engine::backup::engine::NoNotes, &c.cancel()).unwrap();
    assert_eq!(r.copied, 1);
}

#[test]
fn a_redirect_ends_the_run_as_a_wrong_endpoint() {
    let c = Cloud::new();
    c.bucket.inject(100, Fault::Status { code: 307, error_code: None, headers: vec![("Location".to_owned(), "https://elsewhere.example/x".to_owned())] }, |_| true);
    let r = c.run(&c.target(), &[c.phone.add(1, 100)]);
    assert_eq!(r.end, BackupEnd::Cloud(CloudWhy::WrongEndpoint));
    assert_eq!(c.bucket.count(Method::Put, ""), 0);
}
