//! Kotlin `ThumbStoreTest`: thumbnails opened in memory only, kept sealed as fetched, trimmed with the last week last, refused
//! when they do not open, asked through at most four lanes (two on mobile data). Not ported: `onPhone` (S5's phone copies),
//! tiles that scrolled away while the check waited (a coroutine's cancel; a Rust caller simply does not ask).

mod common;

use common::s4::{kotlin_master, kotlin_repo, text};
use gcb_engine::error::{CloudWhy, OpenWhy};
use gcb_engine::library::reader::{CloudReader, ReaderParts};
use gcb_engine::library::thumbs::{ThumbResult, ThumbStore, CAP_BYTES, LANES, MAX_SEALED, METERED_LANES, MIN_FREE_BYTES, RECENT};
use gcb_engine::ports::{Clock, Link, Method, Store};
use gcb_engine::testkit::s4::{mem_reads, orig_id, LibRig, SetLink};
use gcb_engine::testkit::{Fault, ManualClock, MemStore, VecLog};
use std::collections::{BTreeSet, HashSet};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

const DAY: i64 = 86_400_000;

struct T {
    rig: LibRig,
    reader: Arc<CloudReader>,
    cache: Arc<MemStore>,
    clock: Arc<ManualClock>,
}

impl T {
    fn new() -> T {
        let rig = LibRig::new();
        let reader = rig.reader();
        T { rig, reader, cache: Arc::new(MemStore::new()), clock: Arc::new(ManualClock::new(1_800_000_000_000)) }
    }

    fn store_of(&self, reader: &Arc<CloudReader>) -> ThumbStore {
        ThumbStore::new(reader.clone(), self.cache.clone(), self.clock.clone(), Arc::new(VecLog::default()))
    }

    fn store(&self) -> ThumbStore {
        self.store_of(&self.reader)
    }

    fn capped(&self, cap: u64) -> ThumbStore {
        self.store().with_cap(cap)
    }

    fn dir(&self) -> String {
        format!("cloud-thumbs/{}/", self.reader.stamp)
    }

    /// The kept copies' ids (not the dates file).
    fn kept(&self) -> BTreeSet<String> {
        let dir = self.dir();
        self.cache.names().into_iter().filter_map(|n| n.strip_prefix(&dir).map(str::to_owned)).filter(|n| n != RECENT).collect()
    }

    fn gets(&self) -> usize {
        self.rig.bucket.count(Method::Get, "t/")
    }

    fn sealed(&self, n: u32) -> Vec<u8> {
        self.rig.object(&format!("t/{}", orig_id(n)))
    }

    fn one(&self) -> u64 {
        self.sealed(1).len() as u64
    }
}

fn ids(ns: impl IntoIterator<Item = u32>) -> BTreeSet<String> {
    ns.into_iter().map(orig_id).collect()
}

fn jpeg(r: ThumbResult) -> Vec<u8> {
    match r {
        ThumbResult::Jpeg(b) => b,
        other => panic!("not a jpeg: {other:?}"),
    }
}

#[test]
fn a_thumbnail_is_opened_in_memory_and_kept_sealed_byte_for_byte_as_fetched() {
    let t = T::new();
    let s = t.store();
    let plains: Vec<(u32, Vec<u8>)> = (1..=5).map(|n| (n, t.rig.put_thumb(n, 3000))).collect();
    for (n, plain) in &plains {
        assert!(*plain == jpeg(s.jpeg(&orig_id(*n), false)));
    }
    assert_eq!(ids(1..=5), t.kept());
    for (n, _) in &plains {
        let kept = t.cache.get(&format!("{}{}", t.dir(), orig_id(*n))).unwrap();
        assert!(t.sealed(*n) == kept, "kept exactly as the bucket holds it");
        assert!(kept[..2] != [0xff, 0xd8], "nothing in the store is a picture");
    }
    let asked = t.gets();
    t.rig.link.set(Link::Offline);
    let later = t.store();
    for (n, plain) in &plains {
        assert!(*plain == jpeg(later.jpeg(&orig_id(*n), false)), "a later look, offline even, opens the kept copy");
    }
    assert_eq!(asked, t.gets(), "and asks nothing");
}

