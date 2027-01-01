//! Kotlin `CopyCheckTest` (transport-jdk): Free up space for the bucket, the engine's half (docs/CLOUD_DELETE.md sections 11
//! and 12.1). A whole copy is proved only by a live entry with the file's hash and size in an index read whole now, and the
//! object's head and content read now. Every guard has a case that keeps the photo when it fails. Each Kotlin case has its
//! twin here under the same name in snake case; the cases after "only the engine" have no Kotlin twin.

use gcb_core::index::Entry;
use gcb_engine::backup::state::CloudState;
use gcb_engine::bucket::gateway::AccessKeys;
use gcb_engine::cancel::Cancel;
use gcb_engine::error::CloudWhy;
use gcb_engine::library::chunks::{CHUNK, HEAD};
use gcb_engine::library::copy_check::{is_checksum_tag, BucketCopy, BucketLook, Cannot, CopyCheck, CopyCheckWhy, CopyReadBack, WholeCopy};
use gcb_engine::ports::{Link, Method};
use gcb_engine::repository::Repository;
use gcb_engine::setup::code::CloudCode;
use gcb_engine::setup::secrets::CloudSecrets;
use gcb_engine::testkit::s4::{name, noise, orig_entry, orig_id, plain, seal_original, seal_original_as, LibRig};
use gcb_engine::testkit::{Fault, Rig, Seen};
use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;

const C: usize = CHUNK as usize;

/// A bucket of this phone's backup and a repository pointed at it (Kotlin's `rig` and `repository()`).
struct Kit {
    lib: LibRig,
    rig: Rig,
    repo: Arc<Repository>,
}

fn path(n: u32) -> String {
    format!("o/{}", orig_id(n))
}

fn sha(b: &[u8]) -> String {
    gcb_core::hash::sha256_hex(b)
}

fn whole(plain: &[u8]) -> WholeCopy {
    WholeCopy { size: plain.len() as u64, sha256: sha(plain) }
}

fn copy(plain: &[u8]) -> BucketCopy {
    BucketCopy::Whole(whole(plain))
}

/// Where chunk `i` of an original starts in its object.
fn at(i: u64) -> usize {
    (HEAD + i * (CHUNK + 16)) as usize
}

fn seg_key(seq: u32) -> String {
    format!("x/{}", name(seq))
}

/// A deletion as a later format writes it: a newer line to this reader, which it must never read past.
fn newer_deletion(n: u32) -> String {
    format!("{{\"v\":3,\"k\":\"del\",\"id\":\"{}\",\"at\":1,\"pa\":2}}", orig_id(n))
}

fn tombstone(n: u32, at: i64) -> String {
    format!("{{\"v\":2,\"k\":\"del\",\"id\":\"{}\",\"at\":{at},\"pa\":{}}}", orig_id(n), i64::MAX)
}

fn go() -> bool {
    false
}

fn looks(pairs: &[(u32, BucketLook)]) -> HashMap<String, BucketLook> {
    pairs.iter().map(|(n, l)| (path(*n), *l)).collect()
}

fn expect(pairs: &[(u32, &[u8])]) -> HashMap<String, WholeCopy> {
    pairs.iter().map(|(n, p)| (path(*n), whole(p))).collect()
}

fn no_tags() -> HashMap<String, String> {
    HashMap::new()
}

fn tags(pairs: &[(u32, &str)]) -> HashMap<String, String> {
    pairs.iter().map(|(n, t)| (path(*n), (*t).to_owned())).collect()
}

impl Kit {
    fn new() -> Kit {
        let lib = LibRig::new();
        let rig = Rig::new(&lib.bucket);
        let repo = Repository::new(rig.host.clone(), rig.spot.clone());
        let access = AccessKeys { key_id: format!("KEYID-{}", 1), sk: format!("application-{}", "key").into() };
        let place = repo.destination().unwrap();
        CloudSecrets::new(rig.keep.clone(), rig.wrap.clone()).save(&access, &CloudCode::of_secret(&lib.code), &lib.master, &place.target_id()).unwrap();
        Kit { lib, rig, repo }
    }

    fn open_with(&self, wanted: Option<&[u32]>, read_back: CopyReadBack) -> Result<CopyCheck, Cannot> {
        let wanted: Option<HashSet<String>> = wanted.map(|w| w.iter().map(|n| path(*n)).collect());
        CopyCheck::of(&self.repo, self.lib.link.clone(), Cancel::new(), wanted, self.rig.log.clone(), read_back)
    }

    fn ready(&self) -> CopyCheck {
        self.open_with(None, CopyReadBack::default()).unwrap()
    }

    fn backed(&self, read_back: CopyReadBack) -> CopyCheck {
        self.open_with(None, read_back).unwrap()
    }

    fn cannot(&self) -> Cannot {
        self.open_with(None, CopyReadBack::default()).err().expect("the check must not open")
    }

    fn refusal(&self) -> Option<Cannot> {
        CopyCheck::refusal_of(&self.repo, self.lib.link.clone(), Cancel::new(), self.rig.log.clone())
    }

    /// A file's original as a backup writes it, under `o/<id(n)>`, and its index entry (not in a segment yet).
    fn original_of(&self, n: u32, size: usize, hash: bool) -> (Vec<u8>, Entry) {
        let plain = noise(size, u64::from(n));
        let id = self.lib.put_original(n, &plain);
        let mut e = orig_entry(&id, size as u64);
        e.sha256 = hash.then(|| sha(&plain));
        (plain, e)
    }

    fn original(&self, n: u32) -> (Vec<u8>, Entry) {
        self.original_of(n, 3000, true)
    }

    /// Segment number `seq`, holding `entries` then `extra` lines, sealed as a backup seals it.
    fn segment(&self, seq: u32, entries: &[Entry], extra: &[&str]) {
        self.lib.put_segment(&name(seq), &plain(seq, entries, &[], extra));
    }

    /// The stored object of photo `n`, changed by `edit`.
    fn stored(&self, n: u32, edit: impl FnOnce(&mut Vec<u8>)) {
        let mut bytes = self.lib.object(&path(n));
        edit(&mut bytes);
        self.lib.put(&path(n), &bytes);
    }

    /// Photo `n`'s object with one byte of its chunk `i` flipped: other bytes of the same length, so another ETag.
    fn flip_in(&self, n: u32, i: u64) {
        self.stored(n, |b| b[at(i) + 10] ^= 1);
    }

    fn requests(&self) -> Vec<Seen> {
        self.lib.bucket.requests()
    }

    /// The byte ranges the bucket was asked for of photo `n`, in order.
    fn ranges(&self, n: u32) -> Vec<String> {
        self.requests().iter().filter(|s| s.method == Method::Get && s.key == path(n)).filter_map(|s| s.header("Range").map(str::to_owned)).collect()
    }

    fn heads(&self) -> usize {
        self.requests().iter().filter(|s| s.method == Method::Head).count()
    }

    fn gets(&self, key: &str) -> usize {
        self.requests().iter().filter(|s| s.method == Method::Get && s.key == key).count()
    }

