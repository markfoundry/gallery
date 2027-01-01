//! Kotlin `LibraryIndexTest`: what a visit asks for and keeps, what a second one skips, what goes when a name vanishes, what a
//! damaged or missing segment, the network, the consent and Stop do to it, and what the rows weigh at 100,000 items.

use gcb_engine::error::{CloudError, CloudWhy};
use gcb_engine::library::index::{LibraryIndex, Visit, LANES, MAX_LISTED, MAX_SEGMENTS, MAX_TOKEN};
use gcb_engine::library::merge::IndexStats;
use gcb_engine::library::reader::{CloudReader, MakeReads, ObjectReads, Page, RangedAnswer, S3Head};
use gcb_engine::library::rows::{LibraryHealth, LibraryRows, Marks};
use gcb_engine::library::segments::{SegmentCache, MAX_SEGMENT, MIN_FREE_BYTES};
use gcb_engine::ports::{Link, Method, NoLog, Store};
use gcb_engine::testkit::s4::{entry, id, mem_reads, name, plain, LibRig, TRIES};
use gcb_engine::testkit::{Fault, ManualClock, MemStore};
use std::collections::HashSet;
use std::sync::atomic::{AtomicUsize, Ordering};
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

struct T {
    rig: LibRig,
    keep: Arc<MemStore>,
    clock: Arc<ManualClock>,
    reader: Arc<CloudReader>,
}

impl T {
    fn new() -> T {
        let rig = LibRig::new();
        let reader = rig.reader();
        T { rig, keep: Arc::new(MemStore::new()), clock: Arc::new(ManualClock::new(1_700_000_000_000)), reader }
    }

    fn cache(&self) -> Arc<SegmentCache> {
        Arc::new(SegmentCache::new(self.keep.clone(), &self.reader.stamp, Arc::new(NoLog)))
    }

    /// A new index, as after a restart of the app.
    fn index(&self) -> LibraryIndex {
        self.index_of(self.reader.clone(), Marks::None)
    }

    fn index_of(&self, reader: Arc<CloudReader>, marks: Marks) -> LibraryIndex {
        LibraryIndex::new(reader, self.cache(), marks, self.clock.clone(), Arc::new(NoLog))
    }

    fn fill(&self, segments: u32, from: u32) {
        self.rig.fill(segments, 3, from);
    }

    fn gets(&self) -> Vec<String> {
        self.rig.bucket.requests().into_iter().filter(|s| s.method == Method::Get && s.key.starts_with("x/")).map(|s| s.key).collect()
    }

    fn on_disk(&self) -> HashSet<String> {
        self.keep.names().into_iter().filter_map(|n| n.strip_prefix("cloud-library/x/").map(str::to_owned)).collect()
    }

    /// A phone with about 1 MB free: no segment is kept, the small list file is.
    fn full_phone(&self) {
        let used: u64 = self.keep.names().iter().map(|n| self.keep.get(n).unwrap().len() as u64).sum();
        *self.keep.room.lock().unwrap() = Some(used + (1 << 20));
    }

    fn sealed(&self, n: u32) -> Vec<u8> {
        self.rig.bucket.get(&format!("x/{}", name(n))).unwrap()
    }
}

fn visit(i: &LibraryIndex) -> Visit {
    i.visit(false, &|_, _| {}, None)
}

fn done(v: Visit) -> (LibraryRows, LibraryHealth, i64, IndexStats) {
    match v {
        Visit::Done { rows, health, saved_at_ms, stats } => (rows, health, saved_at_ms, stats),
        other => panic!("not done: {other:?}"),
    }
}

fn ids(rows: &LibraryRows) -> Vec<String> {
    (0..rows.size()).map(|i| rows.id(i)).collect()
}

fn is_x_get(s: &gcb_engine::testkit::Seen) -> bool {
    s.method == Method::Get && s.key.starts_with("x/")
}

fn wait_until(what: &str, ok: impl Fn() -> bool) {
    let end = Instant::now() + Duration::from_secs(10);
    while !ok() {
        assert!(Instant::now() < end, "timed out waiting for {what}");
        std::thread::sleep(Duration::from_millis(5));
    }
}

#[test]
fn a_second_visit_is_the_listing_plus_only_the_segments_that_are_new() {
    let t = T::new();
    t.fill(6, 1);
    let (rows, health, _, _) = done(visit(&t.index()));
    assert_eq!(18, rows.size());
    assert_eq!(6, t.gets().len());
    assert_eq!(1, t.rig.lists(), "one listing page for under 1,000 names");
    assert_eq!(LibraryHealth::default(), health);
    t.rig.bucket.clear_requests();
    let (second, ..) = done(visit(&t.index()));
    assert_eq!(18, second.size());
    assert_eq!(0, t.gets().len(), "the next visit asks for the listing and for nothing else");
    assert_eq!(1, t.rig.lists());
    assert_eq!(ids(&rows), ids(&second));
    t.fill(2, 7);
    t.rig.bucket.clear_requests();
    let (third, ..) = done(visit(&t.index()));
    assert_eq!(24, third.size());
    assert_eq!(HashSet::from([format!("x/{}", name(7)), format!("x/{}", name(8))]), t.gets().into_iter().collect());
    assert_eq!(0, t.rig.writes());
}

#[test]
fn a_name_the_bucket_no_longer_lists_leaves_the_list_and_the_phone() {
    let t = T::new();
    t.fill(5, 1);
    let idx = t.index();
    assert_eq!(15, done(visit(&idx)).0.size());
    assert!(t.on_disk().contains(&name(3)));
    t.rig.remove(&format!("x/{}", name(3)));
    t.rig.bucket.clear_requests();
    let (rows, health, ..) = done(visit(&idx));
    assert_eq!(12, rows.size());
    assert_eq!(1, health.gaps, "the number is a gap now");
    assert_eq!([1, 2, 4, 5].map(name).into_iter().collect::<HashSet<_>>(), t.on_disk(), "gone from the phone, not only from the list");
    assert_eq!(0, t.gets().len());
    assert_eq!(None, idx.entry(&id(7)));
}

