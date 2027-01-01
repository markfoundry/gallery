//! Kotlin CachePolicyTest, ChunkCacheTest and LibraryCachesTest: what the phone keeps of what was opened and what goes
//! first, on a fake clock, and the cache folders a phone already holds.

mod common;

use gcb_engine::ports::{Clock, Store};
use gcb_engine::repository::files;
use gcb_engine::setup::caches::policy::{self, DAY_MS, GB, HOUR_MS, Kept, MB};
use gcb_engine::setup::caches::{ChunkCache, LibraryCaches, SavedCopies};
use gcb_engine::testkit::{MemBucket, MemStore, Rig, SeqRng};
use std::collections::HashSet;

const NOW: i64 = 1_800_000_000_000;

fn kept(id: &str) -> Kept {
    Kept { id: id.to_owned(), taken_ms: NOW - 400 * DAY_MS, last_access_ms: NOW, bytes: MB }
}

fn k(id: &str, taken_ms: i64, last_access_ms: i64) -> Kept {
    Kept { id: id.to_owned(), taken_ms, last_access_ms, bytes: MB }
}

fn none() -> HashSet<String> {
    HashSet::new()
}

fn set(ids: &[&str]) -> HashSet<String> {
    ids.iter().map(|s| (*s).to_owned()).collect()
}

#[test]
fn an_original_is_kept_a_day_after_it_was_last_opened() {
    let a = kept("a");
    assert_eq!(policy::expires_at_ms(&a, NOW), NOW + 24 * HOUR_MS);
    assert!(!policy::is_expired(&a, NOW + 24 * HOUR_MS - 1));
    assert!(policy::is_expired(&a, NOW + 24 * HOUR_MS));
    assert!(!policy::is_expired(&Kept { last_access_ms: NOW + 20 * HOUR_MS, ..a }, NOW + 30 * HOUR_MS), "opened again: the day starts again");
}

#[test]
fn one_taken_in_the_last_week_is_kept_a_week_after_it_was_last_opened_while_it_is_of_the_last_week() {
    let fresh = k("a", NOW - DAY_MS, NOW);
    assert!(policy::is_recent(fresh.taken_ms, NOW));
    assert_eq!(policy::expires_at_ms(&fresh, NOW), NOW + 7 * DAY_MS);
    assert!(!policy::is_expired(&fresh, NOW + 5 * DAY_MS));
    assert!(policy::is_expired(&fresh, NOW + 7 * DAY_MS));
    let aging = k("b", NOW - 6 * DAY_MS, NOW);
    assert!(!policy::is_expired(&aging, NOW + 20 * HOUR_MS));
    assert!(policy::is_expired(&aging, NOW + 2 * DAY_MS), "judged when asked, not when it was opened");
    assert_eq!(policy::expires_at_ms(&aging, NOW + 2 * DAY_MS), NOW + DAY_MS);
    assert!(policy::is_recent(NOW - 7 * DAY_MS + 1, NOW));
    assert!(!policy::is_recent(NOW - 7 * DAY_MS, NOW));
}

#[test]
fn an_unknown_date_is_never_recent_and_a_date_in_the_future_is_still_bound_by_the_last_open() {
    assert!(!policy::is_recent(0, NOW));
    assert!(!policy::is_recent(-5, NOW));
    assert!(!policy::is_recent(i64::MIN, NOW));
    assert_eq!(policy::expires_at_ms(&k("a", 0, NOW), NOW), NOW + DAY_MS);
    let future = k("b", NOW + 400 * DAY_MS, NOW);
    assert!(policy::is_recent(future.taken_ms, NOW));
    assert_eq!(policy::expires_at_ms(&future, NOW), NOW + 7 * DAY_MS);
    assert!(policy::is_expired(&future, NOW + 7 * DAY_MS));
}

#[test]
fn a_last_open_after_now_counts_as_now_so_a_clock_set_back_never_keeps_a_copy_for_weeks() {
    assert_eq!(policy::expires_at_ms(&k("a", NOW - 400 * DAY_MS, NOW + 30 * DAY_MS), NOW), NOW + DAY_MS);
    assert_eq!(policy::expires_at_ms(&k("b", NOW - DAY_MS, NOW + 30 * DAY_MS), NOW), NOW + 7 * DAY_MS);
}

