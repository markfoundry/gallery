//! Kotlin `RemovalsTest.World` and `RemovalsRig` over `MemBucket`: one phone and its bucket, with a clock each, the writer
//! of deletions made again for every call (a "restart" reads its queue and records again), and a purge that erases nothing:
//! it keeps what the writer asked of it and answers what the test scripted. One pair of removal files whatever the place,
//! which a host's repository never does, so a test can hand a writer another place's queue.

use super::s3::{Cloud, BUCKET, HOST};
use gcb_core::format::{KIND_INDEX, KIND_THUMB};
use gcb_core::repo::Marker;
use gcb_engine::backup::engine::BackupRunning;
use gcb_engine::backup::journal::{segment_id_hex, CloudIndex, FILE as JOURNAL};
use gcb_engine::backup::state::FILE as STATE;
use gcb_engine::bucket::client::S3Client;
use gcb_engine::entry;
use gcb_engine::error::{BackupEnd, CloudError};
use gcb_engine::index_view::{IndexView, Tombstone};
use gcb_engine::ports::{BackupSource, Ledger, Log, Method, Rng, Store};
use gcb_engine::purge::types::{PurgeAsk, PurgeResult, PurgeStep};
use gcb_engine::removals::files::{RemovalQueue, RemovalState};
use gcb_engine::removals::writer::{Asked, RemovalEnd, RemovalMode, RemovalRun, RemovalSettled, Removals, RemovalsParts};
use gcb_engine::testkit::{Fault, MemBucket};
use std::collections::{BTreeSet, HashMap, VecDeque};
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use zeroize::Zeroizing;

pub const T0: i64 = 1_800_000_000_000;
pub const MINUTE: i64 = 60_000;
pub const HOUR: i64 = 3_600_000;
pub const DAY: i64 = 86_400_000;
pub const QUEUE: &str = "cloud-removals.json";
pub const RECORDS: &str = "cloud-removed.json";
pub const KEY_ID: &str = "key-one";

/// What the writer asked of the purge in one run.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PurgeSeen {
    pub clock_ms: Option<i64>,
    pub marker: Option<Marker>,
    /// What the view calls due for a day at that clock and the writer did not take out, sorted.
    pub purgeable: Vec<String>,
    pub paused: bool,
    pub already: BTreeSet<String>,
    pub cannot_erase: bool,
    pub preload: bool,
    pub segments: usize,
}

/// A purge that erases nothing: it notes each ask and answers the next scripted result (an empty one when none is left).
#[derive(Default)]
pub struct FakePurge {
    pub asks: Mutex<Vec<PurgeSeen>>,
    pub answers: Mutex<VecDeque<PurgeResult>>,
    pub fails: AtomicBool,
}

impl FakePurge {
    pub fn answer(&self, result: PurgeResult) {
        self.answers.lock().unwrap().push_back(result);
    }

    pub fn asked(&self) -> Vec<PurgeSeen> {
        self.asks.lock().unwrap().clone()
    }

    pub fn last(&self) -> PurgeSeen {
        self.asked().pop().expect("the purge was asked")
    }
}

struct Shared(Arc<FakePurge>);

impl PurgeStep for Shared {
    fn run(&self, _: &S3Client, ask: &PurgeAsk<'_>) -> Result<PurgeResult, CloudError> {
        let mut purgeable: Vec<String> = ask.clock_ms.map(|c| ask.view.purgeable(c)).unwrap_or_default().into_iter().filter(|id| !ask.already.contains(*id)).map(str::to_owned).collect();
        purgeable.sort();
        self.0.asks.lock().unwrap().push(PurgeSeen {
            clock_ms: ask.clock_ms,
            marker: ask.marker,
            purgeable,
            paused: ask.view.paused(),
            already: ask.already.iter().cloned().collect(),
            cannot_erase: ask.cannot_erase,
            preload: ask.preload,
            segments: ask.segments.len(),
        });
        if self.0.fails.load(Ordering::SeqCst) {
            return Err(CloudError::BadAnswer("a purge that fails"));
        }
        Ok(self.0.answers.lock().unwrap().pop_front().unwrap_or_default())
    }
}