#[test]
fn the_kept_copies_are_trimmed_least_recently_used_first_to_the_cap() {
    let t = T::new();
    for n in 1..=5 {
        t.rig.put_thumb(n, 3000);
    }
    let one = t.one();
    let s = t.capped(3 * one + one / 2);
    for n in [1, 2, 3, 1, 4] {
        jpeg(s.jpeg(&orig_id(n), false));
    }
    assert_eq!(ids([1, 3, 4]), t.kept(), "the least recently used went");
    jpeg(s.jpeg(&orig_id(5), false));
    assert_eq!(ids([1, 4, 5]), t.kept());
    jpeg(t.capped(one).jpeg(&orig_id(5), false));
    assert_eq!(ids([5]), t.kept(), "a store with a smaller cap trims at first use");
}

#[test]
fn a_trim_leaves_room_so_the_next_copies_delete_nothing() {
    let t = T::new();
    for n in 1..=12 {
        t.rig.put_thumb(n, 3000);
    }
    let s = t.capped(10 * t.one());
    for n in 1..=10 {
        jpeg(s.jpeg(&orig_id(n), false));
    }
    assert_eq!(10, t.kept().len());
    jpeg(s.jpeg(&orig_id(11), false));
    assert_eq!(ids(3..=11), t.kept(), "a trim goes down to 90% of the cap");
    jpeg(s.jpeg(&orig_id(12), false));
    assert_eq!(ids(3..=12), t.kept(), "the next copy deletes nothing");
}

#[test]
fn a_thumbnail_that_does_not_open_is_damaged_and_never_kept() {
    let t = T::new();
    let s = t.store();
    t.rig.put_thumb(1, 3000);
    let sealed = t.sealed(1);
    let mut flipped = sealed.clone();
    let mid = flipped.len() / 2;
    flipped[mid] ^= 1;
    t.rig.put(&format!("t/{}", orig_id(1)), &flipped);
    assert_eq!(ThumbResult::Damaged, s.jpeg(&orig_id(1), false));
    t.rig.put_thumb(2, 3000);
    t.rig.put(&format!("t/{}", orig_id(3)), &t.sealed(2));
    assert_eq!(ThumbResult::Damaged, s.jpeg(&orig_id(3), false), "another thumbnail's bytes");
    t.rig.put(&format!("t/{}", orig_id(4)), &sealed[..sealed.len() - 1]);
    assert_eq!(ThumbResult::Damaged, s.jpeg(&orig_id(4), false), "cut short");
    assert!(t.kept().is_empty(), "nothing that did not open was kept");
}

#[test]
fn a_thumbnail_too_big_to_be_ours_is_damaged_and_not_kept() {
    let t = T::new();
    t.rig.put_thumb(1, MAX_SEALED as usize);
    assert!(t.sealed(1).len() as u64 > MAX_SEALED);
    assert_eq!(ThumbResult::Damaged, t.store().jpeg(&orig_id(1), false));
    assert!(t.kept().is_empty());
    t.rig.put(&format!("t/{}", orig_id(2)), &vec![0u8; MAX_SEALED as usize]);
    assert_eq!(ThumbResult::Damaged, t.store().jpeg(&orig_id(2), false), "at the cap itself it is read, and fails its check");
    let plain = t.rig.put_thumb(3, 200_000);
    assert!(plain == jpeg(t.store().jpeg(&orig_id(3), false)));
}

