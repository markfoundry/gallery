//! Kotlin `CloudChunksTest`: every size around a chunk boundary, a changed chunk failing only the windows that touch it, each
//! chunk's own place, and every answer that is not exactly the range asked refused, never misread. Not ported: the crafted
//! counters and last flags (no GCM in the test crate: two swapped chunks stand in), and the 4 GiB synthetic object (its
//! arithmetic is `chunks_tests.rs`).

mod common;

use common::s4::{int, kotlin_master, kotlin_repo, list, text};
use gcb_engine::library::chunks::{self, check, head, window, ChunkError, ChunkedObject, CHUNK, HEAD, PHOTO_WINDOW};
use gcb_engine::library::reader::{CloudReader, RangedAnswer, ReaderParts};
use gcb_engine::testkit::s4::{mem_reads, noise, orig_id, seal_original, seal_original_as, LibRig};
use gcb_engine::testkit::VecLog;
use std::collections::HashSet;
use std::sync::Arc;
use zeroize::Zeroizing;

const C: usize = CHUNK as usize;
const TAG: u64 = 16;

fn chunk_at(i: u64) -> u64 {
    HEAD + i * (CHUNK + TAG)
}

fn fetch_of<'a>(r: &'a CloudReader, id: &str) -> impl Fn(u64, u64) -> Result<RangedAnswer, ChunkError> + Send + Sync + 'a {
    let key = format!("o/{id}");
    move |from, to| r.reads().get_ranged(&key, from, to).map_err(|e| ChunkError::of_cloud(&e, r.closed()))
}

fn read_all(r: &CloudReader, id: &str, size: u64, w: u32) -> Vec<u8> {
    let fetch = fetch_of(r, id);
    let obj = head(r, id, size, &fetch).unwrap();
    let mut out = Vec::new();
    let mut seen = Vec::new();
    let mut first = 0;
    while first < obj.chunk_count() {
        window(r, &obj, first, w, &fetch, &mut |i, p| {
            seen.push(i);
            out.extend_from_slice(p);
        })
        .unwrap();
        first += u64::from(w);
    }
    assert_eq!((0..obj.chunk_count()).collect::<Vec<_>>(), seen, "every chunk once, in order");
    out
}

fn head_of(r: &CloudReader, id: &str, size: u64) -> Result<ChunkedObject, ChunkError> {
    head(r, id, size, &fetch_of(r, id))
}

#[test]
fn every_size_around_a_chunk_boundary_reads_back_exactly() {
    let rig = LibRig::new();
    let r = rig.reader();
    // Debug AES is slow: the sizes past two chunks are read through a full window only.
    for (k, size) in [0, 1, C - 1, C, C + 1, 2 * C - 1, 2 * C, 2 * C + 1, 8 * C + 1, 9 * C + 7].into_iter().enumerate() {
        let p = noise(size, size as u64);
        let id = rig.put_original(k as u32, &p);
        let windows: &[u32] = if size > 2 * C + 1 { &[PHOTO_WINDOW] } else { &[1, 3, PHOTO_WINDOW] };
        for &w in windows {
            assert!(p == read_all(&r, &id, size as u64, w), "size {size}, window {w}");
        }
    }
}

#[test]
fn a_changed_chunk_fails_only_the_windows_that_touch_it() {
    let rig = LibRig::new();
    let r = rig.reader();
    let size = 3 * C - 100;
    let p = noise(size, 1);
    let id = orig_id(1);
    let sealed = seal_original(&rig.master, &id, &p);
    let windows = [(0u64, 1u32), (1, 1), (1, 2), (2, 1), (0, 8)];
    for k in 0..3u64 {
        let mut bent = sealed.clone();
        bent[chunk_at(k) as usize + 100] ^= 0x40;
        rig.put(&format!("o/{id}"), &bent);
        let obj = head_of(&r, &id, size as u64).unwrap();
        for (first, count) in windows {
            let touches = (first..first + u64::from(count)).contains(&k);
            let mut got = Vec::new();
            let result = window(&r, &obj, first, count, &fetch_of(&r, &id), &mut |i, b| {
                got.push(i);
                let at = (i * CHUNK) as usize;
                assert!(p[at..at + b.len()] == *b, "chunk {i} holds its own bytes");
            });
            if touches {
                assert_eq!(Err(ChunkError::Damaged), result, "chunk {k} changed, window {first}+{count}");
                assert_eq!((first..k).collect::<Vec<_>>(), got, "the chunks before it were handed over, nothing after");
            } else {
                assert_eq!(Ok(()), result, "chunk {k} changed, window {first}+{count}");
            }
        }
    }
}

