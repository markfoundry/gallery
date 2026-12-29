//! A share link made end to end in the engine (Kotlin `LibraryVisit.make` over `Repository.reader`'s session and share tools):
//! the library visit's session reads the headers of the item Kotlin backed up (`vectors/share/bucket`) through S1's client
//! over a `MemBucket`, writes the manifest with the destination's own client, registers tier 2 with the share service over a
//! fake door, and lists the link. The link texts, the manifests and the registration are Kotlin's byte for byte. A stop ends
//! a header read in flight through the reads client of the run.

mod common;

use gcb_core::b64;
use gcb_core::json::{self, Value};
use gcb_core::share::Tier;
use gcb_engine::bucket::gateway::AccessKeys;
use gcb_engine::cancel::Cancel;
use gcb_engine::destination::Destination;
use gcb_engine::entry::{repo, CloudEntry};
use gcb_engine::error::OpenWhy;
use gcb_engine::library::visit::{LibraryHost, LibraryVisit};
use gcb_engine::ports::{Call, Door, Link, LinkSource, Method, NetError, PortError, Response, Rng, ShareDoor};
use gcb_engine::repository::{BucketDoors, Host, Repository};
use std::sync::atomic::{AtomicBool, Ordering};
use gcb_engine::setup::code::CloudCode;
use gcb_engine::setup::secrets::CloudSecrets;
use gcb_engine::share::creator::{CreateError, ShareRequest};
use gcb_engine::share::expiry::{Fixed, ShareExpiry};
use gcb_engine::share::fakes::FakeDoor;
use gcb_engine::share::links::LinkFiles;
use gcb_engine::share::registrar::{ServiceRegistrar, ShareRegistrar};
use gcb_engine::testkit::s5::{FakePhone, MemLedger};
use gcb_engine::testkit::{Fault, MemBucket, Rig, SeqRng};
use std::collections::VecDeque;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

struct Wifi;

impl LinkSource for Wifi {
    fn link(&self) -> Link {
        Link::Unmetered
    }
}

/// The share id and `S` of each link as the vectors were made with; anything else (the list's nonces) counted bytes.
#[derive(Default)]
struct GivenRng {
    given: Mutex<VecDeque<Vec<u8>>>,
    rest: SeqRng,
}

impl Rng for GivenRng {
    fn bytes(&self, len: u32) -> Result<Vec<u8>, PortError> {
        let mut given = self.given.lock().unwrap();
        if given.front().is_some_and(|b| b.len() == len as usize) {
            return Ok(given.pop_front().unwrap());
        }
        drop(given);
        self.rest.bytes(len)
    }
}

fn vectors() -> (Value, String) {
    let dir = concat!(env!("CARGO_MANIFEST_DIR"), "/../../vectors/share/").to_owned();
    (json::parse(&std::fs::read_to_string(format!("{dir}expected.json")).unwrap()).unwrap(), dir)
}

fn at<'a>(v: &'a Value, path: &[&str]) -> &'a Value {
    path.iter().fold(v, |v, k| v.get(k).unwrap_or_else(|| panic!("no {k}")))
}

fn text<'a>(v: &'a Value, path: &[&str]) -> &'a str {
    match at(v, path) {
        Value::Str(s) => s,
        other => panic!("not a text: {other:?}"),
    }
}

fn whole(v: &Value, path: &[&str]) -> i64 {
    match at(v, path) {
        Value::Int(n) => *n,
        other => panic!("not a number: {other:?}"),
    }
}

/// A destination of the vectors' bucket facts, ready on this device: its key and code saved, `repo.json` and `k` beside the
/// objects Kotlin wrote (without Kotlin's manifests), the clock at the vectors' moment.
/// A door that says whether it was let go (cancelled).
struct Seen {
    inner: Arc<dyn Door>,
    cancelled: AtomicBool,
}

impl Door for Seen {
    fn host(&self) -> String {
        self.inner.host()
    }

    fn bucket(&self) -> String {
        self.inner.bucket()
    }

    fn send(&self, call: Call) -> Result<Response, NetError> {
        self.inner.send(call)
    }

    fn now_ms(&self) -> i64 {
        self.inner.now_ms()
    }

    fn adjust_clock(&self, server_ms: i64) {
        self.inner.adjust_clock(server_ms)
    }

    fn cancel(&self) {
        self.cancelled.store(true, Ordering::SeqCst);
        self.inner.cancel();
    }
}

/// The rig's doors, each one kept to see whether it is still open.
struct Watched {
    inner: Arc<dyn BucketDoors>,
    opened: Mutex<Vec<Arc<Seen>>>,
}

impl BucketDoors for Watched {
    fn open(&self, to: Destination, access: AccessKeys) -> Option<Arc<dyn Door>> {
        let door = Arc::new(Seen { inner: self.inner.open(to, access)?, cancelled: AtomicBool::new(false) });
        self.opened.lock().unwrap().push(door.clone());
        Some(door)
    }
}

