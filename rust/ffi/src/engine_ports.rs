//! The engine's ports (`gcb_engine::ports`, docs/RUST_CORE.md section 3) as UniFFI foreign traits, so the Kotlin app (and
//! later Swift) implements them: one `XPort` trait a port, flat records and enums that mirror the engine's field for field,
//! and the adapter `ForeignX(Arc<dyn XPort>)` that is the engine's `X`. The engine's outcome enums (`CloudError`,
//! `CloudWhy`, `BackupEnd`, ...) are mirrored too, for the facade calls that return them, and the run's `Cancel` is an
//! object the host keeps and presses from any thread.
//!
//! Rules at this boundary, as in the rest of the crate: sizes, offsets, lengths and times are `i64` (Kotlin `Long`); a
//! negative one from the host reads as 0 and an engine value past `i64::MAX` crosses as `i64::MAX`. Small counts and the
//! picture sizes are `i32`. An error a host method declares is a typed variant; a host exception of another kind is
//! `HostError::Failed` or `NetworkError::Unreachable`. A port method that returns no `Result` must not throw: UniFFI ends
//! that call with a panic, which the phone library turns into an `InternalException` for the facade call it came from.

use crate::Field;
use gcb_engine::cancel::Cancel as EngineCancel;
use gcb_engine::ports as p;
use std::sync::Arc;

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

    /// The engine's stop, handed to the host (a `Clock` wait returns early when it fires).
    pub fn of(cancel: Arc<EngineCancel>) -> Arc<Cancel> {
        Arc::new(Cancel(cancel))
    }
}

// --------------------------------------------------------------------------------------------------------- errors

/// Kotlin `PortError`: why a host port failed, without a word of what it was working on.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Error))]
pub enum HostError {
    /// The device has no room.
    Full,
    /// The thing is gone (a file deleted under us, a key the Keystore lost).
    Gone,
    /// Anything else; `what` is a fixed word of the host's, never a path.
    Failed { what: String },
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
        }
    }
}