/// What the writer told the rest of the device.
#[derive(Default)]
pub struct Told {
    pub deleted: Mutex<Vec<String>>,
    pub gone: Mutex<Vec<String>>,
}

impl RemovalSettled for Told {
    fn deleted(&self, ids: &[String]) {
        self.deleted.lock().unwrap().extend(ids.iter().cloned());
    }

    fn gone(&self, ids: &[String]) {
        self.gone.lock().unwrap().extend(ids.iter().cloned());
    }
}

pub fn del(id: &str, at: i64, pa: i64) -> String {
    format!("{{\"v\":2,\"k\":\"del\",\"id\":\"{id}\",\"at\":{at},\"pa\":{pa}}}")
}

pub fn tombstone(id: &str, at: i64, pa: i64) -> Tombstone {
    Tombstone { id: id.to_owned(), at_ms: at, purge_after_ms: pa }
}

pub fn seen_of(t: &Tombstone) -> HashMap<String, Tombstone> {
    HashMap::from([(t.id.clone(), t.clone())])
}

pub fn none_seen() -> HashMap<String, Tombstone> {
    HashMap::new()
}

pub fn queued(a: &Asked) -> i64 {
    match a {
        Asked::Queued { row_id } => *row_id,
        other => panic!("not queued: {other:?}"),
    }
}

pub fn refused(a: &Asked) -> bool {
    matches!(a, Asked::Refused { .. })
}

/// One phone and its bucket, with a clock each.
pub struct World {
    pub c: Cloud,
    pub running: Arc<BackupRunning>,
    pub told: Arc<Told>,
    pub purge: Arc<FakePurge>,
    pub sources: Mutex<Vec<(String, BackupSource)>>,
    n: AtomicI64,
}

impl World {
    pub fn new() -> World {
        World::on(MemBucket::new(HOST, BUCKET))
    }

    /// A bucket that keeps versions.
    pub fn versioned() -> World {
        World::on(MemBucket::versioned(HOST, BUCKET))
    }

    fn on(bucket: MemBucket) -> World {
        let c = Cloud { bucket, ..Cloud::with_keys(super::s3::master_of(3), super::s3::code_of(5)) };
        c.bucket.set_now_ms(T0);
        c.clock.set(T0);
        c.write_repo();
        World { c, running: Arc::default(), told: Arc::default(), purge: Arc::default(), sources: Mutex::new(Vec::new()), n: AtomicI64::new(0) }
    }

    /// Backs up `count` new files of the phone; their ids.
    pub fn backup(&self, count: usize) -> Vec<String> {
        let made: Vec<BackupSource> = (0..count).map(|_| self.c.phone.add(self.n.fetch_add(1, Ordering::SeqCst) + 1, 200)).collect();
        assert_eq!(self.c.run(&self.c.target(), &made).end, BackupEnd::Complete);
        let ids: Vec<String> = made.iter().map(|s| self.c.id_of(s)).collect();
        self.sources.lock().unwrap().extend(ids.iter().cloned().zip(made));
        ids
    }

    pub fn all_sources(&self) -> Vec<BackupSource> {
        self.sources.lock().unwrap().iter().map(|(_, s)| s.clone()).collect()
    }

    pub fn source(&self, id: &str) -> BackupSource {
        self.sources.lock().unwrap().iter().find(|(i, _)| i == id).map(|(_, s)| s.clone()).expect("a file backed up here")
    }

    /// Every known file through a backup run again: how it ended and how many originals it sent.
    pub fn backup_again(&self) -> (BackupEnd, usize) {
        let before = self.c.bucket.count(Method::Put, "o/");
        let end = self.c.run(&self.c.target(), &self.all_sources()).end;
        (end, self.c.bucket.count(Method::Put, "o/") - before)
    }

