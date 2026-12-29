//! Kotlin ShareCreatorTest, ShareHeadersTest, ServiceRegistrarTest's creator cases and WebShareFixturesTest: links made by the
//! creator over an in-memory `ShareBucket`, and the share vectors (`vectors/share`) made again byte for byte from their inputs.

use gcb_core::b64;
use gcb_core::format::{KIND_ORIGINAL, KIND_THUMB};
use gcb_core::json::{self, Value};
use gcb_core::share::{Manifest, Tier};
use gcb_core::sigv4::Credentials;
use gcb_engine::cancel::Cancel;
use gcb_engine::entry::CloudEntry;
use gcb_engine::error::{CloudError, CloudWhy, OpenWhy};
use gcb_engine::ports::{NetError, PortError, Rng};
use gcb_engine::share::creator::{CreateError, Ranged, ShareBucket, ShareCreator, ShareRequest, ShareSigning};
use gcb_engine::share::expiry::{self, Fixed, ShareExpiry};
use gcb_engine::share::link::ShareId;
use gcb_engine::share::registrar::{ServiceWhy, ShareRegistrar};
use gcb_engine::testkit::{ManualClock, SeqRng, VecLog};
use std::collections::{HashMap, VecDeque};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use zeroize::Zeroizing;

// ------------------------------------------------------------------------------------------------------------ the fakes

#[derive(Default)]
struct MapBucket {
    objects: Mutex<HashMap<String, Vec<u8>>>,
    asked: Mutex<Vec<String>>,
    puts: Mutex<Vec<(String, Vec<u8>)>>,
    faults: Mutex<HashMap<String, VecDeque<CloudError>>>,
    /// Answers a 200 with the whole object instead of a 206 (a bucket that ignores ranges).
    ignores_range: AtomicBool,
    closed: AtomicBool,
    gate: Mutex<Option<OpenWhy>>,
    refusal: Mutex<Option<(OpenWhy, Option<CloudWhy>)>>,
    master: Mutex<Option<[u8; 32]>>,
    now: AtomicUsize,
    most: AtomicUsize,
    /// Called inside each read (a stop landing mid read).
    on_read: Mutex<Option<Box<dyn Fn() + Send>>>,
    on_put: Mutex<Option<Box<dyn Fn() + Send>>>,
    hangs: AtomicBool,
}

impl MapBucket {
    fn with_master(master: [u8; 32]) -> Arc<MapBucket> {
        let b = MapBucket::default();
        *b.master.lock().unwrap() = Some(master);
        Arc::new(b)
    }

    fn put_object(&self, name: &str, bytes: Vec<u8>) {
        self.objects.lock().unwrap().insert(name.to_owned(), bytes);
    }

    fn fault(&self, name: &str, e: CloudError) {
        self.faults.lock().unwrap().entry(name.to_owned()).or_default().push_back(e);
    }

    fn reads_of(&self, name: &str) -> usize {
        self.asked.lock().unwrap().iter().filter(|n| *n == name).count()
    }
}

impl ShareBucket for MapBucket {
    fn gate(&self, _allow_metered: bool) -> Option<OpenWhy> {
        *self.gate.lock().unwrap()
    }

    fn refusal(&self) -> Option<(OpenWhy, Option<CloudWhy>)> {
        *self.refusal.lock().unwrap()
    }

    fn get_range(&self, name: &str, from: u64, to: u64, cancel: &Arc<Cancel>) -> Result<Ranged, CloudError> {
        let at = self.now.fetch_add(1, Ordering::SeqCst) + 1;
        self.most.fetch_max(at, Ordering::SeqCst);
        std::thread::sleep(std::time::Duration::from_millis(3));
        self.asked.lock().unwrap().push(name.to_owned());
        if let Some(f) = self.on_read.lock().unwrap().as_ref() {
            f();
        }
        // A read that hangs until the run's stop ends it (the door the stop cancels).
        while self.hangs.load(Ordering::SeqCst) && !cancel.is_cancelled() {
            std::thread::sleep(std::time::Duration::from_millis(2));
        }
        self.now.fetch_sub(1, Ordering::SeqCst);
        if cancel.is_cancelled() {
            return Err(CloudError::Stopped);
        }
        if let Some(e) = self.faults.lock().unwrap().get_mut(name).and_then(VecDeque::pop_front) {
            return Err(e);
        }
        let objects = self.objects.lock().unwrap();
        let o = objects.get(name).ok_or(CloudError::Missing)?;
        let len = o.len() as u64;
        if self.ignores_range.load(Ordering::SeqCst) {
            return Ok(Ranged { status: 200, content_range: None, bytes: o.clone() });
        }
        if from >= len {
            return Ok(Ranged { status: 416, content_range: None, bytes: Vec::new() });
        }
        let end = to.min(len - 1);
        Ok(Ranged { status: 206, content_range: Some(format!("bytes {from}-{end}/{len}")), bytes: o[from as usize..=end as usize].to_vec() })
    }

