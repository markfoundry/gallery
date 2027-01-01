//! The engine's ports (`gcb_engine::ports`, docs/RUST_CORE.md section 3) as UniFFI foreign traits, so the Kotlin app (and
//! later Swift) implements them: one `XPort` trait a port, records and enums that mirror the engine's field for field (with
//! `From` both ways), and the adapter `ForeignX(Arc<dyn XPort>)` that is the engine's `X`. The engine's outcome enums
//! (`CloudError`, `CloudWhy`, `BackupEnd`, ...) are mirrored for the facade calls that return them, and the run's `Cancel`
//! is an object the host keeps and presses from any thread. So are the parts a backup run and a library visit take besides
//! the ports: the run's control and notes, the private-folder rule, and the process's one run flag (`RunGuard`, `run_idle`).
//!
//! Not mirrored, as a host never implements them: `Door` and `BucketDoors` (the engine's gateway over `TransportsPort`) and
//! `ShareDoor` (the engine's share gateway over the `TransportPort` that `ShareDoorsPort` opens).
//!
//! Rules at this boundary, as in the rest of the crate: sizes, offsets, lengths and times are `i64` (Kotlin `Long`); a
//! negative one from the host reads as 0 and an engine value past `i64::MAX` crosses as `i64::MAX`. Counts and picture
//! sizes are `i32`, the same way. An error a host method declares is a typed variant; an exception of another kind is
//! `HostError::Failed` or `NetworkError::Unreachable`. A port method without a `Result` must not throw: UniFFI ends it
//! with a panic of the facade call it came from (Kotlin `InternalException` with build-libs.sh's unwind).

use crate::Field;
use gcb_engine::cancel::Cancel as EngineCancel;
use gcb_engine::ports as p;
use std::sync::Arc;

/// The engine's types under one name, for the conversion macros.
mod engine {
    pub use gcb_engine::backup::engine::Progress;
    pub use gcb_engine::destination::Destination;
    pub use gcb_engine::entry::{CloudEntry, Fingerprint};
    pub use gcb_engine::ports::*;
}

fn same<T>(v: T) -> T {
    v
}

fn long(v: u64) -> i64 {
    i64::try_from(v).unwrap_or(i64::MAX)
}

fn size(v: i64) -> u64 {
    u64::try_from(v).unwrap_or(0)
}

fn int(v: u32) -> i32 {
    i32::try_from(v).unwrap_or(i32::MAX)
}

fn count(v: i32) -> u32 {
    u32::try_from(v).unwrap_or(0)
}

fn fields(headers: Vec<p::Header>) -> Vec<Field> {
    headers.into_iter().map(|h| Field { name: h.name, value: h.value }).collect()
}

fn headers(fields: Vec<Field>) -> Vec<p::Header> {
    fields.into_iter().map(|f| p::Header { name: f.name, value: f.value }).collect()
}

fn each<A, B: From<A>>(v: Vec<A>) -> Vec<B> {
    v.into_iter().map(B::from).collect()
}

