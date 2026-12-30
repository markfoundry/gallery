//! Kotlin RepositoryReaderTest: the read-only session of the screens and the restore, made from what a destination keeps on
//! the device: the reasons in the run's order, a door of its own per client, the interactive tries, the stamp and the lost ids.

mod common;

use gcb_engine::bucket::gateway::AccessKeys;
use gcb_engine::destination::Destination;
use gcb_engine::entry::repo;
use gcb_engine::error::CloudWhy;
use gcb_engine::ports::{Door, Link, LinkSource, Method, Store};
use gcb_engine::repository::{BucketDoors, Host, Repository};
use gcb_engine::setup::code::CloudCode;
use gcb_engine::setup::secrets::CloudSecrets;
use gcb_engine::testkit::{Fault, MemBucket, Rig, Spot};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};

struct Fixed(Link);

impl LinkSource for Fixed {
    fn link(&self) -> Link {
        self.0
    }
}

/// Every door the host was asked for (none when `reachable` is off).
struct Doors {
    bucket: MemBucket,
    reachable: AtomicBool,
    opened: Mutex<Vec<Arc<dyn Door>>>,
}

impl BucketDoors for Doors {
    fn open(&self, _to: Destination, _access: AccessKeys) -> Option<Arc<dyn Door>> {
        if !self.reachable.load(Ordering::SeqCst) {
            return None;
        }
        let d: Arc<dyn Door> = self.bucket.door();
        self.opened.lock().unwrap().push(d.clone());
        Some(d)
    }
}

const RAW: [u8; 16] = [3; 16];

fn master() -> [u8; 32] {
    std::array::from_fn(|i| (i * 3 + 1) as u8)
}

struct Kit {
    rig: Rig,
    doors: Arc<Doors>,
    repo: Arc<Repository>,
}

impl Kit {
    fn new() -> Kit {
        let rig = Rig::new(&MemBucket::new("s3.example.test", "photos-test"));
        rig.bucket.put("k", &repo::wrap_master(&RAW, &master()).unwrap());
        rig.bucket.put("repo.json", &repo::repo_json(&RAW));
        let doors = Arc::new(Doors { bucket: rig.bucket.clone(), reachable: AtomicBool::new(true), opened: Mutex::new(Vec::new()) });
        let h = &rig.host;
        let host = Arc::new(Host {
            keep: h.keep.clone(),
            cache: h.cache.clone(),
            wrap: h.wrap.clone(),
            doors: doors.clone(),
            consent: h.consent.clone(),
            clock: h.clock.clone(),
            rng: h.rng.clone(),
            log: h.log.clone(),
        });
        let spot: Arc<Spot> = rig.spot.clone();
        let repo = Repository::new(host, spot);
        Kit { rig, doors, repo }
    }

    fn place(&self) -> Destination {
        self.rig.spot.0.lock().unwrap().clone().unwrap()
    }

    fn save(&self, target_id: &str, m: [u8; 32]) {
        let access = AccessKeys { key_id: "KEYID-0001".to_owned(), sk: String::from("application-key").into() };
        CloudSecrets::new(self.rig.keep.clone(), self.rig.wrap.clone()).save(&access, &CloudCode::of_secret(&RAW), &m, target_id).unwrap();
    }

    fn reader(&self) -> Result<Arc<gcb_engine::library::reader::CloudReader>, CloudWhy> {
        self.repo.reader(Arc::new(Fixed(Link::Unmetered)), gcb_engine::cancel::Cancel::new())
    }
}

