//! Kotlin KeyedUploadsTest: how the run's thread decides the end of a run whose uploads run at once (docs/CLOUD_BACKUP.md
//! 13.11), with a scripted destination and copy. Not here: a fault thrown by the run's own report (Rust's `RunSink::report`
//! cannot fail), an interrupt of the run's thread and a thread that cannot be made (no such thing in `std::thread::scope`).

mod common;

use common::s3::Latch;
use gcb_engine::backup::engine::{Control, NoNotes, PauseKind};
use gcb_engine::backup::keyed_uploads::{Attempt, Halt, KeyedUploads, RunSink, Tally};
use gcb_engine::backup::target::{Fail, KeyedTarget};
use gcb_engine::cancel::Cancel;
use gcb_engine::error::{BackupEnd, CloudWhy};
use gcb_engine::ports::{BackupSource, SourceReader};
use gcb_engine::testkit::s3::MemoryPhone;
use gcb_engine::testkit::ManualClock;
use std::sync::atomic::{AtomicBool, AtomicI32, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};

type There = Box<dyn Fn(&BackupSource) -> Result<bool, Fail> + Send + Sync>;

/// A destination that only answers what the run asks of it.
struct Scripted {
    n: u32,
    there: There,
    halts: Mutex<Vec<bool>>,
    halted: Arc<Latch>,
}

impl Scripted {
    fn new(n: u32) -> Scripted {
        Scripted::with(n, Arc::new(Latch::new(1)), Box::new(|_| Ok(false)))
    }

    fn with(n: u32, halted: Arc<Latch>, there: There) -> Scripted {
        Scripted { n, there, halts: Mutex::new(Vec::new()), halted }
    }

    fn halts(&self) -> Vec<bool> {
        self.halts.lock().unwrap().clone()
    }
}

impl KeyedTarget for Scripted {
    fn id(&self) -> String {
        "scripted".to_owned()
    }
    fn uploads_at_once(&self) -> u32 {
        self.n
    }
    fn halt(&self, on: bool) {
        self.halts.lock().unwrap().push(on);
        if on {
            self.halted.count_down();
        }
    }
    fn already_has(&self, s: &BackupSource) -> Result<bool, Fail> {
        (self.there)(s)
    }
    fn path_for(&self, s: &BackupSource) -> String {
        format!("o/{}", s.media_id)
    }
    fn copy(&self, _s: &BackupSource, _r: &dyn SourceReader, _h: &dyn Halt, _p: &dyn Fn(u64)) -> Result<Attempt, Fail> {
        panic!("the test copies")
    }
}

#[derive(Default)]
struct Sink {
    recorded: Vec<i64>,
    left: Vec<i64>,
}

impl RunSink for Sink {
    fn report(&mut self, _t: &Tally, _current: &str, _in_flight: u64) {}
    fn record(&mut self, s: &BackupSource) -> Result<(), Fail> {
        self.recorded.push(s.media_id);
        Ok(())
    }
    fn leave_alone(&mut self, s: &BackupSource) -> Result<(), Fail> {
        self.left.push(s.media_id);
        Ok(())
    }
    fn record_duplicate(&mut self, s: &BackupSource, _path: &str) -> Result<(), Fail> {
        self.recorded.push(s.media_id);
        Ok(())
    }
}

/// Kotlin's `BackupControl` with what a test sets.
#[derive(Default)]
struct Ctl {
    stop: Option<Box<dyn Fn() -> bool + Send + Sync>>,
    hold: Option<Box<dyn Fn() -> bool + Send + Sync>>,
    between: Option<Box<dyn Fn() -> bool + Send + Sync>>,
    paused: Option<PauseKind>,
}

impl Control for Ctl {
    fn stop(&self) -> bool {
        self.stop.as_ref().is_some_and(|f| f())
    }
    fn hold(&self) -> bool {
        self.hold.as_ref().is_some_and(|f| f())
    }
    fn between(&self) -> bool {
        self.between.as_ref().is_none_or(|f| f())
    }
    fn paused_for(&self) -> Option<PauseKind> {
        self.paused
    }
}