/// A record of the engine mirrored field for field: `field: Type = to_engine / to_mirror`.
macro_rules! record {
    ($(#[$attr:meta])* $name:ident ~ $engine:ident { $($(#[$fattr:meta])* $field:ident: $ty:ty = $into:ident / $back:ident),* $(,)? }) => {
        $(#[$attr])*
        #[derive(Clone, PartialEq, Eq)]
        #[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
        pub struct $name {
            $($(#[$fattr])* pub $field: $ty),*
        }

        impl From<$name> for engine::$engine {
            fn from(v: $name) -> engine::$engine {
                engine::$engine { $($field: $into(v.$field)),* }
            }
        }

        impl From<engine::$engine> for $name {
            fn from(v: engine::$engine) -> $name {
                $name { $($field: $back(v.$field)),* }
            }
        }
    };
}

/// A plain enum of the engine mirrored variant for variant, with `From` both ways.
macro_rules! mirror {
    ($(#[$attr:meta])* $name:ident ~ $engine:path { $($v:ident),* $(,)? }) => {
        $(#[$attr])*
        #[derive(Debug, Clone, Copy, PartialEq, Eq)]
        #[cfg_attr(feature = "uniffi", derive(uniffi::Enum))]
        pub enum $name { $($v),* }

        impl From<$engine> for $name {
            fn from(e: $engine) -> $name {
                match e { $(<$engine>::$v => $name::$v),* }
            }
        }

        impl From<$name> for $engine {
            fn from(e: $name) -> $engine {
                match e { $($name::$v => <$engine>::$v),* }
            }
        }
    };
}

// --------------------------------------------------------------------------------------------------------- the stop

/// The stop a host presses (the Stop button, Back, the system's time limit): every call of the run it was given to ends,
/// and every door it watches is cancelled at once. One per run, visit or setup attempt.
#[cfg_attr(feature = "uniffi", derive(uniffi::Object))]
pub struct Cancel(Arc<EngineCancel>);

impl core::fmt::Debug for Cancel {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        write!(f, "Cancel({})", self.0.is_cancelled())
    }
}

#[cfg_attr(feature = "uniffi", uniffi::export)]
impl Cancel {
    #[cfg_attr(feature = "uniffi", uniffi::constructor)]
    pub fn new() -> Arc<Self> {
        Arc::new(Cancel(EngineCancel::new()))
    }

    /// Stops the run: from any thread, at once.
    pub fn cancel(&self) {
        self.0.cancel();
    }

    pub fn is_cancelled(&self) -> bool {
        self.0.is_cancelled()
    }
}

impl Cancel {
    /// The same stop as the engine sees it.
    pub fn engine(&self) -> Arc<EngineCancel> {
        self.0.clone()
    }

    /// The engine's stop, handed to the host (a `ClockPort` wait returns early when it fires).
    pub fn of(cancel: Arc<EngineCancel>) -> Arc<Cancel> {
        Arc::new(Cancel(cancel))
    }
}

// --------------------------------------------------------------------------------------------------------- errors

/// Kotlin `PortError`: why a host port failed, without a word of what it was working on.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Error))]
pub enum HostError {
    /// The device has no room (for the phone's library: Kotlin `PhoneFull`).
    Full,
    /// The thing is gone (a file deleted under us, a key the Keystore lost).
    Gone,
    /// Anything else; `what` is a fixed word of the host's, never a path.
    Failed { what: String },
    /// Photo-location access was taken back: `PhoneSidePort::hash` of the original view only.
    NoLocationAccess,
}

impl core::fmt::Display for HostError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        write!(f, "{self:?}")
    }
}

impl std::error::Error for HostError {}

#[cfg(feature = "uniffi")]
impl From<uniffi::UnexpectedUniFFICallbackError> for HostError {
    fn from(_: uniffi::UnexpectedUniFFICallbackError) -> HostError {
        HostError::Failed { what: "host".to_owned() }
    }
}

impl From<HostError> for p::PortError {
    fn from(e: HostError) -> p::PortError {
        match e {
            HostError::Full => p::PortError::Full,
            HostError::Gone => p::PortError::Gone,
            HostError::Failed { what } => p::PortError::Failed { what },
            HostError::NoLocationAccess => p::PortError::NoLocationAccess,
        }
    }
}

impl From<p::PortError> for HostError {
    fn from(e: p::PortError) -> HostError {
        match e {
            p::PortError::Full => HostError::Full,
            p::PortError::Gone => HostError::Gone,
            p::PortError::Failed { what } => HostError::Failed { what },
            p::PortError::NoLocationAccess => HostError::NoLocationAccess,
        }
    }
}

/// Kotlin `NetError` and `RequestStopped`: why a request got no answer to read.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Error))]
pub enum NetworkError {
    ConsentRequired,
    BadUrl,
    InsecureUrl,
    HostNotAllowed,
    TooManyRedirects,
    HttpStatus { code: u16 },
    BadRequestHeader { header: String },
    BadAnswer { what: String },
    /// Offline, a timeout, a reset, a certificate that did not check out.
    Unreachable,
    /// The certificate is not valid at the phone's date.
    CertificateDates,
    /// The caller's own stop (`Cancel`, `cancel_all`): never retried, never counted against the bucket.
    Stopped,
}

impl core::fmt::Display for NetworkError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        write!(f, "{self:?}")
    }
}

impl std::error::Error for NetworkError {}

#[cfg(feature = "uniffi")]
impl From<uniffi::UnexpectedUniFFICallbackError> for NetworkError {
    /// An exception the network code did not declare is a connection that broke (Kotlin's transport wraps every
    /// `IOException` the same way).
    fn from(_: uniffi::UnexpectedUniFFICallbackError) -> NetworkError {
        NetworkError::Unreachable
    }
}

impl From<NetworkError> for p::NetError {
    fn from(e: NetworkError) -> p::NetError {
        match e {
            NetworkError::ConsentRequired => p::NetError::ConsentRequired,
            NetworkError::BadUrl => p::NetError::BadUrl,
            NetworkError::InsecureUrl => p::NetError::InsecureUrl,
            NetworkError::HostNotAllowed => p::NetError::HostNotAllowed,
            NetworkError::TooManyRedirects => p::NetError::TooManyRedirects,
            NetworkError::HttpStatus { code } => p::NetError::HttpStatus { code },
            NetworkError::BadRequestHeader { header } => p::NetError::BadRequestHeader { header },
            NetworkError::BadAnswer { what } => p::NetError::BadAnswer { what },
            NetworkError::Unreachable => p::NetError::Unreachable,
            NetworkError::CertificateDates => p::NetError::CertificateDates,
            NetworkError::Stopped => p::NetError::Stopped,
        }
    }
}

impl From<p::NetError> for NetworkError {
    fn from(e: p::NetError) -> NetworkError {
        match e {
            p::NetError::ConsentRequired => NetworkError::ConsentRequired,
            p::NetError::BadUrl => NetworkError::BadUrl,
            p::NetError::InsecureUrl => NetworkError::InsecureUrl,
            p::NetError::HostNotAllowed => NetworkError::HostNotAllowed,
            p::NetError::TooManyRedirects => NetworkError::TooManyRedirects,
            p::NetError::HttpStatus { code } => NetworkError::HttpStatus { code },
            p::NetError::BadRequestHeader { header } => NetworkError::BadRequestHeader { header },
            p::NetError::BadAnswer { what } => NetworkError::BadAnswer { what },
            p::NetError::Unreachable => NetworkError::Unreachable,
            p::NetError::CertificateDates => NetworkError::CertificateDates,
            p::NetError::Stopped => NetworkError::Stopped,
        }
    }
}

mirror!(
    /// Kotlin `CloudWhy`: why the cloud destination cannot be used now; the page names it.
    CloudWhy ~ gcb_engine::error::CloudWhy {
        WrongKey, NoBucket, NoConnection, NotAllowed, Full, WrongEndpoint, WrongCode, NewerFormat, NoSecrets, BadFolder, Clock,
        BadRepository, UnverifiableEtag,
    }
);

/// What a bucket call ended in (the engine's `CloudError`): for facade calls that return one.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Error))]
pub enum BucketError {
    /// The destination cannot be used: the run or the page ends with `why`.
    Unavailable { why: CloudWhy },
    /// A call that may work if tried again later (the tries are used up).
    Transient { net: NetworkError },
    Missing,
    /// The bucket said no to this one call.
    Refused { status: u16, code: Option<String> },
    TooLarge,
    /// The answer broke a rule of S3 or of the format.
    BadAnswer { what: String },
    Stopped,
    /// The format layer refused the bytes.
    Format { why: String },
}

impl core::fmt::Display for BucketError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        write!(f, "{self:?}")
    }
}

impl std::error::Error for BucketError {}

impl From<gcb_engine::error::CloudError> for BucketError {
    fn from(e: gcb_engine::error::CloudError) -> BucketError {
        use gcb_engine::error::CloudError as E;
        match e {
            E::Unavailable(why) => BucketError::Unavailable { why: why.into() },
            E::Transient(net) => BucketError::Transient { net: net.into() },
            E::Missing => BucketError::Missing,
            E::Refused { status, code } => BucketError::Refused { status, code },
            E::TooLarge => BucketError::TooLarge,
            E::BadAnswer(what) => BucketError::BadAnswer { what: what.to_owned() },
            E::Stopped => BucketError::Stopped,
            E::Format(e) => BucketError::Format { why: e.to_string() },
        }
    }
}

/// How a backup run ended (Kotlin `BackupEnd`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Enum))]
pub enum BackupEnd {
    Complete,
    Stopped,
    Refused { needed: i64, free: i64 },
    DriveFull,
    Unavailable,
    NoAccess,
    Held,
    PhoneFull,
    ReadOnly,
    NoLibraryAccess,
    Cloud { why: CloudWhy },
}

impl From<gcb_engine::error::BackupEnd> for BackupEnd {
    fn from(e: gcb_engine::error::BackupEnd) -> BackupEnd {
        use gcb_engine::error::BackupEnd as E;
        match e {
            E::Complete => BackupEnd::Complete,
            E::Stopped => BackupEnd::Stopped,
            E::Refused { needed, free } => BackupEnd::Refused { needed: long(needed), free: long(free) },
            E::DriveFull => BackupEnd::DriveFull,
            E::Unavailable => BackupEnd::Unavailable,
            E::NoAccess => BackupEnd::NoAccess,
            E::Held => BackupEnd::Held,
            E::PhoneFull => BackupEnd::PhoneFull,
            E::ReadOnly => BackupEnd::ReadOnly,
            E::NoLibraryAccess => BackupEnd::NoLibraryAccess,
            E::Cloud(why) => BackupEnd::Cloud { why: why.into() },
        }
    }
}

