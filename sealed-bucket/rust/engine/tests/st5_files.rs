//! The two files the writer of deletions keeps for a place (spec/CLOUD_DELETE.md sections 5.1 and 6.1), in Kotlin's names
//! and spelling (`RemovalFiles.kt`, `RepoFiles.kt`), and the writer as a host's repository makes it (twins of Kotlin's
//! `RepositoryRemovalsTest`): the queue is sealed for one key and place and changed one locked step at a time, the records
//! can cause no erase, a pair of files is kept for each place, and `waiting` only reads.

mod common;

use aes_gcm::aead::AeadInOut;
use aes_gcm::{Aes256Gcm, KeyInit};
use common::s3::{code_of, master_of};
use gcb_engine::backup::journal::RunKeys;
use gcb_engine::bucket::gateway::AccessKeys;
use gcb_engine::cancel::Cancel;
use gcb_engine::destination::Destination;
use gcb_engine::entry::repo;
use gcb_engine::error::CloudWhy;
use gcb_engine::index_view::Tombstone;
use gcb_engine::ports::{Ledger, PhoneSide, PortError, Store};
use gcb_engine::removals::files::{Found, RemovalAction, RemovalItem, RemovalQueue, RemovalState, RemovalStep, Waiting};
use gcb_engine::removals::writer::{NoSettled, RemovalMode, Removals};
use gcb_engine::repository::{files, Repository};
use gcb_engine::setup::code::CloudCode;
use gcb_engine::setup::secrets::CloudSecrets;
use gcb_engine::testkit::s3::MemoryLedger;
use gcb_engine::testkit::{MemBucket, MemStore, Rig, SeqRng};
use std::collections::{BTreeMap, BTreeSet, HashMap};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;

const NAME: &str = "cloud-removals-test.json";
const RECORDS: &str = "cloud-removed-test.json";

fn id(n: u8) -> String {
    format!("{n:02x}").repeat(32)
}

fn t(n: u8, at: i64, pa: i64) -> Tombstone {
    Tombstone { id: id(n), at_ms: at, purge_after_ms: pa }
}

struct Files {
    keep: Arc<MemStore>,
    keys: Arc<RunKeys>,
}

impl Files {
    fn new() -> Files {
        Files { keep: Arc::new(MemStore::new()), keys: Arc::new(RunKeys::new(&master_of(3))) }
    }

    fn queue_for(&self, stamp: &str) -> RemovalQueue {
        RemovalQueue::new(self.keep.clone() as Arc<dyn Store>, NAME, self.keys.clone(), Arc::new(SeqRng::default()), stamp)
    }

    fn queue(&self) -> RemovalQueue {
        self.queue_for("stamp-a")
    }

    /// The queue file's plain text, opened as Kotlin's `Gcm.open` opens it: `nonce || ciphertext || tag`.
    fn plain(&self, stamp: &str) -> Option<String> {
        let sealed = self.keep.get(NAME)?;
        let (nonce, rest) = sealed.split_at(12);
        let (ct, tag) = rest.split_at(rest.len() - 16);
        let (nonce, tag): ([u8; 12], [u8; 16]) = (nonce.try_into().unwrap(), tag.try_into().unwrap());
        let mut buf = ct.to_vec();
        let ad = format!("gcb1/removals/{stamp}");
        Aes256Gcm::new(self.keys.cloud.journal_key().into()).decrypt_inout_detached((&nonce).into(), ad.as_bytes(), buf.as_mut_slice().into(), (&tag).into()).ok()?;
        Some(String::from_utf8(buf).unwrap())
    }

    /// A queue file as Kotlin's `Gcm.seal` leaves it.
    fn write(&self, stamp: &str, json: &str) {
        let nonce = [7u8; 12];
        let mut buf = json.as_bytes().to_vec();
        let ad = format!("gcb1/removals/{stamp}");
        let tag = Aes256Gcm::new(self.keys.cloud.journal_key().into()).encrypt_inout_detached((&nonce).into(), ad.as_bytes(), buf.as_mut_slice().into()).unwrap();
        self.keep.replace(NAME.to_owned(), [&nonce[..], &buf, &tag[..]].concat()).unwrap();
    }

    fn records(&self) -> RemovalState {
        RemovalState::new(Some(self.keep.clone() as Arc<dyn Store>), RECORDS, Some("stamp-a".to_owned()))
    }

    fn records_text(&self) -> String {
        String::from_utf8(self.keep.get(RECORDS).unwrap()).unwrap()
    }
}

fn item(n: u8) -> RemovalItem {
    RemovalItem::new(&id(n), None, false)
}

