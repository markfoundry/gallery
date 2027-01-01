//! An S3 bucket in memory with the semantics of the Kotlin `FakeS3Server` (cloudcore-jdk testFixtures), as a `Door`:
//! PUT, GET with `Range` (206 and `Content-Range`, 416), HEAD, ListObjectsV2 with continuation in ascending UTF-8 byte
//! order, DELETE by name, multipart (create, part, list parts, complete, abort, list uploads), `x-amz-meta-*`, an optional
//! versioned mode where a delete hides instead of removing, injected faults, request counting and a consent switch.
//! For the purge (Kotlin `FakeS3Server.Versioning`): every version has an id and the time the bucket took it,
//! ListObjectVersions in pages (one version `null` per name when no versions are kept, 501 when the quirk says the provider
//! has no such listing), DELETE of one version, and CopyObject from a version of a name inside this bucket.
//! It does not verify signatures (that is the gateway's test, over a `Transport`): a call arrives as the engine built it.

use crate::cancel::Cancel;
use crate::md5;
use crate::ports::{Call, Door, Header, Method, NetError, Response};
use gcb_core::hash::sha256_hex;
use std::collections::BTreeMap;
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use std::time::Duration;

/// A part but the last is at least 5 MB (Backblaze and S3).
pub const MIN_PART: usize = 5_000_000;

/// A request as the bucket saw it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Seen {
    pub method: Method,
    /// The object key, or "" for a bucket-level call.
    pub key: String,
    pub query: Vec<(String, String)>,
    pub headers: Vec<Header>,
    pub body_len: usize,
}

impl Seen {
    pub fn param(&self, name: &str) -> Option<&str> {
        self.query.iter().find(|(k, _)| k == name).map(|(_, v)| v.as_str())
    }

    pub fn has(&self, name: &str) -> bool {
        self.query.iter().any(|(k, _)| k == name)
    }

    pub fn header(&self, name: &str) -> Option<&str> {
        self.headers.iter().find(|h| h.name.eq_ignore_ascii_case(name)).map(|h| h.value.as_str())
    }
}

/// What an injected rule does instead of answering.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Fault {
    /// Answer `code` with an S3 error body carrying `error_code` (none when `None`) and `headers`. A 3xx is a door's
    /// `Err(HttpStatus)`, as a real door never follows a redirect.
    Status { code: u16, error_code: Option<String>, headers: Vec<(String, String)> },
    /// The connection breaks without an answer: `Err(Unreachable)`.
    Drop,
    /// Waits `ms`, then answers normally; a cancel ends the wait with `Err(Stopped)`.
    Slow { ms: u64 },
}

impl Fault {
    pub fn status(code: u16, error_code: &str) -> Fault {
        Fault::Status { code, error_code: Some(error_code.to_owned()), headers: Vec::new() }
    }
}

type Matcher = Box<dyn Fn(&Seen) -> bool + Send + Sync>;
type Hook = Arc<dyn Fn(&Seen) + Send + Sync>;

struct Rule {
    matches: Matcher,
    times: usize,
    fault: Fault,
}

/// How this bucket departs from a plain one; set through `MemBucket::quirks`.
#[derive(Debug, Clone, Default)]
pub struct Quirks {
    /// A `Range` header is ignored: the whole object comes back with 200.
    pub ignores_range: bool,
    /// Every listing page holds this many entries, whatever `max-keys` says.
    pub list_page_size: Option<usize>,
    /// Every page answers as the first one with the same continuation (a listing that never ends).
    pub list_goes_round: bool,
    /// The next this many plain PUTs and parts answer an ETag that is not the MD5 (the bytes are stored right).
    pub wrong_etags: usize,
    /// The next this many plain PUTs and parts store one byte more than was sent and answer its ETag.
    pub stores_wrong: usize,
    /// The next this many plain PUTs and parts store the bytes with one bit flipped and answer the ETag of that.
    pub flips_bit: usize,
    /// Headers every write answers (a bucket that encrypts with a key of its own).
    pub encryption_headers: Vec<(String, String)>,
    /// A signing time further than this from the bucket's is refused with 403 (`skew_code`) and the right `Date`.
    pub max_skew_ms: Option<i64>,
    pub skew_code: Option<String>,
    /// Every call is refused as a key that may not use this bucket (403 `InvalidAccessKeyId`).
    pub refuses_key: bool,
    /// The bucket does not exist (404 `NoSuchBucket`).
    pub no_bucket: bool,
    /// A ranged answer starts this many bytes late and says so in its `Content-Range` (another range than asked for).
    pub range_shift: usize,
    /// The total in a `Content-Range` is this many bytes more than the object's length (an answer about another object).
    pub content_range_total_shift: usize,
    /// Every write answers an ETag of 32 hex characters that is another one each time and the MD5 of nothing.
    pub random_etags: bool,
    pub(crate) randoms: u64,
    pub(crate) flips: usize,
    /// A listing of empty pages that never ends, each with a new token.
    pub list_empty_forever: bool,
    /// Characters added to every continuation token (a token of kilobytes, sent back in the next request's address).
    pub list_token_padding: usize,
    /// The size a listing gives for a key in place of the stored one (a bucket whose listing and objects disagree).
    pub listed_sizes: BTreeMap<String, u64>,
    /// The total a ranged answer of a key says in its `Content-Range` in place of the object's length (a number no `u64`
    /// holds, say).
    pub content_range_totals: BTreeMap<String, String>,
    /// A listing of an upload's parts ignores `part-number-marker` and starts at the first part.
    pub list_parts_from_start: bool,
    /// A completed multipart upload is tagged as S3 tags one (the MD5 of the parts' MD5s and their count), and a read answers
    /// that tag (Kotlin `FakeS3Server.multipartEtagsOfParts`). Off: the tag a read answers is the MD5 of the whole.
    pub multipart_etags_of_parts: bool,
    /// ListObjectVersions is not implemented (R2): 501 `NotImplemented`.
    pub versions_not_implemented: bool,
    /// Every page of ListObjectVersions holds this many versions.
    pub versions_page_size: Option<usize>,
    /// A page of ListObjectVersions that says more follow names no place to go on from.
    pub versions_drop_marker: bool,
    /// A key that may not erase a version (B2 without `deleteFiles`): a DELETE with a `versionId` answers 403.
    pub cannot_erase_versions: bool,
    /// A key that may not delete at all: a DELETE by name answers 403.
    pub cannot_delete_by_name: bool,
    /// A listing page that says more follow gives no token for them.
    pub list_drops_token: bool,
    /// No answer carries a `Date`.
    pub no_date: bool,
    /// No read (a GET or a HEAD of an object) carries an `ETag` (Kotlin `FakeS3Server.readsWithoutEtag`).
    pub reads_without_etag: bool,
    /// A listing names no `LastModified` for any object.
    pub list_without_times: bool,
}

