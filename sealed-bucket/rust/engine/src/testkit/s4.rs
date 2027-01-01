//! Stream S4's own fakes and helpers (only S4 edits this file): entries and segments made as a backup run makes them
//! (Kotlin `LibraryKit`), sealed with `gcb_core` and put in a `MemBucket` (Kotlin `LibraryBucket`), and the library's
//! bucket reads over S1's client on a `MemDoor`.

use gcb_core::index::Entry;
use std::fmt::Write as _;

/// The SHA-256 of `text` as 64 lower-case hex.
pub fn sha(text: &str) -> String {
    gcb_core::hash::sha256_hex(text.as_bytes())
}

/// The id of the file number `n`.
pub fn id(n: u32) -> String {
    sha(&format!("id{n}"))
}

/// A segment's name: 32 lower-case hex, in the order of `n`.
pub fn name(n: u32) -> String {
    format!("{n:032x}")
}

/// The entry of file `n` with Kotlin `LibraryKit.entry`'s defaults; tests change the fields they need.
pub fn entry(n: u32) -> Entry {
    Entry {
        id: id(n),
        name: format!("IMG_{n}.jpg"),
        folder: "DCIM/Camera/".to_owned(),
        mime: "image/jpeg".to_owned(),
        size: 1000 + u64::from(n),
        modified_ms: 1_700_000_000_000 + i64::from(n),
        taken_ms: 1_700_000_000_000 + i64::from(n) * 1000,
        width: 4000,
        height: 3000,
        private_folder: false,
        sha256: Some(sha(&format!("h{n}"))),
        thumbnail: true,
        at_ms: i64::from(n),
        rebuilt: false,
    }
}

fn text(out: &mut String, key: &str, value: &str) {
    let _ = write!(out, "\"{key}\":");
    gcb_core::json::write_string(out, value);
    out.push(',');
}

/// The entry's index line as Kotlin `CloudEntry.toJson` writes it (`h256` only when there is one, `rb` only when true).
pub fn line(e: &Entry) -> String {
    let mut o = String::from("{\"v\":1,");
    text(&mut o, "id", &e.id);
    text(&mut o, "n", &e.name);
    text(&mut o, "d", &e.folder);
    text(&mut o, "m", &e.mime);
    let _ = write!(o, "\"s\":{},\"mod\":{},\"t\":{},\"w\":{},\"h\":{},\"p\":{},", e.size, e.modified_ms, e.taken_ms, e.width, e.height, e.private_folder);
    if let Some(h) = &e.sha256 {
        text(&mut o, "h256", h);
    }
    let _ = write!(o, "\"th\":{},\"at\":{}", e.thumbnail, e.at_ms);
    if e.rebuilt {
        o.push_str(",\"rb\":true");
    }
    o.push('}');
    o
}

/// A segment's plaintext: its first line, then `entries` and any `extra` lines as they are (damaged or not).
pub fn plain(seq: u32, entries: &[Entry], replaces: &[u32], extra: &[&str]) -> Vec<u8> {
    let list = replaces.iter().map(u32::to_string).collect::<Vec<_>>().join(",");
    let mut s = format!("{{\"seg\":1,\"seq\":{seq},\"replaces\":[{list}]}}");
    for e in entries {
        s.push('\n');
        s.push_str(&line(e));
    }
    for l in extra {
        s.push('\n');
        s.push_str(l);
    }
    s.into_bytes()
}

// ------------------------------------------------------------------------------------------------------------ the bucket

use crate::bucket::client::S3Client;
use crate::cancel::Cancel;
use crate::library::reader::{MakeReads, ObjectReads};
use crate::ports::{Method, NoLog};
use crate::testkit::{ManualClock, MemBucket};
use std::sync::Arc;

/// How many times the test reads ask before giving up: a fault meant to fail one read is injected this many times.
pub const TRIES: usize = 2;

/// A `MakeReads` over `bucket`: S1's client on a door of its own, with a screen's two tries and a clock that waits for
/// nothing, its door cancelled with the client's `Cancel` (as `Repository::reader` makes them).
pub fn mem_reads(bucket: &MemBucket, prefix: &str) -> MakeReads {
    let (bucket, prefix) = (bucket.clone(), prefix.to_owned());
    let clock = Arc::new(ManualClock::new(bucket.now_ms()));
    Arc::new(move |cancel: Arc<Cancel>| {
        let door = bucket.door();
        cancel.watch(door.clone());
        Arc::new(S3Client::new(door, &prefix, clock.clone(), Arc::new(NoLog), cancel).with_tries(TRIES as u32)) as Arc<dyn ObjectReads>
    })
}

// ------------------------------------------------------------------------------------------------------------ the rig

use crate::library::reader::{CloudReader, ReaderParts};
use crate::ports::{Link, LinkSource};
use crate::testkit::VecLog;
use std::collections::HashSet;
use std::sync::Mutex;
use zeroize::Zeroizing;

/// The phone's network, set by a test.
pub struct SetLink(pub Mutex<Link>);

