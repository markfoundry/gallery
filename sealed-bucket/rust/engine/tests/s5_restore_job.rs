//! The restore job (Kotlin RestoreJobTest): its queue operations need no key and no network, it forgets a queue's hidden
//! rows before the file, a new queue for a session's stamp forgets another destination's first, a run that cannot open
//! leaves a going queue waiting, and the sheet's check refuses most urgent first. A whole run over a session goes too.

mod common;

use common::s5::{id_of, plain, Env};
use gcb_engine::entry::CloudEntry;
use gcb_engine::error::{CloudWhy, RestoreRefusal, RestoreStatus};
use gcb_engine::restore::queue::RestoreWhy;
use gcb_engine::library::visit::LibraryHost;
use gcb_engine::ports::{Link, LinkSource, PhoneSide};
use gcb_engine::repository::Repository;
use gcb_engine::restore::engine::{process_running, BucketReader, RestoreList, RunFlag, RESERVE_BYTES};
use gcb_engine::library::rows::LibraryState;
use gcb_engine::ports::{BackupRecord, Ledger};
use gcb_engine::restore::job::{Chosen, RestoreFacts, RestoreJob, RestoreRun, RestoreSession};
use gcb_engine::restore::queue::{QueueData, QueuedItem, RestoreQueueFile, Step, FILE_NAME};
use gcb_engine::testkit::s5::{Add, FakePhone, MemLedger, StopSwitch};
use gcb_engine::bucket::gateway::AccessKeys;
use gcb_engine::setup::code::CloudCode;
use gcb_engine::setup::secrets::CloudSecrets;
use gcb_engine::testkit::s4::{self as kit, LibRig};
use gcb_engine::testkit::{MemBucket, Rig};
use std::sync::Arc;

struct Wifi;

impl LinkSource for Wifi {
    fn link(&self) -> Link {
        Link::Unmetered
    }
}

struct World {
    rig: Rig,
    phone: Arc<FakePhone>,
    job: Arc<RestoreJob>,
}

fn world() -> World {
    let rig = Rig::new(&MemBucket::new("s3.example.test", "photos-test"));
    let phone = Arc::new(FakePhone::new());
    let repo = Repository::new(rig.host.clone(), rig.spot.clone());
    let job = repo.restore(LibraryHost { link: Arc::new(Wifi), phone: phone.clone(), ledger: Arc::new(MemLedger::default()), saved_cap: 0, private_folder: gcb_engine::library::rows::Marks::None });
    World { rig, phone, job }
}

const OURS: &str = "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa";
const THEIRS: &str = "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb";

fn id(n: u32) -> String {
    format!("{n:064x}")
}

fn entry(n: u32) -> CloudEntry {
    common::s5::entry(&id(n), &format!("IMG_{n}.jpg"), "DCIM/Camera/", &plain(10, n), 1_690_000_000_000, false)
}

/// A session of `stamp` over an empty bucket and list (only its stamp is read by the queue operations).
fn session(stamp: &str, env: &Env) -> RestoreSession {
    let bucket: Arc<dyn BucketReader> = env.bucket.clone();
    let list: Arc<dyn RestoreList> = env.list.clone();
    RestoreSession { stamp: stamp.to_owned(), target_id: "cloud:h/b/".to_owned(), bucket, list, id_of: id_of() }
}

fn stamp_on_file(w: &World) -> String {
    let v = gcb_core::json::parse_bytes(&w.rig.keep.get(FILE_NAME).unwrap()).unwrap();
    match v.get("stamp") {
        Some(gcb_core::json::Value::Str(s)) => s.clone(),
        _ => panic!("no stamp"),
    }
}

/// A queue of `stamp` with item 1 being written into a hidden row and one orphan row, both this app's: their addresses.
fn queue_with_rows(w: &World, stamp: &str) -> Vec<String> {
    let hidden = w.phone.create(entry(1)).unwrap();
    let orphan = w.phone.create(entry(2)).unwrap();
    let q = RestoreQueueFile::new(w.rig.keep.clone(), Some(stamp.to_owned()));
    let data = q.begin(&[(id(1), 10), (id(2), 10)], false).unwrap().unwrap();
    let items = vec![QueuedItem { step: Step::Writing, uri: Some(hidden.clone()), ..data.items[0].clone() }, data.items[1].clone()];
    q.save(&QueueData { items, orphans: vec![orphan.clone()], ..data }).unwrap();
    vec![hidden, orphan]
}

