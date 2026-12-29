//! Kotlin `CloudReader` and `BucketReads`: one read-only session of the bucket that is the destination now (docs/CLOUD_BACKUP.md
//! section 13). Its own clients, this phone's master key and the recovery code, and the repository check of a visit. **It
//! never writes**: not `k`, not `repo.json`, nothing. `close` ends every request at once and for good (the session's `Cancel`
//! and every video client's), then wipes the key and the code; a key is only used inside `with_master`, which a close waits for.

use crate::bucket::client::{Listed, S3Client};
use crate::cancel::Cancel;
use crate::error::{CloudError, CloudWhy, OpenWhy};
use crate::ports::{Link, LinkSource, Log};
use gcb_core::json::{self, Value};
use std::collections::HashSet;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, PoisonError, RwLock};
use zeroize::Zeroizing;

const TAG: &str = "CloudReader";

/// The `BadAnswer` of a body bigger than the limit asked for (Kotlin `S3Error` code `TooLarge`).
pub const TOO_LARGE: &str = "TooLarge";

/// The most of `k` or `repo.json` that is read: both are a few hundred bytes.
pub const REPO_FILE_LIMIT: u64 = 4096;

/// One page of `ListObjectsV2` (Kotlin `S3Client.Page`).
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct Page {
    pub objects: Vec<Listed>,
    pub next: Option<String>,
}

/// One ranged read as answered (Kotlin `RangedAnswer`): nothing is read from an answer that is not a 206.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RangedAnswer {
    pub status: u16,
    pub content_range: Option<String>,
    pub bytes: Vec<u8>,
}

/// The read-only half of a bucket client (Kotlin `BucketReads`): listings and GETs, nothing that writes, so a library, an
/// open or a restore holds no way to change the bucket. Keys are relative to the destination's folder.
pub trait ObjectReads: Send + Sync {
    /// One page under `prefix`.
    fn list_page(&self, prefix: &str, max_keys: u32, token: Option<&str>) -> Result<Page, CloudError>;
    /// The bytes of `key`, at most `limit` of them (more is `BadAnswer(TOO_LARGE)`), `None` when it is not there.
    fn get_limited(&self, key: &str, limit: u64) -> Result<Option<Vec<u8>>, CloudError>;
    /// One ranged read; a missing object is `Err(Missing)` here.
    fn get_ranged(&self, key: &str, from: u64, to_inclusive: u64) -> Result<RangedAnswer, CloudError>;
}

/// Over S1's client. Until it has a page call, a limited get and the ranged answer's header, the list is one page and the
/// range answer carries no `Content-Range` (so a chunk read refuses it: docs/RUST_CORE.md, S4 notes).
impl ObjectReads for S3Client {
    fn list_page(&self, prefix: &str, _max_keys: u32, _token: Option<&str>) -> Result<Page, CloudError> {
        Ok(Page { objects: self.list(prefix)?, next: None })
    }

    fn get_limited(&self, key: &str, limit: u64) -> Result<Option<Vec<u8>>, CloudError> {
        match self.get(key) {
            Ok(b) if b.len() as u64 > limit => Err(CloudError::BadAnswer(TOO_LARGE)),
            Ok(b) => Ok(Some(b)),
            Err(CloudError::Missing) => Ok(None),
            Err(e) => Err(e),
        }
    }

    fn get_ranged(&self, key: &str, from: u64, to_inclusive: u64) -> Result<RangedAnswer, CloudError> {
        let bytes = self.get_range(key, from, to_inclusive.saturating_sub(from) + 1)?;
        Ok(RangedAnswer { status: 206, content_range: None, bytes })
    }
}

/// Makes a client of the destination stopped by the `Cancel` given (Kotlin `makeClient(stop, maxTries)`).
pub type MakeReads = Arc<dyn Fn(Arc<Cancel>) -> Arc<dyn ObjectReads> + Send + Sync>;

/// What a reader is made of (S2's `Repository::reader` builds it).
pub struct ReaderParts {
    pub make: MakeReads,
    pub master: Zeroizing<[u8; 32]>,
    /// The recovery code's 16 bytes: opens `k` once, then wiped.
    pub code: Zeroizing<[u8; 16]>,
    /// The phone's records of this destination are stamped with it.
    pub stamp: String,
    /// The ledger id of the destination.
    pub target_id: String,
    pub link: Arc<dyn LinkSource>,
    /// What the last backup check found missing in the bucket.
    pub lost_ids: HashSet<String>,
    pub log: Arc<dyn Log>,
}