fn files(phone: &MemoryPhone, ids: std::ops::RangeInclusive<i64>) -> Vec<BackupSource> {
    ids.map(|i| phone.add(i, 100)).collect()
}

fn run(target: &Scripted, control: &dyn Control, sources: &[BackupSource], tally: &mut Tally, sink: &mut Sink, copy: &(dyn Fn(&BackupSource, &dyn Halt) -> Result<Attempt, Fail> + Sync)) -> Result<BackupEnd, Fail> {
    let cancel = Cancel::new();
    let clock = ManualClock::new(0);
    let copy = |s: &BackupSource, h: &dyn Halt, _p: &dyn Fn(u64)| copy(s, h);
    KeyedUploads { target, control, notes: &NoNotes, cancel: &cancel, clock: &clock, copy: &copy, hasher: None, poll_ms: 20 }.run(sources, tally, sink)
}

#[test]
fn the_first_end_decides_and_what_halting_the_others_made_of_them_does_not() {
    let phone = MemoryPhone::new();
    let (halted, both) = (Arc::new(Latch::new(1)), Arc::new(Latch::new(2)));
    let (h, b) = (halted.clone(), both.clone());
    // The second file is being looked for when the first one ends the run: the halt cuts its request short.
    let target = Scripted::with(
        2,
        halted,
        Box::new(move |s| {
            b.count_down();
            if s.media_id == 2 {
                assert!(h.wait(10));
                return Err(Fail::Stopped);
            }
            Ok(false)
        }),
    );
    let r = run(&target, &Ctl::default(), &files(&phone, 1..=2), &mut Tally::default(), &mut Sink::default(), &|_, _| {
        assert!(both.wait(10));
        Err(Fail::Cloud(CloudWhy::NotAllowed))
    });
    assert_eq!(r, Err(Fail::Cloud(CloudWhy::NotAllowed)), "a withdrawn consent, not a stop");
    assert_eq!(target.halts(), vec![true, false]);
}

#[test]
fn a_fault_that_is_no_end_of_a_run_is_passed_on_even_after_a_stop() {
    let phone = MemoryPhone::new();
    let target = Scripted::new(2);
    let both = Latch::new(2);
    let out = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
        run(&target, &Ctl::default(), &files(&phone, 1..=2), &mut Tally::default(), &mut Sink::default(), &|s, _| {
            both.count_down();
            assert!(both.wait(10));
            if s.media_id == 1 {
                return Ok(Attempt::Stopped);
            }
            assert!(target.halted.wait(10));
            panic!("a bug");
        })
    }));
    let payload = out.expect_err("the bug is passed on");
    assert_eq!(payload.downcast_ref::<&str>().copied(), Some("a bug"));
    assert_eq!(target.halts(), vec![true, false], "the halt is lifted before the bug is passed on");
}

#[test]
fn a_file_that_finishes_after_the_end_is_still_counted_and_recorded() {
    let phone = MemoryPhone::new();
    let target = Scripted::new(2);
    let both = Latch::new(2);
    let (mut tally, mut sink) = (Tally::default(), Sink::default());
    let r = run(&target, &Ctl::default(), &files(&phone, 1..=2), &mut tally, &mut sink, &|s, _| {
        both.count_down();
        assert!(both.wait(10));
        if s.media_id == 1 {
            return Err(Fail::Cloud(CloudWhy::Full));
        }
        // Its commit was done when the bucket said it was full: the file is there.
        assert!(target.halted.wait(10));
        Ok(Attempt::Copied(100))
    });
    assert_eq!(r, Err(Fail::Cloud(CloudWhy::Full)), "a full bucket ends the run");
    assert_eq!((tally.copied, tally.bytes), (1, 100));
    assert_eq!(sink.recorded, vec![2]);
}