mirror!(
    /// Why a thumbnail, an original or a video chunk cannot be shown (Kotlin `OpenWhy`).
    OpenWhy ~ gcb_engine::error::OpenWhy { Damaged, Missing, NoRoom, Offline, NeedsMetered, Unreachable, BadAnswers, Refused, Closed }
);
mirror!(
    /// Why one restore item did not land (Kotlin `RestoreWhy`, its four values in its order). `DeletedFromBackup`: deleted
    /// from the backup on purpose, on this or another device; never tried again.
    RestoreWhy ~ gcb_engine::error::RestoreWhy { Damaged, Missing, DeletedFromBackup, NotWritten }
);
mirror!(
    /// Why a restore cannot start (Kotlin `RestoreRefusal`).
    RestoreRefusal ~ gcb_engine::error::RestoreRefusal { PartialAccess, NoLocationAccess, NoRoom, BackupRunning, RestoreRunning }
);
mirror!(
    /// Where a restore queue stands (Kotlin `RestoreStatus`, every value).
    RestoreStatus ~ gcb_engine::error::RestoreStatus {
        Idle, Going, PausedNetwork, PausedSystem, PausedBackup, CannotTell, NoRoom, Stopped, Refused, BadAnswers, Done,
    }
);
mirror!(
    /// Which network a restore may use (Kotlin `RestoreNetwork`).
    RestoreNetwork ~ gcb_engine::error::RestoreNetwork { Offline, NeedsUnmetered }
);
mirror!(
    /// The HTTP method of a bucket or share request.
    HttpMethod ~ p::Method { Get, Head, Put, Post, Delete }
);
mirror!(
    /// How the phone is connected now (Kotlin `library.Link`).
    Link ~ p::Link { Offline, Metered, Unmetered }
);
mirror!(
    /// Which bytes of a row are hashed: as stored, or as the phone shows them with location removed (Kotlin `View`).
    PhoneView ~ p::View { Original, Redacted }
);

// --------------------------------------------------------------------------------------------------------- the network

/// One plain HTTPS request, already signed by the engine's gateway (Kotlin `BucketRequest`). The transport sends `Host`
/// from the address, follows no redirect and adds no header but what its HTTP stack must.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct BucketRequest {
    pub method: HttpMethod,
    pub url: String,
    pub headers: Vec<Field>,
    pub body: Option<Vec<u8>>,
    /// `Some(n)` on a ranged or capped read (one byte past what the engine takes): the transport stops reading the body at
    /// `n` bytes, closes that connection and answers `Ok` with at most `n` bytes. It never fails on a body's length: the
    /// engine's own checks need the byte past (a body too large, a server that ignored `Range`). `None`: the whole body.
    pub max_body: Option<i64>,
}

/// One answer (Kotlin `HttpResponse`): `body` only for a 2xx, otherwise at most 4 KiB of the error text in `error_body`.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct BucketAnswer {
    pub status: u16,
    pub headers: Vec<Field>,
    pub body: Vec<u8>,
    pub error_body: Vec<u8>,
}

impl From<p::HttpRequest> for BucketRequest {
    fn from(r: p::HttpRequest) -> BucketRequest {
        BucketRequest { method: r.method.into(), url: r.url, headers: fields(r.headers), body: r.body, max_body: r.max_body.map(long) }
    }
}

impl From<BucketRequest> for p::HttpRequest {
    fn from(r: BucketRequest) -> p::HttpRequest {
        p::HttpRequest { method: r.method.into(), url: r.url, headers: headers(r.headers), body: r.body, max_body: r.max_body.map(size) }
    }
}

impl From<BucketAnswer> for p::Response {
    fn from(a: BucketAnswer) -> p::Response {
        p::Response { status: a.status, headers: headers(a.headers), body: a.body, error_body: a.error_body }
    }
}

impl From<p::Response> for BucketAnswer {
    fn from(r: p::Response) -> BucketAnswer {
        BucketAnswer { status: r.status, headers: fields(r.headers), body: r.body, error_body: r.error_body }
    }
}

/// The host's network (on Android the app's `net/` code): the only code that opens a socket.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait TransportPort: Send + Sync {
    fn send(&self, request: BucketRequest) -> Result<BucketAnswer, NetworkError>;
    /// Closes every connection this transport has open and refuses new ones (`NetworkError::Stopped`).
    fn cancel_all(&self);
}

pub struct ForeignTransport(pub Arc<dyn TransportPort>);

impl p::Transport for ForeignTransport {
    fn send(&self, request: p::HttpRequest) -> Result<p::Response, p::NetError> {
        self.0.send(request.into()).map(Into::into).map_err(Into::into)
    }

    fn cancel_all(&self) {
        self.0.cancel_all();
    }
}

/// A new transport for each bucket door, so a door's cancel closes only its own client's connections. Not named `open`:
/// UniFFI 0.33's Swift header quotes that keyword (`` `open` ``) inside a C struct, which does not compile.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait TransportsPort: Send + Sync {
    fn open_transport(&self) -> Arc<dyn TransportPort>;
}

pub struct ForeignTransports(pub Arc<dyn TransportsPort>);

impl p::Transports for ForeignTransports {
    fn open(&self) -> Arc<dyn p::Transport> {
        Arc::new(ForeignTransport(self.0.open_transport()))
    }
}

/// Whether the user allowed this host and bucket: asked before every request.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait ConsentPort: Send + Sync {
    fn allows(&self, host: String, bucket: String) -> bool;
}

pub struct ForeignConsent(pub Arc<dyn ConsentPort>);

impl p::Consent for ForeignConsent {
    fn allows(&self, host: String, bucket: String) -> bool {
        self.0.allows(host, bucket)
    }
}

/// A new connection to the owner's share service per operation, the host's socket only: the engine's share gateway puts
/// the consent, the owner calls and the owner claim in front of it. `None`: not a service the host may reach.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait ShareDoorsPort: Send + Sync {
    /// Not `open`, as [`TransportsPort::open_transport`] says.
    fn open_door(&self, host: String) -> Option<Arc<dyn TransportPort>>;
}

pub struct ForeignShareDoors(pub Arc<dyn ShareDoorsPort>);

impl p::ShareDoors for ForeignShareDoors {
    fn open(&self, host: String) -> Option<Arc<dyn p::Transport>> {
        self.0.open_door(host).map(|t| Arc::new(ForeignTransport(t)) as Arc<dyn p::Transport>)
    }
}

record!(
    /// What the share service answered.
    #[derive(Debug)]
    ShareAnswer ~ ShareAnswer { status: u16 = same / same, body: Vec<u8> = same / same }
);

record!(
    /// A bucket folder (Kotlin `Destination`). Its `Debug` names no part of the place, as the engine's.
    Destination ~ Destination { host: String = same / same, bucket: String = same / same, prefix: String = same / same, region: String = same / same }
);

impl core::fmt::Debug for Destination {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("Destination")
    }
}

/// Where the backup lives now, read each time it is needed.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait PlacesPort: Send + Sync {
    fn destination(&self) -> Option<Destination>;
}

pub struct ForeignPlaces(pub Arc<dyn PlacesPort>);

impl p::Places for ForeignPlaces {
    fn destination(&self) -> Option<engine::Destination> {
        self.0.destination().map(Into::into)
    }
}

// --------------------------------------------------------------------------------------------------------- time, chance, log

/// Wall time and waiting: a wait is the host's, so a back-off costs a test nothing.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait ClockPort: Send + Sync {
    fn now_ms(&self) -> i64;
    /// Milliseconds on a clock that only goes forward and keeps counting while the device sleeps (on Android
    /// `SystemClock.elapsedRealtime`): the bucket's own time is its last `Date` plus the time since on this clock. Never throws.
    fn elapsed_ms(&self) -> i64;
    /// Waits `ms` or until `cancel` fires; false when it was cancelled.
    fn sleep_ms(&self, ms: i64, cancel: Arc<Cancel>) -> bool;
}