#[test]
fn a_missing_thumbnail_is_none_for_the_rest_of_the_visit() {
    let t = T::new();
    let s = t.store();
    assert_eq!(ThumbResult::None, s.jpeg(&orig_id(7), false));
    assert_eq!(ThumbResult::None, s.jpeg(&orig_id(7), false));
    assert_eq!(1, t.gets(), "asked once");
    let id1 = orig_id(1);
    for bad in [format!("../{}", &id1[3..]), orig_id(0xabcdef).to_uppercase(), format!("{id1}0"), id1[2..].to_owned(), String::new()] {
        assert_eq!(ThumbResult::None, s.jpeg(&bad, false), "{bad}");
    }
    assert_eq!(1, t.gets(), "an id not in its own form is never used as a name or sent");
}

#[test]
fn a_kept_copy_that_no_longer_opens_is_asked_for_again() {
    let t = T::new();
    let plain = t.rig.put_thumb(1, 3000);
    jpeg(t.store().jpeg(&orig_id(1), false));
    let name = format!("{}{}", t.dir(), orig_id(1));
    let mut bent = t.cache.get(&name).unwrap();
    bent[40] ^= 1;
    t.cache.replace(name.clone(), bent).unwrap();
    assert!(plain == jpeg(t.store().jpeg(&orig_id(1), false)));
    assert_eq!(2, t.gets(), "fetched again");
    assert!(t.sealed(1) == t.cache.get(&name).unwrap());
}

#[test]
fn nothing_is_fetched_offline_or_on_mobile_data_unless_allowed() {
    let t = T::new();
    let plain = t.rig.put_thumb(1, 3000);
    let s = t.store();
    t.rig.link.set(Link::Offline);
    assert_eq!(ThumbResult::Unavailable { why: OpenWhy::Offline, refused: None }, s.jpeg(&orig_id(1), true));
    t.rig.link.set(Link::Metered);
    assert_eq!(ThumbResult::Unavailable { why: OpenWhy::NeedsMetered, refused: None }, s.jpeg(&orig_id(1), false));
    assert_eq!(0, t.gets());
    assert!(plain == jpeg(s.jpeg(&orig_id(1), true)));
    assert_eq!(1, t.gets());
}

#[test]
fn consent_withdrawn_refuses_the_next_thumbnail_without_a_request() {
    let t = T::new();
    let plain = t.rig.put_thumb(1, 3000);
    t.rig.put_thumb(2, 3000);
    let s = t.store();
    jpeg(s.jpeg(&orig_id(1), false));
    t.rig.bucket.set_allowed(false);
    let asked = t.rig.bucket.requests().len();
    assert_eq!(ThumbResult::Unavailable { why: OpenWhy::Refused, refused: Some(CloudWhy::NotAllowed) }, s.jpeg(&orig_id(2), false));
    assert_eq!(asked, t.rig.bucket.requests().len());
    assert!(plain == jpeg(s.jpeg(&orig_id(1), false)), "a kept copy needs no request");
}

#[test]
fn leaving_the_screen_ends_a_fetch_in_flight_and_every_later_one() {
    let t = T::new();
    t.rig.put_thumb(1, 3000);
    t.rig.put_thumb(2, 3000);
    let key = format!("t/{}", orig_id(1));
    t.rig.bucket.inject(1, Fault::Slow { ms: 20_000 }, move |s| s.key == key);
    let s = Arc::new(t.store());
    let pending = {
        let s = s.clone();
        std::thread::spawn(move || s.jpeg(&orig_id(1), false))
    };
    let end = Instant::now() + Duration::from_secs(5);
    while t.gets() < 1 {
        assert!(Instant::now() < end, "the thumbnail was asked for");
        std::thread::sleep(Duration::from_millis(5));
    }
    t.reader.close();
    assert_eq!(ThumbResult::Unavailable { why: OpenWhy::Closed, refused: None }, pending.join().unwrap());
    assert_eq!(ThumbResult::Unavailable { why: OpenWhy::Closed, refused: None }, s.jpeg(&orig_id(2), false));
    assert_eq!(1, t.gets());
    assert!(t.kept().is_empty());
}

