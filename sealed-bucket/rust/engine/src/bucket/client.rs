//! Kotlin `S3Client`: every call the engine makes to a bucket, over a `Door`. Every key given here is relative to the
//! destination's folder `prefix`. A call that fails for a reason that can pass (a dropped connection, 429, 503 and other 5xx)
//! is tried again up to `tries` times with back-off (the `Retry-After` header when the bucket gives one, else 1, 2, 4 ... up
//! to 64 seconds, never under 1 second), waited on the `Clock` in slices that look at the stop. One client serves every upload
//! of a run at once (docs/CLOUD_BACKUP.md 13.11): a throttle answer to any of them holds back all of them (`ThrottleGate`).
//! What a call ends in is classified here (`bucket::errors`), so a caller only ever sees a `CloudError`.
//!
//! `new` does not watch the door with `cancel`: the facade that owns a run does (`Cancel::watch`) when a stop must also end
//! a call in flight. An abort is asked once, without waiting, even after a stop (through a door that is not cancelled).

use crate::bucket::clock::BucketClock;
use crate::bucket::errors::{self, CHECKSUM_MISMATCH, S3Error, SKEW_CODES, TOO_LARGE};
use crate::bucket::listing::{self, ListPage};
use crate::bucket::retry::{ThrottleGate, backoff_ms, retry_after_ms};
use crate::cancel::Cancel;
use crate::error::{CloudError, CloudWhy};
use crate::md5;
use crate::ports::{Call, Clock, Door, Header, Log, Method, NetError, Response};
use gcb_core::hash::sha256_hex;
use std::sync::atomic::{AtomicBool, AtomicU32, Ordering};
use std::sync::{Arc, Mutex, PoisonError};

/// What a HEAD tells (Kotlin `S3Head`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct S3Head {
    pub size: u64,
    pub etag: Option<String>,
    /// The `x-amz-meta-*` headers, names in lower case.
    pub meta: Vec<(String, String)>,
    /// `x-amz-storage-class` as it came: a provider leaves it out for its standard class (and one that has no classes sends none).
    pub storage_class: Option<String>,
    /// `x-amz-archive-status` or `x-amz-restore` as it came: the object is, or was, in an archive tier that a read cannot
    /// reach at once.
    pub archive: Option<String>,
    /// `Last-Modified` as the provider gave it (whole seconds), `None` when it gave none that can be read.
    pub modified_ms: Option<i64>,
}

impl S3Head {
    /// In the standard class, or of a provider that names none: a read of it is answered now. Any class named otherwise, or
    /// an archive state, is not (Kotlin `S3Head.standard`).
    pub fn standard(&self) -> bool {
        self.storage_class.as_deref().is_none_or(|c| same_ignoring_case(kotlin_trim(c), "STANDARD")) && self.archive.is_none()
    }

    /// The keyed tag the backup keeps in `x-amz-meta-gcb-m` (Kotlin `S3Head.tag`), when the provider kept it.
    pub fn tag(&self) -> Option<&str> {
        self.meta.iter().find(|(n, _)| n == TAG_HEADER).map(|(_, v)| v.as_str())
    }
}

/// A key a listing gave, without the folder prefix (Kotlin `S3Object`). `modified_ms`: the provider's last-modified time,
/// `None` when the listing gave none that can be read.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Listed {
    pub key: String,
    pub size: u64,
    pub modified_ms: Option<i64>,
}

/// Kotlin's `equals(ignoreCase = true)`: character by character, equal in upper or in lower case (so the long s is an S).
fn same_ignoring_case(a: &str, b: &str) -> bool {
    a.chars().count() == b.chars().count() && a.chars().zip(b.chars()).all(|(x, y)| x == y || x.to_uppercase().eq(y.to_uppercase()) || x.to_lowercase().eq(y.to_lowercase()))
}

/// Kotlin's `String.trim`: what `Char.isWhitespace` says, which counts the four ASCII separators too.
pub(crate) fn kotlin_trim(s: &str) -> &str {
    s.trim_matches(|c: char| c.is_whitespace() || ('\u{1c}'..='\u{1f}').contains(&c))
}

/// What a write answered.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Written {
    pub etag: Option<String>,
    /// The bucket encrypts with a key of its own: its ETag is not an MD5.
    pub encrypted: bool,
}

/// A multipart upload not completed (Kotlin `S3Upload`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct OpenUpload {
    pub key: String,
    pub upload_id: String,
    pub initiated_ms: i64,
}

/// What a ranged request came back with (Kotlin `RangedAnswer`): the status, the `Content-Range` header, the bytes, which
/// are only ever taken from a 206, and the `ETag` as it came (whatever the status; `None`: none).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RangedAnswer {
    pub status: u16,
    pub content_range: Option<String>,
    pub bytes: Vec<u8>,
    pub etag: Option<String>,
}