    fn put(&self, name: &str, bytes: Vec<u8>) -> Result<(), CloudError> {
        if let Some(f) = self.on_put.lock().unwrap().as_ref() {
            f();
        }
        self.puts.lock().unwrap().push((name.to_owned(), bytes.clone()));
        self.put_object(name, bytes);
        Ok(())
    }

    fn master(&self) -> Option<Zeroizing<[u8; 32]>> {
        if self.closed.load(Ordering::SeqCst) {
            return None;
        }
        self.master.lock().unwrap().map(Zeroizing::new)
    }

    fn closed(&self) -> bool {
        self.closed.load(Ordering::SeqCst)
    }

    fn stamp(&self) -> String {
        "a".repeat(32)
    }
}

/// Random bytes given in order, then counted ones.
#[derive(Default)]
struct GivenRng {
    given: Mutex<VecDeque<Vec<u8>>>,
    rest: SeqRng,
}

impl Rng for GivenRng {
    fn bytes(&self, len: u32) -> Result<Vec<u8>, PortError> {
        match self.given.lock().unwrap().pop_front() {
            Some(b) => {
                assert_eq!(b.len(), len as usize);
                Ok(b)
            }
            None => self.rest.bytes(len),
        }
    }
}

#[derive(Default)]
struct Registrar {
    made: Mutex<Vec<(ShareId, i64, Vec<String>)>>,
    cancelled: Mutex<Vec<ShareId>>,
    fail: Mutex<Option<ServiceWhy>>,
}

impl ShareRegistrar for Registrar {
    fn host(&self) -> String {
        "share.invalid".to_owned()
    }

    fn register(&self, id: &ShareId, exp_ms: i64, keys: &[String]) -> Result<(), ServiceWhy> {
        if let Some(why) = self.fail.lock().unwrap().take() {
            return Err(why);
        }
        self.made.lock().unwrap().push((id.clone(), exp_ms, keys.to_vec()));
        Ok(())
    }

    fn cancel(&self, id: &ShareId) -> Result<(), ServiceWhy> {
        self.cancelled.lock().unwrap().push(id.clone());
        Ok(())
    }

    fn cancel_all(&self) -> Result<(), ServiceWhy> {
        Ok(())
    }
}

struct Kit {
    bucket: Arc<MapBucket>,
    registrar: Arc<Registrar>,
    rng: Arc<GivenRng>,
    log: Arc<VecLog>,
    clock: Arc<ManualClock>,
    master: [u8; 32],
}

const AT: i64 = 1_798_540_200_000;
const VIEWER: &str = "https://viewer.example";

fn signing(prefix: &str) -> ShareSigning {
    // The fixtures' own signing pair, made at runtime: not a key of anyone's.
    let value = format!("fixture-{}", "signing-value");
    ShareSigning { signer: Credentials::new("fixture-key-id", &value), region: "us-west-004".to_owned(), host: "fixture.invalid".to_owned(), bucket: "fixture-bucket".to_owned(), prefix: prefix.to_owned() }
}

impl Kit {
    fn new(master: [u8; 32]) -> Kit {
        Kit { bucket: MapBucket::with_master(master), registrar: Arc::new(Registrar::default()), rng: Arc::new(GivenRng::default()), log: Arc::new(VecLog::default()), clock: Arc::new(ManualClock::new(AT)), master }
    }