#[test]
fn a_segment_that_changed_size_is_fetched_again() {
    let t = T::new();
    t.fill(3, 1);
    let idx = t.index();
    done(visit(&idx));
    let es: Vec<_> = (100..=105).map(entry).collect();
    t.rig.put_segment(&name(2), &plain(2, &es, &[], &[]));
    t.rig.bucket.clear_requests();
    let (rows, ..) = done(visit(&idx));
    assert_eq!(vec![format!("x/{}", name(2))], t.gets());
    assert_eq!(3 + 6 + 3, rows.size());
    assert_eq!(Some(t.sealed(2)), t.keep.get(&format!("cloud-library/x/{}", name(2))), "the new copy, as the bucket holds it");
}

#[test]
fn a_damaged_segment_is_counted_kept_as_fetched_and_not_asked_for_again() {
    let t = T::new();
    t.fill(4, 1);
    let mut damaged = t.sealed(2);
    let mid = damaged.len() / 2;
    damaged[mid] ^= 1;
    t.rig.put(&format!("x/{}", name(2)), &damaged);
    let (rows, health, ..) = done(visit(&t.index()));
    assert_eq!(9, rows.size());
    assert_eq!(LibraryHealth { unreadable: 1, gaps: 1, ..LibraryHealth::default() }, health);
    assert!(health.damaged());
    assert_eq!(Some(damaged), t.keep.get(&format!("cloud-library/x/{}", name(2))), "kept exactly as it came");
    t.rig.bucket.clear_requests();
    let (again, h2, ..) = done(visit(&t.index()));
    assert_eq!(0, t.gets().len(), "it is not fetched on every visit");
    assert_eq!(health, h2);
    assert_eq!(9, again.size());
}

#[test]
fn a_segment_that_is_gone_when_asked_for_is_unreadable_and_asked_for_again_next_time() {
    let t = T::new();
    t.fill(3, 1);
    let gone = format!("x/{}", name(2));
    let key = gone.clone();
    t.rig.bucket.inject(1, Fault::status(404, "NoSuchKey"), move |s| s.method == Method::Get && s.key == key);
    let idx = t.index();
    let (rows, health, ..) = done(visit(&idx));
    assert_eq!(6, rows.size());
    assert_eq!(1, health.unreadable);
    assert!(!t.on_disk().contains(&name(2)), "nothing to keep");
    t.rig.bucket.clear_requests();
    let (again, h2, ..) = done(visit(&idx));
    assert_eq!(vec![gone], t.gets());
    assert_eq!(9, again.size());
    assert_eq!(LibraryHealth::default(), h2);
}

#[test]
fn a_thousand_and_one_strays_are_two_listing_pages_and_never_fetched() {
    let t = T::new();
    t.fill(3, 1);
    for n in 1..=1001 {
        t.rig.put(&format!("x/stray{n:04}"), &[0; 10]);
    }
    let (rows, _, _, stats) = done(visit(&t.index()));
    assert_eq!(2, t.rig.lists(), "one request per 1,000 names");
    assert_eq!(1001, stats.strays);
    assert_eq!(1004, stats.segments);
    assert_eq!(9, rows.size());
    assert_eq!(3, t.gets().len());
}

#[test]
fn a_segment_over_the_cap_is_not_ours_and_is_not_fetched() {
    let t = T::new();
    t.fill(2, 1);
    t.rig.put(&format!("x/{}", name(9)), &vec![0; MAX_SEGMENT as usize + 1]);
    let (rows, health, ..) = done(visit(&t.index()));
    assert_eq!(6, rows.size());
    assert_eq!(1, health.unreadable);
    assert_eq!(HashSet::from([format!("x/{}", name(1)), format!("x/{}", name(2))]), t.gets().into_iter().collect());
    assert!(!t.on_disk().contains(&name(9)));
}

#[test]
fn a_listing_that_goes_round_is_cut_the_list_is_not_whole_and_no_saved_copy_is_dropped() {
    let t = T::new();
    t.fill(4, 1);
    done(visit(&t.index()));
    t.rig.remove(&format!("x/{}", name(4)));
    for n in 1..=1001 {
        t.rig.put(&format!("x/stray{n:04}"), &[0; 10]);
    }
    t.rig.bucket.quirks(|q| q.list_goes_round = true);
    t.rig.bucket.clear_requests();
    let (rows, health, ..) = done(visit(&t.index()));
    assert_eq!(2, t.rig.lists(), "cut at the token it gave before");
    assert!(health.damaged(), "not whole");
    assert_eq!(9, rows.size());
    assert!(t.on_disk().contains(&name(4)), "a listing cut short drops no saved copy");
    t.rig.link.set(Link::Offline);
    let Visit::Offline(Some(saved)) = visit(&t.index()) else { panic!("no saved list offline") };
    assert!(saved.health.damaged(), "offline, the saved list says the same");
}

#[test]
fn more_segments_than_a_list_of_ours_can_have_are_not_read_and_the_list_is_not_whole() {
    let t = T::new();
    for n in 1..=(MAX_SEGMENTS as u32 + 1_500) {
        t.rig.put(&format!("x/{}", name(n)), &[]);
    }
    let (_, health, _, stats) = done(visit(&t.index()));
    assert_eq!(MAX_SEGMENTS / 1000 + 1, t.rig.lists(), "every page up to the cap, and no page after it");
    assert_eq!(0, t.gets().len(), "nothing fetched");
    assert_eq!(MAX_SEGMENTS as u32, stats.segments, "no more names than the cap");
    assert_eq!(MAX_SEGMENTS as u32 + 1, health.unreadable, "the ones listed, and one more for the rest");
}

#[test]
fn a_listing_of_more_objects_than_a_list_of_ours_can_have_is_not_read_to_its_end() {
    let t = T::new();
    t.fill(2, 1);
    for n in 1..=(MAX_LISTED + 1) {
        t.rig.put(&format!("x/stray{n:06}"), &[0]);
    }
    let (rows, health, ..) = done(visit(&t.index()));
    assert_eq!(MAX_LISTED / 1000, t.rig.lists());
    assert!(health.damaged(), "not whole");
    assert_eq!(6, rows.size());
}

