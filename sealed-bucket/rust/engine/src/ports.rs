//! What the engine needs from the device, as traits the host implements (on Android through UniFFI foreign traits, see
//! docs/RUST_CORE.md section 3). Every port is object safe, `Send + Sync`, synchronous, takes owned values or plain
//! references and moves bytes as `Vec<u8>`: the ffi crate mirrors each one as a `with_foreign` trait and adapts it 1:1.
//! A port never returns a key, a path or a name in an error.

use std::sync::Arc;

// ------------------------------------------------------------------------------------------------------------ the bucket

/// One HTTP header (UniFFI has no tuples). Names compare without case. `Debug` shows the name and the value's length only:
/// a value may be a signature or the share claim.
#[derive(Clone, PartialEq, Eq)]
pub struct Header {
    pub name: String,
    pub value: String,
}

impl std::fmt::Debug for Header {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        f.debug_struct("Header").field("name", &self.name).field("value_bytes", &self.value.len()).finish()
    }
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
    /// The most body bytes the caller reads of the answer (`HttpRequest::max_body`); `None`: the whole body.
    pub max_body: Option<u64>,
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
        Call { method, key: key.map(str::to_owned), query: Vec::new(), headers: Vec::new(), body: None, payload_sha256: EMPTY_SHA256.to_owned(), max_body: None }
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
    /// `Some(n)`: the engine reads at most `n` bytes of this answer's body (a ranged or capped read sets one more than it
    /// can use, so a server that ignores `Range` and sends a whole video is never held in memory). The `Transport` stops
    /// reading the body at `n` bytes, closes that connection and answers with those `n` bytes; `None`: the whole body. The
    /// gateway refuses an answer whose body is longer than `n` (`NetError::BadAnswer`).
    pub max_body: Option<u64>,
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

/// The owner's share service (docs/WEB_SHARING.md section 6, Kotlin `ShareDoor`): JSON in, status and body out. Implemented by
/// the engine's `share::gateway::ShareGateway` over a `ShareDoors` transport (and fakes in tests); a host never implements it.
pub trait ShareDoor: Send + Sync {
    fn host(&self) -> String;
    fn send(&self, method: Method, path: String, body: Option<Vec<u8>>) -> Result<ShareAnswer, NetError>;
    fn cancel(&self);
}