    fn creator_with(&self, prefix: &str, service: bool) -> ShareCreator {
        ShareCreator {
            bucket: self.bucket.clone(),
            signing: signing(prefix),
            registrar: service.then(|| self.registrar.clone() as Arc<dyn ShareRegistrar>),
            clock: self.clock.clone(),
            rng: self.rng.clone(),
            log: self.log.clone(),
        }
    }

    fn creator(&self) -> ShareCreator {
        self.creator_with("phone/", true)
    }

    /// Item `n`: an original of `size` bytes and (with `thumb`) a thumbnail, sealed as a backup seals them, in the bucket.
    fn put(&self, n: u8, size: usize, thumb: bool) -> (CloudEntry, Vec<u8>) {
        let id_raw = gcb_core::hash::sha256(&[b"item ", &[n][..]].concat());
        let id = gcb_core::to_hex(&id_raw);
        let plain: Vec<u8> = (0..size).map(|i| (i * 7 + usize::from(n)) as u8).collect();
        self.bucket.put_object(&format!("o/{id}"), gcb_core::container::seal(&self.master, KIND_ORIGINAL, &id_raw, &plain, Some(b"{}")).unwrap());
        if thumb {
            let small = vec![n; 700];
            self.bucket.put_object(&format!("t/{id}"), gcb_core::container::seal(&self.master, KIND_THUMB, &id_raw, &small, None).unwrap());
        }
        (entry(&id, &format!("IMG_{n}.jpg"), "image/jpeg", size as u64, thumb), plain)
    }
}

fn entry(id: &str, name: &str, mime: &str, size: u64, thumbnail: bool) -> CloudEntry {
    CloudEntry {
        id: id.to_owned(),
        name: name.to_owned(),
        folder: "DCIM/Camera/".to_owned(),
        mime: mime.to_owned(),
        size,
        modified_ms: 1_781_000_000_000,
        taken_ms: 1_781_519_230_000,
        width: 28,
        height: 28,
        private_folder: false,
        sha256: None,
        thumbnail,
        at_ms: 1_781_600_000_000,
        rebuilt: false,
    }
}

fn request(items: Vec<CloudEntry>, expiry: ShareExpiry, tier: Tier) -> ShareRequest {
    ShareRequest { items, expiry, tier, viewer: VIEWER.to_owned(), title: None, allow_metered: false }
}

fn none(_: u32, _: u32) {}

fn failed(r: Result<impl core::fmt::Debug, CreateError>) -> gcb_engine::share::creator::ShareFailed {
    match r {
        Err(CreateError::Failed(f)) => f,
        other => panic!("not a failure: {other:?}"),
    }
}

fn manifest_of(k: &Kit, link: &gcb_engine::share::link::ShareLink) -> Manifest {
    let sealed = k.bucket.objects.lock().unwrap().get(&link.id().object_name()).cloned().unwrap();
    let plain = gcb_core::share::open_manifest(link.s(), link.id().hex(), &sealed).unwrap();
    Manifest::read(&plain, link.tier()).unwrap()
}

// ------------------------------------------------------------------------------------------------------------- the links

