//! The durable queue (Kotlin RestoreQueueTest, design 2 and 4): ids, steps, addresses and byte counts and nothing else;
//! whole on every save, bound to its destination, in the bytes Android's org.json writes.

mod common;

use common::s5::id;
use gcb_engine::error::{CloudWhy, RestoreStatus};
use gcb_engine::restore::queue::RestoreWhy;
use gcb_engine::ports::{PortError, Store, StoreEntry};
use gcb_engine::restore::queue::{QueueData, QueueError, QueuedItem, RestoreQueueFile, Shown, Step, FILE_NAME};
use gcb_engine::testkit::MemStore;
use std::collections::HashMap;
use std::sync::mpsc;
use std::sync::{Arc, Mutex};
use std::time::Duration;

const ROW: &str = "content://media/external_primary/images/media/";

fn stamp() -> String {
    "a".repeat(32)
}

fn queue(keep: &Arc<MemStore>) -> RestoreQueueFile {
    RestoreQueueFile::new(keep.clone(), Some(stamp()))
}

fn keyless(keep: &Arc<MemStore>) -> RestoreQueueFile {
    RestoreQueueFile::new(keep.clone(), None)
}

fn items(list: &[(u32, u64)]) -> Vec<(String, u64)> {
    list.iter().map(|(n, s)| (id(*n), *s)).collect()
}

fn text(keep: &MemStore) -> String {
    String::from_utf8(keep.get(FILE_NAME).expect("a queue file")).unwrap()
}

#[test]
fn a_queue_is_saved_whole_and_read_back_as_it_was() {
    let keep = Arc::new(MemStore::new());
    let q = queue(&keep);
    let data = q.begin(&items(&[(1, 100), (2, 2000), (1, 100)]), true).unwrap().unwrap();
    assert_eq!(data.items.iter().map(|i| i.id.clone()).collect::<Vec<_>>(), vec![id(1), id(2)], "an id named twice is queued once");
    let mut next = data.clone();
    next.status = RestoreStatus::NoRoom;
    next.need_bytes = 640;
    next.refused = Some(CloudWhy::NotAllowed);
    next.orphans = vec![format!("{ROW}7")];
    next.items[0] = QueuedItem { step: Step::Writing, uri: Some(format!("{ROW}8")), done: 50, ..data.items[0].clone() };
    next.items[1] = QueuedItem { step: Step::Failed, why: Some(RestoreWhy::Damaged), ..data.items[1].clone() };
    q.save(&next).unwrap();
    assert_eq!(queue(&keep).load(), Some(next.clone()));
    // A published item keeps the row as its publish showed it (id, size, modified time; no name).
    let mut shown = next.clone();
    shown.items[0] = QueuedItem { step: Step::Published, done: 100, shown: Some(Shown { media_id: 812, size_bytes: 100, modified_ms: 1_700_000_001_000 }), ..next.items[0].clone() };
    q.save(&shown).unwrap();
    assert_eq!(queue(&keep).load(), Some(shown));
    // The state counts what is done and what is written, nothing more.
    let state = next.state();
    assert_eq!(state.total, 2);
    assert_eq!(state.failed, HashMap::from([(RestoreWhy::Damaged, 1)]));
    assert_eq!(state.failed_ids, vec![id(2)]);
    assert_eq!(state.bytes_total, 2100);
    assert_eq!(state.bytes_done, 2050, "the written part of the file being restored, and the failed one looked at");
    assert_eq!(state.need_bytes, 640);
    assert!(state.allow_metered);
}

#[test]
fn a_date_not_kept_is_saved_with_its_item_and_counted_only_for_a_restored_one() {
    let keep = Arc::new(MemStore::new());
    let q = queue(&keep);
    let data = q.begin(&items(&[(1, 10), (2, 20), (3, 30)]), false).unwrap().unwrap();
    let mut next = data.clone();
    next.items[0] = QueuedItem { step: Step::Restored, date_lost: true, ..data.items[0].clone() };
    next.items[1] = QueuedItem { step: Step::Restored, ..data.items[1].clone() };
    next.items[2] = QueuedItem { step: Step::Writing, uri: Some(format!("{ROW}8")), done: 30, date_lost: true, ..data.items[2].clone() };
    q.save(&next).unwrap();
    assert_eq!(queue(&keep).load(), Some(next.clone()));
    assert_eq!(next.state().dates_not_kept, 1, "a file not shown yet is not counted");
    assert!(!text(&keep).contains("\"dl\":false"), "written only when true");
    // Try again queues a failed item afresh: nothing of its last try is kept.
    let mut failed = next.clone();
    failed.items[2] = QueuedItem { step: Step::Failed, why: Some(RestoreWhy::NotWritten), uri: None, done: 0, ..next.items[2].clone() };
    q.save(&failed).unwrap();
    assert!(!q.retry_failed().unwrap().unwrap().items[2].date_lost);
}