#[test]
fn the_sizes_are_decimal_and_the_cap_is_the_owners_choice_and_never_the_last_gigabyte() {
    assert_eq!((GB, policy::DEFAULT_CAP, policy::RESERVE_BYTES), (1_000_000_000, 2_000_000_000, 1_000_000_000));
    assert_eq!(policy::CAP_CHOICES, [GB, 2 * GB, 5 * GB, 10 * GB]);
    assert_eq!(policy::cap_or_default(Some(5 * GB as i64)), 5 * GB);
    for other in [None, Some(0), Some(-1), Some(3 * GB as i64), Some(2 * GB as i64 + 1), Some(3i64 << 30), Some(i64::MAX)] {
        assert_eq!(policy::cap_or_default(other), 2 * GB, "{other:?}");
    }
    for n in [1i64, 5, 10] {
        assert_eq!(policy::cap_or_default(Some(n << 30)), n as u64 * GB, "{n} GiB from an earlier build");
    }
    assert_eq!(policy::cap_for(2 * GB, 0, 50 * GB), 2 * GB);
    assert_eq!(policy::cap_for(2 * GB, 1500 * MB, GB), 1500 * MB);
    assert_eq!(policy::cap_for(2 * GB, 1500 * MB, GB + 100 * MB), 1600 * MB);
    assert_eq!(policy::cap_for(2 * GB, 0, GB - 1), 0);
    assert_eq!(policy::cap_for(2 * GB, 0, 0), 0);
    assert_eq!(policy::cap_for(2 * GB, GB, GB - 200 * MB), GB - 200 * MB);
}

#[test]
fn over_the_cap_the_expired_go_first_then_the_earliest_to_expire_then_the_least_recently_opened() {
    let old = NOW - 400 * DAY_MS;
    let list = vec![
        k("old-recently", old, NOW - 2 * HOUR_MS),
        k("expired-late", old, NOW - 30 * HOUR_MS),
        k("week-old-open", NOW - DAY_MS, NOW - 3 * DAY_MS),
        k("old-earlier", old, NOW - 5 * HOUR_MS),
        k("expired-early", old, NOW - 40 * HOUR_MS),
        k("twin-b", old, NOW - 3 * HOUR_MS),
    ];
    assert_eq!(policy::to_evict(&list, &none(), 100 * MB, NOW), vec!["expired-early", "expired-late"]);
    assert_eq!(policy::to_evict(&list, &none(), 2 * MB, NOW), vec!["expired-early", "expired-late", "old-earlier", "twin-b"]);
    assert_eq!(policy::to_evict(&list, &none(), 0, NOW), vec!["expired-early", "expired-late", "old-earlier", "twin-b", "old-recently", "week-old-open"]);
    let week = vec![k("week", NOW - DAY_MS, NOW - 6 * DAY_MS + HOUR_MS), k("old", old, NOW - 2 * HOUR_MS)];
    assert_eq!(policy::to_evict(&week, &none(), MB, NOW), vec!["old"]);
    let same = vec![Kept { id: "opened-now".to_owned(), taken_ms: 0, last_access_ms: NOW, bytes: MB }, Kept { id: "opened-6-days-ago".to_owned(), taken_ms: NOW - DAY_MS, last_access_ms: NOW - 6 * DAY_MS, bytes: MB }];
    assert_eq!(policy::expires_at_ms(&same[0], NOW), policy::expires_at_ms(&same[1], NOW));
    assert_eq!(policy::to_evict(&same, &none(), MB, NOW), vec!["opened-6-days-ago"]);
}

#[test]
fn an_object_open_right_now_never_goes_even_expired_or_over_the_cap() {
    let list = vec![Kept { bytes: 3 * MB, ..k("open", NOW - 400 * DAY_MS, NOW - 50 * HOUR_MS) }, kept("other")];
    assert_eq!(policy::to_evict(&list, &set(&["open"]), 0, NOW), vec!["other"]);
    assert!(policy::to_evict(&list, &set(&["open", "other"]), 0, NOW).is_empty());
}

#[test]
fn a_write_that_does_not_fit_even_with_everything_else_gone_is_not_kept_and_removes_nothing() {
    let old = NOW - 400 * DAY_MS;
    let list = vec![Kept { bytes: 6 * MB, ..k("video", old, NOW) }, Kept { bytes: 2 * MB, ..k("photo", old, NOW - HOUR_MS) }, k("stale", old, NOW - 30 * HOUR_MS)];
    let video = set(&["video"]);
    let admit = |incoming: i64, open: &HashSet<String>, cap: u64| policy::admit(incoming, &list, open, cap, NOW);
    assert_eq!(admit(MB as i64, &video, 20 * MB), policy::Admit { admitted: true, evict: vec!["stale".to_owned()] });
    assert_eq!(admit(2 * MB as i64, &video, 8 * MB), policy::Admit { admitted: true, evict: vec!["stale".to_owned(), "photo".to_owned()] });
    assert_eq!(admit(3 * MB as i64, &video, 8 * MB), policy::Admit { admitted: false, evict: vec![] });
    assert_eq!(admit(3 * MB as i64, &none(), 3 * MB), policy::Admit { admitted: true, evict: vec!["stale".to_owned(), "photo".to_owned(), "video".to_owned()] });
    assert!(policy::admit(0, &[], &none(), 0, NOW).admitted);
    assert!(!policy::admit(1, &[], &none(), 0, NOW).admitted);
    assert!(!policy::admit(-1, &[], &none(), 10, NOW).admitted);
}