#[test]
fn a_changed_header_or_block_or_another_id_is_damaged() {
    let rig = LibRig::new();
    let r = rig.reader();
    let p = noise(C + 5, 2);
    let id1 = orig_id(1);
    let sealed = seal_original(&rig.master, &id1, &p);
    for at in [3usize, 9, 24 + 10, 24 + 2064 - 1] {
        let mut bent = sealed.clone();
        bent[at] ^= 1;
        rig.put(&format!("o/{id1}"), &bent);
        assert_eq!(Err(ChunkError::Damaged), head_of(&r, &id1, p.len() as u64).map(|_| ()), "byte {at} changed");
    }
    // The object of another id under this name: its block is sealed for that id.
    rig.put(&format!("o/{}", orig_id(2)), &seal_original(&rig.master, &orig_id(3), &p));
    assert_eq!(Err(ChunkError::Damaged), head_of(&r, &orig_id(2), p.len() as u64).map(|_| ()));
    // Sealed with another master key.
    let other: [u8; 32] = core::array::from_fn(|i| 200 - i as u8);
    rig.put(&format!("o/{}", orig_id(4)), &seal_original(&other, &orig_id(4), &p));
    assert_eq!(Err(ChunkError::Damaged), head_of(&r, &orig_id(4), p.len() as u64).map(|_| ()));
    // A block that opens for this id but whose entry names another (a writer's bug): not this object.
    rig.put(&format!("o/{}", orig_id(5)), &seal_original_as(&rig.master, &orig_id(5), &orig_id(6), &p));
    assert_eq!(Err(ChunkError::Damaged), head_of(&r, &orig_id(5), p.len() as u64).map(|_| ()));
    rig.put(&format!("o/{id1}"), &sealed);
    assert_eq!(p.len() as u64, head_of(&r, &id1, p.len() as u64).unwrap().size);
}

#[test]
fn a_cut_object_or_a_list_that_says_another_size_is_damaged() {
    let rig = LibRig::new();
    let r = rig.reader();
    let size = 3 * C - 7;
    let p = noise(size, 3);
    let id = orig_id(1);
    let sealed = seal_original(&rig.master, &id, &p);
    rig.put(&format!("o/{id}"), &sealed[..sealed.len() - 1]);
    assert_eq!(Err(ChunkError::Damaged), head_of(&r, &id, size as u64).map(|_| ()));
    rig.put(&format!("o/{id}"), &sealed[..chunk_at(2) as usize]);
    assert_eq!(Err(ChunkError::Damaged), head_of(&r, &id, 2 * CHUNK).map(|_| ()), "the block still says the whole size");
    rig.put(&format!("o/{id}"), &sealed);
    assert_eq!(Err(ChunkError::Damaged), head_of(&r, &id, size as u64 + 1).map(|_| ()));
    assert_eq!(size as u64, head_of(&r, &id, size as u64).unwrap().size);
}

#[test]
fn chunks_moved_out_of_their_place_do_not_open() {
    let rig = LibRig::new();
    let r = rig.reader();
    let p = noise(3 * C, 4);
    let id = orig_id(1);
    let mut sealed = seal_original(&rig.master, &id, &p);
    let (one, two) = (chunk_at(1) as usize, chunk_at(2) as usize);
    let step = (CHUNK + TAG) as usize;
    let first: Vec<u8> = sealed[one..one + step].to_vec();
    sealed.copy_within(two..two + step, one);
    sealed[two..two + step].copy_from_slice(&first);
    rig.put(&format!("o/{id}"), &sealed);
    let obj = head_of(&r, &id, p.len() as u64).unwrap();
    let opens: Vec<bool> = (0..3).map(|i| window(&r, &obj, i, 1, &fetch_of(&r, &id), &mut |_, _| {}).is_ok()).collect();
    assert_eq!(vec![true, false, false], opens, "two chunks swapped");
}