#[test]
fn a_tier_one_link_presigns_every_object_and_its_keys_open_the_items_and_nothing_else() {
    let k = Kit::new([3; 32]);
    let (a, plain) = k.put(1, 3000, true);
    let (b, _) = k.put(2, 70_000, false);
    // Made 789 ms into a second: every time is that second's, as a signature's date has no milliseconds.
    k.clock.set(AT + 789);
    let made = k.creator().create(&request(vec![a.clone(), b.clone(), a.clone()], ShareExpiry::Fixed(Fixed::Day1), Tier::Presigned), &none, &Cancel::new()).unwrap();
    assert_eq!(made.end_ms, AT + 86_400_000);
    assert!(made.link.manifest_url().unwrap().contains("X-Amz-Date=20261229T103000Z"));
    assert_eq!(made.link.tier(), Tier::Presigned);
    let m = manifest_of(&k, &made.link);
    assert_eq!((m.created_ms, m.end_ms), (expiry::second(AT), made.end_ms));
    assert_eq!(m.items.iter().map(|i| i.id.clone()).collect::<Vec<_>>(), vec![a.id.clone(), b.id.clone()], "each item once, in the order chosen");
    let first = &m.items[0];
    let urls = first.urls.as_ref().unwrap();
    assert!(urls.original.starts_with(&format!("https://fixture.invalid/fixture-bucket/phone/o/{}?", a.id)));
    assert!(urls.original.contains("X-Amz-Expires=86400"));
    assert!(urls.thumb.as_ref().unwrap().contains(&format!("/phone/t/{}?", a.id)));
    assert!(m.items[1].urls.as_ref().unwrap().thumb.is_none() && m.items[1].thumb.is_none(), "no thumbnail, no K_t");
    let id: [u8; 32] = gcb_core::hex_array(&a.id).unwrap();
    let o = k.bucket.objects.lock().unwrap().get(&format!("o/{}", a.id)).cloned().unwrap();
    assert_eq!(gcb_core::container::open_original_with_key(&first.original, &id, a.size, &o).unwrap(), plain, "K_o opens the original");
    let t = k.bucket.objects.lock().unwrap().get(&format!("t/{}", a.id)).cloned().unwrap();
    assert_eq!(gcb_core::container::open_small_with_key(first.thumb.as_ref().unwrap(), KIND_THUMB, &id, &t).unwrap(), vec![1u8; 700]);
    assert!(gcb_core::container::open_original_with_key(&m.items[1].original, &id, a.size, &o).is_err(), "another item's key opens nothing of it");
    assert_eq!((made.record.photos, made.record.videos, made.record.service_host.as_deref()), (2, 0, None));
    assert_eq!(made.record.link.as_str(), made.link.text().as_str());
    assert_eq!(k.bucket.puts.lock().unwrap().len(), 1, "the manifest is the one write");
    assert!(k.registrar.made.lock().unwrap().is_empty(), "a tier 1 link asks nobody but the bucket");
    assert_eq!(k.log.all(), vec!["I ShareCreator create: tier 1, 2 items".to_owned()]);
}

#[test]
fn a_tier_two_link_registers_its_manifest_and_the_items_objects_and_carries_no_addresses() {
    let k = Kit::new([3; 32]);
    let (a, _) = k.put(1, 3000, true);
    let (mut b, _) = k.put(2, 3000, false);
    b.mime = "video/mp4".to_owned();
    let made = k.creator().create(&request(vec![a.clone(), b.clone()], ShareExpiry::Fixed(Fixed::Days30), Tier::Service), &none, &Cancel::new()).unwrap();
    let (id, exp, keys) = k.registrar.made.lock().unwrap()[0].clone();
    assert_eq!(&id, made.link.id());
    assert_eq!(exp, expiry::second(AT) + 30 * 86_400_000);
    assert_eq!(keys, vec![id.object_name(), format!("o/{}", a.id), format!("t/{}", a.id), format!("o/{}", b.id)]);
    let m = manifest_of(&k, &made.link);
    assert!(m.items.iter().all(|i| i.urls.is_none()));
    assert_eq!((made.record.photos, made.record.videos, made.record.service_host.as_deref()), (1, 1, Some("share.invalid")));
}

#[test]
fn a_thumbnail_that_is_missing_or_not_ours_leaves_the_item_without_one() {
    let k = Kit::new([3; 32]);
    let (a, _) = k.put(1, 3000, true);
    let (b, _) = k.put(2, 3000, true);
    let (c, _) = k.put(3, 3000, true);
    k.bucket.objects.lock().unwrap().remove(&format!("t/{}", a.id));
    k.bucket.put_object(&format!("t/{}", b.id), vec![9; 10]);
    k.bucket.put_object(&format!("t/{}", c.id), vec![9; 100]);
    let made = k.creator().create(&request(vec![a, b, c], ShareExpiry::Fixed(Fixed::Day1), Tier::Presigned), &none, &Cancel::new()).unwrap();
    assert!(manifest_of(&k, &made.link).items.iter().all(|i| i.thumb.is_none() && i.urls.as_ref().unwrap().thumb.is_none()));
}