    fn nothing_but_reads(&self) {
        assert!(self.requests().iter().all(|s| matches!(s.method, Method::Get | Method::Head)), "nothing but reads");
        assert_eq!(0, self.lib.writes());
    }

    fn md5(&self, n: u32) -> String {
        gcb_engine::md5::etag(&self.lib.object(&path(n))).trim_matches('"').to_owned()
    }

    /// Every GET of `key` fails (whatever the retries) while the flag it gives back is set.
    fn failing(&self, key: String) -> Arc<AtomicBool> {
        let on = Arc::new(AtomicBool::new(true));
        let flag = on.clone();
        self.lib.bucket.inject(1000, Fault::status(500, "InternalError"), move |s| flag.load(Ordering::SeqCst) && s.method == Method::Get && s.key == key);
        on
    }
}

fn range_of(seen: &Seen, n: u32) -> Option<String> {
    (seen.method == Method::Get && seen.key == path(n)).then(|| seen.header("Range").map(str::to_owned)).flatten()
}

#[test]
fn a_whole_copy_is_the_entrys_hash_and_size() {
    let k = Kit::new();
    let (plain, e) = k.original(1);
    k.segment(1, &[e], &[]);
    let check = k.ready();
    assert_eq!(copy(&plain), check.verify(&path(1), plain.len() as u64, &go));
    k.nothing_but_reads();
}

// ---- Guard 5's read-back: the content read now, every chunk opened, its bytes' hash the entry's ----

#[test]
fn a_copy_is_read_back_whole_and_its_hash_is_the_bytes_read() {
    let k = Kit::new();
    let (plain, e) = k.original_of(1, 2 * C + 5, true);
    k.segment(1, &[e], &[]);
    assert_eq!(copy(&plain), k.ready().verify(&path(1), plain.len() as u64, &go));
    // The head, then every chunk to the object's last byte.
    let last = k.lib.object(&path(1)).len() - 1;
    assert!(k.ranges(1).iter().any(|r| r.ends_with(&format!("-{last}"))), "{:?}", k.ranges(1));
    k.nothing_but_reads();
}

#[test]
fn a_byte_flipped_in_the_middle_of_a_chunk_or_in_the_last_chunk_keeps_the_photo() {
    let k = Kit::new();
    let (plain, e) = k.original_of(1, 2 * C + 5, true);
    let (plain2, e2) = k.original_of(2, 2 * C + 5, true);
    k.segment(1, &[e, e2], &[]);
    k.stored(1, |b| b[at(1) + C / 2] ^= 1);
    k.stored(2, |b| {
        let i = b.len() - 20;
        b[i] ^= 0x40;
    });
    let check = k.ready();
    assert_eq!(BucketCopy::NotSame, check.verify(&path(1), plain.len() as u64, &go));
    assert_eq!(BucketCopy::NotSame, check.verify(&path(2), plain2.len() as u64, &go));
}

#[test]
fn an_object_of_other_bytes_of_the_same_length_sealed_right_keeps_the_photo() {
    // A stale or wrong object under the same id and key, every tag good: only the hash of what is read tells it from the file.
    let k = Kit::new();
    let (plain, e) = k.original_of(1, C + 7, true);
    k.segment(1, &[e], &[]);
    k.lib.put(&path(1), &seal_original(&k.lib.master, &orig_id(1), &noise(plain.len(), 99)));
    assert_eq!(BucketCopy::NotSame, k.ready().verify(&path(1), plain.len() as u64, &go));
}

#[test]
fn chunks_of_another_key_behind_the_right_head_keep_the_photo() {
    let k = Kit::new();
    let (plain, e) = k.original_of(1, C + 7, true);
    k.segment(1, &[e], &[]);
    let other = seal_original(&[9; 32], &orig_id(1), &plain);
    k.stored(1, |b| b[HEAD as usize..].copy_from_slice(&other[HEAD as usize..]));
    assert_eq!(BucketCopy::NotSame, k.ready().verify(&path(1), plain.len() as u64, &go));
}

#[test]
fn an_object_cut_short_a_range_answered_whole_or_a_whole_object_of_another_key_keeps_the_photo() {
    let k = Kit::new();
    let (plain, e) = k.original_of(1, C + 7, true);
    let (plain2, e2) = k.original_of(2, C + 7, true);
    let (plain3, e3) = k.original_of(3, C + 7, true);
    k.segment(1, &[e, e2, e3], &[]);
    k.stored(1, |b| b.truncate(b.len() - 1));
    k.lib.put(&path(3), &seal_original(&[9; 32], &orig_id(3), &plain3));
    let check = k.ready();
    assert_eq!(BucketCopy::NotSame, check.verify(&path(1), plain.len() as u64, &go));
    assert_eq!(BucketCopy::NotSame, check.verify(&path(3), plain3.len() as u64, &go));
    k.lib.bucket.quirks(|q| q.ignores_range = true);
    assert_eq!(BucketCopy::NotChecked, check.verify(&path(2), plain2.len() as u64, &go));
}

#[test]
fn a_whole_object_answered_for_a_window_after_a_good_head_is_not_checked() {
    let k = Kit::new();
    let (plain, e) = k.original_of(1, 2 * C + 7, true);
    k.segment(1, &[e], &[]);
    let check = k.ready();
    // The head's range is honoured; the first window is answered 200 with the whole object (a stale cache, say).
    let window = format!("bytes={}-", at(0));
    let bucket = k.lib.bucket.clone();
    k.lib.bucket.on_request(move |seen| {
        if range_of(seen, 1).is_some_and(|r| r.starts_with(&window)) {
            bucket.quirks(|q| q.ignores_range = true);
        }
    });
    assert_eq!(BucketCopy::NotChecked, check.verify(&path(1), plain.len() as u64, &go));
    assert_eq!(None, check.read_back_of(&path(1)));
    assert!(k.gets(&path(1)) >= 2);
}

#[test]
fn leaving_the_unmetered_network_during_the_read_back_vouches_for_nothing() {
    let k = Kit::new();
    let (plain, e) = k.original_of(1, C + 7, true);
    k.segment(1, &[e], &[]);
    let check = k.ready();
    // Off Wi-Fi once the head was read: no chunk is asked for, and the copy is not checked.
    let (link, head) = (k.lib.link.clone(), format!("bytes=0-{}", HEAD - 1));
    k.lib.bucket.on_request(move |seen| {
        if range_of(seen, 1).as_deref() == Some(head.as_str()) {
            link.set(Link::Metered);
        }
    });
    assert_eq!(BucketCopy::NotChecked, check.verify(&path(1), plain.len() as u64, &go));
    assert_eq!(1, k.ranges(1).len());
}