// ------------------------------------------------------------------------------------------------------------ the queue

#[test]
fn the_queue_file_is_sealed_for_its_key_and_place_and_spelled_as_kotlin_spells_it() {
    let f = Files::new();
    let q = f.queue();
    let a = q.add(RemovalAction::Remove, 30, vec![item(1), item(2)], 5_000).unwrap().unwrap();
    let b = q.add(RemovalAction::PutBack, 0, vec![RemovalItem::new(&id(3), Some(t(3, 10, 20)), true)], 5_000).unwrap().unwrap();
    assert!(q.claim(a.row_id, &id(1), Some(&t(1, 77, 88))).unwrap());
    assert!(q.claim(b.row_id, &id(3), None).unwrap());
    q.settle(&[(a.row_id, id(1))], &[]).unwrap();
    assert!(b.row_id > a.row_id);
    let want = format!(
        "{{\"v\":1,\"next\":{},\"rows\":[{{\"id\":{},\"a\":\"DELETE\",\"hold\":30,\"at\":5000,\"items\":[{{\"id\":\"{}\",\"s\":\"MARKED\",\"wrote\":[77,88]}},{{\"id\":\"{}\",\"s\":\"QUEUED\"}}]}},{{\"id\":{},\"a\":\"PUT_BACK\",\"hold\":0,\"at\":5000,\"items\":[{{\"id\":\"{}\",\"s\":\"QUEUED\",\"seen\":[10,20],\"c\":true,\"h\":true}}]}}]}}",
        b.row_id + 1,
        a.row_id,
        id(1),
        id(2),
        b.row_id,
        id(3)
    );
    assert_eq!(f.plain("stamp-a").unwrap(), want);
    assert!(f.plain("stamp-b").is_none(), "bound to the stamp of this key and place");
    // Another place's queue, and another key's, do not open it: it holds no request for them.
    assert!(f.queue_for("stamp-b").rows().unwrap().is_empty());
    let other = Files { keep: f.keep.clone(), keys: Arc::new(RunKeys::new(&master_of(4))) };
    assert!(other.queue().rows().unwrap().is_empty());
    // An Erase now is spelled by Kotlin's name too.
    let e = q.add(RemovalAction::EraseNow, 0, vec![RemovalItem::new(&id(4), Some(t(4, 1, 2)), false)], 1).unwrap().unwrap();
    assert!(f.plain("stamp-a").unwrap().contains(&format!("{{\"id\":{},\"a\":\"ERASE_NOW\",\"hold\":0,\"at\":1,\"items\":[{{\"id\":\"{}\",\"s\":\"QUEUED\",\"seen\":[1,2]}}]}}", e.row_id, id(4))));
    // A fresh nonce each time it is put back: two saves of the same queue differ.
    let first = f.keep.get(NAME).unwrap();
    q.release(b.row_id, &id(3)).unwrap();
    assert!(q.claim(b.row_id, &id(3), None).unwrap());
    assert_ne!(f.keep.get(NAME).unwrap(), first);
}

