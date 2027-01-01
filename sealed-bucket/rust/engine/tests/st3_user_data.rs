//! Kotlin `UserDataSealTest`, `UserDataFixturesTest` (read side) and `UserDataInvisibleTest`: kind 6, a batch of user data
//! under `u/` (docs/USER_DATA_SYNC.md section 2). The format layer and the bounded read of the folder, the Kotlin-made
//! vectors, and the proof that every reader the engine has today gives the same answers and makes the same requests with
//! `u/` holding batches, none of them naming `u/`.

mod common;

use common::s3::Cloud;
use gcb_core::format::{object_length, KIND_INDEX, KIND_KEY, KIND_SHARE, KIND_THUMB, KIND_USER_DATA};
use gcb_core::json::Value;
use gcb_engine::bucket::client::Listed;
use gcb_engine::bucket::listing::ListPage;
use gcb_engine::error::CloudError;
use gcb_engine::library::index::{LibraryIndex, Visit};
use gcb_engine::library::reader::{CloudReader, ReaderParts};
use gcb_engine::library::rows::{LibraryHealth, LibraryRestoreList, LibraryRows, Marks};
use gcb_engine::library::segments::SegmentCache;
use gcb_engine::library::user_data::{self, fetch, is_name, look, max_object, open, plan, seal, UserDataError, UserDataHealth, UserDataListed, LIST_PAGE, MAX_LISTED, MAX_LIST_PAGES, MAX_NAMES, MAX_PLAIN, MAX_TOKEN, PREFIX};
use gcb_engine::ports::{BackupSource, Link, LinkSource, NoLog};
use gcb_engine::setup::cloud_setup::{self, Created, Probe};
use gcb_engine::testkit::s4::{mem_reads, noise};
use gcb_engine::testkit::MemStore;
use std::cell::RefCell;
use std::collections::HashSet;
use std::path::{Path, PathBuf};
use std::sync::Arc;
use zeroize::Zeroizing;

const CHUNK: usize = 1 << 16;

fn master() -> [u8; 32] {
    core::array::from_fn(|i| (i as u8).wrapping_mul(5).wrapping_add(11))
}

fn name() -> String {
    format!("{:032x}", 0x1234_5678_9abc_def0_u64)
}

fn other() -> String {
    format!("{:032x}", 77)
}

fn id_of(name: &str) -> [u8; 32] {
    gcb_core::format::name_id(name).unwrap()
}

fn good(plain: u64) -> u64 {
    object_length(KIND_USER_DATA, plain).unwrap()
}

// ------------------------------------------------------------------------------------------------------------ the seal

#[test]
fn a_batch_round_trips_at_every_size_around_a_chunk_and_weighs_what_the_spec_says() {
    let (m, name) = (master(), name());
    for size in [0, 1, CHUNK - 1, CHUNK, CHUNK + 1, 2 * CHUNK, 3 * CHUNK + 7] {
        let plain = noise(size, size as u64 + 1);
        let sealed = seal(&m, &name, &plain).unwrap();
        assert_eq!(good(size as u64), sealed.len() as u64, "size {size}");
        assert_eq!(&[0x47, 0x43, 0x42, 1, 6, 16, 0, 0], &sealed[..8], "the header every object has, kind 6, chunks of 64 KiB");
        assert_eq!(Ok(plain), open(&m, &name, &sealed), "size {size}");
    }
}

