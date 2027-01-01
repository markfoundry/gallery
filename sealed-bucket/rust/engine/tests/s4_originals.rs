//! Kotlin `CloudOriginalsTest`: a photo whole or not at all, in memory or in a file of its own that its release removes; a
//! video through a chunk source that reads any position, keeps one window ahead, abandons a window far from a seek and ends at
//! a damaged chunk; nothing on mobile data without the tap. Sizes are smaller than Kotlin's where the case allows (debug AES).
//! Not ported: a backup run's own upload (S3), the saved copies (S2's SealedStore), the player thread's interrupt (no such
//! thing for a Rust thread: the host closes the handle), the 4 GiB video (no synthetic sealer without GCM in the test crate).

use gcb_engine::error::{CloudWhy, OpenWhy};
use gcb_engine::library::chunks::{ChunkError, ChunkSource, CHUNK, HEAD};
use gcb_engine::library::originals::{CloudOriginals, OpenResult, VideoHandle, MEMORY_CHUNKS, OPEN_DIR, RESERVE_BYTES};
use gcb_engine::setup::caches::ChunkCache;
use gcb_engine::library::reader::CloudReader;
use gcb_engine::ports::Link;
use gcb_engine::testkit::s4::{noise, orig_id, seal_original, LibRig};
use gcb_engine::testkit::{Fault, MemStore, SeqRng};
use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

const C: usize = CHUNK as usize;

fn chunk_at(i: u64) -> u64 {
    HEAD + i * (CHUNK + 16)
}

struct T {
    rig: LibRig,
    reader: Arc<CloudReader>,
    sizes: Arc<Mutex<HashMap<String, u64>>>,
    cache: Arc<MemStore>,
}

impl T {
    fn new() -> T {
        let rig = LibRig::new();
        let reader = rig.reader();
        T { rig, reader, sizes: Arc::new(Mutex::new(HashMap::new())), cache: Arc::new(MemStore::new()) }
    }

    fn originals_of(&self, reader: &Arc<CloudReader>) -> CloudOriginals {
        let sizes = self.sizes.clone();
        CloudOriginals::new(reader.clone(), self.cache.clone(), Arc::new(move |id| sizes.lock().unwrap().get(id).copied()), Arc::new(SeqRng::default()))
    }

    fn originals(&self) -> CloudOriginals {
        self.originals_of(&self.reader)
    }

    fn put(&self, n: u32, plain: &[u8]) -> String {
        let id = self.rig.put_original(n, plain);
        self.sizes.lock().unwrap().insert(id.clone(), plain.len() as u64);
        id
    }

    fn put_bytes(&self, n: u32, size: u64, sealed: &[u8]) -> String {
        let id = orig_id(n);
        self.rig.put(&format!("o/{id}"), sealed);
        self.sizes.lock().unwrap().insert(id.clone(), size);
        id
    }

    fn photo(&self, o: &CloudOriginals, id: &str, allow: bool) -> OpenResult {
        o.photo(id, allow, &mut |_, _| {})
    }

    fn files(&self) -> Vec<String> {
        self.cache.names()
    }
}

fn memory(r: OpenResult) -> Vec<u8> {
    match r {
        OpenResult::InMemory(b) => b,
        other => panic!("not in memory: {other:?}"),
    }
}

fn failed(why: OpenWhy) -> OpenResult {
    OpenResult::Failed { why, refused: None, need_bytes: 0 }
}

fn read_from(source: &dyn ChunkSource, position: u64, step: u32) -> Vec<u8> {
    let mut out = Vec::new();
    let mut at = position;
    while let Some(b) = source.read(at, step).unwrap() {
        assert!(!b.is_empty(), "a read gives at least a byte");
        at += b.len() as u64;
        out.extend_from_slice(&b);
    }
    out
}

fn wait_until(what: &str, ok: impl Fn() -> bool) {
    let end = Instant::now() + Duration::from_secs(10);
    while !ok() {
        assert!(Instant::now() < end, "never happened: {what}");
        std::thread::sleep(Duration::from_millis(5));
    }
}