impl From<p::PortError> for HostError {
    fn from(e: p::PortError) -> HostError {
        match e {
            p::PortError::Full => HostError::Full,
            p::PortError::Gone => HostError::Gone,
            p::PortError::Failed { what } => HostError::Failed { what },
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

/// Kotlin `CloudWhy`: why the cloud destination cannot be used now; the page names it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Enum))]
pub enum CloudWhy {
    WrongKey,
    NoBucket,
    NoConnection,
    NotAllowed,
    Full,
    WrongEndpoint,
    WrongCode,
    NewerFormat,
    NoSecrets,
    BadFolder,
    Clock,
    BadRepository,
    UnverifiableEtag,
}

impl From<gcb_engine::error::CloudWhy> for CloudWhy {
    fn from(w: gcb_engine::error::CloudWhy) -> CloudWhy {
        use gcb_engine::error::CloudWhy as W;
        match w {
            W::WrongKey => CloudWhy::WrongKey,
            W::NoBucket => CloudWhy::NoBucket,
            W::NoConnection => CloudWhy::NoConnection,
            W::NotAllowed => CloudWhy::NotAllowed,
            W::Full => CloudWhy::Full,
            W::WrongEndpoint => CloudWhy::WrongEndpoint,
            W::WrongCode => CloudWhy::WrongCode,
            W::NewerFormat => CloudWhy::NewerFormat,
            W::NoSecrets => CloudWhy::NoSecrets,
            W::BadFolder => CloudWhy::BadFolder,
            W::Clock => CloudWhy::Clock,
            W::BadRepository => CloudWhy::BadRepository,
            W::UnverifiableEtag => CloudWhy::UnverifiableEtag,
        }
    }
}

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

/// One plain enum of the engine mirrored variant for variant, with its conversion.
macro_rules! mirror {
    ($(#[$doc:meta])* $name:ident from $engine:path { $($v:ident),* $(,)? }) => {
        $(#[$doc])*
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

mirror!(
    /// Why a thumbnail, an original or a video chunk cannot be shown (Kotlin `OpenWhy`).
    OpenWhy from gcb_engine::error::OpenWhy { Damaged, Missing, NoRoom, Offline, NeedsMetered, Unreachable, BadAnswers, Refused, Closed }
);
mirror!(
    /// Why one restore item did not land (Kotlin `RestoreWhy`).
    RestoreWhy from gcb_engine::error::RestoreWhy { Damaged, Missing, NotWritten }
);
mirror!(
    /// Why a restore cannot start (Kotlin `RestoreRefusal`).
    RestoreRefusal from gcb_engine::error::RestoreRefusal { PartialAccess, NoLocationAccess, NoRoom, BackupRunning, RestoreRunning }
);
mirror!(
    /// Where a restore queue stands (Kotlin `RestoreStatus`).
    RestoreStatus from gcb_engine::error::RestoreStatus { Idle, Going, PausedNetwork, PausedSystem, PausedBackup }
);
mirror!(
    /// Which network a restore may use (Kotlin `RestoreNetwork`).
    RestoreNetwork from gcb_engine::error::RestoreNetwork { Offline, NeedsUnmetered }
);
mirror!(
    /// The HTTP method of a bucket or share request.
    HttpMethod from p::Method { Get, Head, Put, Post, Delete }
);
mirror!(
    /// How the phone is connected now (Kotlin `library.Link`).
    Link from p::Link { Offline, Metered, Unmetered }
);
mirror!(
    /// Which bytes of a row are hashed: as stored, or as the phone shows them with location removed (Kotlin `View`).
    PhoneView from p::View { Original, Redacted }
);

// --------------------------------------------------------------------------------------------------------- the network

/// One plain HTTPS request, already signed by the gateway (Kotlin `BucketRequest`). The transport sends `Host` from the
/// address, follows no redirect and adds no header but what its HTTP stack must.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct BucketRequest {
    pub method: HttpMethod,
    pub url: String,
    pub headers: Vec<Field>,
    pub body: Option<Vec<u8>>,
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
        BucketRequest { method: r.method.into(), url: r.url, headers: fields(r.headers), body: r.body }
    }
}

impl From<BucketRequest> for p::HttpRequest {
    fn from(r: BucketRequest) -> p::HttpRequest {
        p::HttpRequest { method: r.method.into(), url: r.url, headers: headers(r.headers), body: r.body }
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

/// The host's network (on Android the app's `net/` code): the only port that opens a socket.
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

/// A new transport for each door, so a door's cancel closes only its own client's connections.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait TransportsPort: Send + Sync {
    fn open(&self) -> Arc<dyn TransportPort>;
}

pub struct ForeignTransports(pub Arc<dyn TransportsPort>);

impl p::Transports for ForeignTransports {
    fn open(&self) -> Arc<dyn p::Transport> {
        Arc::new(ForeignTransport(self.0.open()))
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

/// What the share service answered.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct ShareAnswer {
    pub status: u16,
    pub body: Vec<u8>,
}

/// The owner's share service (docs/WEB_SHARING.md section 6): JSON in, status and body out.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait ShareDoorPort: Send + Sync {
    fn host(&self) -> String;
    fn send(&self, method: HttpMethod, path: String, body: Option<Vec<u8>>) -> Result<ShareAnswer, NetworkError>;
    fn cancel(&self);
}

pub struct ForeignShareDoor(pub Arc<dyn ShareDoorPort>);

impl p::ShareDoor for ForeignShareDoor {
    fn host(&self) -> String {
        self.0.host()
    }

    fn send(&self, method: p::Method, path: String, body: Option<Vec<u8>>) -> Result<p::ShareAnswer, p::NetError> {
        self.0.send(method.into(), path, body).map(|a| p::ShareAnswer { status: a.status, body: a.body }).map_err(Into::into)
    }

    fn cancel(&self) {
        self.0.cancel();
    }
}

/// One new share door per use; `None`: not a service the host may reach.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait ShareDoorsPort: Send + Sync {
    fn open(&self, host: String) -> Option<Arc<dyn ShareDoorPort>>;
}

pub struct ForeignShareDoors(pub Arc<dyn ShareDoorsPort>);

impl p::ShareDoors for ForeignShareDoors {
    fn open(&self, host: String) -> Option<Arc<dyn p::ShareDoor>> {
        self.0.open(host).map(|d| Arc::new(ForeignShareDoor(d)) as Arc<dyn p::ShareDoor>)
    }
}

/// A bucket folder (Kotlin `Destination`).
#[derive(Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct Destination {
    pub host: String,
    pub bucket: String,
    pub prefix: String,
    pub region: String,
}

/// No part of the place, as the engine's own.
impl core::fmt::Debug for Destination {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("Destination")
    }
}

impl From<Destination> for gcb_engine::destination::Destination {
    fn from(d: Destination) -> gcb_engine::destination::Destination {
        gcb_engine::destination::Destination { host: d.host, bucket: d.bucket, prefix: d.prefix, region: d.region }
    }
}

impl From<gcb_engine::destination::Destination> for Destination {
    fn from(d: gcb_engine::destination::Destination) -> Destination {
        Destination { host: d.host, bucket: d.bucket, prefix: d.prefix, region: d.region }
    }
}

/// Where the backup lives now, read each time it is needed.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait PlacesPort: Send + Sync {
    fn destination(&self) -> Option<Destination>;
}

pub struct ForeignPlaces(pub Arc<dyn PlacesPort>);

impl p::Places for ForeignPlaces {
    fn destination(&self) -> Option<gcb_engine::destination::Destination> {
        self.0.destination().map(Into::into)
    }
}

// --------------------------------------------------------------------------------------------------------- time, chance, log

/// Wall time and waiting: a wait is the host's, so a back-off costs a test nothing.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait ClockPort: Send + Sync {
    fn now_ms(&self) -> i64;
    /// Waits `ms` or until `cancel` fires; false when it was cancelled.
    fn sleep_ms(&self, ms: i64, cancel: Arc<Cancel>) -> bool;
}

pub struct ForeignClock(pub Arc<dyn ClockPort>);

impl p::Clock for ForeignClock {
    fn now_ms(&self) -> i64 {
        self.0.now_ms()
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

/// A name in a store and what the cache sweeps need of it.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct StoreEntry {
    pub name: String,
    pub size: i64,
    pub modified_ms: i64,
}

/// Named files in one folder of the device (Kotlin `Host.keep` or `Host.cache`): names flat or `dir/name`; `replace` is
/// atomic; `append` writes one call whole or not at all.
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait StorePort: Send + Sync {
    fn read(&self, name: String) -> Result<Option<Vec<u8>>, HostError>;
    fn read_range(&self, name: String, offset: i64, len: i64) -> Result<Option<Vec<u8>>, HostError>;
    fn replace(&self, name: String, bytes: Vec<u8>) -> Result<(), HostError>;
    fn append(&self, name: String, bytes: Vec<u8>) -> Result<(), HostError>;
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
        Ok(self.0.list(prefix)?.into_iter().map(|e| p::StoreEntry { name: e.name, size: size(e.size), modified_ms: e.modified_ms }).collect())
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
    /// `HostError::Gone` when the key is gone, `Failed` when the bytes changed.
    fn open(&self, sealed: Vec<u8>, ad: Vec<u8>) -> Result<Vec<u8>, HostError>;
}

pub struct ForeignSecretWrap(pub Arc<dyn SecretWrapPort>);

impl p::SecretWrap for ForeignSecretWrap {
    fn seal(&self, plain: Vec<u8>, ad: Vec<u8>) -> Result<Vec<u8>, p::PortError> {
        self.0.seal(plain, ad).map_err(Into::into)
    }