impl Watched {
    fn still_open(&self) -> usize {
        self.opened.lock().unwrap().iter().filter(|d| !d.cancelled.load(Ordering::SeqCst)).count()
    }
}

struct World {
    x: Value,
    dir: String,
    bucket: MemBucket,
    rng: Arc<GivenRng>,
    repo: Arc<Repository>,
    visit: Arc<LibraryVisit>,
    doors: Arc<Watched>,
}

impl World {
    fn new() -> World {
        let (x, dir) = vectors();
        let master: [u8; 32] = b64::decode(text(&x, &["master"])).unwrap().try_into().unwrap();
        let place = at(&x, &["bucket"]);
        let to = Destination {
            host: text(place, &["host"]).to_owned(),
            bucket: text(place, &["bucket"]).to_owned(),
            prefix: text(place, &["prefix"]).to_owned(),
            region: text(place, &["region"]).to_owned(),
        };
        let bucket = MemBucket::new(&to.host, &to.bucket);
        common::bucket_dir::load(&bucket, std::path::Path::new(&format!("{dir}bucket"))).unwrap();
        for key in bucket.keys().into_iter().filter(|k| k.starts_with(&format!("{}s/", to.prefix))) {
            bucket.remove(&key);
        }
        let raw: [u8; 16] = std::array::from_fn(|i| (i as u8).wrapping_mul(11).wrapping_add(5));
        bucket.put(&format!("{}repo.json", to.prefix), &repo::repo_json(&raw));
        bucket.put(&format!("{}k", to.prefix), &repo::wrap_master(&raw, &master).unwrap());
        let rig = Rig::new(&bucket);
        *rig.spot.0.lock().unwrap() = Some(to.clone());
        rig.clock.set(whole(&x, &["signing", "atMs"]));
        let rng = Arc::new(GivenRng::default());
        let doors = Arc::new(Watched { inner: rig.doors.clone(), opened: Mutex::new(Vec::new()) });
        let host = Arc::new(Host {
            keep: rig.keep.clone(),
            cache: rig.cache.clone(),
            wrap: rig.wrap.clone(),
            doors: doors.clone(),
            consent: rig.consent.clone(),
            clock: rig.clock.clone(),
            rng: rng.clone(),
            log: rig.log.clone(),
        });
        let access = AccessKeys { key_id: text(&x, &["signing", "id"]).to_owned(), sk: text(&x, &["signing", "value"]).to_owned().into() };
        CloudSecrets::new(rig.keep.clone(), rig.wrap.clone()).save(&access, &CloudCode::of_secret(&raw), &master, &to.target_id()).unwrap();
        let repo = Repository::new(host, rig.spot.clone());
        let visit = repo.library(LibraryHost { link: Arc::new(Wifi), phone: Arc::new(FakePhone::new()), ledger: Arc::new(MemLedger::default()), saved_cap: 0, private_folder: gcb_engine::library::rows::Marks::None });
        visit.screen_started();
        World { x, dir, bucket, rng, repo, visit, doors }
    }

    fn item(&self) -> CloudEntry {
        let i = at(&self.x, &["item"]);
        CloudEntry {
            id: text(i, &["id"]).to_owned(),
            name: text(i, &["name"]).to_owned(),
            folder: "DCIM/Camera/".to_owned(),
            mime: text(i, &["mime"]).to_owned(),
            size: whole(i, &["size"]) as u64,
            modified_ms: 1_781_000_000_000,
            taken_ms: whole(i, &["dt"]),
            width: 28,
            height: 28,
            private_folder: false,
            sha256: None,
            thumbnail: true,
            at_ms: 1_781_600_000_000,
            rebuilt: false,
        }
    }

    fn request(&self, tier: Tier, expiry: Fixed) -> ShareRequest {
        ShareRequest { items: vec![self.item()], expiry: ShareExpiry::Fixed(expiry), tier, viewer: text(&self.x, &["viewer"]).to_owned(), title: None, allow_metered: false }
    }

    /// The next link takes the share id and `S` the vectors give `tier`.
    fn give(&self, tier: &str) {
        let id = gcb_core::from_hex(text(&self.x, &[tier, "shareId"])).unwrap();
        let s = b64::decode(text(&self.x, &[tier, "s"])).unwrap();
        self.rng.given.lock().unwrap().extend([id, s]);
    }

    fn prefix(&self) -> String {
        text(&self.x, &["bucket", "prefix"]).to_owned()
    }
}

fn none(_: u32, _: u32) {}