fn read10(source: &dyn ChunkSource, at: u64) -> Result<Option<Vec<u8>>, ChunkError> {
    source.read(at, 10)
}

#[test]
fn every_size_around_a_chunk_boundary_opens_as_a_photo_and_plays_as_a_video_with_its_progress() {
    let t = T::new();
    for (k, size) in [0, 1, C - 1, C, C + 1, 4 * C + 1].into_iter().enumerate() {
        let p = noise(size, size as u64 + 1);
        let id = t.put(k as u32, &p);
        let mut seen = Vec::new();
        assert!(p == memory(t.originals().photo(&id, false, &mut |d, n| seen.push((d, n)))), "photo of {size}");
        assert_eq!((0, size as u64), seen[0]);
        assert_eq!((size as u64, size as u64), *seen.last().unwrap());
        let video = t.originals().video(&id, false);
        assert_eq!(size as u64, video.source.open().unwrap());
        assert!(p == read_from(&*video.source, 0, 300_001), "video of {size}");
        assert_eq!(None, video.source.read(size as u64, 4).unwrap());
        video.close();
    }
}

#[test]
fn a_photo_asks_for_the_head_then_one_window_per_eight_chunks() {
    let t = T::new();
    let p = noise(9 * C + 3, 2);
    let id = t.put(1, &p);
    t.rig.bucket.clear_requests();
    assert!(p == memory(t.photo(&t.originals(), &id, false)));
    assert_eq!(vec![0, chunk_at(0), chunk_at(8)], t.rig.window_starts());
}

#[test]
fn a_video_reads_the_right_bytes_at_any_position() {
    let t = T::new();
    let p = noise(3 * C + 17, 3);
    let v = t.originals().video(&t.put(1, &p), false);
    v.source.open().unwrap();
    let c = CHUNK;
    let mut positions = vec![0u64, 1, c - 2, c - 1, c, c + 1, 2 * c, 3 * c - 1, 3 * c, 3 * c + 16];
    positions.extend(noise(40, 9).chunks(2).map(|b| (u64::from(b[0]) << 8 | u64::from(b[1])) * (p.len() as u64 / 65536)));
    for at in positions {
        let b = v.source.read(at, 4000).unwrap().unwrap();
        assert!((1..=4000).contains(&b.len()), "at {at}");
        assert!(p[at as usize..at as usize + b.len()] == b[..], "at {at}");
        assert!(at % c + b.len() as u64 <= c, "a read never crosses into the next chunk");
    }
    assert_eq!(Some(Vec::new()), v.source.read(5, 0).unwrap());
    assert_eq!(None, v.source.read(p.len() as u64, 10).unwrap());
    v.close();
}

#[test]
fn a_big_photo_goes_to_a_file_of_its_own_that_its_release_removes_and_no_room_says_how_much() {
    let t = T::new();
    let p = noise(3 * C + 9, 4);
    let id = t.put(1, &p);
    let o = t.originals().with_in_memory_max(2 * CHUNK);
    let OpenResult::InCache { name } = t.photo(&o, &id, false) else { panic!("not in the cache") };
    assert!(name.starts_with("cloud-open/") && !name.contains(&id[..16]), "a name of its own: {name}");
    assert!(p == t.cache.get(&name).unwrap());
    o.release(&name);
    assert!(t.files().is_empty());
    *t.cache.room.lock().unwrap() = Some(RESERVE_BYTES + p.len() as u64 - 1);
    assert_eq!(OpenResult::Failed { why: OpenWhy::NoRoom, refused: None, need_bytes: 1 }, t.photo(&o, &id, false));
}