#[test]
fn an_original_that_is_missing_or_not_what_the_list_says_stops_the_share_before_anything_is_written() {
    let k = Kit::new([3; 32]);
    let (a, _) = k.put(1, 3000, true);
    let (b, _) = k.put(2, 3000, true);
    let (mut c, _) = k.put(3, 3000, true);
    k.bucket.objects.lock().unwrap().remove(&format!("o/{}", a.id));
    c.size = 2999;
    let f = failed(k.creator().create(&request(vec![a.clone(), b.clone(), c.clone()], ShareExpiry::Fixed(Fixed::Day1), Tier::Presigned), &none, &Cancel::new()));
    assert_eq!((f.why, f.missing, f.damaged), (OpenWhy::Missing, vec![a.id.clone()], vec![c.id.clone()]));
    let f = failed(k.creator().create(&request(vec![b.clone(), c.clone()], ShareExpiry::Fixed(Fixed::Day1), Tier::Presigned), &none, &Cancel::new()));
    assert_eq!((f.why, f.damaged), (OpenWhy::Damaged, vec![c.id.clone()]));
    let mut d = b.clone();
    d.size = 70_000;
    assert_eq!(failed(k.creator().create(&request(vec![d], ShareExpiry::Fixed(Fixed::Day1), Tier::Presigned), &none, &Cancel::new())).why, OpenWhy::Damaged, "an object shorter than its list says");
    assert!(k.bucket.puts.lock().unwrap().is_empty());
}

#[test]
fn a_bucket_whose_ranged_answers_cannot_be_used_or_that_refuses_stops_the_share_in_its_own_words() {
    let k = Kit::new([3; 32]);
    let (a, _) = k.put(1, 3000, true);
    let req = request(vec![a.clone()], ShareExpiry::Fixed(Fixed::Day1), Tier::Presigned);
    k.bucket.ignores_range.store(true, Ordering::SeqCst);
    assert_eq!(failed(k.creator().create(&req, &none, &Cancel::new())).why, OpenWhy::BadAnswers);
    k.bucket.ignores_range.store(false, Ordering::SeqCst);
    k.bucket.fault(&format!("o/{}", a.id), CloudError::Unavailable(CloudWhy::WrongKey));
    let f = failed(k.creator().create(&req, &none, &Cancel::new()));
    assert_eq!((f.why, f.refused), (OpenWhy::Refused, Some(CloudWhy::WrongKey)));
    assert_eq!(k.bucket.reads_of(&format!("o/{}", a.id)), 2, "a refusal is not tried again");
    *k.bucket.refusal.lock().unwrap() = Some((OpenWhy::Refused, Some(CloudWhy::NewerFormat)));
    let f = failed(k.creator().create(&req, &none, &Cancel::new()));
    assert_eq!((f.why, f.refused), (OpenWhy::Refused, Some(CloudWhy::NewerFormat)), "a newer repository in its own words");
    *k.bucket.refusal.lock().unwrap() = None;
    *k.bucket.gate.lock().unwrap() = Some(OpenWhy::NeedsMetered);
    assert_eq!(failed(k.creator().create(&req, &none, &Cancel::new())).why, OpenWhy::NeedsMetered);
    assert!(k.bucket.puts.lock().unwrap().is_empty());
}

#[test]
fn a_failure_that_clears_up_is_tried_again_and_one_that_does_not_is_the_networks() {
    let k = Kit::new([3; 32]);
    let (a, _) = k.put(1, 3000, false);
    let name = format!("o/{}", a.id);
    let req = request(vec![a.clone()], ShareExpiry::Fixed(Fixed::Day1), Tier::Presigned);
    k.bucket.fault(&name, CloudError::Transient(NetError::Unreachable));
    k.bucket.fault(&name, CloudError::Transient(NetError::HttpStatus { code: 503 }));
    k.creator().create(&req, &none, &Cancel::new()).unwrap();
    assert_eq!(k.bucket.reads_of(&name), 3);
    assert_eq!(k.clock.slept_ms.load(Ordering::SeqCst), 250 + 500, "back off 250 ms, then twice that");
    for _ in 0..3 {
        k.bucket.fault(&name, CloudError::Transient(NetError::Unreachable));
    }
    assert_eq!(failed(k.creator().create(&req, &none, &Cancel::new())).why, OpenWhy::Unreachable);
}

