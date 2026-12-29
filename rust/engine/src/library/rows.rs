//! Kotlin `CloudLibraryApi`, `LibraryContents`, `PackedRows` and `LibraryRestoreList`: the rows a screen shows, the state
//! of a visit and its health.
#![allow(unused_variables, dead_code)]

use crate::entry::CloudEntry;
use crate::error::CloudWhy;

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum PhonePlace {
    Here { folder: String },
    InTrash,
    NotFound,
    NotChecked,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct LibraryRow {
    pub entry: CloudEntry,
    pub on_phone: PhonePlace,
    pub private_folder: bool,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct LibraryHealth {
    pub entries: u32,
    pub damaged_segments: u32,
    pub missing_objects: u32,
}

/// Rows packed for a long library (Kotlin `PackedRows`); a plain list for now.
#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct LibraryRows {
    pub rows: Vec<LibraryRow>,
}

/// Kotlin `LibraryState`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum LibraryState {
    Idle,
    Reading { done: u32, total: u32 },
    Ready { health: LibraryHealth, saved_at_ms: i64, fresh: bool },
    Offline { saved_at_ms: i64 },
    NeedsMeteredOk { estimate_bytes: u64 },
    Refused(CloudWhy),
}
