//! Kotlin ShareListTest: the sealed list of links (docs/WEB_SHARING.md section 7), what it keeps, that it is sealed and stamped,
//! that an unreadable one is never written over, and its plaintext byte for byte as Android's org.json writes it.

use gcb_core::b64::encode as b64;
use gcb_core::keys::CloudKeys;
use gcb_core::share::Tier;
use gcb_engine::ports::{Rng, Store};
use gcb_engine::share::fakes::HashSeal;
use gcb_engine::share::link::ShareId;
use gcb_engine::share::list::{self, FILE, ListError, ShareList, ShareRecord, ShareState};
use gcb_engine::testkit::{MemStore, SeqRng};
use std::sync::Arc;

fn master(fill: impl Fn(usize) -> u8) -> [u8; 32] {
    core::array::from_fn(fill)
}

struct Kit {
    keep: Arc<MemStore>,
    keys: CloudKeys,
    stamp: String,
    rng: Arc<SeqRng>,
}

impl Kit {
    fn new() -> Kit {
        let keys = CloudKeys::new(&master(|i| i as u8 + 1));
        let stamp = keys.stamp("bucket-target");
        Kit { keep: Arc::new(MemStore::new()), keys, stamp, rng: Arc::new(SeqRng::default()) }
    }

    fn list(&self) -> ShareList {
        self.list_of(&self.keys, &self.stamp)
    }

    fn list_of(&self, keys: &CloudKeys, stamp: &str) -> ShareList {
        ShareList::new(self.keep.clone(), keys, stamp, Arc::new(HashSeal), self.rng.clone())
    }

    fn record(&self, tier: Tier, end: i64) -> ShareRecord {
        let s: [u8; 32] = self.rng.bytes(32).unwrap().try_into().unwrap();
        self.record_with(tier, end, &s)
    }

    fn record_with(&self, tier: Tier, end: i64, s: &[u8; 32]) -> ShareRecord {
        let id = ShareId::random(&*self.rng).unwrap();
        let text = format!("https://viewer.example/#{}.{}.{}", tier as u8, b64(s), id.hex());
        ShareRecord::new(id, s, tier, 1_000, end, 3, 1, &text, (tier == Tier::Service).then_some("share.example"), false).unwrap()
    }
}

#[test]
fn what_is_added_is_read_back_by_the_next_list_of_the_same_file() {
    let k = Kit::new();
    let a = k.record(Tier::Presigned, 2_000);
    let b = k.record(Tier::Service, 0);
    let l = k.list();
    l.add(a.clone()).unwrap();
    l.add(b.clone()).unwrap();
    let back = k.list().all().unwrap();
    assert_eq!(back, vec![a, b], "every field, S included");
    assert_eq!(k.list().unreadable(), Ok(false));
}

#[test]
fn a_service_link_can_be_cancelled_a_tier_one_link_cannot_and_either_can_be_removed() {
    let k = Kit::new();
    let a = k.record(Tier::Presigned, 2_000);
    let b = k.record(Tier::Service, 2_000);
    let l = k.list();
    l.add(a.clone()).unwrap();
    l.add(b.clone()).unwrap();
    assert_eq!(l.mark_cancelled(&a.id), Ok(false), "tier 1 cannot be cancelled");
    assert_eq!(l.mark_cancelled(&b.id), Ok(true));
    assert_eq!(k.list().all().unwrap().iter().map(|r| r.cancelled).collect::<Vec<_>>(), vec![false, true]);
    assert_eq!(k.list().all().unwrap()[1].state(0), ShareState::Cancelled);
    assert_eq!(k.list().remove(&a.id), Ok(true));
    assert_eq!(k.list().remove(&a.id), Ok(false));
    assert_eq!(k.list().all().unwrap().iter().map(|r| r.id.clone()).collect::<Vec<_>>(), vec![b.id.clone()]);
    assert_eq!(k.list().add(b), Err(ListError::Duplicate), "one id twice");
}