pub const OCTETS: &str = "application/octet-stream";
/// The header the keyed tag of an object is kept in.
pub const TAG_HEADER: &str = "x-amz-meta-gcb-m";
/// Tries of a call unless the caller says otherwise.
pub const MAX_TRIES: u32 = 5;
/// The most of `k` or `repo.json` that is read: both are a few hundred bytes.
pub const REPO_FILE_LIMIT: usize = 4096;
/// The most of any object a whole read takes.
pub const MAX_OBJECT: usize = 64 * 1024 * 1024;
const MAX_XML: usize = 8 * 1024 * 1024;
/// A clock further than this from the bucket's `Date` is blamed for a plain 403 (S3 itself tolerates 15 minutes).
const SKEW_LIMIT_MS: i64 = 5 * 60_000;
const SLICE_MS: i64 = 200;
/// A provider can refuse two quick writes of one name; also the shortest wait between two tries.
const MIN_REPUT_MS: i64 = 1000;
/// Disputed writes remembered at once: more than the uploads that run at once.
const DISPUTES_KEPT: usize = 16;
const TAG: &str = "S3Client";

/// Why one call ended, before it is classified.
pub(super) enum Fail {
    S3(S3Error),
    Net(NetError),
    Stopped,
    /// Already a class of its own (a stop inside a check, a run-ender found while checking a length).
    Cloud(CloudError),
}

#[derive(Clone, Copy, Default)]
pub(super) struct How {
    pub(super) accept404: bool,
    /// Once, without waiting for the gate and even after a stop (an abort).
    pub(super) urgent: bool,
}

pub(super) type Verify<'a> = &'a mut dyn FnMut(&Response) -> Result<(), Fail>;

pub struct S3Client {
    pub door: Arc<dyn Door>,
    pub prefix: String,
    pub clock: Arc<dyn Clock>,
    /// The bucket's own time (Kotlin `S3Client.clock`): told the `Date` of every answer, an error's too. A client's own:
    /// `None` until this client was answered once.
    pub bucket_clock: BucketClock,
    pub log: Arc<dyn Log>,
    pub cancel: Arc<Cancel>,
    max_tries: u32,
    /// When each name was last written by a plain PUT (a few are kept: a thumbnail's PUT sits between two PUTs of one object).
    put_at: Mutex<Vec<(String, i64)>>,
    gate: ThrottleGate,
    halted: AtomicBool,
    failures: AtomicU32,
    /// The last writes whose ETag was not the MD5 of their bytes: (MD5 of what was sent, ETag that came back), oldest first.
    disputed: Mutex<Vec<(String, String)>>,
    comparable: AtomicBool,
}