#[test]
fn a_photo_that_fails_or_is_closed_leaves_nothing_behind() {
    let t = T::new();
    let p = noise(9 * C, 5);
    let id = orig_id(1);
    let sealed = seal_original(&t.rig.master, &id, &p);
    let mut bent = sealed.clone();
    bent[chunk_at(8) as usize + 5] ^= 1;
    t.put_bytes(1, p.len() as u64, &bent);
    let o = t.originals().with_in_memory_max(2 * CHUNK);
    assert_eq!(failed(OpenWhy::Damaged), t.photo(&o, &id, false));
    assert!(t.files().is_empty(), "not even the part that opened");
    assert_eq!(failed(OpenWhy::Damaged), t.photo(&t.originals(), &id, false));
    // Closed while its second window is on the way.
    t.rig.put(&format!("o/{id}"), &sealed);
    t.rig.bucket.clear_requests();
    let from = format!("bytes={}-", chunk_at(8));
    t.rig.bucket.inject(1, Fault::Slow { ms: 20_000 }, move |s| s.header("Range").is_some_and(|r| r.starts_with(&from)));
    let reader = t.reader.clone();
    let opener = std::thread::spawn({
        let o = t.originals().with_in_memory_max(2 * CHUNK);
        move || o.photo(&id, false, &mut |_, _| {})
    });
    wait_until("the second window was asked for", || t.rig.window_starts().contains(&chunk_at(8)));
    reader.close();
    assert_eq!(failed(OpenWhy::Closed), opener.join().unwrap());
    assert!(t.files().is_empty());
}

#[test]
fn nothing_opens_that_is_missing_or_unlisted_nor_offline_nor_on_mobile_data_without_the_tap() {
    let t = T::new();
    let p = noise(C + 1, 6);
    let id = t.put(1, &p);
    assert_eq!(failed(OpenWhy::Missing), t.photo(&t.originals(), &orig_id(2), false));
    t.sizes.lock().unwrap().insert(orig_id(3), 100);
    assert_eq!(failed(OpenWhy::Missing), t.photo(&t.originals(), &orig_id(3), false), "listed and not in the bucket");
    let asked = t.rig.bucket.requests().len();
    t.rig.link.set(Link::Offline);
    assert_eq!(failed(OpenWhy::Offline), t.photo(&t.originals(), &id, true));
    t.rig.link.set(Link::Metered);
    assert_eq!(failed(OpenWhy::NeedsMetered), t.photo(&t.originals(), &id, false));
    assert_eq!(Err(ChunkError::NeedsMetered), t.originals().video(&id, false).source.open());
    assert_eq!(asked, t.rig.bucket.requests().len(), "nothing was asked");
    assert!(p == memory(t.photo(&t.originals(), &id, true)));
    assert_eq!(Ok(p.len() as u64), t.originals().video(&id, true).source.open());
    t.rig.link.set(Link::Unmetered);
    t.rig.bucket.set_allowed(false);
    assert_eq!(OpenResult::Failed { why: OpenWhy::Refused, refused: Some(CloudWhy::NotAllowed), need_bytes: 0 }, t.photo(&t.originals(), &id, false));
    t.rig.bucket.set_allowed(true);
    t.reader.close();
    assert_eq!(failed(OpenWhy::Closed), t.photo(&t.originals(), &id, false));
    assert_eq!(Err(ChunkError::Closed), t.originals().video(&id, false).source.open());
}

#[test]
fn a_photo_opened_on_wifi_stops_at_the_next_window_when_the_phone_moves_to_mobile_data_or_loses_the_network() {
    let t = T::new();
    let p = noise(9 * C, 7);
    let id = t.put(1, &p);
    for (to, why) in [(Link::Metered, OpenWhy::NeedsMetered), (Link::Offline, OpenWhy::Offline)] {
        t.rig.link.set(Link::Unmetered);
        t.rig.bucket.clear_requests();
        let link = t.rig.link.clone();
        let r = t.originals().photo(&id, false, &mut |done, _| {
            if done > 0 {
                link.set(to);
            }
        });
        assert_eq!(failed(why), r);
        assert_eq!(vec![0, chunk_at(0)], t.rig.window_starts(), "the head and the first window only");
    }
    t.rig.link.set(Link::Unmetered);
    let link = t.rig.link.clone();
    let r = t.originals().photo(&id, true, &mut |done, _| {
        if done > 0 {
            link.set(Link::Metered);
        }
    });
    assert!(p == memory(r), "with the file's own tap, mobile data goes on");
}