#[derive(Debug, Clone, PartialEq, Eq)]
struct Object {
    bytes: Vec<u8>,
    meta: Vec<(String, String)>,
    /// The tag a multipart upload was completed with when it is not the MD5 of `bytes`; `None`: the bucket's own of them.
    etag: Option<String>,
}

/// One version of a name: its id (`null` when the bucket keeps none), when the bucket took it, and what it holds (`None`: a
/// delete marker).
#[derive(Debug, Clone, PartialEq, Eq)]
struct Version {
    id: String,
    modified_ms: i64,
    object: Option<Object>,
}

#[derive(Debug, Default)]
struct Upload {
    key: String,
    initiated_ms: i64,
    meta: Vec<(String, String)>,
    parts: BTreeMap<u32, (Vec<u8>, String)>,
}

#[derive(Default)]
struct State {
    /// Every version of a key, oldest first. Unversioned keys hold one live version.
    objects: BTreeMap<String, Vec<Version>>,
    next_version: u64,
    uploads: BTreeMap<String, Upload>,
    next_upload: u64,
    seen: Vec<Seen>,
    rules: Vec<Rule>,
    quirks: Quirks,
}

struct Shared {
    host: String,
    bucket: String,
    versioned: bool,
    allowed: AtomicBool,
    /// The bucket's own time.
    now_ms: AtomicI64,
    /// How far the phone's clock is off the bucket's.
    phone_skew_ms: AtomicI64,
    answering: AtomicUsize,
    most_at_once: AtomicUsize,
    state: Mutex<State>,
    /// Called for every call as it arrives, before it is answered, with no lock held (it may use the bucket).
    hook: Mutex<Option<Hook>>,
}

/// The bucket. Clone it freely (one shared bucket); `door()` gives each client its own door, as `BucketDoors` does.
#[derive(Clone)]
pub struct MemBucket {
    shared: Arc<Shared>,
}

/// One client's way to a `MemBucket`: its own cancel and its own clock adjustment.
pub struct MemDoor {
    shared: Arc<Shared>,
    cancelled: AtomicBool,
    offset_ms: AtomicI64,
}

impl MemBucket {
    pub fn new(host: &str, bucket: &str) -> MemBucket {
        MemBucket::build(host, bucket, false)
    }

    /// A bucket with versioning on: a delete adds a marker and the older bytes stay (hidden from GET, HEAD and listing).
    pub fn versioned(host: &str, bucket: &str) -> MemBucket {
        MemBucket::build(host, bucket, true)
    }

    fn build(host: &str, bucket: &str, versioned: bool) -> MemBucket {
        MemBucket {
            shared: Arc::new(Shared {
                host: host.to_owned(),
                bucket: bucket.to_owned(),
                versioned,
                allowed: AtomicBool::new(true),
                now_ms: AtomicI64::new(1_700_000_000_000),
                phone_skew_ms: AtomicI64::new(0),
                answering: AtomicUsize::new(0),
                most_at_once: AtomicUsize::new(0),
                state: Mutex::new(State { next_upload: 1, ..State::default() }),
                hook: Mutex::new(None),
            }),
        }
    }

    pub fn door(&self) -> Arc<MemDoor> {
        Arc::new(MemDoor { shared: self.shared.clone(), cancelled: AtomicBool::new(false), offset_ms: AtomicI64::new(0) })
    }

    fn state(&self) -> MutexGuard<'_, State> {
        self.shared.state.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// The consent switch: off, every door refuses before the call reaches the bucket (and it is not counted).
    pub fn set_allowed(&self, allowed: bool) {
        self.shared.allowed.store(allowed, Ordering::SeqCst);
    }

    pub fn set_now_ms(&self, ms: i64) {
        self.shared.now_ms.store(ms, Ordering::SeqCst);
    }

    pub fn now_ms(&self) -> i64 {
        self.shared.now_ms.load(Ordering::SeqCst)
    }

    /// The phone's clock is this far off the bucket's (a door signs with it until `adjust_clock`).
    pub fn set_phone_skew_ms(&self, ms: i64) {
        self.shared.phone_skew_ms.store(ms, Ordering::SeqCst);
    }

    pub fn quirks(&self, change: impl FnOnce(&mut Quirks)) {
        change(&mut self.state().quirks);
    }