#[test]
fn run_returns_only_once_every_upload_has_ended_and_lifts_the_halt_after_them() {
    let phone = MemoryPhone::new();
    let target = Scripted::new(3);
    let (going, all) = (AtomicI32::new(0), Latch::new(3));
    let mut tally = Tally::default();
    let r = run(&target, &Ctl::default(), &files(&phone, 1..=5), &mut tally, &mut Sink::default(), &|s, halt| {
        going.fetch_add(1, Ordering::SeqCst);
        all.count_down();
        assert!(all.wait(10));
        if s.media_id != 1 {
            assert!(target.halted.wait(10));
            // An upload that is halted ends at its next chunk.
            assert!(halt.stop());
            assert_eq!(target.halts(), vec![true], "not lifted while an upload runs");
        }
        going.fetch_sub(1, Ordering::SeqCst);
        Ok(Attempt::Stopped)
    });
    assert_eq!(r, Ok(BackupEnd::Stopped));
    assert_eq!(going.load(Ordering::SeqCst), 0);
    assert_eq!(target.halts(), vec![true, false]);
    assert_eq!(tally.done, 0, "the files in flight are not counted, the others never started");
}

#[test]
fn the_pacer_is_asked_after_every_file_but_the_last() {
    let phone = MemoryPhone::new();
    let asked = Arc::new(AtomicUsize::new(0));
    let a = asked.clone();
    let ctl = Ctl { between: Some(Box::new(move || a.fetch_add(1, Ordering::SeqCst) < 10)), ..Ctl::default() };
    let mut tally = Tally::default();
    let r = run(&Scripted::new(2), &ctl, &files(&phone, 1..=4), &mut tally, &mut Sink::default(), &|_, _| Ok(Attempt::Copied(10)));
    assert_eq!(r, Ok(BackupEnd::Complete));
    assert_eq!(asked.load(Ordering::SeqCst), 3);
    assert_eq!(tally.copied, 4);
}

#[test]
fn a_pacer_that_says_to_leave_the_phone_alone_ends_the_run_at_that_file() {
    let phone = MemoryPhone::new();
    let target = Scripted::new(1);
    let ctl = Ctl { between: Some(Box::new(|| false)), paused: Some(PauseKind::LetUploadsFinish), ..Ctl::default() };
    let mut tally = Tally::default();
    let r = run(&target, &ctl, &files(&phone, 1..=4), &mut tally, &mut Sink::default(), &|_, _| Ok(Attempt::Copied(10)));
    assert_eq!(r, Ok(BackupEnd::Stopped));
    assert_eq!(tally.done, 1);
    assert!(target.halts().is_empty(), "nothing was in flight to halt");
}

#[test]
fn a_pause_that_lets_uploads_finish_lets_the_ones_in_flight_finish_and_any_other_ends_them() {
    for kind in [Some(PauseKind::LetUploadsFinish), Some(PauseKind::EndUploads), None] {
        let phone = MemoryPhone::new();
        let target = Scripted::new(2);
        let asked = Arc::new(Latch::new(1));
        let a = asked.clone();
        let ctl = Ctl {
            between: Some(Box::new(move || {
                a.count_down();
                false
            })),
            paused: kind,
            ..Ctl::default()
        };
        let finishes = kind == Some(PauseKind::LetUploadsFinish);
        let started = Mutex::new(Vec::new());
        let mut sink = Sink::default();
        let r = run(&target, &ctl, &files(&phone, 1..=4), &mut Tally::default(), &mut sink, &|s, halt| {
            started.lock().unwrap().push(s.media_id);
            // The second file is half way up when the pacer is asked after the first.
            if s.media_id == 2 {
                assert!(asked.wait(10));
                if !finishes {
                    assert!(target.halted.wait(10));
                }
            }
            Ok(if halt.stop() { Attempt::Stopped } else { Attempt::Copied(10) })
        });
        assert_eq!(r, Ok(BackupEnd::Stopped), "{kind:?}");
        let mut s = started.lock().unwrap().clone();
        s.sort();
        assert_eq!(s, vec![1, 2], "{kind:?}: no file started after the pause");
        if finishes {
            assert_eq!(sink.recorded, vec![1, 2], "{kind:?}: the one in flight finished");
            assert!(target.halts().is_empty(), "{kind:?}: nothing was halted");
        } else {
            assert_eq!(sink.recorded, vec![1], "{kind:?}: the one in flight was ended");
            assert_eq!(target.halts(), vec![true, false], "{kind:?}");
        }
    }
}

