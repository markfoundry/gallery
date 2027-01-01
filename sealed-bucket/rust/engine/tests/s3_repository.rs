//! `Repository::back_up` and `backup_target` (Kotlin `Repository.backupTarget` and the worker's run over it): the saved
//! secrets, the host's doors and the library's list made into a run, its ending written to the ledger, and each reason
//! not to start ending the run with nothing sent.

mod common;

use common::s3::{code_of, master_of};
use gcb_engine::backup::endings;
use gcb_engine::bucket::gateway::AccessKeys;
use gcb_engine::cancel::Cancel;
use gcb_engine::entry::repo;
use gcb_engine::error::{BackupEnd, CloudWhy};
use gcb_engine::ports::{BackupSource, Ledger, Link, Method, PortError};
use gcb_engine::repository::{BackupOptions, BackupParts, Repository};
use gcb_engine::setup::code::CloudCode;
use gcb_engine::setup::secrets::CloudSecrets;
use gcb_engine::testkit::Rig;
use gcb_engine::testkit::s3::{MemoryLedger, MemoryPhone, Thumbs};
use gcb_engine::testkit::s4::SetLink;
use gcb_engine::testkit::MemBucket;
use std::sync::atomic::Ordering;
use std::sync::{Arc, Mutex};

/// `Repository::back_up` takes the process's one run flag: the tests of this file go one at a time.
static ONE_AT_A_TIME: Mutex<()> = Mutex::new(());

struct Kit {
    _one: std::sync::MutexGuard<'static, ()>,
    rig: Rig,
    repo: Arc<Repository>,
    master: [u8; 32],
    code: [u8; 16],
    phone: Arc<MemoryPhone>,
    ledger: Arc<MemoryLedger>,
}

impl Kit {
    fn new() -> Kit {
        let rig = Rig::new(&MemBucket::new("s3.example", "photos"));
        let repo = Repository::new(rig.host.clone(), rig.spot.clone());
        let _one = ONE_AT_A_TIME.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
        let kit = Kit { _one, rig, repo, master: master_of(9), code: code_of(4), phone: Arc::new(MemoryPhone::new()), ledger: Arc::new(MemoryLedger::new()) };
        kit.rig.bucket.put("repo.json", &repo::repo_json(&kit.code));
        kit.rig.bucket.put("k", &repo::wrap_master(&kit.code, &kit.master).unwrap());
        kit.save(&kit.target_id(), kit.master);
        kit
    }

    fn target_id(&self) -> String {
        self.rig.spot.0.lock().unwrap().clone().unwrap().target_id()
    }

    fn save(&self, target_id: &str, master: [u8; 32]) {
        let access = AccessKeys { key_id: format!("{}-{}", "KEYID", 7), sk: String::from("application-key").into() };
        CloudSecrets::new(self.rig.keep.clone(), self.rig.wrap.clone()).save(&access, &CloudCode::of_secret(&self.code), &master, target_id).unwrap();
    }

    fn parts(&self, sources: &[BackupSource]) -> BackupParts {
        BackupParts {
            thumbnails: Arc::new(Thumbs(Some(vec![9, 9, 9]))),
            ledger: self.ledger.clone(),
            reader: self.phone.clone(),
            sources: sources.to_vec(),
            private_folders: vec!["Private/".to_owned()],
            link: Arc::new(SetLink(Mutex::new(Link::Unmetered))),
            control: Arc::new(gcb_engine::backup::engine::NoControl),
            notes: Arc::new(gcb_engine::backup::engine::NoNotes),
        }
    }

    fn back_up(&self, sources: &[BackupSource]) -> gcb_engine::backup::engine::BackupResult {
        self.repo.back_up(self.parts(sources), BackupOptions::default(), Cancel::new()).expect("the ledger took every write").expect("no other run is going")
    }

    fn finish(&self) -> Option<endings::BackupFinish> {
        let id = self.target_id();
        self.ledger.last_finish(id.clone()).and_then(|b| endings::decode(&b, &id))
    }

    fn id_of(&self, s: &BackupSource) -> String {
        let keys = gcb_core::keys::CloudKeys::new(&self.master);
        gcb_core::to_hex(&keys.id(&s.key, s.size_bytes, s.modified_ms).unwrap())
    }

    fn entry(&self, s: &BackupSource) -> gcb_engine::entry::CloudEntry {
        let hex = self.id_of(s);
        let id: [u8; 32] = gcb_core::hex_array(&hex).unwrap();
        let json = gcb_core::container::open_meta(&self.master, &id, &self.rig.bucket.get(&format!("o/{hex}")).unwrap()).unwrap();
        gcb_engine::entry::CloudEntry::from_json(std::str::from_utf8(&json).unwrap()).unwrap()
    }
}

#[test]
fn a_run_backs_up_with_the_saved_keys_marks_private_folders_and_writes_its_finish() {
    let kit = Kit::new();
    let a = kit.phone.add(1, 3000);
    let p = kit.phone.add_as(2, "IMG_2.jpg", "Private/", 2000, 1_700_000_002_000);
    let r = kit.back_up(&[a.clone(), p.clone()]);
    assert_eq!((r.end, r.copied, r.failed), (BackupEnd::Complete, 2, 0));
    assert!(!kit.entry(&a).private_folder);
    assert!(kit.entry(&p).private_folder, "a file of a private folder is marked so in its block");
    let id: [u8; 32] = gcb_core::hex_array(&kit.id_of(&a)).unwrap();
    let (_, bytes) = gcb_core::container::open_original(&kit.master, &id, &kit.rig.bucket.get(&format!("o/{}", kit.id_of(&a))).unwrap()).unwrap();
    assert_eq!(bytes, kit.phone.content(1));
    let f = kit.finish().expect("a finish");
    assert_eq!((f.result.end, f.result.copied), (BackupEnd::Complete, 2));
    assert_eq!(kit.ledger.records(kit.target_id()).len(), 2);
}