    /// Runs `hook` on every call as it arrives, before it is answered (Kotlin `onRequest`: something that must happen "in the
    /// middle" of a call). No lock is held, so it may read or change the bucket; the call counts toward `most_at_once`.
    pub fn on_request(&self, hook: impl Fn(&Seen) + Send + Sync + 'static) {
        *self.shared.hook.lock().unwrap_or_else(PoisonError::into_inner) = Some(Arc::new(hook));
    }

    pub fn clear_on_request(&self) {
        *self.shared.hook.lock().unwrap_or_else(PoisonError::into_inner) = None;
    }

    /// The next `times` calls that match get `fault` instead of an answer.
    pub fn inject(&self, times: usize, fault: Fault, matches: impl Fn(&Seen) -> bool + Send + Sync + 'static) {
        self.state().rules.push(Rule { matches: Box::new(matches), times, fault });
    }

    /// Every call that reached the bucket, in order.
    pub fn requests(&self) -> Vec<Seen> {
        self.state().seen.clone()
    }

    /// The calls of `method` whose key starts with `key_start`.
    pub fn count(&self, method: Method, key_start: &str) -> usize {
        self.state().seen.iter().filter(|s| s.method == method && s.key.starts_with(key_start)).count()
    }

    pub fn clear_requests(&self) {
        self.state().seen.clear();
    }

    /// The most calls the bucket was answering at one time.
    pub fn most_at_once(&self) -> usize {
        self.shared.most_at_once.load(Ordering::SeqCst)
    }

    /// The live bytes of `key`.
    pub fn get(&self, key: &str) -> Option<Vec<u8>> {
        live(&self.state().objects, key).map(|o| o.bytes.clone())
    }

    /// Stores `bytes` at `key` without a request (a bucket a test or another app filled).
    pub fn put(&self, key: &str, bytes: &[u8]) {
        let (versioned, now) = (self.shared.versioned, self.now_ms());
        store(&mut self.state(), versioned, now, key, Some(Object { bytes: bytes.to_vec(), meta: Vec::new(), etag: None }));
    }

    /// Stores `bytes` at `key` without a request, with `headers` every read of it answers (a storage class, a restore
    /// state) and, when given, the `ETag` it answers as it is written here (a weak one, one that is no checksum).
    pub fn put_with(&self, key: &str, bytes: &[u8], headers: &[(&str, &str)], etag: Option<&str>) {
        let (versioned, now) = (self.shared.versioned, self.now_ms());
        let meta = headers.iter().map(|(n, v)| ((*n).to_owned(), (*v).to_owned())).collect();
        store(&mut self.state(), versioned, now, key, Some(Object { bytes: bytes.to_vec(), meta, etag: etag.map(str::to_owned) }));
    }

    pub fn remove(&self, key: &str) {
        self.state().objects.remove(key);
    }

    /// Every live key in listing order.
    pub fn keys(&self) -> Vec<String> {
        let state = self.state();
        state.objects.keys().filter(|k| live(&state.objects, k).is_some()).cloned().collect()
    }

    /// How many versions `key` has, delete markers included (versioned mode).
    pub fn versions(&self, key: &str) -> usize {
        self.state().objects.get(key).map_or(0, Vec::len)
    }

    /// The multipart uploads not completed or aborted.
    pub fn open_uploads(&self) -> usize {
        self.state().uploads.len()
    }

    /// Fills the bucket with `objects` (key, bytes): the interop check loads a bucket Kotlin wrote.
    pub fn load(&self, objects: impl IntoIterator<Item = (String, Vec<u8>)>) {
        for (key, bytes) in objects {
            self.put(&key, &bytes);
        }
    }

    /// Every live object (key, bytes) in listing order, for the interop check to hand to Kotlin.
    pub fn dump(&self) -> Vec<(String, Vec<u8>)> {
        let state = self.state();
        state.objects.keys().filter_map(|k| live(&state.objects, k).map(|o| (k.clone(), o.bytes.clone()))).collect()
    }
}

/// The newest version of `key` when it is not a delete marker, and when the bucket took it.
fn latest<'a>(objects: &'a BTreeMap<String, Vec<Version>>, key: &str) -> Option<(&'a Object, i64)> {
    objects.get(key).and_then(|v| v.last()).and_then(|v| v.object.as_ref().map(|o| (o, v.modified_ms)))
}

fn live<'a>(objects: &'a BTreeMap<String, Vec<Version>>, key: &str) -> Option<&'a Object> {
    latest(objects, key).map(|(o, _)| o)
}

/// A write (or, with `None`, a delete marker) of `key` at `now_ms`: a version of its own where versions are kept, else the
/// name's one version `null`.
fn store(state: &mut State, versioned: bool, now_ms: i64, key: &str, object: Option<Object>) {
    let id = if versioned {
        state.next_version += 1;
        format!("v{}", state.next_version)
    } else {
        "null".to_owned()
    };
    let versions = state.objects.entry(key.to_owned()).or_default();
    if !versioned {
        versions.clear();
    }
    versions.push(Version { id, modified_ms: now_ms, object });
}

impl Door for MemDoor {
    fn host(&self) -> String {
        self.shared.host.clone()
    }

    fn bucket(&self) -> String {
        self.shared.bucket.clone()
    }

