//! Kotlin BucketSetupTest on MemBucket: the attempt's own client and consent, the steps, what the device holds, the keys.

mod common;

use gcb_engine::bucket::gateway::AccessKeys;
use gcb_engine::destination::Destination;
use gcb_engine::entry::repo;
use gcb_engine::error::CloudWhy;
use gcb_engine::ports::{Consent, Door, Method, PortError, SecretWrap};
use gcb_engine::repository::{BucketDoors, Host};
use gcb_engine::setup::bucket_setup::{BucketSetup, Held, Opened, SetupAttempt};
use gcb_engine::setup::cloud_setup::{Created, Probe};
use gcb_engine::setup::code::{CloudCode, Parsed};
use gcb_engine::setup::secrets::{CloudSecrets, FILE};
use gcb_engine::testkit::{Fault, MemBucket, MemWrap, Rig};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};

/// A consent that notes every place it is asked about.
#[derive(Default)]
struct Asked {
    no: AtomicBool,
    asked: Mutex<Vec<(String, String)>>,
}

impl Consent for Asked {
    fn allows(&self, host: String, bucket: String) -> bool {
        self.asked.lock().unwrap().push((host, bucket));
        !self.no.load(Ordering::SeqCst)
    }
}

/// Doors that give `bucket`'s door, or one that says it is for another bucket or host, or none; every one is kept.
struct Doors {
    bucket: MemBucket,
    other: Option<(&'static str, &'static str)>,
    none: bool,
    opened: Mutex<Vec<Arc<dyn Door>>>,
}

/// A door to another place than the one asked for.
struct Elsewhere(Arc<dyn Door>, String, String);

impl Door for Elsewhere {
    fn host(&self) -> String {
        self.1.clone()
    }
    fn bucket(&self) -> String {
        self.2.clone()
    }
    fn send(&self, call: gcb_engine::ports::Call) -> Result<gcb_engine::ports::Response, gcb_engine::ports::NetError> {
        self.0.send(call)
    }
    fn now_ms(&self) -> i64 {
        self.0.now_ms()
    }
    fn adjust_clock(&self, server_ms: i64) {
        self.0.adjust_clock(server_ms);
    }
    fn cancel(&self) {
        self.0.cancel();
    }
}

impl BucketDoors for Doors {
    fn open(&self, _to: Destination, _access: AccessKeys) -> Option<Arc<dyn Door>> {
        if self.none {
            return None;
        }
        let real: Arc<dyn Door> = self.bucket.door();
        let door: Arc<dyn Door> = match self.other {
            Some((h, b)) => Arc::new(Elsewhere(real, h.to_owned(), b.to_owned())),
            None => real,
        };
        self.opened.lock().unwrap().push(door.clone());
        Some(door)
    }
}

struct Kit {
    rig: Rig,
    consent: Arc<Asked>,
    doors: Arc<Doors>,
    raw: [u8; 16],
    master: [u8; 32],
}

impl Kit {
    fn new() -> Kit {
        Kit::with(None, false)
    }

    fn with(other: Option<(&'static str, &'static str)>, none: bool) -> Kit {
        let rig = Rig::new(&MemBucket::new("s3.example.test", "photos-test"));
        let doors = Arc::new(Doors { bucket: rig.bucket.clone(), other, none, opened: Mutex::new(Vec::new()) });
        let raw: [u8; 16] = std::array::from_fn(|i| (i * 7 + 3) as u8);
        let master: [u8; 32] = std::array::from_fn(|i| (i * 5 + 11) as u8);
        Kit { rig, consent: Arc::new(Asked::default()), doors, raw, master }
    }

    fn host(&self, wrap: Arc<dyn SecretWrap>) -> Arc<Host> {
        let h = &self.rig.host;
        Arc::new(Host {
            keep: h.keep.clone(),
            cache: h.cache.clone(),
            wrap,
            doors: self.doors.clone(),
            consent: self.consent.clone(),
            clock: h.clock.clone(),
            rng: h.rng.clone(),
            log: h.log.clone(),
        })
    }

    fn setup(&self) -> Arc<BucketSetup> {
        BucketSetup::new(self.host(self.rig.wrap.clone()))
    }

    fn place(&self) -> Destination {
        self.rig.spot.0.lock().unwrap().clone().unwrap()
    }