#[test]
fn a_stop_during_the_read_back_ends_it_before_the_next_window() {
    // Nine chunks: two windows of the read-back. Stop is pressed once the first is asked for.
    let k = Kit::new();
    let (plain, e) = k.original_of(1, 9 * C, true);
    k.segment(1, &[e], &[]);
    let check = k.ready();
    let stopped = Arc::new(AtomicBool::new(false));
    let (flag, window) = (stopped.clone(), format!("bytes={}-", at(0)));
    k.lib.bucket.on_request(move |seen| {
        if range_of(seen, 1).is_some_and(|r| r.starts_with(&window)) {
            flag.store(true, Ordering::SeqCst);
        }
    });
    assert_eq!(BucketCopy::NotChecked, check.verify(&path(1), plain.len() as u64, &|| stopped.load(Ordering::SeqCst)));
    assert_eq!(format!("bytes=0-{}", HEAD - 1), k.ranges(1)[0]);
    assert_eq!(2, k.ranges(1).len());
}

#[test]
fn an_empty_file_is_read_back_too() {
    let k = Kit::new();
    let (plain, e) = k.original_of(1, 0, true);
    k.segment(1, &[e], &[]);
    assert_eq!(BucketCopy::Whole(WholeCopy { size: 0, sha256: sha(&plain) }), k.ready().verify(&path(1), 0, &go));
    assert_eq!(2, k.ranges(1).len());
}

#[test]
fn a_video_over_the_limit_is_spot_checked_by_its_first_and_last_chunk_and_read_whole_when_asked() {
    let k = Kit::new();
    let limit = 2 * CHUNK;
    // At the limit: read whole. One byte over: the head, the first chunk and the last only.
    let (at_limit, e1) = k.original_of(1, limit as usize, true);
    let (over, e2) = k.original_of(2, 3 * C + 1, true);
    k.segment(1, &[e1, e2], &[]);
    let rule = CopyReadBack { whole_up_to: limit, in_full: false };
    let spot = k.backed(rule);
    assert_eq!(copy(&at_limit), spot.verify(&path(1), limit, &go));
    assert_eq!(2, k.ranges(1).len());
    assert_eq!(copy(&over), spot.verify(&path(2), over.len() as u64, &go));
    let n = gcb_core::format::chunk_count(over.len() as u64, CHUNK);
    let end = k.lib.object(&path(2)).len() - 1;
    assert_eq!(vec![format!("bytes=0-{}", HEAD - 1), format!("bytes={}-{}", at(0), at(1) - 1), format!("bytes={}-{end}", at(n - 1))], k.ranges(2));
    // What the screens say will be downloaded is what was asked for.
    let asked = |n: u32| -> u64 {
        k.ranges(n)
            .iter()
            .map(|r| {
                let (a, b) = r.strip_prefix("bytes=").unwrap().split_once('-').unwrap();
                b.parse::<u64>().unwrap() - a.parse::<u64>().unwrap() + 1
            })
            .sum()
    };
    assert_eq!(asked(2), rule.bytes_for(over.len() as u64));
    assert_eq!(asked(1), rule.bytes_for(limit));
    assert!(rule.spot_checks(limit + 1) && !rule.spot_checks(limit));
    let full = CopyReadBack { whole_up_to: limit, in_full: true };
    assert!(!full.spot_checks(limit + 1));
    // A flip in a middle chunk is not seen by a spot check (its honest limit), and is with the videos read in full.
    k.stored(2, |b| b[at(1) + 3] ^= 1);
    assert_eq!(copy(&over), spot.verify(&path(2), over.len() as u64, &go));
    assert_eq!(BucketCopy::NotSame, k.backed(full).verify(&path(2), over.len() as u64, &go));
    // A flip in the last chunk (its one content byte and its tag) is seen by both.
    k.stored(2, |b| {
        let i = b.len() - 17;
        b[i] ^= 1;
    });
    assert_eq!(BucketCopy::NotSame, spot.verify(&path(2), over.len() as u64, &go));
}

// ---- Guard 3: the live entry, with a hash, not rebuilt, of the file's size ----

#[test]
fn an_entry_without_a_hash_keeps_the_photo() {
    let k = Kit::new();
    let (plain, e) = k.original_of(1, 3000, false);
    k.segment(1, &[e], &[]);
    assert_eq!(BucketCopy::NoHash, k.ready().verify(&path(1), plain.len() as u64, &go));
}

#[test]
fn a_rebuilt_entry_keeps_the_photo_even_with_a_hash() {
    let k = Kit::new();
    let (plain, e) = k.original(1);
    k.segment(1, &[Entry { rebuilt: true, ..e }], &[]);
    assert_eq!(BucketCopy::NoHash, k.ready().verify(&path(1), plain.len() as u64, &go));
}

#[test]
fn an_entry_of_another_size_keeps_the_photo() {
    let k = Kit::new();
    let (plain, e) = k.original(1);
    k.segment(1, &[e], &[]);
    assert_eq!(BucketCopy::OtherSize { size: plain.len() as u64 }, k.ready().verify(&path(1), plain.len() as u64 + 1, &go));
}

#[test]
fn no_entry_is_missing_even_when_the_object_is_there() {
    let k = Kit::new();
    let (plain, _) = k.original(1);
    let (_, other) = k.original(2);
    k.segment(1, &[other], &[]);
    assert_eq!(BucketCopy::Missing, k.ready().verify(&path(1), plain.len() as u64, &go));
}

#[test]
fn the_hash_is_the_merged_entrys_as_version_one_merges_it() {
    let k = Kit::new();
    let (plain, e) = k.original(1);
    // A later full entry without a hash (found again after a lost ledger) keeps the earlier one's hash; a rebuilt one never wins.
    k.segment(1, &[Entry { at_ms: 10, ..e.clone() }], &[]);
    k.segment(2, &[Entry { at_ms: 20, sha256: None, ..e.clone() }, Entry { at_ms: 30, sha256: None, rebuilt: true, ..e }], &[]);
    assert_eq!(copy(&plain), k.ready().verify(&path(1), plain.len() as u64, &go));
}

// ---- Guard 4: the index read whole from the bucket, undamaged, under a marker this app accepts and a key object that opens ----

#[test]
fn a_line_of_a_newer_format_pauses_the_check() {
    let k = Kit::new();
    let (_, e) = k.original(1);
    // A deletion as a later format writes it is a newer line to this reader: it may say that this very photo was deleted.
    k.segment(1, &[e], &[&newer_deletion(1)]);
    assert_eq!(CopyCheckWhy::ListDamaged, k.cannot().why);
}

#[test]
fn a_tombstone_does_not_pause_the_check_and_a_deleted_photo_has_no_copy_to_vouch_for() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    let (b, eb) = k.original(2);
    let (c, ec) = k.original(3);
    k.segment(1, &[Entry { at_ms: 10, ..ea }, Entry { at_ms: 10, ..eb }, Entry { at_ms: 10, ..ec }], &[]);
    // Photo 1 was deleted from the backup (held: its object is still there, and still opens); for photo 3 the tie goes to the entry.
    k.segment(2, &[], &[&tombstone(1, 11), &tombstone(3, 10)]);
    let check = k.ready();
    assert_eq!(BucketCopy::Missing, check.verify(&path(1), a.len() as u64, &go), "deleted: nothing vouches for it, so the photo stays on the phone");
    assert_eq!(copy(&b), check.verify(&path(2), b.len() as u64, &go));
    assert_eq!(copy(&c), check.verify(&path(3), c.len() as u64, &go));
    assert_eq!(0, k.gets(&path(1)), "its object is not even read");
}

