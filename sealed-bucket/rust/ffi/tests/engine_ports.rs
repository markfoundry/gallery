//! The engine's ports through their UniFFI mirror (src/engine_ports.rs). Each test implements the foreign traits in Rust
//! the way the Kotlin app will (over the engine's own fakes, converting every record both ways), hands them to the engine
//! through the `Foreign*` adapters and drives a real engine path: the bucket client through the gateway, the repository,
//! the secrets file, the code, the share service, a whole backup with the host's control and notes, the process's run flag,
//! a restore run, a library session and a visit's private-folder rule. Keys and claims are made at run time.

use gcb_core::hash::sha256_hex;
use gcb_core::index::Entry;
use gcb_engine::bucket::client::S3Client;
use gcb_engine::bucket::gateway::{AccessKeys, Gateway, GatewayDoors};
use gcb_engine::cancel::Cancel as EngineCancel;
use gcb_engine::destination::Destination;
use gcb_engine::entry::repo;
use gcb_engine::error::{CloudError, CloudWhy, OpenWhy, RestoreStatus};
use gcb_engine::library::reader::{CloudReader, ReaderParts, RepoCheck};
use gcb_engine::library::rows::{LibraryRows, LibraryState};
use gcb_engine::library::visit::LibraryHost;
use gcb_engine::ports::{self as p, Clock, Ledger, Log, PhoneSide, PortError, Rng, SecretWrap, SourceReader, Store, Transport};
use gcb_engine::repository::{BackupOptions, BackupParts, BucketDoors, Repository};
use gcb_engine::restore::engine::{LedgerOf, RestoreEngine, RunFlag, CHUNK};
use gcb_engine::restore::queue::RestoreQueueFile;
use gcb_engine::setup::code::CloudCode;
use gcb_engine::setup::secrets::CloudSecrets;
use gcb_engine::share::fakes::HashSeal;
use gcb_engine::share::link::ShareId;
use gcb_engine::share::links::LinkFiles;
use gcb_engine::share::registrar::ShareRegistrar;
use gcb_engine::share::site::{ShareSite, ShareSiteStore};
use gcb_engine::testkit::s3::{MemoryLedger, MemoryPhone};
use gcb_engine::testkit::s4::{LibRig, entry, id, mem_reads, name, plain};
use gcb_engine::testkit::s5::{FakeBucket, FakePhone, MemLedger, MemList, StopSwitch};
use gcb_engine::testkit::{Fault, ManualClock, MemBucket, MemStore, MemWrap, Rig, SeqRng, SignedBucket, VecLog};
use gcb_ffi::engine_ports as m;
use std::collections::HashSet;
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicUsize, Ordering::SeqCst};
use std::sync::{Arc, Mutex};
use zeroize::Zeroizing;

const HOST: &str = "s3.example.test";
const BUCKET: &str = "photos-test";

fn key_id() -> String {
    ["KEYID", "EXAMPLE0001"].concat()
}

fn signing() -> String {
    ["sig", "EXAMPLEKEY0001"].concat()
}

fn access() -> AccessKeys {
    AccessKeys { key_id: key_id(), sk: signing().into() }
}

fn master() -> [u8; 32] {
    core::array::from_fn(|i| (i as u8).wrapping_mul(11).wrapping_add(9))
}

fn code_raw() -> [u8; 16] {
    core::array::from_fn(|i| (i as u8).wrapping_mul(13).wrapping_add(4))
}

fn to(prefix: &str) -> Destination {
    Destination { host: HOST.to_owned(), bucket: BUCKET.to_owned(), prefix: prefix.to_owned(), region: "us-west-004".to_owned() }
}

// ------------------------------------------------------------------------------------- the host side, as Kotlin will be

/// The host's network over the signature-checking bucket (which stops a body at `max_body`, as the host's must), counting
/// its closes and keeping each request's cap.
struct HostNet {
    wire: Arc<dyn Transport>,
    closes: AtomicUsize,
    caps: Mutex<Vec<Option<i64>>>,
}

impl m::TransportPort for HostNet {
    fn send(&self, request: m::BucketRequest) -> Result<m::BucketAnswer, m::NetworkError> {
        self.caps.lock().unwrap().push(request.max_body);
        self.wire.send(request.into()).map(Into::into).map_err(Into::into)
    }

    fn cancel_all(&self) {
        self.closes.fetch_add(1, SeqCst);
        self.wire.cancel_all();
    }
}

struct HostNets {
    wire: Arc<SignedBucket>,
    opened: Mutex<Vec<Arc<HostNet>>>,
}

impl m::TransportsPort for HostNets {
    fn open_transport(&self) -> Arc<dyn m::TransportPort> {
        let net = Arc::new(HostNet { wire: self.wire.clone(), closes: AtomicUsize::new(0), caps: Mutex::default() });
        self.opened.lock().unwrap().push(net.clone());
        net
    }
}

/// A network that never connects.
#[derive(Default)]
struct Offline(AtomicUsize);

impl m::TransportPort for Offline {
    fn send(&self, _: m::BucketRequest) -> Result<m::BucketAnswer, m::NetworkError> {
        self.0.fetch_add(1, SeqCst);
        Err(m::NetworkError::Unreachable)
    }

    fn cancel_all(&self) {}
}

struct HostConsent(AtomicBool);

impl m::ConsentPort for HostConsent {
    fn allows(&self, _host: String, _bucket: String) -> bool {
        self.0.load(SeqCst)
    }
}

struct HostClock(Arc<ManualClock>);

impl m::ClockPort for HostClock {
    fn now_ms(&self) -> i64 {
        self.0.now_ms()
    }

    fn elapsed_ms(&self) -> i64 {
        self.0.elapsed_ms()
    }

    fn sleep_ms(&self, ms: i64, cancel: Arc<m::Cancel>) -> bool {
        self.0.sleep_ms(ms as u64, cancel.engine())
    }
}

#[derive(Default)]
struct HostLog(VecLog);

impl m::LogPort for HostLog {
    fn d(&self, tag: String, message: String) {
        self.0.d(tag, message);
    }

    fn i(&self, tag: String, message: String) {
        self.0.i(tag, message);
    }

    fn w(&self, tag: String, message: String) {
        self.0.w(tag, message);
    }
}

struct HostPlaces(Mutex<Option<m::Destination>>);