#[test]
fn headers_are_read_six_at_a_time_and_progress_counts_each_item_up_to_the_total() {
    let k = Kit::new([3; 32]);
    let items: Vec<CloudEntry> = (1..=20).map(|n| k.put(n, 500, false).0).collect();
    let seen = Mutex::new(Vec::new());
    let progress = |d: u32, t: u32| seen.lock().unwrap().push((d, t));
    k.creator().create(&request(items, ShareExpiry::Fixed(Fixed::Day1), Tier::Presigned), &progress, &Cancel::new()).unwrap();
    let most = k.bucket.most.load(Ordering::SeqCst);
    assert!((2..=6).contains(&most), "{most} at once");
    let mut seen = seen.into_inner().unwrap();
    seen.sort_unstable();
    assert_eq!(seen, (1..=20).map(|d| (d, 20)).collect::<Vec<_>>());
}

#[test]
fn a_stop_ends_the_creator_cleanly_at_every_step() {
    let k = Kit::new([3; 32]);
    let (a, _) = k.put(1, 3000, true);
    let req = request(vec![a.clone()], ShareExpiry::Fixed(Fixed::Days7), Tier::Service);
    let stop = Cancel::new();
    stop.cancel();
    assert_eq!(failed(k.creator().create(&req, &none, &stop)).why, OpenWhy::Closed, "before anything");
    assert_eq!(k.bucket.reads_of(&format!("o/{}", a.id)), 0);
    // During a header read: nothing more is asked or written.
    let stop = Cancel::new();
    let s2 = stop.clone();
    *k.bucket.on_read.lock().unwrap() = Some(Box::new(move || s2.cancel()));
    assert_eq!(failed(k.creator().create(&req, &none, &stop)).why, OpenWhy::Closed);
    *k.bucket.on_read.lock().unwrap() = None;
    assert!(k.bucket.puts.lock().unwrap().is_empty());
    // During the PUT: the stray manifest stays, no link and no registration.
    let stop = Cancel::new();
    let s3 = stop.clone();
    *k.bucket.on_put.lock().unwrap() = Some(Box::new(move || s3.cancel()));
    assert_eq!(failed(k.creator().create(&req, &none, &stop)).why, OpenWhy::Closed);
    assert_eq!(k.bucket.puts.lock().unwrap().len(), 1);
    assert!(k.registrar.made.lock().unwrap().is_empty());
    *k.bucket.on_put.lock().unwrap() = None;
    // A session closed under the keys is a stop too.
    k.bucket.closed.store(true, Ordering::SeqCst);
    assert_eq!(failed(k.creator().create(&req, &none, &Cancel::new())).why, OpenWhy::Closed);
}

#[test]
fn a_stop_while_a_header_read_hangs_ends_the_creator_at_once_and_asks_no_more() {
    let k = Kit::new([3; 32]);
    let items: Vec<CloudEntry> = (1..=12).map(|n| k.put(n, 500, false).0).collect();
    k.bucket.hangs.store(true, Ordering::SeqCst);
    let stop = Cancel::new();
    let s = stop.clone();
    let stopper = std::thread::spawn(move || {
        std::thread::sleep(std::time::Duration::from_millis(60));
        s.cancel();
    });
    let f = failed(k.creator().create(&request(items, ShareExpiry::Fixed(Fixed::Day1), Tier::Presigned), &none, &stop));
    stopper.join().unwrap();
    assert_eq!(f.why, OpenWhy::Closed);
    assert_eq!(k.bucket.asked.lock().unwrap().len(), 6, "the six reads that hung, and none after the stop");
    assert!(k.bucket.puts.lock().unwrap().is_empty());
}