#[test]
fn a_deletion_written_since_the_check_keeps_that_photo_and_no_other() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    let (b, eb) = k.original(2);
    k.segment(1, &[Entry { at_ms: 10, ..ea }, Entry { at_ms: 10, ..eb }], &[]);
    let check = k.ready();
    let expected = expect(&[(1, &a), (2, &b)]);
    assert_eq!(looks(&[(1, BucketLook::There), (2, BucketLook::There)]), check.look(&expected, &no_tags(), false));
    // While the dialog was up, another device deleted photo 1. The object is held, so every HEAD still answers.
    k.segment(2, &[], &[&tombstone(1, 11)]);
    let after = looks(&[(1, BucketLook::Missing), (2, BucketLook::There)]);
    assert_eq!(after, check.look(&expected, &no_tags(), false));
    assert_eq!(after, check.look_after(&expected, &no_tags()));
}

#[test]
fn a_bad_line_pauses_the_check() {
    let k = Kit::new();
    let (_, e) = k.original(1);
    k.segment(1, &[e], &["{\"id\":\"not a file\"}"]);
    assert_eq!(CopyCheckWhy::ListDamaged, k.cannot().why);
}

#[test]
fn a_gap_pauses_the_check() {
    let k = Kit::new();
    let (_, e) = k.original(1);
    k.segment(1, &[e], &[]);
    k.segment(3, &[k.original(3).1], &[]);
    assert_eq!(CopyCheckWhy::ListDamaged, k.cannot().why);
}

#[test]
fn a_segment_that_does_not_open_pauses_the_check() {
    let k = Kit::new();
    let (_, e) = k.original(1);
    k.segment(1, &[e], &[]);
    k.lib.put(&seg_key(2), &[7; 200]);
    assert_eq!(CopyCheckWhy::ListDamaged, k.cannot().why);
}

#[test]
fn a_listing_that_never_ends_pauses_the_check() {
    let k = Kit::new();
    k.segment(1, &[k.original(1).1], &[]);
    k.lib.bucket.quirks(|q| {
        q.list_goes_round = true;
        q.list_page_size = Some(1);
    });
    k.segment(2, &[k.original(2).1], &[]);
    assert_eq!(CopyCheckWhy::ListDamaged, k.cannot().why);
}

#[test]
fn every_segment_is_fetched_from_the_bucket_at_every_check() {
    let k = Kit::new();
    let (plain, e) = k.original(1);
    k.segment(1, &[e], &[]);
    k.segment(2, &[k.original(2).1], &[]);
    k.ready().close();
    assert_eq!(2, k.lib.segment_gets());
    // The segment that named the file is gone: a check that read a saved copy would still find it.
    k.lib.remove(&seg_key(1));
    k.lib.remove(&seg_key(2));
    k.segment(2, &[k.original(2).1], &[]);
    k.segment(1, &[k.original(3).1], &[]);
    assert_eq!(BucketCopy::Missing, k.ready().verify(&path(1), plain.len() as u64, &go));
    assert_eq!(4, k.lib.segment_gets());
}

#[test]
fn a_marker_of_a_newer_format_refuses() {
    let k = Kit::new();
    k.segment(1, &[k.original(1).1], &[]);
    k.lib.put("repo.json", b"{\"gcb\":3,\"check\":\"x\"}");
    assert_eq!(Cannot { why: CopyCheckWhy::Refused, refused: Some(CloudWhy::NewerFormat) }, k.cannot());
}

#[test]
fn a_marker_of_format_two_is_this_backups_and_the_check_goes_on() {
    let k = Kit::new();
    let (plain, e) = k.original(1);
    k.segment(1, &[e], &[]);
    k.lib.put("repo.json", format!("{{\"gcb\":2,\"check\":\"{}\",\"r\":5}}", gcb_core::keys::repo_check(&k.lib.code)).as_bytes());
    assert_eq!(copy(&plain), k.ready().verify(&path(1), plain.len() as u64, &go));
    k.nothing_but_reads();
}

#[test]
fn a_missing_or_damaged_marker_pauses_the_check() {
    let k = Kit::new();
    k.segment(1, &[k.original(1).1], &[]);
    k.lib.remove("repo.json");
    assert_eq!(CopyCheckWhy::RepositoryDamaged, k.cannot().why);
    k.lib.put("repo.json", b"{\"gcb\":\"1\"}");
    assert_eq!(CopyCheckWhy::RepositoryDamaged, k.cannot().why);
}

#[test]
fn a_missing_key_object_pauses_the_check() {
    let k = Kit::new();
    k.segment(1, &[k.original(1).1], &[]);
    k.lib.remove("k");
    assert_eq!(CopyCheckWhy::RepositoryDamaged, k.cannot().why);
}

#[test]
fn a_key_object_of_another_backup_refuses() {
    let k = Kit::new();
    k.segment(1, &[k.original(1).1], &[]);
    let other: [u8; 16] = core::array::from_fn(|i| i as u8 + 40);
    k.lib.put("k", &gcb_core::container::seal_key_object(&other, &[5; 32]).unwrap());
    k.lib.put("repo.json", &gcb_engine::entry::repo::repo_json(&other));
    assert_eq!(Cannot { why: CopyCheckWhy::Refused, refused: Some(CloudWhy::WrongCode) }, k.cannot());
}

#[test]
fn only_an_unmetered_network() {
    let k = Kit::new();
    k.segment(1, &[k.original(1).1], &[]);
    k.lib.link.set(Link::Metered);
    assert_eq!(CopyCheckWhy::Metered, k.cannot().why);
    k.lib.link.set(Link::Offline);
    assert_eq!(CopyCheckWhy::Offline, k.cannot().why);
    assert!(k.requests().is_empty(), "nothing asked of the bucket");
}

#[test]
fn a_network_that_goes_metered_mid_check_checks_nothing_more() {
    let k = Kit::new();
    let (plain, e) = k.original(1);
    k.segment(1, &[e], &[]);
    let check = k.ready();
    k.lib.link.set(Link::Metered);
    assert_eq!(BucketCopy::NotChecked, check.verify(&path(1), plain.len() as u64, &go));
}

// ---- Guard 5: the first 2,088 bytes read now ----

#[test]
fn a_range_answered_with_the_whole_object_is_not_checked() {
    let k = Kit::new();
    let (plain, e) = k.original(1);
    k.segment(1, &[e], &[]);
    let check = k.ready();
    k.lib.bucket.quirks(|q| q.ignores_range = true);
    assert_eq!(BucketCopy::NotChecked, check.verify(&path(1), plain.len() as u64, &go));
}