    fn access() -> AccessKeys {
        AccessKeys { key_id: "KEYID-0001".to_owned(), sk: String::from("application-key").into() }
    }

    fn attempt(&self) -> Arc<SetupAttempt> {
        self.setup().attempt(self.place(), Kit::access()).unwrap()
    }

    fn code(&self) -> CloudCode {
        CloudCode::of_secret(&self.raw)
    }

    fn write_repo(&self) {
        self.rig.bucket.put("k", &repo::wrap_master(&self.raw, &self.master).unwrap());
        self.rig.bucket.put("repo.json", &repo::repo_json(&self.raw));
    }

    fn save(&self, target_id: &str, master: &[u8; 32]) {
        CloudSecrets::new(self.rig.keep.clone(), self.rig.wrap.clone()).save(&Kit::access(), &self.code(), master, target_id).unwrap();
    }

    fn writes(&self) -> Vec<String> {
        self.rig.bucket.requests().iter().filter(|s| !matches!(s.method, Method::Get | Method::Head)).map(|s| s.key.clone()).collect()
    }
}

fn yes() -> bool {
    true
}

#[test]
fn what_the_device_holds_is_said_for_each_case() {
    let kit = Kit::new();
    kit.write_repo();
    let a = kit.attempt();
    let Opened::Ok(keys) = a.open(&kit.code()) else { panic!("the code opens k") };
    let requests = kit.rig.bucket.requests().len();
    let other: [u8; 32] = [9; 32];
    let place = kit.place().target_id();
    let rows: [(&str, Option<(&str, [u8; 32])>, Held); 6] = [
        ("nothing saved", None, Held::None),
        ("another key at this place", Some((&place, other)), Held::OtherKey),
        ("another key in a file that names no place", Some(("", other)), Held::OtherKey),
        ("this key at another place", Some(("cloud:s3.example.com/b/", kit.master)), Held::SameKeyOtherPlace),
        ("this key at this place", Some((&place, kit.master)), Held::SameKeySamePlace),
        ("this key in a file that names no place (an earlier build)", Some(("", kit.master)), Held::SameKeySamePlace),
    ];
    for (what, saved, held) in rows {
        CloudSecrets::new(kit.rig.keep.clone(), kit.rig.wrap.clone()).clear();
        if let Some((t, m)) = saved {
            kit.save(t, &m);
        }
        assert_eq!(a.held_before(&keys), held, "{what}");
        assert!(keys.usable(), "{what}: the keys asked about stay the caller's");
    }
    assert_eq!(kit.rig.bucket.requests().len(), requests, "no request to look at the device");
}

#[test]
fn a_copy_is_keys_of_its_own_a_discard_zeroes_both_and_then_gives_no_copy() {
    let kit = Kit::new();
    let keys = kit.attempt().new_keys().unwrap();
    assert!(keys.usable());
    assert_eq!(format!("{keys:?}"), "SetupKeys(hidden)");
    let copy = keys.copy().unwrap();
    assert_eq!(copy.code_text(), keys.code_text());
    keys.discard();
    assert!(!keys.usable());
    assert_eq!(keys.code_text(), CloudCode::of_secret(&[0; 16]).text(), "the code is zeroed");
    assert!(keys.copy().is_none(), "no copy of keys that were discarded");
    assert!(copy.usable(), "the copy taken before is its own");
    let second = copy.copy().unwrap();
    copy.discard();
    copy.discard();
    assert!(!copy.usable());
    assert!(second.usable(), "a copy of a copy is its own too");
    assert_ne!(kit.attempt().new_keys().unwrap().code_text(), second.code_text(), "two new keys are not the same");
}

#[test]
fn keys_of_zeros_are_not_usable_and_nothing_is_written_with_them() {
    let kit = Kit::new();
    let a = kit.attempt();
    let keys = a.new_keys().unwrap();
    keys.discard();
    assert_eq!(a.create(&keys, &yes), Created::EmptyKey);
    assert_eq!(a.write_marker(&keys, &yes), Created::EmptyKey);
    assert!(kit.writes().is_empty());
}