impl m::PlacesPort for HostPlaces {
    fn destination(&self) -> Option<m::Destination> {
        self.0.lock().unwrap().clone()
    }
}

struct HostStore(MemStore);

impl m::StorePort for HostStore {
    fn read(&self, name: String) -> Result<Option<Vec<u8>>, m::HostError> {
        self.0.read(name).map_err(Into::into)
    }

    fn read_range(&self, name: String, offset: i64, len: i64) -> Result<Option<Vec<u8>>, m::HostError> {
        self.0.read_range(name, offset as u64, len as u64).map_err(Into::into)
    }

    fn replace(&self, name: String, bytes: Vec<u8>) -> Result<(), m::HostError> {
        self.0.replace(name, bytes).map_err(Into::into)
    }

    fn append(&self, name: String, bytes: Vec<u8>) -> Result<(), m::HostError> {
        self.0.append(name, bytes).map_err(Into::into)
    }

    fn delete(&self, name: String) -> Result<(), m::HostError> {
        self.0.delete(name).map_err(Into::into)
    }

    fn list(&self, prefix: String) -> Result<Vec<m::StoreEntry>, m::HostError> {
        Ok(self.0.list(prefix)?.into_iter().map(Into::into).collect())
    }

    fn touch(&self, name: String) -> Result<(), m::HostError> {
        self.0.touch(name).map_err(Into::into)
    }

    fn free_bytes(&self) -> i64 {
        i64::try_from(self.0.free_bytes()).unwrap_or(i64::MAX)
    }

    fn locate(&self, name: String) -> Option<String> {
        self.0.locate(name)
    }
}

struct HostWrap(MemWrap);

impl m::SecretWrapPort for HostWrap {
    fn seal(&self, plain: Vec<u8>, ad: Vec<u8>) -> Result<Vec<u8>, m::HostError> {
        self.0.seal(plain, ad).map_err(Into::into)
    }

    fn unseal(&self, sealed: Vec<u8>, ad: Vec<u8>) -> Result<Vec<u8>, m::HostError> {
        self.0.open(sealed, ad).map_err(Into::into)
    }
}

#[derive(Default)]
struct HostRng {
    inner: SeqRng,
    full: AtomicBool,
    asked: AtomicUsize,
}

impl m::RngPort for HostRng {
    fn bytes(&self, len: u32) -> Result<Vec<u8>, m::HostError> {
        self.asked.fetch_add(1, SeqCst);
        if self.full.load(SeqCst) {
            return Err(m::HostError::Full);
        }
        self.inner.bytes(len).map_err(Into::into)
    }
}

/// The share service's socket: answers 204 and keeps what it was sent.
#[derive(Default)]
struct ShareWire(Mutex<Vec<m::BucketRequest>>);

impl m::TransportPort for ShareWire {
    fn send(&self, request: m::BucketRequest) -> Result<m::BucketAnswer, m::NetworkError> {
        self.0.lock().unwrap().push(request);
        Ok(m::BucketAnswer { status: 204, ..m::BucketAnswer::default() })
    }

    fn cancel_all(&self) {}
}

#[derive(Default)]
struct HostShare {
    asked: Mutex<Vec<String>>,
    wire: Mutex<Option<Arc<ShareWire>>>,
}

impl m::ShareDoorsPort for HostShare {
    fn open_door(&self, host: String) -> Option<Arc<dyn m::TransportPort>> {
        self.asked.lock().unwrap().push(host);
        self.wire.lock().unwrap().clone().map(|w| w as Arc<dyn m::TransportPort>)
    }
}

struct HostFiles(Arc<MemoryPhone>);

impl m::SourceReaderPort for HostFiles {
    fn read(&self, source: m::BackupSource, offset: i64, len: i64) -> Result<Option<Vec<u8>>, m::HostError> {
        self.0.read(source.into(), offset as u64, len as u64).map_err(Into::into)
    }

    fn stat(&self, source: m::BackupSource) -> Option<m::FileStat> {
        self.0.stat(source.into()).map(Into::into)
    }
}

#[derive(Default)]
struct HostThumbs(Mutex<Vec<i64>>);

impl m::ThumbnailMakerPort for HostThumbs {
    fn thumbnail(&self, source: m::BackupSource) -> Option<Vec<u8>> {
        self.0.lock().unwrap().push(source.media_id);
        Some(vec![source.media_id as u8; 5])
    }
}

struct HostLedger(Arc<dyn Ledger>);

impl m::LedgerPort for HostLedger {
    fn records(&self, target: String) -> Vec<m::BackupRecord> {
        self.0.records(target).into_iter().map(Into::into).collect()
    }

    fn record(&self, target: String, record: m::BackupRecord) -> Result<(), m::HostError> {
        self.0.record(target, record.into()).map_err(Into::into)
    }

    fn last_run(&self, target: String) -> Option<m::BackupRun> {
        self.0.last_run(target).map(Into::into)
    }

    fn set_last_run(&self, target: String, run: m::BackupRun) {
        self.0.set_last_run(target, run.into());
    }

    fn skipped(&self, target: String) -> Vec<m::BackupSkip> {
        self.0.skipped(target).into_iter().map(Into::into).collect()
    }

    fn skip(&self, target: String, skip: m::BackupSkip) {
        self.0.skip(target, skip.into());
    }

    fn last_finish(&self, target: String) -> Option<Vec<u8>> {
        self.0.last_finish(target)
    }

    fn set_finish(&self, target: String, finish: Vec<u8>) {
        self.0.set_finish(target, finish);
    }

    fn mark_finish_shown(&self, target: String, at_ms: i64) {
        self.0.mark_finish_shown(target, at_ms);
    }

    fn has_room(&self) -> bool {
        self.0.has_room()
    }

    fn clear(&self, target: String) {
        self.0.clear(target);
    }

    fn forget(&self, target: String, key: String) {
        self.0.forget(target, key);
    }

    fn removed(&self, target: String) -> Vec<m::BackupRemoved> {
        self.0.removed(target).into_iter().map(Into::into).collect()
    }

    fn mark_removed(&self, target: String, dest: String, at_ms: i64) -> Result<i32, m::HostError> {
        Ok(self.0.mark_removed(target, dest, at_ms)? as i32)
    }

    fn record_removed(&self, target: String, removed: m::BackupRemoved) -> Result<(), m::HostError> {
        self.0.record_removed(target, removed.into()).map_err(Into::into)
    }