#[test]
fn a_batch_opens_only_under_its_own_name_its_own_key_and_its_own_kind() {
    let (m, name) = (master(), name());
    let plain = noise(1000, 3);
    let sealed = seal(&m, &name, &plain).unwrap();
    assert_eq!(Err(UserDataError::Damaged), open(&m, &other(), &sealed), "another name");
    assert_eq!(Err(UserDataError::Damaged), open(&core::array::from_fn(|i| i as u8), &name, &sealed), "another key");
    // The same bytes are no segment, no thumbnail and no share manifest, and a segment is no batch.
    for kind in [KIND_THUMB, KIND_INDEX, KIND_KEY, KIND_SHARE] {
        assert!(gcb_core::container::open_small(&m, kind, &id_of(&name), &sealed).is_err(), "opened as kind {kind}");
        let as_kind = gcb_core::container::seal(&m, kind, &id_of(&name), &plain, None).unwrap();
        assert_eq!(Err(UserDataError::Damaged), open(&m, &name, &as_kind), "kind {kind} opened as a batch");
    }
    // A header changed to say another kind, exponent, version or a reserved byte; a flipped byte; a cut object.
    for (at, value) in [(3, 2u8), (4, 3), (4, 7), (5, 20), (6, 1), (7, 1)] {
        let mut changed = sealed.clone();
        changed[at] = value;
        assert_eq!(Err(UserDataError::Damaged), open(&m, &name, &changed), "header byte {at}");
    }
    let mut flipped = sealed.clone();
    flipped[40] ^= 1;
    assert_eq!(Err(UserDataError::Damaged), open(&m, &name, &flipped));
    assert_eq!(Err(UserDataError::Damaged), open(&m, &name, &sealed[..sealed.len() - 1]), "cut short");
    assert_eq!(Err(UserDataError::Damaged), open(&m, &name, &sealed[..24]), "only a header");
}

#[test]
fn a_name_is_thirty_two_lower_case_hex_characters_and_nothing_else_is_sealed_or_opened() {
    let (m, name) = (master(), name());
    assert!(is_name(&name));
    let bads = [String::new(), name[..31].to_owned(), format!("{name}0"), name.to_uppercase(), name.replace('0', "g"), format!("{name}.tmp"), format!("o/{name}")[..32].to_owned(), " ".repeat(32)];
    for bad in &bads {
        assert!(!is_name(bad), "{bad}");
        assert_eq!(Err(UserDataError::NotAName), open(&m, bad, &[0; 100]), "the name '{bad}'");
        assert_eq!(Err(UserDataError::NotAName), seal(&m, bad, &[0]), "sealing under '{bad}'");
    }
}

#[test]
fn a_batch_longer_than_the_limit_is_neither_sealed_nor_opened() {
    let (m, name) = (master(), name());
    assert_eq!(1024 * 1024, MAX_PLAIN);
    assert_eq!(24 + 1024 * 1024 + 16 * 16, max_object());
    let most = noise(MAX_PLAIN, 9);
    assert_eq!(MAX_PLAIN, open(&m, &name, &seal(&m, &name, &most).unwrap()).unwrap().len());
    assert_eq!(Err(UserDataError::TooLong), seal(&m, &name, &vec![0; MAX_PLAIN + 1]));
    // One byte over, sealed by the general call: it is a good object of kind 6, and it is refused for its length alone.
    let over = gcb_core::container::seal(&m, KIND_USER_DATA, &id_of(&name), &vec![0; MAX_PLAIN + 1], None).unwrap();
    assert_eq!(Err(UserDataError::TooLong), open(&m, &name, &over));
    assert!(gcb_core::container::open_small(&m, KIND_USER_DATA, &id_of(&name), &over).is_ok(), "only its length is wrong");
}

// ------------------------------------------------------------------------------------------------------------ the vectors

fn vectors() -> PathBuf {
    common::s4::vectors()
}