#[test]
fn each_step_gives_what_cloud_setup_gives_over_the_same_bucket() {
    let kit = Kit::new();
    let a = kit.attempt();
    assert_eq!(a.probe(), Probe::New);
    let keys = a.new_keys().unwrap();
    assert_eq!(a.create(&keys, &yes), Created::Done);
    assert_eq!(kit.writes(), vec!["k", "repo.json"]);
    assert_eq!(a.create(&keys, &yes), Created::Done, "the same repository is confirmed again");
    let strangers = a.new_keys().unwrap();
    assert_eq!(a.create(&strangers, &yes), Created::Occupied);
    let typed = match CloudCode::parse(&keys.code_text()) {
        Parsed::Ok(c) => c,
        other => panic!("{other:?}"),
    };
    assert!(matches!(a.probe(), Probe::Existing { .. }));
    let Opened::Ok(opened) = a.open(&typed) else { panic!("its code opens it") };
    let mut typed = typed;
    typed.wipe();
    assert!(opened.usable() && opened.code_text() == keys.code_text(), "wiping the typed code leaves the keys' own");
    assert!(matches!(a.open(&CloudCode::of_secret(&[7; 16])), Opened::WrongCode));
    // A marker that is gone: partial, and only the marker is written.
    kit.rig.bucket.remove("repo.json");
    assert_eq!(a.probe(), Probe::Partial);
    assert_eq!(a.write_marker(&opened, &|| false), Created::Cancelled);
    assert_eq!(a.write_marker(&opened, &yes), Created::Done);
    assert_eq!(kit.writes(), vec!["k", "repo.json", "repo.json"]);
    // Someone's files: not empty, nothing made.
    for k in kit.rig.bucket.keys() {
        kit.rig.bucket.remove(&k);
    }
    kit.rig.bucket.put("holiday.jpg", &[0; 10]);
    assert_eq!(a.probe(), Probe::NotEmpty);
    assert_eq!(a.create(&a.new_keys().unwrap(), &yes), Created::Occupied);
    // A key the bucket refuses.
    kit.rig.bucket.inject(20, Fault::status(403, "InvalidAccessKeyId"), |_| true);
    assert_eq!(a.probe(), Probe::Failed(Some(CloudWhy::WrongKey)));
    assert!(matches!(a.open(&kit.code()), Opened::Failed(Some(CloudWhy::WrongKey))));
    assert_eq!(kit.writes().len(), 3);
}

#[test]
fn an_attempt_is_none_when_the_host_may_not_reach_the_place_or_gives_a_door_to_another() {
    let none = Kit::with(None, true);
    assert!(none.setup().attempt(none.place(), Kit::access()).is_none());
    for other in [("s3.example.test", "other-bucket"), ("localhost", "photos-test")] {
        let kit = Kit::with(Some(other), false);
        assert!(kit.setup().attempt(kit.place(), Kit::access()).is_none(), "{other:?}");
        let door = kit.doors.opened.lock().unwrap()[0].clone();
        assert!(door.send(gcb_engine::ports::Call::new(Method::Get, Some("x"))).is_err(), "and that door was closed");
        assert!(kit.rig.bucket.requests().is_empty());
    }
}

#[test]
fn cancelling_one_attempt_leaves_another_of_the_same_setup_answering() {
    let kit = Kit::new();
    let setup = kit.setup();
    let first = setup.attempt(kit.place(), Kit::access()).unwrap();
    let second = setup.attempt(kit.place(), Kit::access()).unwrap();
    assert_eq!(kit.doors.opened.lock().unwrap().len(), 2, "a door of its own for each attempt");
    first.cancel();
    assert!(matches!(first.probe(), Probe::Failed(_)), "the cancelled one asks nothing more");
    assert!(kit.rig.bucket.requests().is_empty());
    // Its reads fail before any write could be asked for: nothing is written.
    assert!(matches!(first.create(&first.new_keys().unwrap(), &yes), Created::Failed(None) | Created::Cancelled));
    assert!(kit.writes().is_empty());
    assert_eq!(second.probe(), Probe::New);
}