#[test]
fn an_object_of_another_length_is_not_the_same() {
    let k = Kit::new();
    let (plain, e) = k.original(1);
    k.segment(1, &[e], &[]);
    let check = k.ready();
    k.lib.bucket.quirks(|q| q.content_range_total_shift = 1);
    assert_eq!(BucketCopy::NotSame, check.verify(&path(1), plain.len() as u64, &go));
}

#[test]
fn a_block_of_another_id_is_not_the_same() {
    let k = Kit::new();
    let (plain, e) = k.original(1);
    k.segment(1, &[e], &[]);
    // Another file's object under this name, of the same length: its block names its own id.
    k.lib.put(&path(1), &seal_original_as(&k.lib.master, &orig_id(1), &orig_id(2), &noise(plain.len(), 9)));
    assert_eq!(BucketCopy::NotSame, k.ready().verify(&path(1), plain.len() as u64, &go));
}

#[test]
fn a_block_of_another_key_is_not_the_same() {
    let k = Kit::new();
    let (plain, e) = k.original(1);
    k.segment(1, &[e], &[]);
    k.lib.put(&path(1), &seal_original(&[9; 32], &orig_id(1), &plain));
    assert_eq!(BucketCopy::NotSame, k.ready().verify(&path(1), plain.len() as u64, &go));
}

#[test]
fn an_object_that_is_gone_is_missing() {
    let k = Kit::new();
    let (plain, e) = k.original(1);
    k.segment(1, &[e], &[]);
    k.lib.remove(&path(1));
    assert_eq!(BucketCopy::Missing, k.ready().verify(&path(1), plain.len() as u64, &go));
}

#[test]
fn the_head_is_read_for_every_verify() {
    let k = Kit::new();
    let (plain, e) = k.original(1);
    k.segment(1, &[e], &[]);
    let check = k.ready();
    check.verify(&path(1), plain.len() as u64, &go);
    check.verify(&path(1), plain.len() as u64, &go);
    assert_eq!(2, k.ranges(1).iter().filter(|r| *r == "bytes=0-2087").count());
}

// ---- Guard 6: not lost, and the looks before and after a move ----

#[test]
fn an_object_the_last_backup_check_found_missing_keeps_the_photo() {
    let k = Kit::new();
    let (plain, e) = k.original(1);
    k.segment(1, &[e], &[]);
    CloudState::new(Some(k.rig.keep.clone()), k.repo.stamp()).set_reconciled(1, 2, &[orig_id(1)], 0, true, "").unwrap();
    assert_eq!(BucketCopy::Missing, k.ready().verify(&path(1), plain.len() as u64, &go));
}

#[test]
fn a_look_heads_each_object_with_its_exact_length() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    let (b, eb) = k.original(2);
    let (c, ec) = k.original(3);
    k.segment(1, &[ea, eb, ec], &[]);
    let check = k.ready();
    k.lib.remove(&path(2));
    k.stored(3, |bytes| bytes.push(0));
    let found = check.look(&expect(&[(1, &a), (2, &b), (3, &c)]), &no_tags(), false);
    assert_eq!(looks(&[(1, BucketLook::There), (2, BucketLook::Missing), (3, BucketLook::OtherSize)]), found);
    assert_eq!(3, k.heads());
}

#[test]
fn a_strict_look_takes_only_a_standard_object_under_the_very_checksum_tag_it_was_given() {
    let k = Kit::new();
    let made: Vec<(Vec<u8>, Entry)> = (1..=7).map(|n| k.original(n)).collect();
    k.segment(1, &made.iter().map(|m| m.1.clone()).collect::<Vec<_>>(), &[]);
    let bytes_of = |n: u32| k.lib.object(&path(n));
    // 2: in an archive class. 3: an archive state. 4: a weak tag on the HEAD. 5: a tag that is no checksum. 6: no tag given. 7: another tag given.
    k.lib.bucket.put_with(&path(2), &bytes_of(2), &[("x-amz-storage-class", "GLACIER")], None);
    k.lib.bucket.put_with(&path(3), &bytes_of(3), &[("x-amz-restore", "ongoing-request=\"false\"")], None);
    k.lib.bucket.put_with(&path(4), &bytes_of(4), &[], Some(&format!("W/\"{}\"", k.md5(4))));
    k.lib.bucket.put_with(&path(5), &bytes_of(5), &[], Some("\"opaque-version-17\""));
    let expected: HashMap<String, WholeCopy> = (1..=7).map(|n| (path(n), whole(&made[n as usize - 1].0))).collect();
    let mut given: HashMap<String, String> = (1..=7).map(|n| (path(n), k.md5(n))).collect();
    given.remove(&path(6));
    given.insert(path(5), "opaque-version-17".to_owned());
    given.insert(path(7), k.md5(1));
    let check = k.ready();
    assert_eq!(
        looks(&[
            (1, BucketLook::There),
            (2, BucketLook::NotChecked),
            (3, BucketLook::NotChecked),
            (4, BucketLook::NotChecked),
            (5, BucketLook::NotChecked),
            (6, BucketLook::NotChecked),
            (7, BucketLook::OtherSize),
        ]),
        check.look(&expected, &given, true)
    );
    // The look before a move of copies that were read back is as it was: no class is asked for, a weak or opaque tag is
    // compared as it is, and a copy with no tag kept goes by its length.
    let plain = check.look(&expected, &given, false);
    for n in 1..=6 {
        assert_eq!(Some(&BucketLook::There), plain.get(&path(n)), "object {n}");
    }
    let md5 = k.md5(1);
    assert!(is_checksum_tag(&md5) && is_checksum_tag(&format!("{md5}-3")));
    for other in [String::new(), "abc".to_owned(), format!("{md5}-0"), format!("{md5}-"), format!("W/{md5}"), md5[..31].to_owned()] {
        assert!(!is_checksum_tag(&other), "{other}");
    }
}

#[test]
fn a_deletion_written_since_the_check_keeps_every_photo() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    k.segment(1, &[ea], &[]);
    let check = k.ready();
    k.segment(2, &[], &[&newer_deletion(1)]);
    let expected = expect(&[(1, &a)]);
    let none = looks(&[(1, BucketLook::NotChecked)]);
    assert_eq!(none, check.look(&expected, &no_tags(), false));
    // And it stays so for the rest of the check.
    k.segment(2, &[k.original(5).1], &[]);
    assert_eq!(none, check.look(&expected, &no_tags(), false));
    assert_eq!(BucketCopy::NotChecked, check.verify(&path(1), a.len() as u64, &go));
}

#[test]
fn a_look_reads_only_the_new_segments() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    k.segment(1, &[ea], &[]);
    let check = k.ready();
    k.segment(2, &[k.original(2).1], &[]);
    check.look(&expect(&[(1, &a)]), &no_tags(), false);
    check.look(&expect(&[(1, &a)]), &no_tags(), false);
    let read: Vec<String> = k.requests().iter().filter(|s| s.method == Method::Get && s.key.starts_with("x/")).map(|s| s.key.clone()).collect();
    assert_eq!(vec![seg_key(1), seg_key(2)], read);
}

