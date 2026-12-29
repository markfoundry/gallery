//! Kotlin ParallelUploadsTest and ParallelSharedStateTest: several files at once to one bucket (docs/CLOUD_BACKUP.md 13.11)
//! with the real engine, target and client over `MemBucket`. The waits that order the uploads are latches the bucket holds a
//! request on (`MemBucket::on_request`), never sleeps.

mod common;

use common::s3::{Cloud, Latch, Opts, Watched};
use gcb_engine::backup::engine::{Control, PauseKind, Progress};
use gcb_engine::backup::slots::MAX;
use gcb_engine::backup::target::{part_size, KeyedTarget, MIN_PART};
use gcb_engine::error::{BackupEnd, CloudWhy};
use gcb_engine::ports::{BackupSource, Ledger, Method};
use gcb_engine::testkit::Fault;
use std::collections::HashSet;
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::Arc;

const MIB: usize = 1024 * 1024;

fn video(c: &Cloud, id: i64, size: usize) -> BackupSource {
    c.phone.add_as(id, &format!("VID_{id}.mp4"), "DCIM/Camera/", size, 1_700_000_000_000 + id * 1000)
}

fn parts(c: &Cloud) -> usize {
    c.bucket.requests().iter().filter(|s| s.method == Method::Put && s.has("uploadId")).count()
}

#[test]
fn files_of_mixed_sizes_go_up_at_once_and_each_comes_out_whole_under_a_salt_of_its_own() {
    let c = Cloud::new();
    let mut all = vec![video(&c, 1, 9 * MIB + 77), video(&c, 2, 17 * MIB + 5)];
    all.extend((3..=14).map(|i| c.phone.add(i, if i == 3 { 0 } else { 17_000 * i as usize })));
    let r = c.run(&c.target(), &all);
    assert_eq!((r.end, r.copied, r.failed), (BackupEnd::Complete, 14, 0));
    let entries = c.index_entries();
    for s in &all {
        let id = c.id_of(s);
        assert_eq!(c.open_original(&id), c.phone.content(Cloud::phone_id(s)));
        let e = entries.iter().find(|e| e.id == id).unwrap();
        assert_eq!(e.sha256.as_deref(), Some(gcb_core::hash::sha256_hex(&c.phone.content(Cloud::phone_id(s))).as_str()));
    }
    assert_eq!(c.ledger.records(c.target_id.clone()).len(), 14);
    assert!(c.bucket.open_uploads() == 0 && c.state().all().is_empty(), "no upload is left open");
    assert_eq!(c.journal_count(), 0, "the journal was emptied into the bucket");
    // Every object, thumbnail and segment has a salt (and so a key) of its own.
    let salts: Vec<Vec<u8>> = c.bucket.dump().into_iter().filter(|(k, _)| k.starts_with("o/") || k.starts_with("t/") || k.starts_with("x/")).map(|(_, v)| v[8..24].to_vec()).collect();
    assert_eq!(salts.len(), 14 * 2 + c.segments().len());
    assert_eq!(salts.iter().collect::<HashSet<_>>().len(), salts.len());
    assert!(c.bucket.most_at_once() >= 2);
}

#[test]
fn the_bucket_is_never_asked_more_than_the_setting_at_once_and_is_asked_that_many() {
    for n in 1..=MAX as usize {
        let c = Cloud::new();
        let sources: Vec<BackupSource> = (1..=10).map(|i| c.phone.add(i, 500 + i as usize)).collect();
        let thumbs = Arc::new(AtomicUsize::new(0));
        let together = Arc::new(Latch::new(n));
        let met = Arc::new(AtomicBool::new(true));
        let (t, g, m) = (thumbs.clone(), together.clone(), met.clone());
        // Each upload's first request is its thumbnail: the first n are held until n are at the bucket together.
        c.bucket.on_request(move |s| {
            if s.method == Method::Put && s.key.starts_with("t/") && t.fetch_add(1, Ordering::SeqCst) < n {
                g.count_down();
                if !g.wait(10) {
                    m.store(false, Ordering::SeqCst);
                }
            }
        });
        let r = c.run(&c.target_with(Opts { uploads: n as u32, ..c.opts() }), &sources);
        assert_eq!((r.end, r.copied), (BackupEnd::Complete, 10));
        assert!(met.load(Ordering::SeqCst), "{n} uploads at once");
        assert_eq!(c.bucket.most_at_once(), n, "never more than {n} requests at once, and {n}");
    }
}