pub struct ForeignClock(pub Arc<dyn ClockPort>);

impl p::Clock for ForeignClock {
    fn now_ms(&self) -> i64 {
        self.0.now_ms()
    }

    fn elapsed_ms(&self) -> i64 {
        self.0.elapsed_ms()
    }

    fn sleep_ms(&self, ms: u64, cancel: Arc<EngineCancel>) -> bool {
        self.0.sleep_ms(long(ms), Cancel::of(cancel))
    }
}

/// Random bytes: salts, codes, keys, upload order.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait RngPort: Send + Sync {
    fn bytes(&self, len: u32) -> Result<Vec<u8>, HostError>;
}

pub struct ForeignRng(pub Arc<dyn RngPort>);

impl p::Rng for ForeignRng {
    fn bytes(&self, len: u32) -> Result<Vec<u8>, p::PortError> {
        self.0.bytes(len).map_err(Into::into)
    }
}

/// Where log lines go (Kotlin `CoreLog`): ids, counts and kinds only.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait LogPort: Send + Sync {
    fn d(&self, tag: String, message: String);
    fn i(&self, tag: String, message: String);
    fn w(&self, tag: String, message: String);
}

pub struct ForeignLog(pub Arc<dyn LogPort>);

impl p::Log for ForeignLog {
    fn d(&self, tag: String, message: String) {
        self.0.d(tag, message);
    }

    fn i(&self, tag: String, message: String) {
        self.0.i(tag, message);
    }

    fn w(&self, tag: String, message: String) {
        self.0.w(tag, message);
    }
}

// --------------------------------------------------------------------------------------------------------- files

record!(
    /// A name in a store and what the cache sweeps need of it.
    #[derive(Debug)]
    StoreEntry ~ StoreEntry { name: String = same / same, size: i64 = size / long, modified_ms: i64 = same / same }
);

/// Named files in one folder of the device (Kotlin `Host.keep` or `Host.cache`): names flat or `dir/name`; `replace` is
/// atomic and durable; `append` writes one call whole or not at all, durably.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait StorePort: Send + Sync {
    fn read(&self, name: String) -> Result<Option<Vec<u8>>, HostError>;
    fn read_range(&self, name: String, offset: i64, len: i64) -> Result<Option<Vec<u8>>, HostError>;
    /// **Contract:** `name` holds `bytes` whole, atomically and durably once this answers (written beside, synced, then
    /// renamed over): a crash after it leaves the new bytes, before it the old ones, never a mix. The restore queue relies on it.
    fn replace(&self, name: String, bytes: Vec<u8>) -> Result<(), HostError>;
    /// **Contract:** one call is added whole or not at all, and is durable once this answers, as `replace` is (written, then
    /// synced to the disk before the answer). The restore queue's steps and the journal rely on it.
    fn append(&self, name: String, bytes: Vec<u8>) -> Result<(), HostError>;
    /// A name that is not there is no error.
    fn delete(&self, name: String) -> Result<(), HostError>;
    fn list(&self, prefix: String) -> Result<Vec<StoreEntry>, HostError>;
    fn touch(&self, name: String) -> Result<(), HostError>;
    fn free_bytes(&self) -> i64;
    fn locate(&self, name: String) -> Option<String>;
}

pub struct ForeignStore(pub Arc<dyn StorePort>);

impl p::Store for ForeignStore {
    fn read(&self, name: String) -> Result<Option<Vec<u8>>, p::PortError> {
        self.0.read(name).map_err(Into::into)
    }

    fn read_range(&self, name: String, offset: u64, len: u64) -> Result<Option<Vec<u8>>, p::PortError> {
        self.0.read_range(name, long(offset), long(len)).map_err(Into::into)
    }

    fn replace(&self, name: String, bytes: Vec<u8>) -> Result<(), p::PortError> {
        self.0.replace(name, bytes).map_err(Into::into)
    }

    fn append(&self, name: String, bytes: Vec<u8>) -> Result<(), p::PortError> {
        self.0.append(name, bytes).map_err(Into::into)
    }

    fn delete(&self, name: String) -> Result<(), p::PortError> {
        self.0.delete(name).map_err(Into::into)
    }

    fn list(&self, prefix: String) -> Result<Vec<p::StoreEntry>, p::PortError> {
        Ok(each(self.0.list(prefix)?))
    }

    fn touch(&self, name: String) -> Result<(), p::PortError> {
        self.0.touch(name).map_err(Into::into)
    }

    fn free_bytes(&self) -> u64 {
        size(self.0.free_bytes())
    }

    fn locate(&self, name: String) -> Option<String> {
        self.0.locate(name)
    }
}

/// The host's device key (an Android Keystore key without user authentication).
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait SecretWrapPort: Send + Sync {
    fn seal(&self, plain: Vec<u8>, ad: Vec<u8>) -> Result<Vec<u8>, HostError>;
    /// The engine's `open`: `HostError::Gone` when the key is gone, `Failed` when the bytes changed. Not `open`, as
    /// [`TransportsPort::open_transport`] says.
    fn unseal(&self, sealed: Vec<u8>, ad: Vec<u8>) -> Result<Vec<u8>, HostError>;
}

pub struct ForeignSecretWrap(pub Arc<dyn SecretWrapPort>);

impl p::SecretWrap for ForeignSecretWrap {
    fn seal(&self, plain: Vec<u8>, ad: Vec<u8>) -> Result<Vec<u8>, p::PortError> {
        self.0.seal(plain, ad).map_err(Into::into)
    }

    fn open(&self, sealed: Vec<u8>, ad: Vec<u8>) -> Result<Vec<u8>, p::PortError> {
        self.0.unseal(sealed, ad).map_err(Into::into)
    }
}

// --------------------------------------------------------------------------------------------------------- the phone's files

record!(
    /// A file of the phone's library a backup copies (Kotlin `domain.BackupSource`).
    #[derive(Debug)]
    BackupSource ~ BackupSource {
        key: String = same / same,
        name: String = same / same,
        relative_path: String = same / same,
        size_bytes: i64 = size / long,
        modified_ms: i64 = same / same,
        taken_ms: i64 = same / same,
        mime: String = same / same,
        width: i32 = count / int,
        height: i32 = count / int,
        /// The host's own address of it (a content URI), passed back to `SourceReaderPort` as it is.
        uri: String = same / same,
        /// The library row's id (Kotlin `mediaId`).
        media_id: i64 = same / same,
        /// The row is in the Files table, not Images or Video (Kotlin `untyped`).
        untyped: bool = same / same,
    }
);

record!(
    #[derive(Debug)]
    FileStat ~ FileStat { size_bytes: i64 = size / long, modified_ms: i64 = same / same, generation: i64 = same / same }
);

/// Reads the phone's files for a backup, by range: at most `len` bytes from `offset`, empty at the end, `None` when gone.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait SourceReaderPort: Send + Sync {
    fn read(&self, source: BackupSource, offset: i64, len: i64) -> Result<Option<Vec<u8>>, HostError>;
    fn stat(&self, source: BackupSource) -> Option<FileStat>;
}

pub struct ForeignSourceReader(pub Arc<dyn SourceReaderPort>);

