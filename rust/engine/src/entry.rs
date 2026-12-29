//! A file's entry in the index (Kotlin `CloudEntry` and the rest of `CloudFormat`, `Fingerprint`): the record the backup
//! writes, the library reads and a restore creates a row for. Stream S2 owns the codec; the struct is shared.
#![allow(unused_variables, dead_code)]

/// One backed-up file (docs/CLOUD_BACKUP.md section 5). `id` is the 32-hex object id.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct CloudEntry {
    pub id: String,
    pub name: String,
    pub folder: String,
    pub mime: String,
    pub size: u64,
    pub modified_ms: i64,
    pub taken_ms: i64,
    pub width: u32,
    pub height: u32,
    pub private_folder: bool,
    pub sha256: Option<String>,
    pub thumbnail: bool,
    pub at_ms: i64,
}

impl CloudEntry {
    /// The entry's sealed index line (Kotlin `CloudEntry.toLine`), the inverse of `gcb_core::index::parse_line`.
    pub fn to_line(&self) -> Vec<u8> {
        todo!("S2: CloudEntry.toLine")
    }

    /// The entry an index line describes.
    pub fn from_line(line: &[u8]) -> gcb_core::Result<CloudEntry> {
        todo!("S2: CloudEntry.parse")
    }
}

/// What tells two files apart without reading them (Kotlin `Fingerprint`).
#[derive(Debug, Clone, PartialEq, Eq, Hash)]
pub struct Fingerprint {
    pub size: u64,
    pub sha256: String,
}