    fn open(&self, sealed: Vec<u8>, ad: Vec<u8>) -> Result<Vec<u8>, p::PortError> {
        self.0.open(sealed, ad).map_err(Into::into)
    }
}

// --------------------------------------------------------------------------------------------------------- the phone's files

/// A file of the phone's library a backup copies (Kotlin `domain.BackupSource`).
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct BackupSource {
    pub key: String,
    pub name: String,
    pub relative_path: String,
    pub size_bytes: i64,
    pub modified_ms: i64,
    pub taken_ms: i64,
    pub mime: String,
    pub width: i32,
    pub height: i32,
    pub uri: String,
}

impl From<BackupSource> for p::BackupSource {
    fn from(s: BackupSource) -> p::BackupSource {
        p::BackupSource {
            key: s.key,
            name: s.name,
            relative_path: s.relative_path,
            size_bytes: size(s.size_bytes),
            modified_ms: s.modified_ms,
            taken_ms: s.taken_ms,
            mime: s.mime,
            width: count(s.width),
            height: count(s.height),
            uri: s.uri,
        }
    }
}

impl From<p::BackupSource> for BackupSource {
    fn from(s: p::BackupSource) -> BackupSource {
        BackupSource {
            key: s.key,
            name: s.name,
            relative_path: s.relative_path,
            size_bytes: long(s.size_bytes),
            modified_ms: s.modified_ms,
            taken_ms: s.taken_ms,
            mime: s.mime,
            width: int(s.width),
            height: int(s.height),
            uri: s.uri,
        }
    }
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct FileStat {
    pub size_bytes: i64,
    pub modified_ms: i64,
    pub generation: i64,
}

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
        self.0.stat(source.into()).map(|s| p::FileStat { size_bytes: size(s.size_bytes), modified_ms: s.modified_ms, generation: s.generation })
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

#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct BackupRecord {
    pub key: String,
    pub size_bytes: i64,
    pub modified_ms: i64,
    pub dest_path: String,
    pub at_ms: i64,
}

#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct BackupSkip {
    pub key: String,
    pub size_bytes: i64,
    pub modified_ms: i64,
    pub reason: String,
    pub at_ms: i64,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct BackupRun {
    pub finished_ms: i64,
    pub copied: i32,
    pub bytes: i64,
    pub failed: i32,
    pub complete: bool,
}

fn record_in(r: BackupRecord) -> p::BackupRecord {
    p::BackupRecord { key: r.key, size_bytes: size(r.size_bytes), modified_ms: r.modified_ms, dest_path: r.dest_path, at_ms: r.at_ms }
}

fn record_out(r: p::BackupRecord) -> BackupRecord {
    BackupRecord { key: r.key, size_bytes: long(r.size_bytes), modified_ms: r.modified_ms, dest_path: r.dest_path, at_ms: r.at_ms }
}

fn skip_in(s: BackupSkip) -> p::BackupSkip {
    p::BackupSkip { key: s.key, size_bytes: size(s.size_bytes), modified_ms: s.modified_ms, reason: s.reason, at_ms: s.at_ms }
}

fn skip_out(s: p::BackupSkip) -> BackupSkip {
    BackupSkip { key: s.key, size_bytes: long(s.size_bytes), modified_ms: s.modified_ms, reason: s.reason, at_ms: s.at_ms }
}

fn run_in(r: BackupRun) -> p::BackupRun {
    p::BackupRun { finished_ms: r.finished_ms, copied: count(r.copied), bytes: size(r.bytes), failed: count(r.failed), complete: r.complete }
}

fn run_out(r: p::BackupRun) -> BackupRun {
    BackupRun { finished_ms: r.finished_ms, copied: int(r.copied), bytes: long(r.bytes), failed: int(r.failed), complete: r.complete }
}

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
}

pub struct ForeignLedger(pub Arc<dyn LedgerPort>);

impl p::Ledger for ForeignLedger {
    fn records(&self, target: String) -> Vec<p::BackupRecord> {
        self.0.records(target).into_iter().map(record_in).collect()
    }