#[test]
fn a_pacer_that_says_no_for_a_stop_or_the_vault_hold_still_ends_the_uploads_in_flight() {
    for by_hold in [false, true] {
        let phone = MemoryPhone::new();
        let target = Scripted::new(2);
        let ended = Arc::new(AtomicBool::new(false));
        let (e1, e2, e3) = (ended.clone(), ended.clone(), ended.clone());
        let ctl = Ctl {
            stop: Some(Box::new(move || !by_hold && e1.load(Ordering::SeqCst))),
            hold: Some(Box::new(move || by_hold && e2.load(Ordering::SeqCst))),
            between: Some(Box::new(move || {
                e3.store(true, Ordering::SeqCst);
                false
            })),
            paused: None,
        };
        let mut sink = Sink::default();
        let r = run(&target, &ctl, &files(&phone, 1..=3), &mut Tally::default(), &mut sink, &|s, _| {
            if s.media_id == 2 {
                assert!(target.halted.wait(10));
                return Ok(if by_hold { Attempt::Held } else { Attempt::Stopped });
            }
            Ok(Attempt::Copied(10))
        });
        assert_eq!(r, Ok(if by_hold { BackupEnd::Held } else { BackupEnd::Stopped }));
        assert_eq!(sink.recorded, vec![1]);
        assert_eq!(target.halts(), vec![true, false]);
    }
}

#[test]
fn a_file_found_in_the_bucket_is_recorded_and_not_copied() {
    let phone = MemoryPhone::new();
    let target = Scripted::with(2, Arc::new(Latch::new(1)), Box::new(|s| Ok(s.media_id == 2)));
    let copies = AtomicUsize::new(0);
    let (mut tally, mut sink) = (Tally::default(), Sink::default());
    let r = run(&target, &Ctl::default(), &files(&phone, 1..=3), &mut tally, &mut sink, &|_, _| {
        copies.fetch_add(1, Ordering::SeqCst);
        Ok(Attempt::Copied(10))
    });
    assert_eq!(r, Ok(BackupEnd::Complete));
    assert_eq!(copies.load(Ordering::SeqCst), 2);
    assert_eq!((tally.already, tally.copied), (1, 2));
    sink.recorded.sort();
    assert_eq!(sink.recorded, vec![1, 2, 3]);
}

#[test]
fn one_at_a_time_a_file_as_big_as_one_that_was_too_big_is_left_alone_without_a_try() {
    let phone = MemoryPhone::new();
    let sources = vec![phone.add(1, 500), phone.add(2, 700), phone.add(3, 100)];
    let tried = Mutex::new(Vec::new());
    let (mut tally, mut sink) = (Tally::default(), Sink::default());
    run(&Scripted::new(1), &Ctl::default(), &sources, &mut tally, &mut sink, &|s, _| {
        tried.lock().unwrap().push(s.media_id);
        Ok(if s.size_bytes >= 500 { Attempt::TooBig } else { Attempt::Copied(s.size_bytes) })
    })
    .unwrap();
    assert_eq!(*tried.lock().unwrap(), vec![1, 3]);
    assert_eq!(sink.left, vec![1, 2]);
    assert_eq!(tally.copied, 1);
}