#[test]
fn a_server_that_ignores_range_opens_nothing() {
    let t = T::new();
    let id = t.put(1, &noise(2 * C, 8));
    t.rig.bucket.quirks(|q| q.ignores_range = true);
    assert_eq!(failed(OpenWhy::BadAnswers), t.photo(&t.originals(), &id, false));
    assert_eq!(Err(ChunkError::BadAnswers), t.originals().video(&id, false).source.open());
}

#[test]
fn a_video_keeps_one_window_ahead_of_what_was_read() {
    let t = T::new();
    let p = noise(9 * C, 9);
    let v = t.originals().video(&t.put(1, &p), false);
    v.source.open().unwrap();
    let from = format!("bytes={}-", chunk_at(4));
    t.rig.bucket.inject(1, Fault::Slow { ms: 600 }, move |s| s.header("Range").is_some_and(|r| r.starts_with(&from)));
    read10(&*v.source, 0).unwrap();
    wait_until("the next window was asked for", || t.rig.window_starts().contains(&chunk_at(4)));
    for i in 1..=3u64 {
        assert_eq!(10, read10(&*v.source, i * CHUNK).unwrap().unwrap().len());
    }
    std::thread::sleep(Duration::from_millis(800));
    assert_eq!(vec![0, chunk_at(0), chunk_at(4)], t.rig.window_starts(), "one window ahead, not two");
    let b = read10(&*v.source, 4 * CHUNK + 3).unwrap().unwrap();
    assert!(p[4 * C + 3..4 * C + 13] == b[..]);
    wait_until("and the one after", || t.rig.window_starts().contains(&chunk_at(8)));
    assert_eq!(vec![0, chunk_at(0), chunk_at(4), chunk_at(8)], t.rig.window_starts(), "chunks read from memory asked nothing more");
    v.close();
}

#[test]
fn a_seek_far_from_the_window_in_flight_abandons_it_and_plays_on_at_once() {
    let t = T::new();
    let p = noise(10 * C, 10);
    let v = t.originals().video(&t.put(1, &p), false);
    v.source.open().unwrap();
    let from = format!("bytes={}-", chunk_at(4));
    t.rig.bucket.inject(1, Fault::Slow { ms: 20_000 }, move |s| s.header("Range").is_some_and(|r| r.starts_with(&from)));
    read10(&*v.source, 0).unwrap();
    wait_until("the window ahead is on its slow way", || t.rig.window_starts().contains(&chunk_at(4)));
    let start = Instant::now();
    let b = v.source.read(9 * CHUNK + 5, 100).unwrap().unwrap();
    assert!(start.elapsed() < Duration::from_secs(5), "not held up by the abandoned window");
    assert!(p[9 * C + 5..9 * C + 105] == b[..]);
    let b = v.source.read(5 * CHUNK, 100).unwrap().unwrap();
    assert!(p[5 * C..5 * C + 100] == b[..], "back to the abandoned part: asked again");
    assert!(t.rig.window_starts().iter().filter(|s| **s == chunk_at(4) || **s == chunk_at(5)).count() >= 2);
    v.close();
}

#[test]
fn closing_a_video_ends_its_fetch_and_lets_go_of_its_chunks() {
    let t = T::new();
    let p = noise(9 * C, 11);
    let handle: VideoHandle = t.originals().video(&t.put(1, &p), false);
    handle.source.open().unwrap();
    let from = format!("bytes={}-", chunk_at(4));
    t.rig.bucket.inject(1, Fault::Slow { ms: 20_000 }, move |s| s.header("Range").is_some_and(|r| r.starts_with(&from)));
    read10(&*handle.source, 0).unwrap();
    wait_until("the window ahead is on its slow way", || t.rig.window_starts().contains(&chunk_at(4)));
    assert!(handle.source.memory_bytes() > 0, "chunks are held while it plays");
    assert!(handle.source.memory_bytes() <= MEMORY_CHUNKS as u64 * CHUNK);
    assert!(t.files().is_empty(), "in memory only: a video's decrypted chunks never touch the disk");
    let start = Instant::now();
    handle.close();
    assert!(start.elapsed() < Duration::from_secs(2));
    wait_until("the window in flight ended with the video", || handle.source.fetch_idle());
    assert_eq!(0, handle.source.memory_bytes(), "the chunks are let go");
    assert_eq!(Err(ChunkError::Closed), read10(&*handle.source, 0));
    assert_eq!(Err(ChunkError::Closed), handle.source.open());
}