    fn record(&self, target: String, record: p::BackupRecord) -> Result<(), p::PortError> {
        self.0.record(target, record_out(record)).map_err(Into::into)
    }

    fn last_run(&self, target: String) -> Option<p::BackupRun> {
        self.0.last_run(target).map(run_in)
    }

    fn set_last_run(&self, target: String, run: p::BackupRun) {
        self.0.set_last_run(target, run_out(run));
    }

    fn skipped(&self, target: String) -> Vec<p::BackupSkip> {
        self.0.skipped(target).into_iter().map(skip_in).collect()
    }

    fn skip(&self, target: String, skip: p::BackupSkip) {
        self.0.skip(target, skip_out(skip));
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
}

// --------------------------------------------------------------------------------------------------------- the phone (restore)

/// A file's entry in the index (the engine's `CloudEntry`), as a restore creates a row for it.
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct CloudEntry {
    pub id: String,
    pub name: String,
    pub folder: String,
    pub mime: String,
    pub size: i64,
    pub modified_ms: i64,
    pub taken_ms: i64,
    pub width: i32,
    pub height: i32,
    pub private_folder: bool,
    pub sha256: Option<String>,
    pub thumbnail: bool,
    pub at_ms: i64,
    pub rebuilt: bool,
}

impl From<gcb_engine::entry::CloudEntry> for CloudEntry {
    fn from(e: gcb_engine::entry::CloudEntry) -> CloudEntry {
        CloudEntry {
            id: e.id,
            name: e.name,
            folder: e.folder,
            mime: e.mime,
            size: long(e.size),
            modified_ms: e.modified_ms,
            taken_ms: e.taken_ms,
            width: e.width,
            height: e.height,
            private_folder: e.private_folder,
            sha256: e.sha256,
            thumbnail: e.thumbnail,
            at_ms: e.at_ms,
            rebuilt: e.rebuilt,
        }
    }
}

/// A row of the phone's media library (Kotlin `restore.PhoneRow`).
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct PhoneRow {
    pub media_id: i64,
    pub relative_path: String,
    pub name: String,
    pub size_bytes: i64,
    pub modified_ms: i64,
    pub uri: String,
    pub trashed: bool,
}

fn row_in(r: PhoneRow) -> p::PhoneRow {
    p::PhoneRow { media_id: r.media_id, relative_path: r.relative_path, name: r.name, size_bytes: size(r.size_bytes), modified_ms: r.modified_ms, uri: r.uri, trashed: r.trashed }
}

fn row_out(r: p::PhoneRow) -> PhoneRow {
    PhoneRow { media_id: r.media_id, relative_path: r.relative_path, name: r.name, size_bytes: long(r.size_bytes), modified_ms: r.modified_ms, uri: r.uri, trashed: r.trashed }
}

#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Record))]
pub struct PublishedRow {
    pub media_id: i64,
    pub relative_path: String,
    pub name: String,
    pub size_bytes: i64,
    pub modified_ms: i64,
    pub key: String,
}

fn published_in(r: PublishedRow) -> p::PublishedRow {
    p::PublishedRow { media_id: r.media_id, relative_path: r.relative_path, name: r.name, size_bytes: size(r.size_bytes), modified_ms: r.modified_ms, key: r.key }
}

/// A restored file's row as it stands (Kotlin `RowState`).
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Enum))]
pub enum RowState {
    Gone,
    Pending { length: i64 },
    Published { row: PublishedRow },
}