impl p::SourceReader for ForeignSourceReader {
    fn read(&self, source: p::BackupSource, offset: u64, len: u64) -> Result<Option<Vec<u8>>, p::PortError> {
        self.0.read(source.into(), long(offset), long(len)).map_err(Into::into)
    }

    fn stat(&self, source: p::BackupSource) -> Option<p::FileStat> {
        self.0.stat(source.into()).map(Into::into)
    }
}

/// The thumbnail a backup uploads beside an original: JPEG bytes, `None` when there is none.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait ThumbnailMakerPort: Send + Sync {
    fn thumbnail(&self, source: BackupSource) -> Option<Vec<u8>>;
}

pub struct ForeignThumbnailMaker(pub Arc<dyn ThumbnailMakerPort>);

impl p::ThumbnailMaker for ForeignThumbnailMaker {
    fn thumbnail(&self, source: p::BackupSource) -> Option<Vec<u8>> {
        self.0.thumbnail(source.into())
    }
}

// --------------------------------------------------------------------------------------------------------- the ledger

record!(
    /// One file the ledger knows is at the destination (Kotlin `domain.BackupRecord`).
    #[derive(Debug)]
    BackupRecord ~ BackupRecord {
        key: String = same / same,
        size_bytes: i64 = size / long,
        modified_ms: i64 = same / same,
        dest_path: String = same / same,
        at_ms: i64 = same / same,
        /// The SHA-256 (lower-case hex) of the bytes this phone's own upload sealed, and only when the bucket vouched for them;
        /// `None` for a file found already there, a duplicate and a row a restore wrote.
        sha256: Option<String> = same / same,
        /// The bucket's own tag of the object that upload stored, as the bucket wrote it; kept and dropped with `sha256`.
        copy_tag: Option<String> = same / same,
    }
);

record!(
    /// A file whose copy was deleted from the backup on purpose (Kotlin `domain.BackupRemoved`): what it was on this phone,
    /// the object that held it, the time of the tombstone that deleted it, and the owner's "Back up again".
    #[derive(Debug)]
    BackupRemoved ~ BackupRemoved {
        key: String = same / same,
        size_bytes: i64 = size / long,
        modified_ms: i64 = same / same,
        dest_path: String = same / same,
        at_ms: i64 = same / same,
        again: bool = same / same,
    }
);

record!(
    #[derive(Debug)]
    BackupSkip ~ BackupSkip {
        key: String = same / same,
        size_bytes: i64 = size / long,
        modified_ms: i64 = same / same,
        reason: String = same / same,
        at_ms: i64 = same / same,
    }
);

record!(
    #[derive(Debug)]
    BackupRun ~ BackupRun {
        finished_ms: i64 = same / same,
        copied: i32 = count / int,
        bytes: i64 = size / long,
        failed: i32 = count / int,
        complete: bool = same / same,
    }
);

/// What was backed up from this phone, per destination (Kotlin `BackupLedger`); `target` is the destination's target id.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait LedgerPort: Send + Sync {
    fn records(&self, target: String) -> Vec<BackupRecord>;
    fn record(&self, target: String, record: BackupRecord) -> Result<(), HostError>;
    fn last_run(&self, target: String) -> Option<BackupRun>;
    fn set_last_run(&self, target: String, run: BackupRun);
    fn skipped(&self, target: String) -> Vec<BackupSkip>;
    fn skip(&self, target: String, skip: BackupSkip);
    /// The run's finish as the engine encoded it: the host keeps the bytes as they are.
    fn last_finish(&self, target: String) -> Option<Vec<u8>>;
    fn set_finish(&self, target: String, finish: Vec<u8>);
    fn mark_finish_shown(&self, target: String, at_ms: i64);
    fn has_room(&self) -> bool;
    fn clear(&self, target: String);
    fn forget(&self, target: String, key: String);
    /// The files whose copy was deleted from the backup on purpose (Kotlin `removed`), never among `records`. As the other
    /// reads, it must fail rather than read empty: an empty answer would let a deleted file be uploaded again.
    fn removed(&self, target: String) -> Vec<BackupRemoved>;
    /// Every row of `records` whose place is `dest` becomes a `removed` row with the tombstone's time, in one step; how many
    /// moved. `HostError::Full` is Kotlin's `LedgerFull`.
    fn mark_removed(&self, target: String, dest: String, at_ms: i64) -> Result<i32, HostError>;
    /// A file with no row of its own whose object was deleted from the backup: kept as removed, so no run uploads it.
    fn record_removed(&self, target: String, removed: BackupRemoved) -> Result<(), HostError>;
    /// The `removed` rows whose place is `dest` are copied files again, in one step; how many rows left `removed`.
    fn unremove(&self, target: String, dest: String) -> Result<i32, HostError>;
}

pub struct ForeignLedger(pub Arc<dyn LedgerPort>);

impl p::Ledger for ForeignLedger {
    fn records(&self, target: String) -> Vec<p::BackupRecord> {
        each(self.0.records(target))
    }

    fn record(&self, target: String, record: p::BackupRecord) -> Result<(), p::PortError> {
        self.0.record(target, record.into()).map_err(Into::into)
    }

    fn last_run(&self, target: String) -> Option<p::BackupRun> {
        self.0.last_run(target).map(Into::into)
    }

    fn set_last_run(&self, target: String, run: p::BackupRun) {
        self.0.set_last_run(target, run.into());
    }

    fn skipped(&self, target: String) -> Vec<p::BackupSkip> {
        each(self.0.skipped(target))
    }

    fn skip(&self, target: String, skip: p::BackupSkip) {
        self.0.skip(target, skip.into());
    }

    fn last_finish(&self, target: String) -> Option<Vec<u8>> {
        self.0.last_finish(target)
    }

    fn set_finish(&self, target: String, finish: Vec<u8>) {
        self.0.set_finish(target, finish);
    }

    fn mark_finish_shown(&self, target: String, at_ms: i64) {
        self.0.mark_finish_shown(target, at_ms);
    }

    fn has_room(&self) -> bool {
        self.0.has_room()
    }

    fn clear(&self, target: String) {
        self.0.clear(target);
    }

    fn forget(&self, target: String, key: String) {
        self.0.forget(target, key);
    }

    fn removed(&self, target: String) -> Vec<p::BackupRemoved> {
        each(self.0.removed(target))
    }

    fn mark_removed(&self, target: String, dest: String, at_ms: i64) -> Result<u32, p::PortError> {
        Ok(count(self.0.mark_removed(target, dest, at_ms)?))
    }

    fn record_removed(&self, target: String, removed: p::BackupRemoved) -> Result<(), p::PortError> {
        self.0.record_removed(target, removed.into()).map_err(Into::into)
    }

    fn unremove(&self, target: String, dest: String) -> Result<u32, p::PortError> {
        Ok(count(self.0.unremove(target, dest)?))
    }
}

// --------------------------------------------------------------------------------------------------------- the phone (restore)

