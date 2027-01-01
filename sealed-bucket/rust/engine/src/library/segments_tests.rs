//! Kotlin `SegmentCacheTest`: sealed bytes exactly as fetched, dropped when the bucket stops listing them or their size changes.

use super::*;
use crate::ports::NoLog;
use crate::testkit::MemStore;

fn store() -> Arc<MemStore> {
    Arc::new(MemStore::new())
}

fn cache(keep: &Arc<MemStore>, stamp: &str) -> SegmentCache {
    SegmentCache::new(keep.clone(), stamp, Arc::new(NoLog))
}

fn name(n: u32) -> String {
    format!("{n:032x}")
}

fn bytes(n: u32, size: usize) -> Vec<u8> {
    (0..size).map(|i| (i as u32).wrapping_mul(31).wrapping_add(n * 17) as u8).collect()
}

fn files(keep: &MemStore) -> BTreeMap<String, Vec<u8>> {
    keep.names().into_iter().filter_map(|n| n.strip_prefix(DIR).map(|s| (s.to_owned(), keep.get(&n).unwrap()))).collect()
}

fn set(names: &[String]) -> HashSet<String> {
    names.iter().cloned().collect()
}

#[test]
fn a_segment_is_kept_byte_for_byte_as_fetched_and_found_by_size_and_name() {
    let keep = store();
    let c = cache(&keep, "s1");
    let all: BTreeMap<String, Vec<u8>> = (1..=5).map(|n| (name(n), bytes(n, 1000 + n as usize))).collect();
    for (n, b) in &all {
        assert!(c.save(n, b));
    }
    assert_eq!(all, files(&keep), "exactly what was given, nothing added and nothing changed");
    for (n, b) in &all {
        assert_eq!(Some(b.clone()), c.read(n));
        assert!(c.has(n, b.len() as u64));
        assert!(!c.has(n, b.len() as u64 + 1), "another size is another object");
    }
    assert_eq!(all.keys().cloned().collect::<HashSet<_>>(), c.saved());
    assert_eq!(all.values().map(|b| b.len() as u64).sum::<u64>(), c.bytes());
    assert_eq!(None, c.read(&name(99)));
    assert!(!c.has(&name(99), 10));
    assert_eq!(all.get(&name(3)).cloned(), cache(&keep, "s1").read(&name(3)), "a later run reads the same copies");
}

#[test]
fn a_copy_the_bucket_no_longer_lists_or_that_changed_size_is_removed() {
    let keep = store();
    let c = cache(&keep, "s1");
    for n in 1..=5 {
        c.save(&name(n), &bytes(n, 100 * n as usize));
    }
    let listed: HashMap<String, u64> = [(name(1), 100), (name(2), 999), (name(4), 400), (name(6), 5)].into();
    c.retain(&listed);
    assert_eq!(set(&[name(1), name(4)]), files(&keep).keys().cloned().collect());
    assert!(c.has(&name(1), 100));
    assert_eq!(None, c.read(&name(2)));
    assert_eq!(None, c.read(&name(3)));
}

#[test]
fn a_different_stamp_drops_everything_and_the_same_one_keeps_it() {
    let keep = store();
    let c = cache(&keep, "stamp-a");
    for n in 1..=3 {
        c.save(&name(n), &bytes(n, 3000));
    }
    c.remember(&Manifest { names: vec![(name(1), 3000)], saved_at_ms: 5, ..Manifest::default() });
    assert_eq!(set(&[name(1), name(2), name(3)]), cache(&keep, "stamp-a").saved(), "the same key and place: kept");
    assert!(cache(&keep, "stamp-a").manifest().is_some());
    let other = cache(&keep, "stamp-b");
    assert!(other.saved().is_empty(), "another key or place: nothing of the other is read");
    assert_eq!(None, other.read(&name(1)));
    assert!(other.manifest().unwrap().names.is_empty());
    assert!(files(&keep).is_empty());
    assert!(cache(&keep, "stamp-a").saved().is_empty(), "the first stamp's copies are not back");
}

