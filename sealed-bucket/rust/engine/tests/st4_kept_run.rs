//! The target a run leaves for the host's question after it (`Repository::listed`, Kotlin `KeyedTarget.listed`). Kotlin's
//! worker asks inside its hold of the run flag and releases the target in `finally`, so nothing writes the journal between
//! the run and the question. Here the target outlives the run: it is put down when the next run starts, by a forget and
//! by `release_run`, and the question reads the journal again before it answers.

mod common;

use aes_gcm::aead::AeadInOut;
use aes_gcm::{Aes256Gcm, KeyInit};
use common::s3::{code_of, master_of};
use gcb_core::index::Tombstone;
use gcb_engine::backup::engine::Control;
use gcb_engine::backup::journal::{self, RunKeys};
use gcb_engine::bucket::gateway::AccessKeys;
use gcb_engine::cancel::Cancel;
use gcb_engine::entry::repo;
use gcb_engine::error::BackupEnd;
use gcb_engine::ports::{BackupSource, Link, Method, Store};
use gcb_engine::repository::{files, BackupOptions, BackupParts, Repository};
use gcb_engine::setup::code::CloudCode;
use gcb_engine::setup::secrets::CloudSecrets;
use gcb_engine::testkit::s3::{MemoryLedger, MemoryPhone, Thumbs};
use gcb_engine::testkit::s4::SetLink;
use gcb_engine::testkit::s5::FakePhone;
use gcb_engine::testkit::{Fault, MemBucket, Rig};
use std::sync::atomic::{AtomicBool, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};

/// A run takes the process's one run flag: the tests of this file go one at a time.
static ONE_AT_A_TIME: Mutex<()> = Mutex::new(());

struct Kit {
    _one: std::sync::MutexGuard<'static, ()>,
    rig: Rig,
    repo: Arc<Repository>,
    master: [u8; 32],
    phone: Arc<MemoryPhone>,
    ledger: Arc<MemoryLedger>,
    /// While true the bucket takes no index segment: a run's entries stay in the journal.
    no_segments: Arc<AtomicBool>,
}

impl Kit {
    fn new() -> Kit {
        let _one = ONE_AT_A_TIME.lock().unwrap_or_else(std::sync::PoisonError::into_inner);
        let rig = Rig::new(&MemBucket::new("s3.example", "photos"));
        let repo = Repository::new(rig.host.clone(), rig.spot.clone());
        let (master, code) = (master_of(9), code_of(4));
        rig.bucket.put("repo.json", &repo::repo_json(&code));
        rig.bucket.put("k", &repo::wrap_master(&code, &master).unwrap());
        let access = AccessKeys { key_id: format!("{}-{}", "KEYID", 7), sk: String::from("application-key").into() };
        let place = rig.spot.0.lock().unwrap().clone().unwrap().target_id();
        CloudSecrets::new(rig.keep.clone(), rig.wrap.clone()).save(&access, &CloudCode::of_secret(&code), &master, &place).unwrap();
        let no_segments = Arc::new(AtomicBool::new(false));
        let on = no_segments.clone();
        rig.bucket.inject(100_000, Fault::status(500, "InternalError"), move |s| on.load(Ordering::SeqCst) && s.method == Method::Put && s.key.starts_with("x/"));
        Kit { _one, rig, repo, master, phone: Arc::new(MemoryPhone::new()), ledger: Arc::new(MemoryLedger::new()), no_segments }
    }

    fn parts(&self, sources: &[BackupSource], control: Arc<dyn Control>) -> BackupParts {
        BackupParts {
            thumbnails: Arc::new(Thumbs(Some(vec![9, 9, 9]))),
            ledger: self.ledger.clone(),
            reader: self.phone.clone(),
            sources: sources.to_vec(),
            private_folders: Vec::new(),
            link: Arc::new(SetLink(Mutex::new(Link::Unmetered))),
            control,
            notes: Arc::new(gcb_engine::backup::engine::NoNotes),
        }
    }