#[test]
fn a_server_that_sends_more_than_asked_is_read_only_as_far_as_asked() {
    let t = T::new();
    t.fill(2, 1);
    for n in 1..=4_000 {
        t.rig.put(&format!("x/stray{n:06}"), &[0]);
    }
    t.rig.bucket.quirks(|q| q.list_page_size = Some(5_000));
    let (rows, health, _, stats) = done(visit(&t.index()));
    assert_eq!(1, t.rig.lists());
    assert!(health.damaged(), "what was past the 1,000 asked for was not read: not whole");
    assert_eq!(998, stats.strays, "strays are only counted, and only the ones read");
    assert_eq!(6, rows.size());
}

#[test]
fn a_provider_of_small_pages_still_lists_a_long_bucket_whole() {
    let t = T::new();
    for n in 1..=3_700 {
        t.rig.put(&format!("x/{}", name(n)), &[]);
    }
    t.rig.bucket.quirks(|q| q.list_page_size = Some(10));
    let (_, health, _, stats) = done(visit(&t.index()));
    assert_eq!(370, t.rig.lists());
    assert_eq!(3_700, stats.segments);
    assert_eq!(3_700, health.unreadable, "each name listed (none of them opens), and nothing for a cut");
}

#[test]
fn a_token_too_long_to_be_one_ends_the_listing() {
    let t = T::new();
    t.fill(2, 1);
    // MemBucket's token is the last key in hex: a key this long makes one past MAX_TOKEN.
    let long = "z".repeat(MAX_TOKEN);
    for n in 1..=1_500 {
        t.rig.put(&format!("x/stray{n:06}{long}"), &[0]);
    }
    let (rows, health, ..) = done(visit(&t.index()));
    assert_eq!(1, t.rig.lists(), "not sent back");
    assert!(health.damaged());
    assert_eq!(6, rows.size());
}

#[test]
fn a_full_phone_keeps_only_its_share_of_segments_in_memory() {
    let t = T::new();
    t.fill(4, 1);
    let sizes: Vec<u64> = (1..=4).map(|n| t.sealed(n).len() as u64).collect();
    let cap = 2 * sizes.iter().max().unwrap() + sizes.iter().min().unwrap() / 2;
    assert!(cap < 3 * sizes.iter().min().unwrap());
    t.cache().saved();
    t.full_phone();
    let idx = LibraryIndex::with_memory(t.reader.clone(), t.cache(), Marks::None, t.clock.clone(), Arc::new(NoLog), cap);
    let (rows, health, ..) = done(visit(&idx));
    assert!(t.on_disk().is_empty(), "nothing saved on a full phone");
    assert_eq!(6, rows.size(), "two segments read from memory");
    assert_eq!(2, health.unreadable, "the rest cannot be read, so the list is not whole");
    assert_eq!(4, t.gets().len(), "every segment was fetched");
}

#[test]
fn a_copy_that_cannot_be_kept_on_a_full_phone_is_read_from_memory_for_the_visit() {
    let t = T::new();
    t.fill(4, 1);
    t.cache().saved();
    t.full_phone();
    assert!(t.keep.free_bytes() < MIN_FREE_BYTES);
    let idx = t.index();
    let (rows, ..) = done(visit(&idx));
    assert_eq!(12, rows.size());
    assert!(t.on_disk().is_empty());
    assert_eq!("IMG_5.jpg", idx.entry(&id(5)).unwrap().name, "the entry is read from the copy held in memory");
}

#[test]
fn a_segment_of_a_size_no_sealed_segment_has_is_not_fetched_and_counted_unreadable() {
    let t = T::new();
    t.fill(2, 1);
    for (k, size) in [0usize, 1, 17, 2_000].into_iter().enumerate() {
        t.rig.put(&format!("x/{}", name(10 + k as u32)), &vec![9; size]);
    }
    let (rows, health, ..) = done(visit(&t.index()));
    assert_eq!(6, rows.size());
    let possible = [0u64, 1, 17, 2_000].iter().filter(|s| gcb_core::format::plain_length(gcb_core::format::KIND_INDEX, **s).is_ok()).count();
    assert_eq!(4, health.unreadable);
    assert_eq!(2 + possible, t.gets().len(), "only names of a size a segment can have are asked for");
    t.rig.put_segment(&name(20), &plain(20, &[entry(60)], &[], &[]));
    assert_eq!(7, done(visit(&t.index())).0.size());
    t.rig.put(&format!("x/{}", name(20)), &[9; 17]);
    let (after, h2, ..) = done(visit(&t.index()));
    assert_eq!(6, after.size(), "a saved copy of another size is of another object, and is not read for it");
    assert_eq!(5, h2.unreadable);
}

/// Reads that list one object with another size than it has (Kotlin's `listedSize`).
struct Lying {
    inner: Arc<dyn ObjectReads>,
    key: String,
    size: Arc<Mutex<u64>>,
}

impl ObjectReads for Lying {
    fn list_page(&self, prefix: &str, max_keys: u32, token: Option<&str>) -> Result<Page, CloudError> {
        let mut p = self.inner.list_page(prefix, max_keys, token)?;
        for o in &mut p.objects {
            if o.key == self.key {
                o.size = *self.size.lock().unwrap();
            }
        }
        Ok(p)
    }
    fn get_limited(&self, key: &str, limit: u64) -> Result<Option<Vec<u8>>, CloudError> {
        self.inner.get_limited(key, limit)
    }
    fn get_ranged(&self, key: &str, from: u64, to: u64) -> Result<RangedAnswer, CloudError> {
        self.inner.get_ranged(key, from, to)
    }
    fn head(&self, key: &str) -> Result<Option<S3Head>, CloudError> {
        self.inner.head(key)
    }
}

#[test]
fn a_body_bigger_than_its_listing_said_is_unreadable_and_not_asked_for_again() {
    let t = T::new();
    t.fill(2, 1);
    let big = format!("x/{}", name(9));
    t.rig.put(&big, &vec![0; MAX_SEGMENT as usize + 1]);
    let listed = gcb_core::format::object_length(gcb_core::format::KIND_INDEX, 100).unwrap();
    let size = Arc::new(Mutex::new(listed));
    let inner = mem_reads(&t.rig.bucket, "");
    let (key, s2) = (big.clone(), size.clone());
    let make: MakeReads = Arc::new(move |c| Arc::new(Lying { inner: inner(c), key: key.clone(), size: s2.clone() }) as Arc<dyn ObjectReads>);
    let reader = t.rig.reader_over(make, HashSet::new());
    let index = || t.index_of(reader.clone(), Marks::None);
    let (_, health, ..) = done(visit(&index()));
    assert_eq!(1, health.unreadable);
    assert_eq!(1, t.gets().iter().filter(|k| **k == big).count());
    t.rig.bucket.clear_requests();
    let (_, h2, ..) = done(visit(&index()));
    assert_eq!(1, h2.unreadable);
    assert_eq!(0, t.gets().len(), "not fetched on every visit");
    *size.lock().unwrap() = listed + 32;
    done(visit(&index()));
    assert_eq!(1, t.gets().iter().filter(|k| **k == big).count(), "listed with another size: another object, asked for again");
}