    pub fn removals(&self) -> Removals {
        self.removals_with(self.c.client(), &self.c.target_id)
    }

    /// The writer with its files stamped for `place`.
    pub fn removals_for(&self, place: &str) -> Removals {
        self.removals_with(self.c.client(), place)
    }

    pub fn removals_with(&self, client: Arc<S3Client>, place: &str) -> Removals {
        Removals::new(self.removals_parts(client, place))
    }

    /// What the writer is made of here, for a test that changes one part.
    pub fn removals_parts(&self, client: Arc<S3Client>, place: &str) -> RemovalsParts {
        let c = &self.c;
        let keep: Arc<dyn Store> = c.keep.clone();
        let state = Arc::new(c.state());
        let stamp = c.keys.cloud.stamp(place);
        let rng: Arc<dyn Rng> = c.rng.clone();
        RemovalsParts {
            index: CloudIndex::new(client.clone(), c.keys.clone(), Some(keep.clone()), state.clone(), rng.clone(), &c.stamp),
            queue: RemovalQueue::new(keep.clone(), QUEUE, c.keys.clone(), rng, &stamp),
            records: RemovalState::new(Some(keep), RECORDS, Some(stamp)),
            client,
            keys: c.keys.clone(),
            code: Zeroizing::new(c.code),
            state,
            ledger: c.ledger.clone() as Arc<dyn Ledger>,
            target_id: c.target_id.clone(),
            key_id: KEY_ID.to_owned(),
            clock: c.clock.clone(),
            running: self.running.clone(),
            settled: self.told.clone(),
            log: c.log.clone() as Arc<dyn Log>,
            purge: Box::new(Shared(self.purge.clone())),
        }
    }

    /// The tombstone time the ledger keeps for the removed row of `place`.
    pub fn removed_at(&self, place: &str) -> i64 {
        self.c.ledger.removed(self.c.target_id.clone()).into_iter().find(|r| r.dest_path == place).map(|r| r.at_ms).expect("a removed row")
    }

    /// The records of this place, read now.
    pub fn records(&self) -> RemovalState {
        RemovalState::new(Some(self.c.keep.clone() as Arc<dyn Store>), RECORDS, Some(self.c.stamp.clone()))
    }

    pub fn run(&self) -> RemovalRun {
        self.removals().run(true, &|| false).expect("the ledger took every write")
    }

    pub fn run_without_purge(&self) -> RemovalRun {
        self.removals().run(false, &|| false).expect("the ledger took every write")
    }

    pub fn request(&self, ids: &[String], mode: RemovalMode) -> Asked {
        self.removals().request(ids, mode, &none_seen())
    }

    /// A put back or an Erase now of `id` over the tombstone that wins now.
    pub fn request_over(&self, id: &str, mode: RemovalMode) -> Asked {
        self.removals().request(&[id.to_owned()], mode, &seen_of(&self.winner(id)))
    }

    pub fn pending_ids(&self) -> Vec<String> {
        self.removals().pending().unwrap().iter().flat_map(|r| r.items.iter().map(|i| i.id.clone())).collect()
    }

    pub fn view(&self) -> IndexView {
        self.c.index().read_whole().unwrap().view
    }

    /// Both clocks move on.
    pub fn pass(&self, ms: i64) {
        self.c.later(ms);
    }

    /// The phone's wall clock alone moves by `ms`.
    pub fn phone_off(&self, ms: i64) {
        self.c.clock.set(gcb_engine::ports::Clock::now_ms(&*self.c.clock) + ms);
    }

    pub fn bucket_now(&self) -> i64 {
        self.c.bucket.now_ms()
    }

    pub fn has(&self, name: &str) -> bool {
        self.c.bucket.get(name).is_some()
    }

    pub fn both(&self, id: &str) -> bool {
        self.has(&format!("o/{id}")) && self.has(&format!("t/{id}"))
    }

    pub fn requests(&self) -> usize {
        self.c.bucket.requests().len()
    }