    fn back_up(&self, sources: &[BackupSource]) -> gcb_engine::backup::engine::BackupResult {
        self.repo.back_up_kept(self.parts(sources, Arc::new(gcb_engine::backup::engine::NoControl)), BackupOptions::default(), Cancel::new()).expect("the ledger took every write").expect("no other run is going")
    }

    /// A run whose three entries could not be stored: they wait in the journal, and the run's target is kept.
    fn a_run_that_left_its_entries_in_the_journal(&self) -> Vec<BackupSource> {
        let sources: Vec<BackupSource> = (1..=3).map(|n| self.phone.add(n, 500)).collect();
        self.no_segments.store(true, Ordering::SeqCst);
        let r = self.back_up(&sources);
        assert_eq!((r.end, r.copied), (BackupEnd::Complete, 3));
        assert!(!self.repo.listed(), "three entries wait");
        assert!(self.segments().is_empty());
        sources
    }

    fn journal(&self) -> Option<Vec<u8>> {
        self.rig.keep.get(files::JOURNAL)
    }

    fn segments(&self) -> Vec<String> {
        self.rig.bucket.keys().into_iter().filter(|k| k.starts_with("x/")).collect()
    }

    /// The tombstones that wait in the journal, as a new target reads them.
    fn graves(&self) -> Vec<Tombstone> {
        let target = self.repo.backup_target(self.parts(&[], Arc::new(gcb_engine::backup::engine::NoControl)), BackupOptions::default(), Cancel::new()).unwrap();
        target.index().graves().unwrap()
    }

    /// One journal record of `line`, sealed as another writer of the journal (a removal, another process) seals it.
    fn journal_record(&self, line: &str) -> Vec<u8> {
        let keys = RunKeys::new(&self.master);
        let nonce = [9u8; 12];
        let mut buf = line.as_bytes().to_vec();
        let ad = format!("gcb1/journal/{}", self.repo.stamp().unwrap());
        let tag = Aes256Gcm::new(keys.cloud.journal_key().into()).encrypt_inout_detached((&nonce).into(), ad.as_bytes(), buf.as_mut_slice().into()).unwrap();
        let blob = [&nonce[..], &buf, &tag[..]].concat();
        [&(blob.len() as u32).to_be_bytes()[..], &blob].concat()
    }
}

/// A host whose question after the first file is a bug: the run panics with one more entry in the journal.
struct PanicsAfterAFile(AtomicUsize);

impl Control for PanicsAfterAFile {
    fn between(&self) -> bool {
        self.0.fetch_add(1, Ordering::SeqCst);
        panic!("a bug in the host");
    }
}

#[test]
fn a_run_that_panics_keeps_no_older_target_so_the_question_after_it_wipes_nothing_of_the_journal() {
    let k = Kit::new();
    let mut sources = k.a_run_that_left_its_entries_in_the_journal();
    // The bucket takes segments again. The next run stores the three, sends one more file and panics: that file's entry
    // is in the journal, which the older target read when it held the three.
    k.no_segments.store(false, Ordering::SeqCst);
    sources.extend((4..=5).map(|n| k.phone.add(n, 500)));
    let control = Arc::new(PanicsAfterAFile(AtomicUsize::new(0)));
    let parts = k.parts(&sources, control.clone());
    let options = BackupOptions { uploads: 1, ..BackupOptions::default() };
    let crashed = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| k.repo.back_up_kept(parts, options, Cancel::new())));
    assert!(crashed.is_err() && control.0.load(Ordering::SeqCst) == 1);
    assert_eq!(1, k.segments().len());
    let left = k.journal().filter(|j| !j.is_empty()).expect("the crashed run's entry");
    // No target is kept: the question asks nothing and the journal is as the run left it.
    k.rig.bucket.clear_requests();
    assert!(k.repo.listed(), "no target is kept after a run that panicked");
    assert!(k.rig.bucket.requests().is_empty(), "nothing is asked of the bucket");
    assert_eq!(Some(left), k.journal(), "the entry the crashed run left is still there");
    // The next run stores it, and the last file's.
    let r = k.back_up(&sources);
    assert_eq!((r.end, r.copied), (BackupEnd::Complete, 1));
    assert!(k.repo.listed());
    assert_eq!(3, k.segments().len(), "the three, the crashed run's one, the last run's one");
}