/// A store whose writes all fail, as a kill or a full phone in the middle of a save.
struct Refusing(Arc<MemStore>);

impl Store for Refusing {
    fn read(&self, name: String) -> Result<Option<Vec<u8>>, PortError> {
        self.0.read(name)
    }
    fn read_range(&self, name: String, offset: u64, len: u64) -> Result<Option<Vec<u8>>, PortError> {
        self.0.read_range(name, offset, len)
    }
    fn replace(&self, _: String, _: Vec<u8>) -> Result<(), PortError> {
        Err(PortError::Full)
    }
    fn append(&self, _: String, _: Vec<u8>) -> Result<(), PortError> {
        Err(PortError::Full)
    }
    fn delete(&self, name: String) -> Result<(), PortError> {
        self.0.delete(name)
    }
    fn list(&self, prefix: String) -> Result<Vec<StoreEntry>, PortError> {
        self.0.list(prefix)
    }
    fn touch(&self, name: String) -> Result<(), PortError> {
        self.0.touch(name)
    }
    fn free_bytes(&self) -> u64 {
        0
    }
    fn locate(&self, _: String) -> Option<String> {
        None
    }
}

#[test]
fn the_file_holds_no_name_and_a_save_that_fails_leaves_the_queue_before() {
    let keep = Arc::new(MemStore::new());
    let q = queue(&keep);
    let first = q.begin(&items(&[(1, 100)]), false).unwrap().unwrap();
    let t = text(&keep);
    for word in ["IMG", "DCIM", "jpg", "image/"] {
        assert!(!t.contains(word), "{word}");
    }
    let dying = RestoreQueueFile::new(Arc::new(Refusing(keep.clone())), Some(stamp()));
    let mut done = first.clone();
    done.items[0].step = Step::Restored;
    assert_eq!(dying.save(&done), Err(QueueError::Port(PortError::Full)));
    assert_eq!(queue(&keep).load(), Some(first), "the queue as it was before the save that failed");
}