#[test]
fn a_damaged_chunk_ends_playback_there_and_what_came_before_still_plays() {
    let t = T::new();
    let p = noise(8 * C, 12);
    let id = orig_id(1);
    let mut bent = seal_original(&t.rig.master, &id, &p);
    bent[chunk_at(5) as usize + 9] ^= 1;
    t.put_bytes(1, p.len() as u64, &bent);
    let v = t.originals().video(&id, false);
    v.source.open().unwrap();
    let from = format!("bytes={}-", chunk_at(4));
    t.rig.bucket.inject(1, Fault::Slow { ms: 1_000 }, move |s| s.header("Range").is_some_and(|r| r.starts_with(&from)));
    assert!(p[..10] == read10(&*v.source, 0).unwrap().unwrap()[..]);
    wait_until("the window that holds the damaged chunk is on its way", || t.rig.window_starts().contains(&chunk_at(4)));
    assert!(p[4 * C..4 * C + 10] == read10(&*v.source, 4 * CHUNK).unwrap().unwrap()[..], "its good first chunk plays");
    assert_eq!(Err(ChunkError::Damaged), read10(&*v.source, 5 * CHUNK + 1));
    assert_eq!(10, read10(&*v.source, 2 * CHUNK).unwrap().unwrap().len(), "what played stays readable");
    v.close();
}

#[test]
fn an_object_cut_short_after_it_was_opened_is_damaged_not_unreachable() {
    let t = T::new();
    let p = noise(8 * C, 13);
    let id = orig_id(1);
    let sealed = seal_original(&t.rig.master, &id, &p);
    t.put_bytes(1, p.len() as u64, &sealed);
    let v = t.originals().video(&id, false);
    v.source.open().unwrap();
    t.rig.put(&format!("o/{id}"), &sealed[..chunk_at(1) as usize]);
    assert_eq!(Err(ChunkError::Damaged), read10(&*v.source, 6 * CHUNK));
    v.close();
}

#[test]
fn a_video_plays_with_no_free_space_at_all_and_nothing_of_it_touches_the_store() {
    let t = T::new();
    let p = noise(2 * C + 5, 14);
    let id = t.put(1, &p);
    *t.cache.room.lock().unwrap() = Some(0);
    let v = t.originals().video(&id, false);
    assert_eq!(Ok(p.len() as u64), v.source.open());
    assert!(p == read_from(&*v.source, 0, 250_001));
    assert!(t.files().is_empty());
    v.close();
}