record!(
    /// A file's entry in the index (the engine's `CloudEntry`), as a restore creates a row for it.
    #[derive(Debug)]
    CloudEntry ~ CloudEntry {
        id: String = same / same,
        name: String = same / same,
        folder: String = same / same,
        mime: String = same / same,
        size: i64 = size / long,
        modified_ms: i64 = same / same,
        taken_ms: i64 = same / same,
        width: i32 = same / same,
        height: i32 = same / same,
        private_folder: bool = same / same,
        sha256: Option<String> = same / same,
        thumbnail: bool = same / same,
        at_ms: i64 = same / same,
        rebuilt: bool = same / same,
    }
);

record!(
    /// The size and SHA-256 (hex) of some bytes.
    #[derive(Debug)]
    Fingerprint ~ Fingerprint { size: i64 = size / long, sha256: String = same / same }
);

record!(
    /// A row of the phone's media library (Kotlin `restore.PhoneRow`). `generation` is GENERATION_MODIFIED: a row read twice
    /// the same was not written between.
    #[derive(Debug)]
    PhoneRow ~ PhoneRow {
        media_id: i64 = same / same,
        relative_path: String = same / same,
        name: String = same / same,
        size_bytes: i64 = size / long,
        modified_ms: i64 = same / same,
        generation: i64 = same / same,
        taken_ms: i64 = same / same,
        trashed: bool = same / same,
        video: bool = same / same,
        untyped: bool = same / same,
    }
);

record!(
    #[derive(Debug)]
    PublishedRow ~ PublishedRow {
        media_id: i64 = same / same,
        relative_path: String = same / same,
        name: String = same / same,
        size_bytes: i64 = size / long,
        modified_ms: i64 = same / same,
        key: String = same / same,
    }
);

/// A restored file's row as it stands (Kotlin `RowState`).
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Enum))]
pub enum RowState {
    Gone,
    Pending { length: i64 },
    Published { row: PublishedRow },
}

impl From<RowState> for p::RowState {
    fn from(s: RowState) -> p::RowState {
        match s {
            RowState::Gone => p::RowState::Gone,
            RowState::Pending { length } => p::RowState::Pending { length: size(length) },
            RowState::Published { row } => p::RowState::Published { row: row.into() },
        }
    }
}

impl From<p::RowState> for RowState {
    fn from(s: p::RowState) -> RowState {
        match s {
            p::RowState::Gone => RowState::Gone,
            p::RowState::Pending { length } => RowState::Pending { length: long(length) },
            p::RowState::Published { row } => RowState::Published { row: row.into() },
        }
    }
}

/// The phone's media library for a library visit and a restore (Kotlin `restore.PhoneSide`). Every query answers for the
/// library as it is now; an error is never taken for "not there". A hidden pending row's file (Kotlin `PendingFile`) is
/// reached by its address between `open_pending` and `close_pending`, and the host keeps its own handle. A host that only
/// shows the library answers the writing half with `HostError::Gone` (the engine's defaults); `HostError::Full` is
/// Kotlin's `PhoneFull`.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait PhoneSidePort: Send + Sync {
    /// Every item is visible to the app (not Android 14's partial photo access).
    fn sees_everything(&self) -> bool;
    /// ACCESS_MEDIA_LOCATION is granted, so `hash` of `PhoneView::Original` reads a photo as the camera saved it.
    fn reads_originals(&self) -> bool;
    /// Every library item a backup could take, keyed exactly as a backup keys it.
    fn library(&self) -> Result<Vec<BackupSource>, HostError>;
    /// Every row of exactly `size_bytes`, in Trash or not.
    fn same_size(&self, size_bytes: i64) -> Result<Vec<PhoneRow>, HostError>;
    /// The row of `row`'s item now, `None` when it has none any more.
    fn row(&self, row: PhoneRow) -> Result<Option<PhoneRow>, HostError>;
    /// The size and SHA-256 of the row's bytes as `view` shows them; `HostError::NoLocationAccess` when the original is
    /// refused.
    fn hash(&self, row: PhoneRow, view: PhoneView) -> Result<Fingerprint, HostError>;
    /// Free bytes where restored files go now.
    fn free_bytes(&self) -> i64;
    /// A new hidden pending row for `entry`, its address returned (saved before a byte is written, never logged).
    fn create(&self, entry: CloudEntry) -> Result<String, HostError>;
    /// What the row of `uri` is now.
    fn look(&self, uri: String) -> Result<RowState, HostError>;
    /// Opens the pending row of `uri` to read and write; false when it is gone or no longer pending.
    fn open_pending(&self, uri: String) -> Result<bool, HostError>;
    fn pending_length(&self, uri: String) -> Result<i64, HostError>;
    /// Cuts the open pending file to `length` bytes.
    fn cut(&self, uri: String, length: i64) -> Result<(), HostError>;
    /// At most `len` bytes of the open pending file from `offset` (fewer at its end).
    fn read_at(&self, uri: String, offset: i64, len: i64) -> Result<Vec<u8>, HostError>;
    fn write_at(&self, uri: String, offset: i64, bytes: Vec<u8>) -> Result<(), HostError>;
    /// Makes what was written to the open pending file durable (fsync).
    fn sync(&self, uri: String) -> Result<(), HostError>;
    /// Closes the host's handle of `uri` (after `open_pending`, on every way out).
    fn close_pending(&self, uri: String);
    /// The hidden file gets the time `time_ms` just before its publish; false when the phone refused.
    fn keep_date(&self, uri: String, time_ms: i64) -> bool;
    fn publish(&self, uri: String) -> Result<PublishedRow, HostError>;
    /// Removes the hidden row of `uri`; a row gone already is fine. **Contract:** only a hidden row of this app is ever
    /// deleted: a shown row (published, a file the user can see) or another app's is refused with an error and stays, as
    /// Android's `AndroidRestorePhone.delete` does. Clear and Stop using pass the addresses of restored files too.
    fn delete(&self, uri: String) -> Result<(), HostError>;
    fn sweep_untracked(&self, tracked: Vec<String>, waiting: Vec<CloudEntry>);
}

pub struct ForeignPhoneSide(pub Arc<dyn PhoneSidePort>);

impl p::PhoneSide for ForeignPhoneSide {
    fn sees_everything(&self) -> bool {
        self.0.sees_everything()
    }

    fn reads_originals(&self) -> bool {
        self.0.reads_originals()
    }

    fn library(&self) -> Result<Vec<p::BackupSource>, p::PortError> {
        Ok(each(self.0.library()?))
    }

    fn same_size(&self, size_bytes: u64) -> Result<Vec<p::PhoneRow>, p::PortError> {
        Ok(each(self.0.same_size(long(size_bytes))?))
    }

    fn row(&self, row: p::PhoneRow) -> Result<Option<p::PhoneRow>, p::PortError> {
        Ok(self.0.row(row.into())?.map(Into::into))
    }

    fn hash(&self, row: p::PhoneRow, view: p::View) -> Result<engine::Fingerprint, p::PortError> {
        Ok(self.0.hash(row.into(), view.into())?.into())
    }

    fn free_bytes(&self) -> u64 {
        size(self.0.free_bytes())
    }

    fn create(&self, entry: engine::CloudEntry) -> Result<String, p::PortError> {
        self.0.create(entry.into()).map_err(Into::into)
    }

    fn look(&self, uri: String) -> Result<p::RowState, p::PortError> {
        Ok(self.0.look(uri)?.into())
    }