#[test]
fn the_queues_own_operations_need_no_key_and_keep_the_files_stamp() {
    let w = world();
    let env = Env::new();
    assert!(w.job.state().is_none());
    assert!(w.job.stop().unwrap().is_none());
    assert!(w.job.continue_now().unwrap().is_none());
    assert!(w.job.retry_failed().unwrap().is_none());
    assert!(w.job.pause(RestoreStatus::PausedSystem, None).unwrap().is_none());
    assert!(w.job.begin_in(&session(OURS, &env), &[(id(1), 10), (id(2), 20), (id(1), 10)], true).unwrap().is_some());
    let s = w.job.state().unwrap();
    assert_eq!(s.status, RestoreStatus::Going);
    assert_eq!(s.total, 2, "an id named twice is queued once");
    assert!(s.allow_metered);
    let refused = w.job.pause(RestoreStatus::Refused, Some(CloudWhy::NotAllowed)).unwrap().unwrap();
    assert_eq!((refused.status, refused.refused), (RestoreStatus::Refused, Some(CloudWhy::NotAllowed)));
    assert_eq!(w.job.pause(RestoreStatus::PausedNetwork, None).unwrap().unwrap().status, RestoreStatus::Refused, "a queue that is not going stays as it is");
    let again = w.job.continue_now().unwrap().unwrap();
    assert_eq!((again.status, again.refused), (RestoreStatus::Going, None));
    assert_eq!(w.job.stop().unwrap().unwrap().status, RestoreStatus::Stopped);
    assert_eq!(w.job.continue_now().unwrap().unwrap().status, RestoreStatus::Going);
    assert_eq!(w.job.pause(RestoreStatus::PausedNetwork, None).unwrap().unwrap().status, RestoreStatus::PausedNetwork);
    // Try again: only failed items go again.
    let q = RestoreQueueFile::new(w.rig.keep.clone(), Some(OURS.to_owned()));
    let d = q.load().unwrap();
    let items = d.items.iter().map(|i| QueuedItem { step: Step::Failed, why: Some(RestoreWhy::Missing), ..i.clone() }).collect();
    q.save(&QueueData { status: RestoreStatus::Done, items, ..d }).unwrap();
    assert_eq!(w.job.stop().unwrap().unwrap().status, RestoreStatus::Done, "a queue that ended stays as it is");
    let retried = w.job.retry_failed().unwrap().unwrap();
    assert_eq!((retried.status, retried.failed_count()), (RestoreStatus::Going, 0));
    assert_eq!(Some(retried), w.job.state());
    assert_eq!(stamp_on_file(&w), OURS, "every save kept the file's own stamp");
    assert!(w.job.queue_of(&session(OURS, &env)).is_some());
    assert!(w.job.queue_of(&session(THEIRS, &env)).is_none(), "a session of another destination has no queue here");
}

#[test]
fn a_whole_run_that_cannot_open_leaves_a_going_queue_waiting_for_continue_as_the_apps_run_does() {
    let w = world();
    let env = Env::new();
    let run = |why: Option<CloudWhy>| w.job.run_over(Err(why), Arc::new(RunFlag::default()), Arc::new(StopSwitch::default()), None);
    w.job.begin_in(&session(OURS, &env), &[(id(1), 10)], false).unwrap();
    assert_eq!(run(None), RestoreRun::Cannot(None), "no reason: the saved files could not be read now");
    let s = w.job.state().unwrap();
    assert_eq!((s.status, s.refused), (RestoreStatus::PausedSystem, None), "paused by the system");
    assert_eq!(w.job.continue_now().unwrap().unwrap().status, RestoreStatus::Going);
    assert_eq!(run(Some(CloudWhy::NoSecrets)), RestoreRun::Cannot(Some(CloudWhy::NoSecrets)));
    let s = w.job.state().unwrap();
    assert_eq!((s.status, s.refused), (RestoreStatus::Refused, Some(CloudWhy::NoSecrets)), "refused, with the reason");
    // A queue that is not going stays as it is.
    w.job.stop().unwrap();
    run(Some(CloudWhy::NotAllowed));
    assert_eq!(w.job.state().unwrap().status, RestoreStatus::Stopped);
    // No queue: nothing is made.
    RestoreQueueFile::new(w.rig.keep.clone(), None).delete().unwrap();
    run(None);
    assert!(w.rig.keep.get(FILE_NAME).is_none());
}