impl SetLink {
    pub fn set(&self, link: Link) {
        *self.0.lock().unwrap() = link;
    }
}

impl LinkSource for SetLink {
    fn link(&self) -> Link {
        *self.0.lock().unwrap()
    }
}

/// A bucket of this phone's backup (Kotlin `CloudRig` with `writeRepo`, and `LibraryBucket`): `repo.json` and `k` for a test
/// master key and code, made at run time; segments, thumbnails and originals sealed by `gcb_core` and put in straight.
pub struct LibRig {
    pub bucket: MemBucket,
    pub master: [u8; 32],
    pub code: [u8; 16],
    pub prefix: String,
    pub link: Arc<SetLink>,
    pub log: Arc<VecLog>,
}

impl Default for LibRig {
    fn default() -> LibRig {
        LibRig::new()
    }
}

impl LibRig {
    pub fn new() -> LibRig {
        let master: [u8; 32] = core::array::from_fn(|i| (i as u8).wrapping_mul(7).wrapping_add(3));
        let code: [u8; 16] = core::array::from_fn(|i| (i as u8).wrapping_mul(13).wrapping_add(1));
        let rig = LibRig {
            bucket: MemBucket::new("s3.test.example", "library"),
            master,
            code,
            prefix: String::new(),
            link: Arc::new(SetLink(Mutex::new(Link::Unmetered))),
            log: Arc::new(VecLog::default()),
        };
        rig.write_repo();
        rig
    }

    pub fn write_repo(&self) {
        let marker = format!("{{\"gcb\":1,\"check\":\"{}\"}}", gcb_core::keys::repo_check(&self.code));
        self.bucket.put(&format!("{}repo.json", self.prefix), marker.as_bytes());
        self.bucket.put(&format!("{}k", self.prefix), &gcb_core::container::seal_key_object(&self.code, &self.master).unwrap());
    }

    pub fn reader_with(&self, lost: HashSet<String>) -> Arc<CloudReader> {
        self.reader_over(mem_reads(&self.bucket, &self.prefix), lost)
    }

    /// A reader whose clients `make` makes (a test wraps `mem_reads` to make the bucket say something else).
    pub fn reader_over(&self, make: MakeReads, lost: HashSet<String>) -> Arc<CloudReader> {
        CloudReader::new(ReaderParts {
            make,
            master: Zeroizing::new(self.master),
            code: Zeroizing::new(self.code),
            stamp: "stamp-1".to_owned(),
            target_id: "cloud:test".to_owned(),
            link: self.link.clone(),
            lost_ids: lost,
            log: self.log.clone(),
        })
    }

    pub fn reader(&self) -> Arc<CloudReader> {
        self.reader_with(HashSet::new())
    }

    /// `plain` sealed as the writer seals the segment `name`.
    pub fn sealed_segment(&self, name: &str, plain: &[u8]) -> Vec<u8> {
        let id = gcb_core::format::name_id(name).unwrap();
        gcb_core::container::seal(&self.master, gcb_core::format::KIND_INDEX, &id, plain, None).unwrap()
    }

    /// Puts the segment `name` in the bucket (not a request); its sealed bytes.
    pub fn put_segment(&self, name: &str, plain: &[u8]) -> Vec<u8> {
        let sealed = self.sealed_segment(name, plain);
        self.bucket.put(&format!("{}x/{name}", self.prefix), &sealed);
        sealed
    }

    pub fn put(&self, key: &str, bytes: &[u8]) {
        self.bucket.put(&format!("{}{key}", self.prefix), bytes);
    }

    pub fn remove(&self, key: &str) {
        self.bucket.remove(&format!("{}{key}", self.prefix));
    }

    /// `segments` segments of `per` files each, numbered from `from`; the files of one segment are in no other.
    pub fn fill(&self, segments: u32, per: u32, from: u32) {
        for k in from..from + segments {
            let es: Vec<Entry> = (0..per).map(|j| entry((k - 1) * per + j + 1)).collect();
            self.put_segment(&name(k), &plain(k, &es, &[], &[]));
        }
    }

    /// The requests that wrote, hid or deleted anything.
    pub fn writes(&self) -> usize {
        self.bucket.requests().iter().filter(|s| matches!(s.method, Method::Put | Method::Post | Method::Delete)).count()
    }

    /// The listing requests.
    pub fn lists(&self) -> usize {
        self.bucket.requests().iter().filter(|s| s.method == Method::Get && s.key.is_empty() && s.has("list-type")).count()
    }

    /// The listing requests of one folder (`x/`, `o/`).
    pub fn lists_of(&self, folder: &str) -> usize {
        let (plain, escaped) = (format!("{}{folder}", self.prefix), format!("{}{folder}", self.prefix).replace('/', "%2F"));
        self.bucket.requests().iter().filter(|s| s.method == Method::Get && s.key.is_empty() && s.has("list-type") && s.param("prefix").is_some_and(|p| p == plain || p == escaped)).count()
    }

