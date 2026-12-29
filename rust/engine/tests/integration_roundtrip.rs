//! The engine end to end through its facade over a `MemBucket`: setup, a backup, the library visit, a restore and a share
//! link, each stream's half meeting the next at the seam the app uses. Once over a new folder, once over the bucket
//! Kotlin's tests wrote (`vectors/repo`), which a Rust backup then adds to.

mod common;

use gcb_core::share::Tier;
use gcb_engine::backup::engine::{NoControl, NoNotes};
use gcb_engine::bucket::gateway::AccessKeys;
use gcb_engine::cancel::Cancel;
use gcb_engine::destination::Destination;
use gcb_engine::error::{BackupEnd, RestoreStatus};
use gcb_engine::library::rows::LibraryRows;
use gcb_engine::library::visit::{LibraryHost, LibraryVisit};
use gcb_engine::ports::{BackupSource, Link, LinkSource};
use gcb_engine::repository::{BackupOptions, BackupParts, Repository};
use gcb_engine::restore::engine::CHUNK;
use gcb_engine::restore::job::RestoreRun;
use gcb_engine::setup::bucket_setup::{BucketSetup, Held, Opened, SetupAttempt};
use gcb_engine::setup::cloud_setup::{Created, Probe};
use gcb_engine::setup::code::{CloudCode, Parsed};
use gcb_engine::setup::secrets::CloudSecrets;
use gcb_engine::share::creator::ShareRequest;
use gcb_engine::share::expiry::{Fixed, ShareExpiry};
use gcb_engine::testkit::s3::{MemoryLedger, MemoryPhone, Thumbs};
use gcb_engine::testkit::s5::{FakePhone, MemLedger, StopSwitch};
use gcb_engine::testkit::{MemBucket, Rig};
use std::sync::{Arc, Mutex};

/// A backup and a restore share the process's one backup flag: the tests of this file go one at a time.
static ONE_AT_A_TIME: Mutex<()> = Mutex::new(());

struct Wifi;

impl LinkSource for Wifi {
    fn link(&self) -> Link {
        Link::Unmetered
    }
}

/// One device over one bucket: the phone a backup reads, a new phone a restore writes to.
struct Device {
    rig: Rig,
    repo: Arc<Repository>,
    camera: Arc<MemoryPhone>,
    ledger: Arc<MemoryLedger>,
    new_phone: Arc<FakePhone>,
}

impl Device {
    fn over(bucket: &MemBucket) -> Device {
        let rig = Rig::new(bucket);
        let repo = Repository::new(rig.host.clone(), rig.spot.clone());
        Device { rig, repo, camera: Arc::new(MemoryPhone::new()), ledger: Arc::new(MemoryLedger::new()), new_phone: Arc::new(FakePhone::new()) }
    }

    fn place(&self) -> Destination {
        self.rig.spot.0.lock().unwrap().clone().unwrap()
    }

    fn attempt(&self) -> Arc<SetupAttempt> {
        let access = AccessKeys { key_id: format!("{}-{}", "KEYID", 42), sk: "k".repeat(16).into() };
        BucketSetup::new(self.rig.host.clone()).attempt(self.place(), access).expect("an attempt")
    }

    fn master(&self) -> [u8; 32] {
        *CloudSecrets::new(self.rig.keep.clone(), self.rig.wrap.clone()).load().expect("saved").master
    }

    fn id_of(&self, s: &BackupSource) -> String {
        let keys = gcb_core::keys::CloudKeys::new(&self.master());
        gcb_core::to_hex(&keys.id(&s.key, s.size_bytes, s.modified_ms).unwrap())
    }

    fn back_up(&self, sources: &[BackupSource]) -> gcb_engine::backup::engine::BackupResult {
        let parts = BackupParts {
            thumbnails: Arc::new(Thumbs(Some(vec![7, 7, 7]))),
            ledger: self.ledger.clone(),
            reader: self.camera.clone(),
            sources: sources.to_vec(),
            private_folders: Vec::new(),
            link: Arc::new(Wifi),
            control: Arc::new(NoControl),
            notes: Arc::new(NoNotes),
        };
        self.repo.back_up(parts, BackupOptions::default(), Cancel::new())
    }

    fn host(&self) -> LibraryHost {
        LibraryHost { link: Arc::new(Wifi), phone: self.new_phone.clone(), ledger: Arc::new(MemLedger::default()), saved_cap: 0 }
    }

    /// A library visit with its screen on, its list read.
    fn visit(&self) -> (Arc<LibraryVisit>, LibraryRows) {
        let visit = self.repo.library(self.host());
        visit.screen_started();
        visit.refresh(false);
        visit.settle();
        let rows = visit.rows();
        (visit, rows)
    }

    /// Restores `items` (id, size) through the worker's job onto the new phone; the count restored.
    fn restore(&self, items: &[(String, u64)]) -> u32 {
        let job = self.repo.restore(self.host());
        let (session, reader) = job.open().expect("a session");
        job.begin_in(&session, items, false).unwrap().expect("begun");
        reader.close();
        let RestoreRun::Ended(end) = job.run(Arc::new(StopSwitch::default()), None) else { panic!("the run did not end") };
        assert_eq!(end.status, RestoreStatus::Done, "{:?}", end.failed);
        end.restored
    }

    fn restored(&self, bytes: &[u8]) -> usize {
        self.new_phone.with(|p| p.copies_of(bytes).len())
    }
}

fn ids(rows: &LibraryRows) -> Vec<String> {
    (0..rows.size()).map(|i| rows.id(i)).collect()
}

fn none(_: u32, _: u32) {}