#[test]
fn a_server_that_ignores_range_or_answers_another_range_is_refused_for_the_head() {
    let rig = LibRig::new();
    let r = rig.reader();
    let p = noise(2 * C + 3, 5);
    let id = rig.put_original(1, &p);
    let size = p.len() as u64;
    rig.bucket.quirks(|q| q.ignores_range = true);
    assert_eq!(Err(ChunkError::BadAnswers), head_of(&r, &id, size).map(|_| ()));
    rig.bucket.quirks(|q| {
        q.ignores_range = false;
        q.range_shift = 1;
    });
    assert_eq!(Err(ChunkError::BadAnswers), head_of(&r, &id, size).map(|_| ()));
    rig.bucket.quirks(|q| {
        q.range_shift = 0;
        q.content_range_total_shift = 1;
    });
    assert_eq!(Err(ChunkError::Damaged), head_of(&r, &id, size).map(|_| ()));
    rig.bucket.quirks(|q| q.content_range_total_shift = 0);
    let honest = fetch_of(&r, &id);
    let as200 = |f, t| honest(f, t).map(|a| RangedAnswer { status: 200, ..a });
    assert_eq!(Err(ChunkError::BadAnswers), head(&r, &id, size, &as200).map(|_| ()));
    assert!(p == read_all(&r, &id, size, 2));
}

#[test]
fn an_object_shorter_than_the_list_says_is_damage_and_a_long_body_is_refused_unread() {
    let rig = LibRig::new();
    let r = rig.reader();
    rig.put(&format!("o/{}", orig_id(7)), &[1u8; 100]);
    assert_eq!(Err(ChunkError::Damaged), head_of(&r, &orig_id(7), 5000).map(|_| ()));
    let p = noise(7 * C, 6);
    let id = orig_id(1);
    let sealed = seal_original(&rig.master, &id, &p);
    rig.put(&format!("o/{id}"), &sealed);
    let obj = head_of(&r, &id, p.len() as u64).unwrap();
    rig.put(&format!("o/{id}"), &sealed[..chunk_at(5) as usize + 1000]);
    assert_eq!(Err(ChunkError::Damaged), window(&r, &obj, 4, 3, &fetch_of(&r, &id), &mut |_, _| {}), "a window over the cut");
    assert_eq!(Err(ChunkError::Damaged), window(&r, &obj, 6, 2, &fetch_of(&r, &id), &mut |_, _| {}), "wholly past the end: a 416");
    let too_long = |_, _| Err(ChunkError::of_cloud(&gcb_engine::error::CloudError::BadAnswer("TooLarge"), false));
    assert_eq!(Err(ChunkError::BadAnswers), window(&r, &obj, 0, 1, &too_long, &mut |_, _| {}));
    let busy = |_, _| Err(ChunkError::of_cloud(&gcb_engine::error::CloudError::Transient(gcb_engine::ports::NetError::HttpStatus { code: 503 }), false));
    assert_eq!(Err(ChunkError::Unreachable), window(&r, &obj, 0, 1, &busy, &mut |_, _| {}), "anything else is Try again, never damage");
}

#[test]
fn a_window_answered_with_anything_but_exactly_the_range_asked_is_refused_never_misread() {
    let rig = LibRig::new();
    let r = rig.reader();
    let p = noise(3 * C + 11, 7);
    let id = rig.put_original(1, &p);
    let obj = head_of(&r, &id, p.len() as u64).unwrap();
    let total = obj.object_length();
    let honest = fetch_of(&r, &id);
    let h2 = fetch_of(&r, &id);
    type Bend<'a> = Box<dyn Fn(u64, u64, RangedAnswer) -> RangedAnswer + Send + Sync + 'a>;
    let cases: Vec<(&str, Bend<'_>, ChunkError)> = vec![
        ("a 200", Box::new(|_, _, a| RangedAnswer { status: 200, content_range: None, ..a }), ChunkError::BadAnswers),
        ("a 200 that says the range", Box::new(|_, _, a| RangedAnswer { status: 200, ..a }), ChunkError::BadAnswers),
        ("no Content-Range", Box::new(|_, _, a| RangedAnswer { content_range: None, ..a }), ChunkError::BadAnswers),
        ("a start one late", Box::new(move |f, t, a| RangedAnswer { content_range: Some(format!("bytes {}-{t}/{total}", f + 1)), ..a }), ChunkError::BadAnswers),
        ("an end one early", Box::new(move |f, t, a| RangedAnswer { content_range: Some(format!("bytes {f}-{}/{total}", t - 1)), ..a }), ChunkError::BadAnswers),
        ("the whole range shifted", Box::new(move |f, t, a| RangedAnswer { content_range: Some(format!("bytes {}-{}/{total}", f + 1, t + 1)), ..a }), ChunkError::BadAnswers),
        ("another total", Box::new(move |f, t, a| RangedAnswer { content_range: Some(format!("bytes {f}-{t}/{}", total + 1)), ..a }), ChunkError::Damaged),
        ("an unknown total", Box::new(|f, t, a| RangedAnswer { content_range: Some(format!("bytes {f}-{t}/*")), ..a }), ChunkError::BadAnswers),
        ("a byte short", Box::new(|_, _, mut a| { a.bytes.pop(); a }), ChunkError::BadAnswers),
        ("a byte more", Box::new(|_, _, mut a| { a.bytes.push(0); a }), ChunkError::BadAnswers),
        ("the bytes one later", Box::new(move |f, t, a| RangedAnswer { bytes: h2(f + 1, t + 1).unwrap().bytes, ..a }), ChunkError::Damaged),
    ];
    for (what, bend, why) in cases {
        let mut handed = Vec::new();
        let fetch = |f, t| honest(f, t).map(|a| bend(f, t, a));
        assert_eq!(Err(why), window(&r, &obj, 1, 2, &fetch, &mut |i, _| handed.push(i)), "{what}");
        assert!(handed.is_empty(), "{what}: nothing of it was handed over");
    }
    assert!(p == read_all(&r, &id, p.len() as u64, 2), "the honest answers read");
}

