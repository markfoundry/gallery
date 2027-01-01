//! Kotlin KeyedUploadsTest: how the run's thread decides the end of a run whose uploads run at once (docs/CLOUD_BACKUP.md
//! 13.11), with a scripted destination and copy. Not here: a fault thrown by the run's own report (Rust's `RunSink::report`
//! cannot fail), an interrupt of the run's thread and a thread that cannot be made (no such thing in `std::thread::scope`).

mod common;

use common::s3::Latch;
use gcb_engine::backup::engine::{Control, NoNotes, PauseKind, RunNotes};
use gcb_engine::backup::keyed_uploads::{Attempt, Halt, KeyedUploads, RunSink, Tally};
use gcb_engine::backup::target::{Fail, KeyedTarget};
use gcb_engine::cancel::Cancel;
use gcb_engine::error::{BackupEnd, CloudWhy};
use gcb_engine::ports::{BackupSource, Clock, SourceReader};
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
    /// No file is ever deleted from this destination.
    fn deletions(&self, _asked: &std::collections::HashSet<String>) -> Result<Option<gcb_engine::backup::target::Deletions>, Fail> {
        Ok(None)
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
    /// How many files are recorded so far, for a host's answer that follows the run (Kotlin's tests read `recorded.size`).
    count: Arc<AtomicUsize>,
}