    fn send(&self, call: Call) -> Result<Response, NetError> {
        if self.cancelled.load(Ordering::SeqCst) {
            return Err(NetError::Stopped);
        }
        if !self.shared.allowed.load(Ordering::SeqCst) {
            return Err(NetError::ConsentRequired);
        }
        let seen = Seen {
            method: call.method,
            key: call.key.clone().unwrap_or_default(),
            query: call.query.clone(),
            headers: call.headers.clone(),
            body_len: call.body.as_ref().map_or(0, Vec::len),
        };
        let at_once = self.shared.answering.fetch_add(1, Ordering::SeqCst) + 1;
        self.shared.most_at_once.fetch_max(at_once, Ordering::SeqCst);
        let answer = self.answer(call, seen);
        self.shared.answering.fetch_sub(1, Ordering::SeqCst);
        answer
    }

    fn now_ms(&self) -> i64 {
        self.shared.now_ms.load(Ordering::SeqCst) + self.shared.phone_skew_ms.load(Ordering::SeqCst) + self.offset_ms.load(Ordering::SeqCst)
    }

    fn adjust_clock(&self, server_ms: i64) {
        let phone = self.shared.now_ms.load(Ordering::SeqCst) + self.shared.phone_skew_ms.load(Ordering::SeqCst);
        self.offset_ms.store(server_ms - phone, Ordering::SeqCst);
    }

    fn cancel(&self) {
        self.cancelled.store(true, Ordering::SeqCst);
    }
}

impl MemDoor {
    fn answer(&self, call: Call, seen: Seen) -> Result<Response, NetError> {
        let bucket = MemBucket { shared: self.shared.clone() };
        bucket.state().seen.push(seen.clone());
        let hook = self.shared.hook.lock().unwrap_or_else(PoisonError::into_inner).clone();
        if let Some(hook) = hook {
            hook(&seen);
        }
        let fault = {
            let mut state = bucket.state();
            let rule = state.rules.iter_mut().find(|r| r.times > 0 && (r.matches)(&seen));
            rule.map(|r| {
                r.times -= 1;
                r.fault.clone()
            })
        };
        match fault {
            Some(Fault::Drop) => return Err(NetError::Unreachable),
            Some(Fault::Status { code, error_code, headers }) => {
                if (300..400).contains(&code) {
                    return Err(NetError::HttpStatus { code });
                }
                let mut r = error(code, error_code.as_deref(), headers);
                if (200..300).contains(&code) {
                    // A 2xx carries its text as the body (S3's 200 with an `<Error>` in it).
                    r.body = std::mem::take(&mut r.error_body);
                }
                return Ok(self.finish(call.method, r));
            }
            Some(Fault::Slow { ms }) => {
                let mut left = ms;
                while left > 0 {
                    if self.cancelled.load(Ordering::SeqCst) {
                        return Err(NetError::Stopped);
                    }
                    let step = left.min(5);
                    std::thread::sleep(Duration::from_millis(step));
                    left -= step;
                }
            }
            None => {}
        }
        if self.cancelled.load(Ordering::SeqCst) {
            return Err(NetError::Stopped);
        }
        let method = call.method;
        let reply = bucket.reply(call, self.now_ms());
        Ok(self.finish(method, reply))
    }

    /// The `Date` every answer carries, and no error text with the answer to a HEAD.
    fn finish(&self, method: Method, mut r: Response) -> Response {
        let no_date = MemBucket { shared: self.shared.clone() }.state().quirks.no_date;
        if r.header("Date").is_none() && !no_date {
            r.headers.push(Header::new("Date", &http_date(self.shared.now_ms.load(Ordering::SeqCst))));
        }
        if method == Method::Head {
            r.error_body.clear();
        }
        r
    }
}

fn error(code: u16, error_code: Option<&str>, headers: Vec<(String, String)>) -> Response {
    let error_body = error_code
        .map(|c| format!("<?xml version=\"1.0\" encoding=\"UTF-8\"?><Error><Code>{c}</Code><Message>{c}</Message></Error>").into_bytes())
        .unwrap_or_default();
    let mut error_body = error_body;
    error_body.truncate(4096);
    Response { status: code, headers: pairs(headers), body: Vec::new(), error_body }
}

fn pairs(headers: Vec<(String, String)>) -> Vec<Header> {
    headers.into_iter().map(|(name, value)| Header { name, value }).collect()
}

fn xml(body: String) -> Response {
    Response { status: 200, headers: vec![Header::new("Content-Type", "application/xml")], body: body.into_bytes(), error_body: Vec::new() }
}

fn escape(s: &str) -> String {
    s.replace('&', "&amp;").replace('<', "&lt;").replace('>', "&gt;").replace('"', "&quot;")
}

impl MemBucket {
    fn reply(&self, call: Call, signed_ms: i64) -> Response {
        let mut state = self.state();
        let q = state.quirks.clone();
        if let Some(limit) = q.max_skew_ms
            && (signed_ms - self.now_ms()).abs() > limit
        {
            return error(403, Some(q.skew_code.as_deref().unwrap_or("RequestTimeTooSkewed")), Vec::new());
        }
        if q.refuses_key {
            return error(403, Some("InvalidAccessKeyId"), Vec::new());
        }
        if q.no_bucket {
            return error(404, Some("NoSuchBucket"), Vec::new());
        }
        if let Some(body) = &call.body
            && sha256_hex(body) != call.payload_sha256
        {
            return error(400, Some("XAmzContentSHA256Mismatch"), Vec::new());
        }
        match call.key.as_deref() {
            None | Some("") => self.bucket_call(&mut state, &call),
            Some(key) => self.object_call(&mut state, &call, key),
        }
    }