#[test]
fn a_queue_kotlin_wrote_is_read_with_what_is_not_understood_left_out() {
    let f = Files::new();
    let rows = [
        format!("{{\"id\":41,\"a\":\"DELETE\",\"hold\":7,\"at\":900,\"later\":true,\"items\":[{{\"id\":\"{}\",\"s\":\"QUEUED\"}},{{\"id\":\"repo.json\",\"s\":\"QUEUED\"}},{{\"id\":\"{}\",\"s\":\"LATER\"}},{{\"id\":\"{}\",\"s\":\"MARKED\",\"wrote\":[5,6],\"x\":1}}]}}", id(1), id(2), id(3)),
        format!("{{\"id\":42,\"a\":\"SHRED\",\"hold\":0,\"at\":1,\"items\":[{{\"id\":\"{}\",\"s\":\"QUEUED\"}}]}}", id(4)),
        format!("{{\"id\":43,\"a\":\"ERASE_NOW\",\"hold\":-3,\"at\":2,\"items\":[{{\"id\":\"{}\",\"s\":\"QUEUED\",\"seen\":[7,8],\"wrote\":[1,2,3]}}]}}", id(5)),
        format!("{{\"id\":44,\"a\":\"PUT_BACK\",\"items\":[{{\"id\":\"{}\",\"s\":\"QUEUED\",\"seen\":[9,10],\"c\":true,\"h\":true}}]}}", id(6)),
        format!("{{\"id\":45,\"a\":\"DELETE\",\"hold\":30,\"at\":3,\"items\":[{{\"id\":\"{}\",\"s\":\"gone\"}}]}}", "AB".repeat(32)),
        "{\"id\":46,\"a\":\"DELETE\",\"hold\":30,\"at\":3}".to_owned(),
    ];
    f.write("stamp-a", &format!("{{\"v\":1,\"next\":50,\"rows\":[{}]}}", rows.join(",")));
    let read = f.queue().rows().unwrap();
    assert_eq!(read.iter().map(|r| (r.row_id, r.action, r.hold_days, r.asked_at_ms, r.items.len())).collect::<Vec<_>>(), [(41, RemovalAction::Remove, 7, 900, 2), (43, RemovalAction::EraseNow, 0, 2, 1), (44, RemovalAction::PutBack, 0, 0, 1)]);
    assert_eq!(read[0].items[0], item(1));
    assert_eq!(read[0].items[1], RemovalItem { id: id(3), seen: None, wrote: Some(t(3, 5, 6)), step: RemovalStep::Marked, claimed: false, holds: false });
    assert_eq!(read[1].items[0], RemovalItem { id: id(5), seen: Some(t(5, 7, 8)), wrote: None, step: RemovalStep::Queued, claimed: false, holds: false });
    assert_eq!(read[2].items[0], RemovalItem { id: id(6), seen: Some(t(6, 9, 10)), wrote: None, step: RemovalStep::Queued, claimed: true, holds: true });
    // The next number goes on from the file's.
    let next = f.queue().add(RemovalAction::Remove, 0, vec![item(9)], 0).unwrap().unwrap();
    assert!(next.row_id >= 50);
}

#[test]
fn a_queue_that_does_not_parse_holds_no_request() {
    let f = Files::new();
    let good = format!("{{\"id\":41,\"a\":\"DELETE\",\"hold\":7,\"at\":900,\"items\":[{{\"id\":\"{}\",\"s\":\"QUEUED\"}}]}}", id(1));
    for (what, json) in [
        ("not JSON", "{\"v\":1,\"rows\":[".to_owned()),
        ("a list", "[]".to_owned()),
        ("a row that is no object", format!("{{\"v\":1,\"rows\":[{good},7]}}")),
        ("an item that is no object", format!("{{\"v\":1,\"rows\":[{good},{{\"id\":1,\"a\":\"DELETE\",\"items\":[\"x\"]}}]}}")),
        ("a row with no number", format!("{{\"v\":1,\"rows\":[{good},{{\"a\":\"DELETE\",\"items\":[{{\"id\":\"{}\",\"s\":\"QUEUED\"}}]}}]}}", id(2))),
        ("a tombstone that is no two numbers", format!("{{\"v\":1,\"rows\":[{good},{{\"id\":2,\"a\":\"PUT_BACK\",\"items\":[{{\"id\":\"{}\",\"s\":\"QUEUED\",\"seen\":[\"1\",2]}}]}}]}}", id(2))),
    ] {
        f.write("stamp-a", &json);
        assert!(f.queue().rows().unwrap().is_empty(), "{what}: a lost request deletes nothing");
    }
    f.write("stamp-a", &format!("{{\"v\":1,\"rows\":[{good}]}}"));
    assert_eq!(f.queue().rows().unwrap().len(), 1);
    // A file that cannot be read now is not an empty queue: the question fails.
    f.keep.broken.store(true, Ordering::SeqCst);
    assert!(f.queue().add(RemovalAction::Remove, 0, vec![item(5)], 1).is_err());
}