/// What the repository check found (Kotlin `RepoCheck`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RepoCheck {
    /// This phone's backup. `key_object_missing`: `k` is gone (the next backup writes it again).
    Ok { key_object_missing: bool },
    Refused(CloudWhy),
    /// The bucket did not answer after the client's tries: Try again (the code is kept for it).
    Unreachable,
    Closed,
}

/// Why an open of a small object failed.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum OpenFail {
    /// The reader is closed: the key is gone.
    Closed,
    /// It does not open to this phone's key (a changed byte, another object's bytes, not ours).
    Damaged,
}

pub struct CloudReader {
    pub stamp: String,
    pub target_id: String,
    pub lost_ids: HashSet<String>,
    make: MakeReads,
    link: Arc<dyn LinkSource>,
    log: Arc<dyn Log>,
    cancel: Arc<Cancel>,
    reads: Arc<dyn ObjectReads>,
    extra: Mutex<Vec<Arc<Cancel>>>,
    master: Arc<RwLock<Option<Zeroizing<[u8; 32]>>>>,
    code: Mutex<Option<Zeroizing<[u8; 16]>>>,
    checked: Mutex<Option<RepoCheck>>,
    closed: AtomicBool,
}

impl CloudReader {
    pub fn new(parts: ReaderParts) -> Arc<CloudReader> {
        let cancel = Cancel::new();
        let reads = (parts.make)(cancel.clone());
        Arc::new(CloudReader {
            stamp: parts.stamp,
            target_id: parts.target_id,
            lost_ids: parts.lost_ids,
            make: parts.make,
            link: parts.link,
            log: parts.log,
            cancel,
            reads,
            extra: Mutex::new(Vec::new()),
            master: Arc::new(RwLock::new(Some(parts.master))),
            code: Mutex::new(Some(parts.code)),
            checked: Mutex::new(None),
            closed: AtomicBool::new(false),
        })
    }

    pub fn closed(&self) -> bool {
        self.closed.load(Ordering::SeqCst)
    }

    /// The session's own client: the list and the thumbnails.
    pub fn reads(&self) -> &Arc<dyn ObjectReads> {
        &self.reads
    }

    /// The session's stop: a host's Back or the screen's end cancels it through `close`.
    pub fn cancel_handle(&self) -> Arc<Cancel> {
        self.cancel.clone()
    }

    /// A client of its own (one per opened video), stopped with this session or alone by the `Cancel` it comes with.
    pub fn new_reads(&self) -> Result<(Arc<dyn ObjectReads>, Arc<Cancel>), OpenWhy> {
        if self.closed() {
            return Err(OpenWhy::Closed);
        }
        let cancel = Cancel::new();
        let reads = (self.make)(cancel.clone());
        self.extra.lock().unwrap_or_else(PoisonError::into_inner).push(cancel.clone());
        // A close that ran between the look above and the push would miss it.
        if self.closed() {
            cancel.cancel();
        }
        Ok((reads, cancel))
    }

    /// The phone's network now, as the session's rule sees it: none once the session is closed.
    pub fn link(&self) -> Link {
        if self.closed() { Link::Offline } else { self.link.link() }
    }

    /// `None` when a request may go now: `allow_metered` is the user's tap for mobile data (this visit, or this file).
    pub fn gate(&self, allow_metered: bool) -> Option<OpenWhy> {
        if self.closed() {
            return Some(OpenWhy::Closed);
        }
        match self.link() {
            Link::Offline => Some(OpenWhy::Offline),
            Link::Metered if !allow_metered => Some(OpenWhy::NeedsMetered),
            _ => None,
        }
    }

    /// Once a visit, before anything else is read: `repo.json` (a `gcb` above 1 refuses), then `k`, opened with the recovery
    /// code and compared with this phone's master key. A `k` that does not open to it is a different backup; a missing `k`
    /// is no refusal. **Nothing is written.** The code is wiped once the answer is final; an unreachable bucket keeps it.
    pub fn check(&self) -> RepoCheck {
        let mut checked = self.checked.lock().unwrap_or_else(PoisonError::into_inner);
        if let Some(c) = *checked {
            return c;
        }
        if self.closed() {
            return RepoCheck::Closed;
        }
        let result = match self.check_once() {
            Ok(r) => r,
            Err(CloudError::Stopped) => RepoCheck::Closed,
            Err(_) if self.closed() => RepoCheck::Closed,
            Err(CloudError::Unavailable(why)) => RepoCheck::Refused(why),
            Err(_) => RepoCheck::Unreachable,
        };
        if matches!(result, RepoCheck::Ok { .. } | RepoCheck::Refused(_)) {
            *checked = Some(result);
            self.code.lock().unwrap_or_else(PoisonError::into_inner).take();
        }
        self.log.i(TAG.to_owned(), format!("check: {}", kind_of(result)));
        result
    }