    fn bucket_call(&self, state: &mut State, call: &Call) -> Response {
        match call.method {
            Method::Head => Response { status: 200, ..Response::default() },
            Method::Get if call.param("list-type") == Some("2") => list(state, call, &self.shared.bucket),
            Method::Get if call.has_param("versions") => list_versions(state, call, &self.shared.bucket, self.shared.versioned),
            Method::Get if call.has_param("uploads") => {
                let prefix = call.param("prefix").unwrap_or("");
                let mut x = format!("<?xml version=\"1.0\" encoding=\"UTF-8\"?><ListMultipartUploadsResult><Bucket>{}</Bucket><IsTruncated>false</IsTruncated>", self.shared.bucket);
                for (id, u) in &state.uploads {
                    if u.key.starts_with(prefix) {
                        x += &format!("<Upload><Key>{}</Key><UploadId>{id}</UploadId><Initiated>{}</Initiated></Upload>", escape(&u.key), iso_date(u.initiated_ms));
                    }
                }
                xml(x + "</ListMultipartUploadsResult>")
            }
            _ => error(400, Some("InvalidRequest"), Vec::new()),
        }
    }

    fn object_call(&self, state: &mut State, call: &Call, key: &str) -> Response {
        let upload_id = call.param("uploadId").map(str::to_owned);
        let meta: Vec<(String, String)> =
            call.headers.iter().filter(|h| h.name.to_ascii_lowercase().starts_with("x-amz-meta-")).map(|h| (h.name.to_ascii_lowercase(), h.value.clone())).collect();
        let body = call.body.clone().unwrap_or_default();
        match (call.method, upload_id) {
            (Method::Post, None) if call.has_param("uploads") => {
                let id = format!("upload-{}", state.next_upload);
                state.next_upload += 1;
                let now = self.now_ms();
                state.uploads.insert(id.clone(), Upload { key: key.to_owned(), initiated_ms: now, meta, parts: BTreeMap::new() });
                xml(format!("<?xml version=\"1.0\"?><InitiateMultipartUploadResult><Bucket>{}</Bucket><Key>{}</Key><UploadId>{id}</UploadId></InitiateMultipartUploadResult>", self.shared.bucket, escape(key)))
            }
            (Method::Put, Some(id)) => {
                let Some(n) = call.param("partNumber").and_then(|n| n.parse::<u32>().ok()).filter(|n| (1..=10_000).contains(n)) else {
                    return error(400, Some("InvalidArgument"), Vec::new());
                };
                let stored = stored_body(&mut state.quirks, body);
                let tag = answered_etag(&mut state.quirks, &stored);
                let Some(u) = state.uploads.get_mut(&id) else { return error(404, Some("NoSuchUpload"), Vec::new()) };
                u.parts.insert(n, (stored, tag.clone()));
                write_reply(&state.quirks, tag)
            }
            (Method::Get, Some(id)) => {
                let Some(u) = state.uploads.get(&id) else { return error(404, Some("NoSuchUpload"), Vec::new()) };
                let marker: u32 = if state.quirks.list_parts_from_start { 0 } else { call.param("part-number-marker").and_then(|m| m.parse().ok()).unwrap_or(0) };
                let max: usize = call.param("max-parts").and_then(|m| m.parse().ok()).unwrap_or(1000);
                let mut x = format!("<?xml version=\"1.0\"?><ListPartsResult><Key>{}</Key><UploadId>{id}</UploadId><IsTruncated>false</IsTruncated>", escape(key));
                // A listing names each part by the ETag of what is held (as an honest provider computes it), not the one answered.
                for (n, (bytes, _)) in u.parts.range(marker + 1..).take(max) {
                    x += &format!("<Part><PartNumber>{n}</PartNumber><ETag>{}</ETag><Size>{}</Size></Part>", escape(&honest_etag(&state.quirks, bytes)), bytes.len());
                }
                xml(x + "</ListPartsResult>")
            }
            (Method::Post, Some(id)) => complete(state, self.shared.versioned, self.now_ms(), key, &id, &body),
            (Method::Delete, Some(id)) => match state.uploads.remove(&id) {
                Some(_) => Response { status: 204, ..Response::default() },
                None => error(404, Some("NoSuchUpload"), Vec::new()),
            },
            (Method::Delete, None) => {
                // One version, where versions are kept; else (and with no `versionId`) the name: final without versions, a
                // delete marker with them.
                if let (Some(version), true) = (call.param("versionId"), self.shared.versioned) {
                    if state.quirks.cannot_erase_versions {
                        return error(403, Some("AccessDenied"), Vec::new());
                    }
                    if let Some(list) = state.objects.get_mut(key) {
                        list.retain(|v| v.id != version);
                        if list.is_empty() {
                            state.objects.remove(key);
                        }
                    }
                    return Response { status: 204, ..Response::default() };
                }
                if state.quirks.cannot_delete_by_name {
                    return error(403, Some("AccessDenied"), Vec::new());
                }
                if self.shared.versioned {
                    if state.objects.contains_key(key) {
                        store(state, true, self.now_ms(), key, None);
                    }
                } else {
                    state.objects.remove(key);
                }
                Response { status: 204, ..Response::default() }
            }
            (Method::Put, None) if call.header("x-amz-copy-source").is_some() => {
                let source = call.header("x-amz-copy-source").unwrap_or("").to_owned();
                copy(state, self.shared.versioned, self.now_ms(), &self.shared.bucket, key, &source)
            }
            (Method::Put, None) => {
                let stored = stored_body(&mut state.quirks, body);
                let tag = answered_etag(&mut state.quirks, &stored);
                store(state, self.shared.versioned, self.now_ms(), key, Some(Object { bytes: stored, meta, etag: None }));
                write_reply(&state.quirks, tag)
            }
            (Method::Get | Method::Head, None) => read(state, call, key),
            _ => error(400, Some("InvalidRequest"), Vec::new()),
        }
    }
}

