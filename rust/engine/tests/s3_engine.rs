//! Kotlin BackupEngineTest's cases of the engine itself, over the bucket target: the plan's order, what a second run copies,
//! stops and holds between files and during a try, a file the phone cannot open, progress, and a ledger with no room. The
//! drive's own cases (folders, names, temp files, times, a drive unplugged or read-only) are not here: there is no drive
//! target in the Rust port.

mod common;

use common::s3::{Cloud, Opts, Watched};
use gcb_engine::backup::engine::{Control, Progress};
use gcb_engine::backup::target::Fail;
use gcb_engine::error::BackupEnd;
use gcb_engine::ports::{BackupSource, Ledger, Method};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};

fn opens(c: &Cloud) -> Vec<i64> {
    c.phone.opens.lock().unwrap().clone()
}

fn one_at_a_time(c: &Cloud) -> gcb_engine::backup::target::BucketBackupTarget {
    c.target_with(Opts { uploads: 1, ..c.opts() })
}

struct When<F: Fn() -> bool + Send + Sync> {
    stop: Option<F>,
    hold: Option<F>,
}

impl<F: Fn() -> bool + Send + Sync> Control for When<F> {
    fn stop(&self) -> bool {
        self.stop.as_ref().is_some_and(|f| f())
    }
    fn hold(&self) -> bool {
        self.hold.as_ref().is_some_and(|f| f())
    }
}

#[test]
fn newest_files_are_copied_first() {
    let c = Cloud::new();
    let old = BackupSource { taken_ms: 1_000_000_000_000, ..c.phone.add(1, 100) };
    let new = BackupSource { taken_ms: 1_798_000_000_000, ..c.phone.add(2, 100) };
    c.run(&one_at_a_time(&c), &[old, new]);
    assert_eq!(opens(&c), vec![2, 1]);
}

#[test]
fn a_second_run_copies_only_what_is_new_and_one_with_nothing_new_copies_nothing_and_says_so() {
    let c = Cloud::new();
    let a = c.phone.add(1, 100);
    c.run(&c.target(), std::slice::from_ref(&a));
    c.phone.opens.lock().unwrap().clear();
    let b = c.phone.add(2, 100);
    assert_eq!(c.run(&c.target(), &[a.clone(), b.clone()]).copied, 1);
    assert_eq!(opens(&c), vec![2]);
    c.phone.opens.lock().unwrap().clear();
    let r = c.run(&c.target(), &[a, b]);
    assert_eq!((r.end, r.copied), (BackupEnd::Complete, 0));
    assert!(opens(&c).is_empty());
    assert_eq!(c.ledger.last_run(c.target_id.clone()).unwrap().copied, 0);
}

#[test]
fn a_stop_between_files_keeps_the_first_ones_and_reports_stopped() {
    let c = Cloud::new();
    let files: Vec<BackupSource> = (1..=3).map(|i| BackupSource { taken_ms: 1_798_106_400_000 - i * 1000, ..c.phone.add(i, 100) }).collect();
    let phone = c.phone.clone();
    // Stop as the second file is begun: the first is whole, the second is let go, the third is never looked at.
    let r = c.run_with(&one_at_a_time(&c), &files, &When { stop: Some(move || phone.opens.lock().unwrap().len() >= 2), hold: None });
    assert_eq!((r.end, r.copied, r.remaining), (BackupEnd::Stopped, 1, 2));
    assert_eq!(c.object_keys(), vec![format!("o/{}", c.id_of(&files[0]))]);
    assert_eq!(c.bucket.open_uploads(), 0);
}

#[test]
fn a_try_cut_short_by_a_stop_or_a_hold_is_not_made_again_nor_counted_as_failed() {
    for by_hold in [false, true] {
        let c = Cloud::new();
        // One at a time, as a drive's run: the second file waits for the first.
        let inner = one_at_a_time(&c);
        let cut = Arc::new(AtomicBool::new(false));
        let k = cut.clone();
        let mut target = Watched::new(&inner);
        // What a halt does to an upload: its request fails, at the moment the run is stopped or held.
        target.after_copy = Some(Box::new(move |_| {
            k.store(true, Ordering::SeqCst);
            Err(Fail::Stopped)
        }));
        let (s, h) = (cut.clone(), cut.clone());
        let control = if by_hold { When { stop: None, hold: Some(Box::new(move || h.load(Ordering::SeqCst)) as Box<dyn Fn() -> bool + Send + Sync>) } } else { When { stop: Some(Box::new(move || s.load(Ordering::SeqCst)) as Box<dyn Fn() -> bool + Send + Sync>), hold: None } };
        let r = c.run_with(&target, &[c.phone.add(1, 100), c.phone.add(2, 100)], &control);
        assert_eq!(r.end, if by_hold { BackupEnd::Held } else { BackupEnd::Stopped });
        assert_eq!(r.failed, 0);
        assert_eq!(opens(&c).len(), 1, "read once, not a second time after the cut");
    }
}