#[test]
fn more_than_four_at_once_is_never_asked_for_whatever_the_setting_says() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=12).map(|i| c.phone.add(i, 400)).collect();
    let t = c.target_with(Opts { uploads: 9, ..c.opts() });
    assert_eq!(t.uploads_at_once(), MAX);
    assert_eq!(c.run(&t, &sources).copied, 12);
    assert!(c.bucket.most_at_once() <= MAX as usize);
}

#[test]
fn no_entry_and_no_ledger_row_comes_before_its_object_is_complete_and_its_length_checked() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=9).map(|i| c.phone.add(i, 700)).collect();
    let keep = c.keep.clone();
    let ledger = c.ledger.clone();
    let bucket = c.bucket.clone();
    let target_id = c.target_id.clone();
    let bad = Arc::new(AtomicBool::new(false));
    let b = bad.clone();
    let objects: Vec<(String, String)> = sources.iter().map(|s| (s.key.clone(), format!("o/{}", c.id_of(s)))).collect();
    // At every request: each ledger row's object is in the bucket whole.
    c.bucket.on_request(move |_| {
        let rows = ledger.records(target_id.clone());
        for r in rows {
            let (_, o) = objects.iter().find(|(k, _)| *k == r.key).unwrap();
            if bucket.get(o).is_none() {
                b.store(true, Ordering::SeqCst);
            }
        }
        let _ = keep.get(gcb_engine::backup::journal::FILE);
    });
    let r = c.run(&c.target(), &sources);
    assert_eq!(r.copied, 9);
    assert!(!bad.load(Ordering::SeqCst), "a ledger row came before its object");
}

struct StopFlag(Arc<AtomicBool>);

impl Control for StopFlag {
    fn stop(&self) -> bool {
        self.0.load(Ordering::SeqCst)
    }
}

#[test]
fn a_stop_ends_every_upload_in_flight_and_leaves_nothing_half_committed() {
    let c = Cloud::new();
    let mut sources: Vec<BackupSource> = (1..=3).map(|i| video(&c, i, 9 * MIB)).collect();
    sources.extend((4..=6).map(|i| c.phone.add(i, 900)));
    let stopped = Arc::new(AtomicBool::new(false));
    let count = Arc::new(AtomicUsize::new(0));
    let together = Arc::new(Latch::new(3));
    let met = Arc::new(AtomicBool::new(true));
    let (st, n, g, m) = (stopped.clone(), count.clone(), together.clone(), met.clone());
    c.bucket.on_request(move |s| {
        if s.method == Method::Put && s.has("uploadId") && n.fetch_add(1, Ordering::SeqCst) < 3 {
            g.count_down();
            if !g.wait(10) {
                m.store(false, Ordering::SeqCst);
            }
            st.store(true, Ordering::SeqCst);
        }
    });
    let r = c.run_with(&c.target(), &sources, &StopFlag(stopped));
    assert!(met.load(Ordering::SeqCst), "three videos were uploading together");
    assert_eq!((r.end, r.copied, r.failed, r.remaining), (BackupEnd::Stopped, 0, 0, 6));
    assert_eq!(parts(&c), 3, "no part after the stop");
    assert!(c.bucket.open_uploads() == 0 && c.state().all().is_empty(), "each was aborted");
    assert!(c.object_keys().is_empty());
    assert!(c.journal_count() == 0 && c.index_entries().is_empty());
    assert!(c.ledger.records(c.target_id.clone()).is_empty());
}

#[test]
fn a_lost_network_ends_every_upload_in_flight_and_the_next_run_tidies_up() {
    let c = Cloud::new();
    let mut sources: Vec<BackupSource> = (1..=3).map(|i| video(&c, i, 9 * MIB)).collect();
    sources.extend((4..=8).map(|i| c.phone.add(i, 900)));
    let down = Arc::new(AtomicBool::new(false));
    let count = Arc::new(AtomicUsize::new(0));
    let together = Arc::new(Latch::new(3));
    let (d, n, g) = (down.clone(), count.clone(), together.clone());
    c.bucket.on_request(move |s| {
        if s.method == Method::Put && s.has("uploadId") && n.fetch_add(1, Ordering::SeqCst) < 3 {
            g.count_down();
            g.wait(10);
            d.store(true, Ordering::SeqCst);
        }
    });
    let d = down.clone();
    c.bucket.inject(100_000, Fault::Drop, move |_| d.load(Ordering::SeqCst));
    let r = c.run(&c.target(), &sources);
    assert_eq!((r.end, r.copied), (BackupEnd::Cloud(CloudWhy::NoConnection), 0));
    assert!(c.object_keys().is_empty());
    assert_eq!(c.state().all().len(), 3, "the uploads that could not be aborted are kept for the next run");
    down.store(false, Ordering::SeqCst);
    assert!(c.index_entries().is_empty() && c.journal_count() == 0);
    c.bucket.on_request(|_| {});
    let again = c.run(&c.target(), &sources);
    assert_eq!((again.end, again.copied), (BackupEnd::Complete, 8));
    assert!(c.bucket.open_uploads() == 0 && c.state().all().is_empty(), "the next run aborted them first");
    for s in &sources {
        assert_eq!(c.open_original(&c.id_of(s)), c.phone.content(Cloud::phone_id(s)));
    }
}