    fn unremove(&self, target: String, dest: String) -> Result<i32, m::HostError> {
        Ok(self.0.unremove(target, dest)? as i32)
    }
}

/// The phone's library over S5's fake, every call counted by name.
struct HostPhone {
    phone: Arc<FakePhone>,
    calls: Mutex<HashSet<&'static str>>,
}

impl HostPhone {
    fn call(&self, name: &'static str) -> &FakePhone {
        self.calls.lock().unwrap().insert(name);
        &self.phone
    }
}

impl m::PhoneSidePort for HostPhone {
    fn sees_everything(&self) -> bool {
        self.call("sees_everything").sees_everything()
    }

    fn reads_originals(&self) -> bool {
        self.call("reads_originals").reads_originals()
    }

    fn library(&self) -> Result<Vec<m::BackupSource>, m::HostError> {
        Ok(self.call("library").library()?.into_iter().map(Into::into).collect())
    }

    fn same_size(&self, size_bytes: i64) -> Result<Vec<m::PhoneRow>, m::HostError> {
        Ok(self.call("same_size").same_size(size_bytes as u64)?.into_iter().map(Into::into).collect())
    }

    fn row(&self, row: m::PhoneRow) -> Result<Option<m::PhoneRow>, m::HostError> {
        Ok(self.call("row").row(row.into())?.map(Into::into))
    }

    fn hash(&self, row: m::PhoneRow, view: m::PhoneView) -> Result<m::Fingerprint, m::HostError> {
        Ok(self.call("hash").hash(row.into(), view.into())?.into())
    }

    fn free_bytes(&self) -> i64 {
        i64::try_from(self.call("free_bytes").free_bytes()).unwrap_or(i64::MAX)
    }

    fn create(&self, entry: m::CloudEntry) -> Result<String, m::HostError> {
        self.call("create").create(entry.into()).map_err(Into::into)
    }

    fn look(&self, uri: String) -> Result<m::RowState, m::HostError> {
        Ok(self.call("look").look(uri)?.into())
    }

    fn open_pending(&self, uri: String) -> Result<bool, m::HostError> {
        self.call("open_pending").open_pending(uri).map_err(Into::into)
    }

    fn pending_length(&self, uri: String) -> Result<i64, m::HostError> {
        Ok(self.call("pending_length").pending_length(uri)? as i64)
    }

    fn cut(&self, uri: String, length: i64) -> Result<(), m::HostError> {
        self.call("cut").cut(uri, length as u64).map_err(Into::into)
    }

    fn read_at(&self, uri: String, offset: i64, len: i64) -> Result<Vec<u8>, m::HostError> {
        self.call("read_at").read_at(uri, offset as u64, len as u64).map_err(Into::into)
    }

    fn write_at(&self, uri: String, offset: i64, bytes: Vec<u8>) -> Result<(), m::HostError> {
        self.call("write_at").write_at(uri, offset as u64, bytes).map_err(Into::into)
    }

    fn sync(&self, uri: String) -> Result<(), m::HostError> {
        self.call("sync").sync(uri).map_err(Into::into)
    }

    fn close_pending(&self, uri: String) {
        self.call("close_pending").close_pending(uri);
    }

    fn keep_date(&self, uri: String, time_ms: i64) -> bool {
        self.call("keep_date").keep_date(uri, time_ms)
    }

    fn publish(&self, uri: String) -> Result<m::PublishedRow, m::HostError> {
        Ok(self.call("publish").publish(uri)?.into())
    }

    fn delete(&self, uri: String) -> Result<(), m::HostError> {
        self.call("delete").delete(uri).map_err(Into::into)
    }

    fn sweep_untracked(&self, tracked: Vec<String>, waiting: Vec<m::CloudEntry>) {
        self.call("sweep_untracked").sweep_untracked(tracked, waiting.into_iter().map(Into::into).collect());
    }
}

struct HostLink(Mutex<m::Link>);

impl HostLink {
    fn new(link: m::Link) -> Arc<HostLink> {
        Arc::new(HostLink(Mutex::new(link)))
    }

    fn set(&self, link: m::Link) {
        *self.0.lock().unwrap() = link;
    }
}

impl m::LinkSourcePort for HostLink {
    fn link(&self) -> m::Link {
        *self.0.lock().unwrap()
    }
}

/// The worker's control and the run's notes, as the host keeps them.
#[derive(Default)]
struct HostRun {
    hold: AtomicBool,
    /// Set: the pacer says no after the first file, for this reason.
    pause: Mutex<Option<m::PauseKind>>,
    progress: Mutex<Vec<(i32, i32, i64, i64)>>,
    /// The host's limit on uploads at once; 0: none of its own (the engine's most).
    allowed: std::sync::atomic::AtomicI32,
    limits: Mutex<Vec<(i32, i32)>>,
    skipped: Mutex<Vec<i64>>,
    planned: Mutex<Vec<(i32, i64)>>,
    ended: Mutex<Vec<(i64, i64, String)>>,
    paused: Mutex<Vec<(Option<m::PauseKind>, bool)>>,
}

impl m::BackupControlPort for HostRun {
    fn stop(&self) -> bool {
        false
    }

    fn hold(&self) -> bool {
        self.hold.load(SeqCst)
    }

    fn between(&self) -> bool {
        self.pause.lock().unwrap().is_none()
    }

    fn paused_for(&self) -> Option<m::PauseKind> {
        *self.pause.lock().unwrap()
    }

    fn progress(&self, p: m::BackupProgress) {
        self.progress.lock().unwrap().push((p.done, p.total, p.bytes_done, p.bytes_total));
        self.skipped.lock().unwrap().push(p.bytes_skipped);
    }

    fn uploads_allowed(&self) -> i32 {
        match self.allowed.load(SeqCst) {
            0 => 4,
            n => n,
        }
    }

    fn urgent_pause(&self) -> Option<m::PauseKind> {
        None
    }

    fn big_uploads_allowed(&self) -> i32 {
        4
    }

    fn list_read(&self, _bytes: i64) {}
}

impl m::RunNotesPort for HostRun {
    fn planned(&self, files: i32, bytes: i64, _uploads: i32) {
        self.planned.lock().unwrap().push((files, bytes));
    }