#[test]
fn a_segment_gone_since_the_check_keeps_every_photo() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    k.segment(1, &[ea], &[]);
    k.segment(2, &[k.original(2).1], &[]);
    let check = k.ready();
    k.lib.remove(&seg_key(2));
    assert_eq!(looks(&[(1, BucketLook::NotChecked)]), check.look(&expect(&[(1, &a)]), &no_tags(), false));
}

#[test]
fn an_entry_written_again_with_another_hash_since_the_check_is_not_the_same() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    k.segment(1, &[Entry { at_ms: 10, ..ea.clone() }], &[]);
    let check = k.ready();
    k.segment(2, &[Entry { at_ms: 20, sha256: Some("a".repeat(64)), ..ea }], &[]);
    assert_eq!(looks(&[(1, BucketLook::OtherSize)]), check.look(&expect(&[(1, &a)]), &no_tags(), false));
}

#[test]
fn an_object_written_again_with_other_bytes_of_the_same_length_since_its_read_back_is_not_there() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    k.segment(1, &[ea], &[]);
    let check = k.ready();
    assert_eq!(copy(&a), check.verify(&path(1), a.len() as u64, &go));
    let tag = check.tag_of(&path(1)).unwrap();
    assert_eq!(k.md5(1), tag, "the ETag the read-back was answered with, without its quotes");
    // Between the read-back and the move: the entry as it was, the object of the same length, other bytes.
    k.flip_in(1, 0);
    let expected = expect(&[(1, &a)]);
    let other = looks(&[(1, BucketLook::OtherSize)]);
    assert_eq!(other, check.look(&expected, &no_tags(), false));
    // A move made later in a session of its own, with the ETag the check's caller kept: before and after.
    let later = k.ready();
    assert_eq!(other, later.look(&expected, &tags(&[(1, &tag)]), false));
    assert_eq!(other, later.look_after(&expected, &tags(&[(1, &format!("\"{tag}\""))])));
    // With no ETag kept, the length alone is looked at, and the swap is not seen.
    assert_eq!(looks(&[(1, BucketLook::There)]), later.look(&expected, &no_tags(), false));
}

#[test]
fn an_unchanged_object_is_there_by_its_etag_and_a_head_that_gives_none_checks_nothing() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    k.segment(1, &[ea], &[]);
    let first = k.ready();
    first.verify(&path(1), a.len() as u64, &go);
    let tag = first.tag_of(&path(1)).unwrap();
    let later = k.ready();
    let expected = expect(&[(1, &a)]);
    let there = looks(&[(1, BucketLook::There)]);
    assert_eq!(there, later.look(&expected, &tags(&[(1, &format!("\"{tag}\""))]), false));
    assert_eq!(there, later.look_after(&expected, &tags(&[(1, &tag)])));
    k.lib.bucket.quirks(|q| q.reads_without_etag = true);
    let none = looks(&[(1, BucketLook::NotChecked)]);
    assert_eq!(none, later.look(&expected, &tags(&[(1, &tag)]), false));
    assert_eq!(none, later.look_after(&expected, &tags(&[(1, &tag)])));
}

#[test]
fn a_provider_that_gives_no_etag_is_looked_at_by_the_length_alone() {
    let k = Kit::new();
    k.lib.bucket.quirks(|q| q.reads_without_etag = true);
    let (a, ea) = k.original(1);
    k.segment(1, &[ea], &[]);
    let check = k.ready();
    assert_eq!(copy(&a), check.verify(&path(1), a.len() as u64, &go));
    assert_eq!(None, check.tag_of(&path(1)));
    k.flip_in(1, 0);
    assert_eq!(looks(&[(1, BucketLook::There)]), check.look(&expect(&[(1, &a)]), &no_tags(), false));
}

#[test]
fn what_the_read_back_read_is_kept_whole_or_the_spot_checks_parts_with_their_plain_hashes() {
    let k = Kit::new();
    let (plain, e) = k.original_of(1, 3 * C + 100, true);
    k.segment(1, &[e], &[]);
    let spot = k.backed(CopyReadBack { whole_up_to: CHUNK, in_full: false });
    assert_eq!(copy(&plain), spot.verify(&path(1), plain.len() as u64, &go));
    let seen = spot.read_back_of(&path(1)).unwrap();
    assert!(!seen.whole);
    // The first chunk and the last (a short one), by content offset, each with the hash of its plain bytes: for the caller's own file.
    assert_eq!(vec![(0, CHUNK as u32), (3 * CHUNK, 100)], seen.parts.iter().map(|p| (p.offset, p.length)).collect::<Vec<_>>());
    assert_eq!(vec![sha(&plain[..C]), sha(&plain[3 * C..])], seen.parts.iter().map(|p| p.sha256.clone()).collect::<Vec<_>>());
    let full = k.backed(CopyReadBack { whole_up_to: CHUNK, in_full: true });
    full.verify(&path(1), plain.len() as u64, &go);
    assert!(full.read_back_of(&path(1)).unwrap().whole);
    assert!(full.read_back_of(&path(1)).unwrap().parts.is_empty());
    // A copy not vouched for leaves nothing behind, not even an earlier read's.
    k.flip_in(1, 1);
    assert_eq!(BucketCopy::NotSame, full.verify(&path(1), plain.len() as u64, &go));
    assert_eq!(None, full.read_back_of(&path(1)));
}

#[test]
fn an_object_written_again_between_the_answers_of_one_read_back_is_not_checked() {
    let k = Kit::new();
    let (plain, e) = k.original_of(1, 3 * C, true);
    k.segment(1, &[e], &[]);
    let check = k.backed(CopyReadBack { whole_up_to: CHUNK, in_full: false });
    // A middle chunk, which a spot check never reads, changes right before its last chunk is asked for: only the ETag tells.
    let (last, lib) = (format!("bytes={}-", at(2)), k.lib.bucket.clone());
    k.lib.bucket.on_request(move |seen| {
        if range_of(seen, 1).is_some_and(|r| r.starts_with(&last)) {
            let mut bytes = lib.get(&path(1)).unwrap();
            bytes[at(1) + 10] ^= 1;
            lib.put(&path(1), &bytes);
        }
    });
    assert_eq!(BucketCopy::NotChecked, check.verify(&path(1), plain.len() as u64, &go));
    assert_eq!(None, check.tag_of(&path(1)));
    k.lib.bucket.clear_on_request();
    assert_eq!(copy(&plain), check.verify(&path(1), plain.len() as u64, &go));
    assert!(check.tag_of(&path(1)).is_some());
}

#[test]
fn only_the_wanted_entries_are_kept_but_every_segment_is_read() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    let (b, eb) = k.original(2);
    k.segment(1, &[ea, eb], &[]);
    let check = k.open_with(Some(&[1]), CopyReadBack::default()).unwrap();
    assert_eq!(copy(&a), check.verify(&path(1), a.len() as u64, &go));
    assert_eq!(BucketCopy::NotChecked, check.verify(&path(2), b.len() as u64, &go));
}