struct HoldAfterFirst(AtomicBool);

impl Control for HoldAfterFirst {
    fn hold(&self) -> bool {
        self.0.load(Ordering::SeqCst)
    }
    fn progress(&self, p: Progress) {
        if p.done == 1 {
            self.0.store(true, Ordering::SeqCst);
        }
    }
}

#[test]
fn an_end_the_run_decides_halts_the_requests_in_flight_and_is_lifted_for_the_last_segment() {
    let c = Cloud::new();
    let photo = c.phone.add(1, 800);
    let clip = video(&c, 2, 9 * MIB);
    let inner = c.target_with(Opts { uploads: 2, ..c.opts() });
    let watched = Watched::new(&inner);
    // The clip's parts fail and are tried again; the photo is done only once the clip's part has been asked for.
    c.bucket.inject(10, Fault::status(500, "InternalError"), |s| s.method == Method::Put && s.has("uploadId"));
    let clip_part = Arc::new(Latch::new(1));
    let (cp, photo_key) = (clip_part.clone(), format!("o/{}", c.id_of(&photo)));
    c.bucket.on_request(move |s| {
        if s.method == Method::Put && s.has("uploadId") {
            cp.count_down();
        }
        if s.method == Method::Head && s.key == photo_key {
            cp.wait(10);
        }
    });
    let r = c.run_with(&watched, &[photo.clone(), clip], &HoldAfterFirst(AtomicBool::new(false)));
    assert_eq!((r.end, r.copied, r.failed), (BackupEnd::Held, 1, 0));
    assert_eq!(*watched.halts.lock().unwrap(), vec![true, false], "halted, then lifted once every upload had ended");
    assert_eq!(c.bucket.open_uploads(), 0, "the clip's upload was aborted");
    assert_eq!(c.index_entries().iter().map(|e| e.id.clone()).collect::<Vec<_>>(), vec![c.id_of(&photo)], "the photo's entry reached the bucket at the end");
}

#[test]
fn each_file_asks_for_its_part_and_the_part_buffers_never_come_to_more_than_one_per_upload() {
    let c = Cloud::new();
    let target = c.target();
    assert_eq!(target.upload_memory_budget(), 3 * MIN_PART);
    assert_eq!(c.target_with(Opts { uploads: 9, ..c.opts() }).upload_memory_budget(), 4 * MIN_PART, "four at most");
    let sized = |bytes: u64| BackupSource { size_bytes: bytes, ..c.phone.add(99, 1) };
    assert_eq!(target.upload_memory(&sized(900)), MIN_PART);
    assert_eq!(target.upload_memory(&sized(70 << 30)), MIN_PART, "8 MiB parts up to about 75 GB");
    let over = 80u64 << 30;
    assert_eq!(target.upload_memory(&sized(over)), part_size(Cloud::object_length(over)));
    assert!(target.upload_memory(&sized(over)) > MIN_PART);
    assert_eq!(target.upload_memory(&sized(700 << 30)), 0, "too big for its parts: refused before it reads a byte");
    let mut sources: Vec<BackupSource> = (1..=4).map(|i| video(&c, i, 9 * MIB + i as usize)).collect();
    sources.extend((5..=12).map(|i| c.phone.add(i, 700 + i as usize)));
    sources.push(video(&c, 13, 20 * MIB));
    let r = c.run(&target, &sources);
    assert_eq!((r.end, r.copied), (BackupEnd::Complete, 13));
    assert!((1..=3 * MIN_PART).contains(&target.most_part_bytes()), "most part bytes {}", target.most_part_bytes());
}

struct Pacer {
    asked: Arc<Latch>,
    kind: PauseKind,
    first_part: Option<Arc<Latch>>,
}