fn lock<T>(m: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

/// Pages of 1,000 a whole listing may take (10 million names): past it the listing is `BadAnswer`.
pub const MAX_LIST_PAGES: usize = 10_000;
/// What `list` answers for a listing that stopped at an unfinished page: the names so far are not given.
pub const LIST_UNFINISHED: &str = "a listing that ended before its end";

/// `call` with the host told to read no more of the body than one byte past `cap`: a body that long is already more than the
/// caller takes (`TooLarge`, or a ranged answer that is not read), and a server that ignores `Range` is never read whole.
fn capped_at(mut call: Call, cap: usize) -> Call {
    call.max_body = Some((cap as u64).saturating_add(1));
    call
}

fn capped(body: &[u8], cap: usize) -> Result<Vec<u8>, Fail> {
    if body.len() > cap { Err(Fail::S3(S3Error::new(200, TOO_LARGE))) } else { Ok(body.to_vec()) }
}

pub(super) fn no_check(_: &Response) -> Result<(), Fail> {
    Ok(())
}

pub(super) fn xml_capped(r: &Response) -> Result<(), Fail> {
    capped(&r.body, MAX_XML).map(drop)
}

/// The numbers of a `Content-Range` (`bytes a-b/N`: the unit in any case, spaces after it, ASCII spaces around it, numbers
/// without leading zeros); `None` for any other spelling, an unknown total (`*`) or a total no `u64` holds.
pub fn content_range(header: &str) -> Option<(u64, u64, u64)> {
    let v = header.trim_matches(' ');
    let rest = v.get(..5).filter(|u| u.eq_ignore_ascii_case("bytes")).and_then(|_| v.get(5..))?;
    let nums = rest.trim_start_matches(' ');
    if nums.len() == rest.len() {
        return None;
    }
    let num = |s: &str| (!s.is_empty() && s.bytes().all(|c| c.is_ascii_digit()) && (s == "0" || !s.starts_with('0'))).then(|| s.parse::<u64>().ok()).flatten();
    let (range, total) = nums.split_once('/')?;
    let (a, b) = range.split_once('-')?;
    Some((num(a)?, num(b)?, num(total)?))
}

/// Kotlin `contentRangeStarts`: whether `header` says bytes 0 to `count - 1` of `total` (any total when `None`).
pub fn content_range_starts(header: Option<&str>, count: u64, total: Option<u64>) -> bool {
    match header.and_then(content_range) {
        Some((a, b, n)) => count > 0 && a == 0 && b == count - 1 && total.is_none_or(|t| t == n),
        None => false,
    }
}

impl S3Client {
    pub fn new(door: Arc<dyn Door>, prefix: &str, clock: Arc<dyn Clock>, log: Arc<dyn Log>, cancel: Arc<Cancel>) -> S3Client {
        S3Client {
            door,
            prefix: prefix.to_owned(),
            bucket_clock: BucketClock::new(clock.clone()),
            clock,
            log,
            cancel,
            max_tries: MAX_TRIES,
            put_at: Mutex::new(Vec::new()),
            gate: ThrottleGate::default(),
            halted: AtomicBool::new(false),
            failures: AtomicU32::new(0),
            disputed: Mutex::new(Vec::new()),
            comparable: AtomicBool::new(true),
        }
    }

    /// The same client with `max` tries per call (Kotlin `maxTries`: a setup or a screen tries fewer times than a run).
    pub fn with_tries(mut self, max: u32) -> S3Client {
        self.max_tries = max.max(1);
        self
    }

    /// Ends every call of this client as a stop does (at its next wait), until called again with false: the run decided
    /// to end while uploads were in flight. Unlike `cancel` the client works again after.
    pub fn halt(&self, on: bool) {
        self.halted.store(on, Ordering::SeqCst);
    }

    /// Closes the call that is open and refuses every later one: the client is done with (the setup was left).
    pub fn cancel(&self) {
        self.door.cancel();
    }

    /// Calls in a row that failed for a reason that can clear up after every try; any answer that is not one resets it.
    /// "In a row" is across the uploads of a run.
    pub fn failed_in_a_row(&self) -> u32 {
        self.failures.load(Ordering::SeqCst)
    }

    /// False once the provider's ETag was shown not to be an MD5 of what it stored: then ETags are not compared again.
    pub fn etags_comparable(&self) -> bool {
        self.comparable.load(Ordering::SeqCst)
    }

    fn stopped(&self) -> bool {
        self.halted.load(Ordering::SeqCst) || self.cancel.is_cancelled()
    }

    pub(super) fn key(&self, name: &str) -> String {
        format!("{}{name}", self.prefix)
    }

    /// A call whose answer the host reads no more of than an XML answer's cap ([`MAX_XML`] and one byte): a listing, a HEAD, a PUT or
    /// a DELETE never has the host hold a body without end. A read of an object sets its own cap ([`capped_at`]).
    pub(super) fn call(&self, method: Method, name: Option<&str>, query: &[(&str, &str)], headers: &[(&str, &str)], body: Option<Vec<u8>>) -> Call {
        let mut c = capped_at(Call::new(method, name.map(|n| self.key(n)).as_deref()), MAX_XML);
        c.query = query.iter().map(|(k, v)| ((*k).to_owned(), (*v).to_owned())).collect();
        c.headers = headers.iter().map(|(k, v)| Header::new(k, v)).collect();
        if let Some(b) = body {
            c.payload_sha256 = sha256_hex(&b);
            c.body = Some(b);
        }
        c
    }

    fn pause(&self, ms: i64) -> Result<(), Fail> {
        let mut left = ms;
        while left > 0 {
            if self.stopped() {
                return Err(Fail::Stopped);
            }
            let slice = left.min(SLICE_MS);
            if !self.clock.sleep_ms(slice as u64, self.cancel.clone()) {
                return Err(Fail::Stopped);
            }
            left -= slice;
        }
        Ok(())
    }

    /// Sends `call` until a 2xx answer that `verify` accepts (an error from it is treated like an error answer, inside the
    /// same loop, so one bad answer is asked for again), or until it fails for good.
    pub(super) fn exec(&self, call: Call, how: How, verify: Verify<'_>) -> Result<Response, Fail> {
        let tries = if how.urgent { 1 } else { self.max_tries };
        let method = call.method.as_str();
        let plain_put = call.method == Method::Put && call.query.is_empty();
        let name = call.key.clone().unwrap_or_default();
        let mut attempt = 0;
        let mut clock_fixed = false;
        loop {
            if !how.urgent {
                if self.stopped() {
                    return Err(Fail::Stopped);
                }
                self.pause(self.gate.left_ms(self.clock.now_ms()))?;
            }
            attempt += 1;
            if plain_put && !how.urgent {
                let last = lock(&self.put_at).iter().find(|(k, _)| *k == name).map(|(_, at)| *at);
                if let Some(at) = last {
                    self.pause(at + MIN_REPUT_MS - self.clock.now_ms())?;
                }
            }
            let (wait, failure) = match self.door.send(call.clone()) {
                Ok(r) => {
                    if let Some(date) = r.header("Date").and_then(|d| self.bucket_clock.date_of(d)) {
                        self.bucket_clock.saw(date);
                    }
                    if plain_put {
                        let at = self.clock.now_ms();
                        let mut puts = lock(&self.put_at);
                        puts.retain(|(k, t)| at - t <= MIN_REPUT_MS && *k != name);
                        puts.push((name.clone(), at));
                    }
                    let ok = (200..300).contains(&r.status);
                    let unfit = if ok {
                        match verify(&r) {
                            Ok(()) => None,
                            Err(Fail::S3(e)) => Some(e),
                            Err(other) => return Err(other),
                        }
                    } else {
                        None
                    };
                    if (ok || (how.accept404 && r.status == 404)) && unfit.is_none() {
                        self.failures.store(0, Ordering::SeqCst);
                        return Ok(r);
                    }
                    let error = unfit.unwrap_or_else(|| S3Error::of(&r, self.clock.now_ms()));
                    // The phone's clock is off: the bucket's own time is used for the signature from now on, and the call is made
                    // once more. The code says so when the provider does; a plain 403 is compared with the time it was signed with.
                    if let Some(server) = error.server_ms
                        && !clock_fixed
                        && error.status == 403
                        && (error.code.as_deref().is_some_and(|c| SKEW_CODES.contains(&c)) || (server - self.door.now_ms()).abs() > SKEW_LIMIT_MS)
                    {
                        clock_fixed = true;
                        self.door.adjust_clock(server);
                        attempt -= 1;
                        continue;
                    }
                    // A bucket that answers (even with a refusal) is reachable; only a call that kept failing counts against it.
                    let retryable = error.retryable();
                    let counts = retryable && error.code.as_deref() != Some(CHECKSUM_MISMATCH);
                    if !counts {
                        self.failures.store(0, Ordering::SeqCst);
                    }
                    let throttled = retryable && (error.status == 429 || error.status == 503);
                    let asked = if retryable { MIN_REPUT_MS.max(retry_after_ms(&r).map_or(backoff_ms(attempt) as i64, |ms| ms as i64)) } else { 0 };
                    if !retryable || attempt >= tries {
                        if counts {
                            self.failures.fetch_add(1, Ordering::SeqCst);
                        }
                        // This call gives up, but the bucket's last "slow down" still holds back the others.
                        if throttled {
                            self.gate.hold(self.clock.now_ms(), asked);
                        }
                        self.log.w(TAG.to_owned(), format!("exec: {method} failed for good, status={}, tries={attempt}", error.status));
                        return Err(Fail::S3(error));
                    }
                    let wait = if throttled { asked.max(self.gate.hold(self.clock.now_ms(), asked)) } else { asked };
                    (wait, format!("status={}", error.status))
                }
                Err(NetError::Stopped) => return Err(Fail::Stopped),
                Err(e) => {
                    if !e.retryable() || attempt >= tries {
                        if e.retryable() {
                            self.failures.fetch_add(1, Ordering::SeqCst);
                        }
                        self.log.w(TAG.to_owned(), format!("exec: {method} failed for good, error={}, tries={attempt}", errors::kind_of(&e)));
                        return Err(Fail::Net(e));
                    }
                    (MIN_REPUT_MS.max(backoff_ms(attempt) as i64), format!("error={}", errors::kind_of(&e)))
                }
            };
            self.log.w(TAG.to_owned(), format!("exec: {method} will be tried again, {failure}, retry {attempt} of {tries}, waiting {} s", wait / 1000));
            self.pause(wait)?;
        }
    }

    /// A failure as the caller sees it.
    pub(super) fn class(f: Fail, keyed: bool) -> CloudError {
        match f {
            Fail::S3(e) => errors::of_s3(&e, keyed),
            Fail::Net(e) => errors::of_net(&e),
            Fail::Stopped => CloudError::Stopped,
            Fail::Cloud(e) => e,
        }
    }

    // ----------------------------------------------------------------------------------------------------- bucket level

    /// Whether the bucket exists and the key may use it (a bucket-level HEAD).
    pub fn check_bucket(&self) -> Result<(), CloudError> {
        self.exec(self.call(Method::Head, None, &[], &[], None), How::default(), &mut no_check).map(drop).map_err(|f| Self::class(f, false))
    }

    /// One page of ListObjectsV2 under `prefix` (relative to the folder, such as `o/`), keys without the folder prefix.
    pub fn list_page(&self, prefix: &str, max_keys: u32, token: Option<&str>) -> Result<ListPage, CloudError> {
        let full = self.key(prefix);
        let max = max_keys.to_string();
        let mut query = vec![("list-type", "2"), ("max-keys", max.as_str()), ("prefix", full.as_str())];
        if let Some(t) = token {
            query.push(("continuation-token", t));
        }
        let r = self.exec(self.call(Method::Get, None, &query, &[], None), How::default(), &mut xml_capped).map_err(|f| Self::class(f, false))?;
        let mut page = listing::parse_list(&r.body)?;
        for k in &mut page.keys {
            if let Some(rest) = k.key.strip_prefix(&self.prefix) {
                k.key = rest.to_owned();
            }
        }
        Ok(page)
    }

    /// Every key under `prefix` (after the folder prefix), following continuation to the end, ascending. A listing that
    /// comes round to a token it gave before, or runs past `MAX_LIST_PAGES`, is `BadAnswer`: never a loop. So is one that
    /// stops at an unfinished page (`ListPage::unfinished`: the bucket said more follow and gave no token): every caller
    /// decides something from having seen all of it (a file lost, a list damaged, an id deleted, the next segment's
    /// number), and a short list must never read as the whole one.
    pub fn list(&self, prefix: &str) -> Result<Vec<Listed>, CloudError> {
        let mut out = Vec::new();
        let mut token: Option<String> = None;
        let mut seen = std::collections::HashSet::new();
        loop {
            let page = self.list_page(prefix, 1000, token.as_deref())?;
            if page.unfinished {
                return Err(CloudError::BadAnswer(LIST_UNFINISHED));
            }
            out.extend(page.keys);
            match page.next {
                Some(t) if seen.len() >= MAX_LIST_PAGES || !seen.insert(t.clone()) => return Err(CloudError::BadAnswer("a listing that goes round")),
                Some(t) => token = Some(t),
                None => return Ok(out),
            }
        }
    }

    /// The multipart uploads begun and not finished under `prefix`.
    pub fn list_uploads(&self, prefix: &str) -> Result<Vec<OpenUpload>, CloudError> {
        let full = self.key(prefix);
        let mut out = Vec::new();
        let mut seen = std::collections::HashSet::new();
        let (mut key_marker, mut id_marker): (Option<String>, Option<String>) = (None, None);
        loop {
            let mut query = vec![("uploads", ""), ("prefix", full.as_str())];
            if let Some(k) = &key_marker {
                query.push(("key-marker", k));
            }
            if let Some(i) = &id_marker {
                query.push(("upload-id-marker", i));
            }
            let r = self.exec(self.call(Method::Get, None, &query, &[], None), How::default(), &mut xml_capped).map_err(|f| Self::class(f, false))?;
            let page = listing::parse_uploads(&r.body)?;
            out.extend(page.uploads.into_iter().map(|mut u| {
                if let Some(rest) = u.key.strip_prefix(&self.prefix) {
                    u.key = rest.to_owned();
                }
                u
            }));
            if page.next_key.is_none() {
                return Ok(out);
            }
            if seen.len() >= MAX_LIST_PAGES || !seen.insert((page.next_key.clone(), page.next_id.clone())) {
                return Err(CloudError::BadAnswer("a listing that goes round"));
            }
            (key_marker, id_marker) = (page.next_key, page.next_id);
        }
    }

    // ---------------------------------------------------------------------------------------------------------- objects

    /// The length and metadata of `key`; `None` when it is not there. A 404 here means the object, never the bucket.
    pub fn head(&self, key: &str) -> Result<Option<S3Head>, CloudError> {
        let r = self.exec(self.call(Method::Head, Some(key), &[], &[], None), How { accept404: true, ..How::default() }, &mut no_check).map_err(|f| Self::class(f, true))?;
        if r.status == 404 {
            return Ok(None);
        }
        let size = r.header("Content-Length").and_then(|v| v.trim().parse().ok()).ok_or(CloudError::BadAnswer("a HEAD without a length"))?;
        let meta = r.headers.iter().filter(|h| h.name.to_ascii_lowercase().starts_with("x-amz-meta-")).map(|h| (h.name.to_ascii_lowercase(), h.value.clone())).collect();
        let archive = r.header("x-amz-archive-status").or_else(|| r.header("x-amz-restore")).map(str::to_owned);
        let modified_ms = r.header("Last-Modified").and_then(|d| self.bucket_clock.date_of(d));
        Ok(Some(S3Head { size, etag: r.header("ETag").map(str::to_owned), meta, storage_class: r.header("x-amz-storage-class").map(str::to_owned), archive, modified_ms }))
    }

    /// The whole object, at most `limit` bytes (`CloudError::TooLarge` past it); `CloudError::Missing` on 404.
    pub fn get_capped(&self, key: &str, limit: usize) -> Result<Vec<u8>, CloudError> {
        let r = self
            .exec(capped_at(self.call(Method::Get, Some(key), &[], &[], None), limit), How { accept404: true, ..How::default() }, &mut |r: &Response| capped(&r.body, limit).map(drop))
            .map_err(|f| Self::class(f, true))?;
        if r.status == 404 {
            // A GET names the bucket in its error text: a missing bucket is not a missing object.
            return Err(if errors::error_code(&r.error_body).as_deref() == Some("NoSuchBucket") { CloudError::Unavailable(CloudWhy::NoBucket) } else { CloudError::Missing });
        }
        Ok(r.body)
    }

    /// The whole object (at most 64 MiB); `CloudError::Missing` on 404.
    pub fn get(&self, key: &str) -> Result<Vec<u8>, CloudError> {
        self.get_capped(key, MAX_OBJECT)
    }

    /// `k`, the key object (about a hundred bytes); `None` when it is not there. One over 4 KiB is not a key object of ours,
    /// refused in its own words (`CloudWhy::BadRepository`) at once, never taken for a bucket that could not be reached.
    pub fn key_object(&self) -> Result<Option<Vec<u8>>, CloudError> {
        match self.get_capped("k", REPO_FILE_LIMIT) {
            Ok(b) => Ok(Some(b)),
            Err(CloudError::Missing) => Ok(None),
            Err(CloudError::TooLarge) => Err(CloudError::Unavailable(CloudWhy::BadRepository)),
            Err(e) => Err(e),
        }
    }

    /// `repo.json`, the marker; `None` when it is not there. One over 4 KiB is a damaged marker (no bytes, which parse to
    /// nothing), never a failure of the bucket.
    pub fn marker(&self) -> Result<Option<Vec<u8>>, CloudError> {
        match self.get_capped("repo.json", REPO_FILE_LIMIT) {
            Ok(b) => Ok(Some(b)),
            Err(CloudError::Missing) => Ok(None),
            Err(CloudError::TooLarge) => Ok(Some(Vec::new())),
            Err(e) => Err(e),
        }
    }

    /// One ranged read, `[from, to_inclusive]` (Kotlin `getRanged`): the status, the `Content-Range`, the bytes and the `ETag`; no byte is
    /// read from an answer that is not a 206 (a server that ignores `Range` sends the whole object); a 404 is `Missing`, a
    /// 416 `Refused { status: 416 }`, a 206 longer than asked `TooLarge`.
    pub fn get_ranged(&self, key: &str, from: u64, to_inclusive: u64) -> Result<RangedAnswer, CloudError> {
        let want = usize::try_from(to_inclusive.saturating_sub(from) + 1).map_err(|_| CloudError::TooLarge)?;
        let range = format!("bytes={from}-{to_inclusive}");
        let r = self
            .exec(capped_at(self.call(Method::Get, Some(key), &[], &[("Range", &range)], None), want), How::default(), &mut |r: &Response| if r.status == 206 { capped(&r.body, want).map(drop) } else { Ok(()) })
            .map_err(|f| Self::class(f, true))?;
        let bytes = if r.status == 206 { r.body.clone() } else { Vec::new() };
        Ok(RangedAnswer { status: r.status, content_range: r.header("Content-Range").map(str::to_owned), bytes, etag: r.header("ETag").map(str::to_owned) })
    }

    /// `get_ranged` for a caller that must tell an object that went from a read that failed (Kotlin `LibraryIndex.fetchHead`):
    /// `Ok(None)` **only** for the bucket's own word that the key is not there (a 404 whose code is `NoSuchKey`). Any other
    /// 404 (a proxy's, a gateway's, one with no code) is `Refused { status: 404 }`: it says nothing of the object.
    pub fn get_ranged_if_there(&self, key: &str, from: u64, to_inclusive: u64) -> Result<Option<RangedAnswer>, CloudError> {
        let want = usize::try_from(to_inclusive.saturating_sub(from) + 1).map_err(|_| CloudError::TooLarge)?;
        let range = format!("bytes={from}-{to_inclusive}");
        let r = self
            .exec(capped_at(self.call(Method::Get, Some(key), &[], &[("Range", &range)], None), want), How { accept404: true, ..How::default() }, &mut |r: &Response| {
                if r.status == 206 { capped(&r.body, want).map(drop) } else { Ok(()) }
            })
            .map_err(|f| Self::class(f, true))?;
        if r.status == 404 {
            let code = errors::error_code(&r.error_body);
            return match code.as_deref() {
                Some("NoSuchKey") => Ok(None),
                Some("NoSuchBucket") => Err(CloudError::Unavailable(CloudWhy::NoBucket)),
                _ => Err(CloudError::Refused { status: 404, code }),
            };
        }
        let bytes = if r.status == 206 { r.body.clone() } else { Vec::new() };
        Ok(Some(RangedAnswer { status: r.status, content_range: r.header("Content-Range").map(str::to_owned), bytes, etag: r.header("ETag").map(str::to_owned) }))
    }

    /// `len` bytes from `from`: only from a 206 whose `Content-Range` says exactly that range (of any total) and that holds
    /// exactly that many bytes. A 200 of the whole object is `BadAnswer`, never cut to the range: nothing big is read.
    pub fn get_range(&self, key: &str, from: u64, len: u64) -> Result<Vec<u8>, CloudError> {
        if len == 0 {
            return Ok(Vec::new());
        }
        let to = from + len - 1;
        let a = self.get_ranged(key, from, to)?;
        let said = a.content_range.as_deref().and_then(content_range);
        if a.status != 206 || !said.is_some_and(|(x, y, _)| x == from && y == to) {
            return Err(CloudError::BadAnswer("not the range that was asked"));
        }
        if a.bytes.len() as u64 != len {
            return Err(CloudError::BadAnswer("another byte count"));
        }
        Ok(a.bytes)
    }

    /// The first `count` bytes of `key` (Kotlin `firstBytes`), or `None` when it is not there, is shorter, or the answer is
    /// not a 206 whose `Content-Range` says bytes 0 to `count - 1` (of `total` when known). A 200 is not read.
    pub fn first_bytes(&self, key: &str, count: u64, total: Option<u64>) -> Result<Option<Vec<u8>>, CloudError> {
        if count == 0 {
            return Ok(None);
        }
        let cap = usize::try_from(count).map_err(|_| CloudError::TooLarge)?;
        let range = format!("bytes=0-{}", count - 1);
        let r = self
            .exec(capped_at(self.call(Method::Get, Some(key), &[], &[("Range", &range)], None), cap), How { accept404: true, ..How::default() }, &mut |r: &Response| {
                if r.status == 206 { capped(&r.body, cap).map(drop) } else { Ok(()) }
            })
            .map_err(|f| Self::class(f, true))?;
        if r.status == 404 {
            if errors::error_code(&r.error_body).as_deref() == Some("NoSuchBucket") {
                return Err(CloudError::Unavailable(CloudWhy::NoBucket));
            }
            return Ok(None);
        }
        if r.status != 206 || !content_range_starts(r.header("Content-Range"), count, total) || r.body.len() != cap {
            return Ok(None);
        }
        Ok(Some(r.body))
    }

    /// Writes `bytes` as `key` with `meta` (full `x-amz-meta-*` names). The ETag that comes back is checked (`check_etag`).
    pub fn put(&self, key: &str, bytes: Vec<u8>, meta: &[(String, String)]) -> Result<Written, CloudError> {
        let len = bytes.len() as u64;
        let mut headers: Vec<(&str, &str)> = meta.iter().map(|(k, v)| (k.as_str(), v.as_str())).collect();
        headers.push(("Content-Type", OCTETS));
        let md5 = gcb_core::to_hex(&md5::md5(&bytes));
        let stored = || self.head(key).map(|h| h.map(|h| h.size));
        let call = self.call(Method::Put, Some(key), &[], &headers, Some(bytes));
        match self.exec(call, How::default(), &mut |r: &Response| self.check_etag(r, &md5, len, &stored)) {
            Ok(r) => Ok(written(&r)),
            Err(f) => Err(self.every_try_failed_its_etag(f, len, &stored)),
        }
    }

    // ---------------------------------------------------------------------------------------------------------- the ETag

    /// No provider is known to check `x-amz-content-sha256`, so what came back is looked at too: an ETag that
    /// is a plain MD5 (32 hex characters) must be the MD5 of what was sent. Not compared when it cannot be one (a bucket that
    /// encrypts with a key of its own, any other form). The first ETag of 32 hex that is not the MD5 is an error, asked for
    /// again; only when the same bytes come back with the same ETag again and `stored` (asked on that second answer, never on
    /// the first) says the provider holds as many bytes as were sent is the provider's ETag of another form: then ETags are
    /// not compared again for the rest of the client's life (Kotlin `checkEtag`).
    fn check_etag(&self, r: &Response, md5: &str, len: u64, stored: &dyn Fn() -> Result<Option<u64>, CloudError>) -> Result<(), Fail> {
        if !self.etags_comparable() || encrypted(r) {
            return Ok(());
        }
        let Some(etag) = r.header("ETag").map(|t| t.trim_matches(|c| c == '"' || c == ' ')) else { return Ok(()) };
        if etag.len() != 32 || !etag.bytes().all(|c| c.is_ascii_hexdigit()) || etag.eq_ignore_ascii_case(md5) {
            return Ok(());
        }
        let seen = etag.to_ascii_lowercase();
        let again = {
            let mut d = lock(&self.disputed);
            let again = match d.iter_mut().find(|(m, _)| m == md5) {
                Some(slot) => std::mem::replace(&mut slot.1, seen) == slot.1,
                None => {
                    d.push((md5.to_owned(), seen));
                    if d.len() > DISPUTES_KEPT {
                        d.remove(0);
                    }
                    false
                }
            };
            again
        };
        if again && length_of(stored)? == Some(len) {
            self.comparable.store(false, Ordering::SeqCst);
            lock(&self.disputed).clear();
            self.log.w(TAG.to_owned(), "checkEtag: the same bytes came back twice with the same ETag, which is not their MD5, and the length is right, so ETags are not compared in this run".to_owned());
            return Ok(());
        }
        Err(Fail::S3(S3Error::new(500, CHECKSUM_MISMATCH)))
    }

    /// A write whose every try came back with an ETag that was not the MD5 of what was sent is looked at once more: when the
    /// object the provider holds is the right size, the ETags were never the same twice, so this provider's ETag cannot tell
    /// a damaged copy from a good one, and the run ends (`CloudWhy::UnverifiableEtag`). A wrong size stays this file's.
    fn every_try_failed_its_etag(&self, f: Fail, len: u64, stored: &dyn Fn() -> Result<Option<u64>, CloudError>) -> CloudError {
        match f {
            Fail::S3(e) if e.code.as_deref() == Some(CHECKSUM_MISMATCH) => match length_of(stored) {
                Ok(Some(n)) if n == len => CloudError::Unavailable(CloudWhy::UnverifiableEtag),
                Ok(_) => CloudError::BadAnswer(CHECKSUM_MISMATCH),
                Err(f) => Self::class(f, true),
            },
            f => Self::class(f, true),
        }
    }

    // ---------------------------------------------------------------------------------------------------------- multipart

    pub fn create_upload(&self, key: &str, meta: &[(String, String)]) -> Result<String, CloudError> {
        let mut headers: Vec<(&str, &str)> = meta.iter().map(|(k, v)| (k.as_str(), v.as_str())).collect();
        headers.push(("Content-Type", OCTETS));
        let r = self.exec(self.call(Method::Post, Some(key), &[("uploads", "")], &headers, None), How::default(), &mut xml_capped).map_err(|f| Self::class(f, true))?;
        listing::parse_upload_id(&r.body)
    }

    /// Uploads one part; its ETag as answered comes back (it goes into the completion as it came).
    pub fn put_part(&self, key: &str, upload_id: &str, number: u32, bytes: Vec<u8>) -> Result<Written, CloudError> {
        let len = bytes.len() as u64;
        let md5 = gcb_core::to_hex(&md5::md5(&bytes));
        let n = number.to_string();
        let stored = || self.part_length(key, upload_id, number);
        let call = self.call(Method::Put, Some(key), &[("partNumber", &n), ("uploadId", upload_id)], &[("Content-Type", OCTETS)], Some(bytes));
        match self.exec(call, How::default(), &mut |r: &Response| self.check_etag(r, &md5, len, &stored)) {
            Ok(r) if r.header("ETag").is_some() => Ok(written(&r)),
            Ok(_) => Err(CloudError::BadAnswer("no ETag")),
            Err(f) => Err(self.every_try_failed_its_etag(f, len, &stored)),
        }
    }

    /// The size of part `number` as the provider holds it, or `None` when the listing does not name that part.
    fn part_length(&self, key: &str, upload_id: &str, number: u32) -> Result<Option<u64>, CloudError> {
        let marker = (number - 1).to_string();
        let query = [("uploadId", upload_id), ("part-number-marker", marker.as_str()), ("max-parts", "1")];
        let r = self.exec(self.call(Method::Get, Some(key), &query, &[], None), How::default(), &mut xml_capped).map_err(|f| Self::class(f, true))?;
        let page = listing::parse_parts(&r.body)?;
        Ok(page.parts.first().filter(|(n, _, _)| *n == number).map(|(_, _, size)| *size))
    }

    /// The parts as (number, ETag as answered), in order. S3 may answer 200 and put an `<Error>` in the body: that is an error
    /// answer too, asked for again like any other.
    pub fn complete_upload(&self, key: &str, upload_id: &str, parts: &[(u32, String)]) -> Result<(), CloudError> {
        let mut xml = String::from("<CompleteMultipartUpload>");
        for (n, etag) in parts {
            xml.push_str(&format!("<Part><PartNumber>{n}</PartNumber><ETag>{}</ETag></Part>", etag.replace('"', "&quot;")));
        }
        xml.push_str("</CompleteMultipartUpload>");
        let call = self.call(Method::Post, Some(key), &[("uploadId", upload_id)], &[("Content-Type", "application/xml")], Some(xml.into_bytes()));
        let mut verify = |r: &Response| {
            capped(&r.body, MAX_XML)?;
            let answer = String::from_utf8_lossy(&r.body);
            if answer.contains("<Error>") {
                let code = errors::tag(&answer, "Code").unwrap_or("CompleteFailed");
                return Err(Fail::S3(S3Error { status: 500, code: Some(code.to_owned()), detail: errors::tag(&answer, "Message").unwrap_or("").to_owned(), server_ms: None }));
            }
            Ok(())
        };
        self.exec(call, How::default(), &mut verify).map(drop).map_err(|f| Self::class(f, true))
    }

    /// Aborts an upload, once and without waiting (after a stop too: what cannot be aborted now the next run aborts). One
    /// that is gone already (404) is fine. Never sent without an id: a `DELETE` of `key?uploadId=` is, to a server that
    /// passes an empty id over, the object's own delete.
    pub fn abort_upload(&self, key: &str, upload_id: &str) -> Result<(), CloudError> {
        if upload_id.is_empty() {
            return Err(listing::NO_UPLOAD_ID);
        }
        let call = self.call(Method::Delete, Some(key), &[("uploadId", upload_id)], &[], None);
        self.exec(call, How { accept404: true, urgent: true }, &mut no_check).map(drop).map_err(|f| Self::class(f, true))
    }

    /// Every part of an upload as (number, ETag as listed, size), following the part-number marker.
    pub fn list_parts(&self, key: &str, upload_id: &str) -> Result<Vec<(u32, String, u64)>, CloudError> {
        let mut out = Vec::new();
        let mut marker = 0u32;
        loop {
            let m = marker.to_string();
            let query = [("uploadId", upload_id), ("part-number-marker", m.as_str())];
            let r = self.exec(self.call(Method::Get, Some(key), &query, &[], None), How::default(), &mut xml_capped).map_err(|f| Self::class(f, true))?;
            let page = listing::parse_parts(&r.body)?;
            out.extend(page.parts);
            match page.next_marker {
                Some(next) if next > marker => marker = next,
                _ => return Ok(out),
            }
        }
    }
}

/// The stored length a check asks for: a stop or a run-ender is passed on, any other failure is a length not known.
fn length_of(stored: &dyn Fn() -> Result<Option<u64>, CloudError>) -> Result<Option<u64>, Fail> {
    match stored() {
        Ok(n) => Ok(n),
        Err(e @ (CloudError::Stopped | CloudError::Unavailable(_))) => Err(Fail::Cloud(e)),
        Err(_) => Ok(None),
    }
}

/// A bucket that encrypts with a key of its own (SSE-KMS, SSE-C, dual-layer): its ETag is not the MD5 of the bytes. SSE-S3
/// (`AES256`) keeps it one.
fn encrypted(r: &Response) -> bool {
    r.header("x-amz-server-side-encryption").is_some_and(|v| !v.eq_ignore_ascii_case("AES256"))
        || r.has_header_starting_with("x-amz-server-side-encryption-customer")
        || r.header("x-amz-server-side-encryption-aws-kms-key-id").is_some()
}

fn written(r: &Response) -> Written {
    Written { etag: r.header("ETag").map(str::to_owned), encrypted: encrypted(r) }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn equivalent_spellings_of_a_content_range_are_read_and_nothing_else() {
        for ok in ["bytes 0-9/100", "BYTES 0-9/100", "bytes   0-9/100", "  bytes 0-9/100  "] {
            assert_eq!(content_range(ok), Some((0, 9, 100)), "{ok}");
        }
        for bad in ["bytes 0-9/*", "bytes */100", "bytes 00-9/100", "bytes 0-09/100", "bytes0-9/100", "\tbytes 0-9/100", "items 0-9/100", "bytes 0-9/99999999999999999999999", "bytes 0-9", ""] {
            assert_eq!(content_range(bad), None, "{bad}");
        }
        assert!(content_range_starts(Some("bytes 0-9/100"), 10, Some(100)));
        assert!(content_range_starts(Some("bytes 0-9/100"), 10, None));
        assert!(!content_range_starts(Some("bytes 0-9/101"), 10, Some(100)));
        assert!(!content_range_starts(Some("bytes 1-10/100"), 10, None));
        assert!(!content_range_starts(None, 10, None));
    }
}