    fn heartbeat(&self, _done: i32, _total: i32, _bytes_done: i64, _in_flight: i32) {}

    fn paused(&self, kind: Option<m::PauseKind>, held: bool) {
        self.paused.lock().unwrap().push((kind, held));
    }

    fn uploads_limit(&self, allowed: i32, usual: i32) {
        self.limits.lock().unwrap().push((allowed, usual));
    }

    fn file_ended(&self, media_id: i64, size_bytes: i64, _seconds: i64, outcome: String) {
        self.ended.lock().unwrap().push((media_id, size_bytes, outcome));
    }
}

/// The host's private-folder rule: the folders it marked, asked at each look.
#[derive(Default)]
struct HostFolders(Mutex<HashSet<String>>);

impl m::PrivateFolderPort for HostFolders {
    fn is_private(&self, folder: String) -> bool {
        self.0.lock().unwrap().contains(&folder)
    }
}

/// The process has one run flag: a test that backs up or takes it runs alone.
static ONE_AT_A_TIME: Mutex<()> = Mutex::new(());

fn alone() -> std::sync::MutexGuard<'static, ()> {
    ONE_AT_A_TIME.lock().unwrap_or_else(std::sync::PoisonError::into_inner)
}

/// This phone's backup set up in a bucket, the repository over it, and a phone of two files (media ids 1 and 2).
struct BackupWorld {
    rig: Rig,
    repo: Arc<Repository>,
    target: String,
    phone: Arc<MemoryPhone>,
    sources: Vec<p::BackupSource>,
    ledger: Arc<MemoryLedger>,
    thumbs: Arc<HostThumbs>,
}

impl BackupWorld {
    fn new() -> BackupWorld {
        let rig = Rig::new(&MemBucket::new(HOST, BUCKET));
        rig.bucket.put("repo.json", &repo::repo_json(&code_raw()));
        rig.bucket.put("k", &repo::wrap_master(&code_raw(), &master()).unwrap());
        let repo = Repository::new(rig.host.clone(), rig.spot.clone());
        let target = repo.destination().unwrap().target_id();
        repo.secrets().save(&access(), &CloudCode::of_secret(&code_raw()), &master(), &target).unwrap();
        let phone = Arc::new(MemoryPhone::new());
        let sources = vec![phone.add(1, 3_000), phone.add(2, 70_000)];
        BackupWorld { rig, repo, target, phone, sources, ledger: Arc::new(MemoryLedger::new()), thumbs: Arc::default() }
    }

    /// Every part through the host's ports, the run's control and notes included.
    fn parts(&self, run: &Arc<HostRun>) -> BackupParts {
        BackupParts {
            thumbnails: Arc::new(m::ForeignThumbnailMaker(self.thumbs.clone())),
            ledger: Arc::new(m::ForeignLedger(Arc::new(HostLedger(self.ledger.clone())))),
            reader: Arc::new(m::ForeignSourceReader(Arc::new(HostFiles(self.phone.clone())))),
            sources: self.sources.clone(),
            private_folders: Vec::new(),
            link: Arc::new(m::ForeignLinkSource(HostLink::new(m::Link::Unmetered))),
            control: Arc::new(m::ForeignControl(run.clone())),
            notes: Arc::new(m::ForeignRunNotes(run.clone())),
        }
    }

    fn back_up(&self, run: &Arc<HostRun>) -> Option<m::BackupResult> {
        self.repo.back_up(self.parts(run), BackupOptions::default(), EngineCancel::new()).expect("the ledger took every write").map(Into::into)
    }
}

// --------------------------------------------------------------------------------------------------------------- tests

#[test]
fn a_bucket_client_sends_through_the_hosts_transport_asks_its_consent_and_waits_and_logs_on_the_host() {
    let bucket = MemBucket::new(HOST, BUCKET);
    let wire = SignedBucket::new(&bucket, &key_id(), &signing(), "us-west-004");
    let manual = Arc::new(ManualClock::new(bucket.now_ms()));
    let nets = Arc::new(HostNets { wire: wire.clone(), opened: Mutex::default() });
    let consent = Arc::new(HostConsent(AtomicBool::new(true)));
    let log = Arc::new(HostLog::default());
    let clock: Arc<dyn Clock> = Arc::new(m::ForeignClock(Arc::new(HostClock(manual.clone()))));
    let doors = GatewayDoors { transports: Arc::new(m::ForeignTransports(nets.clone())), consent: Arc::new(m::ForeignConsent(consent.clone())), clock: clock.clone() };
    let cancel = m::Cancel::new();
    let door = doors.open(to(""), access()).expect("a door for the bucket");
    cancel.engine().watch(door.clone());
    let s3 = S3Client::new(door, "", clock, Arc::new(m::ForeignLog(log.clone())), cancel.engine());

    let body: Vec<u8> = (0..3000u32).map(|i| (i * 7) as u8).collect();
    s3.put("o/one", body.clone(), &[]).unwrap();
    assert_eq!(s3.get("o/one").unwrap(), body);
    assert_eq!(bucket.get("o/one").unwrap(), body);
    assert!(wire.seen().iter().all(|w| w.signature_ok()), "signed as S3 checks it, every byte through the host's transport");

    bucket.inject(1, Fault::status(503, "SlowDown"), |s| s.method == p::Method::Get);
    assert_eq!(s3.get("o/one").unwrap(), body, "a busy bucket is tried again");
    assert!(manual.slept_ms.load(SeqCst) >= 1000, "the back-off waited on the host's clock");
    assert!(log.0.all().iter().any(|l| l.contains("will be tried again")), "and was told to the host's log: {:?}", log.0.all());
    let sent = wire.seen().len();

    consent.0.store(false, SeqCst);
    assert_eq!(s3.get("o/one"), Err(CloudError::Unavailable(CloudWhy::NotAllowed)));
    assert_eq!(m::BucketError::from(CloudError::Unavailable(CloudWhy::NotAllowed)), m::BucketError::Unavailable { why: m::CloudWhy::NotAllowed });
    assert_eq!(wire.seen().len(), sent, "the consent taken back: not one more request");

    let opened = nets.opened.lock().unwrap().clone();
    assert_eq!(opened.len(), 1, "one transport for the door");
    cancel.cancel();
    assert!(cancel.is_cancelled());
    assert_eq!(opened[0].closes.load(SeqCst), 1, "the stop closed the host's connections of that door");
    let host_clock = m::ForeignClock(Arc::new(HostClock(manual.clone())));
    assert!(!host_clock.sleep_ms(5, cancel.engine()), "the host's wait sees the same stop");
    manual.set(5);
    assert_eq!((host_clock.now_ms(), host_clock.elapsed_ms()), (5, manual.elapsed_ms()), "the elapsed clock is the host's own, not its wall clock");
    assert!(host_clock.elapsed_ms() >= gcb_engine::testkit::ELAPSED_START_MS);
}

