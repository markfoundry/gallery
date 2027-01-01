//! Kotlin RepositoryStampTest, RepoFilesTest, RepositoryForgetTest and the reasons of RepositoryTest: the stamp a phone's
//! records already carry, the names a phone already holds, why nothing can start, and what Stop using takes.

mod common;

use gcb_engine::bucket::gateway::AccessKeys;
use gcb_engine::destination::Destination;
use gcb_engine::error::CloudWhy;
use gcb_engine::entry::Fingerprint;
use gcb_engine::ports::{BackupSource, PhoneRow, PhoneSide, Places, PortError, SecretWrap, Store, View};
use gcb_engine::repository::{Repository, files, prefix_clashes};
use gcb_engine::restore::queue::{RestoreQueueFile, Step};
use gcb_engine::setup::code::CloudCode;
use gcb_engine::setup::secrets::CloudSecrets;
use gcb_engine::testkit::{MemBucket, Rig, Spot};
use std::sync::Arc;
use std::sync::atomic::Ordering;

fn place() -> Destination {
    Destination { host: "s3.example.com".to_owned(), bucket: "b".to_owned(), prefix: "phone/".to_owned(), region: "us-west-004".to_owned() }
}

fn kit() -> (Rig, Arc<Repository>) {
    let rig = Rig::new(&MemBucket::new("s3.example.com", "b"));
    *rig.spot.0.lock().unwrap() = Some(place());
    let repo = Repository::new(rig.host.clone(), rig.spot.clone());
    (rig, repo)
}

fn save(rig: &Rig, master: [u8; 32], target_id: &str) {
    let access = AccessKeys { key_id: "id".to_owned(), sk: String::from("k").into() };
    CloudSecrets::new(rig.keep.clone(), rig.wrap.clone()).save(&access, &CloudCode::of_secret(&[5; 16]), &master, target_id).unwrap();
}

fn bytes_1_to_32() -> [u8; 32] {
    std::array::from_fn(|i| (i + 1) as u8)
}

/// `CloudKeys(bytes 1..32).stamp("cloud:s3.example.com/b/phone/")` on Kotlin `split/integ` df2affff.
const MADE_BY_THE_TRUNK: &str = "c0852f9448fcce06da8cd441430aff01";

#[test]
fn the_stamp_of_a_fixed_key_and_place_is_the_string_the_kotlin_trunk_made() {
    let (rig, repo) = kit();
    save(&rig, bytes_1_to_32(), "cloud:s3.example.com/b/phone/");
    assert_eq!(repo.stamp().as_deref(), Some(MADE_BY_THE_TRUNK));
}

#[test]
fn no_stamp_when_nothing_could_start() {
    let (rig, repo) = kit();
    assert_eq!(repo.stamp(), None, "no secrets");
    save(&rig, bytes_1_to_32(), "cloud:s3.example.com/b/");
    assert_eq!(repo.stamp(), None, "kept for another place");
    save(&rig, [0; 32], "cloud:s3.example.com/b/phone/");
    assert_eq!(repo.stamp(), None, "a master key of zeros");
    save(&rig, bytes_1_to_32(), "cloud:s3.example.com/b/phone/");
    rig.consent.0.store(false, Ordering::SeqCst);
    assert_eq!(repo.stamp(), None, "no consent");
}

#[test]
fn every_local_name_is_the_string_a_phone_already_holds() {
    let names = [
        (files::SECRETS, "cloud-secrets.bin"),
        (files::JOURNAL, "cloud-index.journal"),
        (files::STATE, "cloud-state.json"),
        (files::LIBRARY, "cloud-library"),
        (files::RESTORE_QUEUE, "cloud-restore.json"),
        (files::SHARES, "cloud-shares.json"),
        (files::SHARE_SITE, "share-site.bin"),
        (files::THUMBS, "cloud-thumbs"),
        (files::OPEN, "cloud-open"),
        (files::MEDIA, "cloud-media"),
        (files::DEVICE_KEY, "photos_cloud_device"),
    ];
    for (actual, expected) in names {
        assert_eq!(actual, expected);
    }
    let mut seen: Vec<&str> = names.iter().map(|n| n.0).collect();
    seen.sort();
    seen.dedup();
    assert_eq!(seen.len(), names.len(), "no two share a name");
    // The streams that write these files name them the same, or Stop using leaves a stale one behind.
    let written_by_streams = [
        (gcb_engine::setup::secrets::FILE, files::SECRETS),
        (gcb_engine::backup::journal::FILE, files::JOURNAL),
        (gcb_engine::backup::state::FILE, files::STATE),
        (gcb_engine::library::segments::ROOT, files::LIBRARY),
        (gcb_engine::restore::queue::FILE_NAME, files::RESTORE_QUEUE),
        (gcb_engine::share::list::FILE, files::SHARES),
        (gcb_engine::share::site::FILE, files::SHARE_SITE),
        (gcb_engine::library::thumbs::DIR, files::THUMBS),
        (gcb_engine::library::originals::OPEN_DIR, files::OPEN),
    ];
    for (theirs, ours) in written_by_streams {
        assert_eq!(theirs, ours);
    }
}