#[test]
fn a_link_has_ended_once_its_end_has_passed_and_one_with_no_end_never() {
    let k = Kit::new();
    let ends = k.record(Tier::Presigned, 2_000);
    let never = k.record(Tier::Service, 0);
    assert_eq!(ends.state(1_999), ShareState::Live);
    assert_eq!(ends.state(2_000), ShareState::Ended);
    assert_eq!(never.state(i64::MAX), ShareState::Live);
    let l = k.list();
    l.add(ends).unwrap();
    l.add(never).unwrap();
    assert_eq!(l.live_count(1_999), Some(2));
    assert_eq!(l.live_count(2_000), Some(1));
}

fn contains(hay: &[u8], needle: &[u8]) -> bool {
    hay.windows(needle.len()).any(|w| w == needle)
}

#[test]
fn the_file_holds_nothing_readable_not_s_and_no_name() {
    let k = Kit::new();
    let s = [7u8; 32];
    let r = k.record_with(Tier::Presigned, 2_000, &s);
    k.list().add(r.clone()).unwrap();
    let raw = k.keep.get(FILE).unwrap();
    assert!(!contains(&raw, &s), "S in clear");
    for clear in [r.id.hex().to_owned(), b64(&s), "viewer.example".to_owned(), "links".to_owned(), "tier".to_owned()] {
        assert!(!contains(&raw, clear.as_bytes()), "{clear} in clear");
    }
    assert!(!format!("{r:?}").contains(r.id.hex()), "a record prints nothing");
}

#[test]
fn another_repositorys_or_places_list_is_not_read_nor_written_over_until_the_owner_starts_over() {
    let k = Kit::new();
    k.list().add(k.record(Tier::Presigned, 2_000)).unwrap();
    let kept = k.keep.get(FILE).unwrap();
    let other = k.list_of(&CloudKeys::new(&[9u8; 32]), &k.stamp);
    assert!(other.all().unwrap().is_empty());
    assert_eq!(other.unreadable(), Ok(true));
    assert_eq!(other.live_count(0), None, "not known, never 0");
    assert_eq!(other.add(k.record(Tier::Presigned, 2_000)), Err(ListError::Unreadable), "an unreadable list was written over");
    assert_eq!(k.keep.get(FILE).unwrap(), kept);
    let place = k.list_of(&k.keys, &k.keys.stamp("another-target"));
    assert!(place.all().unwrap().is_empty());
    assert_eq!(place.unreadable(), Ok(true));
    let mut changed = kept.clone();
    let mid = changed.len() / 2;
    changed[mid] ^= 1;
    k.keep.replace(FILE.to_owned(), changed).unwrap();
    assert_eq!(k.list().unreadable(), Ok(true), "a changed byte");
    assert!(k.list().all().unwrap().is_empty());
    let fresh = k.record(Tier::Presigned, 2_000);
    let l = k.list();
    l.start_over().unwrap();
    assert_eq!(l.unreadable(), Ok(false));
    assert_eq!(l.live_count(0), Some(0));
    l.add(fresh.clone()).unwrap();
    assert_eq!(k.list().all().unwrap(), vec![fresh]);
}