#[test]
fn clear_deletes_the_hidden_rows_the_queue_names_before_the_file() {
    let w = world();
    let rows = queue_with_rows(&w, OURS);
    let keep = w.rig.keep.clone();
    let seen = Arc::new(std::sync::Mutex::new(Vec::new()));
    let s = seen.clone();
    w.phone.with(|p| {
        p.on_event = Some(Box::new(move |what| {
            if what == "delete" {
                s.lock().unwrap().push(keep.get(FILE_NAME).is_some());
            }
            false
        }))
    });
    w.job.clear().unwrap();
    assert_eq!(*seen.lock().unwrap(), vec![true, true], "every row it names, while the file is still there");
    assert!(w.rig.keep.get(FILE_NAME).is_none());
    assert!(rows.iter().all(|r| !w.phone.with(|p| p.pending.contains_key(r))));
    assert!(w.job.state().is_none());
    // A row that will not go is left to the phone; no queue: nothing is asked.
    seen.lock().unwrap().clear();
    w.job.clear().unwrap();
    assert!(seen.lock().unwrap().is_empty());
}

#[test]
fn a_queue_another_destination_left_is_forgotten_first_its_hidden_rows_before_the_file() {
    let w = world();
    let env = Env::new();
    let rows = queue_with_rows(&w, THEIRS);
    let begun = w.job.begin_in(&session(OURS, &env), &[(id(7), 70)], false).unwrap().unwrap();
    assert!(rows.iter().all(|r| !w.phone.with(|p| p.pending.contains_key(r))));
    assert_eq!((begun.status, begun.total), (RestoreStatus::Going, 1));
    assert_eq!(stamp_on_file(&w), OURS);
    assert!(RestoreQueueFile::new(w.rig.keep.clone(), Some(OURS.to_owned())).uris().is_empty(), "the old queue's rows are not carried over");
    // A queue of this destination that has not ended: nothing is forgotten, nothing begun.
    assert!(w.job.begin_in(&session(OURS, &env), &[(id(8), 80)], false).unwrap().is_none());
    let items = RestoreQueueFile::new(w.rig.keep.clone(), Some(OURS.to_owned())).load().unwrap().items;
    assert_eq!(items.iter().map(|i| i.id.clone()).collect::<Vec<_>>(), vec![id(7)]);
}

#[test]
fn the_sheets_check_refuses_most_urgent_first_and_leaves_out_what_is_on_the_phone() {
    let w = world();
    w.phone.with(|p| {
        p.everything = false;
        p.originals = false;
        p.free = 0;
    });
    let chosen = [Chosen { id: id(1), size: 1000, video: false, on_phone: false }, Chosen { id: id(2), size: 500, video: true, on_phone: true }];
    let all = w.job.check(&chosen, true, true);
    assert_eq!(all.refusals, vec![RestoreRefusal::PartialAccess, RestoreRefusal::NoLocationAccess, RestoreRefusal::NoRoom, RestoreRefusal::BackupRunning, RestoreRefusal::RestoreRunning]);
    assert_eq!((all.photos, all.videos, all.bytes, all.already_here), (1, 1, 1000, 1));
    assert!(!all.allowed());
    assert!(w.job.check(&chosen, false, false).refusals.iter().all(|r| *r != RestoreRefusal::BackupRunning && *r != RestoreRefusal::RestoreRunning));
    // Room: the files not on the phone plus the reserve, exactly.
    w.phone.with(|p| {
        p.everything = true;
        p.originals = true;
        p.free = 1000 + RESERVE_BYTES;
    });
    assert!(w.job.check(&chosen, false, false).allowed());
    w.phone.with(|p| p.free = 1000 + RESERVE_BYTES - 1);
    assert_eq!(w.job.check(&chosen, false, false).refusals, vec![RestoreRefusal::NoRoom]);
    // A queue that has not ended is a restore queued, whatever its stamp.
    w.phone.with(|p| p.free = u64::MAX);
    queue_with_rows(&w, THEIRS);
    assert!(w.job.check(&chosen, false, false).refusals.contains(&RestoreRefusal::RestoreRunning));
    let q = RestoreQueueFile::new(w.rig.keep.clone(), Some(THEIRS.to_owned()));
    q.save(&QueueData { status: RestoreStatus::Done, ..q.load().unwrap() }).unwrap();
    assert!(!w.job.check(&chosen, false, false).refusals.contains(&RestoreRefusal::RestoreRunning), "a queue that ended is not");
}