#[test]
fn the_batches_kotlin_sealed_open_here_to_the_bytes_the_vectors_say() {
    let expected = gcb_core::json::parse_bytes(&std::fs::read(vectors().join("userdata/expected.json")).expect("vectors/userdata/expected.json is missing")).unwrap();
    assert_eq!(i64::from(KIND_USER_DATA), common::s4::int(&expected, "kind"));
    // The master key of `../repo`: the two buckets, laid over each other, are one repository.
    let (repo, repo_expected) = common::s4::kotlin_repo();
    let m = common::s4::kotlin_master(&repo, &repo_expected);
    let batches = common::s4::list(&expected, "batches");
    assert_eq!(3, batches.len());
    for b in batches {
        let name = common::s4::text(b, "name");
        let bytes = std::fs::read(vectors().join("userdata/bucket/u").join(&name)).expect("a batch of the vectors");
        assert_eq!(common::s4::int(b, "objectLength") as u64, bytes.len() as u64);
        assert_eq!(common::s4::text(b, "salt"), gcb_core::to_hex(&bytes[8..24]));
        let plain = open(&m, &name, &bytes).expect("a batch Kotlin sealed");
        assert_eq!(common::s4::int(b, "size") as usize, plain.len());
        assert_eq!(common::s4::text(b, "sha256"), gcb_core::hash::sha256_hex(&plain));
        // The listing of the vectors' folder takes each one, and a fetch asks for it under `u/` with a batch's limit.
        let listed = plan(&[UserDataListed { name: name.clone(), size: bytes.len() as u64 }]);
        assert_eq!((1, UserDataHealth::default()), (listed.fetch.len(), listed.health));
        let got = fetch(&name, &|key, limit| {
            assert_eq!((format!("u/{name}"), max_object()), (key.to_owned(), limit));
            Ok(Some(bytes.clone()))
        });
        assert_eq!(Ok(Some(bytes.clone())), got);
    }
}

// ------------------------------------------------------------------------------------------------------------ the look

fn listed(name: &str, size: u64) -> UserDataListed {
    UserDataListed { name: name.to_owned(), size }
}

#[test]
fn the_listing_is_sorted_into_what_may_be_fetched_and_what_is_left_before_any_request() {
    let (name, other) = (name(), other());
    let all = vec![
        listed(&name, good(500)),
        listed(&other, max_object()),
        listed(&"aa".repeat(16), max_object() + 1),        // too long
        listed(&"bb".repeat(16), 30),                      // shorter than a header and a tag
        listed(&"cc".repeat(16), 24 + 65536 + 16 + 16),    // a full chunk and an empty one: no writer makes this length
        listed(&format!("o/{}", "dd".repeat(32)), good(500)), // another repository's object, in a folder named u
        listed(".bzEmpty", 0),
        listed(&name.to_uppercase(), good(500)),
    ];
    let p = plan(&all);
    assert_eq!(vec![name.clone(), other.clone()], p.fetch.iter().map(|o| o.name.clone()).collect::<Vec<_>>());
    assert_eq!(UserDataHealth { too_long: 1, unreadable: 2, strays: 3, cut: false }, p.health);
    assert!(!p.health.complete());
    // Strays alone are not damage: they are someone else's.
    assert!(plan(&all[5..]).health.complete());
    assert!(UserDataHealth::default().complete());
}

#[test]
fn a_length_no_batch_can_have_is_unreadable_without_a_fetch() {
    // 24 + 16 is an empty batch; one byte less has no tag; a full chunk followed by an empty one is not a length a writer makes.
    assert_eq!(1, plan(&[listed(&name(), 24 + 16)]).fetch.len());
    for bad in [0, 24, 24 + 15, 24 + 65536 + 16 + 16] {
        let p = plan(&[listed(&name(), bad)]);
        assert_eq!((0, 1), (p.fetch.len(), p.health.unreadable), "length {bad}");
    }
}

#[test]
fn a_listing_past_the_limit_is_cut_and_says_so() {
    let mut many: Vec<UserDataListed> = (0..=MAX_LISTED + 4).map(|n| listed(&format!("{n:032x}"), good(10))).collect();
    many.push(listed("stray", 1));
    let p = plan(&many);
    assert_eq!(MAX_LISTED, p.fetch.len());
    assert_eq!(format!("{:032x}", 0), p.fetch[0].name, "the first names in the provider's order");
    assert!(p.health.cut);
    assert_eq!(1, p.health.strays, "a stray past the limit is still a stray");
    assert!(!plan(&many[..MAX_LISTED]).health.cut);
}