fn write_reply(q: &Quirks, tag: String) -> Response {
    let mut headers = vec![("ETag".to_owned(), tag)];
    headers.extend(q.encryption_headers.iter().cloned());
    Response { status: 200, headers: pairs(headers), ..Response::default() }
}

fn stored_body(q: &mut Quirks, mut b: Vec<u8>) -> Vec<u8> {
    if q.stores_wrong > 0 {
        q.stores_wrong -= 1;
        b.push(0);
    } else if q.flips_bit > 0 {
        q.flips_bit -= 1;
        // Another bit each time, so a second write of the same bytes is damaged in another way (and answers another ETag).
        if !b.is_empty() {
            let at = (b.len() / 2 + q.flips) % b.len();
            b[at] ^= 1;
        }
        q.flips += 1;
    }
    b
}

/// The ETag of `stored` as the bucket computes it: the MD5, or another form when it encrypts with a key of its own.
fn honest_etag(q: &Quirks, stored: &[u8]) -> String {
    if q.encryption_headers.is_empty() { md5::etag(stored) } else { format!("\"{}\"", &sha256_hex(stored)[..32]) }
}

fn answered_etag(q: &mut Quirks, stored: &[u8]) -> String {
    if q.random_etags {
        q.randoms += 1;
        let mut salted = stored.to_vec();
        salted.extend_from_slice(&q.randoms.to_le_bytes());
        return format!("\"{}\"", &sha256_hex(&salted)[..32]);
    }
    if q.wrong_etags > 0 {
        q.wrong_etags -= 1;
        let mut other = stored.to_vec();
        other.push(1);
        return honest_etag(q, &other);
    }
    honest_etag(q, stored)
}

fn read(state: &State, call: &Call, key: &str) -> Response {
    let head = call.method == Method::Head;
    let Some((o, modified_ms)) = latest(&state.objects, key) else {
        return if head { Response { status: 404, ..Response::default() } } else { error(404, Some("NoSuchKey"), Vec::new()) };
    };
    let len = o.bytes.len();
    let tag = o.etag.clone().unwrap_or_else(|| honest_etag(&state.quirks, &o.bytes));
    let mut headers = vec![("Accept-Ranges".to_owned(), "bytes".to_owned())];
    if !state.quirks.reads_without_etag {
        headers.insert(0, ("ETag".to_owned(), tag));
    }
    headers.extend(o.meta.iter().cloned());
    let range = if state.quirks.ignores_range { None } else { call.header("range").map(str::to_owned) };
    let Some(range) = range else {
        headers.push(("Last-Modified".to_owned(), http_date(modified_ms)));
        headers.push(("Content-Length".to_owned(), len.to_string()));
        return Response { status: 200, headers: pairs(headers), body: if head { Vec::new() } else { o.bytes.clone() }, error_body: Vec::new() };
    };
    let shifted = parse_range(&range, len).map(|(f, t)| (f + state.quirks.range_shift, (t + state.quirks.range_shift).min(len - 1))).filter(|(f, t)| f <= t);
    let Some((from, to)) = shifted else {
        return Response { status: 416, headers: vec![Header::new("Content-Range", &format!("bytes */{len}"))], body: Vec::new(), error_body: error(416, Some("InvalidRange"), Vec::new()).error_body };
    };
    let total = state.quirks.content_range_totals.get(key).cloned().unwrap_or_else(|| (len + state.quirks.content_range_total_shift).to_string());
    headers.push(("Content-Range".to_owned(), format!("bytes {from}-{to}/{total}")));
    headers.push(("Content-Length".to_owned(), (to + 1 - from).to_string()));
    Response { status: 206, headers: pairs(headers), body: if head { Vec::new() } else { o.bytes[from..=to].to_vec() }, error_body: Vec::new() }
}

/// `bytes=a-b`, `bytes=a-` or `bytes=-n` against an object of `len` bytes: the inclusive range served, `None` for 416.
fn parse_range(header: &str, len: usize) -> Option<(usize, usize)> {
    let spec = header.strip_prefix("bytes=")?;
    let (a, b) = spec.split_once('-')?;
    if a.is_empty() {
        let n: usize = b.parse().ok()?;
        if n == 0 || len == 0 {
            return None;
        }
        return Some((len.saturating_sub(n), len - 1));
    }
    let from: usize = a.parse().ok()?;
    if from >= len {
        return None;
    }
    let to = if b.is_empty() { len - 1 } else { b.parse::<usize>().ok()?.min(len - 1) };
    (to >= from).then_some((from, to))
}