#[test]
fn a_new_folder_set_up_here_backs_up_lists_restores_and_shares() {
    let _one = ONE_AT_A_TIME.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    let d = Device::over(&MemBucket::new("s3.example.test", "photos-test"));
    // Setup: an empty folder, new keys, the repository made, the keys kept.
    let a = d.attempt();
    assert_eq!(a.probe(), Probe::New);
    let keys = a.new_keys().unwrap();
    assert!(matches!(a.create(&keys, &|| true), Created::Done));
    a.keep(&keys).unwrap();
    assert!(d.repo.cannot_start().is_none(), "set up: a backup may start");
    // A backup of a file of three chunks and a small one.
    let big = d.camera.add(1, (2 * CHUNK + 9) as usize);
    let small = d.camera.add(2, 3000);
    let r = d.back_up(&[big.clone(), small.clone()]);
    assert_eq!((r.end, r.copied, r.failed), (BackupEnd::Complete, 2, 0));
    let (big_id, small_id) = (d.id_of(&big), d.id_of(&small));
    // The library lists both, with the backup's names and sizes.
    let (visit, rows) = d.visit();
    let mut listed = ids(&rows);
    listed.sort();
    let mut want = vec![big_id.clone(), small_id.clone()];
    want.sort();
    assert_eq!(listed, want, "the visit lists what the backup wrote");
    let e = visit.details(&big_id).expect("its entry");
    assert_eq!((e.name.as_str(), e.folder.as_str(), e.size), ("IMG_1.jpg", "DCIM/Camera/", big.size_bytes));
    // The big file restored onto a new phone, byte for byte.
    assert_eq!(d.restore(&[(big_id.clone(), big.size_bytes)]), 1);
    assert_eq!(d.restored(&d.camera.content(1)), 1, "the three chunks read back whole");
    assert_eq!(d.restored(&d.camera.content(2)), 0, "only what was asked for");
    // A share link of the small one: its manifest in the bucket opens with the link's key, and the device lists it.
    let item = visit.details(&small_id).unwrap();
    let request = ShareRequest { items: vec![item], expiry: ShareExpiry::Fixed(Fixed::Days7), tier: Tier::Presigned, viewer: "https://viewer.invalid".to_owned(), title: None, allow_metered: false };
    let m = visit.make(&request, None, None, &none, &Cancel::new()).expect("a link");
    assert!(m.listed);
    assert!(m.made.link.text().starts_with("https://viewer.invalid"));
    let sealed = d.rig.bucket.get(&format!("{}{}", d.place().prefix, m.made.link.id().object_name())).expect("the manifest");
    assert!(gcb_core::share::open_manifest(m.made.link.s(), m.made.link.id().hex(), &sealed).is_ok());
    visit.end();
}

#[test]
fn the_bucket_kotlin_wrote_is_joined_read_added_to_and_read_again() {
    let _one = ONE_AT_A_TIME.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    let (bucket, expected) = common::s4::kotlin_repo();
    let d = Device::over(&bucket);
    let kotlin: Vec<String> = common::s4::list(&expected, "entries").iter().map(|e| common::s4::text(e, "id")).collect();
    // Setup: the folder holds a backup; its code opens the key object and the keys are kept.
    let a = d.attempt();
    assert!(matches!(a.probe(), Probe::Existing { .. }));
    let Parsed::Ok(code) = CloudCode::parse(&common::s4::text(&expected, "code")) else { panic!("the vectors' code") };
    let Opened::Ok(keys) = a.open(&code) else { panic!("the right code opens the key object") };
    assert_eq!(a.held_before(&keys), Held::None);
    a.keep(&keys).unwrap();
    assert_eq!(d.master(), common::s4::kotlin_master(&bucket, &expected));
    // The visit lists Kotlin's rows in Kotlin's order.
    let (visit, rows) = d.visit();
    assert_eq!(ids(&rows), kotlin);
    visit.end();
    // A Rust backup adds one file next to Kotlin's.
    let added = d.camera.add(7, (CHUNK + 5) as usize);
    let r = d.back_up(std::slice::from_ref(&added));
    assert_eq!((r.end, r.copied, r.failed), (BackupEnd::Complete, 1, 0));
    let added_id = d.id_of(&added);
    // The run's state is pinned to Kotlin's stamp of this key and place, the one a restore's session reads under.
    let stamp = gcb_core::keys::CloudKeys::new(&d.master()).stamp(&d.place().target_id());
    let state = gcb_core::json::parse_bytes(&d.rig.keep.get(gcb_engine::backup::state::FILE).expect("the run's state")).unwrap();
    assert_eq!(common::s4::text(&state, "stamp"), stamp);
    let (session, reader) = d.repo.restore(d.host()).open().expect("a session");
    reader.close();
    assert_eq!(session.stamp, stamp);
    // Read again: Kotlin's rows and the new one.
    let (visit, rows) = d.visit();
    let now = ids(&rows);
    assert_eq!(now.len(), kotlin.len() + 1);
    assert!(now.contains(&added_id), "the Rust-written row");
    assert!(kotlin.iter().all(|k| now.contains(k)), "every Kotlin row is still there");
    assert_eq!(visit.details(&added_id).map(|e| e.name), Some("IMG_7.jpg".to_owned()));
    visit.end();
    // Both kinds of original restore: the one Kotlin sealed and the one Rust sealed.
    let original = expected.get("original").unwrap();
    let kotlin_id = common::s4::text(original, "id");
    let kotlin_size = common::s4::int(original, "size") as u64;
    assert_eq!(d.restore(&[(kotlin_id, kotlin_size), (added_id, added.size_bytes)]), 2);
    assert_eq!(d.restored(&d.camera.content(7)), 1);
    let sha = common::s4::text(original, "sha256");
    assert!(d.new_phone.with(|p| p.items.values().any(|i| gcb_core::hash::sha256_hex(&i.bytes) == sha)), "the bytes Kotlin sealed");
}