#[test]
fn each_reason_comes_in_the_runs_order_and_a_door_is_asked_for_only_once_nothing_saved_is_in_the_way() {
    let kit = Kit::new();
    let place = kit.place();
    let clash = Destination { prefix: "o/".to_owned(), ..place.clone() };
    let faults: [(&str, Option<(String, [u8; 32])>); 3] = [("no secrets", None), ("another place", Some(("cloud:s3.example.com/b/".to_owned(), master()))), ("zeros", Some((place.target_id(), [0; 32])))];
    for (fault, saved) in &faults {
        let rows: [(&str, Option<Destination>, bool, bool, CloudWhy); 4] = [
            ("no destination", None, false, false, CloudWhy::WrongEndpoint),
            ("no consent", Some(clash.clone()), false, false, CloudWhy::NotAllowed),
            ("a folder with a backup's own name", Some(clash.clone()), true, false, CloudWhy::BadFolder),
            ("and no door either", Some(place.clone()), true, false, CloudWhy::NoSecrets),
        ];
        for (what, to, allowed, reachable, why) in rows {
            CloudSecrets::new(kit.rig.keep.clone(), kit.rig.wrap.clone()).clear();
            if let Some((t, m)) = saved {
                kit.save(t, *m);
            }
            *kit.rig.spot.0.lock().unwrap() = to;
            kit.rig.consent.0.store(allowed, Ordering::SeqCst);
            kit.doors.reachable.store(reachable, Ordering::SeqCst);
            kit.doors.opened.lock().unwrap().clear();
            assert_eq!(kit.reader().err(), Some(why), "{what}, {fault}");
            assert!(kit.doors.opened.lock().unwrap().is_empty(), "{what}, {fault}: no door asked for");
        }
    }
    *kit.rig.spot.0.lock().unwrap() = Some(place.clone());
    kit.save(&place.target_id(), master());
    kit.doors.reachable.store(false, Ordering::SeqCst);
    assert_eq!(kit.reader().err(), Some(CloudWhy::WrongEndpoint), "no door to that place");
    kit.doors.reachable.store(true, Ordering::SeqCst);
    let r = kit.reader().unwrap();
    assert_eq!(kit.doors.opened.lock().unwrap().len(), 1, "the session's own door, opened with it");
    r.close();
    assert!(r.closed());
}

#[test]
fn each_client_of_the_session_has_a_door_of_its_own_and_the_interactive_tries() {
    let kit = Kit::new();
    kit.save(&kit.place().target_id(), master());
    let r = kit.reader().unwrap();
    assert_eq!(kit.doors.opened.lock().unwrap().len(), 1);
    let (video, _cancel) = r.new_reads().unwrap();
    assert_eq!(kit.doors.opened.lock().unwrap().len(), 2, "a client for a video");
    kit.rig.bucket.inject(10, Fault::status(500, "InternalError"), |s| s.method == Method::Get && s.key == "x");
    assert!(video.get_limited("x", 100).is_err());
    assert_eq!(kit.rig.bucket.count(Method::Get, "x"), 2, "a screen's request is tried twice, not a run's five times");
    r.close();
    let before = kit.rig.bucket.requests().len();
    assert!(video.get_limited("repo.json", 4096).is_err(), "a closed session's clients send nothing");
    assert_eq!(kit.rig.bucket.requests().len(), before);
}

#[test]
fn the_callers_cancel_ends_every_call_of_the_session() {
    let kit = Kit::new();
    kit.save(&kit.place().target_id(), master());
    let outer = gcb_engine::cancel::Cancel::new();
    let r = kit.repo.reader(Arc::new(Fixed(Link::Unmetered)), outer.clone()).unwrap();
    assert!(r.reads().get_limited("repo.json", 4096).unwrap().is_some());
    let (video, alone) = r.new_reads().unwrap();
    let door = Arc::downgrade(&kit.doors.opened.lock().unwrap().pop().unwrap());
    alone.cancel();
    drop((video, alone));
    assert!(door.upgrade().is_none(), "a client cancelled alone frees its door: the caller's cancel keeps no hold on it");
    let before = kit.rig.bucket.requests().len();
    outer.cancel();
    assert!(r.reads().get_limited("repo.json", 4096).is_err());
    assert_eq!(kit.rig.bucket.requests().len(), before, "nothing is sent once the caller's scope is cancelled");
}

#[test]
fn the_session_is_for_its_key_and_place_and_reads_what_the_last_check_found_missing() {
    let kit = Kit::new();
    kit.save(&kit.place().target_id(), master());
    let stamp = gcb_core::keys::CloudKeys::new(&master()).stamp(&kit.place().target_id());
    kit.rig.keep.replace("cloud-state.json".to_owned(), format!("{{\"stamp\":\"{stamp}\",\"lost\":[\"a1\",\"b2\"]}}").into_bytes()).unwrap();
    let r = kit.repo.reader(Arc::new(Fixed(Link::Metered)), gcb_engine::cancel::Cancel::new()).unwrap();
    assert_eq!(r.stamp, stamp);
    assert_eq!(r.target_id, kit.place().target_id());
    assert_eq!(r.lost_ids, ["a1".to_owned(), "b2".to_owned()].into_iter().collect());
    assert_eq!(r.link(), Link::Metered, "the host's network rule");
    r.close();
    kit.rig.keep.replace("cloud-state.json".to_owned(), b"{\"stamp\":\"another\",\"lost\":[\"a1\"]}".to_vec()).unwrap();
    assert!(kit.reader().unwrap().lost_ids.is_empty(), "a state file of another key or place is not this session's");
}