#[test]
fn a_connection_the_host_cannot_make_is_tried_again_then_ends_transient() {
    let offline = Arc::new(Offline::default());
    let clock = Arc::new(ManualClock::new(1_800_000_000_000));
    let transport = Arc::new(m::ForeignTransport(offline.clone()));
    let door = Gateway::new(to(""), access(), transport, Arc::new(m::ForeignConsent(Arc::new(HostConsent(AtomicBool::new(true))))), clock.clone()).unwrap();
    let s3 = S3Client::new(Arc::new(door), "", clock, Arc::new(p::NoLog), EngineCancel::new()).with_tries(3);
    let err = s3.get("o/one").unwrap_err();
    assert_eq!(err, CloudError::Transient(p::NetError::Unreachable));
    assert_eq!(m::BucketError::from(err), m::BucketError::Transient { net: m::NetworkError::Unreachable });
    assert_eq!(offline.0.load(SeqCst), 3);
}

#[test]
fn the_repository_reads_its_place_from_the_host_each_time() {
    let bucket = MemBucket::new(HOST, BUCKET);
    let rig = Rig::new(&bucket);
    let places = Arc::new(HostPlaces(Mutex::new(None)));
    let repo = Repository::new(rig.host.clone(), Arc::new(m::ForeignPlaces(places.clone())));
    assert!(repo.destination().is_none());
    assert_eq!(repo.cannot_start(), Some(CloudWhy::WrongEndpoint));
    let place = m::Destination::from(to("phone/"));
    *places.0.lock().unwrap() = Some(place.clone());
    let read = repo.destination().unwrap();
    assert_eq!(m::Destination::from(read.clone()), place);
    assert_eq!(read.target_id(), "cloud:s3.example.test/photos-test/phone/");
    assert_eq!(repo.cannot_start(), Some(CloudWhy::NoSecrets));
    assert_eq!(format!("{place:?}"), "Destination", "no part of the place in a log line");
}

#[test]
fn the_secrets_are_kept_in_the_hosts_store_sealed_by_its_device_key() {
    let store = Arc::new(HostStore(MemStore::new()));
    let wrap = Arc::new(HostWrap(MemWrap::default()));
    let secrets = CloudSecrets::new(Arc::new(m::ForeignStore(store.clone())), Arc::new(m::ForeignSecretWrap(wrap.clone())));
    assert!(!secrets.exists());
    let target = to("").target_id();
    secrets.save(&access(), &CloudCode::of_secret(&code_raw()), &master(), &target).unwrap();
    let saved = secrets.load().expect("opened by the host's key");
    assert_eq!((*saved.master, saved.target_id.as_str(), saved.access.key_id.as_str()), (master(), target.as_str(), key_id().as_str()));
    assert!(!store.0.names().is_empty());
    wrap.0.lost.store(true, SeqCst);
    assert!(secrets.load().is_none(), "the device key is gone: Gone crossed, nothing opens");
    assert!(secrets.exists());

    let keep = m::ForeignStore(store.clone());
    keep.replace("dir/a".to_owned(), vec![1, 2, 3, 4]).unwrap();
    assert_eq!(keep.read_range("dir/a".to_owned(), 1, 2).unwrap(), Some(vec![2, 3]));
    assert_eq!(keep.read("none".to_owned()).unwrap(), None);
    let listed = keep.list("dir/".to_owned()).unwrap();
    assert_eq!((listed.len(), listed[0].size), (1, 4));
    assert_eq!(keep.free_bytes(), store.0.free_bytes());
}

#[test]
fn codes_and_master_keys_are_drawn_from_the_hosts_random_bytes() {
    let host = Arc::new(HostRng::default());
    let rng = m::ForeignRng(host.clone());
    let local = SeqRng::default();
    assert_eq!(CloudCode::generate(&rng).unwrap().text(), CloudCode::generate(&local).unwrap().text());
    assert_eq!(*repo::new_master(&rng).unwrap(), *repo::new_master(&local).unwrap());
    host.full.store(true, SeqCst);
    assert_eq!(rng.bytes(16), Err(PortError::Full));
    assert!(matches!(CloudCode::generate(&rng), Err(PortError::Full)));
}

#[test]
fn the_share_service_goes_through_the_hosts_socket_with_the_claim_the_engine_adds() {
    const TARGET: &str = "cloud:s3.example.com/photos/phone/";
    let keep = Arc::new(MemStore::new());
    let sites = Arc::new(ShareSiteStore { keep: keep.clone(), wrap: Arc::new(MemWrap::default()) });
    let files = LinkFiles { keep: keep.clone(), sites, rng: Arc::new(SeqRng::default()), log: Arc::new(VecLog::default()), seal: Arc::new(HashSeal) };
    let host = Arc::new(HostShare::default());
    let doors = m::ForeignShareDoors(host.clone());
    let owner: String = (0..43).map(|i| char::from(b'a' + (i * 5 % 26) as u8)).collect();
    files.save_site(&ShareSite::new("https://share.example", Some(&owner), "share.example", TARGET).unwrap()).unwrap();
    assert!(files.service(TARGET, &doors).is_none(), "the host may not reach that service");
    let wire = Arc::new(ShareWire::default());
    *host.wire.lock().unwrap() = Some(wire.clone());
    let service = files.service(TARGET, &doors).unwrap();
    let id = ShareId::parse(&"ab".repeat(16)).unwrap();
    service.cancel(&id).unwrap();
    assert_eq!(host.asked.lock().unwrap().clone(), vec!["share.example".to_owned(); 2]);
    let sent = wire.0.lock().unwrap().clone();
    assert_eq!(sent.len(), 1);
    assert_eq!((sent[0].method, sent[0].url.as_str()), (m::HttpMethod::Delete, format!("https://share.example/api/owner/shares/{}", id.hex()).as_str()));
    assert!(sent[0].headers.iter().any(|h| h.name == "X-Gallery-Owner" && h.value == owner), "the engine's gateway added the claim");
    assert!(!format!("{:?}", sent[0]).contains(&owner), "a request's Debug never shows the claim");
}

