//! The engine end to end through its facade over a `MemBucket`: setup, a backup, the library visit, a restore and a share
//! link, each stream's half meeting the next at the seam the app uses. Once over a new folder, once over the bucket
//! Kotlin's tests wrote (`vectors/repo`), which a Rust backup then adds to.

mod common;

use gcb_core::share::Tier;
use gcb_engine::backup::engine::{BackupResult, Control, NoControl, NoNotes, Progress};
use gcb_engine::bucket::gateway::AccessKeys;
use gcb_engine::cancel::Cancel;
use gcb_engine::destination::Destination;
use gcb_engine::error::{BackupEnd, RestoreStatus};
use gcb_engine::library::rows::LibraryRows;
use gcb_engine::library::visit::{LibraryHost, LibraryVisit};
use gcb_engine::ports::{BackupSource, Ledger, Link, LinkSource, Method};
use gcb_engine::repository::{BackupOptions, BackupParts, Repository, RunGuard};
use gcb_engine::restore::engine::{RestoreWatch, CHUNK};
use gcb_engine::restore::job::{RestoreJob, RestoreRun, RestoreState};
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

    fn back_up(&self, sources: &[BackupSource]) -> BackupResult {
        (self.backer(sources.to_vec()))(Arc::new(NoControl)).expect("no other run is going")
    }

    /// The worker's run of `sources`, with the worker's control, callable from another run's callback.
    fn backer(&self, sources: Vec<BackupSource>) -> impl Fn(Arc<dyn Control>) -> Option<BackupResult> + Send + Sync + 'static {
        let (repo, camera, ledger) = (self.repo.clone(), self.camera.clone(), self.ledger.clone());
        move |control| {
            let parts = BackupParts {
                thumbnails: Arc::new(Thumbs(Some(vec![7, 7, 7]))),
                ledger: ledger.clone(),
                reader: camera.clone(),
                sources: sources.clone(),
                private_folders: Vec::new(),
                link: Arc::new(Wifi),
                control,
                notes: Arc::new(NoNotes),
            };
            repo.back_up(parts, BackupOptions::default(), Cancel::new()).expect("the ledger took every write")
        }
    }

    /// Setup over an empty folder with new keys.
    fn set_up(&self) {
        let a = self.attempt();
        assert_eq!(a.probe(), Probe::New);
        let keys = a.new_keys().unwrap();
        assert!(matches!(a.create(&keys, &|| true), Created::Done));
        a.keep(&keys).unwrap();
    }

    fn host(&self) -> LibraryHost {
        LibraryHost { link: Arc::new(Wifi), phone: self.new_phone.clone(), ledger: Arc::new(MemLedger::default()), saved_cap: 0, private_folder: gcb_engine::library::rows::Marks::None }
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
    d.set_up();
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
    // The library's own rows of Kotlin's bucket: a copy with other bytes is a row (`app_rows`).
    let kotlin: Vec<String> = common::s4::app_rows(&expected).iter().map(|(e, _)| common::s4::text(e, "id")).collect();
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

/// The library's note reaches the run through the facade alone: the visit's look writes it into the saved list of
/// `Host.keep`, and the target `Repository::back_up` opens reads it there (Kotlin `Repository.target`'s `unlistedAt`).
#[test]
fn a_segment_lost_from_the_bucket_is_written_back_by_the_next_run_once_the_library_has_seen_it() {
    let _one = ONE_AT_A_TIME.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    let d = Device::over(&MemBucket::new("s3.example.test", "photos-drill"));
    d.set_up();
    let sources = vec![d.camera.add(1, 3000), d.camera.add(2, 4000)];
    assert_eq!(d.back_up(&sources).copied, 2);
    let prefix = d.place().prefix;
    let segments = |d: &Device| d.rig.bucket.keys().into_iter().filter(|k| k.starts_with(&format!("{prefix}x/"))).collect::<Vec<_>>();
    for k in segments(&d) {
        d.rig.bucket.remove(&k);
    }
    // Inside the week, with no note: the run makes no check and the list stays empty.
    d.rig.clock.advance(60_000);
    assert_eq!(d.back_up(&sources).copied, 0);
    assert!(segments(&d).is_empty(), "no check was due");
    // The library sees the two files from their own records, and says the list is complete with them.
    let (visit, rows) = d.visit();
    assert_eq!(ids(&rows).len(), 2, "shown from the objects' own records");
    let gcb_engine::library::rows::LibraryState::Ready { health, .. } = visit.state() else { panic!("not ready") };
    assert_eq!((health.unlisted, health.complete()), (2, true));
    visit.end();
    // The next run, still inside the week: its check is due now, and the entries are written back.
    d.rig.clock.advance(60_000);
    let r = d.back_up(&sources);
    assert_eq!((r.copied, r.damaged), (0, 0));
    assert_eq!(segments(&d).len(), 1, "the entries are in the list again");
}

/// A worker's control that runs the restore queue once, from inside the backup run's progress.
struct RestoreInside {
    job: Arc<RestoreJob>,
    seen: Mutex<Option<RestoreRun>>,
}

impl Control for RestoreInside {
    fn progress(&self, _: Progress) {
        let mut seen = self.seen.lock().unwrap();
        if seen.is_none() {
            *seen = Some(self.job.run(Arc::new(StopSwitch::default()), None));
        }
    }
}

/// A restore's watch that asks for a backup run once, from inside the restore run.
struct BackupInside {
    back_up: Box<dyn Fn() -> Option<BackupResult> + Send + Sync>,
    seen: Mutex<Option<Option<BackupResult>>>,
}

impl RestoreWatch for BackupInside {
    fn state(&self, _: RestoreState) {
        let mut seen = self.seen.lock().unwrap();
        if seen.is_none() {
            *seen = Some((self.back_up)());
        }
    }
}

#[test]
fn one_run_at_a_time_a_restore_waits_for_a_backup_and_a_backup_for_a_restore() {
    let _one = ONE_AT_A_TIME.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    let d = Device::over(&MemBucket::new("s3.example.test", "photos-test"));
    d.set_up();
    let a = d.camera.add(1, 4000);
    assert_eq!(d.back_up(std::slice::from_ref(&a)).copied, 1);
    let job = d.repo.restore(d.host());
    let (session, reader) = job.open().expect("a session");
    job.begin_in(&session, &[(d.id_of(&a), a.size_bytes)], false).unwrap().expect("begun");
    reader.close();
    // A restore run asked for while a backup runs reads nothing and waits for Continue (Kotlin RestoreEngine over
    // BackupRunning.global).
    let b = d.camera.add(2, 3000);
    let inside = Arc::new(RestoreInside { job: job.clone(), seen: Mutex::new(None) });
    let r = (d.backer(vec![a.clone(), b]))(inside.clone()).expect("no other run is going");
    assert_eq!((r.end, r.copied), (BackupEnd::Complete, 1));
    match inside.seen.lock().unwrap().take() {
        Some(RestoreRun::Ended(s)) => assert_eq!(s.status, RestoreStatus::PausedBackup, "a restore cannot start while a backup runs"),
        other => panic!("the backup's progress ran no restore: {other:?}"),
    }
    assert_eq!(d.restored(&d.camera.content(1)), 0);
    // Continued once the backup has left, the restore goes; a backup asked for while it runs has nothing to do (Kotlin
    // BackupWorker.doWork): nothing sent, no ending written.
    job.continue_now().unwrap();
    let c = d.camera.add(3, 2000);
    let (puts, finish) = (d.rig.bucket.count(Method::Put, "o/"), d.ledger.last_finish(d.place().target_id()));
    let backer = d.backer(vec![c.clone()]);
    let watch = Arc::new(BackupInside { back_up: Box::new(move || backer(Arc::new(NoControl))), seen: Mutex::new(None) });
    let RestoreRun::Ended(end) = job.run(Arc::new(StopSwitch::default()), Some(watch.clone())) else { panic!("the run did not end") };
    assert_eq!(end.status, RestoreStatus::Done);
    let busy = watch.seen.lock().unwrap().take().expect("the restore's watch asked for a backup");
    assert_eq!(busy, None, "a backup cannot start while a restore runs: no outcome at all, not the Vault's Held");
    assert_eq!(d.rig.bucket.count(Method::Put, "o/"), puts, "nothing sent");
    assert_eq!(d.ledger.last_finish(d.place().target_id()), finish, "no ending written");
    assert_eq!(d.restored(&d.camera.content(1)), 1);
    // With neither inside, the next backup runs.
    assert_eq!(d.back_up(&[c]).copied, 1);
}

#[test]
fn the_host_asks_the_engine_whether_a_run_is_going() {
    let _one = ONE_AT_A_TIME.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    let d = Device::over(&MemBucket::new("s3.example.test", "photos-test"));
    assert!(d.repo.run_idle(0), "nothing runs");
    let flag = gcb_engine::restore::engine::process_running();
    flag.enter();
    assert!(!d.repo.run_idle(20), "a run is inside: Free up space waits for it");
    flag.exit();
    assert!(d.repo.run_idle(0));
}

/// A worker's control that, from inside the backup run, leaves an old guard of the host's again and looks at the flag.
struct LeaveAgain {
    guard: Arc<RunGuard>,
    repo: Arc<Repository>,
    seen: Mutex<Option<(bool, bool)>>,
}

impl Control for LeaveAgain {
    fn progress(&self, _: Progress) {
        let mut seen = self.seen.lock().unwrap();
        if seen.is_none() {
            self.guard.leave();
            *seen = Some((self.repo.run_idle(0), self.repo.try_enter_run().is_some()));
        }
    }
}

/// A restore's watch that tries the host's own run from inside the restore run.
struct HostInside {
    repo: Arc<Repository>,
    seen: Mutex<Option<bool>>,
}

impl RestoreWatch for HostInside {
    fn state(&self, _: RestoreState) {
        let mut seen = self.seen.lock().unwrap();
        if seen.is_none() {
            *seen = Some(self.repo.try_enter_run().is_some());
        }
    }
}

#[test]
fn the_hosts_own_run_takes_the_one_flag_against_a_backup_and_a_restore_and_leaves_it_once() {
    let _one = ONE_AT_A_TIME.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    let d = Device::over(&MemBucket::new("s3.example.test", "photos-test"));
    d.set_up();
    let a = d.camera.add(1, 3000);
    // An album's move (Kotlin AlbumHub.tryEnter) holds the flag: a backup has nothing to do, a second host run is refused.
    let album = d.repo.try_enter_run().expect("nothing runs");
    assert!(d.repo.try_enter_run().is_none(), "one run at a time");
    assert!(!d.repo.run_idle(0));
    let before = d.rig.bucket.requests().len();
    assert_eq!((d.backer(vec![a.clone()]))(Arc::new(NoControl)), None);
    assert_eq!(d.rig.bucket.requests().len(), before, "nothing asked of the bucket");
    album.leave();
    assert!(d.repo.run_idle(0), "left");
    // A backup runs. The album's guard left again from inside it does not let the backup's entry go.
    let again = Arc::new(LeaveAgain { guard: album.clone(), repo: d.repo.clone(), seen: Mutex::new(None) });
    let r = (d.backer(vec![a.clone()]))(again.clone()).expect("no other run is going");
    assert_eq!(r.copied, 1);
    assert_eq!(*again.seen.lock().unwrap(), Some((false, false)), "the backup is still inside: not idle, no host run");
    drop(album);
    drop(again);
    assert!(d.repo.run_idle(0), "a guard that left is not left twice at its drop");
    // A restore inside holds the flag against the host's run (Kotlin RestoreEngine over BackupRunning.global).
    let job = d.repo.restore(d.host());
    let (session, reader) = job.open().expect("a session");
    job.begin_in(&session, &[(d.id_of(&a), a.size_bytes)], false).unwrap().expect("begun");
    reader.close();
    let watch = Arc::new(HostInside { repo: d.repo.clone(), seen: Mutex::new(None) });
    let RestoreRun::Ended(end) = job.run(Arc::new(StopSwitch::default()), Some(watch.clone())) else { panic!("the run did not end") };
    assert_eq!(end.status, RestoreStatus::Done);
    assert_eq!(*watch.seen.lock().unwrap(), Some(false), "no album move while a restore publishes");
    assert!(d.repo.try_enter_run().is_some(), "free again once the restore has left");
}

/// The run's notes of each file's end.
#[derive(Default)]
struct Ended(Mutex<Vec<u64>>);

impl gcb_engine::backup::engine::RunNotes for Ended {
    fn file_ended(&self, media_id: u64, _: u64, _: u64, _: &str) {
        self.0.lock().unwrap().push(media_id);
    }
}

#[test]
fn a_files_end_in_the_run_notes_names_its_media_id_not_its_place_in_the_plan() {
    let _one = ONE_AT_A_TIME.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    let d = Device::over(&MemBucket::new("s3.example.test", "photos-test"));
    d.set_up();
    let sources = [d.camera.add(41, 2000), d.camera.add(57, 3000)];
    let ended = Arc::new(Ended::default());
    let parts = BackupParts {
        thumbnails: Arc::new(Thumbs(None)),
        ledger: d.ledger.clone(),
        reader: d.camera.clone(),
        sources: sources.to_vec(),
        private_folders: Vec::new(),
        link: Arc::new(Wifi),
        control: Arc::new(NoControl),
        notes: ended.clone(),
    };
    assert_eq!(d.repo.back_up(parts, BackupOptions::default(), Cancel::new()).unwrap().map(|r| r.copied), Some(2));
    let mut ids = ended.0.lock().unwrap().clone();
    ids.sort_unstable();
    assert_eq!(ids, vec![41, 57], "Kotlin's mediaId, which the host maps back to its row");
}

/// A worker's control whose host code throws (a UniFFI callback that throws becomes a panic in the shipped library).
struct Throws;

impl Control for Throws {
    fn progress(&self, _: Progress) {
        panic!("the host's progress callback threw");
    }
}

#[test]
fn a_run_that_panics_leaves_the_run_flag_so_the_next_backup_and_restore_go() {
    let _one = ONE_AT_A_TIME.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    let d = Device::over(&MemBucket::new("s3.example.test", "photos-test"));
    d.set_up();
    let a = d.camera.add(1, 3000);
    let backer = d.backer(vec![a.clone()]);
    let thrown = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| backer(Arc::new(Throws))));
    assert!(thrown.is_err(), "the panic reached the caller (UniFFI's catch in the shipped library)");
    assert!(d.repo.run_idle(0), "the flag was left on the way out");
    assert!(d.repo.try_enter_run().is_some());
    assert_eq!(d.back_up(&[a]).end, BackupEnd::Complete, "the next run goes, not None for the life of the process");
}
