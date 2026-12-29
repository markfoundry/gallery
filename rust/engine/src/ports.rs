//! What the engine needs from the device, as traits the host implements (on Android through UniFFI foreign traits, see
//! docs/RUST_CORE.md section 3). Every port is object safe, `Send + Sync`, synchronous, takes owned values or plain
//! references and moves bytes as `Vec<u8>`: the ffi crate mirrors each one as a `with_foreign` trait and adapts it 1:1.
//! A port never returns a key, a path or a name in an error.

use std::sync::Arc;

// ------------------------------------------------------------------------------------------------------------ the bucket

/// One HTTP header (UniFFI has no tuples). Names compare without case.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Header {
    pub name: String,
    pub value: String,
}

impl Header {
    pub fn new(name: &str, value: &str) -> Header {
        Header { name: name.to_owned(), value: value.to_owned() }
    }
}

fn find<'a>(headers: &'a [Header], name: &str) -> Option<&'a str> {
    headers.iter().find(|h| h.name.eq_ignore_ascii_case(name)).map(|h| h.value.as_str())
}

/// One call to a bucket: bucket level when `key` is `None`. Query values are plain (not percent-encoded): the signer
/// encodes them. `payload_sha256` is the hex SHA-256 of `body` (of nothing when there is none).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Call {
    pub method: Method,
    pub key: Option<String>,
    /// Engine-internal (a `Call` never crosses UniFFI), so plain pairs.
    pub query: Vec<(String, String)>,
    pub headers: Vec<Header>,
    /// Whole, so a retry can send it again (a part is at most a few MiB, `UploadSlots` budgets them).
    pub body: Option<Vec<u8>>,
    pub payload_sha256: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Method {
    Get,
    Head,
    Put,
    Post,
    Delete,
}

impl Method {
    pub fn as_str(self) -> &'static str {
        match self {
            Method::Get => "GET",
            Method::Head => "HEAD",
            Method::Put => "PUT",
            Method::Post => "POST",
            Method::Delete => "DELETE",
        }
    }
}

/// The hex SHA-256 of no bytes, the payload hash of a call without a body.
pub const EMPTY_SHA256: &str = "e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855";

impl Call {
    /// A call without a body or headers.
    pub fn new(method: Method, key: Option<&str>) -> Call {
        Call { method, key: key.map(str::to_owned), query: Vec::new(), headers: Vec::new(), body: None, payload_sha256: EMPTY_SHA256.to_owned() }
    }

    pub fn header(&self, name: &str) -> Option<&str> {
        find(&self.headers, name)
    }

    pub fn param(&self, name: &str) -> Option<&str> {
        self.query.iter().find(|(k, _)| k == name).map(|(_, v)| v.as_str())
    }

    pub fn has_param(&self, name: &str) -> bool {
        self.query.iter().any(|(k, _)| k == name)
    }
}

/// One answer. `body` only for a 2xx; otherwise `error_body` holds at most 4 KiB of the bucket's error text (never logged).
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct Response {
    pub status: u16,
    pub headers: Vec<Header>,
    pub body: Vec<u8>,
    pub error_body: Vec<u8>,
}

impl Response {
    pub fn header(&self, name: &str) -> Option<&str> {
        find(&self.headers, name)
    }

    pub fn has_header_starting_with(&self, prefix: &str) -> bool {
        let p = prefix.to_ascii_lowercase();
        self.headers.iter().any(|h| h.name.to_ascii_lowercase().starts_with(&p))
    }
}

/// Why a call got no answer to read (Kotlin `NetError` plus `RequestStopped`). Flat, with data, so UniFFI carries it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum NetError {
    /// The user has not allowed this host and bucket: no request was made.
    ConsentRequired,
    BadUrl,
    InsecureUrl,
    HostNotAllowed,
    TooManyRedirects,
    /// A 3xx (a door never follows one) or a status a transport refused to read.
    HttpStatus { code: u16 },
    /// A header value that cannot be sent (control or non-ASCII characters).
    BadRequestHeader { header: String },
    /// An answer that cannot be used; trying again gets the same one.
    BadAnswer { what: String },
    /// Offline, a timeout, a reset, a certificate that did not check out.
    Unreachable,
    /// The certificate is not valid at the phone's date: not retryable until the clock is set.
    CertificateDates,
    /// The caller's own stop (`Cancel`): never a broken connection, never retried, never counted against the bucket.
    Stopped,
}

