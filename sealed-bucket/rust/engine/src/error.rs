//! The engine's outcome enums, shared by every stream (owned by the skeleton: a stream adds a variant only with a doc
//! line in docs/RUST_CORE.md). Flat, with data, so UniFFI carries them as they are.

use crate::ports::NetError;

/// Why the cloud destination cannot be used now (Kotlin `CloudWhy`): the page names it, the run ends.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash)]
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

/// A bucket call that failed in a way the caller acts on (Kotlin `CloudUnavailable`, `CloudFull` and the `IOException`s
/// of `S3Client`): `bucket::errors` maps a status and an S3 error code to one.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CloudError {
    /// The destination cannot be used: the run or the page ends with `why`.
    Unavailable(CloudWhy),
    /// A call that may work if tried again later (the tries are used up).
    Transient(NetError),
    /// The object is not there (404 on an object key).
    Missing,
    /// The bucket said no to this one call and nothing more (Kotlin's `S3Error` the callers weigh: a 400, 409 or 416, a 403
    /// of an unknown code, a 404 of an upload, a 501): this call fails, the run goes on, the same call gets the same answer.
    /// `code` is the S3 error code (`InvalidPart`, `NoSuchUpload`, `InvalidRange`), never its message.
    Refused { status: u16, code: Option<String> },
    /// The answer is longer than the call may read (Kotlin `S3Error` code `TooLarge`): nothing of it is used.
    TooLarge,
    /// The answer broke a rule of S3 or of the format (a wrong length, a Content-Range of another object).
    BadAnswer(&'static str),
    /// The caller's own stop.
    Stopped,
    /// The format layer refused the bytes.
    Format(gcb_core::Error),
}

impl From<gcb_core::Error> for CloudError {
    fn from(e: gcb_core::Error) -> CloudError {
        CloudError::Format(e)
    }
}

impl core::fmt::Display for CloudError {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        write!(f, "{self:?}")
    }
}

impl std::error::Error for CloudError {}

/// How a backup run ended (Kotlin `BackupEnd`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum BackupEnd {
    Complete,
    Stopped,
    Refused { needed: u64, free: u64 },
    DriveFull,
    Unavailable,
    NoAccess,
    Held,
    PhoneFull,
    ReadOnly,
    /// The photos cannot be read (the host's permission is off): saved by the Kotlin ledger as `no_library`.
    NoLibraryAccess,
    Cloud(CloudWhy),
}

/// Why a thumbnail, an original or a video chunk cannot be shown (Kotlin `OpenWhy`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum OpenWhy {
    Damaged,
    Missing,
    NoRoom,
    Offline,
    NeedsMetered,
    Unreachable,
    BadAnswers,
    Refused,
    Closed,
}

/// Why one restore item did not land (Kotlin `RestoreWhy`, its four values in its order; the queue file spells them as
/// Kotlin names them).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Hash, PartialOrd, Ord)]
pub enum RestoreWhy {
    /// A chunk or the file's hash did not pass its check: the row was deleted.
    Damaged,
    /// Not in the bucket any more.
    Missing,
    /// Deleted from the backup on purpose, on this or another device: not restored and never tried again.
    DeletedFromBackup,
    /// The phone did not let the file be written (or published), or showed it with another size than its own.
    NotWritten,
}

/// Why a restore cannot start (Kotlin `RestoreRefusal`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RestoreRefusal {
    PartialAccess,
    NoLocationAccess,
    NoRoom,
    BackupRunning,
    RestoreRunning,
}

/// Where a restore queue stands (Kotlin `RestoreStatus`, every value, in its order: the queue file names them).
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum RestoreStatus {
    #[default]
    Idle,
    Going,
    PausedNetwork,
    PausedSystem,
    PausedBackup,
    CannotTell,
    NoRoom,
    Stopped,
    Refused,
    BadAnswers,
    Done,
}

/// Which network a restore may use (Kotlin `RestoreNetwork`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum RestoreNetwork {
    Offline,
    NeedsUnmetered,
}