fn state_in(s: RowState) -> p::RowState {
    match s {
        RowState::Gone => p::RowState::Gone,
        RowState::Pending { length } => p::RowState::Pending { length: size(length) },
        RowState::Published { row } => p::RowState::Published { row: published_in(row) },
    }
}

/// The phone's media library for a library visit and a restore (Kotlin `restore.PhoneSide`); a pending file is written by
/// `write_at` calls (Kotlin `PendingFile`).
#[cfg_attr(feature = "uniffi", uniffi::export(with_foreign))]
pub trait PhoneSidePort: Send + Sync {
    fn sees_everything(&self) -> bool;
    fn reads_originals(&self) -> bool;
    fn library(&self) -> Vec<BackupSource>;
    fn same_size(&self, size_bytes: i64) -> Vec<PhoneRow>;
    fn row(&self, row: PhoneRow) -> Option<PhoneRow>;
    /// The SHA-256 (hex) of the row's bytes as `view` shows them; `None` when it cannot be read.
    fn hash(&self, row: PhoneRow, view: PhoneView) -> Result<Option<String>, HostError>;
    fn free_bytes(&self) -> i64;
    /// A pending row for `entry`, its address returned.
    fn create(&self, entry: CloudEntry) -> Result<String, HostError>;
    fn look(&self, uri: String) -> RowState;
    fn write_at(&self, uri: String, offset: i64, bytes: Vec<u8>) -> Result<(), HostError>;
    fn keep_date(&self, uri: String, time_ms: i64) -> bool;
    fn publish(&self, uri: String) -> Result<PublishedRow, HostError>;
    fn delete(&self, uri: String);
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