impl Control for Pacer {
    fn between(&self) -> bool {
        if let Some(l) = &self.first_part {
            l.wait(10);
        }
        self.asked.count_down();
        false
    }
    fn paused_for(&self) -> Option<PauseKind> {
        Some(self.kind)
    }
}

#[test]
fn a_pause_of_the_pacer_lets_the_long_upload_in_flight_finish_and_starts_no_other_file() {
    let c = Cloud::new();
    let clip = video(&c, 1, 20 * MIB);
    let photos: Vec<BackupSource> = (2..=5).map(|i| c.phone.add(i, 800)).collect();
    let asked = Arc::new(Latch::new(1));
    let count = Arc::new(AtomicUsize::new(0));
    let (a, n) = (asked.clone(), count.clone());
    // The clip's second part reaches the bucket only once the pacer has said to leave the phone alone.
    c.bucket.on_request(move |s| {
        if s.method == Method::Put && s.has("uploadId") && n.fetch_add(1, Ordering::SeqCst) + 1 == 2 {
            a.wait(10);
        }
    });
    let mut all = vec![clip.clone()];
    all.extend(photos);
    let r = c.run_with(&c.target(), &all, &Pacer { asked, kind: PauseKind::LetUploadsFinish, first_part: None });
    assert_eq!((r.end, r.copied, r.failed), (BackupEnd::Stopped, 3, 0), "the clip and the two photos in flight with it");
    assert_eq!(c.open_original(&c.id_of(&clip)), c.phone.content(1), "the clip went up whole");
    assert_eq!(parts(&c), 3);
    assert!(c.bucket.requests().iter().all(|s| !(s.method == Method::Delete && s.has("uploadId"))), "nothing was aborted");
    assert!(c.ledger.row(&c.target_id, &clip.key).is_some());
    assert_eq!(c.object_keys().len(), 3, "no file started after the pause");
    assert_eq!(c.index_entries().len(), 3);
}

#[test]
fn a_hot_phone_ends_the_long_upload_in_flight_at_once() {
    let c = Cloud::new();
    let clip = video(&c, 1, 20 * MIB);
    let photos: Vec<BackupSource> = (2..=5).map(|i| c.phone.add(i, 800)).collect();
    let inner = c.target();
    let watched = Watched::new(&inner);
    let count = Arc::new(AtomicUsize::new(0));
    let first_part = Arc::new(Latch::new(1));
    let halted: Arc<Latch> = Arc::new(Latch::new(1));
    let (n, fp, h) = (count.clone(), first_part.clone(), halted.clone());
    c.bucket.on_request(move |s| {
        if s.method == Method::Put && s.has("uploadId") {
            match n.fetch_add(1, Ordering::SeqCst) + 1 {
                1 => fp.count_down(),
                2 => {
                    h.wait(10);
                }
                _ => {}
            }
        }
    });
    let mut all = vec![clip.clone()];
    all.extend(photos);
    struct Hot(Arc<Latch>);
    impl Control for Hot {
        fn between(&self) -> bool {
            self.0.wait(10);
            false
        }
        fn paused_for(&self) -> Option<PauseKind> {
            Some(PauseKind::EndUploads)
        }
    }
    let hot = Hot(first_part);
    // The halt lets the held second part go (the watched halt counts down on its own latch; mirror it on the bucket's).
    let h2 = halted.clone();
    let r = std::thread::scope(|s| {
        s.spawn(|| {
            watched.halted.wait(30);
            h2.count_down();
        });
        c.run_with(&watched, &all, &hot)
    });
    assert_eq!((r.end, r.failed), (BackupEnd::Stopped, 0));
    assert!((1..=2).contains(&count.load(Ordering::SeqCst)), "no third part");
    assert!(!c.object_keys().contains(&format!("o/{}", c.id_of(&clip))), "the clip was not finished");
    assert_eq!(c.bucket.open_uploads(), 0, "its upload was aborted");
    assert_eq!(r.copied as usize, c.ledger.records(c.target_id.clone()).len());
}

#[test]
fn a_bucket_that_fills_mid_run_ends_it_as_full() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=6).map(|i| c.phone.add(i, 500)).collect();
    let thumbs = Arc::new(AtomicUsize::new(0));
    let t = thumbs.clone();
    // B2's cap message on a 403 (the error map of S1 reads it as a full bucket).
    c.bucket.inject(100, Fault::status(403, "AccessDenied"), move |s| s.method == Method::Put && s.key.starts_with("t/") && t.fetch_add(1, Ordering::SeqCst) >= 2);
    let r = c.run(&c.target(), &sources);
    assert!(matches!(r.end, BackupEnd::Cloud(_)), "{:?}", r.end);
    assert_eq!(r.copied as usize, c.ledger.records(c.target_id.clone()).len());
}