    fn open_pending(&self, uri: String) -> Result<bool, p::PortError> {
        self.0.open_pending(uri).map_err(Into::into)
    }

    fn pending_length(&self, uri: String) -> Result<u64, p::PortError> {
        Ok(size(self.0.pending_length(uri)?))
    }

    fn cut(&self, uri: String, length: u64) -> Result<(), p::PortError> {
        self.0.cut(uri, long(length)).map_err(Into::into)
    }

    fn read_at(&self, uri: String, offset: u64, len: u64) -> Result<Vec<u8>, p::PortError> {
        self.0.read_at(uri, long(offset), long(len)).map_err(Into::into)
    }

    fn write_at(&self, uri: String, offset: u64, bytes: Vec<u8>) -> Result<(), p::PortError> {
        self.0.write_at(uri, long(offset), bytes).map_err(Into::into)
    }

    fn sync(&self, uri: String) -> Result<(), p::PortError> {
        self.0.sync(uri).map_err(Into::into)
    }

    fn close_pending(&self, uri: String) {
        self.0.close_pending(uri);
    }

    fn keep_date(&self, uri: String, time_ms: i64) -> bool {
        self.0.keep_date(uri, time_ms)
    }

    fn publish(&self, uri: String) -> Result<p::PublishedRow, p::PortError> {
        Ok(self.0.publish(uri)?.into())
    }

    fn delete(&self, uri: String) -> Result<(), p::PortError> {
        self.0.delete(uri).map_err(Into::into)
    }

    fn sweep_untracked(&self, tracked: Vec<String>, waiting: Vec<engine::CloudEntry>) {
        self.0.sweep_untracked(tracked, each(waiting));
    }
}

/// How the phone is connected now, read when asked.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait LinkSourcePort: Send + Sync {
    fn link(&self) -> Link;
}

pub struct ForeignLinkSource(pub Arc<dyn LinkSourcePort>);

impl p::LinkSource for ForeignLinkSource {
    fn link(&self) -> p::Link {
        self.0.link().into()
    }
}

// --------------------------------------------------------------------------------------------------------- the backup run

/// What a backup run did (the engine's `BackupResult`): what `Repository::back_up` answers when it ran.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct BackupResult {
    pub end: BackupEnd,
    pub copied: i32,
    /// Files that were at the destination already (a lost ledger, or a kill before the ledger was written).
    pub already_there: i32,
    pub failed: i32,
    pub bytes: i64,
    /// Files not looked at when the run ended early.
    pub remaining: i32,
    /// Files the destination refuses for their size: left alone until they change.
    pub skipped: i32,
    /// Files the index lists that the bucket no longer holds.
    pub lost: i32,
    /// Index segments that cannot be read, or numbers no segment carries.
    pub damaged: i32,
    /// Files whose bytes the bucket held already, recorded and not uploaded, and their size.
    pub duplicates: i32,
    pub duplicate_bytes: i64,
    /// Files left out because their copy was deleted from the backup on purpose.
    pub removed: i32,
}

impl From<gcb_engine::backup::engine::BackupResult> for BackupResult {
    fn from(r: gcb_engine::backup::engine::BackupResult) -> BackupResult {
        BackupResult {
            end: r.end.into(),
            copied: int(r.copied),
            already_there: int(r.already_there),
            failed: int(r.failed),
            bytes: long(r.bytes),
            remaining: int(r.remaining),
            skipped: int(r.skipped),
            lost: int(r.lost),
            damaged: int(r.damaged),
            duplicates: int(r.duplicates),
            duplicate_bytes: long(r.duplicate_bytes),
            removed: int(r.removed),
        }
    }
}

mirror!(
    /// Why the host paused a run (Kotlin `PauseKind`): no file starts after it. `LetUploadsFinish`: the ones in flight
    /// finish; `EndUploads`: they are ended as a stop ends them.
    PauseKind ~ gcb_engine::backup::engine::PauseKind { LetUploadsFinish, EndUploads }
);

record!(
    /// How far a run has got (Kotlin `BackupProgress`). `current` is the name of the file it is on, for the page only.
    BackupProgress ~ Progress {
        done: i32 = count / int,
        total: i32 = count / int,
        bytes_done: i64 = size / long,
        bytes_total: i64 = size / long,
        current: String = same / same,
        /// The part of `bytes_done` that is files the bucket already held: nothing was sent for them.
        bytes_skipped: i64 = size / long,
    }
);

/// What the host does to a run (Kotlin `BackupControl`), asked from the run's thread and its uploads'. A host with nothing
/// to say answers false, false, true and `None`, drops the progress and the list's bytes, and answers 4, `None` and 4 to the
/// three upload controls.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait BackupControlPort: Send + Sync {
    /// A stop besides the run's `Cancel`.
    fn stop(&self) -> bool;
    /// Something else needs the photos left alone (an unfinished Vault import): the run ends as `BackupEnd::Held`.
    fn hold(&self) -> bool;
    /// Asked after every file but the last (the pacer): false ends the run at that file boundary.
    fn between(&self) -> bool;
    /// Why the last `between` said false when nobody stopped the run.
    fn paused_for(&self) -> Option<PauseKind>;
    fn progress(&self, progress: BackupProgress);
    /// How many uploads may be in flight now (Kotlin `uploadsAllowed`): narrowed at once, raised only at the start and right
    /// after a file's end for which `between` said to go on. Never over the run's own count; under one is one.
    fn uploads_allowed(&self) -> i32;
    /// Asked before a file starts, while one waits: a pause that must not wait for a file to end (memory has run short), or
    /// `None`. Must be quick and must not sleep.
    fn urgent_pause(&self) -> Option<PauseKind>;
    /// Of `uploads_allowed`, how many may be files of 32 MiB or more; zero: big files alone, after every small one.
    fn big_uploads_allowed(&self) -> i32;
    /// Told once, before the first file is sent, how many bytes the bucket's list of what was deleted took to fetch.
    fn list_read(&self, bytes: i64);
}

pub struct ForeignControl(pub Arc<dyn BackupControlPort>);

impl gcb_engine::backup::engine::Control for ForeignControl {
    fn stop(&self) -> bool {
        self.0.stop()
    }

    fn hold(&self) -> bool {
        self.0.hold()
    }

    fn between(&self) -> bool {
        self.0.between()
    }

    fn paused_for(&self) -> Option<gcb_engine::backup::engine::PauseKind> {
        self.0.paused_for().map(Into::into)
    }

    fn progress(&self, p: engine::Progress) {
        self.0.progress(p.into());
    }

    fn uploads_allowed(&self) -> i32 {
        self.0.uploads_allowed()
    }

    fn urgent_pause(&self) -> Option<gcb_engine::backup::engine::PauseKind> {
        self.0.urgent_pause().map(Into::into)
    }

    fn big_uploads_allowed(&self) -> i32 {
        self.0.big_uploads_allowed()
    }

    fn list_read(&self, bytes: u64) {
        self.0.list_read(long(bytes));
    }
}