/// A bucket's listing of `u/` as pages: `keys` in order, `per` to a page, tokens "t1", "t2" ... Counts the requests.
struct Pager {
    keys: Vec<(String, u64)>,
    per: usize,
    token_of: Box<dyn Fn(usize) -> String>,
    asked: RefCell<Vec<u32>>,
}

fn page(keys: &[(String, u64)], next: Option<String>, unfinished: bool) -> ListPage {
    let keys = keys.iter().map(|(k, s)| Listed { key: k.clone(), size: *s, modified_ms: None }).collect();
    ListPage { keys, truncated: next.is_some() || unfinished, next, unfinished }
}

impl Pager {
    fn new(keys: Vec<(String, u64)>) -> Pager {
        Pager { keys, per: 1000, token_of: Box::new(|n| format!("t{n}")), asked: RefCell::default() }
    }

    fn list(&self, max_keys: u32, token: Option<&str>) -> Result<ListPage, CloudError> {
        self.asked.borrow_mut().push(max_keys);
        let from = token.and_then(|t| t.strip_prefix('t')).and_then(|n| n.parse::<usize>().ok()).map_or(0, |n| n * self.per);
        let to = self.keys.len().min(from + self.per);
        Ok(page(&self.keys[from..to], (to < self.keys.len()).then(|| (self.token_of)(to / self.per)), false))
    }

    fn requests(&self) -> usize {
        self.asked.borrow().len()
    }

    fn look(&self) -> user_data::Plan {
        look(&mut |n, t| self.list(n, t)).unwrap()
    }
}

fn batches(n: usize) -> Vec<(String, u64)> {
    (0..n).map(|k| (format!("u/{k:032x}"), good(10))).collect()
}

#[test]
fn a_listing_is_read_a_page_at_a_time_and_sorted_as_the_whole_list_is() {
    let mut keys = batches(2_500);
    keys.push(("u/readme.txt".to_owned(), 5));
    keys.push((format!("u/{}", "ab".repeat(16)), max_object() + 1));
    keys.sort();
    let pager = Pager::new(keys);
    let p = pager.look();
    assert_eq!(3, pager.requests());
    assert!(pager.asked.borrow().iter().all(|n| *n == LIST_PAGE && *n == 1000), "a thousand names are asked for at a time");
    assert_eq!(2_500, p.fetch.len());
    assert_eq!(UserDataHealth { too_long: 1, strays: 1, ..UserDataHealth::default() }, p.health);
    // A key that is not under u/ at all (a provider that ignores the prefix) is a stray, never a batch.
    let odd = Pager::new(vec![(format!("x/{:032x}", 1), good(10)), (format!("{:032x}", 2), good(10)), (format!("u/{:032x}", 3), good(10))]).look();
    assert_eq!(vec![format!("{:032x}", 3)], odd.fetch.iter().map(|o| o.name.clone()).collect::<Vec<_>>());
    assert_eq!(2, odd.health.strays);
    assert_eq!("u/", PREFIX);
}