    fn check_once(&self) -> Result<RepoCheck, CloudError> {
        // A marker over the limit is a damaged one (an empty answer), never a failure of the bucket.
        let marker = match self.reads.get_limited("repo.json", REPO_FILE_LIMIT) {
            Err(CloudError::BadAnswer(TOO_LARGE)) => Some(Vec::new()),
            other => other?,
        };
        if marker.as_deref().is_some_and(marker_is_newer) {
            return Ok(RepoCheck::Refused(CloudWhy::NewerFormat));
        }
        let obj = match self.reads.get_limited("k", REPO_FILE_LIMIT) {
            Err(CloudError::BadAnswer(TOO_LARGE)) => return Err(CloudError::Unavailable(CloudWhy::BadRepository)),
            other => other?,
        };
        Ok(match obj {
            None => RepoCheck::Ok { key_object_missing: true },
            Some(obj) if self.opens_to_this_phone(&obj) => RepoCheck::Ok { key_object_missing: false },
            Some(_) => RepoCheck::Refused(CloudWhy::WrongCode),
        })
    }

    /// `None` when `check` found this phone's backup; a screen's first read asks this before its first request.
    pub fn check_refusal(&self) -> Option<(OpenWhy, Option<CloudWhy>)> {
        match self.check() {
            RepoCheck::Ok { .. } => None,
            RepoCheck::Refused(why) => Some((OpenWhy::Refused, Some(why))),
            RepoCheck::Unreachable => Some((OpenWhy::Unreachable, None)),
            RepoCheck::Closed => Some((OpenWhy::Closed, None)),
        }
    }

    fn opens_to_this_phone(&self, obj: &[u8]) -> bool {
        let code = self.code.lock().unwrap_or_else(PoisonError::into_inner);
        let Some(code) = code.as_ref() else { return false };
        self.with_master(|master| {
            if master.iter().all(|b| *b == 0) {
                return false;
            }
            gcb_core::container::open_key_object(code, obj).is_ok_and(|k| same(&k[..], master))
        })
        .unwrap_or(false)
    }

    /// `f` with this phone's master key; `Err(Closed)` when the session is closed. A close waits for it to end. No network inside.
    pub fn with_master<T>(&self, f: impl FnOnce(&[u8; 32]) -> T) -> Result<T, OpenFail> {
        let master = self.master.read().unwrap_or_else(PoisonError::into_inner);
        match master.as_ref() {
            Some(m) if !self.closed() => Ok(f(m)),
            _ => Err(OpenFail::Closed),
        }
    }

    /// `f` with the keys made from the master key (Kotlin `withKeys`).
    pub fn with_keys<T>(&self, f: impl FnOnce(&gcb_core::keys::CloudKeys) -> T) -> Result<T, OpenFail> {
        self.with_master(|m| f(&gcb_core::keys::CloudKeys::new(m)))
    }

    /// A whole small object (a thumbnail, a segment) of `kind` named by `id`, opened into memory.
    pub fn open_small(&self, kind: u8, id: &[u8; 32], bytes: &[u8]) -> Result<Vec<u8>, OpenFail> {
        self.with_master(|m| gcb_core::container::open_small(m, kind, id, bytes).map_err(|_| OpenFail::Damaged))?
    }

    /// Ends every request at once and for good, then wipes the key and the code. From any thread; twice is once.
    pub fn close(&self) {
        if self.closed.swap(true, Ordering::SeqCst) {
            return;
        }
        self.cancel.cancel();
        let extra = std::mem::take(&mut *self.extra.lock().unwrap_or_else(PoisonError::into_inner));
        for c in extra {
            c.cancel();
        }
        self.code.lock().unwrap_or_else(PoisonError::into_inner).take();
        // Dropping the Zeroizing wipes the key. A key in use is wiped when its use ends, on a thread of its own, so a close on
        // the host's main thread never waits.
        match self.master.try_write() {
            Ok(mut m) => drop(m.take()),
            Err(_) => {
                let master = self.master.clone();
                std::thread::spawn(move || drop(master.write().unwrap_or_else(PoisonError::into_inner).take()));
            }
        }
    }
}