    /// The ranged reads of an original's first bytes (its own record).
    pub fn head_reads(&self) -> Vec<String> {
        let o = format!("{}o/", self.prefix);
        self.bucket.requests().iter().filter(|s| s.method == Method::Get && s.key.starts_with(&o)).map(|s| s.key[self.prefix.len()..].to_owned()).collect()
    }

    /// Puts `o/<id>` as a backup writes it for `e` (not a request): its block is `e`'s line, its body `e.size` bytes. Its id.
    pub fn put_object(&self, e: &Entry) -> String {
        let id = gcb_core::hex_array::<32>(&e.id).unwrap();
        let body = noise(e.size as usize, e.size);
        let sealed = gcb_core::container::seal(&self.master, gcb_core::format::KIND_ORIGINAL, &id, &body, Some(line(e).as_bytes())).unwrap();
        self.put(&format!("o/{}", e.id), &sealed);
        e.id.clone()
    }

    /// The reads of a segment.
    pub fn segment_gets(&self) -> usize {
        self.bucket.count(Method::Get, &format!("{}x/", self.prefix))
    }
}

// ---- fork: chunks, originals, thumbs

/// `size` bytes from `seed`, the same each time (Kotlin `Random(seed).nextBytes`).
pub fn noise(size: usize, seed: u64) -> Vec<u8> {
    let mut x = seed.wrapping_mul(0x9e37_79b9_7f4a_7c15) | 1;
    (0..size)
        .map(|_| {
            x ^= x << 13;
            x ^= x >> 7;
            x ^= x << 17;
            (x >> 24) as u8
        })
        .collect()
}

/// An original's id of the test's own (Kotlin `OriginalKit.id`).
pub fn orig_id(n: u32) -> String {
    format!("{n:064x}")
}

/// The block entry of a video (Kotlin `OriginalKit.entry`).
pub fn orig_entry(id_hex: &str, size: u64) -> Entry {
    Entry {
        id: id_hex.to_owned(),
        name: "IMG_1.jpg".to_owned(),
        folder: "DCIM/Camera/".to_owned(),
        mime: "video/mp4".to_owned(),
        size,
        modified_ms: 1_700_000_000_000,
        taken_ms: 0,
        width: 0,
        height: 0,
        private_folder: false,
        sha256: None,
        thumbnail: false,
        at_ms: 1_735_300_000_000,
        rebuilt: false,
    }
}

/// An original of `plain` exactly as a backup writes it (header, sealed block, sealed chunks), its block naming `block_id`.
pub fn seal_original_as(master: &[u8; 32], id_hex: &str, block_id: &str, plain: &[u8]) -> Vec<u8> {
    let id = gcb_core::hex_array::<32>(id_hex).unwrap();
    let json = line(&orig_entry(block_id, plain.len() as u64));
    gcb_core::container::seal(master, gcb_core::format::KIND_ORIGINAL, &id, plain, Some(json.as_bytes())).unwrap()
}

pub fn seal_original(master: &[u8; 32], id_hex: &str, plain: &[u8]) -> Vec<u8> {
    seal_original_as(master, id_hex, id_hex, plain)
}

/// A JPEG-looking thumbnail sealed as a backup writes `t/<id>`.
pub fn seal_thumb(master: &[u8; 32], id_hex: &str, plain: &[u8]) -> Vec<u8> {
    let id = gcb_core::hex_array::<32>(id_hex).unwrap();
    gcb_core::container::seal(master, gcb_core::format::KIND_THUMB, &id, plain, None).unwrap()
}

impl LibRig {
    /// Puts `o/<orig_id(n)>` sealed from `plain` (not a request); its id.
    pub fn put_original(&self, n: u32, plain: &[u8]) -> String {
        let id = orig_id(n);
        self.put(&format!("o/{id}"), &seal_original(&self.master, &id, plain));
        id
    }

    /// Puts `t/<orig_id(n)>`: the JPEG markers around `size` bytes of noise, sealed; its plaintext.
    pub fn put_thumb(&self, n: u32, size: usize) -> Vec<u8> {
        let plain = [&[0xff, 0xd8][..], &noise(size, u64::from(n)), &[0xff, 0xd9]].concat();
        self.put(&format!("t/{}", orig_id(n)), &seal_thumb(&self.master, &orig_id(n), &plain));
        plain
    }

    /// What the bucket holds at `key`.
    pub fn object(&self, key: &str) -> Vec<u8> {
        self.bucket.get(&format!("{}{key}", self.prefix)).unwrap()
    }

    /// The `Range` starts of the GETs of `o/`, in order.
    pub fn window_starts(&self) -> Vec<u64> {
        let o = format!("{}o/", self.prefix);
        self.bucket
            .requests()
            .iter()
            .filter(|s| s.method == Method::Get && s.key.starts_with(&o))
            .filter_map(|s| s.header("Range")?.strip_prefix("bytes=")?.split('-').next()?.parse().ok())
            .collect()
    }
}