#[test]
fn a_whole_backup_reads_the_hosts_files_and_thumbnails_and_keeps_the_hosts_ledger() {
    let _alone = alone();
    let w = BackupWorld::new();
    let run = Arc::new(HostRun::default());
    let result = w.back_up(&run).expect("no other run is going");
    assert_eq!((result.end, result.copied, result.failed, result.bytes), (m::BackupEnd::Complete, 2, 0, 73_000), "{result:?}");
    let mut made = w.thumbs.0.lock().unwrap().clone();
    made.sort();
    assert_eq!(made, vec![1, 2], "a thumbnail of each file, asked of the host");
    for s in &w.sources {
        let row = w.ledger.row(&w.target, &s.key).expect("the host's ledger has the file");
        assert_eq!((row.size_bytes, row.modified_ms), (s.size_bytes, s.modified_ms));
        assert!(w.rig.bucket.get(&row.dest_path).is_some(), "{}", row.dest_path);
    }
    assert!(w.ledger.last_finish(w.target.clone()).is_some(), "the run's finish kept by the host as the engine encoded it");
}

#[test]
fn the_run_tells_the_hosts_notes_each_file_by_its_media_id_and_the_hosts_control_sees_its_progress() {
    let _alone = alone();
    let w = BackupWorld::new();
    let run = Arc::new(HostRun::default());
    assert_eq!(w.back_up(&run).map(|r| r.end), Some(m::BackupEnd::Complete));
    assert_eq!(run.planned.lock().unwrap().clone(), vec![(2, 73_000)]);
    let mut ended = run.ended.lock().unwrap().clone();
    ended.sort();
    assert_eq!(ended, vec![(1, 3_000, "copied".to_owned()), (2, 70_000, "copied".to_owned())], "named by the row's media id");
    let progress = run.progress.lock().unwrap().clone();
    assert_eq!(progress.last(), Some(&(2, 2, 73_000, 73_000)), "{progress:?}");
}

#[test]
fn the_hosts_ledger_gets_the_hash_and_tag_of_each_upload_and_its_removed_rows_keep_a_file_out_of_the_run() {
    let _alone = alone();
    let w = BackupWorld::new();
    // The second file was deleted from the backup on purpose: the host's ledger says so, and the run leaves it out.
    let gone = &w.sources[1];
    let removed = p::BackupRemoved { key: gone.key.clone(), size_bytes: gone.size_bytes, modified_ms: gone.modified_ms, dest_path: "o/ab".into(), at_ms: 5, again: false };
    w.ledger.record_removed(w.target.clone(), removed).unwrap();
    let run = Arc::new(HostRun::default());
    let result = w.back_up(&run).expect("no other run is going");
    assert_eq!((result.end, result.copied, result.removed, result.bytes), (m::BackupEnd::Complete, 1, 1, 3_000), "{result:?}");
    assert!(w.ledger.row(&w.target, &gone.key).is_none());
    let row = w.ledger.row(&w.target, &w.sources[0].key).expect("the host's ledger has the file");
    assert_eq!(row.sha256, Some(gcb_core::hash::sha256_hex(&w.phone.content(1))), "the hash of what was sealed crossed to the host");
    let stored = w.rig.bucket.get(&row.dest_path).unwrap();
    assert_eq!(row.copy_tag, Some(gcb_core::to_hex(&gcb_engine::md5::md5(&stored))), "and the bucket's tag of the stored object");
    assert!(run.skipped.lock().unwrap().iter().all(|b| *b == 0), "nothing was skipped as a duplicate");
}

#[test]
fn the_hosts_limit_on_uploads_at_once_reaches_the_run_and_its_notes_are_told() {
    let _alone = alone();
    let w = BackupWorld::new();
    let run = Arc::new(HostRun::default());
    run.allowed.store(1, SeqCst);
    assert_eq!(w.back_up(&run).map(|r| (r.end, r.copied)), Some((m::BackupEnd::Complete, 2)));
    assert_eq!(run.limits.lock().unwrap().clone(), vec![(1, 3)], "one at a time, of the run's own three");
    assert!(w.rig.bucket.most_at_once() <= 1, "never two requests at once");
    let free = Arc::new(HostRun::default());
    let again = BackupWorld::new();
    assert_eq!(again.back_up(&free).map(|r| r.copied), Some(2));
    assert!(free.limits.lock().unwrap().is_empty(), "a host with no limit of its own is told nothing");
}

#[test]
fn a_hold_from_the_hosts_control_ends_the_run_held_with_nothing_sent() {
    let _alone = alone();
    let w = BackupWorld::new();
    let run = Arc::new(HostRun::default());
    run.hold.store(true, SeqCst);
    let result = w.back_up(&run).expect("no other run is going");
    assert_eq!((result.end, result.copied), (m::BackupEnd::Held, 0), "{result:?}");
    assert!(w.ledger.row(&w.target, &w.sources[0].key).is_none());
    assert!(w.thumbs.0.lock().unwrap().is_empty());
}

#[test]
fn the_hosts_pacer_ends_the_run_at_a_file_boundary_and_the_notes_are_told_why() {
    let _alone = alone();
    let w = BackupWorld::new();
    let run = Arc::new(HostRun::default());
    *run.pause.lock().unwrap() = Some(m::PauseKind::EndUploads);
    let result = w.back_up(&run).expect("no other run is going");
    assert_eq!(result.end, m::BackupEnd::Stopped, "{result:?}");
    assert_eq!(run.paused.lock().unwrap().clone(), vec![(Some(m::PauseKind::EndUploads), false)]);
}