/// What the run says in the log besides its progress (Kotlin `BackupRunNotes`), from the run's own thread: ids, counts and
/// kinds only. A file is named by its library row's id (`BackupSource::media_id`), never by its name.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait RunNotesPort: Send + Sync {
    fn planned(&self, files: i32, bytes: i64, uploads: i32);
    fn heartbeat(&self, done: i32, total: i32, bytes_done: i64, in_flight: i32);
    fn paused(&self, kind: Option<PauseKind>, held: bool);
    /// The uploads at once the host allows changed: `allowed` now, of `usual` (the run's own count).
    fn uploads_limit(&self, allowed: i32, usual: i32);
    /// `outcome` is one fixed word of the engine's.
    fn file_ended(&self, media_id: i64, size_bytes: i64, seconds: i64, outcome: String);
}

pub struct ForeignRunNotes(pub Arc<dyn RunNotesPort>);

impl gcb_engine::backup::engine::RunNotes for ForeignRunNotes {
    fn planned(&self, files: u32, bytes: u64, uploads: u32) {
        self.0.planned(int(files), long(bytes), int(uploads));
    }

    fn heartbeat(&self, done: u32, total: u32, bytes_done: u64, in_flight: u32) {
        self.0.heartbeat(int(done), int(total), long(bytes_done), int(in_flight));
    }

    fn paused(&self, kind: Option<gcb_engine::backup::engine::PauseKind>, held: bool) {
        self.0.paused(kind.map(Into::into), held);
    }

    fn uploads_limit(&self, allowed: u32, usual: u32) {
        self.0.uploads_limit(int(allowed), int(usual));
    }

    fn file_ended(&self, media_id: u64, size_bytes: u64, seconds: u64, outcome: &str) {
        self.0.file_ended(long(media_id), long(size_bytes), long(seconds), outcome.to_owned());
    }
}

// --------------------------------------------------------------------------------------------------------- the run flag

/// A run of the host's own inside the process's one run flag (the engine's `RunGuard`, from `Repository::try_enter_run`):
/// an album's move or a drive run, never the worker's cloud backup (`back_up` takes the flag itself, so a held guard makes
/// it answer that a run is going). Call `leave` in a `finally`: a Kotlin handle is dropped only at GC. A second `leave`
/// does nothing, so it never lets another run's entry go.
#[cfg_attr(feature = "uniffi", derive(uniffi::Object))]
pub struct RunGuard(Arc<gcb_engine::repository::RunGuard>);

impl core::fmt::Debug for RunGuard {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("RunGuard")
    }
}

#[cfg_attr(feature = "uniffi", uniffi::export)]
impl RunGuard {
    /// The run is over.
    pub fn leave(&self) {
        self.0.leave();
    }
}

impl RunGuard {
    /// The engine's guard, handed to the host.
    pub fn of(guard: Arc<gcb_engine::repository::RunGuard>) -> Arc<RunGuard> {
        Arc::new(RunGuard(guard))
    }
}

/// True once no run (a backup, a restore, a guarded run of the host's) is inside the process's flag, false when `timeout_ms`
/// passes first (the engine's `Repository::run_idle`): Free up space and the worker's stop ask it, since Kotlin's own flag
/// never sees an engine run. A negative wait is no wait.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn run_idle(timeout_ms: i64) -> bool {
    gcb_engine::restore::engine::process_running().await_idle(size(timeout_ms))
}

// --------------------------------------------------------------------------------------------------------- the library

/// Whether a folder (`DCIM/Camera/`) is private now (Kotlin `LibraryHost.privateFolder`): asked at each look of a row, so a
/// folder marked private after its backup is blurred at the next draw. Answer from memory: it is asked once per row looked at.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait PrivateFolderPort: Send + Sync {
    fn is_private(&self, folder: String) -> bool;
}

/// The visit's private-folder rule over the host's answer (`LibraryHost::private_folder`); `None`: only the backup's own
/// private flag counts.
pub fn private_marks(port: Option<Arc<dyn PrivateFolderPort>>) -> gcb_engine::library::rows::Marks {
    use gcb_engine::library::rows::Marks;
    match port {
        Some(port) => Marks::Each(Arc::new(move |folder: &str| port.is_private(folder.to_owned()))),
        None => Marks::None,
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_negative_size_from_the_host_reads_as_zero_and_a_huge_one_crosses_clamped() {
        assert_eq!((size(-1), size(7)), (0, 7));
        assert_eq!((long(u64::MAX), long(7)), (i64::MAX, 7));
        assert_eq!((int(u32::MAX), count(-5)), (i32::MAX, 0));
        let run = BackupRun { finished_ms: 1, copied: -1, bytes: -2, failed: 3, complete: true };
        assert_eq!(p::BackupRun::from(run), p::BackupRun { finished_ms: 1, copied: 0, bytes: 0, failed: 3, complete: true });
    }

    #[test]
    fn every_engine_error_crosses_as_its_own_variant() {
        use gcb_engine::error::{CloudError as E, CloudWhy as W};
        assert_eq!(BucketError::from(E::Unavailable(W::UnverifiableEtag)), BucketError::Unavailable { why: CloudWhy::UnverifiableEtag });
        assert_eq!(BucketError::from(E::Transient(p::NetError::HttpStatus { code: 503 })), BucketError::Transient { net: NetworkError::HttpStatus { code: 503 } });
        assert_eq!(BucketError::from(E::Refused { status: 416, code: Some("InvalidRange".into()) }), BucketError::Refused { status: 416, code: Some("InvalidRange".into()) });
        assert_eq!(BucketError::from(E::BadAnswer("ChecksumMismatch")), BucketError::BadAnswer { what: "ChecksumMismatch".into() });
        assert_eq!(BucketError::from(E::Format(gcb_core::Error::Tag)), BucketError::Format { why: gcb_core::Error::Tag.to_string() });
        assert_eq!(BackupEnd::from(gcb_engine::error::BackupEnd::Refused { needed: u64::MAX, free: 3 }), BackupEnd::Refused { needed: i64::MAX, free: 3 });
        assert_eq!(BackupEnd::from(gcb_engine::error::BackupEnd::Cloud(W::Clock)), BackupEnd::Cloud { why: CloudWhy::Clock });
        for e in [p::NetError::Stopped, p::NetError::BadRequestHeader { header: "h".into() }, p::NetError::BadAnswer { what: "w".into() }, p::NetError::HttpStatus { code: 307 }] {
            assert_eq!(p::NetError::from(NetworkError::from(e.clone())), e);
        }
        for e in [p::PortError::Full, p::PortError::Gone, p::PortError::Failed { what: "x".into() }, p::PortError::NoLocationAccess] {
            assert_eq!(p::PortError::from(HostError::from(e.clone())), e);
        }
        assert_eq!(RestoreStatus::from(gcb_engine::error::RestoreStatus::BadAnswers), RestoreStatus::BadAnswers);
        assert_eq!(gcb_engine::error::OpenWhy::from(OpenWhy::NeedsMetered), gcb_engine::error::OpenWhy::NeedsMetered);
    }

    #[cfg(feature = "uniffi")]
    #[test]
    fn an_exception_the_host_did_not_declare_is_a_failure_of_its_port() {
        let e = || uniffi::UnexpectedUniFFICallbackError::new("boom");
        assert_eq!(HostError::from(e()), HostError::Failed { what: "host".to_owned() });
        assert_eq!(NetworkError::from(e()), NetworkError::Unreachable);
    }
}