impl NetError {
    /// Whether the same call can work later: a broken connection or a busy server, never a refusal or a stop.
    pub fn retryable(&self) -> bool {
        match self {
            NetError::Unreachable => true,
            NetError::HttpStatus { code } => *code == 408 || *code == 429 || (500..=599).contains(code),
            _ => false,
        }
    }
}

impl core::fmt::Display for NetError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        write!(f, "{self:?}")
    }
}

impl std::error::Error for NetError {}

/// The engine's only way to a bucket (Kotlin `BucketDoor`). The shipped one is `bucket::gateway::Gateway` (consent, signing,
/// then the host's `Transport`); the tests use `testkit::MemBucket`. A 3xx is an `Err(HttpStatus)`, any other status an `Ok`.
pub trait Door: Send + Sync {
    fn host(&self) -> String;
    fn bucket(&self) -> String;
    fn send(&self, call: Call) -> Result<Response, NetError>;
    /// The time a request is signed with now.
    fn now_ms(&self) -> i64;
    /// The bucket said what time it is: requests are signed with that from now on.
    fn adjust_clock(&self, server_ms: i64);
    /// Ends what is open and refuses new calls (`NetError::Stopped`), at once, from any thread.
    fn cancel(&self);
}

/// One plain HTTPS request as the host's network code sends it (the gateway signed it already). No redirects followed.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct HttpRequest {
    pub method: Method,
    pub url: String,
    pub headers: Vec<Header>,
    pub body: Option<Vec<u8>>,
}

/// The host's network (on Android the `net/` code): the only port that opens a socket.
pub trait Transport: Send + Sync {
    fn send(&self, request: HttpRequest) -> Result<Response, NetError>;
    /// Closes every open connection and refuses new ones (`NetError::Stopped`).
    fn cancel_all(&self);
}

/// A new `Transport` for each door (Kotlin: each gateway gets a `JdkTransport` of its own), so a door's cancel closes only
/// its own client's connections and never another run's.
pub trait Transports: Send + Sync {
    fn open(&self) -> Arc<dyn Transport>;
}

/// Whether the user allowed this host and bucket. Asked before every request, so withdrawing consent stops the next one.
pub trait Consent: Send + Sync {
    fn allows(&self, host: String, bucket: String) -> bool;
}

/// The owner's share service (docs/WEB_SHARING.md section 6, Kotlin `ShareDoor`): JSON in, status and body out.
pub trait ShareDoor: Send + Sync {
    fn host(&self) -> String;
    fn send(&self, method: Method, path: String, body: Option<Vec<u8>>) -> Result<ShareAnswer, NetError>;
    fn cancel(&self);
}

/// One new share door per use (Kotlin `ShareDoors`); `None`: not a service the host may reach.
pub trait ShareDoors: Send + Sync {
    fn open(&self, host: String) -> Option<Arc<dyn ShareDoor>>;
}

/// Where the backup lives now, read each time it is needed (Kotlin `Repository(host, destination: () -> Destination?)`).
pub trait Places: Send + Sync {
    fn destination(&self) -> Option<crate::destination::Destination>;
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ShareAnswer {
    pub status: u16,
    pub body: Vec<u8>,
}

// ------------------------------------------------------------------------------------------------------- time, chance, log

/// Wall time and waiting. Waiting is a port so a retry's back-off costs a test nothing.
pub trait Clock: Send + Sync {
    fn now_ms(&self) -> i64;
    /// Waits `ms` or until `cancel` fires; false when it was cancelled. The `Cancel` crosses UniFFI as an object.
    fn sleep_ms(&self, ms: u64, cancel: Arc<crate::cancel::Cancel>) -> bool;
}

/// Random bytes: salts, codes, keys, upload order.
pub trait Rng: Send + Sync {
    /// `len` fresh random bytes.
    fn bytes(&self, len: u32) -> Result<Vec<u8>, PortError>;
}

/// Where log lines go (Kotlin `CoreLog`): ids, counts and kinds, never a key, a path, a name or where the bucket is.
pub trait Log: Send + Sync {
    fn d(&self, tag: String, message: String);
    fn i(&self, tag: String, message: String);
    fn w(&self, tag: String, message: String);
}

/// A log that writes nothing.
pub struct NoLog;

impl Log for NoLog {
    fn d(&self, _: String, _: String) {}
    fn i(&self, _: String, _: String) {}
    fn w(&self, _: String, _: String) {}
}

/// Why a host port failed, without a word of what it was working on.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PortError {
    /// The device has no room.
    Full,
    /// The thing is gone (a file deleted under us, a key the Keystore lost).
    Gone,
    /// Anything else the host could not do; `what` is a fixed word of the host's, never a path.
    Failed { what: String },
}