fn list(state: &State, call: &Call, bucket: &str) -> Response {
    let prefix = call.param("prefix").unwrap_or("");
    let max: usize = call.param("max-keys").and_then(|m| m.parse().ok()).unwrap_or(1000);
    if state.quirks.list_empty_forever {
        let n = call.param("continuation-token").and_then(|t| t.strip_prefix("page-")).and_then(|n| n.parse::<u64>().ok()).unwrap_or(0);
        return xml(format!("<?xml version=\"1.0\" encoding=\"UTF-8\"?><ListBucketResult><Name>{bucket}</Name><KeyCount>0</KeyCount><IsTruncated>true</IsTruncated><NextContinuationToken>page-{}</NextContinuationToken></ListBucketResult>", n + 1));
    }
    let after = if state.quirks.list_goes_round {
        None
    } else {
        // The padding (`~ttt...`) is the bucket's own: it is cut off again before the token is read.
        match call.param("continuation-token").map(|t| gcb_core::from_hex(t.split('~').next().unwrap_or(""))) {
            Some(Ok(bytes)) => Some(String::from_utf8(bytes).unwrap_or_default()),
            Some(Err(_)) => return error(400, Some("InvalidArgument"), Vec::new()),
            None => call.param("start-after").map(str::to_owned),
        }
    };
    let keys: Vec<(&String, (&Object, i64))> = state
        .objects
        .iter()
        .filter(|(k, _)| k.starts_with(prefix) && after.as_ref().is_none_or(|a| k.as_str() > a.as_str()))
        .filter_map(|(k, _)| latest(&state.objects, k).map(|o| (k, o)))
        .collect();
    let page = &keys[..keys.len().min(state.quirks.list_page_size.unwrap_or(max))];
    let truncated = keys.len() > page.len();
    let mut x = format!(
        "<?xml version=\"1.0\" encoding=\"UTF-8\"?><ListBucketResult><Name>{bucket}</Name><Prefix>{}</Prefix><KeyCount>{}</KeyCount><MaxKeys>{max}</MaxKeys><IsTruncated>{truncated}</IsTruncated>",
        escape(prefix),
        page.len()
    );
    if truncated
        && !state.quirks.list_drops_token
        && let Some((last, _)) = page.last()
    {
        let padding = if state.quirks.list_token_padding > 0 { format!("~{}", "t".repeat(state.quirks.list_token_padding)) } else { String::new() };
        x += &format!("<NextContinuationToken>{}{padding}</NextContinuationToken>", gcb_core::to_hex(last.as_bytes()));
    }
    for (k, (o, modified_ms)) in page {
        let size = state.quirks.listed_sizes.get(k.as_str()).copied().unwrap_or(o.bytes.len() as u64);
        let modified = if state.quirks.list_without_times { String::new() } else { format!("<LastModified>{}</LastModified>", instant(*modified_ms)) };
        x += &format!("<Contents><Key>{}</Key>{modified}<Size>{size}</Size><ETag>{}</ETag></Contents>", escape(k), escape(&md5::etag(&o.bytes)));
    }
    xml(x + "</ListBucketResult>")
}

/// ListObjectVersions (Kotlin `FakeS3Server.listVersions`): the newest version of a name first, as S3 lists them; where no
/// versions are kept, each name's one version `null`. The key marker of a next page is how many versions came before it.
fn list_versions(state: &State, call: &Call, bucket: &str, versioned: bool) -> Response {
    if state.quirks.versions_not_implemented {
        return error(501, Some("NotImplemented"), Vec::new());
    }
    let prefix = call.param("prefix").unwrap_or("");
    let mut all: Vec<(&String, &Version, bool)> = Vec::new();
    for (k, list) in state.objects.iter().filter(|(k, _)| k.starts_with(prefix)) {
        if versioned {
            all.extend(list.iter().enumerate().rev().map(|(i, v)| (k, v, i + 1 == list.len())));
        } else if let Some(v) = list.last().filter(|v| v.object.is_some()) {
            all.push((k, v, true));
        }
    }
    let from: usize = call.param("key-marker").and_then(|m| m.parse().ok()).unwrap_or(0);
    let page: Vec<_> = all.iter().skip(from).take(state.quirks.versions_page_size.unwrap_or(usize::MAX)).collect();
    let truncated = from + page.len() < all.len();
    let mut x = format!("<?xml version=\"1.0\" encoding=\"UTF-8\"?><ListVersionsResult><Name>{bucket}</Name><Prefix>{}</Prefix><IsTruncated>{truncated}</IsTruncated>", escape(prefix));
    if truncated && !state.quirks.versions_drop_marker {
        x += &format!("<NextKeyMarker>{}</NextKeyMarker><NextVersionIdMarker>m</NextVersionIdMarker>", from + page.len());
    }
    for (k, v, latest) in page {
        let kind = if v.object.is_none() { "DeleteMarker" } else { "Version" };
        let id = if versioned { v.id.as_str() } else { "null" };
        x += &format!("<{kind}><Key>{}</Key><VersionId>{id}</VersionId><IsLatest>{latest}</IsLatest><LastModified>{}</LastModified></{kind}>", escape(k), instant(v.modified_ms));
    }
    xml(x + "</ListVersionsResult>")
}

/// `%XX` decoded (a copy source is sent encoded as a path).
fn percent_decoded(s: &str) -> String {
    let b = s.as_bytes();
    let mut out = Vec::with_capacity(b.len());
    let mut i = 0;
    while i < b.len() {
        match s.get(i + 1..i + 3).filter(|_| b[i] == b'%').and_then(|h| u8::from_str_radix(h, 16).ok()) {
            Some(byte) => {
                out.push(byte);
                i += 3;
            }
            None => {
                out.push(b[i]);
                i += 1;
            }
        }
    }
    String::from_utf8_lossy(&out).into_owned()
}