impl Drop for CloudReader {
    fn drop(&mut self) {
        self.close();
    }
}

fn kind_of(c: RepoCheck) -> &'static str {
    match c {
        RepoCheck::Ok { .. } => "Ok",
        RepoCheck::Refused(_) => "Refused",
        RepoCheck::Unreachable => "Unreachable",
        RepoCheck::Closed => "Closed",
    }
}

fn same(a: &[u8], b: &[u8]) -> bool {
    a.len() == b.len() && a.iter().zip(b).fold(0u8, |acc, (x, y)| acc | (x ^ y)) == 0
}

/// What a failure of a read is to a screen (Kotlin `reasonOf`): closed beats everything.
pub fn reason_of(e: &CloudError, closed: bool) -> (OpenWhy, Option<CloudWhy>) {
    match e {
        _ if closed => (OpenWhy::Closed, None),
        CloudError::Stopped => (OpenWhy::Closed, None),
        CloudError::Unavailable(why) => (OpenWhy::Refused, Some(*why)),
        CloudError::Format(_) => (OpenWhy::Damaged, None),
        CloudError::Missing => (OpenWhy::Missing, None),
        // A dropped connection, a 5xx after the tries, or an answer of no known kind: Try again.
        CloudError::Transient(_) | CloudError::BadAnswer(_) => (OpenWhy::Unreachable, None),
    }
}

/// Whether a marker says it is of a format newer than version 1 (Kotlin `CloudRepo.isNewer`): as strict JSON first, then by
/// looking for the field itself, so a newer marker this reader cannot parse is still seen as newer.
pub fn marker_is_newer(bytes: &[u8]) -> bool {
    marker_version(bytes).unwrap_or(0) > 1
}

fn marker_version(bytes: &[u8]) -> Option<u64> {
    if let Ok(o @ Value::Obj(_)) = json::parse_bytes(bytes) {
        match o.get("gcb") {
            Some(Value::Int(n)) if *n >= 0 => return Some((*n).min(i64::from(i32::MAX)) as u64),
            Some(Value::Int(n)) if *n >= i64::from(i32::MIN) => return Some(0),
            // A whole number past i64 (Kotlin's BigInteger): newer when positive.
            Some(Value::Num(s)) if !s.starts_with('-') && s.bytes().all(|c| c.is_ascii_digit()) => return Some(i32::MAX as u64),
            _ => {}
        }
    }
    gcb_field(&String::from_utf8_lossy(bytes))
}

/// `["']gcb["']\s*[:=]>?\s*["']?\+?(\d{1,64})`, the first match, its number clamped to `i32::MAX`.
fn gcb_field(text: &str) -> Option<u64> {
    let b = text.as_bytes();
    let quote = |c: u8| c == b'"' || c == b'\'';
    let space = |c: u8| matches!(c, b' ' | b'\t' | b'\n' | 0x0b | 0x0c | b'\r');
    let mut start = 0;
    while let Some(rel) = text.get(start..).and_then(|t| t.find("gcb")) {
        let at = start + rel;
        start = at + 1;
        if at == 0 || !quote(b[at - 1]) || !b.get(at + 3).is_some_and(|c| quote(*c)) {
            continue;
        }
        let mut i = at + 4;
        while b.get(i).is_some_and(|c| space(*c)) {
            i += 1;
        }
        if !b.get(i).is_some_and(|c| *c == b':' || *c == b'=') {
            continue;
        }
        i += 1;
        if b.get(i) == Some(&b'>') {
            i += 1;
        }
        while b.get(i).is_some_and(|c| space(*c)) {
            i += 1;
        }
        if b.get(i).is_some_and(|c| quote(*c)) {
            i += 1;
        }
        if b.get(i) == Some(&b'+') {
            i += 1;
        }
        let digits: String = b[i..].iter().take(64).take_while(|c| c.is_ascii_digit()).map(|c| *c as char).collect();
        if digits.is_empty() {
            continue;
        }
        let n = digits.trim_start_matches('0');
        return Some(if n.len() > 10 { i32::MAX as u64 } else { n.parse::<u64>().unwrap_or(0).min(i32::MAX as u64) });
    }
    None
}