#[test]
fn a_fallback_neither_waits_long_on_the_failed_service_nor_past_a_stop() {
    struct Hanging(Registrar, AtomicBool);
    impl ShareRegistrar for Hanging {
        fn host(&self) -> String {
            self.0.host()
        }
        fn register(&self, id: &ShareId, exp_ms: i64, keys: &[String]) -> Result<(), ServiceWhy> {
            self.0.register(id, exp_ms, keys)
        }
        fn cancel(&self, _: &ShareId) -> Result<(), ServiceWhy> {
            while !self.1.load(Ordering::SeqCst) {
                std::thread::sleep(std::time::Duration::from_millis(2));
            }
            Ok(())
        }
        fn cancel_all(&self) -> Result<(), ServiceWhy> {
            Ok(())
        }
    }
    let k = Kit::new([3; 32]);
    let (a, _) = k.put(1, 3000, false);
    let service = Arc::new(Hanging(Registrar::default(), AtomicBool::new(false)));
    *service.0.fail.lock().unwrap() = Some(ServiceWhy::Unreachable);
    let c = ShareCreator { registrar: Some(service.clone()), ..k.creator() };
    let Err(CreateError::Registration(fail)) = c.create(&request(vec![a.clone()], ShareExpiry::Fixed(Fixed::Days30), Tier::Service), &none, &Cancel::new()) else { panic!() };
    let before = k.clock.slept_ms.load(Ordering::SeqCst);
    c.fall_back(&fail, &request(vec![a.clone()], ShareExpiry::Fixed(Fixed::Day1), Tier::Presigned), &none, &Cancel::new()).unwrap();
    assert_eq!(k.clock.slept_ms.load(Ordering::SeqCst) - before, 2_000, "the cancel is given two seconds, no more");
    let stop = Cancel::new();
    stop.cancel();
    assert_eq!(failed(c.fall_back(&fail, &request(vec![a], ShareExpiry::Fixed(Fixed::Day1), Tier::Presigned), &none, &stop)).why, OpenWhy::Closed, "nor past a stop");
    service.1.store(true, Ordering::SeqCst);
}

#[test]
fn a_registration_that_fails_falls_back_to_a_new_tier_one_link_after_a_cancel_and_reads_no_header_again() {
    let k = Kit::new([3; 32]);
    let (a, _) = k.put(1, 3000, true);
    *k.registrar.fail.lock().unwrap() = Some(ServiceWhy::ServiceError);
    let c = k.creator();
    let fail = match c.create(&request(vec![a.clone()], ShareExpiry::Fixed(Fixed::Days30), Tier::Service), &none, &Cancel::new()) {
        Err(CreateError::Registration(f)) => f,
        other => panic!("{other:?}"),
    };
    assert_eq!(fail.cause, ServiceWhy::ServiceError);
    let reads = k.bucket.reads_of(&format!("o/{}", a.id));
    let back = c.fall_back(&fail, &request(vec![a.clone()], ShareExpiry::Fixed(Fixed::Days7), Tier::Presigned), &none, &Cancel::new()).unwrap();
    assert_eq!(back.link.tier(), Tier::Presigned);
    assert_ne!(back.link.id(), &fail.id, "a new id");
    assert_eq!(k.bucket.reads_of(&format!("o/{}", a.id)), reads, "the failed run's headers are used again");
    for _ in 0..200 {
        if !k.registrar.cancelled.lock().unwrap().is_empty() {
            break;
        }
        std::thread::sleep(std::time::Duration::from_millis(5));
    }
    assert_eq!(k.registrar.cancelled.lock().unwrap().clone(), vec![fail.id.clone()]);
    assert!(matches!(c.fall_back(&fail, &request(vec![a], ShareExpiry::Fixed(Fixed::Days7), Tier::Service), &none, &Cancel::new()), Err(CreateError::Refused(_))));
}

#[test]
fn what_the_sheet_cannot_ask_is_refused_before_any_request() {
    let k = Kit::new([3; 32]);
    let (a, _) = k.put(1, 3000, true);
    let one = || vec![a.clone()];
    let mut long = request(one(), ShareExpiry::Fixed(Fixed::Day1), Tier::Presigned);
    long.title = Some("x".repeat(201));
    let mut viewer = request(one(), ShareExpiry::Fixed(Fixed::Day1), Tier::Presigned);
    viewer.viewer = format!("{VIEWER}/");
    let many: Vec<CloudEntry> = (0..501).map(|n| entry(&format!("{n:064x}"), "a", "image/jpeg", 1, false)).collect();
    for (what, c, r) in [
        ("no items", k.creator(), request(vec![], ShareExpiry::Fixed(Fixed::Day1), Tier::Presigned)),
        ("501 items", k.creator(), request(many, ShareExpiry::Fixed(Fixed::Day1), Tier::Presigned)),
        ("no end in tier 1", k.creator(), request(one(), ShareExpiry::Fixed(Fixed::Never), Tier::Presigned)),
        ("no service", k.creator_with("phone/", false), request(one(), ShareExpiry::Fixed(Fixed::Day1), Tier::Service)),
        ("a viewer not in its checked form", k.creator(), viewer),
        ("a long title", k.creator(), long),
        ("a prefix without its slash", k.creator_with("phone", true), request(one(), ShareExpiry::Fixed(Fixed::Day1), Tier::Presigned)),
    ] {
        assert!(matches!(c.create(&r, &none, &Cancel::new()), Err(CreateError::Refused(_))), "{what}");
    }
    assert!(k.bucket.asked.lock().unwrap().is_empty(), "nothing was asked");
}