#[test]
fn a_file_the_phone_cannot_open_is_counted_and_skipped() {
    let c = Cloud::new();
    let (a, b) = (c.phone.add(1, 100), c.phone.add(2, 100));
    c.phone.unreadable.lock().unwrap().insert(1);
    let r = c.run(&c.target(), &[a, b.clone()]);
    assert_eq!((r.failed, r.copied), (1, 1));
    assert_eq!(c.object_keys(), vec![format!("o/{}", c.id_of(&b))]);
}

struct Seen(Mutex<Vec<Progress>>);

impl Control for Seen {
    fn progress(&self, p: Progress) {
        self.0.lock().unwrap().push(p);
    }
}

#[test]
fn progress_counts_files_and_bytes() {
    let c = Cloud::new();
    let files: Vec<BackupSource> = (1..=3).map(|i| c.phone.add(i, 1_000)).collect();
    let seen = Seen(Mutex::new(Vec::new()));
    c.run_with(&c.target(), &files, &seen);
    let seen = seen.0.into_inner().unwrap();
    let last = seen.last().unwrap();
    assert_eq!((last.done, last.total, last.bytes_done, last.bytes_total), (3, 3, 3_000, 3_000));
    assert!(seen.windows(2).all(|w| w[1].done >= w[0].done));
}

#[test]
fn a_phone_with_no_room_for_the_ledger_ends_the_run_with_its_own_reason_and_touches_nothing() {
    let c = Cloud::new();
    c.ledger.room.store(false, Ordering::SeqCst);
    let r = c.run(&c.target(), &[c.phone.add(1, 100)]);
    assert_eq!(r.end, BackupEnd::PhoneFull);
    assert!(opens(&c).is_empty());
    assert_eq!(c.bucket.count(Method::Put, "o/"), 0);
}

#[test]
fn a_ledger_that_fills_up_mid_run_ends_it_without_a_lost_file() {
    let c = Cloud::new();
    let files: Vec<BackupSource> = (1..=3).map(|i| BackupSource { taken_ms: 1_798_106_400_000 - i * 1000, ..c.phone.add(i, 100) }).collect();
    *c.ledger.full_after_records.lock().unwrap() = Some(1);
    let r = c.run(&one_at_a_time(&c), &files);
    assert_eq!((r.end, r.copied), (BackupEnd::PhoneFull, 1));
    // The second file reached the bucket but not the ledger: the next run finds it there and does not copy it twice.
    *c.ledger.full_after_records.lock().unwrap() = None;
    let again = c.run(&one_at_a_time(&c), &files);
    assert_eq!((again.end, again.copied, again.already_there), (BackupEnd::Complete, 1, 1));
    assert_eq!(c.object_keys().len(), 3);
}

#[test]
fn an_unfinished_vault_import_holds_the_run_before_anything_is_read() {
    let c = Cloud::new();
    let r = c.run_with(&c.target(), &[c.phone.add(1, 100)], &When { stop: None, hold: Some(|| true) });
    assert_eq!(r.end, BackupEnd::Held);
    assert!(opens(&c).is_empty());
    assert_eq!(c.bucket.count(Method::Put, "o/"), 0);
}

#[test]
fn a_vault_import_that_starts_mid_run_stops_the_copying_and_leaves_no_partial_upload() {
    let c = Cloud::new();
    let files: Vec<BackupSource> = (1..=3).map(|i| BackupSource { taken_ms: 1_798_106_400_000 - i * 1000, ..c.phone.add(i, 2_000) }).collect();
    let phone = c.phone.clone();
    let r = c.run_with(&one_at_a_time(&c), &files, &When { stop: None, hold: Some(move || phone.opens.lock().unwrap().len() >= 2) });
    assert_eq!((r.end, r.copied), (BackupEnd::Held, 1));
    assert_eq!(c.object_keys(), vec![format!("o/{}", c.id_of(&files[0]))]);
    assert_eq!(c.bucket.open_uploads(), 0);
}