#[test]
fn the_free_space_is_asked_at_every_write_through_the_cap_it_gives() {
    for (free, want) in [(3 * GB, 2 * GB), (1500 * MB, 500 * MB)] {
        let mut held = 0u64;
        while held < 8 * GB && policy::admit(MB as i64, &[Kept { bytes: held, ..kept("video") }], &set(&["video"]), policy::cap_for(2 * GB, held, free - held), NOW).admitted {
            held += MB;
        }
        assert_eq!(held, want);
    }
}

#[test]
fn thumbnails_go_least_recently_used_first_and_those_of_the_last_week_last() {
    let old = NOW - 400 * DAY_MS;
    let list = vec![
        k("week-old-unused", NOW - 2 * DAY_MS, NOW - 300 * DAY_MS),
        k("old-used-now", old, NOW),
        k("old-unused", old, NOW - 10 * DAY_MS),
        k("week-used", NOW - HOUR_MS, NOW - 2 * DAY_MS),
        k("unknown-date", 0, NOW - DAY_MS),
    ];
    assert_eq!(policy::thumbs_to_evict(&list, 0, NOW), vec!["old-unused", "unknown-date", "old-used-now", "week-old-unused", "week-used"]);
    assert_eq!(policy::thumbs_to_evict(&list, 3 * MB, NOW), vec!["old-unused", "unknown-date"]);
    assert!(policy::thumbs_to_evict(&list, 5 * MB, NOW).is_empty());
    assert_eq!(policy::thumbs_to_evict(&list, 0, NOW + 8 * DAY_MS), vec!["week-old-unused", "old-unused", "week-used", "unknown-date", "old-used-now"]);
}

#[test]
fn each_open_has_a_folder_of_its_own_and_what_a_killed_process_left_goes_once() {
    let store = MemStore::new();
    let rng = SeqRng::default();
    // A root of this test's own: the once-a-process mark is per root.
    let root = "test-open-a";
    store.replace(format!("{root}/0123456789abcdef0123456789abcdef/original"), vec![0; 10]).unwrap();
    let a = ChunkCache::new_folder(&store, root, &rng).unwrap();
    let b = ChunkCache::new_folder(&store, root, &rng).unwrap();
    assert!(store.names().is_empty(), "a killed process's files are gone before the first folder");
    let hex = a.strip_prefix(&format!("{root}/")).unwrap();
    assert!(a != b && hex.len() == 32 && hex.bytes().all(|c| c.is_ascii_hexdigit()));
    store.replace(format!("{a}/original"), vec![0; 10]).unwrap();
    ChunkCache::sweep_once(&store, root);
    assert!(store.get(&format!("{a}/original")).is_some(), "a start sweep that comes late keeps what is open");
    ChunkCache::sweep(&store, root);
    assert!(store.names().is_empty(), "Stop using takes every folder");
}

fn index(lines: &[(&str, i64, i64, u64)]) -> Vec<u8> {
    let mut t = String::from("sealed-store 1\n");
    for (id, taken, access, bytes) in lines {
        t.push_str(&format!("{id} {taken} {access} {bytes} 4096\n"));
    }
    t.into_bytes()
}