#[test]
fn a_run_over_a_session_restores_its_stamps_queue_and_records_in_its_destinations_ledger() {
    let rig = Rig::new(&MemBucket::new("s3.example.test", "photos-test"));
    let mut env = Env::new();
    let ledger = env.ledger.clone();
    let repo = Repository::new(rig.host.clone(), rig.spot.clone());
    let job = repo.restore(LibraryHost { link: Arc::new(Wifi), phone: env.phone.clone(), ledger, saved_cap: 0, private_folder: gcb_engine::library::rows::Marks::None });
    let a = env.put(1, plain(2 * common::s5::C + 3, 1));
    let s = session(OURS, &env);
    assert_eq!(job.run_over(Ok(session(OURS, &env)), env.running.clone(), env.stop.clone(), None), RestoreRun::NoQueue);
    job.begin_in(&s, &[(a.id.clone(), a.size)], false).unwrap();
    assert_eq!(job.run_over(Ok(session(THEIRS, &env)), env.running.clone(), env.stop.clone(), None), RestoreRun::NoQueue, "another destination's queue never runs");
    let RestoreRun::Ended(end) = job.run_over(Ok(s), env.running.clone(), env.stop.clone(), None) else { panic!("a run") };
    assert_eq!((end.status, end.restored), (RestoreStatus::Done, 1));
    assert_eq!(env.ledger.rows_of("cloud:h/b/").len(), 1, "the ledger row is the session's destination's");
    assert_eq!(env.phone.with(|p| p.copies_of(&env.plains[&a.id]).len()), 1);
}

/// The worker's run enters the process's one backup flag: the tests that make one go one at a time.
static ONE_AT_A_TIME: std::sync::Mutex<()> = std::sync::Mutex::new(());

/// A destination a run can open: its key and code saved on the phone, `repo.json` and `k` in the bucket, one segment that
/// names `files`, and each file's original sealed as a backup writes it.
fn ready_world(files: &[(u32, Vec<u8>)]) -> (World, Arc<MemLedger>, LibRig) {
    let rig = Rig::new(&MemBucket::new("s3.example.test", "photos-test"));
    let phone = Arc::new(FakePhone::new());
    let ledger = Arc::new(MemLedger::default());
    let repo = Repository::new(rig.host.clone(), rig.spot.clone());
    let job = repo.restore(LibraryHost { link: Arc::new(Wifi), phone: phone.clone(), ledger: ledger.clone(), saved_cap: 0, private_folder: gcb_engine::library::rows::Marks::None });
    let fresh = LibRig::new();
    let lib = LibRig { bucket: rig.bucket.clone(), master: fresh.master, code: fresh.code, prefix: String::new(), link: fresh.link.clone(), log: fresh.log.clone() };
    lib.write_repo();
    let to = rig.spot.0.lock().unwrap().clone().unwrap();
    let access = AccessKeys { key_id: "KEYID-0001".to_owned(), sk: "k".repeat(12).into() };
    CloudSecrets::new(rig.keep.clone(), rig.wrap.clone()).save(&access, &CloudCode::of_secret(&lib.code), &lib.master, &to.target_id()).unwrap();
    let entries: Vec<_> = files
        .iter()
        .map(|(n, bytes)| {
            let mut e = kit::entry(*n);
            e.id = lib.put_original(*n, bytes);
            e.size = bytes.len() as u64;
            e.sha256 = Some(common::s5::sha(bytes));
            e
        })
        .collect();
    lib.put_segment(&kit::name(1), &kit::plain(1, &entries, &[], &[]));
    (World { rig, phone, job }, ledger, lib)
}

#[test]
fn the_workers_own_run_opens_the_destination_reads_its_list_and_restores_the_sealed_originals() {
    let _one = ONE_AT_A_TIME.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    let files = vec![(1, plain(3000, 1)), (2, plain(2 * common::s5::C + 9, 2))];
    let (w, ledger, lib) = ready_world(&files);
    let (session, reader) = w.job.open().expect("a session");
    let items: Vec<(String, u64)> = files.iter().map(|(n, b)| (kit::orig_id(*n), b.len() as u64)).collect();
    w.job.begin_in(&session, &items, false).unwrap().expect("begun");
    reader.close();
    // The process's backup flag is S3's BackupRunning: a backup inside it holds the worker's run back.
    let flag = process_running();
    flag.enter();
    let held = w.job.run(Arc::new(StopSwitch::default()), None);
    flag.exit();
    assert!(matches!(held, RestoreRun::Ended(ref s) if s.status == RestoreStatus::PausedBackup), "{held:?}");
    w.job.continue_now().unwrap();
    let run = w.job.run(Arc::new(StopSwitch::default()), None);
    let RestoreRun::Ended(end) = run else { panic!("a run: {run:?}") };
    assert_eq!((end.status, end.restored), (RestoreStatus::Done, 2), "every file found in the list and read whole");
    for (_, bytes) in &files {
        assert_eq!(w.phone.with(|p| p.copies_of(bytes).len()), 1);
    }
    assert_eq!(ledger.rows_of(&session.target_id).len(), 2, "the ledger rows are the destination's");
    assert_eq!(lib.writes(), 0, "a restore writes nothing to the bucket");
}