#[test]
fn a_list_file_that_is_damaged_is_no_list_and_the_copies_stay_under_the_same_stamp() {
    let keep = store();
    let c = cache(&keep, "s1");
    c.save(&name(1), &bytes(1, 3000));
    let m = Manifest { names: vec![(name(1), 3000)], strays: 2, saved_at_ms: 9, ..Manifest::default() };
    c.remember(&m);
    let big = "x".repeat(4 * 1024 * 1024 + 1);
    let damage = ["", "not json", "{}", r#"{"stamp":"s1","at":1,"strays":0,"names":[["../etc",1]]}"#, r#"{"stamp":"s1","at":1,"strays":0,"names":"x"}"#, big.as_str()];
    for damaged in damage {
        keep.replace(MANIFEST.to_owned(), damaged.as_bytes().to_vec()).unwrap();
        let again = cache(&keep, "s1");
        assert!(again.manifest().is_none_or(|m| m.saved_at_ms == 0 && m.names.is_empty()), "{}", &damaged[..damaged.len().min(40)]);
        assert_eq!(set(&[name(1)]), again.saved(), "the copies stay, to be listed again");
        c.remember(&m);
    }
    // With the stamp file gone too nothing says whose they are: they go.
    keep.replace(MANIFEST.to_owned(), b"not json".to_vec()).unwrap();
    keep.delete(STAMP.to_owned()).unwrap();
    assert!(cache(&keep, "s1").saved().is_empty());
    cache(&keep, "s1").save(&name(2), &bytes(2, 10));
    keep.replace(MANIFEST.to_owned(), b"not json".to_vec()).unwrap();
    assert!(cache(&keep, "s2").saved().is_empty(), "another stamp drops them whatever the list file says");
}

#[test]
fn the_list_and_the_new_fields_are_remembered_and_an_unknown_name_in_them_is_no_list() {
    let keep = store();
    let c = cache(&keep, "s1");
    assert!(c.remember(&Manifest { names: vec![(name(1), 3000)], saved_at_ms: 9, cut: true, too_big: [(name(2), 1234)].into(), ..Manifest::default() }));
    let m = cache(&keep, "s1").manifest().unwrap();
    assert!(m.cut);
    assert_eq!(BTreeMap::from([(name(2), 1234)]), m.too_big);
    keep.replace(MANIFEST.to_owned(), br#"{"v":1,"stamp":"s1","at":1,"strays":0,"names":[],"big":[["../x",1]]}"#.to_vec()).unwrap();
    assert!(cache(&keep, "s1").manifest().is_none_or(|m| m.saved_at_ms == 0));
}

#[test]
fn the_list_file_is_the_one_kotlin_writes_and_kotlins_is_read() {
    let keep = store();
    let c = cache(&keep, "s1");
    c.remember(&Manifest { names: vec![(name(30), 10), (name(2), 20)], strays: 4, saved_at_ms: 1_800_000_000_123, cut: true, too_big: [(name(7), 99)].into(), unlisted_at_ms: 1_800_000_000_456 });
    let written = String::from_utf8(keep.get(MANIFEST).unwrap()).unwrap();
    let want = format!(
        r#"{{"v":1,"stamp":"s1","at":1800000000123,"strays":4,"names":[["{}",10],["{}",20]],"cut":true,"unlisted":1800000000456,"big":[["{}",99]]}}"#,
        name(30),
        name(2),
        name(7)
    );
    assert_eq!(want, written);
    assert_eq!(Some(b"s1".to_vec()), keep.get(STAMP));
    // Kotlin's own file, as Android writes it (no cut, no big), is read as it is.
    let kotlin = format!(r#"{{"v":1,"stamp":"s1","at":77,"strays":0,"names":[["{}",3000]]}}"#, name(1));
    keep.replace(MANIFEST.to_owned(), kotlin.into_bytes()).unwrap();
    let m = cache(&keep, "s1").manifest().unwrap();
    assert_eq!((vec![(name(1), 3000)], 77, false, 0), (m.names, m.saved_at_ms, m.cut, m.unlisted_at_ms));
}

fn oid(n: u32) -> String {
    format!("{n:064x}")
}

#[test]
fn the_time_unnamed_files_were_seen_is_kept_with_the_listing_and_a_rewrite_of_kotlins_file_keeps_it() {
    let keep = store();
    let c = cache(&keep, "s1");
    assert!(c.remember(&Manifest { names: vec![(name(1), 3000)], strays: 2, saved_at_ms: 9, cut: true, ..Manifest::default() }));
    assert!(c.note_unlisted(500));
    let m = cache(&keep, "s1").manifest().unwrap();
    assert_eq!((vec![(name(1), 3000)], 2, 9, true, 500), (m.names.clone(), m.strays, m.saved_at_ms, m.cut, m.unlisted_at_ms));
    assert!(c.note_unlisted(500), "the same time again");
    assert!(c.note_unlisted(0));
    assert!(!String::from_utf8(keep.get(MANIFEST).unwrap()).unwrap().contains("unlisted"), "0 is not written, as Kotlin");
    // Kotlin's file with the field: read, and anything but a number is 0.
    let kotlin = format!(r#"{{"v":1,"stamp":"s1","at":77,"strays":0,"names":[["{}",3000]],"unlisted":1234}}"#, name(1));
    keep.replace(MANIFEST.to_owned(), kotlin.into_bytes()).unwrap();
    assert_eq!(1234, cache(&keep, "s1").manifest().unwrap().unlisted_at_ms);
    keep.replace(MANIFEST.to_owned(), br#"{"v":1,"stamp":"s1","at":77,"strays":0,"names":[],"unlisted":"x"}"#.to_vec()).unwrap();
    assert_eq!(0, cache(&keep, "s1").manifest().unwrap().unlisted_at_ms);
}

#[test]
fn a_head_is_kept_as_it_came_under_its_id_and_only_an_id_ever_names_one() {
    let keep = store();
    let c = cache(&keep, "s1");
    let head = bytes(3, 2088);
    assert!(c.head(&oid(1)).is_none());
    assert!(c.save_head(&oid(1), &head));
    assert_eq!(Some(head.clone()), keep.get(&format!("cloud-library/h/{}", oid(1))));
    assert_eq!(Some(head.clone()), cache(&keep, "s1").head(&oid(1)), "a new cache (a later visit) reads it");
    for bad in ["", "../x", &name(1), &oid(0xabc).to_uppercase(), &format!("{}0", oid(1))] {
        assert!(!c.save_head(bad, &head), "{bad}");
        assert!(c.head(bad).is_none());
    }
    assert!(!c.save_head(&oid(2), &bytes(1, 4097)), "over a head's size");
    *keep.room.lock().unwrap() = Some(1 << 20);
    assert!(!c.save_head(&oid(2), &head), "the phone is low on room");
    *keep.room.lock().unwrap() = None;
    // Another stamp drops the heads with the rest.
    assert!(cache(&keep, "s2").head(&oid(1)).is_none());
}

#[test]
fn only_the_heads_of_the_objects_still_unnamed_stay_and_clear_takes_them_all() {
    let keep = store();
    let c = cache(&keep, "s1");
    for n in 1..=4 {
        assert!(c.save_head(&oid(n), &bytes(n, 2088)));
    }
    c.retain_heads(&HashSet::from([oid(2), oid(4), oid(9)]));
    assert_eq!((false, true, false, true), (c.head(&oid(1)).is_some(), c.head(&oid(2)).is_some(), c.head(&oid(3)).is_some(), c.head(&oid(4)).is_some()));
    c.save(&name(1), &bytes(1, 3000));
    c.retain(&HashMap::new());
    assert!(c.head(&oid(2)).is_some(), "the listing of x/ does not judge the heads");
    c.clear();
    assert!(c.head(&oid(2)).is_none() && c.head(&oid(4)).is_none());
}

#[test]
fn no_more_heads_are_kept_than_one_look_keeps_names() {
    let keep = store();
    let c = cache(&keep, "s1");
    assert!(c.saved().is_empty());
    for n in 0..MAX_HEADS as u32 {
        keep.replace(format!("cloud-library/h/{}", oid(n)), vec![1]).unwrap();
    }
    assert!(!c.save_head(&oid(90_000), &bytes(1, 2088)), "the folder is full");
    c.retain_heads(&(0..10).map(oid).collect());
    assert!(c.save_head(&oid(90_000), &bytes(1, 2088)), "counted again after a retain");
}

#[test]
fn the_last_listing_is_remembered_in_the_buckets_order_with_its_age_and_its_strays() {
    let keep = store();
    let c = cache(&keep, "s1");
    assert!(c.manifest().is_none_or(|m| m.saved_at_ms == 0), "nothing listed yet: no age");
    let order = vec![(name(30), 10), (name(2), 20), (name(255), 30), (name(2), 20)];
    assert!(c.remember(&Manifest { names: order.clone(), strays: 4, saved_at_ms: 1_800_000_000_123, ..Manifest::default() }));
    let m = cache(&keep, "s1").manifest().unwrap();
    assert_eq!(order, m.names);
    assert_eq!(4, m.strays);
    assert_eq!(1_800_000_000_123, m.saved_at_ms);
}

#[test]
fn a_write_that_fails_leaves_the_older_copy_whole() {
    let keep = store();
    let c = cache(&keep, "s1");
    assert!(c.save(&name(1), &bytes(1, 3000)));
    keep.broken.store(true, Ordering::SeqCst);
    assert!(!c.save(&name(1), &bytes(2, 4000)));
    assert!(!c.remember(&Manifest::default()));
    keep.broken.store(false, Ordering::SeqCst);
    assert_eq!(Some(bytes(1, 3000)), c.read(&name(1)));
    assert!(c.save(&name(1), &bytes(2, 4000)));
    assert_eq!(Some(bytes(2, 4000)), c.read(&name(1)));
}

#[test]
fn nothing_new_is_kept_when_the_phone_is_low_on_room_or_the_copy_is_too_big() {
    let keep = store();
    let c = cache(&keep, "s1");
    c.saved();
    let used: u64 = keep.names().iter().map(|n| keep.get(n).unwrap().len() as u64).sum();
    *keep.room.lock().unwrap() = Some(used + MIN_FREE_BYTES - 1);
    assert!(!c.save(&name(1), &bytes(1, 10)));
    assert!(files(&keep).is_empty());
    *keep.room.lock().unwrap() = None;
    assert!(!c.save(&name(2), &vec![0; MAX_SEGMENT as usize + 1]), "not a segment of ours");
    assert!(c.save(&name(3), &vec![0; MAX_SEGMENT as usize]));
}

#[test]
fn only_a_segments_own_name_ever_touches_the_store() {
    let keep = store();
    let c = cache(&keep, "s1");
    let bad = ["".to_owned(), format!("../{}", "a".repeat(29)), "A".repeat(32), "a".repeat(31), "a".repeat(33), "g".repeat(32), format!("{}.tmp", "a".repeat(32)), format!("a/{}", "a".repeat(30))];
    for b in &bad {
        assert!(!c.save(b, &bytes(1, 10)), "{b}");
        assert_eq!(None, c.read(b));
        assert!(!c.has(b, 10));
        c.drop_copy(b);
    }
    assert!(keep.names().iter().all(|n| n == MANIFEST || n == STAMP), "{:?}", keep.names());
}

#[test]
fn lanes_writing_at_once_leave_every_copy_whole() {
    let keep = store();
    let c = Arc::new(cache(&keep, "s1"));
    let all: Vec<(String, Vec<u8>)> = (1..=64).map(|n| (name(n), bytes(n, 5000))).collect();
    std::thread::scope(|s| {
        for part in all.chunks(16) {
            let c = c.clone();
            s.spawn(move || part.iter().for_each(|(n, b)| assert!(c.save(n, b))));
        }
    });
    assert_eq!(all.into_iter().collect::<BTreeMap<_, _>>(), files(&keep));
}

#[test]
fn two_caches_over_one_store_never_break_each_others_writes() {
    let keep = store();
    let a = cache(&keep, "s1");
    a.saved();
    std::thread::scope(|s| {
        s.spawn(|| {
            for i in 0..300u32 {
                assert!(a.save(&name(i % 8), &bytes(i, 2000)));
                assert!(a.remember(&Manifest { names: vec![(name(i % 8), 2000)], saved_at_ms: 1000 + i64::from(i), ..Manifest::default() }));
            }
        });
        s.spawn(|| {
            for i in 0..300u32 {
                let b = cache(&keep, "s1");
                b.saved();
                b.retain(&(0..8).map(|n| (name(n), 2000)).collect());
                assert!(b.remember(&Manifest { names: vec![(name(1), 2000)], strays: 1, saved_at_ms: 5000 + i64::from(i), ..Manifest::default() }));
            }
        });
    });
    assert!(cache(&keep, "s1").manifest().is_some_and(|m| m.saved_at_ms > 0), "the list file is whole");
}

#[test]
fn clear_removes_everything_and_the_cache_is_usable_again() {
    let keep = store();
    let c = cache(&keep, "s1");
    for n in 1..=3 {
        c.save(&name(n), &bytes(n, 3000));
    }
    c.remember(&Manifest { names: vec![(name(1), 3000)], saved_at_ms: 7, ..Manifest::default() });
    c.clear();
    assert!(keep.names().is_empty());
    assert!(c.saved().is_empty());
    assert!(c.save(&name(9), &bytes(9, 3000)));
    assert_eq!(Some(bytes(9, 3000)), c.read(&name(9)));
    SegmentCache::forget(&*keep);
    assert!(keep.names().is_empty());
}