impl RunSink for Sink {
    fn report(&mut self, _t: &Tally, _current: &str, _in_flight: u64) {}
    fn record(&mut self, s: &BackupSource) -> Result<(), Fail> {
        self.recorded.push(s.media_id);
        self.count.fetch_add(1, Ordering::SeqCst);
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
    allowed: Option<Box<dyn Fn() -> i32 + Send + Sync>>,
    urgent: Option<Box<dyn Fn() -> Option<PauseKind> + Send + Sync>>,
    big: Option<i32>,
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
    fn uploads_allowed(&self) -> i32 {
        self.allowed.as_ref().map_or(4, |f| f())
    }
    fn urgent_pause(&self) -> Option<PauseKind> {
        self.urgent.as_ref().and_then(|f| f())
    }
    fn big_uploads_allowed(&self) -> i32 {
        self.big.unwrap_or(4)
    }
}

fn files(phone: &MemoryPhone, ids: std::ops::RangeInclusive<i64>) -> Vec<BackupSource> {
    ids.map(|i| phone.add(i, 100)).collect()
}

fn run(target: &Scripted, control: &dyn Control, sources: &[BackupSource], tally: &mut Tally, sink: &mut Sink, copy: &(dyn Fn(&BackupSource, &dyn Halt) -> Result<Attempt, Fail> + Sync)) -> Result<BackupEnd, Fail> {
    run_noted(target, control, &NoNotes, sources, tally, sink, copy)
}

fn run_noted(target: &Scripted, control: &dyn Control, notes: &dyn RunNotes, sources: &[BackupSource], tally: &mut Tally, sink: &mut Sink, copy: &(dyn Fn(&BackupSource, &dyn Halt) -> Result<Attempt, Fail> + Sync)) -> Result<BackupEnd, Fail> {
    let cancel = Cancel::new();
    let clock = ManualClock::new(0);
    let copy = |s: &BackupSource, h: &dyn Halt, _p: &dyn Fn(u64)| copy(s, h);
    KeyedUploads { target, control, notes, cancel: &cancel, clock: &clock, copy: &copy, hasher: None, poll_ms: 20 }.run(sources, tally, sink)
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

/// A sink whose ledger refuses the row of file `refuses` for a reason that is not room.
struct Refusing {
    refuses: i64,
}

impl RunSink for Refusing {
    fn report(&mut self, _t: &Tally, _current: &str, _in_flight: u64) {}
    fn record(&mut self, s: &BackupSource) -> Result<(), Fail> {
        if s.media_id == self.refuses { Err(Fail::Ledger) } else { Ok(()) }
    }
    fn leave_alone(&mut self, _s: &BackupSource) -> Result<(), Fail> {
        Ok(())
    }
    fn record_duplicate(&mut self, _s: &BackupSource, _path: &str) -> Result<(), Fail> {
        Ok(())
    }
}

fn run_refusing(target: &Scripted, sources: &[BackupSource], sink: &mut Refusing, copy: &(dyn Fn(&BackupSource, &dyn Halt) -> Result<Attempt, Fail> + Sync)) -> Result<BackupEnd, Fail> {
    let cancel = Cancel::new();
    let clock = ManualClock::new(0);
    let copy = |s: &BackupSource, h: &dyn Halt, _p: &dyn Fn(u64)| copy(s, h);
    KeyedUploads { target, control: &Ctl::default(), notes: &NoNotes, cancel: &cancel, clock: &clock, copy: &copy, hasher: None, poll_ms: 20 }.run(sources, &mut Tally::default(), sink)
}

/// Kotlin's `unexpected`: a ledger that refused a write (the phone not full) is no ending of a run, and is what the run
/// fails with whatever ended it first. The file whose row it was arrived after the bucket had already ended the run.
#[test]
fn a_ledger_refusal_is_passed_on_though_another_failure_ended_the_run_first() {
    let phone = MemoryPhone::new();
    let target = Scripted::new(2);
    let both = Latch::new(2);
    let r = run_refusing(&target, &files(&phone, 1..=2), &mut Refusing { refuses: 2 }, &|s, _| {
        both.count_down();
        assert!(both.wait(10));
        if s.media_id == 1 {
            return Err(Fail::Cloud(CloudWhy::NotAllowed));
        }
        // The second file ends only once the first one's failure halted the run.
        assert!(target.halted.wait(10));
        Ok(Attempt::Copied(100))
    });
    assert_eq!(r, Err(Fail::Ledger), "not the consent that went first");
}

/// And it stays what the run fails with: a failure that comes after it does not replace it.
#[test]
fn a_failure_that_comes_after_a_ledger_refusal_does_not_replace_it() {
    let phone = MemoryPhone::new();
    let target = Scripted::new(2);
    let both = Latch::new(2);
    let r = run_refusing(&target, &files(&phone, 1..=2), &mut Refusing { refuses: 1 }, &|s, _| {
        both.count_down();
        assert!(both.wait(10));
        if s.media_id == 1 {
            return Ok(Attempt::Copied(100));
        }
        // The second file fails only once the first one's refused row halted the run.
        assert!(target.halted.wait(10));
        Err(Fail::Cloud(CloudWhy::NotAllowed))
    });
    assert_eq!(r, Err(Fail::Ledger));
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
            ..Ctl::default()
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

// ------------------------------------------------------------------------------------------- the host's upload controls

fn sorted(mut v: Vec<i64>) -> Vec<i64> {
    v.sort();
    v
}

/// Kotlin's `peaks`: nine files with `allowed` (given the files recorded so far) as the host's limit; the most that were in
/// flight while `wide` said the limit was lifted, and while it did not. The first `together` files that start while it is
/// lifted wait for each other (up to 5 s), so a slow machine cannot make the wide phase look narrower.
fn peaks(n: u32, allowed: impl Fn(usize) -> i32 + Send + Sync + 'static, wide: impl Fn(usize) -> bool + Sync, together: usize) -> (usize, usize) {
    let phone = MemoryPhone::new();
    let mut sink = Sink::default();
    let (done, d) = (sink.count.clone(), sink.count.clone());
    let ctl = Ctl { allowed: Some(Box::new(move || allowed(d.load(Ordering::SeqCst)))), ..Ctl::default() };
    let (running, narrow_peak, wide_peak) = (AtomicUsize::new(0), AtomicUsize::new(0), AtomicUsize::new(0));
    let barrier = Latch::new(together);
    let r = run(&Scripted::new(n), &ctl, &files(&phone, 1..=9), &mut Tally::default(), &mut sink, &|_, _| {
        let now = running.fetch_add(1, Ordering::SeqCst) + 1;
        let is_wide = wide(done.load(Ordering::SeqCst));
        let peak = if is_wide { &wide_peak } else { &narrow_peak };
        peak.fetch_max(now, Ordering::SeqCst);
        if is_wide {
            barrier.count_down();
            barrier.wait(5);
        } else {
            std::thread::sleep(std::time::Duration::from_millis(40));
        }
        // The peak is read again once the others of the phase are in: an upload that began before them is not the last to count.
        peak.fetch_max(running.load(Ordering::SeqCst), Ordering::SeqCst);
        running.fetch_sub(1, Ordering::SeqCst);
        Ok(Attempt::Copied(1))
    });
    assert_eq!(r, Ok(BackupEnd::Complete));
    assert_eq!(sorted(sink.recorded), (1..=9).collect::<Vec<i64>>(), "every file was copied");
    (narrow_peak.load(Ordering::SeqCst), wide_peak.load(Ordering::SeqCst))
}

#[test]
fn the_host_can_narrow_the_uploads_at_once_and_let_them_go_back_up_when_it_ends() {
    // The target allows three; the host says one until three files are done, then lifts it.
    let (narrow, wide) = peaks(3, |done| if done >= 3 { 3 } else { 1 }, |done| done >= 3, 3);
    assert_eq!(narrow, 1, "one at a time while the host narrows it");
    assert_eq!(wide, 3, "the full three again once it does not");
}

#[test]
fn the_host_never_raises_the_targets_own_count() {
    assert_eq!(peaks(2, |_| 99, |_| true, 2).1, 2, "a limit over the target's own changes nothing");
}

#[test]
fn a_limit_of_none_or_less_slows_the_run_to_one_at_a_time_and_does_not_end_it_with_files_untouched() {
    // peaks() checks that the run was Complete and every file was copied.
    assert_eq!(peaks(3, |_| 0, |_| false, 0).0, 1);
    assert_eq!(peaks(3, |_| -4, |_| false, 0).0, 1, "a negative limit is one too");
}

/// Kotlin's `startedWhileTheLimitWasLifted`: `count` files on three slots, the first held in flight by the test. The host's
/// limit is 1 until the test lifts it to 3 while the first file runs; after many looks of the run's thread (its poll is 20 ms)
/// the files that started by then are noted, and the first is let go. Answers those, the end, what was recorded, and the count.
fn started_while_the_limit_was_lifted(make: impl FnOnce(Box<dyn Fn() -> i32 + Send + Sync>) -> Ctl, count: i64) -> (Vec<i64>, BackupEnd, Vec<i64>, u32) {
    let phone = MemoryPhone::new();
    let target = Scripted::new(3);
    let lifted = Arc::new(AtomicBool::new(false));
    let l = lifted.clone();
    let ctl = make(Box::new(move || if l.load(Ordering::SeqCst) { 3 } else { 1 }));
    let started = Mutex::new(Vec::new());
    let (first, release) = (Latch::new(1), Latch::new(1));
    let sources = files(&phone, 1..=count);
    std::thread::scope(|scope| {
        let going = scope.spawn(|| {
            let (mut tally, mut sink) = (Tally::default(), Sink::default());
            let end = run(&target, &ctl, &sources, &mut tally, &mut sink, &|s, _| {
                started.lock().unwrap().push(s.media_id);
                if s.media_id == 1 {
                    first.count_down();
                    assert!(release.wait(10));
                }
                Ok(Attempt::Copied(1))
            });
            (end, sink.recorded, tally.done)
        });
        assert!(first.wait(10));
        lifted.store(true, Ordering::SeqCst);
        std::thread::sleep(std::time::Duration::from_millis(300));
        let while_it_ran = started.lock().unwrap().clone();
        release.count_down();
        let (end, recorded, done) = going.join().unwrap();
        (while_it_ran, end.unwrap(), recorded, done)
    })
}

#[test]
fn a_limit_lifted_while_a_file_runs_starts_nothing_until_the_next_file_ends() {
    // Every file start came after the pacer's check at a file end; a limit that goes up between two file ends is not such a check.
    let (while_it_ran, end, recorded, _) = started_while_the_limit_was_lifted(|limit| Ctl { allowed: Some(limit), ..Ctl::default() }, 5);
    assert_eq!(while_it_ran, vec![1], "nothing started while the first file was still in flight");
    assert_eq!(end, BackupEnd::Complete);
    assert_eq!(sorted(recorded), vec![1, 2, 3, 4, 5], "the limit went up at the first file's end, and every file was copied");
}

#[test]
fn a_limit_lifted_while_the_phone_says_pause_never_starts_a_file_and_a_pause_that_ends_uploads_ends_the_run() {
    let pausing = |limit| Ctl { allowed: Some(limit), between: Some(Box::new(|| false)), paused: Some(PauseKind::EndUploads), ..Ctl::default() };
    let (while_it_ran, end, recorded, done) = started_while_the_limit_was_lifted(pausing, 5);
    assert_eq!(while_it_ran, vec![1]);
    assert_eq!(end, BackupEnd::Stopped);
    assert_eq!(recorded, vec![1], "only the file in flight was copied");
    assert_eq!(done, 1);
}

#[test]
fn a_limit_lifted_while_a_battery_pause_holds_starts_no_file_and_the_one_in_flight_finishes() {
    let pausing = |limit| Ctl { allowed: Some(limit), between: Some(Box::new(|| false)), paused: Some(PauseKind::LetUploadsFinish), ..Ctl::default() };
    let (while_it_ran, end, recorded, _) = started_while_the_limit_was_lifted(pausing, 5);
    assert_eq!(while_it_ran, vec![1]);
    assert_eq!(end, BackupEnd::Stopped);
    assert_eq!(recorded, vec![1]);
}

/// What the run told its log of pauses and limits; `battery` opens at the first pause that lets the uploads finish.
struct Noted {
    pauses: Mutex<Vec<Option<PauseKind>>>,
    limits: Mutex<Vec<(u32, u32)>>,
    battery: Latch,
}

impl Noted {
    fn new() -> Noted {
        Noted { pauses: Mutex::new(Vec::new()), limits: Mutex::new(Vec::new()), battery: Latch::new(1) }
    }
}

impl RunNotes for Noted {
    fn paused(&self, kind: Option<PauseKind>, _held: bool) {
        self.pauses.lock().unwrap().push(kind);
        if kind == Some(PauseKind::LetUploadsFinish) {
            self.battery.count_down();
        }
    }
    fn uploads_limit(&self, allowed: u32, usual: u32) {
        self.limits.lock().unwrap().push((allowed, usual));
    }
}

/// Kotlin's `gatedRun`: `count` files whose copies are `copy` (given the latch the test opens at the end); once `in_flight`
/// files are in flight the test calls `then`, waits `release_after_ms` for the run's thread, and opens the latch. Answers the
/// end, the files that started and the ones recorded, both in order of their ids.
fn gated_run(target: &Scripted, ctl: &Ctl, notes: &Noted, count: i64, in_flight: usize, then: impl FnOnce(), release_after_ms: u64, copy: &(dyn Fn(&BackupSource, &Latch) -> Attempt + Sync)) -> (BackupEnd, Vec<i64>, Vec<i64>) {
    let phone = MemoryPhone::new();
    let sources = files(&phone, 1..=count);
    let started = Mutex::new(Vec::new());
    let (up, hold) = (Latch::new(in_flight), Latch::new(1));
    std::thread::scope(|scope| {
        let going = scope.spawn(|| {
            let mut sink = Sink::default();
            let end = run_noted(target, ctl, notes, &sources, &mut Tally::default(), &mut sink, &|s, _| {
                started.lock().unwrap().push(s.media_id);
                up.count_down();
                Ok(copy(s, &hold))
            });
            (end, sink.recorded)
        });
        assert!(up.wait(10));
        then();
        std::thread::sleep(std::time::Duration::from_millis(release_after_ms));
        hold.count_down();
        let (end, recorded) = going.join().unwrap();
        (end.unwrap(), sorted(started.lock().unwrap().clone()), sorted(recorded))
    })
}

fn urgent_when(on: &Arc<Mutex<Option<PauseKind>>>) -> Option<Box<dyn Fn() -> Option<PauseKind> + Send + Sync>> {
    let on = on.clone();
    Some(Box::new(move || *on.lock().unwrap()))
}

#[test]
fn a_pause_the_host_cannot_wait_for_ends_the_run_at_once_and_halts_the_uploads_without_a_file_ending() {
    let urgent = Arc::new(Mutex::new(None));
    let (target, notes) = (Scripted::new(3), Noted::new());
    let ctl = Ctl { urgent: urgent_when(&urgent), ..Ctl::default() };
    // The three copies wait for the halt, which only the urgent pause can bring: no file ends before it.
    let (end, started, _) = gated_run(&target, &ctl, &notes, 6, 3, || *urgent.lock().unwrap() = Some(PauseKind::EndUploads), 0, &|_, _| {
        assert!(target.halted.wait(10));
        Attempt::Stopped
    });
    assert_eq!(end, BackupEnd::Stopped);
    assert_eq!(started, vec![1, 2, 3], "no file started after it");
    assert_eq!(*notes.pauses.lock().unwrap(), vec![Some(PauseKind::EndUploads)]);
    assert_eq!(target.halts(), vec![true, false]);
}

#[test]
fn a_pause_that_lets_the_uploads_finish_starts_no_file_at_once_and_does_not_halt_them() {
    let urgent = Arc::new(Mutex::new(None));
    let (target, notes) = (Scripted::new(3), Noted::new());
    let ctl = Ctl { urgent: urgent_when(&urgent), ..Ctl::default() };
    let (end, started, recorded) = gated_run(&target, &ctl, &notes, 6, 3, || *urgent.lock().unwrap() = Some(PauseKind::LetUploadsFinish), 300, &|_, hold| {
        assert!(hold.wait(10));
        Attempt::Copied(1)
    });
    assert_eq!(end, BackupEnd::Stopped);
    assert_eq!(started, vec![1, 2, 3], "the three in flight finished, none started after the pause");
    assert_eq!(recorded, vec![1, 2, 3]);
    assert!(target.halts().is_empty(), "nothing was halted");
}

/// Kotlin's `batteryThenUrgent`: four files on three slots. The first ends at once and the pacer says to leave the phone alone
/// for the battery (the uploads in flight finish); the other two are long (they end when the run halts them, or when the test
/// lets them go). Once that pause is on record the host answers `answer` to the urgent check.
fn battery_then_urgent(target: &Scripted, notes: &Noted, answer: PauseKind, release_after_ms: u64) -> (BackupEnd, Vec<i64>, Vec<i64>) {
    let urgent = Arc::new(Mutex::new(None));
    let ctl = Ctl { between: Some(Box::new(|| false)), paused: Some(PauseKind::LetUploadsFinish), urgent: urgent_when(&urgent), ..Ctl::default() };
    let then = || {
        assert!(notes.battery.wait(10));
        *urgent.lock().unwrap() = Some(answer);
    };
    gated_run(target, &ctl, notes, 4, 3, then, release_after_ms, &|s, hold| {
        if s.media_id != 1 {
            if answer == PauseKind::EndUploads {
                assert!(target.halted.wait(10));
            } else {
                assert!(hold.wait(10));
            }
        }
        Attempt::Copied(1)
    })
}

#[test]
fn a_memory_shortage_ends_the_uploads_that_a_battery_pause_left_to_finish() {
    let (target, notes) = (Scripted::new(3), Noted::new());
    let (end, started, _) = battery_then_urgent(&target, &notes, PauseKind::EndUploads, 0);
    assert_eq!(end, BackupEnd::Stopped);
    assert_eq!(*notes.pauses.lock().unwrap(), vec![Some(PauseKind::LetUploadsFinish), Some(PauseKind::EndUploads)], "the battery's pause, then the memory's");
    assert_eq!(target.halts(), vec![true, false], "the uploads in flight were halted, not left to run to their end");
    assert_eq!(started, vec![1, 2, 3], "no file started after the pauses");
}

#[test]
fn a_repeated_let_them_finish_while_paused_is_not_a_line_every_second() {
    let (target, notes) = (Scripted::new(3), Noted::new());
    let (end, _, recorded) = battery_then_urgent(&target, &notes, PauseKind::LetUploadsFinish, 300);
    assert_eq!(end, BackupEnd::Stopped);
    assert_eq!(*notes.pauses.lock().unwrap(), vec![Some(PauseKind::LetUploadsFinish)], "one line for the pause, however often the host says the same");
    assert!(target.halts().is_empty(), "nothing was halted");
    assert_eq!(recorded, vec![1, 2, 3]);
}

#[test]
fn a_pause_the_host_cannot_wait_for_is_not_asked_once_every_file_has_started() {
    let urgent = Arc::new(Mutex::new(None));
    let (target, notes) = (Scripted::new(3), Noted::new());
    let ctl = Ctl { urgent: urgent_when(&urgent), ..Ctl::default() };
    let (end, _, recorded) = gated_run(&target, &ctl, &notes, 2, 2, || *urgent.lock().unwrap() = Some(PauseKind::EndUploads), 300, &|_, hold| {
        assert!(hold.wait(10));
        Attempt::Copied(1)
    });
    assert_eq!(end, BackupEnd::Complete, "the last files in flight are left to finish: nothing is waiting to start");
    assert_eq!(recorded, vec![1, 2]);
    assert!(notes.pauses.lock().unwrap().is_empty());
}

#[test]
fn the_log_is_told_when_the_limit_changes_and_not_when_it_does_not() {
    let phone = MemoryPhone::new();
    let notes = Noted::new();
    let mut sink = Sink::default();
    let done = sink.count.clone();
    // One at a time from the start; the host lifts it, and the run goes up at the end of the second file.
    let ctl = Ctl { allowed: Some(Box::new(move || if done.load(Ordering::SeqCst) >= 2 { 3 } else { 1 })), ..Ctl::default() };
    let r = run_noted(&Scripted::new(3), &ctl, &notes, &files(&phone, 1..=6), &mut Tally::default(), &mut sink, &|_, _| Ok(Attempt::Copied(1)));
    assert_eq!(r, Ok(BackupEnd::Complete));
    assert_eq!(*notes.limits.lock().unwrap(), vec![(1, 3), (3, 3)]);
    let quiet = Noted::new();
    run_noted(&Scripted::new(3), &Ctl::default(), &quiet, &files(&phone, 11..=16), &mut Tally::default(), &mut Sink::default(), &|_, _| Ok(Attempt::Copied(1))).unwrap();
    assert!(quiet.limits.lock().unwrap().is_empty(), "a limit that never changes says nothing");
}

#[test]
fn with_no_big_uploads_allowed_every_small_file_goes_first_and_then_one_big_file_at_a_time() {
    let phone = MemoryPhone::new();
    // Two videos first in the plan (the copies are scripted, so only the size the plan gives counts), then three photos.
    let sources: Vec<BackupSource> = (1..=5i64)
        .map(|i| {
            let mut s = phone.add(i, 100);
            if i <= 2 {
                s.size_bytes = gcb_engine::backup::slots::SMALL_BELOW;
            }
            s
        })
        .collect();
    let ctl = Ctl { big: Some(0), ..Ctl::default() };
    let (running, started) = (AtomicUsize::new(0), Mutex::new(Vec::new()));
    let r = run(&Scripted::new(3), &ctl, &sources, &mut Tally::default(), &mut Sink::default(), &|s, _| {
        started.lock().unwrap().push(s.media_id);
        let big = s.media_id <= 2;
        let now = running.fetch_add(1, Ordering::SeqCst) + 1;
        std::thread::sleep(std::time::Duration::from_millis(30));
        if big {
            assert_eq!((now, running.load(Ordering::SeqCst)), (1, 1), "a big file has the line to itself");
        }
        running.fetch_sub(1, Ordering::SeqCst);
        Ok(Attempt::Copied(1))
    });
    assert_eq!(r, Ok(BackupEnd::Complete));
    let started = started.lock().unwrap().clone();
    assert_eq!(sorted(started[..3].to_vec()), vec![3, 4, 5], "the photos first, though the videos are first in the plan");
    assert_eq!(started[3..], [1, 2]);
}

/// The seconds each file took, as the run told its log.
#[derive(Default)]
struct Took(Mutex<Vec<u64>>);

impl RunNotes for Took {
    fn file_ended(&self, _media_id: u64, _size: u64, seconds: u64, _outcome: &str) {
        self.0.lock().unwrap().push(seconds);
    }
}

#[test]
fn how_long_a_file_took_is_read_from_the_clock_that_only_goes_up_never_the_wall_clock() {
    // Kotlin `KeyedUploads.clock` is `System.nanoTime`: the user setting the phone's time back an hour during a file changes nothing.
    let phone = MemoryPhone::new();
    let target = Scripted::with(1, Arc::new(Latch::new(1)), Box::new(|_| Ok(false)));
    let (cancel, clock, took) = (Cancel::new(), ManualClock::new(1_800_000_000_000), Took::default());
    let copy = |_: &BackupSource, _: &dyn Halt, _: &dyn Fn(u64)| {
        clock.advance(7_000);
        clock.set(clock.now_ms() - 3_600_000);
        Ok(Attempt::Copied(10))
    };
    let (mut tally, mut sink) = (Tally::default(), Sink::default());
    let end = KeyedUploads { target: &target, control: &Ctl::default(), notes: &took, cancel: &cancel, clock: &clock, copy: &copy, hasher: None, poll_ms: 20 }.run(&files(&phone, 1..=1), &mut tally, &mut sink);
    assert_eq!(end, Ok(BackupEnd::Complete));
    assert_eq!(*took.0.lock().unwrap(), vec![7]);
}
