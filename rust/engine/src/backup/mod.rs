//! Stream S3, the backup engine: the run (plan, uploads on scoped threads, endings), the bucket target (content ids,
//! dedup, multipart, reconcile), the index journal and the run state. Kotlin: BackupEngine, BackupOutcome, BackupRunning,
//! BackupRunNotes, BackupTarget, KeyedUploads, UploadSlots, DrivePresence, PauseKind, domain/BackupPlan, domain/BackupLayout,
//! cloud/BucketBackupTarget, CloudIndex, CloudState, ContentIds, ContentSource.

pub mod content_ids;
pub mod endings;
pub mod engine;
pub mod journal;
pub mod keyed_uploads;
pub mod plan;
pub mod slots;
pub mod state;
pub mod target;