#[test]
fn a_twin_on_the_phone_is_found_through_the_librarys_list_and_with_the_switch_off_it_is_uploaded() {
    let kit = Kit::new();
    let a = kit.phone.add(1, 2500);
    assert_eq!(kit.back_up(std::slice::from_ref(&a)).copied, 1);
    let twin = kit.phone.add_as(2, "copy.jpg", "Download/", 2500, 1_700_000_009_000);
    kit.phone.put(2, kit.phone.content(1));
    let r = kit.back_up(&[a.clone(), twin.clone()]);
    assert_eq!((r.copied, r.duplicates), (0, 1));
    assert_eq!(kit.ledger.row(&kit.target_id(), &twin.key).unwrap().dest_path, format!("o/{}", kit.id_of(&a)));
    kit.ledger.forget(kit.target_id(), twin.key.clone());
    let off = BackupOptions { skip_duplicates: false, ..BackupOptions::default() };
    let r = kit.repo.back_up(kit.parts(&[a, twin.clone()]), off, Cancel::new()).unwrap().unwrap();
    assert_eq!((r.copied, r.duplicates), (1, 0));
    assert_eq!(kit.ledger.row(&kit.target_id(), &twin.key).unwrap().dest_path, format!("o/{}", kit.id_of(&twin)));
}

#[test]
fn each_reason_not_to_start_ends_the_run_with_nothing_sent_and_is_its_finish() {
    let cases: [(&str, CloudWhy); 4] = [("no secrets", CloudWhy::NoSecrets), ("another place", CloudWhy::NoSecrets), ("no consent", CloudWhy::NotAllowed), ("no door", CloudWhy::WrongEndpoint)];
    for (what, why) in cases {
        let kit = Kit::new();
        match what {
            "no secrets" => CloudSecrets::new(kit.rig.keep.clone(), kit.rig.wrap.clone()).clear(),
            "another place" => kit.save("cloud:elsewhere/b/", kit.master),
            "no consent" => kit.rig.consent.0.store(false, Ordering::SeqCst),
            _ => kit.rig.doors.refuse.store(true, Ordering::SeqCst),
        }
        let before = kit.rig.bucket.requests().len();
        let r = kit.back_up(&[kit.phone.add(1, 100)]);
        assert_eq!(r.end, BackupEnd::Cloud(why), "{what}");
        assert_eq!(r.copied, 0);
        assert_eq!(kit.rig.bucket.requests().len(), before, "{what}: nothing asked of the bucket");
        assert_eq!(kit.finish().map(|f| f.result.end), Some(BackupEnd::Cloud(why)), "{what}: the finish says why");
    }
}

#[test]
fn a_key_object_of_another_master_ends_the_run_before_any_upload() {
    let kit = Kit::new();
    kit.save(&kit.target_id(), master_of(10));
    let r = kit.back_up(&[kit.phone.add(1, 100)]);
    assert_eq!(r.end, BackupEnd::Cloud(CloudWhy::WrongCode));
    assert_eq!(kit.rig.bucket.count(Method::Put, "o/"), 0);
}

struct Holding;

impl gcb_engine::backup::engine::Control for Holding {
    fn hold(&self) -> bool {
        true
    }
}

#[test]
fn the_workers_control_reaches_the_run() {
    let kit = Kit::new();
    let parts = BackupParts { control: Arc::new(Holding), ..kit.parts(&[kit.phone.add(1, 100)]) };
    let r = kit.repo.back_up(parts, BackupOptions::default(), Cancel::new()).unwrap().unwrap();
    assert_eq!(r.end, BackupEnd::Held, "a Vault import the worker sees holds the run");
    assert_eq!(kit.rig.bucket.count(Method::Put, "o/"), 0);
    assert_eq!(kit.finish().map(|f| f.result.end), Some(BackupEnd::Held));
}

/// A ledger write that fails while the phone has room is no ending of a run: the call fails with the typed error, saves no
/// finish (Kotlin's worker saves none for a run that threw) and leaves the run flag free for the next run.
#[test]
fn a_ledger_that_refuses_a_write_fails_the_call_with_a_typed_error_and_saves_no_ending() {
    let kit = Kit::new();
    let a = kit.phone.add(1, 3000);
    kit.ledger.refusing.store(true, Ordering::SeqCst);
    let failed = kit.repo.back_up(kit.parts(std::slice::from_ref(&a)), BackupOptions::default(), Cancel::new());
    assert_eq!(failed.err(), Some(PortError::Failed { what: gcb_engine::backup::engine::LEDGER_REFUSED.to_owned() }));
    assert!(kit.finish().is_none(), "no ending is saved for a run that failed");
    kit.ledger.refusing.store(false, Ordering::SeqCst);
    let r = kit.back_up(std::slice::from_ref(&a));
    assert_eq!((r.end, r.copied + r.already_there), (BackupEnd::Complete, 1), "the run flag is free, and the file is found, not sent twice");
    assert!(kit.finish().is_some());
}