#[test]
fn the_workers_run_restores_the_original_a_kotlin_backup_wrote_byte_for_byte() {
    let _one = ONE_AT_A_TIME.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    let (bucket, expected) = common::s4::kotlin_repo();
    let master = common::s4::kotlin_master(&bucket, &expected);
    let Some(gcb_core::json::Value::Str(code)) = expected.get("code") else { panic!("no code") };
    let raw = gcb_core::code::parse(code).unwrap();
    let original = expected.get("original").unwrap();
    let id = common::s4::text(original, "id");
    let size = common::s4::int(original, "size") as u64;
    let rig = Rig::new(&bucket);
    let phone = Arc::new(FakePhone::new());
    let ledger = Arc::new(MemLedger::default());
    let repo = Repository::new(rig.host.clone(), rig.spot.clone());
    let job = repo.restore(LibraryHost { link: Arc::new(Wifi), phone: phone.clone(), ledger: ledger.clone(), saved_cap: 0, private_folder: gcb_engine::library::rows::Marks::None });
    let to = rig.spot.0.lock().unwrap().clone().unwrap();
    let access = AccessKeys { key_id: "KEYID-0001".to_owned(), sk: "k".repeat(12).into() };
    CloudSecrets::new(rig.keep.clone(), rig.wrap.clone()).save(&access, &CloudCode::of_secret(&raw), &master, &to.target_id()).unwrap();
    let (session, reader) = job.open().expect("a session over the Kotlin bucket");
    job.begin_in(&session, &[(id.clone(), size)], false).unwrap().expect("begun");
    reader.close();
    let run = job.run(Arc::new(StopSwitch::default()), None);
    let RestoreRun::Ended(end) = run else { panic!("a run: {run:?}") };
    assert_eq!((end.status, end.restored), (RestoreStatus::Done, 1), "{:?}", end.failed);
    let block = original.get("block").unwrap();
    let name = common::s4::text(block, "name");
    let item = phone.with(|p| p.items.values().find(|i| i.row.name == name).map(|i| (i.row.relative_path.clone(), i.bytes.clone()))).expect("restored");
    assert_eq!(item.0, common::s4::text(block, "folder"));
    assert_eq!(item.1.len() as u64, size);
    assert_eq!(common::s5::sha(&item.1), common::s4::text(original, "sha256"), "the bytes Kotlin sealed");
    assert_eq!(ledger.rows_of(&session.target_id).len(), 1);
}

#[test]
fn an_item_deleted_from_the_backup_is_not_restored_not_read_and_said_in_its_own_words() {
    let _one = ONE_AT_A_TIME.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
    let files = vec![(1, plain(3001, 1)), (2, plain(3002, 2))];
    let (w, ledger, lib) = ready_world(&files);
    // Another device deleted item 2 after it was queued here: a tombstone later than its entry. Its object is still in
    // the bucket (held). Item 3 is in no list and no tombstone names it.
    let gone = kit::orig_id(2);
    let tombstone = format!("{{\"v\":2,\"k\":\"del\",\"id\":\"{gone}\",\"at\":1000000,\"pa\":{}}}", i64::MAX);
    lib.put_segment(&kit::name(2), &kit::plain(2, &[], &[], &[&tombstone]));
    let (session, reader) = w.job.open().expect("a session");
    let items = vec![(kit::orig_id(1), 3001), (gone.clone(), 3002), (kit::orig_id(3), 10)];
    w.job.begin_in(&session, &items, false).unwrap().expect("begun");
    reader.close();
    let before = lib.bucket.requests().len();
    let run = w.job.run(Arc::new(StopSwitch::default()), None);
    let RestoreRun::Ended(end) = run else { panic!("a run: {run:?}") };
    assert_eq!((end.status, end.restored), (RestoreStatus::Done, 1));
    let failed: std::collections::HashMap<_, _> = [(RestoreWhy::DeletedFromBackup, 1), (RestoreWhy::Missing, 1)].into();
    assert_eq!(end.failed, failed, "deleted on purpose is not the same as lost");
    assert_eq!(w.phone.with(|p| p.publishes.len()), 1);
    let asked: Vec<String> = lib.bucket.requests()[before..].iter().map(|s| s.key.clone()).filter(|k| *k == format!("o/{gone}")).collect();
    assert!(asked.is_empty(), "nothing of the deleted item is fetched: {asked:?}");
    let rows: Vec<String> = ledger.rows_of(&session.target_id).into_iter().map(|r| r.dest_path).collect();
    assert_eq!(rows, vec![format!("o/{}", kit::orig_id(1))]);
    // The steps of the run were lines in the queue's log, folded into the file when it ended.
    assert!(w.rig.keep.get("cloud-restore.json.log").is_none());
    assert_eq!(w.job.state().unwrap().failed, failed);
}