fn most_at_once(metered: bool) -> usize {
    let t = T::new();
    for n in 1..=12 {
        t.rig.put_thumb(n, 500);
    }
    // The check first, so only thumbnails are in flight below.
    assert_eq!(None, t.reader.check_refusal());
    t.rig.bucket.inject(12, Fault::Slow { ms: 120 }, |s| s.key.starts_with("t/"));
    if metered {
        t.rig.link.set(Link::Metered);
    }
    let s = Arc::new(t.store());
    let all: Vec<_> = (1..=12).map(|n| {
        let s = s.clone();
        std::thread::spawn(move || s.jpeg(&orig_id(n), true))
    }).collect();
    for h in all {
        assert!(matches!(h.join().unwrap(), ThumbResult::Jpeg(_)));
    }
    t.rig.bucket.most_at_once()
}

#[test]
fn at_most_four_thumbnails_are_asked_for_at_once_and_two_on_mobile_data() {
    let most = most_at_once(false);
    assert!((2..=LANES).contains(&most), "at most four lanes: {most}");
    let metered = most_at_once(true);
    assert!((1..=METERED_LANES).contains(&metered), "two on mobile data: {metered}");
}

#[test]
fn another_backup_or_a_newer_format_says_so_before_any_thumbnail_is_asked() {
    let t = T::new();
    t.rig.put_thumb(1, 3000);
    let other_code: [u8; 16] = core::array::from_fn(|i| i as u8 + 90);
    let cases: [(CloudWhy, Box<dyn Fn()>); 2] = [
        (CloudWhy::WrongCode, Box::new(|| t.rig.put("k", &gcb_core::container::seal_key_object(&other_code, &t.rig.master).unwrap()))),
        (CloudWhy::NewerFormat, Box::new(|| t.rig.put("repo.json", br#"{"gcb":3}"#))),
    ];
    for (why, make) in cases {
        t.rig.write_repo();
        make();
        let other = t.rig.reader();
        assert_eq!(ThumbResult::Unavailable { why: OpenWhy::Refused, refused: Some(why) }, t.store_of(&other).jpeg(&orig_id(1), false));
        assert_eq!(0, t.gets(), "{why:?}: no thumbnail was asked for");
        other.close();
    }
    t.rig.write_repo();
    // A bucket that does not answer the check, whatever the client's tries: Try again, and nothing asked of t/.
    let broken = Arc::new(AtomicBool::new(true));
    let b = broken.clone();
    t.rig.bucket.inject(10, Fault::status(503, "SlowDown"), move |s| b.load(Ordering::SeqCst) && s.key == "repo.json");
    let s = t.store();
    assert_eq!(ThumbResult::Unavailable { why: OpenWhy::Unreachable, refused: None }, s.jpeg(&orig_id(1), false));
    assert_eq!(0, t.gets());
    broken.store(false, Ordering::SeqCst);
    let two = t.rig.put_thumb(2, 3000);
    jpeg(s.jpeg(&orig_id(1), false));
    let checks = t.rig.bucket.count(Method::Get, "repo.json");
    assert!(two == jpeg(s.jpeg(&orig_id(2), false)));
    assert_eq!(checks, t.rig.bucket.count(Method::Get, "repo.json"), "the check is kept for the session");
}

#[test]
fn nothing_new_is_kept_when_the_phone_is_low_on_space() {
    let t = T::new();
    let plain = t.rig.put_thumb(1, 3000);
    *t.cache.room.lock().unwrap() = Some(MIN_FREE_BYTES - 1);
    assert!(plain == jpeg(t.store().jpeg(&orig_id(1), false)));
    assert!(t.kept().is_empty());
}

#[test]
fn the_copies_of_another_key_or_place_go_at_first_use_and_clear_removes_every_one() {
    let t = T::new();
    let other = format!("cloud-thumbs/{}/{}", "0".repeat(32), orig_id(9));
    t.cache.replace(other.clone(), vec![0; 10]).unwrap();
    t.rig.put_thumb(1, 3000);
    let s = t.store();
    jpeg(s.jpeg(&orig_id(1), false));
    assert_eq!(None, t.cache.get(&other), "another stamp's folder is gone");
    assert_eq!(ids([1]), t.kept());
    s.clear();
    assert!(t.cache.names().is_empty());
}

#[test]
fn the_cap_is_a_quarter_of_a_gigabyte() {
    assert_eq!(256_000_000, CAP_BYTES, "256 MB as Android counts it");
}

#[test]
fn thumbnails_of_the_last_week_are_trimmed_last_even_by_a_process_that_has_no_list_yet() {
    let t = T::new();
    for n in 1..=6 {
        t.rig.put_thumb(n, 3000);
    }
    let one = t.one();
    let cap = 3 * one + one / 2;
    let week: HashSet<String> = [orig_id(1), orig_id(2)].into();
    let clock = t.clock.clone();
    let dates = Arc::new(move |i: &str| Some(if week.contains(i) { clock.now_ms() - DAY } else { clock.now_ms() - 400 * DAY }));
    let s = t.capped(cap).with_taken(dates);
    for n in 1..=4 {
        jpeg(s.jpeg(&orig_id(n), false));
    }
    assert_eq!(ids([1, 2, 4]), t.kept(), "the old one used longest ago went, not the two of the last week");
    let recent = String::from_utf8(t.cache.get(&format!("{}{RECENT}", t.dir())).unwrap()).unwrap();
    let lines: Vec<&str> = recent.lines().filter(|l| !l.is_empty()).collect();
    assert_eq!(BTreeSet::from([orig_id(1), orig_id(2)]), lines.iter().map(|l| l.split(' ').next().unwrap().to_owned()).collect());
    assert!(lines.iter().all(|l| l.split_once(' ').is_some_and(|(a, b)| a.len() == 64 && b.bytes().all(|c| c.is_ascii_digit()))));
    let cold = t.capped(cap);
    jpeg(cold.jpeg(&orig_id(5), false));
    assert_eq!(ids([1, 2, 5]), t.kept(), "the next process, before its list is read: the week's copies still go last");
    t.clock.advance(8 * DAY);
    let later = t.capped(cap);
    jpeg(later.jpeg(&orig_id(6), false));
    assert_eq!(ids([2, 5, 6]), t.kept(), "a week later they are old ones: the least recently used goes");
    assert_eq!(Some(Vec::new()), t.cache.get(&format!("{}{RECENT}", t.dir())), "and its date is dropped");
}

#[test]
fn a_copy_kept_before_its_date_was_known_learns_it_when_it_is_seen_again() {
    let t = T::new();
    for n in 1..=7 {
        t.rig.put_thumb(n, 3000);
    }
    let one = t.one();
    let cap = 3 * one + one / 2;
    jpeg(t.capped(cap).jpeg(&orig_id(1), false));
    let clock = t.clock.clone();
    let id1 = orig_id(1);
    let s = t.capped(cap).with_taken(Arc::new(move |i: &str| Some(if i == id1 { clock.now_ms() - 3_600_000 } else { 0 })));
    jpeg(s.jpeg(&orig_id(1), false));
    let cold = t.capped(cap);
    for n in 2..=7 {
        jpeg(cold.jpeg(&orig_id(n), false));
    }
    assert_eq!(ids([1, 6, 7]), t.kept());
}

#[test]
fn the_kotlin_buckets_thumbnail_opens_to_its_hash() {
    let (bucket, expected) = kotlin_repo();
    let master = kotlin_master(&bucket, &expected);
    let r = CloudReader::new(ReaderParts {
        make: mem_reads(&bucket, ""),
        master: zeroize::Zeroizing::new(master),
        code: zeroize::Zeroizing::new([0u8; 16]),
        stamp: "s".to_owned(),
        target_id: "t".to_owned(),
        link: Arc::new(SetLink(Mutex::new(Link::Unmetered))),
        lost_ids: HashSet::new(),
        log: Arc::new(VecLog::default()),
    });
    let th = expected.get("thumbnail").unwrap();
    let s = ThumbStore::new(r.clone(), Arc::new(MemStore::new()), Arc::new(ManualClock::new(0)), Arc::new(VecLog::default()));
    // The vectors' code is not this reader's (it opens with the master alone): the check is not what this reads.
    let raw = gcb_core::hex_array::<32>(&text(th, "id")).unwrap();
    let plain = r.open_small(gcb_core::format::KIND_THUMB, &raw, &bucket.get(&format!("t/{}", text(th, "id"))).unwrap()).unwrap();
    assert_eq!(text(th, "sha256"), gcb_core::hash::sha256_hex(&plain));
    assert_eq!(common::s4::int(th, "size") as usize, plain.len());
    drop(s);
}

/// Review L4 (Kotlin's cancellable permit): a tile that scrolled away while it waited for a lane asks for nothing; every
/// lane held by slow tiles, a waiting call cancelled meanwhile sends no request once a lane is free.
#[test]
fn a_tile_that_scrolled_away_while_it_waited_for_a_lane_asks_for_nothing() {
    let t = T::new();
    for n in 1..=LANES as u32 + 1 {
        t.rig.put_thumb(n, 3000);
    }
    let s = Arc::new(t.store());
    s.jpeg(&orig_id(99), false);
    let open = Arc::new(AtomicBool::new(false));
    let o = open.clone();
    t.rig.bucket.inject(LANES, Fault::Slow { ms: 400 }, move |q| !o.load(Ordering::SeqCst) && q.key.starts_with("t/"));
    let slow: Vec<_> = (1..=LANES as u32).map(|n| {
        let s = s.clone();
        std::thread::spawn(move || s.jpeg(&orig_id(n), false))
    }).collect();
    let end = Instant::now() + Duration::from_secs(10);
    while t.gets() < LANES + 1 {
        assert!(Instant::now() < end, "the lanes never filled");
        std::thread::sleep(Duration::from_millis(5));
    }
    let gone = gcb_engine::cancel::Cancel::new();
    let (s2, g) = (s.clone(), gone.clone());
    let waiting = std::thread::spawn(move || s2.jpeg_until(&orig_id(LANES as u32 + 1), false, &g));
    std::thread::sleep(Duration::from_millis(50));
    gone.cancel();
    open.store(true, Ordering::SeqCst);
    for h in slow {
        assert!(matches!(h.join().unwrap(), ThumbResult::Jpeg(_)));
    }
    assert_eq!(ThumbResult::Unavailable { why: OpenWhy::Closed, refused: None }, waiting.join().unwrap());
    assert_eq!(0, t.rig.bucket.count(Method::Get, &format!("t/{}", orig_id(LANES as u32 + 1))), "the scrolled-away tile asked for nothing");
}

#[test]
fn the_kept_copy_of_an_id_deleted_from_the_backup_goes_and_no_other_file_does() {
    let t = T::new();
    let s = t.store();
    for n in 1..=3 {
        t.rig.put_thumb(n, 3000);
        jpeg(s.jpeg(&orig_id(n), false));
    }
    assert_eq!(ids(1..=3), t.kept());
    let names = t.cache.names().len();
    s.forget_id(&orig_id(2));
    assert_eq!(ids([1, 3]), t.kept());
    // A name that is not an id is never joined to the folder; an id nothing is kept of changes nothing.
    for not in [RECENT.to_owned(), format!("../{}", orig_id(1)), format!("{}/", orig_id(1)), orig_id(2), orig_id(9)] {
        s.forget_id(&not);
    }
    assert_eq!(ids([1, 3]), t.kept());
    assert_eq!(t.cache.names().len(), names - 1);
    let asked = t.gets();
    jpeg(s.jpeg(&orig_id(1), false));
    assert_eq!(asked, t.gets(), "what stays still opens with no request");
}