// ----------------------------------------------------------------------------------------------------------- the vectors

fn vectors() -> (Value, String) {
    let dir = concat!(env!("CARGO_MANIFEST_DIR"), "/../../vectors/share/").to_owned();
    (json::parse(&std::fs::read_to_string(format!("{dir}expected.json")).unwrap()).unwrap(), dir)
}

fn text<'a>(v: &'a Value, path: &[&str]) -> &'a str {
    match path.iter().fold(v, |v, k| v.get(k).unwrap()) {
        Value::Str(s) => s,
        other => panic!("{path:?} {other:?}"),
    }
}

fn whole(v: &Value, path: &[&str]) -> i64 {
    match path.iter().fold(v, |v, k| v.get(k).unwrap()) {
        Value::Int(n) => *n,
        other => panic!("{path:?} {other:?}"),
    }
}

#[test]
fn the_share_vectors_are_what_the_creator_makes_now() {
    let (x, dir) = vectors();
    let master: [u8; 32] = b64::decode(text(&x, &["master"])).unwrap().try_into().unwrap();
    let k = Kit::new(master);
    let id = text(&x, &["item", "id"]);
    for kind in ["o", "t"] {
        k.bucket.put_object(&format!("{kind}/{id}"), std::fs::read(format!("{dir}bucket/phone/{kind}/{id}")).unwrap());
    }
    let mut e = entry(id, text(&x, &["item", "name"]), text(&x, &["item", "mime"]), whole(&x, &["item", "size"]) as u64, true);
    e.taken_ms = whole(&x, &["item", "dt"]);
    k.clock.set(whole(&x, &["signing", "atMs"]));
    for n in ["tier1", "tier2"] {
        let share_id = gcb_core::from_hex(text(&x, &[n, "shareId"])).unwrap();
        let s = b64::decode(text(&x, &[n, "s"])).unwrap();
        k.rng.given.lock().unwrap().extend([share_id, s]);
    }
    let c = k.creator();
    for (n, tier, exp) in [("tier1", Tier::Presigned, Fixed::Days7), ("tier2", Tier::Service, Fixed::Days30)] {
        let mut r = request(vec![e.clone()], ShareExpiry::Fixed(exp), tier);
        r.viewer = text(&x, &["viewer"]).to_owned();
        let made = c.create(&r, &none, &Cancel::new()).unwrap();
        assert_eq!(made.link.text().as_str(), text(&x, &[n, "link"]), "{n} link");
        assert_eq!(made.end_ms, whole(&x, &[n, "endMs"]), "{n} end");
        let sealed = k.bucket.objects.lock().unwrap().get(&made.link.id().object_name()).cloned().unwrap();
        let plain = gcb_core::share::open_manifest(made.link.s(), made.link.id().hex(), &sealed).unwrap();
        assert_eq!(b64::encode(&plain), text(&x, &[n, "manifest"]), "{n} manifest, byte for byte");
        let link_file = std::fs::read_to_string(format!("{dir}link-{n}.txt")).unwrap();
        assert_eq!(link_file.trim(), made.link.text().as_str());
    }
    let (_, exp, keys) = k.registrar.made.lock().unwrap()[0].clone();
    assert_eq!(exp, whole(&x, &["tier2", "registered", "exp"]));
    let Some(Value::Arr(want)) = x.get("tier2").and_then(|t| t.get("registered")).and_then(|r| r.get("keys")) else { panic!() };
    assert_eq!(keys, want.iter().map(|v| if let Value::Str(s) = v { s.clone() } else { panic!() }).collect::<Vec<_>>());
}