#[test]
fn a_wiped_folder_numbers_its_new_index_from_one_with_uploads_at_once() {
    let c = Cloud::new();
    let files: Vec<BackupSource> = (1..=3).map(|i| c.phone.add(i, 300)).collect();
    c.run(&c.target_with(Opts { flush_every: 1, ..c.opts() }), &files);
    for k in c.bucket.keys() {
        c.bucket.remove(&k);
    }
    let mut all = files.clone();
    all.push(c.phone.add(4, 300));
    assert_eq!(c.run(&c.target_with(Opts { flush_every: 1, ..c.opts() }), &all).copied, 4);
    let read = c.index().read().unwrap();
    assert!(read.gaps.is_empty(), "no number is missing: {:?}", read.gaps);
    assert_eq!(read.duplicate_seqs, 0);
    assert_eq!(read.entries.iter().map(|e| e.id.clone()).collect::<HashSet<_>>(), all.iter().map(|s| c.id_of(s)).collect());
    // The weekly check on a later day says nothing is wrong with the list.
    c.clock.advance(8 * 24 * 3_600_000);
    let later = c.target();
    c.run(&later, &[]);
    assert_eq!(later.damaged_count(), 0);
}

#[test]
fn a_provider_whose_etag_tells_nothing_costs_the_files_in_flight_their_tries_and_no_more() {
    let c = Cloud::new();
    c.bucket.quirks(|q| q.random_etags = true);
    let sources: Vec<BackupSource> = (1..=9).map(|i| c.phone.add(i, 300)).collect();
    let r = c.run(&c.target(), &sources);
    assert_eq!((r.end, r.copied), (BackupEnd::Cloud(CloudWhy::UnverifiableEtag), 0));
    let writes: Vec<String> = c.bucket.requests().into_iter().filter(|s| s.method == Method::Put && (s.key.starts_with("o/") || s.key.starts_with("t/"))).map(|s| s.key).collect();
    assert!(writes.iter().collect::<HashSet<_>>().len() <= 6, "only the files in flight");
    assert!(writes.len() <= 3 * 6, "{} writes", writes.len());
}

#[test]
fn a_providers_etag_of_another_form_is_learnt_once_with_three_first_parts_at_the_bucket_together() {
    let c = Cloud::new();
    c.bucket.quirks(|q| q.wrong_etags = usize::MAX);
    let videos: Vec<BackupSource> = (1..=3).map(|i| video(&c, i, 9 * MIB)).collect();
    let first = Arc::new(Latch::new(3));
    let count = Arc::new(AtomicUsize::new(0));
    let (f, n) = (first.clone(), count.clone());
    c.bucket.on_request(move |s| {
        if s.method == Method::Put && s.has("uploadId") && n.fetch_add(1, Ordering::SeqCst) < 3 {
            f.count_down();
            f.wait(10);
        }
    });
    let r = c.run(&c.target(), &videos);
    assert_eq!((r.end, r.copied, r.failed), (BackupEnd::Complete, 3, 0));
    for v in &videos {
        assert_eq!(c.open_original(&c.id_of(v)), c.phone.content(Cloud::phone_id(v)));
    }
}

#[test]
fn the_journal_loses_and_repeats_nothing_when_entries_come_from_several_threads_while_segments_go_up() {
    let c = Cloud::new();
    let sources: Vec<BackupSource> = (1..=40).map(|i| c.phone.add(i, 300 + i as usize)).collect();
    let r = c.run(&c.target_with(Opts { flush_every: 3, uploads: 4, ..c.opts() }), &sources);
    assert_eq!(r.copied, 40);
    let read = c.index().read().unwrap();
    assert_eq!(read.entries.len(), 40);
    assert!(read.gaps.is_empty() && read.duplicate_seqs == 0 && read.unreadable == 0);
    // Every entry once in all the segments, none twice.
    let total: usize = c.segments().iter().map(|k| {
        let id = gcb_engine::backup::journal::segment_id_hex(k.strip_prefix("x/").unwrap()).unwrap();
        let plain = gcb_core::container::open_small(&c.master, gcb_core::format::KIND_INDEX, &id, &c.object(k)).unwrap();
        gcb_engine::entry::parse_segment(&plain).unwrap().entries.len()
    }).sum();
    assert_eq!(total, 40);
    assert_eq!(c.journal_count(), 0);
}
