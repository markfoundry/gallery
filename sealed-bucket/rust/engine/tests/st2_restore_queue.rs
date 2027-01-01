//! The steps of a going restore queue (`cloud-restore.json.log`, Kotlin RestoreQueueLogTest's cases): one line a step
//! instead of the whole list, the same queue after a kill at any point, and no queue at all rather than a guess when the log
//! is not exactly this queue's. Then the bytes: a queue and a log a Kotlin build wrote are read and gone on from, and what
//! this engine writes is, byte for byte, the fixture a Kotlin build reads (`vectors/restore-queue`).

mod common;

use common::s4::vectors;
use common::s5::id;
use gcb_engine::error::RestoreStatus;
use gcb_engine::ports::{PortError, Store, StoreEntry};
use gcb_engine::restore::queue::{QueueData, QueueError, QueuedItem, RestoreQueueFile, RestoreWhy, Shown, Step, FILE_NAME};
use gcb_engine::testkit::{MemStore, SeqRng};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, OnceLock};

const ROW: &str = "content://media/external_primary/images/media/";
const LOG: &str = "cloud-restore.json.log";

fn stamp() -> String {
    "a".repeat(32)
}

/// How a save dies: nothing of it reaches the disk, half of its bytes do, or all of them (and the process is gone before
/// it knows).
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
enum Kill {
    Before,
    Half,
    Whole,
}

#[derive(Default)]
struct Seen {
    /// Every save so far: a whole one or a step.
    ops: usize,
    wholes: usize,
    whole_bytes: u64,
    last_whole: u64,
    steps: usize,
    step_bytes: u64,
    /// Which saves were whole.
    folds: Vec<usize>,
    /// The save that died was a step.
    died_in_step: Option<bool>,
}

/// The kept folder with its saves counted, one of them made to die, or every step refused for want of room.
#[derive(Default)]
struct Disk {
    inner: Arc<MemStore>,
    seen: Mutex<Seen>,
    kill: Option<(usize, Kill)>,
    no_room: AtomicBool,
    /// A log that will not be deleted (the kill between a whole save and the removal of the old log).
    log_stays: AtomicBool,
}

impl Disk {
    fn over(inner: &Arc<MemStore>) -> Disk {
        Disk { inner: inner.clone(), ..Disk::default() }
    }

    fn dying(inner: &Arc<MemStore>, at: usize, how: Kill) -> Disk {
        Disk { kill: Some((at, how)), ..Disk::over(inner) }
    }

    fn seen(&self) -> std::sync::MutexGuard<'_, Seen> {
        self.seen.lock().unwrap()
    }

    /// The whole saves and the steps so far.
    fn saves(&self) -> (usize, usize) {
        let s = self.seen();
        (s.wholes, s.steps)
    }
}

fn killed() -> PortError {
    PortError::Failed { what: "killed".to_owned() }
}