#[test]
fn a_queue_of_another_destination_or_not_whole_is_no_queue() {
    let keep = Arc::new(MemStore::new());
    queue(&keep).begin(&items(&[(1, 100)]), false).unwrap();
    assert_eq!(RestoreQueueFile::new(keep.clone(), Some("b".repeat(32))).load(), None, "another bucket, folder or key");
    let t = text(&keep);
    keep.replace(FILE_NAME.into(), t.as_bytes()[..t.len() - 5].to_vec()).unwrap();
    assert_eq!(queue(&keep).load(), None);
    let s = stamp();
    keep.replace(FILE_NAME.into(), format!(r#"{{"v":1,"stamp":"{s}","status":"GOING","items":[{{"id":"nothex","s":1,"step":"WAITING","done":0}}]}}"#).into_bytes()).unwrap();
    assert_eq!(queue(&keep).load(), None);
    keep.replace(FILE_NAME.into(), format!(r#"{{"v":2,"stamp":"{s}","status":"GOING","items":[]}}"#).into_bytes()).unwrap();
    assert_eq!(queue(&keep).load(), None, "a newer queue is not read as this one");
    keep.replace(FILE_NAME.into(), format!(r#"{{"v":1,"stamp":"{s}","status":"GOING","items":[{{"id":"{}","s":5,"step":"WAITING","done":6}}]}}"#, id(1)).into_bytes()).unwrap();
    assert_eq!(queue(&keep).load(), None, "more done than the file holds");
}

#[test]
fn a_queue_that_has_not_ended_is_not_replaced_and_try_again_queues_the_failed_only() {
    let keep = Arc::new(MemStore::new());
    let q = queue(&keep);
    let data = q.begin(&items(&[(1, 10), (2, 20), (3, 30)]), false).unwrap().unwrap();
    assert_eq!(q.begin(&items(&[(4, 1)]), false).unwrap(), None, "a restore is queued already");
    assert_eq!(q.stop().unwrap().unwrap().status, RestoreStatus::Stopped);
    assert_eq!(q.continue_now().unwrap().unwrap().status, RestoreStatus::Going);
    let mut done = data.clone();
    done.status = RestoreStatus::Done;
    done.items = vec![
        QueuedItem { step: Step::Restored, ..data.items[0].clone() },
        QueuedItem { step: Step::Failed, why: Some(RestoreWhy::Missing), ..data.items[1].clone() },
        QueuedItem { step: Step::Failed, why: Some(RestoreWhy::Damaged), uri: Some(format!("{ROW}1")), ..data.items[2].clone() },
    ];
    q.save(&done).unwrap();
    assert_eq!(q.stop().unwrap().unwrap().status, RestoreStatus::Done, "a finished queue stays finished");
    let again = q.retry_failed().unwrap().unwrap();
    assert_eq!(again.status, RestoreStatus::Going);
    assert_eq!(again.items.iter().map(|i| i.step).collect::<Vec<_>>(), vec![Step::Restored, Step::Waiting, Step::Waiting]);
    assert!(again.items.iter().all(|i| i.why.is_none()));
    assert_eq!(again.orphans, vec![format!("{ROW}1")], "a hidden row a failure left is deleted by the next run");
    // A finished queue makes room for a new one.
    q.save(&QueueData { status: RestoreStatus::Done, ..again }).unwrap();
    assert_eq!(q.begin(&items(&[(4, 1)]), false).unwrap().unwrap().items.iter().map(|i| i.id.clone()).collect::<Vec<_>>(), vec![id(4)]);
    q.delete().unwrap();
    assert_eq!(q.load(), None);
}

#[test]
fn the_keyless_view_changes_any_queue_keeps_its_stamp_and_never_begins_one() {
    let keep = Arc::new(MemStore::new());
    let q = queue(&keep);
    let data = q.begin(&items(&[(1, 10), (2, 20)]), true).unwrap().unwrap();
    let mut writing = data.clone();
    writing.items[0] = QueuedItem { step: Step::Writing, uri: Some(format!("{ROW}5")), done: 4, ..data.items[0].clone() };
    writing.orphans = vec!["content://media/external_primary/video/media/6".to_owned()];
    q.save(&writing).unwrap();
    let k = keyless(&keep);
    assert_eq!(k.load().unwrap().status, RestoreStatus::Going);
    assert_eq!(k.uris(), vec![format!("{ROW}5"), "content://media/external_primary/video/media/6".to_owned()]);
    // A pause changes only a queue that is going, and keeps the stamp: the stamped queue reads it back.
    assert_eq!(k.pause(RestoreStatus::PausedSystem, None).unwrap().unwrap().status, RestoreStatus::PausedSystem);
    assert_eq!(queue(&keep).load().unwrap().status, RestoreStatus::PausedSystem);
    assert_eq!(k.pause(RestoreStatus::CannotTell, None).unwrap().unwrap().status, RestoreStatus::PausedSystem, "a paused queue is not paused again with another reason");
    assert_eq!(k.continue_now().unwrap().unwrap().status, RestoreStatus::Going);
    let refused = k.pause(RestoreStatus::Refused, Some(CloudWhy::NotAllowed)).unwrap().unwrap();
    assert_eq!(refused.refused, Some(CloudWhy::NotAllowed));
    assert_eq!(queue(&keep).load().unwrap().state().refused, Some(CloudWhy::NotAllowed));
    k.continue_now().unwrap();
    assert_eq!(k.pause(RestoreStatus::PausedNetwork, Some(CloudWhy::NotAllowed)).unwrap().unwrap().refused, None, "a reason goes only with a refusal");
    assert_eq!(k.stop().unwrap().unwrap().status, RestoreStatus::Stopped);
    assert_eq!(RestoreQueueFile::new(keep.clone(), Some("b".repeat(32))).load(), None, "another destination's queue is still not this one's");
    assert!(text(&keep).contains(&format!("\"stamp\":\"{}\"", stamp())));
    assert_eq!(k.begin(&items(&[(3, 1)]), false), Err(QueueError::NoStamp), "a queue is begun only for a destination");
    k.delete().unwrap();
    assert_eq!(queue(&keep).load(), None);
    assert!(k.uris().is_empty());
    assert_eq!(k.pause(RestoreStatus::PausedSystem, None).unwrap(), None, "nothing to change once it is gone");
}

/// A store whose writes wait for a go, so a test holds a save half way.
struct Held {
    inner: Arc<MemStore>,
    entered: Mutex<Option<mpsc::Sender<()>>>,
    go: Mutex<Option<mpsc::Receiver<()>>>,
    events: Arc<Mutex<Vec<String>>>,
}

impl Store for Held {
    fn read(&self, name: String) -> Result<Option<Vec<u8>>, PortError> {
        self.inner.read(name)
    }
    fn read_range(&self, name: String, offset: u64, len: u64) -> Result<Option<Vec<u8>>, PortError> {
        self.inner.read_range(name, offset, len)
    }
    fn replace(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError> {
        let tell = self.entered.lock().unwrap().take();
        if let Some(t) = tell {
            self.events.lock().unwrap().push("worker in".into());
            t.send(()).unwrap();
            let go = self.go.lock().unwrap().take().unwrap();
            go.recv().unwrap();
            let r = self.inner.replace(name, bytes);
            self.events.lock().unwrap().push("worker out".into());
            return r;
        }
        self.events.lock().unwrap().push("card in".into());
        self.inner.replace(name, bytes)
    }
    fn append(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError> {
        self.inner.append(name, bytes)
    }
    fn delete(&self, name: String) -> Result<(), PortError> {
        self.inner.delete(name)
    }
    fn list(&self, prefix: String) -> Result<Vec<StoreEntry>, PortError> {
        self.inner.list(prefix)
    }
    fn touch(&self, name: String) -> Result<(), PortError> {
        self.inner.touch(name)
    }
    fn free_bytes(&self) -> u64 {
        u64::MAX
    }
    fn locate(&self, name: String) -> Option<String> {
        Some(format!("/data/keep/{name}"))
    }
}

/// Another store object of the same folder (the screen's, beside the worker's): the same addresses.
struct Card {
    inner: Arc<MemStore>,
    events: Arc<Mutex<Vec<String>>>,
}

impl Store for Card {
    fn read(&self, name: String) -> Result<Option<Vec<u8>>, PortError> {
        self.inner.read(name)
    }
    fn read_range(&self, name: String, offset: u64, len: u64) -> Result<Option<Vec<u8>>, PortError> {
        self.inner.read_range(name, offset, len)
    }
    fn replace(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError> {
        self.events.lock().unwrap().push("card in".into());
        self.inner.replace(name, bytes)
    }
    fn append(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError> {
        self.inner.append(name, bytes)
    }
    fn delete(&self, name: String) -> Result<(), PortError> {
        self.inner.delete(name)
    }
    fn list(&self, prefix: String) -> Result<Vec<StoreEntry>, PortError> {
        self.inner.list(prefix)
    }
    fn touch(&self, name: String) -> Result<(), PortError> {
        self.inner.touch(name)
    }
    fn free_bytes(&self) -> u64 {
        u64::MAX
    }
    fn locate(&self, name: String) -> Option<String> {
        Some(format!("/data/keep/{name}"))
    }
}

#[test]
fn two_queue_objects_of_one_file_never_interleave_a_look_and_a_save() {
    let inner = Arc::new(MemStore::new());
    queue(&inner).begin(&items(&[(1, 10)]), false).unwrap();
    let (in_tx, in_rx) = mpsc::channel();
    let (go_tx, go_rx) = mpsc::channel();
    let events = Arc::new(Mutex::new(Vec::new()));
    let store: Arc<dyn Store> = Arc::new(Held { inner: inner.clone(), entered: Mutex::new(Some(in_tx)), go: Mutex::new(Some(go_rx)), events: events.clone() });
    // The worker's queue holds the store (its save is slow); the card's Stop, on another object of the same store, waits.
    let worker = RestoreQueueFile::new(store, Some(stamp()));
    // Another store object of the same folder: the lock is the file's, not the object's.
    let card = RestoreQueueFile::new(Arc::new(Card { inner: inner.clone(), events: events.clone() }), None);
    let a = std::thread::spawn(move || worker.pause(RestoreStatus::PausedNetwork, None).unwrap());
    in_rx.recv().unwrap();
    let b = std::thread::spawn(move || card.stop().unwrap());
    std::thread::sleep(Duration::from_millis(300));
    assert_eq!(*events.lock().unwrap(), vec!["worker in".to_owned()], "the card's change waits for the worker's save");
    go_tx.send(()).unwrap();
    a.join().unwrap();
    b.join().unwrap();
    assert_eq!(*events.lock().unwrap(), vec!["worker in".to_owned(), "worker out".to_owned(), "card in".to_owned()]);
    assert_eq!(queue(&inner).load().unwrap().status, RestoreStatus::Stopped, "the card read what the worker saved");
}

#[test]
fn a_queue_that_was_removed_is_not_made_again_by_a_save() {
    let keep = Arc::new(MemStore::new());
    let q = queue(&keep);
    let data = q.begin(&items(&[(1, 10)]), false).unwrap().unwrap();
    q.delete().unwrap();
    for view in [queue(&keep), keyless(&keep)] {
        assert_eq!(view.save(&QueueData { status: RestoreStatus::Stopped, ..data.clone() }), Err(QueueError::Gone), "a removed queue must not be made again");
        assert!(keep.get(FILE_NAME).is_none());
    }
    assert_eq!(q.stop().unwrap(), None);
    assert_eq!(q.pause(RestoreStatus::PausedSystem, None).unwrap(), None);
    assert!(keep.get(FILE_NAME).is_none());
    assert_eq!(q.begin(&items(&[(2, 5)]), false).unwrap().unwrap().items[0].id, id(2), "a new restore still makes one");
    assert!(keep.get(FILE_NAME).is_some());
}

#[test]
fn a_queue_that_names_a_row_by_anything_but_a_media_store_uri_is_no_queue() {
    let keep = Arc::new(MemStore::new());
    let q = queue(&keep);
    let data = q.begin(&items(&[(1, 10), (2, 20), (3, 30)]), false).unwrap().unwrap();
    let good = QueueData {
        items: vec![
            QueuedItem { step: Step::Writing, uri: Some(format!("{ROW}5")), ..data.items[0].clone() },
            QueuedItem { step: Step::Published, uri: Some(format!("{ROW}6")), ..data.items[1].clone() },
            QueuedItem { step: Step::Failed, why: Some(RestoreWhy::Missing), ..data.items[2].clone() },
        ],
        orphans: vec![format!("{ROW}7")],
        ..data.clone()
    };
    q.save(&good).unwrap();
    assert_eq!(queue(&keep).load(), Some(good.clone()));
    let with = |n: usize, uri: Option<&str>| {
        let mut d = good.clone();
        d.items[n].uri = uri.map(str::to_owned);
        d
    };
    let bad = [
        ("another provider's row", with(0, Some("content://com.other.app/5"))),
        ("a file path", with(1, Some("file:///sdcard/DCIM/a.jpg"))),
        ("no row named", with(2, Some("content://media/"))),
        ("a row being written with no address", with(0, None)),
        ("a row shown with no address", with(1, None)),
        ("an orphan of another provider", QueueData { orphans: vec!["content://downloads/public/1".into()], ..good.clone() }),
    ];
    for (what, d) in bad {
        q.save(&d).unwrap();
        assert_eq!(queue(&keep).load(), None, "{what}");
        assert_eq!(keyless(&keep).load(), None, "{what}");
        q.delete().unwrap();
        q.begin(&items(&[(1, 10), (2, 20), (3, 30)]), false).unwrap();
    }
}

#[test]
fn the_bytes_are_what_androids_org_json_writes() {
    let keep = Arc::new(MemStore::new());
    let q = queue(&keep);
    let data = q.begin(&items(&[(1, 100), (2, 7)]), true).unwrap().unwrap();
    let s = stamp();
    let (a, b) = (id(1), id(2));
    assert_eq!(
        text(&keep),
        format!(r#"{{"v":1,"stamp":"{s}","status":"GOING","metered":true,"need":0,"orphans":[],"items":[{{"id":"{a}","s":100,"step":"WAITING","done":0}},{{"id":"{b}","s":7,"step":"WAITING","done":0}}]}}"#)
    );
    let next = QueueData {
        status: RestoreStatus::Refused,
        refused: Some(CloudWhy::UnverifiableEtag),
        need_bytes: 3,
        orphans: vec![format!("{ROW}7")],
        items: vec![
            QueuedItem { step: Step::Published, uri: Some(format!("{ROW}8")), done: 100, date_lost: true, shown: Some(Shown { media_id: 812, size_bytes: 100, modified_ms: 1_700_000_001_000 }), ..data.items[0].clone() },
            QueuedItem { step: Step::Failed, why: Some(RestoreWhy::NotWritten), ..data.items[1].clone() },
        ],
        ..data
    };
    q.save(&next).unwrap();
    // Android's JSONStringer escapes every '/' (the JVM jar does not): the phone's own bytes.
    let r = r"content:\/\/media\/external_primary\/images\/media\/";
    assert_eq!(
        text(&keep),
        format!(
            r#"{{"v":1,"stamp":"{s}","status":"REFUSED","metered":true,"need":3,"refused":"UNVERIFIABLE_ETAG","orphans":["{r}7"],"items":[{{"id":"{a}","s":100,"step":"PUBLISHED","done":100,"uri":"{r}8","dl":true,"shown":[812,100,1700000001000]}},{{"id":"{b}","s":7,"step":"FAILED","done":0,"why":"NOT_WRITTEN"}}]}}"#
        )
    );
    assert_eq!(queue(&keep).load(), Some(next));
}

#[test]
fn a_queue_the_kotlin_core_wrote_in_any_key_order_reads_back() {
    let keep = Arc::new(MemStore::new());
    let s = stamp();
    let a = id(1);
    // The JVM jar's HashMap order and unescaped slashes, as the Kotlin tests write it.
    let jvm = format!(r#"{{"items":[{{"s":9,"done":4,"step":"WRITING","id":"{a}","uri":"content://media/external_primary/images/media/5"}}],"need":0,"stamp":"{s}","orphans":[],"v":1,"metered":false,"status":"PAUSED_NETWORK"}}"#);
    keep.replace(FILE_NAME.into(), jvm.into_bytes()).unwrap();
    let q = queue(&keep).load().unwrap();
    assert_eq!(q.status, RestoreStatus::PausedNetwork);
    assert_eq!(q.items, vec![QueuedItem { step: Step::Writing, uri: Some(format!("{ROW}5")), done: 4, ..QueuedItem::new(&a, 9) }]);
    // A keyless save keeps the file's own stamp.
    keyless(&keep).continue_now().unwrap();
    assert_eq!(queue(&keep).load().unwrap().status, RestoreStatus::Going);
}

#[test]
fn a_save_asks_only_whether_the_file_is_there_and_a_folder_that_cannot_be_read_is_an_error_not_a_removed_queue() {
    let keep = Arc::new(MemStore::new());
    let flaky = common::s5::Flaky::new(keep.clone());
    let q = RestoreQueueFile::new(flaky.clone(), Some(stamp()));
    let data = q.begin(&items(&[(1, 10), (2, 20)]), false).unwrap().unwrap();
    let reads = flaky.reads.load(std::sync::atomic::Ordering::SeqCst);
    // The step a run saves: no whole read of the file, one byte asked to see it is still there (review B R7).
    q.save(&QueueData { status: RestoreStatus::Stopped, ..data.clone() }).unwrap();
    assert_eq!(flaky.reads.load(std::sync::atomic::Ordering::SeqCst), reads, "the save read no whole file");
    assert_eq!(flaky.ranges.load(std::sync::atomic::Ordering::SeqCst), 1);
    // The folder cannot be read now: the save says so, and does not take it for Clear.
    flaky.fail.store(true, std::sync::atomic::Ordering::SeqCst);
    assert!(matches!(q.save(&data), Err(QueueError::Port(_))), "not Gone");
    assert!(matches!(q.read(), Err(PortError::Failed { .. })), "the queue may be there: not known");
    // Forgetting it still deletes the file.
    q.delete().unwrap();
    flaky.fail.store(false, std::sync::atomic::Ordering::SeqCst);
    assert!(keep.get(FILE_NAME).is_none(), "deleted though it could not be read");
    assert!(matches!(q.save(&data), Err(QueueError::Gone)));
}