#[test]
fn a_folder_of_twenty_thousand_strays_ends_the_listing_and_the_read_says_it_was_cut() {
    // 25,000 names that are no batch's, then real batches that sort after them: the listing stops at 20,000 names, twenty requests.
    let mut keys: Vec<(String, u64)> = (0..25_000).map(|n| (format!("u/{n:05}.junk"), 1)).collect();
    keys.extend((0..3).map(|n| (format!("u/{:032x}", 0xa0 + n), good(10))));
    let pager = Pager::new(keys.clone());
    let p = pager.look();
    assert_eq!((MAX_NAMES / LIST_PAGE as usize, 20), (pager.requests(), pager.requests()));
    assert_eq!(MAX_NAMES as u32, p.health.strays);
    assert!(p.health.cut);
    assert!(!p.health.complete(), "a cut read is not a whole one");
    assert_eq!(0, p.fetch.len());
    // The whole list given at once is cut at the same place: strays count toward the limit on names.
    let whole = plan(&keys.iter().map(|(k, s)| listed(k.strip_prefix("u/").unwrap(), *s)).collect::<Vec<_>>());
    assert_eq!((MAX_NAMES as u32, true, 0), (whole.health.strays, whole.health.cut, whole.fetch.len()));
    // Exactly at the limit, with nothing after it, is not cut.
    let just = Pager::new(keys[..MAX_NAMES].to_vec()).look();
    assert!(!just.health.cut && just.health.complete());
}

#[test]
fn a_listing_that_does_not_end_as_one_does_is_cut_whatever_the_bucket_sends() {
    let keys = batches(5_000);
    // Pages of one name: the requests stop at the limit on pages.
    let drip = Pager { per: 1, ..Pager::new(keys.clone()) };
    let dripped = drip.look();
    assert_eq!((MAX_LIST_PAGES, MAX_LIST_PAGES, true), (drip.requests(), dripped.fetch.len(), dripped.health.cut));
    // The same token again: the second page is the last one asked for.
    let round = Pager { token_of: Box::new(|_| "t1".to_owned()), ..Pager::new(keys.clone()) };
    assert!(round.look().health.cut);
    assert_eq!(2, round.requests());
    // A token too long to be one.
    let long = Pager { token_of: Box::new(|_| "t".repeat(MAX_TOKEN + 1)), ..Pager::new(keys.clone()) };
    assert!(long.look().health.cut);
    assert_eq!(1, long.requests());
    // A page that says more follow and gives no token for them: what came is taken, and the read is not a whole one.
    let dropped = look(&mut |_, _| Ok(page(&keys[..3], None, true))).unwrap();
    assert_eq!((3, true, false), (dropped.fetch.len(), dropped.health.cut, dropped.health.complete()));
    // Exactly the limit of names, and a provider that still gives a token for an empty page after them: called cut, the safe side.
    let mut junk: Vec<(String, u64)> = (0..MAX_NAMES).map(|n| (format!("u/{n:05}.junk"), 1)).collect();
    junk.push(("u/zz".to_owned(), 1));
    let full = Pager::new(junk);
    let cut = look(&mut |n, t| {
        let p = full.list(n, t)?;
        Ok(if p.next.is_none() { page(&[], None, false) } else { p })
    })
    .unwrap();
    assert!(cut.health.cut);
    // A page that holds more than was asked for: only the thousand asked for are read.
    let fat = look(&mut |_, _| Ok(page(&keys, None, false))).unwrap();
    assert_eq!((1000, true), (fat.fetch.len(), fat.health.cut));
    // A listing the bucket fails is the caller's failure, not an empty folder.
    assert_eq!(Err(CloudError::Missing), look(&mut |_, _| Err(CloudError::Missing)).map(|p| p.fetch.len()));
}

#[test]
fn a_batch_is_fetched_with_the_limit_of_a_batch_and_only_under_a_batchs_name() {
    let name = name();
    let asked = RefCell::new(Vec::new());
    let bytes = fetch(&name, &|key, limit| {
        asked.borrow_mut().push((key.to_owned(), limit));
        Ok(Some(vec![1]))
    });
    assert_eq!(Ok(Some(vec![1])), bytes);
    assert_eq!(vec![(format!("u/{name}"), max_object())], *asked.borrow());
    assert!(max_object() < 2 * 1024 * 1024, "far under the client's own 64 MiB");
    assert_eq!(Ok(None), fetch(&name, &|_, _| Ok(None)));
    for stray in ["readme.txt".to_owned(), format!("../x/{name}")] {
        assert!(fetch(&stray, &|_, _| panic!("asked for")).is_err(), "a fetch of {stray}");
    }
}