#[test]
fn the_target_id_is_the_ledgers_string_and_the_region_is_not_in_it() {
    assert_eq!(place().target_id(), "cloud:s3.example.com/b/phone/");
    let root = Destination { prefix: String::new(), region: "auto".to_owned(), ..place() };
    assert_eq!(root.target_id(), "cloud:s3.example.com/b/");
    assert_eq!(Destination { region: "one".to_owned(), ..place() }.target_id(), Destination { region: "two".to_owned(), ..place() }.target_id());
}

#[test]
fn why_nothing_can_start_is_said_in_order_without_a_request() {
    let (rig, repo) = kit();
    assert_eq!(repo.cannot_start(), Some(CloudWhy::NoSecrets));
    save(&rig, bytes_1_to_32(), &place().target_id());
    assert_eq!(repo.cannot_start(), None);
    // Kept for another place, or a key of zeros: no secrets.
    save(&rig, bytes_1_to_32(), "cloud:s3.example.com/b/");
    assert_eq!(repo.cannot_start(), Some(CloudWhy::NoSecrets));
    save(&rig, [0; 32], &place().target_id());
    assert_eq!(repo.cannot_start(), Some(CloudWhy::NoSecrets));
    save(&rig, bytes_1_to_32(), &place().target_id());
    // A device key that is gone: no secrets, never a bucket error.
    rig.wrap.lost.store(true, Ordering::SeqCst);
    assert_eq!(repo.cannot_start(), Some(CloudWhy::NoSecrets));
    rig.wrap.lost.store(false, Ordering::SeqCst);
    // A folder with one of the backup's own names, at any depth, comes before the secrets.
    *rig.spot.0.lock().unwrap() = Some(Destination { prefix: "phone/o/".to_owned(), ..place() });
    assert_eq!(repo.cannot_start(), Some(CloudWhy::BadFolder));
    // No consent comes before the folder; no destination before everything.
    rig.consent.0.store(false, Ordering::SeqCst);
    assert_eq!(repo.cannot_start(), Some(CloudWhy::NotAllowed));
    *rig.spot.0.lock().unwrap() = None;
    assert_eq!(repo.cannot_start(), Some(CloudWhy::WrongEndpoint));
    assert!(rig.bucket.requests().is_empty(), "no request is made");
}

#[test]
fn a_folder_clashes_when_any_part_is_one_of_the_repositorys_names() {
    for bad in ["o/", "phone/o/", "a/k/b/", "repo.json/", "x/", "s/", "t/"] {
        assert!(prefix_clashes(bad), "{bad}");
    }
    for ok in ["", "phone/", "photos/2024/", "oo/", "kk/repo/"] {
        assert!(!prefix_clashes(ok), "{ok}");
    }
}

/// A phone port that records which rows were deleted and, at each, whether the queue, the saved list and the journal
/// were still there.
#[derive(Default)]
struct Phone {
    deleted: std::sync::Mutex<Vec<String>>,
    keep: Option<Arc<gcb_engine::testkit::MemStore>>,
    seen: std::sync::Mutex<Vec<[bool; 3]>>,
}

impl PhoneSide for Phone {
    fn sees_everything(&self) -> bool {
        true
    }
    fn reads_originals(&self) -> bool {
        true
    }
    fn library(&self) -> Result<Vec<BackupSource>, PortError> {
        Ok(Vec::new())
    }
    fn same_size(&self, _size_bytes: u64) -> Result<Vec<PhoneRow>, PortError> {
        Ok(Vec::new())
    }
    fn row(&self, _row: PhoneRow) -> Result<Option<PhoneRow>, PortError> {
        Ok(None)
    }
    fn hash(&self, _row: PhoneRow, _view: View) -> Result<Fingerprint, PortError> {
        Err(PortError::Gone)
    }
    fn delete(&self, uri: String) -> Result<(), PortError> {
        self.deleted.lock().unwrap().push(uri);
        if let Some(k) = &self.keep {
            let has = |name: &str| k.names().iter().any(|n| n == name || n.starts_with(&format!("{name}/")));
            self.seen.lock().unwrap().push([has(files::RESTORE_QUEUE), has(files::LIBRARY), has(files::JOURNAL)]);
        }
        Ok(())
    }
}

const KEEP_NAMES: [&str; 9] = [
    "cloud-library/seg-1",
    "cloud-restore.json",
    "cloud-shares.json",
    "cloud-shares.json.tmp",
    "share-site.bin",
    "share-site.bin.tmp",
    "cloud-index.journal",
    "cloud-state.json",
    "cloud-state.json.tmp",
];