#[test]
fn a_visit_that_fails_part_way_leaves_the_last_whole_list_so_an_offline_visit_shows_no_damage() {
    let t = T::new();
    t.fill(3, 1);
    done(visit(&t.index()));
    t.fill(3, 4);
    t.rig.remove(&format!("x/{}", name(2)));
    let key = format!("x/{}", name(5));
    t.rig.bucket.inject(TRIES, Fault::status(503, "SlowDown"), move |s| s.method == Method::Get && s.key == key);
    let Visit::Unreachable(Some(saved)) = visit(&t.index()) else { panic!("not unreachable with a saved list") };
    assert_eq!(9, saved.rows.size(), "the last whole list");
    assert_eq!(LibraryHealth::default(), saved.health);
    t.rig.link.set(Link::Offline);
    let Visit::Offline(Some(offline)) = visit(&t.index()) else { panic!("no saved list offline") };
    assert_eq!(9, offline.rows.size());
    assert_eq!(LibraryHealth::default(), offline.health, "a segment never fetched is no damage");
    t.rig.link.set(Link::Unmetered);
    let (whole, ..) = done(visit(&t.index()));
    assert_eq!(15, whole.size());
    assert!(!t.on_disk().contains(&name(2)));
}

#[test]
fn a_damaged_list_file_keeps_the_saved_copies_and_the_next_visit_fetches_nothing_again() {
    let t = T::new();
    t.fill(4, 1);
    done(visit(&t.index()));
    t.keep.replace("cloud-library/list.json".to_owned(), b"{ not a list".to_vec()).unwrap();
    assert!(t.index().saved().is_none(), "no list to show until the next visit");
    t.rig.bucket.clear_requests();
    let (rows, health, ..) = done(visit(&t.index()));
    assert_eq!(12, rows.size());
    assert_eq!(LibraryHealth::default(), health);
    assert_eq!(0, t.gets().len(), "the copies were kept");
}

#[test]
fn at_most_four_segments_are_asked_for_at_once_and_four_are_reached() {
    let t = T::new();
    t.fill(16, 1);
    t.rig.bucket.inject(16, Fault::Slow { ms: 120 }, is_x_get);
    done(visit(&t.index()));
    assert_eq!(LANES, t.rig.bucket.most_at_once(), "four at a time, and no more");
    assert_eq!(16, t.gets().len());
}

#[test]
fn leaving_the_screen_midway_keeps_what_came_and_the_next_visit_asks_for_the_rest() {
    let t = T::new();
    t.fill(12, 1);
    t.rig.bucket.inject(12, Fault::Slow { ms: 250 }, is_x_get);
    let idx = Arc::new(t.index());
    let i2 = idx.clone();
    let job = std::thread::spawn(move || visit(&i2));
    wait_until("five segments asked for", || t.gets().len() >= 5);
    t.reader.close();
    assert!(matches!(job.join().unwrap(), Visit::Closed));
    let kept = t.on_disk().len();
    assert!((1..=11).contains(&kept), "some came, not all: {kept}");
    let rig2 = t.rig.reader();
    t.rig.bucket.clear_requests();
    let (rows, ..) = done(visit(&t.index_of(rig2, Marks::None)));
    assert_eq!(36, rows.size());
    assert_eq!(12 - kept, t.gets().len(), "only the rest is asked for");
}

#[test]
fn consent_withdrawn_midway_ends_the_visit_with_its_words_and_keeps_what_came() {
    let t = T::new();
    t.fill(12, 1);
    let seen = Arc::new(AtomicUsize::new(0));
    let (b, s) = (t.rig.bucket.clone(), seen.clone());
    t.rig.bucket.inject(12, Fault::Slow { ms: 100 }, move |r| {
        if is_x_get(r) && s.fetch_add(1, Ordering::SeqCst) + 1 == 3 {
            b.set_allowed(false);
        }
        is_x_get(r)
    });
    let v = visit(&t.index());
    assert!(matches!(v, Visit::Refused(CloudWhy::NotAllowed)), "{v:?}");
    assert!(t.gets().len() <= 3 + LANES, "no more than the ones in flight: {}", t.gets().len());
    assert_eq!(0, t.rig.writes());
    t.rig.bucket.set_allowed(true);
    let kept = t.on_disk().len();
    t.rig.bucket.clear_requests();
    assert_eq!(36, done(visit(&t.index())).0.size());
    assert_eq!(12 - kept, t.gets().len());
}

#[test]
fn a_network_that_changes_midway_stops_the_visit_with_the_network_rule() {
    let t = T::new();
    t.fill(12, 1);
    // One slow rule for the whole test: on the third segment asked for after `to`, the network becomes what it says.
    let phase: Arc<Mutex<Option<(Link, usize)>>> = Arc::default();
    let (p, l) = (phase.clone(), t.rig.link.clone());
    t.rig.bucket.inject(10_000, Fault::Slow { ms: 80 }, move |r| {
        let mut ph = p.lock().unwrap();
        if is_x_get(r)
            && let Some((link, seen)) = ph.as_mut()
        {
            *seen += 1;
            if *seen == 3 {
                l.set(*link);
                *ph = None;
            }
        }
        is_x_get(r)
    });
    let to = |link: Link| *phase.lock().unwrap() = Some((link, 0));
    to(Link::Metered);
    let Visit::NeedsMetered { saved, .. } = visit(&t.index()) else { panic!("not stopped by the network rule") };
    assert!(saved.is_none(), "nothing was saved as a list yet");
    assert!(t.gets().len() <= 3 + LANES, "only the ones already in flight: {}", t.gets().len());
    let kept = t.on_disk().len();
    t.rig.link.set(Link::Unmetered);
    t.fill(12, 13);
    to(Link::Offline);
    assert!(matches!(visit(&t.index()), Visit::Offline(_)));
    t.rig.link.set(Link::Unmetered);
    assert_eq!(72, done(visit(&t.index())).0.size());
    assert_eq!(24, t.on_disk().len(), "everything is saved in the end");
    assert!((1..=11).contains(&kept), "the first visit kept what came before the rule changed: {kept}");
}