#[test]
fn every_change_is_one_step_on_the_file_as_it_is_now() {
    let f = Files::new();
    let (screen, run) = (f.queue(), f.queue());
    let row = screen.add(RemovalAction::Remove, 30, vec![item(1), item(2), item(3)], 100).unwrap().unwrap();
    assert!(f.keep.get(NAME).is_some(), "durable before it returns");
    assert_eq!(run.rows().unwrap(), vec![row.clone()], "a second object over the file reads what the first saved");
    // A request for an id that waits is refused, and says which.
    assert!(screen.add(RemovalAction::PutBack, 0, vec![item(9), item(2)], 100).unwrap().is_none());
    assert_eq!(screen.asked(&[id(9), id(2), id(1), id(2)]).unwrap(), [id(2), id(1)]);
    assert_eq!(run.rows().unwrap().len(), 1, "nothing of the refused request was saved");
    // A claim is the run's, and only of an id that is still queued in that row.
    assert!(run.claim(row.row_id, &id(1), Some(&t(1, 5, 6))).unwrap());
    assert!(!run.claim(row.row_id + 1, &id(1), None).unwrap() && !run.claim(row.row_id, &id(8), None).unwrap());
    assert_eq!(screen.cancel(row.row_id).unwrap(), 2, "a cancel takes what nothing was begun for, and no more");
    assert!(!run.claim(row.row_id, &id(2), Some(&t(2, 5, 6))).unwrap(), "an id a cancel took out is not written");
    assert_eq!(run.rows().unwrap()[0].items.iter().map(|i| i.id.clone()).collect::<Vec<_>>(), [id(1)]);
    assert_eq!(screen.cancel(row.row_id).unwrap(), 0);
    // Marked, then settled: the row goes with its last id, and the file with its last row.
    run.settle(&[(row.row_id, id(1)), (row.row_id, id(7))], &[]).unwrap();
    assert_eq!(run.rows().unwrap()[0].items[0].step, RemovalStep::Marked);
    assert!(!run.claim(row.row_id, &id(1), None).unwrap(), "a marked id is not claimed again");
    run.settle(&[], &[(row.row_id + 5, id(1))]).unwrap();
    assert_eq!(run.rows().unwrap().len(), 1, "a settle names its row");
    run.settle(&[], &[(row.row_id, id(1))]).unwrap();
    assert!(run.rows().unwrap().is_empty() && f.keep.get(NAME).is_none());
    // A put back that was begun and wrote nothing is a cancel's again.
    let back = screen.add(RemovalAction::PutBack, 0, vec![RemovalItem::new(&id(4), Some(t(4, 1, 2)), false)], 100).unwrap().unwrap();
    assert!(run.claim(back.row_id, &id(4), None).unwrap());
    assert_eq!(screen.cancel(back.row_id).unwrap(), 0);
    run.release(back.row_id, &id(4)).unwrap();
    assert_eq!(screen.cancel(back.row_id).unwrap(), 1);
}

/// A store whose reads fail while `fails` is set (a disk that gives an error, not "no such file"); the rest is the store's.
struct Unreadable {
    inner: Arc<MemStore>,
    fails: AtomicBool,
}