#[test]
fn a_host_run_inside_the_flag_keeps_backups_out_until_it_leaves_once() {
    let _alone = alone();
    let w = BackupWorld::new();
    let run = Arc::new(HostRun::default());
    assert!(m::run_idle(0));
    let album = m::RunGuard::of(w.repo.try_enter_run().expect("the flag is free"));
    assert!(w.repo.try_enter_run().is_none(), "one run at a time");
    assert!(!m::run_idle(20), "Free up space waits for the host's run");
    assert_eq!(w.back_up(&run), None, "a backup has nothing to do while a run is going");
    assert!(run.planned.lock().unwrap().is_empty() && w.thumbs.0.lock().unwrap().is_empty(), "and did nothing");
    album.leave();
    assert!(m::run_idle(0));
    let drive = m::RunGuard::of(w.repo.try_enter_run().expect("free again"));
    album.leave();
    assert!(!m::run_idle(0), "a second leave did not let the drive run's entry go");
    drive.leave();
    assert_eq!(w.back_up(&run).map(|r| r.end), Some(m::BackupEnd::Complete));
    assert!(m::run_idle(0), "the backup left the flag");
}

#[test]
fn a_capped_read_tells_the_host_one_byte_past_the_cap_and_a_longer_body_is_too_large() {
    let bucket = MemBucket::new(HOST, BUCKET);
    let wire = SignedBucket::new(&bucket, &key_id(), &signing(), "us-west-004");
    let nets = Arc::new(HostNets { wire, opened: Mutex::default() });
    let clock: Arc<dyn Clock> = Arc::new(ManualClock::new(bucket.now_ms()));
    let consent = Arc::new(m::ForeignConsent(Arc::new(HostConsent(AtomicBool::new(true)))));
    let doors = GatewayDoors { transports: Arc::new(m::ForeignTransports(nets.clone())), consent, clock: clock.clone() };
    let s3 = S3Client::new(doors.open(to(""), access()).unwrap(), "", clock, Arc::new(p::NoLog), EngineCancel::new());
    let body: Vec<u8> = (0..3000u32).map(|i| (i * 3) as u8).collect();
    bucket.put("o/big", &body);
    assert_eq!(s3.get_capped("o/big", 100), Err(CloudError::TooLarge), "the host stopped at 101 bytes, the engine saw past its cap");
    assert_eq!(s3.get_capped("o/big", 5000).unwrap(), body);
    assert_eq!(s3.get_range("o/big", 10, 20).unwrap(), body[10..30].to_vec());
    let net = nets.opened.lock().unwrap()[0].clone();
    assert_eq!(net.caps.lock().unwrap().clone(), vec![Some(101), Some(5001), Some(21)]);
}

#[test]
fn a_restore_writes_hidden_files_and_records_them_through_the_hosts_library_and_ledger() {
    const TARGET: &str = "target-of-the-test";
    let keys = Arc::new(gcb_core::keys::CloudKeys::new(&master()));
    let id_of = Arc::new(move |s: &p::BackupSource| gcb_core::to_hex(&keys.id(&s.key, s.size_bytes, s.modified_ms).expect("an id")));
    let keep = Arc::new(MemStore::new());
    let phone = Arc::new(FakePhone::new());
    let host = Arc::new(HostPhone { phone: phone.clone(), calls: Mutex::default() });
    let bucket = Arc::new(FakeBucket::default());
    let ledger = Arc::new(MemLedger::default());
    let list = Arc::new(MemList::default());
    let stamp = "a".repeat(32);
    let plain: Vec<u8> = (0..2 * CHUNK + 500).map(|i| (i * 13 % 251) as u8).collect();
    let id = sha256_hex(b"object 1");
    bucket.put(&id, &plain);
    let entry = gcb_engine::entry::CloudEntry {
        id: id.clone(),
        name: "IMG_1.jpg".to_owned(),
        folder: "DCIM/Camera/".to_owned(),
        mime: "image/jpeg".to_owned(),
        size: plain.len() as u64,
        modified_ms: 1_700_000_000_000,
        taken_ms: 1_690_000_000_001,
        width: 0,
        height: 0,
        private_folder: false,
        sha256: Some(sha256_hex(&plain)),
        thumbnail: true,
        at_ms: 1_700_000_000_000,
        rebuilt: false,
    };
    list.entries.lock().unwrap().insert(id.clone(), entry.clone());
    // The queue takes its steps as the job's does (one line a step), with the host's randomness for the file's generation.
    let draws = Arc::new(HostRng::default());
    let rng: Arc<dyn Rng> = Arc::new(m::ForeignRng(draws.clone()));
    RestoreQueueFile::new(keep.clone(), Some(stamp.clone())).stepping(rng.clone()).begin(&[(id.clone(), entry.size)], false).unwrap().unwrap();
    let begun = draws.asked.load(SeqCst);
    let clock = Arc::new(AtomicI64::new(1_850_000_000_000));
    let engine = RestoreEngine {
        queue: RestoreQueueFile::new(keep, Some(stamp)).stepping(rng),
        bucket,
        phone: Arc::new(m::ForeignPhoneSide(host.clone())),
        ledger: Arc::new(LedgerOf { ledger: Arc::new(m::ForeignLedger(Arc::new(HostLedger(ledger.clone())))), target_id: TARGET.to_owned() }),
        list,
        id_of,
        stop: Arc::new(StopSwitch::default()),
        running: Arc::new(RunFlag::default()),
        now: Arc::new(move || clock.fetch_add(1, SeqCst)),
        watch: None,
        window: 1,
        sync_every: CHUNK,
        log: Arc::new(p::NoLog),
    };
    let end = engine.run();
    assert_eq!((end.status, end.restored), (RestoreStatus::Done, 1), "{end:?}");
    assert_eq!(m::RestoreStatus::from(end.status), m::RestoreStatus::Done);
    assert!(begun > 0 && draws.asked.load(SeqCst) > begun, "each stepped queue drew its file's generation through the host's port");
    let row = phone.with(|p| p.copies_of(&plain)).pop().expect("the file is on the phone");
    assert_eq!((row.relative_path.as_str(), row.name.as_str(), row.taken_ms), ("DCIM/Camera/", "IMG_1.jpg", entry.taken_ms));
    assert!(phone.with(|p| p.publishes.iter().all(|b| b == &plain)), "only verified bytes were shown");
    let rows = ledger.rows_of(TARGET);
    assert_eq!(rows.len(), 1);
    assert_eq!(rows[0].dest_path, format!("o/{id}"));
    let calls = host.calls.lock().unwrap().clone();
    for name in ["create", "open_pending", "write_at", "sync", "close_pending", "publish"] {
        assert!(calls.contains(name), "{name} crossed: {calls:?}");
    }
}