#[test]
fn nothing_is_ever_written() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    k.segment(1, &[ea], &[]);
    let check = k.ready();
    check.verify(&path(1), a.len() as u64, &go);
    k.segment(2, &[k.original(2).1], &[]);
    check.look(&expect(&[(1, &a)]), &no_tags(), false);
    check.look_after(&expect(&[(1, &a)]), &no_tags());
    k.refusal();
    check.close();
    assert!(!k.requests().is_empty());
    k.nothing_but_reads();
}

#[test]
fn a_closed_check_checks_nothing() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    k.segment(1, &[ea], &[]);
    let check = k.ready();
    check.close();
    assert_eq!(BucketCopy::NotChecked, check.verify(&path(1), a.len() as u64, &go));
    assert_eq!(looks(&[(1, BucketLook::NotChecked)]), check.look(&expect(&[(1, &a)]), &no_tags(), false));
}

// ---- The look after a move: never silent ----

#[test]
fn the_look_after_a_move_heads_every_object_even_when_the_list_changed_and_says_what_the_heads_prove() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    let (b, eb) = k.original(2);
    let (c, ec) = k.original(3);
    k.segment(1, &[ea, eb, ec], &[]);
    let check = k.ready();
    // While the dialog was up: a deletion of another format in the list, one object erased, one of another length.
    k.segment(2, &[], &[&newer_deletion(9)]);
    k.lib.remove(&path(2));
    k.stored(3, |bytes| bytes.push(0));
    let expected = expect(&[(1, &a), (2, &b), (3, &c)]);
    // The look before a batch says nothing then; the look after says what each HEAD proves, and only the list can vouch for the first.
    let after = looks(&[(1, BucketLook::NotChecked), (2, BucketLook::Missing), (3, BucketLook::OtherSize)]);
    assert_eq!(after, check.look_after(&expected, &no_tags()));
    assert_eq!(3, k.heads());
    assert_eq!(looks(&[(1, BucketLook::NotChecked), (2, BucketLook::NotChecked), (3, BucketLook::NotChecked)]), check.look(&expected, &no_tags(), false));
    // Spoiled for the rest of the check, and still every object is asked.
    assert_eq!(after, check.look_after(&expected, &no_tags()));
    assert_eq!(6, k.heads());
}

#[test]
fn a_look_after_with_the_list_whole_is_the_look() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    let (b, eb) = k.original(2);
    k.segment(1, &[ea, eb], &[]);
    let check = k.open_with(Some(&[1, 2]), CopyReadBack::default()).unwrap();
    k.lib.remove(&path(2));
    assert_eq!(looks(&[(1, BucketLook::There), (2, BucketLook::Missing)]), check.look_after(&expect(&[(1, &a), (2, &b)]), &no_tags()));
    // An object the check did not keep the entry of: a HEAD can still prove it gone, never that it is there.
    let (x, _) = k.original(7);
    assert_eq!(looks(&[(7, BucketLook::NotChecked)]), check.look_after(&expect(&[(7, &x)]), &no_tags()));
    k.lib.remove(&path(7));
    assert_eq!(looks(&[(7, BucketLook::Missing)]), check.look_after(&expect(&[(7, &x)]), &no_tags()));
}

#[test]
fn a_look_after_that_cannot_be_made_asks_nothing_and_says_not_checked() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    k.segment(1, &[ea], &[]);
    let check = k.ready();
    let heads = k.heads();
    k.lib.link.set(Link::Metered);
    let none = looks(&[(1, BucketLook::NotChecked)]);
    assert_eq!(none, check.look_after(&expect(&[(1, &a)]), &no_tags()));
    k.lib.link.set(Link::Unmetered);
    check.close();
    assert_eq!(none, check.look_after(&expect(&[(1, &a)]), &no_tags()));
    assert_eq!(heads, k.heads());
}

// ---- A read of the new segments that fails part way (review round 3, P1) ----

#[test]
fn a_new_segment_whose_read_failed_during_a_look_is_never_taken_as_read_afterwards() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    k.segment(1, &[ea], &[]);
    let check = k.ready();
    // Written after the check's first read (as during a move): another device's deletion of photo 1. Its read fails.
    k.segment(2, &[], &[&newer_deletion(1)]);
    let on = k.failing(seg_key(2));
    let expected = expect(&[(1, &a)]);
    let none = looks(&[(1, BucketLook::NotChecked)]);
    assert_eq!(none, check.look(&expected, &no_tags(), false));
    // The network is back: the same check never says the copy is there, before a batch or after it.
    on.store(false, Ordering::SeqCst);
    assert_eq!(none, check.look(&expected, &no_tags(), false));
    assert_eq!(none, check.look_after(&expected, &no_tags()));
    // A new check reads the deletion and pauses.
    assert_eq!(CopyCheckWhy::ListDamaged, k.cannot().why);
}

#[test]
fn a_read_of_the_list_that_failed_spoils_the_rest_of_the_check_even_when_the_segment_is_harmless() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    k.segment(1, &[ea], &[]);
    let check = k.ready();
    k.segment(2, &[k.original(5).1], &[]);
    let on = k.failing(seg_key(2));
    let expected = expect(&[(1, &a)]);
    let none = looks(&[(1, BucketLook::NotChecked)]);
    assert_eq!(none, check.look(&expected, &no_tags(), false));
    // What the bucket held while the request failed is not known: nothing this check says vouches for a copy any more.
    on.store(false, Ordering::SeqCst);
    assert_eq!(none, check.look(&expected, &no_tags(), false));
    assert_eq!(none, check.look_after(&expected, &no_tags()));
    // A HEAD still proves a copy gone.
    k.lib.remove(&path(1));
    assert_eq!(looks(&[(1, BucketLook::Missing)]), check.look_after(&expected, &no_tags()));
}

#[test]
fn a_read_of_the_list_that_failed_in_the_look_after_a_move_spoils_the_rest_of_the_check_too() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    k.segment(1, &[ea], &[]);
    let check = k.ready();
    k.segment(2, &[k.original(5).1], &[]);
    let on = k.failing(seg_key(2));
    let expected = expect(&[(1, &a)]);
    let none = looks(&[(1, BucketLook::NotChecked)]);
    // The look after the move is the first to read the new segment, and its request fails: its HEAD alone cannot vouch.
    assert_eq!(none, check.look_after(&expected, &no_tags()));
    on.store(false, Ordering::SeqCst);
    // Spoiled from then on, whichever look comes next.
    assert_eq!(none, check.look_after(&expected, &no_tags()));
    assert_eq!(none, check.look(&expected, &no_tags(), false));
}