impl Store for Unreadable {
    fn read(&self, name: String) -> Result<Option<Vec<u8>>, PortError> {
        if self.fails.load(Ordering::SeqCst) {
            return Err(PortError::Failed { what: "read".to_owned() });
        }
        self.inner.read(name)
    }
    fn read_range(&self, name: String, offset: u64, len: u64) -> Result<Option<Vec<u8>>, PortError> {
        self.inner.read_range(name, offset, len)
    }
    fn replace(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError> {
        self.inner.replace(name, bytes)
    }
    fn append(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError> {
        self.inner.append(name, bytes)
    }
    fn delete(&self, name: String) -> Result<(), PortError> {
        self.inner.delete(name)
    }
    fn list(&self, prefix: String) -> Result<Vec<gcb_engine::ports::StoreEntry>, PortError> {
        self.inner.list(prefix)
    }
    fn touch(&self, name: String) -> Result<(), PortError> {
        self.inner.touch(name)
    }
    fn free_bytes(&self) -> u64 {
        self.inner.free_bytes()
    }
    fn locate(&self, name: String) -> Option<String> {
        self.inner.locate(name)
    }
}

#[test]
fn a_queue_file_that_cannot_be_read_is_not_an_empty_queue() {
    let f = Files::new();
    let keep = Arc::new(Unreadable { inner: f.keep.clone(), fails: AtomicBool::new(false) });
    let queue = RemovalQueue::new(keep.clone() as Arc<dyn Store>, NAME, f.keys.clone(), Arc::new(SeqRng::default()), "stamp-a");
    let back = queue.add(RemovalAction::PutBack, 0, vec![RemovalItem::new(&id(4), Some(t(4, 1, 2)), false)], 100).unwrap().unwrap();
    let saved = f.keep.get(NAME).unwrap();
    keep.fails.store(true, Ordering::SeqCst);
    // No question is answered from a queue that was not read, and no change is written over the one that waits.
    assert!(queue.rows().is_err() && queue.asked(&[id(4)]).is_err());
    assert!(queue.add(RemovalAction::Remove, 30, vec![item(1)], 100).is_err(), "a request would save a queue without the put back");
    assert!(queue.cancel(back.row_id).is_err() && queue.claim(back.row_id, &id(4), None).is_err());
    assert!(queue.release(back.row_id, &id(4)).is_err() && queue.settle(&[], &[(back.row_id, id(4))]).is_err());
    assert_eq!(f.keep.get(NAME).unwrap(), saved, "the file is as it was");
    keep.fails.store(false, Ordering::SeqCst);
    assert_eq!(queue.rows().unwrap(), vec![back]);
}

#[test]
fn a_rows_number_is_never_one_an_earlier_row_had() {
    let f = Files::new();
    let q = f.queue();
    let first = q.add(RemovalAction::Remove, 0, vec![item(1)], 1_000).unwrap().unwrap();
    assert!(first.row_id >= 1_000, "not before the phone's time");
    assert_eq!(q.cancel(first.row_id).unwrap(), 1);
    assert!(f.keep.get(NAME).is_none());
    // The file is gone, and the phone's clock went back: the number still goes on.
    let second = q.add(RemovalAction::Remove, 0, vec![item(1)], 10).unwrap().unwrap();
    assert!(second.row_id > first.row_id);
    // Another place's queue in the same process never gives a number this one gave.
    let other = Files::new().queue().add(RemovalAction::Remove, 0, vec![item(1)], 10).unwrap().unwrap();
    assert!(other.row_id > second.row_id);
}

// ------------------------------------------------------------------------------------------------------------ the records

#[test]
fn the_records_are_spelled_as_kotlin_spells_them_and_are_this_places_only() {
    let f = Files::new();
    let r = f.records();
    r.put_back(&id(5), true).unwrap();
    let found = |erased: &[String], kept: &[Tombstone], cannot: bool| (erased.to_vec(), kept.iter().map(|t| (t.id.clone(), t.clone())).collect::<BTreeMap<_, _>>(), cannot);
    let (erased, kept, cannot) = found(&[id(1)], &[t(2, 10, 20)], true);
    let still: HashMap<String, Tombstone> = [t(1, 1, 1), t(2, 10, 20)].into_iter().map(|t| (t.id.clone(), t)).collect();
    r.record(&Found { erased: &erased, kept: &kept, cannot_erase: cannot }, &still, "key-a").unwrap();
    assert_eq!(f.records_text(), format!("{{\"kept\":[[\"{}\",10,20]],\"erased\":[\"{}\"],\"putBacks\":[\"{}\"],\"cannotErase\":\"key-a\",\"stamp\":\"stamp-a\"}}", id(2), id(1), id(5)));
    // Read again by a new object: the same facts.
    let again = f.records();
    assert_eq!(again.kept_under(&id(2)).unwrap(), Some(t(2, 10, 20)));
    assert_eq!(again.kept_under(&id(1)).unwrap(), None);
    assert_eq!(again.erased().unwrap(), BTreeSet::from([id(1)]));
    assert_eq!(again.put_backs().unwrap(), [id(5)]);
    assert!(again.cannot_erase("key-a").unwrap() && !again.cannot_erase("key-b").unwrap() && !again.cannot_erase("").unwrap());
    // Another place or key: nothing of it.
    let other = RemovalState::new(Some(f.keep.clone() as Arc<dyn Store>), RECORDS, Some("stamp-b".to_owned()));
    assert!(other.erased().unwrap().is_empty() && other.put_backs().unwrap().is_empty() && other.kept_under(&id(2)).unwrap().is_none() && !other.cannot_erase("key-a").unwrap());
    // A file Kotlin wrote, with ids that are none and fields this build does not know.
    let text = format!("{{\"kept\":[[\"{}\",3,4],[\"nope\",1,2]],\"erased\":[\"{}\",\"x\"],\"putBacks\":[\"{}\",\"../k\"],\"cannotErase\":\"\",\"stamp\":\"stamp-a\",\"later\":[1]}}", id(7), id(8), id(9));
    f.keep.replace(RECORDS.to_owned(), text.into_bytes()).unwrap();
    let read = f.records();
    assert_eq!((read.kept_under(&id(7)).unwrap(), read.erased().unwrap(), read.put_backs().unwrap()), (Some(t(7, 3, 4)), BTreeSet::from([id(8)]), vec![id(9)]));
    assert!(!read.cannot_erase("").unwrap());
    // A file that does not parse holds nothing, whatever of it did: a lost record means an id is asked about once more.
    for bad in ["{".to_owned(), "[]".to_owned(), format!("{{\"kept\":[7],\"erased\":[\"{}\"],\"stamp\":\"stamp-a\"}}", id(8)), format!("{{\"erased\":[\"{}\",5],\"stamp\":\"stamp-a\"}}", id(8))] {
        f.keep.replace(RECORDS.to_owned(), bad.clone().into_bytes()).unwrap();
        let read = f.records();
        assert!(read.erased().unwrap().is_empty() && read.put_backs().unwrap().is_empty(), "{bad}");
    }
}

#[test]
fn what_a_purge_found_voids_what_is_no_longer_so() {
    let f = Files::new();
    let r = f.records();
    let none = BTreeMap::new();
    let map = |ts: &[Tombstone]| ts.iter().map(|t| (t.id.clone(), t.clone())).collect::<HashMap<_, _>>();
    let kept: BTreeMap<String, Tombstone> = [t(1, 10, 20), t(2, 10, 20), t(3, 10, 20)].into_iter().map(|t| (t.id.clone(), t)).collect();
    r.record(&Found { erased: &[id(4), id(5)], kept: &kept, cannot_erase: true }, &map(&[t(1, 10, 20), t(2, 10, 20), t(3, 10, 20), t(4, 1, 1), t(5, 1, 1)]), "key-a").unwrap();
    // Next purge: 1 is live again, 2 is under another tombstone, 3 was erased now, 4 is live again (uploaded anew), 5 stays.
    r.record(&Found { erased: &[id(3)], kept: &none, cannot_erase: false }, &map(&[t(2, 11, 20), t(3, 10, 20), t(5, 1, 1)]), "key-a").unwrap();
    let read = f.records();
    assert_eq!((read.kept_under(&id(1)).unwrap(), read.kept_under(&id(2)).unwrap(), read.kept_under(&id(3)).unwrap()), (None, None, None));
    assert_eq!(read.erased().unwrap(), BTreeSet::from([id(3), id(5)]));
    assert!(!read.cannot_erase("key-a").unwrap(), "cleared by a purge that could erase");
    // A put back is on record once, leaves once, and the file is written only when it changed.
    r.put_back(&id(6), true).unwrap();
    let saved = f.records_text();
    f.keep.broken.store(true, Ordering::SeqCst);
    assert!(r.put_back(&id(6), true).is_ok() && r.put_back(&id(7), false).is_ok(), "nothing changed, nothing written");
    assert!(r.put_back(&id(7), true).is_err());
    f.keep.broken.store(false, Ordering::SeqCst);
    assert_eq!(f.records_text(), saved);
    // A holder reads the file again only when told to: what another writer's run left is seen after `reopen`.
    let kept_writer = f.records();
    assert_eq!(kept_writer.put_backs().unwrap(), [id(6)]);
    f.records().put_back(&id(6), false).unwrap();
    assert_eq!(kept_writer.put_backs().unwrap(), [id(6)]);
    kept_writer.reopen();
    assert!(kept_writer.put_backs().unwrap().is_empty());
}

// ------------------------------------------------------------------------------------------------------------ the names

#[test]
fn a_places_two_files_are_named_as_kotlin_names_them() {
    // The first 16 hex characters of the SHA-256 of the target id are the place's tag.
    let target = "cloud:s3.example/photos/";
    let tag = &gcb_core::hash::sha256_hex(target.as_bytes())[..16];
    assert_eq!(files::removal_queue(target), format!("cloud-removals-{tag}.json"));
    assert_eq!(files::removal_records(target), format!("cloud-removed-{tag}.json"));
    assert_ne!(files::removal_queue(target), files::removal_queue("cloud:s3.example/photos/elsewhere/"));
    // Pinned: a renamed file is a request lost without a word.
    assert_eq!((files::removal_queue("cloud:h/b/"), files::removal_records("cloud:h/b/")), ("cloud-removals-02842c7280588612.json".to_owned(), "cloud-removed-02842c7280588612.json".to_owned()));
    for yes in ["cloud-removals.json", "cloud-removed.json", "cloud-removals.json.tmp", "cloud-removals-0123456789abcdef.json", "cloud-removed-0123456789abcdef.json.tmp"] {
        assert!(files::is_removal_file(yes), "{yes}");
    }
    for no in ["cloud-removals", "cloud-removals-0123456789abcde.json", "cloud-removals-0123456789ABCDEF.json", "cloud-removals-0123456789abcdef0.json", "cloud-removed.json.bak", "cloud-restore.json", "cloud-state.json", "cloud-index.journal", "cloud-secrets.bin", "xcloud-removed.json", "cloud-removed-.json"] {
        assert!(!files::is_removal_file(no), "{no}");
    }
}

// ------------------------------------------------------------------------------------------------------------ the repository

struct Kit {
    rig: Rig,
    repo: Arc<Repository>,
    here: Destination,
    there: Destination,
}

impl Kit {
    fn new() -> Kit {
        let rig = Rig::new(&MemBucket::new("s3.example", "photos"));
        let repo = Repository::new(rig.host.clone(), rig.spot.clone());
        let here = rig.spot.0.lock().unwrap().clone().unwrap();
        let there = Destination { prefix: "elsewhere/".to_owned(), ..here.clone() };
        Kit { rig, repo, here, there }
    }

    /// The place in use is `to`, with the same key (the secrets are kept for one place at a time).
    fn use_place(&self, to: &Destination) {
        *self.rig.spot.0.lock().unwrap() = Some(to.clone());
        let access = AccessKeys { key_id: format!("{}-{}", "KEYID", 7), sk: String::from("application-key").into() };
        CloudSecrets::new(self.rig.keep.clone(), self.rig.wrap.clone()).save(&access, &CloudCode::of_secret(&code_of(4)), &master_of(9), &to.target_id()).unwrap();
    }

    fn removals(&self) -> Removals {
        self.repo.removals(Arc::new(MemoryLedger::new()) as Arc<dyn Ledger>, Arc::new(NoSettled), Cancel::new()).expect("a writer for this place")
    }

    fn waiting(&self) -> Vec<String> {
        self.removals().pending().unwrap().iter().flat_map(|r| r.items.iter().map(|i| i.id.clone())).collect()
    }

    fn ask(&self, n: u8, hold: u32) {
        assert!(matches!(self.removals().request(&[id(n)], RemovalMode::Remove { hold_days: hold }, &HashMap::new()), gcb_engine::removals::writer::Asked::Queued { .. }));
    }

    fn kept(&self) -> Vec<String> {
        self.rig.keep.names().into_iter().filter(|n| n.starts_with("cloud-remov")).collect()
    }
}

struct NoPhone;

impl PhoneSide for NoPhone {
    fn sees_everything(&self) -> bool {
        true
    }
    fn reads_originals(&self) -> bool {
        true
    }
    fn library(&self) -> Result<Vec<gcb_engine::ports::BackupSource>, PortError> {
        Ok(Vec::new())
    }
    fn same_size(&self, _: u64) -> Result<Vec<gcb_engine::ports::PhoneRow>, PortError> {
        Ok(Vec::new())
    }
    fn row(&self, _: gcb_engine::ports::PhoneRow) -> Result<Option<gcb_engine::ports::PhoneRow>, PortError> {
        Ok(None)
    }
    fn hash(&self, _: gcb_engine::ports::PhoneRow, _: gcb_engine::ports::View) -> Result<gcb_engine::entry::Fingerprint, PortError> {
        Err(PortError::Gone)
    }
}

#[test]
fn using_another_place_and_coming_back_keeps_what_waited_for_the_first() {
    let k = Kit::new();
    k.use_place(&k.here);
    k.ask(1, 30);
    // Another place is used for a while, with requests of its own, and nothing was forgotten in between.
    k.use_place(&k.there);
    assert!(k.waiting().is_empty(), "a request never follows a change of place");
    k.ask(2, 7);
    assert_eq!(k.waiting(), [id(2)]);
    k.use_place(&k.here);
    assert_eq!(k.waiting(), [id(1)], "the first place's request is still there");
    k.use_place(&k.there);
    assert_eq!(k.waiting(), [id(2)]);
    assert_eq!(k.kept(), { let mut n = vec![files::removal_queue(&k.here.target_id()), files::removal_queue(&k.there.target_id())]; n.sort(); n });
    assert_eq!(k.rig.bucket.requests().len(), 0, "and none of it reached a bucket");
}

#[test]
fn a_forget_takes_the_requests_and_the_records_of_its_place_and_no_others() {
    let k = Kit::new();
    k.use_place(&k.there);
    k.ask(2, 7);
    k.use_place(&k.here);
    k.ask(1, 30);
    k.rig.keep.replace(files::removal_records(&k.here.target_id()), b"{}".to_vec()).unwrap();
    k.rig.keep.replace(files::removal_records(&k.there.target_id()), b"{}".to_vec()).unwrap();
    assert_eq!(k.kept().len(), 4, "a queue and the records for each place: {:?}", k.kept());
    k.repo.forget_local(Arc::new(NoPhone));
    // The same place set up again with the same key: nothing of the old queue comes back.
    k.use_place(&k.here);
    assert!(k.waiting().is_empty());
    assert_eq!(k.kept(), { let mut n = vec![files::removal_queue(&k.there.target_id()), files::removal_records(&k.there.target_id())]; n.sort(); n }, "only the other place's files are left");
    k.use_place(&k.there);
    assert_eq!(k.waiting(), [id(2)], "and the other place's request is still its own");
    // With no place in use, every place's go, and the names of a build before the files were kept for each place.
    k.rig.keep.replace("cloud-removals.json".to_owned(), vec![1]).unwrap();
    k.rig.keep.replace("cloud-removed.json.tmp".to_owned(), vec![1]).unwrap();
    k.rig.keep.replace("cloud-removals-note.txt".to_owned(), vec![1]).unwrap();
    *k.rig.spot.0.lock().unwrap() = None;
    k.repo.forget_local(Arc::new(NoPhone));
    assert_eq!(k.kept(), ["cloud-removals-note.txt"]);
}

#[test]
fn what_waits_is_read_without_a_request_and_is_not_known_when_nothing_can_start() {
    let k = Kit::new();
    assert_eq!(k.repo.waiting(), None, "no secrets: not known");
    assert!(matches!(k.repo.removals(Arc::new(MemoryLedger::new()), Arc::new(NoSettled), Cancel::new()), Err(CloudWhy::NoSecrets)));
    k.use_place(&k.here);
    assert_eq!(k.repo.waiting(), Some(Waiting::default()));
    k.ask(1, 30);
    let seen = HashMap::from([(id(2), t(2, 5, 6))]);
    k.removals().request(&[id(2)], RemovalMode::PutBack, &seen);
    k.removals().request(&[id(3)], RemovalMode::EraseNow, &HashMap::from([(id(3), t(3, 5, 6))]));
    let w = k.repo.waiting().unwrap();
    assert_eq!(w.leaving, BTreeSet::from([id(1), id(3)]));
    assert_eq!(w.coming_back, BTreeSet::from([id(2)]));
    assert!(w.begun.is_empty(), "nothing was started on");
    assert_eq!(k.rig.bucket.requests().len(), 0, "it opens no door");
    let before = k.rig.keep.names();
    // What a run has started on is said so: its line recorded, its put back begun, or marked.
    let keys = Arc::new(RunKeys::new(&master_of(9)));
    let queue = RemovalQueue::new(k.rig.keep.clone() as Arc<dyn Store>, &files::removal_queue(&k.here.target_id()), keys.clone(), Arc::new(SeqRng::default()), &keys.cloud.stamp(&k.here.target_id()));
    let rows = queue.rows().unwrap();
    assert!(queue.claim(rows[0].row_id, &id(1), Some(&t(1, 8, 9))).unwrap() && queue.claim(rows[1].row_id, &id(2), None).unwrap());
    assert_eq!(k.repo.waiting().unwrap().begun, BTreeSet::from([id(1), id(2)]));
    queue.settle(&[(rows[2].row_id, id(3))], &[]).unwrap();
    assert_eq!(k.repo.waiting().unwrap().begun, BTreeSet::from([id(1), id(2), id(3)]));
    assert_eq!(k.rig.keep.names(), before, "and it writes no file");
    // Consent taken back, or another place's secrets: not known.
    k.rig.consent.0.store(false, Ordering::SeqCst);
    assert_eq!(k.repo.waiting(), None);
    assert!(matches!(k.repo.removals(Arc::new(MemoryLedger::new()), Arc::new(NoSettled), Cancel::new()), Err(CloudWhy::NotAllowed)));
    k.rig.consent.0.store(true, Ordering::SeqCst);
    *k.rig.spot.0.lock().unwrap() = Some(k.there.clone());
    assert_eq!(k.repo.waiting(), None);
    // A place the host may not reach has no writer.
    k.use_place(&k.there);
    k.rig.doors.refuse.store(true, Ordering::SeqCst);
    assert!(matches!(k.repo.removals(Arc::new(MemoryLedger::new()), Arc::new(NoSettled), Cancel::new()), Err(CloudWhy::WrongEndpoint)));
}

/// The repository's writer takes the process's one run flag, the one a backup and a restore take.
#[test]
fn the_repositorys_writer_runs_under_the_process_run_flag() {
    let k = Kit::new();
    k.use_place(&k.here);
    k.rig.bucket.put("repo.json", &repo::repo_json(&code_of(4)));
    k.rig.bucket.put("k", &repo::wrap_master(&code_of(4), &master_of(9)).unwrap());
    let guard = loop {
        // Another test of this process may hold the flag for a moment.
        if let Some(g) = k.repo.try_enter_run() {
            break g;
        }
        std::thread::yield_now();
    };
    let from = k.rig.bucket.requests().len();
    assert_eq!(k.removals().run(true, &|| false).unwrap().end, gcb_engine::removals::writer::RemovalEnd::Busy);
    assert_eq!(k.rig.bucket.requests().len(), from, "beside a run of the engine nothing is read");
    guard.leave();
}