#[test]
fn a_library_session_reads_the_hosts_network_before_each_request() {
    let rig = LibRig::new();
    let link = HostLink::new(m::Link::Unmetered);
    let reader = CloudReader::new(ReaderParts {
        make: mem_reads(&rig.bucket, ""),
        master: Zeroizing::new(rig.master),
        code: Zeroizing::new(rig.code),
        stamp: "stamp-1".to_owned(),
        target_id: "cloud:test".to_owned(),
        link: Arc::new(m::ForeignLinkSource(link.clone())),
        lost_ids: HashSet::new(),
        log: Arc::new(VecLog::default()),
    });
    assert_eq!(reader.check(), RepoCheck::Ok { key_object_missing: false }, "this phone's backup, read from MemBucket");
    assert_eq!(reader.gate(false), None);
    link.set(m::Link::Metered);
    assert_eq!(reader.gate(false), Some(OpenWhy::NeedsMetered));
    assert_eq!(m::OpenWhy::from(OpenWhy::NeedsMetered), m::OpenWhy::NeedsMetered);
    assert_eq!(reader.gate(true), None, "the user's tap for mobile data");
    link.set(m::Link::Offline);
    assert_eq!(reader.gate(true), Some(OpenWhy::Offline));
}

fn ready(rows_of: &gcb_engine::library::visit::LibraryVisit) -> LibraryRows {
    rows_of.refresh(false);
    rows_of.settle();
    match rows_of.state() {
        LibraryState::Ready { rows, .. } => rows,
        other => panic!("not ready: {other:?}"),
    }
}

#[test]
fn a_folder_the_host_marks_private_after_its_backup_is_private_at_the_next_look() {
    let lib = LibRig::new();
    let rig = Rig::new(&lib.bucket);
    let place = rig.spot.0.lock().unwrap().clone().unwrap();
    CloudSecrets::new(rig.keep.clone(), rig.wrap.clone()).save(&access(), &CloudCode::of_secret(&lib.code), &lib.master, &place.target_id()).unwrap();
    let repo = Repository::new(rig.host.clone(), rig.spot.clone());
    let hidden: Vec<Entry> = (1..=2).map(|n| Entry { folder: "DCIM/Hidden/".to_owned(), ..entry(n) }).collect();
    lib.put_segment(&name(1), &plain(1, &hidden, &[], &[]));
    lib.put_segment(&name(2), &plain(2, &[entry(3)], &[], &[]));
    let folders = Arc::new(HostFolders::default());
    let visit = |marks| {
        let v = repo.library(LibraryHost { link: lib.link.clone(), phone: Arc::new(FakePhone::new()), ledger: Arc::new(MemLedger::default()), saved_cap: 0, private_folder: marks });
        v.screen_started();
        v
    };
    let v = visit(m::private_marks(Some(folders.clone())));
    let rows = ready(&v);
    let private = |n: u32| rows.is_private(rows.index_of(&id(n)) as u32);
    assert_eq!((1..=3).map(private).collect::<Vec<_>>(), vec![false, false, false]);
    folders.0.lock().unwrap().insert("DCIM/Hidden/".to_owned());
    assert_eq!((1..=3).map(private).collect::<Vec<_>>(), vec![true, true, false], "the host's rule as it is now");
    let none = visit(m::private_marks(None));
    let rows = ready(&none);
    assert!(!rows.is_private(rows.index_of(&id(1)) as u32), "no rule: only the backup's own flag counts");
}

#[test]
fn every_record_crosses_both_ways_unchanged() {
    let s = MemoryPhone::new().add(7, 1234);
    assert_eq!(p::BackupSource::from(m::BackupSource::from(s.clone())), s);
    let row = FakePhone::new().add(gcb_engine::testkit::s5::Add::new("IMG_9.jpg", b"nine"));
    assert_eq!(p::PhoneRow::from(m::PhoneRow::from(row.clone())), row);
    let published = p::PublishedRow { media_id: 3, relative_path: "DCIM/".into(), name: "a.jpg".into(), size_bytes: 9, modified_ms: 4, key: "DCIM/a.jpg".into() };
    for state in [p::RowState::Gone, p::RowState::Pending { length: 5 }, p::RowState::Published { row: published }] {
        assert_eq!(p::RowState::from(m::RowState::from(state.clone())), state);
    }
    let run = p::BackupRun { finished_ms: 5, copied: 2, bytes: 3, failed: 1, complete: false };
    assert_eq!(p::BackupRun::from(m::BackupRun::from(run)), run);
    let request = p::HttpRequest { method: p::Method::Get, url: "https://h/k".into(), headers: vec![p::Header::new("Range", "bytes=0-1")], body: Some(vec![1]), max_body: Some(3) };
    assert_eq!(m::BucketRequest::from(request.clone()).max_body, Some(3));
    assert_eq!(p::HttpRequest::from(m::BucketRequest::from(request.clone())), request);
    let record = p::BackupRecord { key: "k".into(), size_bytes: 1, modified_ms: 2, dest_path: "o/ab".into(), at_ms: 3, sha256: Some("aa".into()), copy_tag: Some("bb-2".into()) };
    assert_eq!(p::BackupRecord::from(m::BackupRecord::from(record.clone())), record);
    let bare = p::BackupRecord { sha256: None, copy_tag: None, ..record };
    assert_eq!(p::BackupRecord::from(m::BackupRecord::from(bare.clone())), bare);
    let removed = p::BackupRemoved { key: "k".into(), size_bytes: 1, modified_ms: 2, dest_path: "o/ab".into(), at_ms: 3, again: true };
    assert_eq!(p::BackupRemoved::from(m::BackupRemoved::from(removed.clone())), removed);
    let progress = gcb_engine::backup::engine::Progress { done: 1, total: 2, bytes_done: 3, bytes_total: 4, current: "c".into(), bytes_skipped: 2 };
    assert_eq!(gcb_engine::backup::engine::Progress::from(m::BackupProgress::from(progress.clone())), progress);
    for kind in [gcb_engine::backup::engine::PauseKind::LetUploadsFinish, gcb_engine::backup::engine::PauseKind::EndUploads] {
        assert_eq!(gcb_engine::backup::engine::PauseKind::from(m::PauseKind::from(kind)), kind);
    }
    assert_eq!(p::View::from(m::PhoneView::from(p::View::Redacted)), p::View::Redacted);
}