/// One new connection to the share service per operation (Kotlin `ShareDoors`), the host's socket only: the engine's
/// `share::gateway::ShareGateway` puts the consent, the owner calls and the owner claim in front of it, as `Door` over `Transport`.
/// `None`: not a service the host may reach.
pub trait ShareDoors: Send + Sync {
    fn open(&self, host: String) -> Option<Arc<dyn Transport>>;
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
    /// Milliseconds on a clock that only goes forward and keeps counting while the device sleeps (Kotlin `Host.elapsedMs`,
    /// on Android `SystemClock.elapsedRealtime`). Only differences mean anything: the bucket's own time is its last `Date`
    /// plus the time since on this clock, and how long a file took is read from it. Never the wall clock, which the user sets.
    fn elapsed_ms(&self) -> i64;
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
    /// Photo-location access was taken back (Kotlin `NoLocationAccess`): `PhoneSide::hash` of the original view only.
    NoLocationAccess,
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
    /// **Contract:** `name` holds `bytes` whole, atomically and durably once this answers `Ok` (Kotlin `writeSynced`: written
    /// beside, synced, then renamed over): a crash after it leaves the new bytes, before it the old ones, never a mix. The
    /// restore queue's steps rely on it.
    fn replace(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError>;
    /// Adds to the end (the journal, the restore queue's log): one call is written whole or not at all.
    /// **Contract:** durable once this answers `Ok`, as `replace` is (written, then synced to the disk before the answer): a
    /// crash after it keeps the bytes. The restore queue's steps rely on it (a step answered and then lost would write a
    /// restored file twice), and so does the journal (an entry answered and then lost is an object no list names).
    fn append(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError>;
    /// A name that is not there is no error.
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
    /// The library row's id (Kotlin `mediaId`): a restore matches a row it read to the library file by it.
    pub media_id: i64,
    /// The row is in the Files table, not Images or Video (Kotlin `untyped`).
    pub untyped: bool,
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

/// One file the ledger knows is at the destination (Kotlin `domain.BackupRecord`). `sha256` and `copy_tag` only for a copy this
/// phone's own upload made and the destination vouched for (`backup::target::StoredCopy`): the SHA-256 (lower-case hex) of the
/// bytes that upload sealed, and the destination's tag of the object it stored. `None` for a file found already there, a
/// duplicate and a row a restore wrote: such a row says nothing of the copy's bytes.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BackupRecord {
    pub key: String,
    pub size_bytes: u64,
    pub modified_ms: i64,
    pub dest_path: String,
    pub at_ms: i64,
    pub sha256: Option<String>,
    pub copy_tag: Option<String>,
}

/// A file whose copy was deleted from the backup on purpose (Kotlin `domain.BackupRemoved`, spec/CLOUD_DELETE.md section 5.4):
/// what it was on this phone, the object that held it and the time of the tombstone that deleted it. Kept apart from
/// `BackupRecord`, so nothing that reads the copied files takes it for a backed-up one; `again` is the owner's "Back up again",
/// which lets that one file past.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct BackupRemoved {
    pub key: String,
    pub size_bytes: u64,
    pub modified_ms: i64,
    pub dest_path: String,
    pub at_ms: i64,
    pub again: bool,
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
    /// The files whose copy was deleted from the backup on purpose (Kotlin `removed`). Never among `records`. This and the
    /// three below have no default on purpose: a ledger that passed them by would let a deleted file count as backed up, or be
    /// uploaded again. A read that cannot be made must end the call, never read empty (as `records`).
    fn removed(&self, target: String) -> Vec<BackupRemoved>;
    /// Every row of `records` whose place is `dest` becomes a `removed` row with the tombstone's time `at_ms`, in one step
    /// (all or none). How many moved. `PortError::Full` is Kotlin's `LedgerFull`.
    fn mark_removed(&self, target: String, dest: String, at_ms: i64) -> Result<u32, PortError>;
    /// A file with no row of its own whose object was deleted from the backup: kept as removed, so no run uploads it.
    fn record_removed(&self, target: String, removed: BackupRemoved) -> Result<(), PortError>;
    /// The `removed` rows whose place is `dest` are copied files again, in one step; a key that has a copied row by now
    /// keeps that row. How many rows left `removed`.
    fn unremove(&self, target: String, dest: String) -> Result<u32, PortError>;
}

// ------------------------------------------------------------------------------------------------- the phone (restore)

/// A row of the phone's media library (Kotlin `restore.PhoneRow`). `generation` is GENERATION_MODIFIED (it moves on every
/// write, so a row read twice the same was not written between); `video` and `untyped` say which collection it is in.
/// Names and folders order candidates only, never prove a match.
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct PhoneRow {
    pub media_id: i64,
    pub relative_path: String,
    pub name: String,
    pub size_bytes: u64,
    pub modified_ms: i64,
    pub generation: i64,
    pub taken_ms: i64,
    pub trashed: bool,
    pub video: bool,
    pub untyped: bool,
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

/// The phone's media library for a library visit and a restore (Kotlin `restore.PhoneSide`). Every query answers for the
/// library as it is now; an `Err` is never taken for "not there". A hidden pending row's file (Kotlin `PendingFile`) is
/// flattened to calls by its address between `open_pending` and `close_pending`, so it crosses UniFFI and the host keeps
/// its own handle. The writing half has default bodies that refuse, so a fake for a library visit implements only the
/// reads. `PortError::Full` is Kotlin's `PhoneFull`.
pub trait PhoneSide: Send + Sync {
    /// Every item is visible to the app (not Android 14's partial photo access).
    fn sees_everything(&self) -> bool;
    /// ACCESS_MEDIA_LOCATION is granted, so `hash` with `View::Original` reads a photo as the camera saved it.
    fn reads_originals(&self) -> bool;
    /// Every library item a backup could take, keyed exactly as a backup keys it.
    fn library(&self) -> Result<Vec<BackupSource>, PortError>;
    /// Every row of exactly `size_bytes`, in Trash or not.
    fn same_size(&self, size_bytes: u64) -> Result<Vec<PhoneRow>, PortError>;
    /// The row of `row`'s item now, `None` when it has none any more.
    fn row(&self, row: PhoneRow) -> Result<Option<PhoneRow>, PortError>;
    /// The size and SHA-256 (hex) of the row's bytes as `view` shows them. `PortError::NoLocationAccess` when the original
    /// is refused; any other error: it could not be read.
    fn hash(&self, row: PhoneRow, view: View) -> Result<crate::entry::Fingerprint, PortError>;

    /// Free bytes where restored files go now.
    fn free_bytes(&self) -> u64 {
        0
    }
    /// A new hidden pending row for `entry`, its address returned (saved before a byte is written, never logged).
    fn create(&self, entry: crate::entry::CloudEntry) -> Result<String, PortError> {
        let _ = entry;
        Err(PortError::Failed { what: "no restore".to_owned() })
    }
    /// What the row of `uri` is now; an `Err`: the phone did not answer.
    fn look(&self, uri: String) -> Result<RowState, PortError> {
        let _ = uri;
        Err(PortError::Failed { what: "no restore".to_owned() })
    }
    /// Opens the pending row of `uri` to read and write; false when it is gone or no longer pending.
    fn open_pending(&self, uri: String) -> Result<bool, PortError> {
        let _ = uri;
        Ok(false)
    }
    /// The open pending file's length.
    fn pending_length(&self, uri: String) -> Result<u64, PortError> {
        let _ = uri;
        Err(PortError::Gone)
    }
    /// Cuts the open pending file to `length` bytes (what a kill left past the synced part goes).
    fn cut(&self, uri: String, length: u64) -> Result<(), PortError> {
        let _ = (uri, length);
        Err(PortError::Gone)
    }
    /// At most `len` bytes of the open pending file from `offset` (fewer at its end): a kept part is hashed again from it.
    fn read_at(&self, uri: String, offset: u64, len: u64) -> Result<Vec<u8>, PortError> {
        let _ = (uri, offset, len);
        Err(PortError::Gone)
    }
    fn write_at(&self, uri: String, offset: u64, bytes: Vec<u8>) -> Result<(), PortError> {
        let _ = (uri, offset, bytes);
        Err(PortError::Gone)
    }
    /// Makes what was written to the open pending file durable (fsync).
    fn sync(&self, uri: String) -> Result<(), PortError> {
        let _ = uri;
        Err(PortError::Gone)
    }
    /// Closes the host's handle of `uri` (after `open_pending`, on every way out).
    fn close_pending(&self, uri: String) {
        let _ = uri;
    }
    /// The hidden file gets the time `time_ms` just before its publish; false when the phone refused. Never fails.
    fn keep_date(&self, uri: String, time_ms: i64) -> bool {
        let _ = (uri, time_ms);
        false
    }
    /// IS_PENDING = 0 on exactly one row, then the row read back.
    fn publish(&self, uri: String) -> Result<PublishedRow, PortError> {
        let _ = uri;
        Err(PortError::Failed { what: "no restore".to_owned() })
    }
    /// Removes the hidden row of `uri` (one of the restore's own); a row gone already is fine. **Contract:** only a hidden
    /// row of this app is ever deleted. A row that is shown (published, a file the user can see) or another app's is refused
    /// with an error and stays, as Android's `AndroidRestorePhone.delete` does: Clear and Stop using pass the addresses of
    /// restored files too.
    fn delete(&self, uri: String) -> Result<(), PortError> {
        let _ = uri;
        Ok(())
    }
    /// At the start of a run: hidden rows the restore made and never saved, provably such orphans only. Removes nothing by
    /// default; an error decides nothing.
    fn sweep_untracked(&self, tracked: Vec<String>, waiting: Vec<crate::entry::CloudEntry>) {
        let _ = (tracked, waiting);
    }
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