#[test]
fn a_settled_removal_ends_the_queued_items_of_its_ids_with_no_key_and_no_run() {
    let w = world();
    let env = Env::new();
    let s = session(OURS, &env);
    assert_eq!(w.job.end_deleted(&[id(1)].into()), Ok(None), "no queue, nothing to end");
    w.job.begin_in(&s, &[(id(1), 10), (id(2), 10), (id(3), 10)], true).unwrap().expect("begun");
    let state = w.job.end_deleted(&[id(1), id(3), id(9)].into()).unwrap().expect("a queue");
    assert_eq!(state.status, RestoreStatus::Going, "the rest goes on");
    assert_eq!(state.failed, [(RestoreWhy::DeletedFromBackup, 2)].into());
    assert_eq!(state.failed_ids, vec![id(1), id(3)]);
    assert_eq!(stamp_on_file(&w), OURS, "the keyless change keeps the file's stamp");
    assert_eq!(w.job.state(), Some(state.clone()));
    assert_eq!(w.job.end_deleted(&[id(1)].into()), Ok(Some(state)), "asked again, nothing changes");
}

#[test]
fn the_sheet_counts_a_file_already_on_this_phone_by_the_visits_marks_and_leaves_its_bytes_out() {
    let files = vec![(1, plain(3000, 1)), (2, plain(5000, 2))];
    let (w, ledger, _lib) = ready_world(&files);
    // File 1 is on this phone: the ledger has its row (tier A), as the backup that sent it wrote.
    let row = w.phone.add(Add::new("IMG_1.jpg", &files[0].1));
    let source = w.phone.with(|p| p.sources()).into_iter().find(|s| s.media_id == row.media_id).unwrap();
    let target = w.rig.spot.0.lock().unwrap().clone().unwrap().target_id();
    let record = BackupRecord { key: source.key, size_bytes: source.size_bytes, modified_ms: source.modified_ms, dest_path: format!("o/{}", kit::orig_id(1)), at_ms: 1, sha256: None, copy_tag: None };
    ledger.record(target, record).unwrap();
    let repo = Repository::new(w.rig.host.clone(), w.rig.spot.clone());
    let visit = repo.library(LibraryHost { link: Arc::new(Wifi), phone: w.phone.clone(), ledger: ledger.clone(), saved_cap: 0, private_folder: gcb_engine::library::rows::Marks::None });
    visit.screen_started();
    visit.refresh(false);
    let end = std::time::Instant::now() + std::time::Duration::from_secs(10);
    let rows = loop {
        visit.settle();
        if let LibraryState::Ready { rows, .. } = visit.state()
            && rows.marks_known()
        {
            break rows;
        }
        assert!(std::time::Instant::now() < end, "the visit's marks never came: {:?}", visit.state());
        std::thread::sleep(std::time::Duration::from_millis(5));
    };
    let ids = [kit::orig_id(1), kit::orig_id(2)];
    let chosen = RestoreFacts::chosen(&ids, Some(&rows), &|_| None);
    assert_eq!(chosen.iter().map(|c| c.on_phone).collect::<Vec<_>>(), vec![true, false], "review B R2: never always false");
    let check = w.job.check(&chosen, false, false);
    assert_eq!((check.already_here, check.bytes), (1, files[1].1.len() as u64), "the file here is counted and its bytes left out");
    visit.close();
}