    /// The requests from `from` on that write: `PUT re`, `PUT x/`, `PUT t/`.
    pub fn writes(&self, from: usize) -> Vec<String> {
        self.c.bucket.requests().iter().skip(from).filter(|r| !matches!(r.method, Method::Get | Method::Head)).map(|r| format!("{} {}", r.method.as_str(), r.key.chars().take(2).collect::<String>())).collect()
    }

    /// The requests that take something out of the bucket, from the start.
    pub fn erases(&self) -> usize {
        self.c.bucket.requests().iter().filter(|r| r.method.as_str() == "DELETE").count()
    }

    /// The marker as it is in the bucket: this code's, with its version and its raise time.
    pub fn marker(&self) -> (i32, Option<i64>) {
        let bytes = self.c.bucket.get("repo.json").expect("a marker");
        assert!(entry::repo::parse_repo(&bytes).is_some_and(|r| r.is_for(&self.c.code)));
        match gcb_core::repo::read_marker(&bytes) {
            Ok(Marker::Accepted { version, raised_ms }) => (version, raised_ms),
            other => panic!("not a marker this reader takes: {other:?}"),
        }
    }

    pub fn removed_places(&self) -> BTreeSet<String> {
        self.c.ledger.removed(self.c.target_id.clone()).into_iter().map(|r| r.dest_path).collect()
    }

    pub fn places(ids: &[String]) -> BTreeSet<String> {
        ids.iter().map(|i| format!("o/{i}")).collect()
    }

    /// Deletes `ids` with `hold` days and applies it.
    pub fn delete(&self, ids: &[String], hold: u32) -> RemovalRun {
        queued(&self.request(ids, RemovalMode::Remove { hold_days: hold }));
        let run = self.run();
        assert_eq!(run.end, RemovalEnd::Done);
        run
    }

    pub fn winner(&self, id: &str) -> Tombstone {
        self.view().of_id(id).tombstone.expect("a tombstone")
    }

    pub fn graves(&self) -> Vec<Tombstone> {
        self.c.index().graves().unwrap()
    }

    /// Stores `lines` as the bucket's next segment, as another device does. Its object's name.
    pub fn put_segment(&self, lines: &[String]) -> String {
        let seq = self.c.index().read().unwrap().max_seq + 1;
        let name = format!("{:032x}", 1_000_000 + seq);
        let mut plain = String::from_utf8(entry::segment(seq, &[], &[])).unwrap().trim_end_matches('\n').to_owned();
        for l in lines {
            plain.push('\n');
            plain.push_str(l);
        }
        let sealed = gcb_core::container::seal(&self.c.master, KIND_INDEX, &segment_id_hex(&name).unwrap(), plain.as_bytes(), None).unwrap();
        self.c.bucket.put(&format!("x/{name}"), &sealed);
        format!("x/{name}")
    }

    pub fn seal_thumb(&self, id: &str, plain: &[u8]) -> Vec<u8> {
        gcb_core::container::seal(&self.c.master, KIND_THUMB, &gcb_core::hex_array(id).unwrap(), plain, None).unwrap()
    }