/// CopyObject inside the bucket (Kotlin `FakeS3Server.copy`): from a version of a name (the live object with no
/// `versionId`) to `key`, as a new write.
fn copy(state: &mut State, versioned: bool, now_ms: i64, bucket: &str, key: &str, source: &str) -> Response {
    let (path, query) = source.split_once('?').unwrap_or((source, ""));
    let path = percent_decoded(path);
    let Some(from) = path.strip_prefix('/').unwrap_or(&path).strip_prefix(bucket).and_then(|rest| rest.strip_prefix('/')) else {
        return error(400, Some("InvalidRequest"), Vec::new());
    };
    let version = query.split_once("versionId=").map(|(_, v)| percent_decoded(v)).unwrap_or_default();
    let found = if version.is_empty() {
        live(&state.objects, from).cloned()
    } else {
        state.objects.get(from).and_then(|list| list.iter().find(|v| v.id == version)).and_then(|v| v.object.clone())
    };
    let Some(object) = found else { return error(404, Some("NoSuchVersion"), Vec::new()) };
    let tag = md5::etag(&object.bytes);
    store(state, versioned, now_ms, key, Some(object));
    xml(format!("<?xml version=\"1.0\"?><CopyObjectResult><ETag>{}</ETag></CopyObjectResult>", escape(&tag)))
}

fn complete(state: &mut State, versioned: bool, now_ms: i64, key: &str, id: &str, body: &[u8]) -> Response {
    let text = String::from_utf8_lossy(body);
    let mut listed: Vec<(u32, String)> = Vec::new();
    for part in text.split("<Part>").skip(1) {
        let field = |name: &str| part.split(&format!("<{name}>")).nth(1).and_then(|r| r.split(&format!("</{name}>")).next()).map(str::to_owned);
        let (Some(n), Some(tag)) = (field("PartNumber").and_then(|n| n.parse().ok()), field("ETag")) else {
            return error(400, Some("MalformedXML"), Vec::new());
        };
        listed.push((n, tag.replace("&quot;", "\"")));
    }
    let Some(u) = state.uploads.get(id) else { return error(404, Some("NoSuchUpload"), Vec::new()) };
    if listed.is_empty() || listed.windows(2).any(|w| w[0].0 >= w[1].0) {
        return error(400, Some("InvalidPartOrder"), Vec::new());
    }
    let mut out = Vec::new();
    let mut part_md5s = Vec::new();
    for (i, (n, tag)) in listed.iter().enumerate() {
        let Some((bytes, answered)) = u.parts.get(n) else { return error(400, Some("InvalidPart"), Vec::new()) };
        if tag != answered {
            return error(400, Some("InvalidPart"), Vec::new());
        }
        if i + 1 < listed.len() && bytes.len() < MIN_PART {
            return error(400, Some("EntityTooSmall"), Vec::new());
        }
        out.extend_from_slice(bytes);
        part_md5s.extend_from_slice(&md5::md5(bytes));
    }
    if listed.len() < 2 {
        // Backblaze: a multipart upload has at least two parts.
        return error(400, Some("InvalidRequest"), Vec::new());
    }
    let meta = u.meta.clone();
    state.uploads.remove(id);
    let of_parts = state.quirks.multipart_etags_of_parts.then(|| format!("\"{}-{}\"", gcb_core::to_hex(&md5::md5(&part_md5s)), listed.len()));
    let tag = of_parts.clone().unwrap_or_else(|| format!("\"{}-{}\"", gcb_core::to_hex(&md5::md5(&out)), listed.len()));
    store(state, versioned, now_ms, key, Some(Object { bytes: out, meta, etag: of_parts }));
    xml(format!("<?xml version=\"1.0\"?><CompleteMultipartUploadResult><Key>{}</Key><ETag>{}</ETag></CompleteMultipartUploadResult>", escape(key), escape(&tag)))
}

/// Days since 1970-01-01 to (year, month, day), proleptic Gregorian.
fn civil(days: i64) -> (i64, u32, u32) {
    let z = days + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z.rem_euclid(146_097);
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = (doy - (153 * mp + 2) / 5 + 1) as u32;
    let m = (if mp < 10 { mp + 3 } else { mp - 9 }) as u32;
    (yoe + era * 400 + i64::from(m <= 2), m, d)
}

/// The RFC 1123 `Date` header of a time in Unix ms.
pub fn http_date(ms: i64) -> String {
    let secs = ms.div_euclid(1000);
    let days = secs.div_euclid(86_400);
    let rest = secs.rem_euclid(86_400);
    let (y, m, d) = civil(days);
    let weekday = ["Thu", "Fri", "Sat", "Sun", "Mon", "Tue", "Wed"][days.rem_euclid(7) as usize];
    let month = ["Jan", "Feb", "Mar", "Apr", "May", "Jun", "Jul", "Aug", "Sep", "Oct", "Nov", "Dec"][(m - 1) as usize];
    format!("{weekday}, {d:02} {month} {y} {:02}:{:02}:{:02} GMT", rest / 3600, rest % 3600 / 60, rest % 60)
}

/// A time as a listing writes it (Kotlin `Instant.toString`): milliseconds only when there are any.
fn instant(ms: i64) -> String {
    let whole = iso_date(ms);
    match ms.rem_euclid(1000) {
        0 => whole.replace(".000Z", "Z"),
        part => whole.replace(".000Z", &format!(".{part:03}Z")),
    }
}

fn iso_date(ms: i64) -> String {
    let secs = ms.div_euclid(1000);
    let (y, m, d) = civil(secs.div_euclid(86_400));
    let rest = secs.rem_euclid(86_400);
    format!("{y}-{m:02}-{d:02}T{:02}:{:02}:{:02}.000Z", rest / 3600, rest % 3600 / 60, rest % 60)
}

/// Registers `door` with `cancel`, the way a run does (a convenience for tests).
pub fn watched(bucket: &MemBucket, cancel: &Cancel) -> Arc<MemDoor> {
    let door = bucket.door();
    cancel.watch(door.clone());
    door
}