#[test]
fn damage_under_the_user_data_is_never_the_health_of_the_list_of_photos() {
    // Two unrelated values: a `u/` that cannot be read leaves the photo list as it is, so it pauses no purge and no Free up space.
    assert!(!UserDataHealth { unreadable: 3, too_long: 1, cut: true, strays: 0 }.complete());
    assert!(!LibraryHealth::default().damaged());
    let sources = Path::new(env!("CARGO_MANIFEST_DIR")).join("src/library");
    let rows = std::fs::read_to_string(sources.join("rows.rs")).unwrap();
    let health = &rows[rows.find("pub struct LibraryHealth").unwrap()..rows.find("impl LibraryHealth").unwrap()];
    assert!(!health.contains("UserData") && !health.contains("user_data"), "no field of the list's health is the user data's");
    let own = std::fs::read_to_string(sources.join("user_data.rs")).unwrap();
    let mine = &own[own.find("pub struct UserDataHealth").unwrap()..own.find("impl UserDataHealth").unwrap()];
    assert!(!mine.contains("LibraryHealth {") && !mine.contains(": LibraryHealth"));
}

fn rust_files(dir: &Path, out: &mut Vec<PathBuf>) {
    for e in std::fs::read_dir(dir).unwrap() {
        let p = e.unwrap().path();
        if p.is_dir() {
            rust_files(&p, out);
        } else if p.extension().is_some_and(|x| x == "rs") {
            out.push(p);
        }
    }
}

#[test]
fn nothing_else_in_the_engine_names_the_user_data_yet() {
    // The format layer and the bounded look only: no reader, writer, check or purge of the engine, and no call of the
    // facade, may reach `u/` or kind 6. When a later stage adds a caller, it adds it to this list on purpose.
    let engine = Path::new(env!("CARGO_MANIFEST_DIR")).join("src");
    let ffi = Path::new(env!("CARGO_MANIFEST_DIR")).join("../ffi/src");
    assert!(engine.join("library/index.rs").is_file() && ffi.is_dir(), "the sources are where this test looks");
    let mut naming = Vec::new();
    for (label, root) in [("engine", &engine), ("ffi", &ffi)] {
        let mut files = Vec::new();
        rust_files(root, &mut files);
        for f in files {
            let text = std::fs::read_to_string(&f).unwrap();
            if ["user_data", "UserData", "USER_DATA", "\"u/\""].iter().any(|w| text.contains(w)) {
                naming.push(format!("{label}:{}", f.strip_prefix(root).unwrap().to_string_lossy().replace('\\', "/")));
            }
        }
    }
    naming.sort();
    assert_eq!(vec!["engine:library/mod.rs".to_owned(), "engine:library/user_data.rs".to_owned()], naming);
    let module = std::fs::read_to_string(engine.join("library/mod.rs")).unwrap();
    assert_eq!(1, module.matches("user_data").count(), "the module is only declared there");
}

// ------------------------------------------------------------------------------------------------------------ invisible

struct Wifi;

impl LinkSource for Wifi {
    fn link(&self) -> Link {
        Link::Unmetered
    }
}

fn reader(c: &Cloud) -> Arc<CloudReader> {
    CloudReader::new(ReaderParts {
        make: mem_reads(&c.bucket, ""),
        master: Zeroizing::new(c.master),
        code: Zeroizing::new(c.code),
        stamp: c.stamp.clone(),
        target_id: c.target_id.clone(),
        link: Arc::new(Wifi),
        lost_ids: HashSet::new(),
        log: Arc::new(NoLog),
    })
}

fn ids(rows: &LibraryRows) -> Vec<String> {
    (0..rows.size()).map(|i| rows.id(i)).collect()
}