impl Store for Disk {
    fn read(&self, name: String) -> Result<Option<Vec<u8>>, PortError> {
        self.inner.read(name)
    }
    fn read_range(&self, name: String, offset: u64, len: u64) -> Result<Option<Vec<u8>>, PortError> {
        self.inner.read_range(name, offset, len)
    }
    fn replace(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError> {
        let mut s = self.seen();
        s.ops += 1;
        if self.kill.is_some_and(|(at, _)| at == s.ops) {
            // Written beside and never renamed: the file is the one of before, whatever reached the disk.
            s.died_in_step = Some(false);
            return Err(killed());
        }
        s.wholes += 1;
        s.whole_bytes += bytes.len() as u64;
        s.last_whole = bytes.len() as u64;
        let at = s.ops;
        s.folds.push(at);
        self.inner.replace(name, bytes)
    }
    fn append(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError> {
        let mut s = self.seen();
        s.ops += 1;
        if let Some((_, how)) = self.kill.filter(|(at, _)| *at == s.ops) {
            s.died_in_step = Some(true);
            match how {
                Kill::Before => {}
                Kill::Half => self.inner.append(name, bytes[..bytes.len() / 2].to_vec())?,
                Kill::Whole => self.inner.append(name, bytes)?,
            }
            return Err(killed());
        }
        if self.no_room.load(Ordering::SeqCst) {
            self.inner.append(name, bytes[..bytes.len() / 3].to_vec())?;
            return Err(PortError::Full);
        }
        s.steps += 1;
        s.step_bytes += bytes.len() as u64;
        self.inner.append(name, bytes)
    }
    fn delete(&self, name: String) -> Result<(), PortError> {
        if name == LOG && self.log_stays.load(Ordering::SeqCst) {
            return Err(PortError::Failed { what: "busy".to_owned() });
        }
        self.inner.delete(name)
    }
    fn list(&self, prefix: String) -> Result<Vec<StoreEntry>, PortError> {
        self.inner.list(prefix)
    }
    fn touch(&self, name: String) -> Result<(), PortError> {
        self.inner.touch(name)
    }
    fn free_bytes(&self) -> u64 {
        self.inner.free_bytes()
    }
    fn locate(&self, _: String) -> Option<String> {
        None
    }
}

/// The host's random bytes: one source for every queue object of this file, so no two whole saves share a generation.
fn rng() -> Arc<SeqRng> {
    static RNG: OnceLock<Arc<SeqRng>> = OnceLock::new();
    RNG.get_or_init(Default::default).clone()
}

/// A queue object of its own over `store`, as a new process makes one.
fn queue_over(store: Arc<dyn Store>) -> RestoreQueueFile {
    RestoreQueueFile::new(store, Some(stamp())).stepping(rng())
}

fn queue(keep: &Arc<MemStore>) -> RestoreQueueFile {
    queue_over(keep.clone())
}

fn keyless(keep: &Arc<MemStore>) -> RestoreQueueFile {
    RestoreQueueFile::new(keep.clone(), None).stepping(rng())
}

/// A queue whose generations are the same run after run (the fixture's bytes).
fn counted(keep: &Arc<MemStore>) -> RestoreQueueFile {
    RestoreQueueFile::new(keep.clone(), Some(stamp())).stepping(Arc::new(SeqRng::default()))
}

fn items(list: &[(u32, u64)]) -> Vec<(String, u64)> {
    list.iter().map(|(n, s)| (id(*n), *s)).collect()
}

fn text(keep: &MemStore, name: &str) -> String {
    String::from_utf8(keep.get(name).unwrap_or_else(|| panic!("no {name}"))).unwrap()
}

fn log_lines(keep: &MemStore) -> Vec<String> {
    text(keep, LOG).lines().map(str::to_owned).collect()
}

fn with(data: &QueueData, index: usize, change: impl FnOnce(&mut QueuedItem)) -> QueueData {
    let mut next = data.clone();
    change(&mut next.items[index]);
    next
}

type Change = Box<dyn Fn(&mut QueuedItem)>;

/// The saves an engine makes for item `i`, in its order: the hidden row, its bytes, the publish, the ledger row.
fn steps_of(i: usize, size: u64) -> Vec<Change> {
    let n = 1000 + i as i64;
    vec![
        Box::new(move |it| {
            it.step = Step::Writing;
            it.uri = Some(format!("{ROW}{n}"));
            it.done = 0;
        }),
        Box::new(move |it| it.done = size),
        Box::new(move |it| {
            it.step = Step::Published;
            it.done = size;
            it.shown = Some(Shown { media_id: n, size_bytes: size, modified_ms: 1_700_000_000_000 + i as i64 });
        }),
        Box::new(|it| it.step = Step::Restored),
    ]
}

#[test]
fn a_step_of_a_going_queue_is_one_line_in_the_log_and_the_file_is_not_written_again() {
    let keep = Arc::new(MemStore::new());
    let disk = Arc::new(Disk::over(&keep));
    let q = queue_over(disk.clone());
    let mut data = q.begin(&items(&[(1, 100), (2, 200)]), false).unwrap().unwrap();
    let begun = text(&keep, FILE_NAME);
    assert!(keep.get(LOG).is_none(), "nothing to log yet");
    for i in 0..2 {
        for change in steps_of(i, data.items[i].size) {
            data = with(&data, i, change);
            q.save(&data).unwrap();
            assert_eq!(queue(&keep).load(), Some(data.clone()), "a new object (a new process) reads the queue as saved");
            assert_eq!(keyless(&keep).load(), Some(data.clone()), "the keyless view reads the same");
        }
    }
    assert_eq!(disk.seen().wholes, 1, "the list was written whole once, by begin");
    assert_eq!(text(&keep, FILE_NAME), begun);
    assert_eq!(log_lines(&keep).len(), 1 + 8, "a first line and one line a step");
    assert_eq!(q.uris(), vec![format!("{ROW}1000"), format!("{ROW}1001")], "a row named only in the log is still the queue's to delete");
    assert!(!text(&keep, LOG).contains("name"), "ids, rows and counts only");
    // The bytes of a step, as Android's org.json spells them.
    let lines = log_lines(&keep);
    let generation = &begun[14..30];
    assert!(begun.starts_with(&format!("{{\"v\":2,\"gen\":\"{generation}\",\"stamp\":\"{}\",\"status\":\"GOING\"", stamp())), "{begun}");
    assert_eq!(lines[0], format!("{{\"jv\":1,\"g\":\"{generation}\"}}"));
    assert_eq!(lines[1], format!("{{\"n\":1,\"i\":0,\"item\":{{\"id\":\"{}\",\"s\":100,\"step\":\"WRITING\",\"done\":0,\"uri\":\"{}1000\"}}}}", id(1), ROW.replace('/', "\\/")));
}

#[test]
fn a_restore_of_15000_items_writes_megabytes_not_the_whole_list_at_every_step() {
    let keep = Arc::new(MemStore::new());
    let disk = Arc::new(Disk::over(&keep));
    let q = queue_over(disk.clone());
    let n = 15_000usize;
    let most: u64 = 64 << 20;
    let all: Vec<(String, u64)> = (1..=n).map(|i| (id(i as u32), 3_000_000 + i as u64)).collect();
    let mut data = q.begin(&all, false).unwrap().unwrap();
    let mut saves = 0u64;
    // What saving the list whole at every step would have written: the size of the list as last written whole, once a save.
    let mut as_before = 0u64;
    for i in 0..n {
        for change in steps_of(i, data.items[i].size) {
            change(&mut data.items[i]);
            q.save(&data).unwrap();
            saves += 1;
            let s = disk.seen();
            as_before += s.last_whole;
            // Stops at once past the most it allows: a build that saves whole again fails here without writing gigabytes.
            assert!(s.whole_bytes + s.step_bytes <= most, "more than {most} bytes written after {} whole saves", s.wholes);
        }
    }
    assert_eq!(queue(&keep).load(), Some(data));
    let s = disk.seen();
    let written = s.whole_bytes + s.step_bytes;
    println!("restore queue, {n} items, {saves} saves: {written} bytes written ({} whole saves of {} bytes, {} bytes of steps); whole at every save: {as_before} bytes", s.wholes, s.whole_bytes, s.step_bytes);
    assert!(as_before > 100 << 30, "whole saves were about 150 GB: {as_before}");
    assert!(written <= most, "under 64 MiB in all: {written}");
    assert!((2..=12).contains(&s.wholes), "the log is folded into the file now and then, not at every step: {}", s.wholes);
    assert!(keep.get(LOG).map_or(0, |l| l.len()) <= keep.get(FILE_NAME).unwrap().len(), "the log never outgrows the file");
}

/// A script of saves that crosses the point where the log is folded into the file: the queue after each save.
fn script(begun: &QueueData) -> Vec<QueueData> {
    let mut out = Vec::new();
    let mut d = begun.clone();
    let mut i = 0usize;
    while out.len() < 420 {
        let index = i % d.items.len();
        let size = d.items[index].size;
        for change in steps_of(index, size) {
            d = with(&d, index, change);
            out.push(d.clone());
        }
        for k in 1..=12u64 {
            d = with(&d, index, |it| {
                it.step = Step::Writing;
                it.uri = Some(format!("{ROW}{}", 5000 + i));
                it.done = size * k / 12;
                it.shown = None;
            });
            out.push(d.clone());
        }
        d = with(&d, index, |it| {
            it.step = Step::Failed;
            it.why = Some(RestoreWhy::Damaged);
            it.uri = None;
            it.done = 0;
        });
        out.push(d.clone());
        i += 1;
    }
    out
}

fn begin(keep: &Arc<MemStore>) -> QueueData {
    let five: Vec<(u32, u64)> = (1..=5).map(|i| (i, 1200 * u64::from(i))).collect();
    queue(keep).begin(&items(&five), true).unwrap().unwrap()
}

#[test]
fn a_kill_at_any_save_leaves_the_queue_of_before_it_or_of_after_it_and_the_next_run_goes_on_to_the_same_end() {
    // Which saves fold the log into the file (whole saves after the run's first): kills around them matter most.
    let folds = {
        let keep = Arc::new(MemStore::new());
        let begun = begin(&keep);
        let disk = Arc::new(Disk::over(&keep));
        let q = queue_over(disk.clone());
        for s in script(&begun) {
            q.save(&s).unwrap();
        }
        disk.seen().folds.clone()
    };
    assert_eq!(folds.first(), Some(&1), "a run's first save is whole");
    assert!(folds.len() >= 2, "the script folds the log into the file at least once: {folds:?}");
    let size = script(&begin(&Arc::new(MemStore::new()))).len();
    let mut kills: Vec<usize> = (1..=40).chain(folds.iter().flat_map(|f| f.saturating_sub(3)..=f + 3)).chain(size - 3..=size).filter(|k| (1..=size).contains(k)).collect();
    kills.sort_unstable();
    kills.dedup();
    for mode in [Kill::Before, Kill::Half, Kill::Whole] {
        for &k in &kills {
            let keep = Arc::new(MemStore::new());
            let begun = begin(&keep);
            let states = script(&begun);
            let disk = Arc::new(Disk::dying(&keep, k, mode));
            let q = queue_over(disk.clone());
            let died = states.iter().map(|s| q.save(s)).find(Result::is_err);
            assert_eq!(died, Some(Err(QueueError::Port(killed()))), "save {k} was to die");
            let in_step = disk.seen().died_in_step.expect("a save died");
            let at = format!("{mode:?}, save {k} ({})", if in_step { "a step" } else { "a whole save" });
            assert_eq!(disk.seen().ops, k, "{at}: every save is one write");
            // A step is there once its line is whole; a whole save only once it is renamed, which the kill came before.
            let there = if mode == Kill::Whole && in_step { k } else { k - 1 };
            let now = if there == 0 { &begun } else { &states[there - 1] };
            assert_eq!(queue(&keep).load().as_ref(), Some(now), "{at}");
            assert_eq!(keyless(&keep).load().as_ref(), Some(now), "{at}: the keyless view");
            // The next run: a new object, from what the disk says, to the end.
            let next = queue(&keep);
            for s in &states[there..] {
                next.save(s).unwrap();
            }
            assert_eq!(queue(&keep).load().as_ref(), states.last(), "{at}: the rest");
        }
    }
}

fn generation_of(keep: &MemStore) -> String {
    let v = gcb_core::json::parse_bytes(&keep.get(FILE_NAME).unwrap()).unwrap();
    match v.get("gen") {
        Some(gcb_core::json::Value::Str(g)) => g.clone(),
        other => panic!("no generation: {other:?}"),
    }
}

fn version_of(keep: &MemStore) -> Option<i64> {
    match gcb_core::json::parse_bytes(&keep.get(FILE_NAME).unwrap()).unwrap().get("v") {
        Some(gcb_core::json::Value::Int(v)) => Some(*v),
        _ => None,
    }
}

/// A going queue of three items with two steps in its log; answers the queue as saved.
fn two_steps(keep: &Arc<MemStore>) -> QueueData {
    let q = queue(keep);
    let mut data = q.begin(&items(&[(1, 100), (2, 200), (3, 300)]), false).unwrap().unwrap();
    for change in steps_of(0, 100).into_iter().take(2) {
        data = with(&data, 0, change);
        q.save(&data).unwrap();
    }
    assert_eq!(log_lines(keep).len(), 3);
    data
}

fn write_log(keep: &MemStore, text: &str) {
    keep.replace(LOG.to_owned(), text.as_bytes().to_vec()).unwrap();
}

fn joined(lines: &[String]) -> String {
    lines.iter().map(|l| format!("{l}\n")).collect()
}

#[test]
fn a_last_line_cut_short_did_not_happen_and_is_not_built_on() {
    let keep = Arc::new(MemStore::new());
    let data = two_steps(&keep);
    let whole = text(&keep, LOG);
    let third = format!("{{\"n\":3,\"i\":1,\"item\":{{\"id\":\"{}\",\"s\":200,\"step\":\"HERE\",\"done\":0}}}}", id(2));
    write_log(&keep, &format!("{whole}{}", &third[..third.len() - 9]));
    assert_eq!(queue(&keep).load(), Some(data.clone()), "a line with no end is a step that was not saved");
    write_log(&keep, &format!("{whole}{third}\n"));
    assert_eq!(queue(&keep).load(), Some(with(&data, 1, |it| it.step = Step::Here)), "with its end it is one");
    // A new run after the cut line: its first save is whole, so nothing is ever added after half a line.
    write_log(&keep, &format!("{whole}{}", &third[..third.len() - 9]));
    let next = with(&data, 2, |it| it.step = Step::InTrash);
    queue(&keep).save(&next).unwrap();
    assert!(keep.get(LOG).is_none());
    assert_eq!(queue(&keep).load(), Some(next));
}

#[test]
fn a_last_line_that_has_its_end_and_is_no_json_did_not_happen_and_the_next_run_goes_on_from_before_it() {
    let keep = Arc::new(MemStore::new());
    let data = two_steps(&keep);
    let lines = log_lines(&keep);
    // A sector torn at power loss: the last step's line is there with its end, and is not what was written.
    for torn in ["{\"n\":2,\"i\":0,\"item\":{\"id\":\"".to_owned(), "\u{0}".repeat(40), "}}}}".to_owned(), "x".to_owned()] {
        write_log(&keep, &joined(&[lines[0].clone(), lines[1].clone(), torn]));
        let before = queue(&keep).load();
        assert_eq!(before, Some(with(&data, 0, |it| it.done = 0)), "the queue of before that save");
        assert_eq!(keyless(&keep).load(), before);
    }
    // Only the first line, torn: no step is read.
    write_log(&keep, "{\"jv\":1,\"g\n");
    assert_eq!(queue(&keep).load(), Some(with(&data, 0, |it| *it = QueuedItem::new(&it.id, it.size))));
    // The next run saves whole first, so nothing is ever added after the torn line.
    write_log(&keep, &joined(&[lines[0].clone(), lines[1].clone(), "}}}}".to_owned()]));
    let q = queue(&keep);
    let next = with(&q.load().unwrap(), 1, |it| it.step = Step::Here);
    q.save(&next).unwrap();
    assert!(keep.get(LOG).is_none());
    assert_eq!(queue(&keep).load(), Some(next));
}

#[test]
fn a_log_that_is_not_exactly_this_queues_steps_is_no_queue_never_a_guess() {
    let keep = Arc::new(MemStore::new());
    let data = two_steps(&keep);
    let lines = log_lines(&keep);
    let item = format!("{{\"id\":\"{}\",\"s\":200,\"step\":\"HERE\",\"done\":0}}", id(2));
    let plus = |more: String| [lines.clone(), vec![more]].concat();
    let cut = |l: &str, n: usize| l[..l.len() - n].to_owned();
    let bad: Vec<(&str, Vec<String>)> = vec![
        ("a newer log", [vec![lines[0].replace("\"jv\":1", "\"jv\":2")], lines[1..].to_vec()].concat()),
        ("a first line with a name this build does not know", [vec![format!("{},\"x\":1}}", cut(&lines[0], 1))], lines[1..].to_vec()].concat()),
        ("a step with a name this build does not know", plus(format!("{{\"n\":3,\"i\":1,\"item\":{item},\"then\":\"RESTORED\"}}"))),
        ("a kind of step this build does not know", plus("{\"n\":3,\"status\":\"DONE\"}".to_owned())),
        ("a step of the item that this build does not know", plus(format!("{{\"n\":3,\"i\":1,\"item\":{}}}", item.replace("HERE", "MOVED")))),
        ("a step out of turn", plus(format!("{{\"n\":4,\"i\":1,\"item\":{item}}}"))),
        ("a step missing", vec![lines[0].clone(), lines[2].clone()]),
        ("a step twice", plus(lines[2].clone())),
        ("a place the queue does not have", plus(format!("{{\"n\":3,\"i\":3,\"item\":{item}}}"))),
        ("another item at that place", plus(format!("{{\"n\":3,\"i\":0,\"item\":{item}}}"))),
        ("another size", plus(format!("{{\"n\":3,\"i\":1,\"item\":{}}}", item.replace("\"s\":200", "\"s\":201")))),
        ("a row that is not a MediaStore row", plus(format!("{{\"n\":3,\"i\":1,\"item\":{},\"uri\":\"file:///sdcard/a.jpg\"}}}}", cut(&item.replace("HERE", "WRITING"), 1)))),
        ("a line before the last that does not parse", vec![lines[0].clone(), lines[1].clone(), "{\"n\":2,\u{0}\u{0}".to_owned(), format!("{{\"n\":3,\"i\":1,\"item\":{item}}}")]),
        ("a first line that does not parse, with steps after it", [vec![cut(&lines[0], 4)], lines[1..].to_vec()].concat()),
        ("a last line that parses and is not this queue's step", plus("{\"n\":3,\"i\":1}".to_owned())),
        ("an empty line between steps", vec![lines[0].clone(), lines[1].clone(), String::new(), lines[2].clone()]),
    ];
    for (what, text) in bad {
        write_log(&keep, &joined(&text));
        assert_eq!(queue(&keep).load(), None, "{what}");
        assert_eq!(keyless(&keep).load(), None, "{what}: the keyless view");
        assert_eq!(keyless(&keep).stop(), Ok(None), "{what}: nothing is changed by a Stop");
        assert!(queue(&keep).uris().is_empty(), "{what}: no row is named");
    }
    write_log(&keep, &joined(&lines));
    assert_eq!(queue(&keep).load(), Some(data));
}

#[test]
fn a_log_of_another_generation_is_one_the_file_already_holds_and_is_not_read() {
    let keep = Arc::new(MemStore::new());
    let data = two_steps(&keep);
    let old = keep.get(LOG).unwrap();
    let before = generation_of(&keep);
    // A whole save, then a kill before the old log was removed: the new file holds every step, the log is of the file before it.
    let next = with(&data, 1, |it| it.step = Step::Here);
    queue(&keep).save(&next).unwrap();
    assert_ne!(generation_of(&keep), before, "each whole save of a going queue is a new generation");
    keep.replace(LOG.to_owned(), old).unwrap();
    assert_eq!(queue(&keep).load(), Some(next.clone()));
    // A step is never added to it: the next save is whole and removes it.
    let q = queue(&keep);
    let last = with(&next, 2, |it| it.step = Step::Here);
    q.save(&last).unwrap();
    assert!(keep.get(LOG).is_none());
    assert_eq!(queue(&keep).load(), Some(last));
}

#[test]
fn a_whole_save_whose_old_log_would_not_go_adds_no_step_to_it() {
    let keep = Arc::new(MemStore::new());
    let data = two_steps(&keep);
    let old = text(&keep, LOG);
    let disk = Arc::new(Disk::over(&keep));
    disk.log_stays.store(true, Ordering::SeqCst);
    let q = queue_over(disk.clone());
    let one = with(&data, 1, |it| it.step = Step::Here);
    q.save(&one).unwrap();
    assert_eq!(text(&keep, LOG), old, "the old log is still there");
    assert_eq!(queue(&keep).load(), Some(one.clone()), "and is of the file before: not read");
    let two = with(&one, 2, |it| it.step = Step::Here);
    q.save(&two).unwrap();
    assert_eq!(disk.seen().steps, 0, "no step is added to a log that is not this file's");
    assert_eq!(disk.seen().wholes, 2);
    assert_eq!(queue(&keep).load(), Some(two));
}

#[test]
fn any_other_change_folds_the_log_into_the_file_and_an_older_build_never_reads_a_file_without_its_steps() {
    let keep = Arc::new(MemStore::new());
    let data = two_steps(&keep);
    assert_eq!(version_of(&keep), Some(2), "a going queue is of the version an older build reads as no queue");
    let worker = queue(&keep);
    worker.save(&data).unwrap();
    let one = with(&data, 1, |it| it.step = Step::Here);
    worker.save(&one).unwrap();
    assert!(keep.get(LOG).is_some());
    // The card's Stop, from another object with no key: whole, the steps in it, the log gone, and the old version again.
    let stopped = keyless(&keep).stop().unwrap().unwrap();
    assert_eq!(stopped, QueueData { status: RestoreStatus::Stopped, ..one.clone() });
    assert!(keep.get(LOG).is_none());
    assert_eq!(version_of(&keep), Some(1));
    assert!(!text(&keep, FILE_NAME).contains("\"gen\""));
    assert_eq!(queue(&keep).load(), Some(stopped));
    // The worker's object knows another save came between: it adds no step to a log that is gone.
    let two = with(&one, 2, |it| it.step = Step::Here);
    worker.save(&two).unwrap();
    assert_eq!(queue(&keep).load(), Some(two));
    assert!(keep.get(LOG).is_none(), "its own save was whole");
}

#[test]
fn a_save_by_a_queue_object_of_another_lock_is_seen_in_the_files_and_never_stepped_over() {
    // Two store objects with no address of their own share no lock and no count of saves (a host whose worker and card
    // are two processes): what the other did is told from the files alone.
    let keep = Arc::new(MemStore::new());
    let data = two_steps(&keep);
    let mine = Arc::new(Disk::over(&keep));
    let worker = queue_over(mine.clone());
    worker.save(&data).unwrap();
    // The other saves whole between two saves of the worker, which has no step in the log yet: no log before, none after.
    let other = queue_over(Arc::new(Disk::over(&keep)));
    let theirs = with(&data, 1, |it| it.step = Step::Here);
    other.save(&theirs).unwrap();
    assert!(keep.get(LOG).is_none());
    // The worker's next save changes one item of what it saved last: a step, were the file still its own.
    let one = with(&data, 0, |it| it.step = Step::Restored);
    worker.save(&one).unwrap();
    assert_eq!(mine.saves(), (2, 0), "a file of another generation: the worker's save is whole");
    assert_eq!(queue(&keep).load(), Some(one.clone()), "a step after the other's file would have been a line nobody reads");
    // The other goes on with a whole save and a step of its own; the worker's next save is whole again.
    let theirs = with(&one, 1, |it| it.step = Step::InTrash);
    other.save(&theirs).unwrap();
    let theirs = with(&theirs, 1, |it| it.step = Step::Here);
    other.save(&theirs).unwrap();
    assert!(keep.get(LOG).is_some(), "the other's second save was a step");
    let two = with(&one, 2, |it| it.step = Step::Here);
    worker.save(&two).unwrap();
    assert_eq!(mine.saves(), (3, 0));
    assert_eq!(queue(&keep).load(), Some(two.clone()));
    // The other goes on after the worker's whole save: its log is gone and the file is not its generation.
    let three = with(&theirs, 2, |it| it.step = Step::InTrash);
    other.save(&three).unwrap();
    assert_eq!(queue(&keep).load(), Some(three));
}

#[test]
fn a_log_that_is_not_as_this_object_left_it_takes_no_step() {
    let keep = Arc::new(MemStore::new());
    let data = two_steps(&keep);
    let disk = Arc::new(Disk::over(&keep));
    let q = queue_over(disk.clone());
    q.save(&data).unwrap();
    let one = with(&data, 1, |it| it.step = Step::Here);
    q.save(&one).unwrap();
    assert_eq!(disk.saves(), (1, 1));
    let whole = text(&keep, LOG);
    // Longer by a byte, shorter by one, gone, and empty: each is a log this object did not leave.
    let changed = [Some(format!("{whole}x")), Some(whole[..whole.len() - 1].to_owned()), None, Some(String::new())];
    let mut now = one;
    for (n, log) in changed.into_iter().enumerate() {
        // As the object left it: a step.
        now = with(&now, 2, |it| it.done += 1);
        q.save(&now).unwrap();
        let before = disk.saves();
        match &log {
            Some(text) => write_log(&keep, text),
            None => keep.delete(LOG.to_owned()).unwrap(),
        }
        now = with(&now, 2, |it| it.done += 1);
        q.save(&now).unwrap();
        assert_eq!(disk.saves(), (before.0 + 1, before.1), "case {n}: whole, no line after a log it does not know");
        assert!(keep.get(LOG).is_none(), "case {n}");
        assert_eq!(queue(&keep).load(), Some(now.clone()), "case {n}");
    }
}

#[test]
fn a_queue_file_of_an_older_build_is_read_and_goes_on() {
    let keep = Arc::new(MemStore::new());
    // As the build before the log wrote a going queue: version 1, no generation, every step in the file.
    let old_file = format!(
        "{{\"v\":1,\"stamp\":\"{}\",\"status\":\"GOING\",\"metered\":true,\"need\":0,\"orphans\":[\"{ROW}7\"],\"items\":[{{\"id\":\"{}\",\"s\":100,\"step\":\"WRITING\",\"done\":40,\"uri\":\"{ROW}8\"}},{{\"id\":\"{}\",\"s\":200,\"step\":\"WAITING\",\"done\":0}}]}}",
        stamp(),
        id(1),
        id(2)
    );
    keep.replace(FILE_NAME.to_owned(), old_file.into_bytes()).unwrap();
    // A log left beside it is not its own (it names no generation): not read.
    write_log(&keep, &format!("{{\"jv\":1,\"g\":\"00\"}}\n{{\"n\":1,\"i\":1,\"item\":{{\"id\":\"{}\",\"s\":200,\"step\":\"HERE\",\"done\":0}}}}\n", id(2)));
    let old = QueueData {
        allow_metered: true,
        orphans: vec![format!("{ROW}7")],
        ..QueueData::new(RestoreStatus::Going, vec![QueuedItem { step: Step::Writing, uri: Some(format!("{ROW}8")), done: 40, ..QueuedItem::new(&id(1), 100) }, QueuedItem::new(&id(2), 200)])
    };
    assert_eq!(queue(&keep).load(), Some(old.clone()));
    let q = queue(&keep);
    let next = with(&old, 0, |it| it.done = 100);
    q.save(&next).unwrap();
    assert!(keep.get(LOG).is_none(), "the first save is whole and removes what was beside it");
    let then = with(&next, 1, |it| it.step = Step::Here);
    q.save(&then).unwrap();
    assert_eq!(log_lines(&keep).len(), 2);
    assert_eq!(queue(&keep).load(), Some(then));
}

#[test]
fn a_step_that_could_not_be_written_is_not_built_on_and_removing_the_queue_removes_its_log() {
    let keep = Arc::new(MemStore::new());
    let disk = Arc::new(Disk::over(&keep));
    let q = queue_over(disk.clone());
    let mut data = q.begin(&items(&[(1, 100), (2, 200)]), false).unwrap().unwrap();
    data = with(&data, 0, |it| it.step = Step::Here);
    q.save(&data).unwrap();
    disk.no_room.store(true, Ordering::SeqCst);
    assert_eq!(q.save(&with(&data, 1, |it| it.step = Step::Here)), Err(QueueError::Port(PortError::Full)), "the save was to fail");
    assert_eq!(queue(&keep).load(), Some(data.clone()), "the step did not happen");
    disk.no_room.store(false, Ordering::SeqCst);
    let next = with(&data, 1, |it| it.step = Step::InTrash);
    q.save(&next).unwrap();
    assert!(keep.get(LOG).is_none(), "the save after a failed one is whole: nothing follows half a line");
    assert_eq!(queue(&keep).load(), Some(next.clone()));
    q.save(&with(&next, 0, |it| it.step = Step::InTrash)).unwrap();
    assert!(keep.get(LOG).is_some());
    keyless(&keep).delete().unwrap();
    assert!(keep.get(FILE_NAME).is_none());
    assert!(keep.get(LOG).is_none(), "the log goes with its queue");
    assert_eq!(q.save(&next), Err(QueueError::Gone), "a removed queue must not be made again");
    assert!(keep.get(LOG).is_none());
}

#[test]
fn a_queue_object_with_no_source_of_generations_saves_whole_in_the_version_an_older_build_reads() {
    let keep = Arc::new(MemStore::new());
    let disk = Arc::new(Disk::over(&keep));
    let q = RestoreQueueFile::new(disk.clone(), Some(stamp()));
    let mut data = q.begin(&items(&[(1, 100), (2, 200)]), false).unwrap().unwrap();
    for i in 0..2 {
        data = with(&data, i, |it| it.step = Step::Here);
        q.save(&data).unwrap();
    }
    assert_eq!(disk.saves(), (3, 0));
    assert_eq!(version_of(&keep), Some(1));
    assert!(keep.get(LOG).is_none());
    assert_eq!(queue(&keep).load(), Some(data));
}

#[test]
fn a_deleted_id_ends_what_is_not_on_the_phone_yet_and_leaves_what_is() {
    let keep = Arc::new(MemStore::new());
    let q = queue(&keep);
    let data = q.begin(&items(&[(1, 10), (2, 20), (3, 30), (4, 40), (5, 50)]), false).unwrap().unwrap();
    let row = format!("{ROW}9");
    let mut set = data.clone();
    set.items[1] = QueuedItem { step: Step::Writing, uri: Some(row.clone()), done: 5, ..data.items[1].clone() };
    set.items[2] = QueuedItem { step: Step::Published, uri: Some(format!("{ROW}7")), done: 30, shown: Some(Shown { media_id: 7, size_bytes: 30, modified_ms: 1_700_000_000_000 }), ..data.items[2].clone() };
    set.items[3] = QueuedItem { step: Step::Failed, why: Some(RestoreWhy::Damaged), ..data.items[3].clone() };
    q.save(&set).unwrap();
    let ids = |list: &[u32]| list.iter().map(|n| id(*n)).collect::<std::collections::HashSet<_>>();
    let after = q.end_deleted(&ids(&[1, 2, 3, 4])).unwrap().unwrap();
    assert_eq!(after.items.iter().map(|i| i.step).collect::<Vec<_>>(), vec![Step::Failed, Step::Failed, Step::Published, Step::Failed, Step::Waiting]);
    let deleted = Some(RestoreWhy::DeletedFromBackup);
    assert_eq!(after.items.iter().map(|i| i.why).collect::<Vec<_>>(), vec![deleted, deleted, None, deleted, None]);
    assert_eq!(after.orphans, vec![row], "nothing of a part written is kept, and its hidden row goes with the next run");
    assert_eq!((after.items[1].uri.clone(), after.items[1].done), (None, 0));
    assert_eq!(after.status, RestoreStatus::Going, "the queue goes on for the rest");
    assert_eq!(queue(&keep).load(), Some(after.clone()), "saved");
    assert!(text(&keep, FILE_NAME).contains("\"why\":\"DELETED_FROM_BACKUP\""), "in Kotlin's name for it");
    assert_eq!(q.end_deleted(&ids(&[1, 2])), Ok(Some(after.clone())), "asked again, nothing changes");
    assert_eq!(after.state().failed, std::collections::HashMap::from([(RestoreWhy::DeletedFromBackup, 3)]));
    q.delete().unwrap();
    assert_eq!(q.end_deleted(&ids(&[1])), Ok(None), "no queue, nothing to end");
}

// ------------------------------------------------------------------------------------- the bytes, both ways with Kotlin

/// The fixture's queue (`vectors/restore-queue`, the same script in Kotlin's RestoreQueueFixturesTest): five items, a whole
/// save that names an orphan, then nine steps that leave one item of every end, one deleted from the backup and one part
/// written. Answers the queue as it is at the end.
fn fixture(q: &RestoreQueueFile) -> QueueData {
    let begun = q.begin(&items(&[(1, 100), (2, 200), (3, 300), (4, 400), (5, 500)]), true).unwrap().unwrap();
    let mut data = QueueData { orphans: vec![format!("{ROW}7")], ..begun };
    q.save(&data).unwrap();
    let mut changes = steps_of(0, 100);
    changes.push(Box::new(|it| it.date_lost = true));
    let mut script: Vec<(usize, Change)> = changes.into_iter().map(|c| (0, c)).collect();
    script.push((1, Box::new(|it| it.step = Step::Here)));
    script.push((2, Box::new(|it| it.step = Step::InTrash)));
    script.push((
        3,
        Box::new(|it| {
            it.step = Step::Failed;
            it.why = Some(RestoreWhy::DeletedFromBackup);
        }),
    ));
    script.push((
        4,
        Box::new(|it| {
            it.step = Step::Writing;
            it.uri = Some(format!("{ROW}1004"));
            it.done = 250;
        }),
    ));
    for (index, change) in script {
        data = with(&data, index, change);
        q.save(&data).unwrap();
    }
    data
}

fn fixture_file(side: &str, name: &str) -> std::path::PathBuf {
    vectors().join("restore-queue").join(side).join(name)
}

#[test]
fn what_this_engine_writes_is_byte_for_byte_the_fixture_a_kotlin_build_reads() {
    let keep = Arc::new(MemStore::new());
    let data = fixture(&counted(&keep));
    assert_eq!(queue(&keep).load(), Some(data));
    assert_eq!(log_lines(&keep).len(), 1 + 9, "a first line and the nine steps");
    for name in [FILE_NAME, LOG] {
        let made = keep.get(name).unwrap();
        let path = fixture_file("rust", name);
        if std::env::var("WRITE_VECTORS").as_deref() == Ok("1") {
            std::fs::create_dir_all(path.parent().unwrap()).unwrap();
            std::fs::write(&path, &made).unwrap();
        }
        let kept = std::fs::read(&path).unwrap_or_else(|_| panic!("{} is missing: run this test with WRITE_VECTORS=1, then Kotlin's RestoreQueueFixturesTest", path.display()));
        assert_eq!(String::from_utf8(made).unwrap(), String::from_utf8(kept).unwrap(), "{name} is not what the engine writes now");
    }
}

#[test]
fn a_queue_and_its_log_written_by_a_kotlin_build_are_read_and_gone_on_from() {
    let keep = Arc::new(MemStore::new());
    for name in [FILE_NAME, LOG] {
        let path = fixture_file("kotlin", name);
        let bytes = std::fs::read(&path).unwrap_or_else(|_| panic!("{} is missing: run Kotlin's RestoreQueueFixturesTest with WRITE_VECTORS=1", path.display()));
        keep.replace(name.to_owned(), bytes).unwrap();
    }
    let expected = fixture(&counted(&Arc::new(MemStore::new())));
    assert_eq!(queue(&keep).load(), Some(expected.clone()), "the file and every step of its log");
    assert_eq!(keyless(&keep).load(), Some(expected.clone()), "whatever its stamp");
    assert_eq!(RestoreQueueFile::new(keep.clone(), Some("b".repeat(32))).load(), None, "and no other destination's");
    assert_eq!(queue(&keep).uris(), vec![format!("{ROW}1000"), format!("{ROW}1004"), format!("{ROW}7")], "a row named only in the log too");
    // The run goes on: a whole save first (the log folded in), then steps of this engine's own.
    let q = queue(&keep);
    let next = with(&expected, 4, |it| it.done = 500);
    q.save(&next).unwrap();
    assert!(keep.get(LOG).is_none());
    let last = with(&next, 4, |it| {
        it.step = Step::Published;
        it.shown = Some(Shown { media_id: 1004, size_bytes: 500, modified_ms: 1_700_000_000_004 });
    });
    q.save(&last).unwrap();
    assert_eq!(log_lines(&keep).len(), 2);
    assert_eq!(queue(&keep).load(), Some(last));
}