#[test]
fn forget_local_takes_what_the_device_keeps_for_the_destination_and_leaves_the_keys_and_the_hosts_own() {
    let (rig, repo) = kit();
    save(&rig, bytes_1_to_32(), &place().target_id());
    for n in KEEP_NAMES.iter().filter(|n| **n != files::RESTORE_QUEUE) {
        rig.keep.replace((*n).to_owned(), vec![7; 3]).unwrap();
    }
    // A queue whose items name the hidden rows a restore made and has not published yet.
    let q = RestoreQueueFile::new(rig.keep.clone(), Some("s".repeat(32)));
    let ids = [(format!("{:064x}", 1), 10u64), (format!("{:064x}", 2), 10u64)];
    let mut data = q.begin(&ids, false).unwrap().unwrap();
    for (i, item) in data.items.iter_mut().enumerate() {
        item.step = Step::Writing;
        item.uri = Some(format!("content://media/{}", i + 1));
    }
    q.save(&data).unwrap();
    // The steps of a going restore, beside its queue and removed with it.
    rig.keep.replace("cloud-restore.json.log".to_owned(), vec![7; 3]).unwrap();
    let phone = Arc::new(Phone { keep: Some(rig.keep.clone()), ..Phone::default() });
    let cache_names = [format!("cloud-thumbs/s/{}", "a".repeat(64)), format!("cloud-open/{}/0", "b".repeat(32)), "cloud-media/s/x".to_owned()];
    for n in &cache_names {
        rig.cache.replace(n.clone(), vec![7; 3]).unwrap();
    }
    rig.keep.replace("vault/keys.json".to_owned(), vec![1]).unwrap();
    rig.cache.replace("share/x.jpg".to_owned(), vec![1]).unwrap();
    repo.forget_local(phone.clone());
    assert_eq!(*phone.deleted.lock().unwrap(), vec!["content://media/1", "content://media/2"], "the queue's hidden rows go first");
    assert_eq!(*phone.seen.lock().unwrap(), vec![[true, false, true]; 2], "each with the queue still there, after the saved list, before the journal");
    let left_keep: Vec<&str> = KEEP_NAMES.iter().copied().filter(|n| rig.keep.get(n).is_some()).collect();
    assert!(left_keep.is_empty(), "{left_keep:?}");
    assert!(rig.keep.get("cloud-restore.json.log").is_none(), "the queue's log goes with it");
    assert!(cache_names.iter().all(|n| rig.cache.get(n).is_none()));
    assert!(rig.keep.get(files::SECRETS).is_some(), "the keys stay");
    assert!(rig.keep.get("vault/keys.json").is_some() && rig.cache.get("share/x.jpg").is_some(), "and the host's own files");
    assert!(rig.log.all().is_empty(), "{:?}", rig.log.all());
}

#[test]
fn the_saved_copies_of_a_gone_id_go_for_the_destination_in_use_and_nothing_goes_without_one() {
    let (rig, repo) = kit();
    let (gone, stays) = ("1".repeat(64), "2".repeat(64));
    let ids: std::collections::HashSet<String> = [gone.clone()].into();
    let put = |stamp: &str| {
        for id in [&gone, &stays] {
            rig.cache.replace(format!("cloud-thumbs/{stamp}/{id}"), vec![7; 3]).unwrap();
        }
    };
    // With no saved keys there is no destination in use: no file is touched.
    put("s");
    repo.forget_gone(&ids);
    assert_eq!(rig.cache.names().len(), 2);
    save(&rig, bytes_1_to_32(), &place().target_id());
    let stamp = repo.stamp().expect("a stamp");
    put(&stamp);
    repo.forget_gone(&ids);
    assert!(rig.cache.get(&format!("cloud-thumbs/{stamp}/{gone}")).is_none());
    assert!(rig.cache.get(&format!("cloud-thumbs/{stamp}/{stays}")).is_some());
    assert_eq!(rig.cache.names().len(), 3, "another key's or place's copies are not this call's");
}

#[test]
fn forget_keys_takes_the_secrets_only_and_the_device_key_stays() {
    let (rig, repo) = kit();
    save(&rig, bytes_1_to_32(), &place().target_id());
    rig.keep.replace("cloud-secrets.bin.tmp".to_owned(), vec![1]).unwrap();
    for n in KEEP_NAMES {
        rig.keep.replace(n.to_owned(), vec![7; 3]).unwrap();
    }
    assert_eq!(repo.cannot_start(), None);
    repo.forget_keys();
    assert!(rig.keep.get(files::SECRETS).is_none() && rig.keep.get("cloud-secrets.bin.tmp").is_none());
    assert!(KEEP_NAMES.iter().all(|n| rig.keep.get(n).is_some()), "nothing else goes");
    assert_eq!(repo.cannot_start(), Some(CloudWhy::NoSecrets));
    assert_eq!(rig.wrap.open(rig.wrap.seal(vec![1, 2], b"test".to_vec()).unwrap(), b"test".to_vec()).unwrap(), vec![1, 2], "the device key still seals and opens");
}

#[test]
fn the_destination_is_read_at_each_call() {
    let (rig, repo) = kit();
    save(&rig, bytes_1_to_32(), &place().target_id());
    assert_eq!(repo.stamp().as_deref(), Some(MADE_BY_THE_TRUNK));
    let spot: Arc<Spot> = rig.spot.clone();
    *spot.0.lock().unwrap() = Some(Destination { prefix: "other/".to_owned(), ..place() });
    assert_eq!(spot.destination().unwrap().prefix, "other/");
    assert_eq!(repo.stamp(), None, "the secrets are for the place before");
}