#[test]
fn another_backup_or_a_newer_format_says_so_before_any_original_is_asked() {
    let t = T::new();
    let id = t.put(1, &noise(C, 15));
    let other_code: [u8; 16] = core::array::from_fn(|i| i as u8 + 90);
    let cases: [(CloudWhy, Box<dyn Fn()>); 2] = [
        (CloudWhy::WrongCode, Box::new(|| t.rig.put("k", &gcb_core::container::seal_key_object(&other_code, &t.rig.master).unwrap()))),
        (CloudWhy::NewerFormat, Box::new(|| t.rig.put("repo.json", br#"{"gcb":3}"#))),
    ];
    for (why, make) in cases {
        t.rig.write_repo();
        make();
        t.rig.bucket.clear_requests();
        let other = t.rig.reader();
        let o = t.originals_of(&other);
        assert_eq!(OpenResult::Failed { why: OpenWhy::Refused, refused: Some(why), need_bytes: 0 }, t.photo(&o, &id, false));
        assert_eq!(Err(ChunkError::Refused(why)), o.video(&id, false).source.open());
        assert!(t.rig.window_starts().is_empty(), "{why:?}: no original was asked for");
        other.close();
    }
    t.rig.write_repo();
    assert!(matches!(t.photo(&t.originals(), &id, false), OpenResult::InMemory(_)));
}

#[test]
fn a_video_closed_while_the_check_is_asked_does_not_wait_for_it() {
    let t = T::new();
    let id = t.put(1, &noise(C, 16));
    t.rig.bucket.inject(1, Fault::Slow { ms: 3_000 }, |s| s.key == "repo.json");
    let handle = t.originals().video(&id, false);
    let source = handle.source.clone();
    let opening = std::thread::spawn(move || source.open());
    wait_until("the check was asked", || t.rig.bucket.requests().iter().any(|s| s.key == "repo.json"));
    let started = Instant::now();
    handle.close();
    assert!(started.elapsed() < Duration::from_secs(1));
    assert_eq!(Err(ChunkError::Closed), opening.join().unwrap());
    assert!(t.rig.window_starts().is_empty(), "nothing of the video was asked for");
}

#[test]
fn a_videos_address_names_no_object() {
    let t = T::new();
    let id = t.put(1, &noise(10, 17));
    let o = t.originals();
    let (a, b) = (o.video(&id, false), o.video(&id, false));
    assert!(a.uri.starts_with("cloudvid://"));
    assert!(!a.uri.contains(&id) && !a.uri.contains(&id[..16]) && !a.uri.contains(&id[48..]));
    assert_ne!(a.uri, b.uri);
}

/// Review L3: a big photo's file is named by `ChunkCache::new_folder` (so the start sweep leaves it), and one that lost its
/// start while it was written (its folder deleted under it, then made again by a later chunk) is never handed out.
#[test]
fn a_big_photos_file_swept_while_it_opens_is_never_handed_out_cut() {
    let t = T::new();
    let p = noise(9 * C, 6);
    let id = t.put(1, &p);
    let o = t.originals().with_in_memory_max(2 * CHUNK);
    let OpenResult::InCache { name } = t.photo(&o, &id, false) else { panic!("not in the cache") };
    let folder = name.strip_prefix("cloud-open/").and_then(|n| n.strip_suffix("/original")).expect("cloud-open/<folder>/original");
    assert!(folder.len() == 32 && folder.bytes().all(|b| b.is_ascii_hexdigit()), "a folder of its own: {name}");
    ChunkCache::sweep_once(&*t.cache, OPEN_DIR);
    assert!(p == t.cache.get(&name).unwrap(), "the start sweep leaves what this process opens");
    o.release(&name);
    let cache = t.cache.clone();
    let mut swept = false;
    let r = o.photo(&id, false, &mut |done, total| {
        if done > 0 && done < total && !swept {
            swept = true;
            ChunkCache::sweep(&*cache, OPEN_DIR);
        }
    });
    assert!(swept);
    assert_eq!(OpenResult::Failed { why: OpenWhy::Damaged, refused: None, need_bytes: 0 }, r, "a file missing its start is not the photo");
    assert!(t.files().is_empty(), "and nothing is left behind");
}

/// Review L4 (Kotlin `ensureActive` between windows): a photo whose viewer was dismissed asks for no further window, and
/// leaves nothing behind.
#[test]
fn a_dismissed_photo_asks_for_no_further_window_and_leaves_nothing() {
    let t = T::new();
    let p = noise(17 * C, 8);
    let id = t.put(1, &p);
    let o = t.originals().with_in_memory_max(2 * CHUNK);
    let gone = gcb_engine::cancel::Cancel::new();
    let g = gone.clone();
    let r = o.photo_until(&id, false, &gone, &mut |done, _| {
        if done > 0 {
            g.cancel();
        }
    });
    assert_eq!(OpenResult::Failed { why: OpenWhy::Closed, refused: None, need_bytes: 0 }, r);
    let ranged = t.rig.bucket.requests().iter().filter(|s| s.key == format!("o/{id}") && s.header("Range").is_some()).count();
    assert_eq!(2, ranged, "the head and the first window only");
    assert!(t.files().is_empty());
}