#[test]
fn a_segment_read_just_before_the_wifi_went_is_read_again_when_it_is_back() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    k.segment(1, &[ea], &[]);
    let check = k.ready();
    // Segment 2 (the deletion) reads whole; the Wi-Fi goes before segment 3 is asked for.
    k.segment(2, &[], &[&newer_deletion(1)]);
    k.segment(3, &[k.original(5).1], &[]);
    let dropped = Arc::new(AtomicBool::new(false));
    let (flag, link) = (dropped.clone(), k.lib.link.clone());
    k.lib.bucket.on_request(move |seen| {
        if seen.method == Method::Get && seen.key == seg_key(2) && !flag.swap(true, Ordering::SeqCst) {
            link.set(Link::Metered);
        }
    });
    let expected = expect(&[(1, &a)]);
    let none = looks(&[(1, BucketLook::NotChecked)]);
    assert_eq!(none, check.look(&expected, &no_tags(), false));
    assert!(dropped.load(Ordering::SeqCst));
    assert_eq!(0, k.gets(&seg_key(3)), "segment 3 was not asked for");
    // Back on Wi-Fi: nothing of the cut read was kept, so segment 2 is read again and its deletion seen.
    k.lib.link.set(Link::Unmetered);
    assert_eq!(none, check.look(&expected, &no_tags(), false));
    assert_eq!(2, k.gets(&seg_key(2)));
    assert_eq!(none, check.look_after(&expected, &no_tags()));
}

// ---- The probe before a check starts: the marker and the key object, no index ----

#[test]
fn the_probe_reads_no_segment_and_says_what_the_check_would() {
    let k = Kit::new();
    k.segment(1, &[k.original(1).1], &[]);
    assert_eq!(None, k.refusal());
    assert!(k.requests().iter().all(|s| !s.key.starts_with("x/")), "no segment fetched");
    k.lib.remove("k");
    assert_eq!(Some(CopyCheckWhy::RepositoryDamaged), k.refusal().map(|c| c.why));
    k.lib.link.set(Link::Metered);
    assert_eq!(Some(CopyCheckWhy::Metered), k.refusal().map(|c| c.why));
    k.nothing_but_reads();
}

// ---- Only the engine: what Kotlin has no case for, or words otherwise ----

#[test]
fn a_bucket_that_is_gone_or_refuses_is_not_checked_and_only_the_objects_own_404_is_missing() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    k.segment(1, &[ea], &[]);
    let check = k.ready();
    // Kotlin's reads come out classified: a 404 that names the bucket is a refusal, never "the object is not there".
    k.lib.bucket.quirks(|q| q.no_bucket = true);
    assert_eq!(BucketCopy::NotChecked, check.verify(&path(1), a.len() as u64, &go));
    k.lib.bucket.quirks(|q| {
        q.no_bucket = false;
        q.refuses_key = true;
    });
    assert_eq!(BucketCopy::NotChecked, check.verify(&path(1), a.len() as u64, &go));
    k.lib.bucket.quirks(|q| q.refuses_key = false);
    k.lib.remove(&path(1));
    assert_eq!(BucketCopy::Missing, check.verify(&path(1), a.len() as u64, &go));
    assert_eq!(None, check.read_back_of(&path(1)));
}

#[test]
fn a_path_that_is_no_object_path_is_missing_and_asks_nothing() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    k.segment(1, &[ea], &[]);
    let check = k.ready();
    let before = k.requests().len();
    let upper = format!("o/{}", orig_id(0xabc).to_uppercase());
    for bad in [orig_id(1), format!("t/{}", orig_id(1)), format!("o/{}", &orig_id(1)[1..]), format!("o/{}g", &orig_id(1)[1..]), upper] {
        assert_eq!(BucketCopy::Missing, check.verify(&bad, a.len() as u64, &go), "{bad}");
        let one: HashMap<String, WholeCopy> = [(bad.clone(), whole(&a))].into();
        assert_eq!(Some(&BucketLook::Missing), check.look_after(&one, &no_tags()).get(&bad), "{bad}");
    }
    assert_eq!(before + 5, k.requests().len(), "only the five listings of the looks");
}

#[test]
fn the_callers_scope_ending_ends_the_check_and_it_vouches_for_nothing() {
    let k = Kit::new();
    let (a, ea) = k.original(1);
    k.segment(1, &[ea], &[]);
    let scope = Cancel::new();
    let check = CopyCheck::of(&k.repo, k.lib.link.clone(), scope.clone(), None, k.rig.log.clone(), CopyReadBack::default()).unwrap();
    assert_eq!(copy(&a), check.verify(&path(1), a.len() as u64, &go));
    scope.cancel();
    let none = looks(&[(1, BucketLook::NotChecked)]);
    assert_eq!(BucketCopy::NotChecked, check.verify(&path(1), a.len() as u64, &go));
    assert_eq!(none, check.look(&expect(&[(1, &a)]), &no_tags(), false));
    assert_eq!(none, check.look_after(&expect(&[(1, &a)]), &no_tags()));
}

#[test]
fn the_first_read_counts_what_it_saw_and_the_log_names_no_file() {
    let k = Kit::new();
    let (_, ea) = k.original(1);
    k.segment(1, &[ea.clone()], &[]);
    k.segment(2, &[Entry { at_ms: 5, ..ea }], &[&tombstone(4, 9)]);
    k.lib.put("x/notes.txt", b"a stray");
    let check = k.ready();
    let stats = check.stats().unwrap();
    assert_eq!((3, 0, 0, 0, 0, false, 1, 0), (stats.segments, stats.unreadable, stats.gaps, stats.bad_lines, stats.newer_lines, stats.cut, stats.strays, stats.duplicate_seqs));
    assert!(!stats.damaged());
    assert_eq!((check.target_id().to_owned(), check.stamp().to_owned()), (k.repo.destination().unwrap().target_id(), k.repo.stamp().unwrap()));
    let said = k.rig.log.all().join("\n");
    assert!(said.contains("open: 3 segments, unreadable 0, gaps 0, bad lines 0, newer 0, cut false, strays 1"), "{said}");
    assert!(!said.contains(&orig_id(1)) && !said.contains("IMG_"), "never a name or an id");
}

/// The engine-side read-only guarantee, by the source: the check reaches the bucket through `ObjectReads` alone (listings,
/// GETs and HEADs), and names no client, no write and nothing of the one eraser.
#[test]
fn the_check_holds_nothing_that_can_write() {
    let src = std::fs::read_to_string(std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("src/library/copy_check.rs")).unwrap();
    let code: String = src.lines().filter(|l| !l.trim_start().starts_with("//")).collect::<Vec<_>>().join("\n");
    assert!(code.contains("self.reader.reads()"), "the scan reads the source");
    for word in ["S3Client", "Door", "Method::", ".put", "upload", "erase", "copy_back", "versions", "Store", "bucket::gateway", "bucket::erase", "bucket::listing", "std::fs", "std::net"] {
        assert!(!code.contains(word), "copy_check.rs names `{word}`");
    }
    let reads: Vec<&str> = code.match_indices(".reads().").map(|(i, _)| code[i + 9..].split('(').next().unwrap()).collect();
    assert_eq!(vec!["get_limited", "list_page", "get_limited", "get_ranged", "head"], reads, "every bucket call of the check");
}