#[test]
fn stop_ends_the_requests_in_flight_at_once_and_the_visit_is_closed() {
    let t = T::new();
    t.fill(8, 1);
    t.rig.bucket.inject(8, Fault::Slow { ms: 4_000 }, is_x_get);
    let idx = Arc::new(t.index());
    let i2 = idx.clone();
    let job = std::thread::spawn(move || visit(&i2));
    wait_until("four segments in flight", || t.gets().len() >= 4);
    let started = Instant::now();
    t.reader.close();
    assert!(matches!(job.join().unwrap(), Visit::Closed));
    assert!(started.elapsed() < Duration::from_millis(2_500), "it did not wait for the bucket: {:?}", started.elapsed());
    t.rig.bucket.clear_requests();
    assert!(matches!(visit(&t.index()), Visit::Closed));
    assert!(t.rig.bucket.requests().is_empty(), "a reader that is closed asks for nothing at all");
}

#[test]
fn offline_the_saved_list_is_shown_with_its_age_and_nothing_is_asked() {
    let t = T::new();
    t.fill(4, 1);
    let (rows, health, at, _) = done(visit(&t.index()));
    t.rig.link.set(Link::Offline);
    t.rig.bucket.clear_requests();
    let Visit::Offline(Some(saved)) = visit(&t.index()) else { panic!("no saved list") };
    assert_eq!(12, saved.rows.size());
    assert_eq!(at, saved.saved_at_ms);
    assert_eq!(health, saved.health);
    assert_eq!(ids(&rows), ids(&saved.rows));
    assert!(t.rig.bucket.requests().is_empty(), "no request of any kind");
    let fresh = LibraryIndex::new(t.reader.clone(), Arc::new(SegmentCache::new(Arc::new(MemStore::new()), &t.reader.stamp, Arc::new(NoLog))), Marks::None, t.clock.clone(), Arc::new(NoLog));
    assert!(matches!(visit(&fresh), Visit::Offline(None)));
    assert!(fresh.saved().is_none());
}

#[test]
fn on_mobile_data_nothing_is_asked_until_it_is_allowed_for_the_visit() {
    let t = T::new();
    t.fill(4, 1);
    t.rig.link.set(Link::Metered);
    let Visit::NeedsMetered { estimate_bytes, saved } = visit(&t.index()) else { panic!("not metered") };
    assert!(saved.is_none());
    assert_eq!(0, estimate_bytes);
    assert!(t.rig.bucket.requests().is_empty());
    let (rows, ..) = done(t.index().visit(true, &|_, _| {}, None));
    assert_eq!(12, rows.size());
    t.rig.bucket.clear_requests();
    let Visit::NeedsMetered { estimate_bytes, saved } = visit(&t.index()) else { panic!("not metered") };
    assert_eq!(12, saved.unwrap().rows.size());
    assert_eq!(
        (1..=4).map(|n| t.sealed(n).len() as u64).sum::<u64>() + 300_000,
        estimate_bytes,
        "about what the visit weighs: what is saved of the list, and one page of the bucket's own listing for its few files"
    );
    assert!(t.rig.bucket.requests().is_empty());
}