impl core::fmt::Display for PortError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        write!(f, "{self:?}")
    }
}

impl std::error::Error for PortError {}

// ------------------------------------------------------------------------------------------------------------ files

/// A name in a `Store` and what the cache sweeps need of it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct StoreEntry {
    pub name: String,
    pub size: u64,
    pub modified_ms: i64,
}

/// Named files in one folder of the device (Kotlin `Host.keep` or `Host.cache` plus `RepoFiles`). Names are flat or
/// `dir/name`, never `..`. Replace is atomic: a reader sees the old bytes or the new ones, never a half.
pub trait Store: Send + Sync {
    fn read(&self, name: String) -> Result<Option<Vec<u8>>, PortError>;
    /// At most `len` bytes from `offset` (fewer at the end): the caches read a chunk without the whole file.
    fn read_range(&self, name: String, offset: u64, len: u64) -> Result<Option<Vec<u8>>, PortError>;
    fn replace(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError>;
    /// Adds to the end (the journal): one call is written whole or not at all.
    fn append(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError>;
    fn delete(&self, name: String) -> Result<(), PortError>;
    /// Every name that starts with `prefix`, in no order.
    fn list(&self, prefix: String) -> Result<Vec<StoreEntry>, PortError>;
    /// Marks a cached file as used now (the sweeps keep the most recently used).
    fn touch(&self, name: String) -> Result<(), PortError>;
    fn free_bytes(&self) -> u64;
    /// The address a player opens a cached file at (Kotlin `OpenResult.InCache.file`); `None` for a store without files.
    fn locate(&self, name: String) -> Option<String>;
}

/// The host's device key (an Android Keystore key without user authentication): seals the secrets file and the share site.
pub trait SecretWrap: Send + Sync {
    fn seal(&self, plain: Vec<u8>, ad: Vec<u8>) -> Result<Vec<u8>, PortError>;
    /// `PortError::Gone` when the key is gone, `Failed` when the bytes changed.
    fn open(&self, sealed: Vec<u8>, ad: Vec<u8>) -> Result<Vec<u8>, PortError>;
}

// ----------------------------------------------------------------------------------------------------- the phone's files

/// A file of the phone's library a backup copies (Kotlin `domain.BackupSource`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BackupSource {
    /// Relative path plus name: the ledger's key.
    pub key: String,
    pub name: String,
    pub relative_path: String,
    pub size_bytes: u64,
    pub modified_ms: i64,
    pub taken_ms: i64,
    pub mime: String,
    pub width: u32,
    pub height: u32,
    /// The host's own address of it (a content URI), passed back to `SourceReader` as it is.
    pub uri: String,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct FileStat {
    pub size_bytes: u64,
    pub modified_ms: i64,
    pub generation: i64,
}

/// Reads the phone's files for a backup (Kotlin `SourceReader`), by range: a stream cannot cross UniFFI.
pub trait SourceReader: Send + Sync {
    /// At most `len` bytes from `offset`; empty at the end; `None` when the file is gone.
    fn read(&self, source: BackupSource, offset: u64, len: u64) -> Result<Option<Vec<u8>>, PortError>;
    fn stat(&self, source: BackupSource) -> Option<FileStat>;
}

/// The thumbnail a backup uploads beside an original (Kotlin `ThumbnailMaker`): JPEG bytes, `None` when there is none.
pub trait ThumbnailMaker: Send + Sync {
    fn thumbnail(&self, source: BackupSource) -> Option<Vec<u8>>;
}

// ------------------------------------------------------------------------------------------------------------ the ledger

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BackupRecord {
    pub key: String,
    pub size_bytes: u64,
    pub modified_ms: i64,
    pub dest_path: String,
    pub at_ms: i64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BackupSkip {
    pub key: String,
    pub size_bytes: u64,
    pub modified_ms: i64,
    pub reason: String,
    pub at_ms: i64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BackupRun {
    pub finished_ms: i64,
    pub copied: u32,
    pub bytes: u64,
    pub failed: u32,
    pub complete: bool,
}

/// What was backed up from this phone, per destination (Kotlin `BackupLedger`); `target` is `Destination::target_id`.
pub trait Ledger: Send + Sync {
    fn records(&self, target: String) -> Vec<BackupRecord>;
    fn record(&self, target: String, record: BackupRecord) -> Result<(), PortError>;
    fn last_run(&self, target: String) -> Option<BackupRun>;
    fn set_last_run(&self, target: String, run: BackupRun);
    fn skipped(&self, target: String) -> Vec<BackupSkip>;
    fn skip(&self, target: String, skip: BackupSkip);
    /// The encoded `backup::endings::BackupFinish` (the engine owns the codec, the host stores the bytes).
    fn last_finish(&self, target: String) -> Option<Vec<u8>>;
    fn set_finish(&self, target: String, finish: Vec<u8>);
    fn mark_finish_shown(&self, target: String, at_ms: i64);
    fn has_room(&self) -> bool;
    fn clear(&self, target: String);
    fn forget(&self, target: String, key: String);
}

// ------------------------------------------------------------------------------------------------- the phone (restore)

/// A row of the phone's media library (Kotlin `restore.PhoneRow`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PhoneRow {
    pub media_id: i64,
    pub relative_path: String,
    pub name: String,
    pub size_bytes: u64,
    pub modified_ms: i64,
    pub uri: String,
    pub trashed: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum View {
    Original,
    Redacted,
}

/// A restored file's row as it stands (Kotlin `RowState`).
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RowState {
    Gone,
    Pending { length: u64 },
    Published { row: PublishedRow },
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct PublishedRow {
    pub media_id: i64,
    pub relative_path: String,
    pub name: String,
    pub size_bytes: u64,
    pub modified_ms: i64,
    pub key: String,
}

/// The phone's media library for a library visit and a restore (Kotlin `restore.PhoneSide`). A pending file is written
/// by `write_at` calls (Kotlin `PendingFile`), flattened so it crosses UniFFI.
pub trait PhoneSide: Send + Sync {
    fn sees_everything(&self) -> bool;
    fn reads_originals(&self) -> bool;
    fn library(&self) -> Vec<BackupSource>;
    fn same_size(&self, size_bytes: u64) -> Vec<PhoneRow>;
    fn row(&self, row: PhoneRow) -> Option<PhoneRow>;
    /// The SHA-256 (hex) of the row's bytes as `view` shows them; `None` when it cannot be read.
    fn hash(&self, row: PhoneRow, view: View) -> Result<Option<String>, PortError>;
    fn free_bytes(&self) -> u64;
    /// A pending row for `entry`, its address returned.
    fn create(&self, entry: crate::entry::CloudEntry) -> Result<String, PortError>;
    fn look(&self, uri: String) -> RowState;
    fn write_at(&self, uri: String, offset: u64, bytes: Vec<u8>) -> Result<(), PortError>;
    fn keep_date(&self, uri: String, time_ms: i64) -> bool;
    fn publish(&self, uri: String) -> Result<PublishedRow, PortError>;
    fn delete(&self, uri: String);
    fn sweep_untracked(&self, tracked: Vec<String>, waiting: Vec<crate::entry::CloudEntry>);
}

/// How the phone is connected now (Kotlin `library.Link`), read when asked.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Link {
    Offline,
    Metered,
    Unmetered,
}

pub trait LinkSource: Send + Sync {
    fn link(&self) -> Link;
}

/// The shared handle every engine object keeps of a port.
pub type Port<T> = Arc<T>;