#[test]
fn an_attempt_cancelled_after_its_reads_writes_nothing_and_says_cancelled() {
    let kit = Kit::new();
    let attempt = kit.setup().attempt(kit.place(), Kit::access()).unwrap();
    let keys = attempt.new_keys().unwrap();
    // The page's own check still says yes; the attempt was cancelled meanwhile (Back pressed during the reads).
    let cancel_then_yes = || {
        attempt.cancel();
        true
    };
    assert_eq!(attempt.create(&keys, &cancel_then_yes), Created::Cancelled, "the attempt's own stop is asked before each write");
    assert!(kit.writes().is_empty());
    let marker_only = kit.setup().attempt(kit.place(), Kit::access()).unwrap();
    let cancel_then_yes = || {
        marker_only.cancel();
        true
    };
    assert_eq!(marker_only.write_marker(&keys, &cancel_then_yes), Created::Cancelled);
    assert!(kit.writes().is_empty());
}

#[test]
fn every_request_of_an_attempt_asks_the_hosts_consent_for_exactly_its_place() {
    let kit = Kit::new();
    let a = kit.attempt();
    assert_eq!(a.probe(), Probe::New);
    let requests = kit.rig.bucket.requests().len();
    assert!(requests > 0);
    let place = kit.place();
    assert_eq!(*kit.consent.asked.lock().unwrap(), vec![(place.host.clone(), place.bucket.clone()); requests], "asked before each request, for this place only");
    kit.consent.no.store(true, Ordering::SeqCst);
    assert_eq!(a.probe(), Probe::Failed(Some(CloudWhy::NotAllowed)));
    assert_eq!(kit.rig.bucket.requests().len(), requests, "no request once the consent is withdrawn");
}

#[test]
fn an_attempts_client_tries_five_times() {
    let kit = Kit::new();
    kit.rig.bucket.inject(100, Fault::Status { code: 503, error_code: Some("SlowDown".to_owned()), headers: vec![("Retry-After".to_owned(), "0".to_owned())] }, |_| true);
    assert!(matches!(kit.attempt().probe(), Probe::Failed(_)));
    assert_eq!(kit.rig.bucket.requests().len(), 5);
}

#[test]
fn keep_saves_the_key_id_the_application_key_the_code_the_master_and_the_place() {
    let kit = Kit::new();
    let a = kit.attempt();
    let keys = a.new_keys().unwrap();
    kit.save("cloud:old/place/", &[3; 32]);
    a.keep(&keys).unwrap();
    let saved = CloudSecrets::new(kit.rig.keep.clone(), kit.rig.wrap.clone()).load().unwrap();
    assert_eq!(saved.access.key_id, "KEYID-0001");
    assert_eq!(saved.access.sk.as_str(), "application-key");
    assert_eq!(saved.code.text(), keys.code_text());
    assert_eq!(saved.target_id, kit.place().target_id());
    assert_eq!(a.held_before(&keys), Held::SameKeySamePlace, "the master kept is the keys' own");
    assert!(keys.usable(), "the keys are the caller's to discard");
}

#[test]
fn keys_that_were_discarded_are_never_kept_over_the_saved_ones() {
    let kit = Kit::new();
    let a = kit.attempt();
    kit.save(&kit.place().target_id(), &kit.master);
    let before = kit.rig.keep.get(FILE).unwrap();
    let keys = a.new_keys().unwrap();
    keys.discard();
    assert!(a.keep(&keys).is_err());
    assert_eq!(kit.rig.keep.get(FILE).unwrap(), before);
}

/// A device key whose seal fails (Kotlin's `ProviderException`).
struct FailingSeal(MemWrap);

impl SecretWrap for FailingSeal {
    fn seal(&self, _plain: Vec<u8>, _ad: Vec<u8>) -> Result<Vec<u8>, PortError> {
        Err(PortError::Failed { what: "keystore".to_owned() })
    }
    fn open(&self, sealed: Vec<u8>, ad: Vec<u8>) -> Result<Vec<u8>, PortError> {
        self.0.open(sealed, ad)
    }
}

#[test]
fn a_seal_that_fails_is_an_error_and_keeps_nothing() {
    let kit = Kit::new();
    let a = BucketSetup::new(kit.host(Arc::new(FailingSeal(MemWrap::default())))).attempt(kit.place(), Kit::access()).unwrap();
    let keys = a.new_keys().unwrap();
    assert!(a.keep(&keys).is_err());
    assert!(kit.rig.keep.get(FILE).is_none());
    assert!(keys.usable());
}