#[test]
fn a_bucket_that_is_another_backup_or_a_newer_format_gives_no_list_and_asks_for_nothing_more() {
    let t = T::new();
    t.fill(3, 1);
    done(visit(&t.index()));
    let other_code: [u8; 16] = core::array::from_fn(|i| i as u8 + 77);
    t.rig.put("k", &gcb_core::container::seal_key_object(&other_code, &t.rig.master).unwrap());
    t.rig.bucket.clear_requests();
    let v = visit(&t.index_of(t.rig.reader(), Marks::None));
    assert!(matches!(v, Visit::Refused(CloudWhy::WrongCode)), "{v:?}");
    assert_eq!(0, t.rig.bucket.requests().iter().filter(|s| s.key.starts_with("x/") || s.key.is_empty()).count(), "nothing under x/ was asked for");
    t.rig.write_repo();
    t.rig.put("repo.json", br#"{"gcb":3}"#);
    assert!(matches!(visit(&t.index_of(t.rig.reader(), Marks::None)), Visit::Refused(CloudWhy::NewerFormat)));
}

#[test]
fn a_list_that_cannot_be_read_keeps_everything_saved_and_a_failed_segment_is_the_only_one_asked_for_again() {
    let t = T::new();
    t.fill(6, 1);
    let (_, _, at, _) = done(visit(&t.index()));
    let before = t.on_disk();
    t.fill(2, 7);
    t.rig.bucket.inject(TRIES, Fault::status(503, "SlowDown"), |s| s.method == Method::Get && s.key.is_empty() && s.has("list-type"));
    let Visit::Unreachable(Some(saved)) = visit(&t.index()) else { panic!("not unreachable") };
    assert_eq!(18, saved.rows.size());
    assert_eq!(LibraryHealth::default(), saved.health, "a list that is whole as it was, with the age it had");
    assert_eq!(at, saved.saved_at_ms);
    assert_eq!(before, t.on_disk());
    let flaky = format!("x/{}", name(8));
    let key = flaky.clone();
    t.rig.bucket.inject(TRIES, Fault::Drop, move |s| s.method == Method::Get && s.key == key);
    let Visit::Unreachable(Some(second)) = visit(&t.index()) else { panic!("not unreachable") };
    assert_eq!(18, second.rows.size());
    assert_eq!(LibraryHealth::default(), second.health);
    assert_eq!(at, second.saved_at_ms);
    assert!(t.on_disk().contains(&name(7)));
    assert!(!t.on_disk().contains(&name(8)));
    t.rig.bucket.clear_requests();
    assert_eq!(24, done(visit(&t.index())).0.size());
    assert_eq!(vec![flaky], t.gets());
}

#[test]
fn no_saved_list_until_a_visit_has_been_complete_and_the_listed_segments_that_came_are_kept() {
    let t = T::new();
    t.fill(8, 1);
    let idx = t.index();
    assert!(idx.saved().is_none());
    let key = format!("x/{}", name(8));
    t.rig.bucket.inject(TRIES, Fault::Drop, move |s| s.method == Method::Get && s.key == key);
    assert!(matches!(visit(&idx), Visit::Unreachable(None)), "it never completed: no list to show");
    assert!(idx.saved().is_none());
    assert!(t.on_disk().len() >= 7);
    done(visit(&idx));
    assert_eq!(24, idx.saved().unwrap().rows.size());
}

#[test]
fn what_is_on_the_phone_is_the_buckets_own_sealed_bytes_and_nothing_of_a_photo_is_readable_there() {
    let t = T::new();
    t.fill(4, 1);
    assert_eq!(12, done(visit(&t.index())).0.size());
    for n in t.keep.names() {
        let bytes = t.keep.get(&n).unwrap();
        if let Some(seg) = n.strip_prefix("cloud-library/x/") {
            assert_eq!(t.rig.bucket.get(&format!("x/{seg}")).unwrap(), bytes, "as the bucket holds them");
        }
        let text = String::from_utf8_lossy(&bytes);
        for marker in ["IMG_", "DCIM", "image/jpeg", "\"seg\"", "\"seq\"", "h256", "\"mod\""] {
            assert!(!text.contains(marker), "{n} holds {marker}");
        }
    }
    let tops: HashSet<String> = t.keep.names().into_iter().map(|n| n.trim_start_matches("cloud-library/").split('/').next().unwrap().to_owned()).collect();
    assert_eq!(HashSet::from(["x".to_owned(), "list.json".to_owned(), "stamp".to_owned()]), tops);
}

#[test]
fn names_and_folders_are_read_on_demand_and_the_older_copies_are_listed_newest_first() {
    let t = T::new();
    let mut a1 = entry(1);
    // The same bytes written three times (the file's time changed and it was sent again): one file, two older copies.
    let bytes = Some(gcb_engine::testkit::s4::sha("A"));
    (a1.name, a1.modified_ms, a1.at_ms, a1.sha256, a1.size) = ("A.jpg".into(), 5, 1, bytes.clone(), 700);
    let mut a2 = entry(2);
    (a2.name, a2.modified_ms, a2.at_ms, a2.sha256, a2.size) = ("A.jpg".into(), 9, 2, bytes.clone(), 700);
    let mut a3 = entry(3);
    (a3.name, a3.modified_ms, a3.at_ms, a3.sha256, a3.size) = ("A.jpg".into(), 7, 3, bytes, 700);
    let mut b = entry(4);
    (b.name, b.folder, b.taken_ms) = ("B.jpg".into(), "Pictures/".into(), 0);
    t.rig.put_segment(&name(1), &plain(1, &[a1.clone(), b.clone()], &[], &[]));
    t.rig.put_segment(&name(2), &plain(2, &[a2.clone(), a3.clone()], &[], &[]));
    let idx = t.index();
    assert_eq!(None, idx.entry(&a2.id), "nothing yet");
    let (rows, ..) = done(visit(&idx));
    assert_eq!(vec![a2.id.clone(), b.id.clone()], ids(&rows));
    assert_eq!(2, rows.older_count(0));
    assert_eq!(4, rows.entry_count(), "two rows and two older copies");
    assert_eq!(a1.size + a2.size + a3.size + b.size, rows.entry_bytes(), "the bytes of every entry, older copies included");
    assert_eq!(1, rows.index_of(&b.id));
    assert_eq!(-1, rows.index_of(&id(99)));
    let same = |want: &gcb_core::index::Entry, got: Option<gcb_engine::entry::CloudEntry>| {
        let g = got.expect("an entry");
        assert_eq!((&want.id, &want.name, &want.folder, want.size, want.modified_ms, want.at_ms, &want.sha256), (&g.id, &g.name, &g.folder, g.size, g.modified_ms, g.at_ms, &g.sha256));
    };
    same(&a2, idx.entry(&a2.id));
    same(&b, idx.entry(&b.id));
    let older = idx.older_copies(&a2.id);
    assert_eq!(vec![a3.id.clone(), a1.id.clone()], older.iter().map(|e| e.id.clone()).collect::<Vec<_>>());
    same(&a1, idx.entry(&a1.id));
    assert!(idx.older_copies(&b.id).is_empty());
    assert_eq!(None, idx.entry(&id(99)));
    assert_eq!(None, idx.entry("nope"));
}

#[test]
fn the_marks_the_list_carries_are_the_backup_checks_lost_ids_the_missing_key_object_and_the_private_folders() {
    let t = T::new();
    let mut e1 = entry(1);
    e1.folder = "Secret/".into();
    let mut e3 = entry(3);
    (e3.name, e3.modified_ms, e3.sha256, e3.size) = ("IMG_2.jpg".into(), 1, entry(2).sha256, entry(2).size);
    t.rig.put_segment(&name(1), &plain(1, &[e1, entry(2), e3], &[], &[]));
    t.rig.remove("k");
    let lost: HashSet<String> = [id(2), id(3), id(50)].into();
    let marked = t.rig.reader_with(lost);
    let marks = Marks::Each(Arc::new(|f: &str| f == "Secret/"));
    let (rows, health, ..) = done(visit(&t.index_of(marked, marks)));
    assert_eq!(2, rows.size());
    assert!(rows.is_private(rows.index_of(&id(1)) as u32));
    assert!(!rows.is_private(rows.index_of(&id(2)) as u32));
    assert!(rows.lost(rows.index_of(&id(2)) as u32));
    assert!(!rows.lost(rows.index_of(&id(1)) as u32));
    assert_eq!(2, health.lost, "two of the three ids are in the list (one is an older copy)");
    assert!(health.key_object_missing, "the next backup writes k again");
    assert!(!health.damaged());
}

#[test]
fn the_rows_of_what_has_arrived_are_handed_out_at_growing_intervals_and_the_end_is_the_whole_list() {
    let t = T::new();
    for k in 1..=48u32 {
        let es: Vec<_> = (0..3)
            .map(|j| {
                let mut e = entry((k - 1) * 3 + j + 1);
                if j == 0 {
                    e.folder = "Secret/".into();
                }
                e
            })
            .collect();
        t.rig.put_segment(&name(k), &plain(k, &es, &[], &[]));
    }
    t.rig.bucket.inject(48, Fault::Slow { ms: 15 }, is_x_get);
    let hidden: HashSet<String> = (1..=48).map(|k| id((k - 1) * 3 + 1)).collect();
    let lost: HashSet<String> = (1..=48).map(|k| id((k - 1) * 3 + 2)).collect();
    let sizes = Mutex::new(Vec::new());
    let unmarked = Mutex::new(Vec::new());
    let progress = Mutex::new(Vec::new());
    let marked = t.rig.reader_with(lost.clone());
    let idx = t.index_of(marked, Marks::Each(Arc::new(|f: &str| f == "Secret/")));
    let v = idx.visit(
        false,
        &|d, _| progress.lock().unwrap().push(d),
        Some(&|rows: LibraryRows| {
            sizes.lock().unwrap().push(rows.size());
            for i in 0..rows.size() {
                if hidden.contains(&rows.id(i)) && !rows.is_private(i) {
                    unmarked.lock().unwrap().push("not private");
                }
                if lost.contains(&rows.id(i)) && !rows.lost(i) {
                    unmarked.lock().unwrap().push("not lost");
                }
            }
        }),
    );
    let (rows, health, ..) = done(v);
    assert_eq!(144, rows.size());
    assert_eq!(48, (0..rows.size()).filter(|i| rows.is_private(*i)).count());
    assert_eq!(48, health.lost);
    let sizes = sizes.into_inner().unwrap();
    assert!((2..=14).contains(&sizes.len()), "some partial lists: {sizes:?}");
    let mut sorted = sizes.clone();
    sorted.sort();
    assert_eq!(sorted, sizes, "growing");
    assert!(sizes.iter().all(|s| (1..=144).contains(s)));
    assert!(unmarked.into_inner().unwrap().is_empty(), "a part of the list marks what the whole list marks");
    let progress = progress.into_inner().unwrap();
    let mut sorted = progress.clone();
    sorted.sort();
    assert_eq!(sorted, progress, "what is reported never goes down");
    assert_eq!(Some(&48), progress.last());
}

#[test]
fn a_saved_list_is_the_fresh_one_and_a_hundred_thousand_rows_are_under_sixteen_megabytes() {
    let t = T::new();
    let (per, total) = (256u32, 100_000u32);
    let count = total.div_ceil(per);
    for k in 1..=count {
        let es: Vec<_> = ((k - 1) * per..total.min(k * per))
            .map(|i| {
                let mut e = entry(i + 1);
                e.taken_ms = 1_600_000_000_000 + i64::from(i) * 1000;
                e
            })
            .collect();
        t.rig.put_segment(&name(k), &plain(k, &es, &[], &[]));
    }
    assert_eq!(391, count);
    let started = Instant::now();
    let (rows, health, at, _) = done(visit(&t.index()));
    assert_eq!(total, rows.size());
    assert_eq!(total, rows.entry_count());
    assert_eq!(1, t.rig.lists(), "one listing page");
    assert_eq!(count as usize, t.gets().len(), "one request a segment");
    assert!(rows.memory_bytes() < 16 * 1024 * 1024, "the rows weigh {} bytes", rows.memory_bytes());
    assert_eq!(LibraryHealth::default(), health);
    t.rig.bucket.clear_requests();
    let saved = t.index().saved().unwrap();
    assert!(t.rig.bucket.requests().is_empty());
    assert_eq!(total, saved.rows.size());
    let step: Vec<u32> = (0..total).step_by(997).collect();
    assert_eq!(step.iter().map(|i| rows.id(*i)).collect::<Vec<_>>(), step.iter().map(|i| saved.rows.id(*i)).collect::<Vec<_>>());
    assert_eq!(at, saved.saved_at_ms);
    assert!(started.elapsed() < Duration::from_secs(120), "a whole read of 100,000 took {:?}", started.elapsed());
}

#[test]
fn the_contents_are_every_hash_the_list_names_with_its_id() {
    let t = T::new();
    let mut later = entry(1);
    (later.at_ms, later.sha256) = (9, None);
    t.rig.put_segment(&name(1), &plain(1, &[entry(1), entry(2)], &[], &[]));
    t.rig.put_segment(&name(2), &plain(2, &[later, entry(3)], &[], &[]));
    let idx = t.index();
    assert!(idx.contents().is_none(), "no list read yet");
    done(visit(&idx));
    let c = idx.contents().unwrap();
    assert_eq!(3, c.len());
    for n in 1..=3 {
        assert_eq!(vec![(id(n), 1000 + u64::from(n))], c.holders(&entry(n).sha256.unwrap()), "the hash of a write that has none comes from the one that has");
    }
}

#[test]
fn the_kotlin_bucket_is_read_through_a_whole_visit() {
    let (bucket, expected) = kotlin_repo();
    let master = kotlin_master(&bucket, &expected);
    let rig = LibRig { bucket: bucket.clone(), master, ..LibRig::new() };
    // The Kotlin bucket's own repo.json and k (LibRig::new wrote its own into a bucket of its own).
    let Some(gcb_core::json::Value::Str(code)) = expected.get("code") else { panic!() };
    let raw = gcb_core::code::parse(code).unwrap();
    let rig = LibRig { code: *raw, ..rig };
    let reader = rig.reader();
    let idx = LibraryIndex::new(reader, Arc::new(SegmentCache::new(Arc::new(MemStore::new()), "s", Arc::new(NoLog))), Marks::None, Arc::new(ManualClock::new(5)), Arc::new(NoLog));
    let (rows, health, _, stats) = done(visit(&idx));
    let st = expected.get("stats").unwrap();
    assert_eq!(common_int(st, "gaps"), i64::from(stats.gaps));
    assert_eq!(common::s4::format2_bad_lines(), i64::from(health.bad_lines), "read by the format 2 rules");
    // The vectors pin version 1's rows; the library's own fold only the same bytes (`app_rows`).
    let want = common::s4::app_rows(&expected);
    assert_eq!(want.len() as u32, rows.size());
    for (i, (w, older)) in want.iter().enumerate() {
        let wid = common::s4::text(w, "id");
        assert_eq!(wid, rows.id(i as u32));
        let e = idx.entry(&wid).unwrap();
        assert_eq!(common::s4::text(w, "name"), e.name, "the name Kotlin's merge gave");
        assert_eq!(*older, idx.older_copies(&wid).into_iter().map(|e| e.id).collect::<Vec<_>>(), "older copies newest first");
    }
}

mod common;
use common::s4::{int as common_int, kotlin_master, kotlin_repo};

/// Review L12: a saved copy counts only with the size the list says (another copy of that name is not the listed object),
/// and a close while the saved list is read gives no list rather than a short one.
#[test]
fn a_saved_copy_of_another_size_is_not_read_and_a_close_while_reading_the_saved_list_gives_none() {
    let t = T::new();
    t.fill(2, 1);
    done(visit(&t.index()));
    let other: Vec<_> = (20..24).map(entry).collect();
    let sealed = t.rig.sealed_segment(&name(2), &plain(2, &other, &[], &[]));
    t.keep.replace(format!("cloud-library/x/{}", name(2)), sealed).unwrap();
    t.rig.link.set(Link::Offline);
    let Visit::Offline(Some(saved)) = visit(&t.index()) else { panic!("no saved list") };
    assert_eq!(3, saved.rows.size(), "only the copy of the listed size");
    assert_eq!(1, saved.health.unreadable);
    assert_eq!(-1, saved.rows.index_of(&id(20)));
    t.rig.link.set(Link::Unmetered);
    // The session closes while the last saved segment is read: what came before it is not the saved list.
    let reader = t.rig.reader();
    let closing = Arc::new(ClosingStore { inner: t.keep.clone(), at: format!("cloud-library/x/{}", name(2)), reader: reader.clone(), lists: AtomicUsize::new(0) });
    let idx = LibraryIndex::new(reader.clone(), Arc::new(SegmentCache::new(closing, &reader.stamp, Arc::new(NoLog))), Marks::None, t.clock.clone(), Arc::new(NoLog));
    assert!(idx.saved().is_none(), "a close while the saved list is read gives none, not a short list");
    assert!(reader.closed());
}

/// `inner`, but reading `at` closes `reader` first (a close that lands while a saved segment opens); listings counted.
struct ClosingStore {
    inner: Arc<MemStore>,
    at: String,
    reader: Arc<CloudReader>,
    lists: AtomicUsize,
}

impl Store for ClosingStore {
    fn read(&self, name: String) -> Result<Option<Vec<u8>>, gcb_engine::ports::PortError> {
        if name == self.at {
            self.reader.close();
        }
        self.inner.read(name)
    }
    fn read_range(&self, name: String, offset: u64, len: u64) -> Result<Option<Vec<u8>>, gcb_engine::ports::PortError> {
        if name == self.at {
            self.reader.close();
        }
        self.inner.read_range(name, offset, len)
    }
    fn replace(&self, name: String, bytes: Vec<u8>) -> Result<(), gcb_engine::ports::PortError> {
        self.inner.replace(name, bytes)
    }
    fn append(&self, name: String, bytes: Vec<u8>) -> Result<(), gcb_engine::ports::PortError> {
        self.inner.append(name, bytes)
    }
    fn delete(&self, name: String) -> Result<(), gcb_engine::ports::PortError> {
        self.inner.delete(name)
    }
    fn list(&self, prefix: String) -> Result<Vec<gcb_engine::ports::StoreEntry>, gcb_engine::ports::PortError> {
        self.lists.fetch_add(1, Ordering::SeqCst);
        self.inner.list(prefix)
    }
    fn touch(&self, name: String) -> Result<(), gcb_engine::ports::PortError> {
        self.inner.touch(name)
    }
    fn free_bytes(&self) -> u64 {
        self.inner.free_bytes()
    }
    fn locate(&self, name: String) -> Option<String> {
        self.inner.locate(name)
    }
}

/// Review L10: a visit lists the saved copies' folder a few times, not once a segment (a host that lists a whole folder
/// would pay for every name).
#[test]
fn a_visit_lists_the_saved_copies_once_not_once_a_segment() {
    let t = T::new();
    t.fill(40, 1);
    let counting = Arc::new(ClosingStore { inner: t.keep.clone(), at: String::new(), reader: t.reader.clone(), lists: AtomicUsize::new(0) });
    let idx = || LibraryIndex::new(t.reader.clone(), Arc::new(SegmentCache::new(counting.clone(), &t.reader.stamp, Arc::new(NoLog))), Marks::None, t.clock.clone(), Arc::new(NoLog));
    assert_eq!(120, done(visit(&idx())).0.size());
    let first = counting.lists.swap(0, Ordering::SeqCst);
    assert!(first <= 6, "a first visit listed the folder {first} times");
    assert_eq!(120, done(visit(&idx())).0.size());
    let second = counting.lists.load(Ordering::SeqCst);
    assert!(second <= 6, "a second visit listed the folder {second} times");
}

/// Review L7 (Kotlin `cancelAndJoin`): a stopped visit ends at its next look, with what it fetched saved; the next one
/// reads on from there.
#[test]
fn a_stopped_visit_ends_at_its_next_look_and_the_next_one_reads_on() {
    let t = T::new();
    t.fill(40, 1);
    t.rig.bucket.inject(40, Fault::Slow { ms: 600 }, |s| s.method == Method::Get && s.key.starts_with("x/"));
    let idx = t.index();
    let (v, took, asked) = std::thread::scope(|sc| {
        let h = sc.spawn(|| visit(&idx));
        let end = Instant::now() + Duration::from_secs(10);
        while t.rig.segment_gets() == 0 {
            assert!(Instant::now() < end, "no segment was asked for");
            std::thread::sleep(Duration::from_millis(5));
        }
        let at = Instant::now();
        idx.stop_read();
        let v = h.join().unwrap();
        (v, at.elapsed(), t.rig.segment_gets())
    });
    assert!(matches!(v, Visit::Closed), "{v:?}");
    assert!(took < Duration::from_millis(3000), "it ended at its next look, not after every segment: {took:?}");
    assert!(asked < 40, "{asked} segments asked");
    assert_eq!(120, done(visit(&idx)).0.size(), "the next visit reads on");
}