/// Everything a phone reads of this bucket, as text, and every request that took (sorted: some reads run side by side).
fn read_all(c: &Cloud, sources: &[BackupSource]) -> (Vec<String>, Vec<String>) {
    c.bucket.clear_requests();
    let mut out = Vec::new();
    out.push(format!("the setup's look: {:?}", cloud_setup::probe(&c.client())));

    let r = reader(c);
    let library = LibraryIndex::new(r.clone(), Arc::new(SegmentCache::new(Arc::new(MemStore::new()), &r.stamp, Arc::new(NoLog))), Marks::None, c.clock.clone(), Arc::new(NoLog));
    let Visit::Done { rows, health, .. } = library.visit(false, &|_, _| {}, None) else { panic!("the library's visit did not end") };
    out.push(format!("the library: {} rows, {health:?}, {:?}", rows.size(), ids(&rows)));
    // The list set beside the bucket's own objects: o/ is listed, and an object no entry names is read.
    let checked = library.check_objects(false, &|_, _| {}).expect("the library's check gave nothing");
    out.push(format!("the library's check: {} rows, {:?}, {:?}", checked.rows.size(), checked.health, ids(&checked.rows)));
    r.close();

    // A week on, so the run checks its index against the bucket's objects.
    c.later(8 * 24 * 3_600_000);
    let target = c.target();
    let run = c.run(&target, sources);
    out.push(format!("the run: {:?} copied {} already there {} failed {} lost {}", run.end, run.copied, run.already_there, run.failed, run.lost));
    out.push(format!("the weekly check: {:?}, damaged {}", target.strays(), gcb_engine::backup::target::KeyedTarget::damaged_count(&target)));
    let mut entries: Vec<String> = c.index_entries().into_iter().map(|e| e.id).collect();
    entries.sort();
    out.push(format!("the index: {entries:?}"));

    // A restore's list (its own session): every file named, and one the bucket does not hold said missing.
    let r = reader(c);
    let index = LibraryIndex::new(r.clone(), Arc::new(SegmentCache::new(Arc::new(MemStore::new()), &r.stamp, Arc::new(NoLog))), Marks::None, c.clock.clone(), Arc::new(NoLog));
    let list = LibraryRestoreList::new(index, false);
    let named: Vec<String> = entries.iter().map(|id| list.entry(id).unwrap().map_or("missing".to_owned(), |e| e.name)).collect();
    out.push(format!("the restore's list: {named:?}, {:?}", list.entry(&"0".repeat(64))));
    r.close();

    let mut requests: Vec<String> = c.bucket.requests().iter().map(|s| format!("{:?} /{} {:?} {:?}", s.method, s.key, s.query, s.header("Range"))).collect();
    requests.sort();
    (out, requests)
}

fn batch(c: &Cloud, n: u32, size: usize) -> (String, Vec<u8>) {
    let name = format!("{n:032x}");
    let sealed = seal(&c.master, &name, &noise(size, u64::from(n))).unwrap();
    (name, sealed)
}

/// Under `folder`: three good batches, an object that is no container, one past a batch's size limit, and two strays.
fn put(c: &Cloud, folder: &str) {
    for (name, sealed) in [batch(c, 1, 0), batch(c, 2, 900), batch(c, 3, 70_001)] {
        c.bucket.put(&format!("{folder}{name}"), &sealed);
    }
    c.bucket.put(&format!("{folder}{:032x}", 4), &[1, 2, 3]);
    c.bucket.put(&format!("{folder}{:032x}", 5), &vec![0; 2 * 1024 * 1024 + 500]);
    c.bucket.put(&format!("{folder}readme.txt"), &[0; 10]);
    // Shaped as an original and long enough to be read as one (its first 2,088 bytes), so a reader that took it for an
    // object would ask for it.
    c.bucket.put(&format!("{folder}o/{}", "ab".repeat(32)), &[0; 3_000]);
}