    /// `act` is killed at its `at`th request: the phone's files are as they were when that request arrived (which was
    /// answered when `landed`, or never arrived), and nothing after it reached the bucket. False: `act` made fewer
    /// requests, and ended by itself. `act` is handed the stop the run is asked with.
    pub fn killed_at(&self, at: usize, landed: bool, act: impl FnOnce(&dyn Fn() -> bool)) -> bool {
        type Snap = (Vec<(&'static str, Option<Vec<u8>>)>, Vec<(String, i64)>);
        let count = Arc::new(AtomicUsize::new(0));
        let dead = Arc::new(AtomicBool::new(false));
        let over = Arc::new(AtomicBool::new(false));
        let snap: Arc<Mutex<Option<Snap>>> = Arc::default();
        let (keep, ledger, target) = (self.c.keep.clone(), self.c.ledger.clone(), self.c.target_id.clone());
        {
            let (count, dead, over, snap) = (count.clone(), dead.clone(), over.clone(), snap.clone());
            self.c.bucket.on_request(move |_| {
                if over.load(Ordering::SeqCst) || count.fetch_add(1, Ordering::SeqCst) + 1 != at {
                    return;
                }
                let files = [QUEUE, RECORDS, JOURNAL, STATE].into_iter().map(|n| (n, keep.get(n))).collect();
                let rows = ledger.removed(target.clone()).into_iter().map(|r| (r.dest_path, r.at_ms)).collect();
                *snap.lock().unwrap() = Some((files, rows));
                dead.store(true, Ordering::SeqCst);
            });
        }
        {
            let (count, dead, over) = (count.clone(), dead.clone(), over.clone());
            self.c.bucket.inject(usize::MAX, Fault::Drop, move |_| !over.load(Ordering::SeqCst) && dead.load(Ordering::SeqCst) && (!landed || count.load(Ordering::SeqCst) > at));
        }
        let stop = dead.clone();
        act(&move || stop.load(Ordering::SeqCst));
        over.store(true, Ordering::SeqCst);
        self.c.bucket.clear_on_request();
        let Some((files, rows)) = snap.lock().unwrap().take() else { return false };
        // What the run did after its last request (it made no other) did not happen either: the ledger is as it was then.
        let then: BTreeSet<String> = rows.iter().map(|(p, _)| p.clone()).collect();
        for place in self.removed_places().difference(&then) {
            self.c.ledger.unremove(self.c.target_id.clone(), place.clone()).unwrap();
        }
        for (place, at_ms) in &rows {
            if !self.removed_places().contains(place) {
                self.c.ledger.mark_removed(self.c.target_id.clone(), place.clone(), *at_ms).unwrap();
            }
        }
        assert_eq!(self.removed_places(), then);
        for (name, bytes) in files {
            match bytes {
                Some(b) => self.c.keep.replace(name.to_owned(), b).unwrap(),
                None => self.c.keep.delete(name.to_owned()).unwrap(),
            }
        }
        true
    }

    /// `act` fails from its `at`th request on (nothing more is answered in this run), and the phone's files stay as the
    /// run left them: a bucket that stops answering, not a kill. False: `act` made fewer requests.
    pub fn failing_from(&self, at: usize, act: impl FnOnce()) -> bool {
        let count = Arc::new(AtomicUsize::new(0));
        let over = Arc::new(AtomicBool::new(false));
        let (seen, done) = (count.clone(), over.clone());
        self.c.bucket.inject(usize::MAX, Fault::Drop, move |_| !done.load(Ordering::SeqCst) && seen.fetch_add(1, Ordering::SeqCst) + 1 >= at);
        act();
        over.store(true, Ordering::SeqCst);
        count.load(Ordering::SeqCst) >= at
    }
}

/// Runs `scene` killed at every request in turn, each in a world of its own made by `given`, and `then` looks at what a run
/// after the restart left.
pub fn at_every_request(versioned: bool, given: impl Fn(&World) -> Vec<String>, scene: impl Fn(&World, &dyn Fn() -> bool), then: impl Fn(&World, &[String], &str)) {
    let mut at = 1;
    loop {
        for landed in [false, true] {
            let w = if versioned { World::versioned() } else { World::new() };
            let ids = given(&w);
            let killed = w.killed_at(at, landed, |stop| scene(&w, stop));
            let said = format!("killed at request {at}, {}", if landed { "answered" } else { "not sent" });
            if killed {
                let again = w.run();
                assert_eq!(again.end, RemovalEnd::Done, "{said}");
                assert_eq!(again.waiting, 0, "{said}");
            }
            then(&w, &ids, if killed { &said } else { "not killed" });
            if !killed {
                assert!(at > 3, "the scene makes requests");
                return;
            }
        }
        at += 1;
    }
}