#[test]
fn the_file_is_sealed_with_the_lists_own_key_and_its_stamp_and_holds_exactly_its_fields() {
    let k = Kit::new();
    let a = k.record(Tier::Presigned, 2_000);
    let b = k.record(Tier::Service, 0);
    let l = k.list();
    l.add(a.clone()).unwrap();
    l.add(b.clone()).unwrap();
    use gcb_engine::share::list::ListSeal;
    let ad = format!("gcb1/shares/{}", k.stamp);
    let plain = HashSeal.open(k.keys.shares_key(), &k.keep.get(FILE).unwrap(), ad.as_bytes()).unwrap();
    // Android's org.json: keys in the order put, `/` escaped. Worked out here by hand.
    let line = |r: &ShareRecord, host: &str| {
        format!(
            r#"{{"id":"{}","s":"{}","tier":{},"c":1000,"e":{},"photos":3,"videos":1,"link":"{}","cancelled":false{host}}}"#,
            r.id.hex(),
            b64(r.s()),
            r.tier as u8,
            r.end_ms,
            r.link.replace('/', "\\/")
        )
    };
    let want = format!(r#"{{"v":1,"links":[{},{}]}}"#, line(&a, ""), line(&b, r#","host":"share.example""#));
    assert_eq!(String::from_utf8(plain.to_vec()).unwrap(), want);
}

#[test]
fn a_list_as_kotlin_writes_it_in_any_key_order_is_read() {
    let s = [5u8; 32];
    let id = "00112233445566778899aabbccddeeff";
    // A JVM org.json writes keys in hash order and `/` as it is: both read.
    let plain = format!(
        r#"{{"links":[{{"cancelled":true,"host":"share.example","videos":0,"photos":2,"e":0,"c":5,"tier":2,"s":"{}","id":"{id}","link":"https://v.example/#2.x"}}],"v":1}}"#,
        b64(&s)
    );
    let r = list::parse(plain.as_bytes()).unwrap();
    assert_eq!(r.len(), 1);
    assert_eq!((r[0].id.hex(), r[0].tier, r[0].cancelled, r[0].photos, r[0].service_host.as_deref()), (id, Tier::Service, true, 2, Some("share.example")));
    assert_eq!(list::parse(list::json(&r).as_bytes()).unwrap(), r, "and written back the same");
    for (what, bad) in [
        ("v 2", plain.replace(r#""v":1"#, r#""v":2"#)),
        ("tier 3", plain.replace(r#""tier":2"#, r#""tier":3"#)),
        ("a string count", plain.replace(r#""photos":2"#, r#""photos":"2""#)),
        ("a negative count", plain.replace(r#""photos":2"#, r#""photos":-2"#)),
        ("a negative end", plain.replace(r#""e":0"#, r#""e":-1"#)),
        ("tier 2 with no host", plain.replace(r#""host":"share.example","#, "")),
        ("no cancelled", plain.replace(r#""cancelled":true,"#, "")),
        ("an upper-case id", plain.replace(id, &id.to_uppercase())),
        ("a short S", plain.replace(&b64(&s), &b64(&[5u8; 31]))),
    ] {
        assert!(list::parse(bad.as_bytes()).is_none(), "{what}");
    }
}

#[test]
fn a_write_that_fails_leaves_the_old_list_whole() {
    let k = Kit::new();
    let a = k.record(Tier::Presigned, 2_000);
    k.list().add(a.clone()).unwrap();
    let before = k.keep.get(FILE).unwrap();
    k.keep.broken.store(true, std::sync::atomic::Ordering::SeqCst);
    assert!(matches!(k.list().add(k.record(Tier::Presigned, 2_000)), Err(ListError::Port(_))));
    k.keep.broken.store(false, std::sync::atomic::Ordering::SeqCst);
    assert_eq!(k.keep.get(FILE).unwrap(), before);
    assert_eq!(k.list().all().unwrap(), vec![a.clone()]);
    let b = k.record(Tier::Presigned, 2_000);
    k.list().add(b.clone()).unwrap();
    assert_eq!(k.list().all().unwrap(), vec![a, b]);
}

/// A seal that cannot seal (GCM past its limit): `None`.
struct NoSeal;

impl list::ListSeal for NoSeal {
    fn seal(&self, _: &[u8; 32], _: &[u8; 12], _: &[u8], _: &[u8]) -> Option<Vec<u8>> {
        None
    }
    fn open(&self, key: &[u8; 32], sealed: &[u8], ad: &[u8]) -> Option<zeroize::Zeroizing<Vec<u8>>> {
        list::ListSeal::open(&HashSeal, key, sealed, ad)
    }
}

#[test]
fn a_list_that_cannot_be_sealed_is_not_written_never_in_clear() {
    let k = Kit::new();
    let a = k.record(Tier::Presigned, 2_000);
    k.list().add(a.clone()).unwrap();
    let before = k.keep.get(FILE).unwrap();
    let l = ShareList::new(k.keep.clone(), &k.keys, &k.stamp, Arc::new(NoSeal), k.rng.clone());
    assert_eq!(l.add(k.record(Tier::Service, 0)), Err(ListError::NotSealed));
    assert_eq!(k.keep.get(FILE).unwrap(), before, "the file there is as it was");
    let fresh = Kit::new();
    let l = ShareList::new(fresh.keep.clone(), &fresh.keys, &fresh.stamp, Arc::new(NoSeal), fresh.rng.clone());
    assert_eq!(l.add(fresh.record(Tier::Presigned, 2_000)), Err(ListError::NotSealed));
    assert!(fresh.keep.get(FILE).is_none(), "no list in clear");
    assert_eq!(k.list().all().unwrap(), vec![a]);
}

/// A kept folder whose reads fail now; every write is counted.
struct ReadFails {
    inner: Arc<MemStore>,
    writes: std::sync::atomic::AtomicUsize,
}

impl Store for ReadFails {
    fn read(&self, _: String) -> Result<Option<Vec<u8>>, gcb_engine::ports::PortError> {
        Err(gcb_engine::ports::PortError::Failed { what: "read".to_owned() })
    }
    fn read_range(&self, _: String, _: u64, _: u64) -> Result<Option<Vec<u8>>, gcb_engine::ports::PortError> {
        Err(gcb_engine::ports::PortError::Failed { what: "read".to_owned() })
    }
    fn replace(&self, name: String, bytes: Vec<u8>) -> Result<(), gcb_engine::ports::PortError> {
        self.writes.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
        self.inner.replace(name, bytes)
    }
    fn append(&self, name: String, bytes: Vec<u8>) -> Result<(), gcb_engine::ports::PortError> {
        self.writes.fetch_add(1, std::sync::atomic::Ordering::SeqCst);
        self.inner.append(name, bytes)
    }
    fn delete(&self, name: String) -> Result<(), gcb_engine::ports::PortError> {
        self.inner.delete(name)
    }
    fn list(&self, prefix: String) -> Result<Vec<gcb_engine::ports::StoreEntry>, gcb_engine::ports::PortError> {
        self.inner.list(prefix)
    }
    fn touch(&self, name: String) -> Result<(), gcb_engine::ports::PortError> {
        self.inner.touch(name)
    }
    fn free_bytes(&self) -> u64 {
        u64::MAX
    }
    fn locate(&self, _: String) -> Option<String> {
        None
    }
}

#[test]
fn a_kept_folder_that_cannot_be_read_shows_no_empty_list_and_nothing_is_written_over_it() {
    let k = Kit::new();
    let a = k.record(Tier::Presigned, 2_000);
    k.list().add(a).unwrap();
    let before = k.keep.get(FILE).unwrap();
    let failing = Arc::new(ReadFails { inner: k.keep.clone(), writes: Default::default() });
    let l = ShareList::new(failing.clone(), &k.keys, &k.stamp, Arc::new(HashSeal), k.rng.clone());
    assert!(matches!(l.all(), Err(ListError::Port(_))), "not known, never 'no links'");
    assert_eq!(l.live_count(0), None);
    assert!(matches!(l.add(k.record(Tier::Service, 0)), Err(ListError::Port(_))));
    assert!(matches!(l.remove(&ShareId::parse(&"ab".repeat(16)).unwrap()), Err(ListError::Port(_))));
    assert_eq!(failing.writes.load(std::sync::atomic::Ordering::SeqCst), 0, "nothing written over it");
    assert_eq!(k.keep.get(FILE).unwrap(), before);
}