    fn library(&self) -> Vec<p::BackupSource> {
        self.0.library().into_iter().map(Into::into).collect()
    }

    fn same_size(&self, size_bytes: u64) -> Vec<p::PhoneRow> {
        self.0.same_size(long(size_bytes)).into_iter().map(row_in).collect()
    }

    fn row(&self, row: p::PhoneRow) -> Option<p::PhoneRow> {
        self.0.row(row_out(row)).map(row_in)
    }

    fn hash(&self, row: p::PhoneRow, view: p::View) -> Result<Option<String>, p::PortError> {
        self.0.hash(row_out(row), view.into()).map_err(Into::into)
    }

    fn free_bytes(&self) -> u64 {
        size(self.0.free_bytes())
    }

    fn create(&self, entry: gcb_engine::entry::CloudEntry) -> Result<String, p::PortError> {
        self.0.create(entry.into()).map_err(Into::into)
    }

    fn look(&self, uri: String) -> p::RowState {
        state_in(self.0.look(uri))
    }

    fn write_at(&self, uri: String, offset: u64, bytes: Vec<u8>) -> Result<(), p::PortError> {
        self.0.write_at(uri, long(offset), bytes).map_err(Into::into)
    }

    fn keep_date(&self, uri: String, time_ms: i64) -> bool {
        self.0.keep_date(uri, time_ms)
    }

    fn publish(&self, uri: String) -> Result<p::PublishedRow, p::PortError> {
        self.0.publish(uri).map(published_in).map_err(Into::into)
    }

    fn delete(&self, uri: String) {
        self.0.delete(uri);
    }

    fn sweep_untracked(&self, tracked: Vec<String>, waiting: Vec<gcb_engine::entry::CloudEntry>) {
        self.0.sweep_untracked(tracked, waiting.into_iter().map(Into::into).collect());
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

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn a_negative_size_from_the_host_reads_as_nothing_and_a_huge_one_crosses_clamped() {
        assert_eq!((size(-1), size(7)), (0, 7));
        assert_eq!((long(u64::MAX), long(7)), (i64::MAX, 7));
        assert_eq!((int(u32::MAX), count(-5)), (i32::MAX, 0));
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
        for e in [p::PortError::Full, p::PortError::Gone, p::PortError::Failed { what: "x".into() }] {
            assert_eq!(p::PortError::from(HostError::from(e.clone())), e);
        }
        assert_eq!(RestoreStatus::from(gcb_engine::error::RestoreStatus::PausedBackup), RestoreStatus::PausedBackup);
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