#[test]
fn a_missing_object_is_missing_and_a_closed_reader_closed() {
    let rig = LibRig::new();
    let r = rig.reader();
    assert_eq!(Err(ChunkError::Missing), head_of(&r, &orig_id(9), 10).map(|_| ()));
    assert_eq!(Err(ChunkError::Damaged), head_of(&r, "not an id", 10).map(|_| ()));
    let id = rig.put_original(1, &noise(10, 8));
    let obj = head_of(&r, &id, 10).unwrap();
    r.close();
    assert_eq!(Err(ChunkError::Closed), window(&r, &obj, 0, 1, &fetch_of(&r, &id), &mut |_, _| {}));
    assert_eq!(Err(ChunkError::BadAnswers), check(&RangedAnswer { status: 206, content_range: None, bytes: Vec::new() }, 0, 0, 1));
    let _ = chunks::VIDEO_WINDOW;
}

#[test]
fn the_kotlin_buckets_original_opens_to_its_block_and_ranges() {
    let (bucket, expected) = kotlin_repo();
    let master = kotlin_master(&bucket, &expected);
    let r = CloudReader::new(ReaderParts {
        make: mem_reads(&bucket, ""),
        master: Zeroizing::new(master),
        code: Zeroizing::new([0u8; 16]),
        stamp: "s".to_owned(),
        target_id: "t".to_owned(),
        link: Arc::new(gcb_engine::testkit::s4::SetLink(std::sync::Mutex::new(gcb_engine::ports::Link::Unmetered))),
        lost_ids: HashSet::new(),
        log: Arc::new(VecLog::default()),
    });
    let o = expected.get("original").unwrap();
    let id = text(o, "id");
    let size = int(o, "size") as u64;
    let fetch = fetch_of(&r, &id);
    let obj = head(&r, &id, size, &fetch).unwrap();
    assert_eq!(int(o, "objectLength") as u64, obj.object_length());
    let block = o.get("block").unwrap();
    assert_eq!(text(block, "name"), obj.block.name);
    assert_eq!(text(block, "folder"), obj.block.folder);
    assert_eq!(text(block, "mime"), obj.block.mime);
    assert_eq!(int(block, "takenMs"), obj.block.taken_ms);
    assert_eq!(int(block, "width"), i64::from(obj.block.width));
    assert_eq!(None, obj.block.sha256);
    let mut all = Vec::new();
    let mut first = 0;
    while first < obj.chunk_count() {
        window(&r, &obj, first, PHOTO_WINDOW, &fetch, &mut |_, p| all.extend_from_slice(p)).unwrap();
        first += u64::from(PHOTO_WINDOW);
    }
    assert_eq!(text(o, "sha256"), gcb_core::hash::sha256_hex(&all));
    for range in list(o, "ranges") {
        let (a, b) = (int(range, "from") as u64, int(range, "to") as u64);
        let mut got = Vec::new();
        window(&r, &obj, a / CHUNK, (b / CHUNK - a / CHUNK + 1) as u32, &fetch, &mut |i, p| {
            let base = i * CHUNK;
            let lo = a.max(base) - base;
            let hi = b.min(base + p.len() as u64 - 1) - base;
            got.extend_from_slice(&p[lo as usize..=hi as usize]);
        })
        .unwrap();
        assert_eq!(text(range, "sha256"), gcb_core::hash::sha256_hex(&got), "bytes {a}-{b}");
    }
}