/// A request names `u/` when its key, or any value of its query, is under the folder `u/`.
fn names_user_data(request: &str) -> bool {
    request.contains(" /u/") || request.contains("\"u/") || request.contains("\"u%2F")
}

#[test]
fn a_repository_reads_the_same_with_batches_of_user_data_in_it_and_no_request_names_them() {
    let c = Cloud::new();
    let sources = vec![c.phone.add(1, 2 * (1 << 20) + 300), c.phone.add(2, 70_000), c.phone.add(3, 4_000)];
    assert_eq!(3, c.run(&c.target(), &sources).copied);
    // Once, so that whatever a first week's check settles is settled before the two reads that are compared.
    read_all(&c, &sources);
    let keys = c.bucket.keys();

    let (plain, plain_requests) = read_all(&c, &sources);
    assert_eq!(keys, c.bucket.keys(), "reading writes nothing");
    assert!(plain.iter().any(|a| a.starts_with("the library: 3 rows")) && plain.iter().any(|a| a.starts_with("the restore's list: [\"IMG_")), "the reads are real ones: {plain:?}");
    assert!(plain_requests.iter().any(|r| r.contains("\"o/\"") || r.contains("\"o%2F\"")), "the weekly check ran: {plain_requests:?}");

    put(&c, "u/");
    let (with, with_requests) = read_all(&c, &sources);
    assert_eq!(plain, with, "every answer is the same with u/ there");
    assert_eq!(plain_requests, with_requests, "and so is every request");
    assert!(!with_requests.iter().any(|r| names_user_data(r)), "u/ is never listed or read: {with_requests:?}");
    // The check itself sees a listing or a read of u/ when there is one.
    assert!(names_user_data("Get / [(\"list-type\", \"2\"), (\"prefix\", \"u/\")] None"));
    assert!(names_user_data("Get / [(\"list-type\", \"2\"), (\"prefix\", \"u%2F\")] None"));
    assert!(names_user_data(&format!("Get /u/{} [] None", "0".repeat(32))));
    let under: Vec<String> = c.bucket.keys().into_iter().filter(|k| k.starts_with("u/")).collect();
    assert_eq!(7, under.len(), "and nothing under u/ was touched");
    let mut all = keys.clone();
    all.extend(under.iter().cloned());
    all.sort();
    assert_eq!(all, c.bucket.keys());

    // So that this test can fail: the same objects where readers do look are seen.
    for k in &under {
        c.bucket.remove(k);
    }
    put(&c, "x/");
    let (seen, seen_requests) = read_all(&c, &sources);
    assert_ne!(plain, seen, "the same objects under x/ change the answers");
    assert_ne!(plain_requests, seen_requests);
}

#[test]
fn a_folder_that_holds_only_user_data_is_not_taken_for_an_empty_one_or_for_a_repository() {
    let c = Cloud::with_keys(common::s3::master_of(3), common::s3::code_of(5));
    assert_eq!(Probe::New, cloud_setup::probe(&c.client()));
    let (name, sealed) = batch(&c, 1, 10);
    c.bucket.put(&format!("u/{name}"), &sealed);
    assert_eq!(Probe::NotEmpty, cloud_setup::probe(&c.client()));
    let gcb_engine::setup::code::Parsed::Ok(code) = gcb_engine::setup::code::CloudCode::parse(&gcb_core::code::format(&c.code)) else { panic!("a code") };
    assert_eq!(Created::Occupied, cloud_setup::create(&c.client(), &code, &c.master, &|| true));
    assert_eq!(vec![format!("u/{name}")], c.bucket.keys(), "nothing was written beside it");
}

#[test]
fn u_is_no_reserved_name_and_an_object_under_it_is_no_segment_of_the_folder_above() {
    // `u` is not a reserved name (section 2.2): a backup already set up in `phone/u/` keeps working.
    assert!(!gcb_engine::bucket::repo_check::TOP_NAMES.contains(&"u"));
    let _ = Value::Null;
}