#[test]
fn a_link_made_over_the_visits_session_is_kotlins_link_manifest_and_registration_byte_for_byte_and_is_listed() {
    let w = World::new();
    let door = Arc::new(FakeDoor::new("share.invalid"));
    door.answer(201, "");
    let service: Arc<dyn ShareRegistrar> = Arc::new(ServiceRegistrar::new(door.clone() as Arc<dyn ShareDoor>, Arc::new(gcb_engine::ports::NoLog)));
    let mut made = Vec::new();
    for (n, tier, exp, svc) in [("tier1", Tier::Presigned, Fixed::Days7, None), ("tier2", Tier::Service, Fixed::Days30, Some(service.clone()))] {
        w.give(n);
        let m = w.visit.make(&w.request(tier, exp), svc, None, &none, &Cancel::new()).expect("a link");
        assert_eq!(m.made.link.text().as_str(), text(&w.x, &[n, "link"]), "{n} link");
        assert_eq!(std::fs::read_to_string(format!("{}link-{n}.txt", w.dir)).unwrap().trim(), m.made.link.text().as_str());
        assert_eq!(m.made.end_ms, whole(&w.x, &[n, "endMs"]), "{n} end");
        // The manifest went into the bucket through the destination's own client, under the folder prefix.
        let sealed = w.bucket.get(&format!("{}{}", w.prefix(), m.made.link.id().object_name())).expect("the manifest is in the bucket");
        let plain = gcb_core::share::open_manifest(m.made.link.s(), m.made.link.id().hex(), &sealed).unwrap();
        assert_eq!(b64::encode(&plain), text(&w.x, &[n, "manifest"]), "{n} manifest, byte for byte");
        assert!(m.listed, "{n} is in the device's list");
        made.push(m);
    }
    // Tier 2 was registered once, with Kotlin's expiry and keys.
    let sent = door.sent();
    assert_eq!(sent.len(), 1);
    assert_eq!((sent[0].method, sent[0].path.as_str()), (Method::Put, format!("/api/owner/shares/{}", text(&w.x, &["tier2", "shareId"])).as_str()));
    let body = json::parse_bytes(sent[0].body.as_deref().unwrap()).unwrap();
    assert_eq!(whole(&body, &["exp"]), whole(&w.x, &["tier2", "registered", "exp"]));
    assert_eq!(at(&body, &["keys"]), at(&w.x, &["tier2", "registered", "keys"]));
    // The list holds both, under this destination's key.
    let master = *CloudSecrets::new(w.repo.host.keep.clone(), w.repo.host.wrap.clone()).load().unwrap().master;
    let target = w.repo.destination().unwrap().target_id();
    let listed = LinkFiles::of(&w.repo).with_list(&target, &master, |l| l.all().unwrap().len()).unwrap();
    assert_eq!(listed, 2);
}

#[test]
fn a_stop_ends_a_header_read_in_flight_and_no_manifest_is_written() {
    let w = World::new();
    let key = format!("{}o/{}", w.prefix(), w.item().id);
    w.bucket.inject(1, Fault::Slow { ms: 30_000 }, move |s| s.key == key);
    let stop = Cancel::new();
    let s = stop.clone();
    let o = format!("{}o/", w.prefix());
    // The stop comes while the read is in the bucket's hands.
    w.bucket.on_request(move |seen| {
        if seen.key.starts_with(&o) {
            s.cancel();
        }
    });
    w.give("tier1");
    let started = Instant::now();
    let r = w.visit.make(&w.request(Tier::Presigned, Fixed::Days7), None, None, &none, &stop);
    assert!(started.elapsed() < Duration::from_secs(10), "the read ended with the stop, not after the bucket's 30 s");
    match r {
        Err(CreateError::Failed(f)) => assert_eq!(f.why, OpenWhy::Closed),
        other => panic!("not stopped: {other:?}"),
    }
    w.bucket.clear_on_request();
    assert!(w.bucket.keys().iter().all(|k| !k.starts_with(&format!("{}s/", w.prefix()))), "no manifest");
}

#[test]
fn no_screen_on_no_link_and_the_visit_says_why() {
    let w = World::new();
    w.visit.screen_stopped();
    match w.visit.make(&w.request(Tier::Presigned, Fixed::Days7), None, None, &none, &Cancel::new()) {
        Err(CreateError::Failed(f)) => assert_eq!(f.why, OpenWhy::Closed),
        other => panic!("not refused: {other:?}"),
    }
    assert_eq!(w.bucket.requests().iter().filter(|s| s.method == Method::Put).count(), 0);
}

#[test]
fn the_clients_a_link_opens_go_when_it_is_made_so_a_visits_links_never_pile_up_open_doors() {
    let w = World::new();
    w.give("tier1");
    let run = Cancel::new();
    w.visit.make(&w.request(Tier::Presigned, Fixed::Days7), None, None, &none, &run).expect("a link");
    let open = w.doors.still_open();
    let opened = w.doors.opened.lock().unwrap().len();
    // A second link, over the same session while the first run's stop is still held: its reads client and its manifest
    // writer's door are let go when it is made (review B S2), as Kotlin cancels them.
    w.give("tier1");
    w.visit.make(&w.request(Tier::Presigned, Fixed::Days7), None, None, &none, &Cancel::new()).expect("a link");
    assert!(w.doors.opened.lock().unwrap().len() >= opened + 2, "a reads client and a writer each opened a door");
    assert_eq!(w.doors.still_open(), open, "every door the second link opened is let go");
    drop(run);
}