#[test]
fn the_saved_copies_a_kotlin_build_kept_are_counted_swept_and_cleared_under_the_names_a_phone_holds() {
    let rig = Rig::new(&MemBucket::new("h.test", "b"));
    let caches = LibraryCaches::new(rig.host.clone());
    let now = rig.clock.now_ms();
    let (a, b, c) = ("a".repeat(64), "b".repeat(64), "c".repeat(64));
    let dir = format!("{}/s1", files::MEDIA);
    rig.cache.replace(format!("{dir}/index"), index(&[(&a, 0, now, 100), (&b, 0, now - 30 * HOUR_MS, 50)])).unwrap();
    for id in [&a, &b] {
        rig.cache.replace(format!("{dir}/{id}"), vec![1]).unwrap();
        rig.cache.replace(format!("{dir}/{id}.map"), vec![1]).unwrap();
    }
    rig.cache.replace(format!("{}/s2/index", files::MEDIA), index(&[(&c, 0, now, 7)])).unwrap();
    // The other stamp goes, the copy past its day goes, the one opened now is counted.
    assert_eq!(caches.saved_of("s1", policy::DEFAULT_CAP), SavedCopies { count: 1, bytes: 100 });
    assert!(rig.cache.get(&format!("{}/s2/index", files::MEDIA)).is_none(), "another key's or place's copies go");
    assert!(rig.cache.get(&format!("{dir}/{b}")).is_none() && rig.cache.get(&format!("{dir}/{b}.map")).is_none());
    assert!(rig.cache.get(&format!("{dir}/{a}")).is_some());
    assert_eq!(caches.saved_of("s1", policy::DEFAULT_CAP), SavedCopies { count: 1, bytes: 100 }, "the index was written again");
    // A sweep under a cap of nothing takes the rest; clear and forget take the folders.
    caches.sweep_saved(0);
    assert_eq!(caches.saved_of("s1", policy::DEFAULT_CAP), SavedCopies::default());
    rig.cache.replace(format!("{dir}/{a}"), vec![1]).unwrap();
    caches.clear_saved();
    assert!(rig.cache.names().iter().all(|n| !n.starts_with(files::MEDIA)));
    for n in [format!("{}/s/x", files::THUMBS), format!("{}/f/0", files::OPEN), format!("{}/s/y", files::MEDIA)] {
        rig.cache.replace(n, vec![1]).unwrap();
    }
    rig.keep.replace(format!("{}/seg", files::LIBRARY), vec![1]).unwrap();
    caches.forget();
    assert!(rig.cache.names().is_empty(), "{:?}", rig.cache.names());
    assert!(rig.keep.get(&format!("{}/seg", files::LIBRARY)).is_some(), "the saved list is forget_local's, not the caches'");
    caches.forget_saved();
    assert!(rig.keep.names().is_empty());
    assert!(MemStore::new().free_bytes() > 0 && caches.free() > 0, "the cache's free space");
}

#[test]
fn the_saved_thumbnail_and_copy_of_a_gone_id_go_and_no_other_file_does() {
    let rig = Rig::new(&MemBucket::new("h.test", "b"));
    let caches = LibraryCaches::new(rig.host.clone());
    let now = rig.clock.now_ms();
    let stamp = "a".repeat(32);
    let (gone, stays) = ("1".repeat(64), "2".repeat(64));
    let thumbs = format!("{}/{stamp}", files::THUMBS);
    let media = format!("{}/{stamp}", files::MEDIA);
    for id in [&gone, &stays] {
        rig.cache.replace(format!("{thumbs}/{id}"), vec![0; 8]).unwrap();
        rig.cache.replace(format!("{media}/{id}"), vec![1]).unwrap();
        rig.cache.replace(format!("{media}/{id}.map"), vec![1]).unwrap();
    }
    rig.cache.replace(format!("{thumbs}/recent"), Vec::new()).unwrap();
    rig.cache.replace(format!("{media}/index"), index(&[(&gone, 0, now, 100), (&stays, 0, now, 50)])).unwrap();
    // Another key's or place's copies are not this call's.
    rig.cache.replace(format!("{}/{}/{gone}", files::THUMBS, "b".repeat(32)), vec![0; 8]).unwrap();
    let before = rig.cache.names().len();
    // A name that is not an id is never joined to the folder.
    caches.forget_ids(&stamp, &set(&[&gone, &format!("../{stays}"), "recent", "index"]));
    let left = rig.cache.names();
    assert_eq!(left.len(), before - 3, "{left:?}");
    for name in [format!("{thumbs}/{gone}"), format!("{media}/{gone}"), format!("{media}/{gone}.map")] {
        assert!(rig.cache.get(&name).is_none(), "{name}");
    }
    assert_eq!(rig.cache.get(&format!("{media}/index")).unwrap(), index(&[(&stays, 0, now, 50)]), "the index names what is kept");
    assert_eq!(caches.saved_of(&stamp, policy::DEFAULT_CAP), SavedCopies { count: 1, bytes: 50 });
    // Asked again, and of an id nothing is kept of: nothing changes.
    caches.forget_ids(&stamp, &set(&[&gone, &"3".repeat(64)]));
    assert_eq!(rig.cache.names().len(), before - 3);
    assert!(rig.cache.get(&format!("{}/{}/{gone}", files::THUMBS, "b".repeat(32))).is_some(), "another key's or place's thumbnail is not this call's");
}