#[test]
fn a_forget_puts_the_kept_target_down_so_nothing_is_written_to_the_bucket_that_was_left() {
    for forget_keys in [false, true] {
        let k = Kit::new();
        k.a_run_that_left_its_entries_in_the_journal();
        // "Stop using": what the device keeps for the destination goes.
        if forget_keys {
            k.repo.forget_keys();
        } else {
            k.repo.forget_local(Arc::new(FakePhone::new()));
            assert!(k.journal().is_none() && k.rig.keep.get(files::STATE).is_none());
        }
        k.no_segments.store(false, Ordering::SeqCst);
        k.rig.bucket.clear_requests();
        // (After `forget_local` the question would find no journal to store either: the target is put down all the same,
        // so its keys and its client of the bucket go with what was forgotten.)
        assert!(k.repo.listed(), "no target is kept after a forget");
        assert!(k.rig.bucket.requests().is_empty(), "the bucket that was left is not asked or written to");
        assert!(k.segments().is_empty());
        if !forget_keys {
            assert!(k.journal().is_none() && k.rig.keep.get(files::STATE).is_none(), "and the files that went are not made again");
        }
    }
}

#[test]
fn a_tombstone_another_writer_left_in_the_journal_since_the_run_survives_the_question() {
    let k = Kit::new();
    let sources = k.a_run_that_left_its_entries_in_the_journal();
    // Since the run: a removal (another writer of the same journal) left a tombstone that waits for its own segment.
    let keys = gcb_core::keys::CloudKeys::new(&k.master);
    let id = gcb_core::to_hex(&keys.id(&sources[0].key, sources[0].size_bytes, sources[0].modified_ms).unwrap());
    let t = Tombstone { id, at_ms: 1_900_000_000_000, purge_after_ms: 1_900_000_000_000 };
    k.rig.keep.append(files::JOURNAL.to_owned(), k.journal_record(&journal::tombstone_line(&t))).unwrap();
    assert_eq!(vec![t.clone()], k.graves());
    // The question stores the entries and puts the journal back without them: the tombstone must still wait in it.
    k.no_segments.store(false, Ordering::SeqCst);
    assert!(k.repo.listed());
    assert_eq!(1, k.segments().len());
    assert_eq!(vec![t], k.graves(), "a journal put back from what the target read before would have dropped it");
}

#[test]
fn release_run_puts_the_target_down_and_a_run_that_starts_puts_down_the_one_before() {
    let k = Kit::new();
    k.a_run_that_left_its_entries_in_the_journal();
    k.repo.release_run();
    assert!(k.repo.listed(), "true with no target kept, whatever waits");
    assert!(k.segments().is_empty());
    // A run that ends well keeps its own target, and its question is about its own journal.
    k.no_segments.store(false, Ordering::SeqCst);
    assert_eq!(k.back_up(&[]).end, BackupEnd::Complete);
    assert!(k.repo.listed());
}

#[test]
fn a_run_the_ledger_failed_keeps_no_target_as_kotlins_worker_releases_its_own() {
    let k = Kit::new();
    let sources = k.a_run_that_left_its_entries_in_the_journal();
    // The next run fails on its ledger: the older target went when it started, and it keeps none of its own.
    k.no_segments.store(false, Ordering::SeqCst);
    k.ledger.refusing.store(true, Ordering::SeqCst);
    let more: Vec<BackupSource> = sources.iter().cloned().chain([k.phone.add(4, 500)]).collect();
    let failed = k.repo.back_up_kept(k.parts(&more, Arc::new(gcb_engine::backup::engine::NoControl)), BackupOptions::default(), Cancel::new());
    assert!(failed.is_err());
    k.rig.bucket.clear_requests();
    assert!(k.repo.listed());
    assert!(k.rig.bucket.requests().is_empty());
}
