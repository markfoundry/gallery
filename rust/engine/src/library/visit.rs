//! Kotlin `LibraryVisit`: the library screen's object. Opens a reader, reads the index on a thread of its own, marks rows
//! with what is on the phone, and gives thumbnails and originals. Plain, `Send + Sync`, so the ffi crate exports it.
#![allow(unused_variables, dead_code)]

use crate::cancel::Cancel;
use crate::entry::CloudEntry;
use crate::library::originals::OpenResult;
use crate::library::rows::{LibraryRows, LibraryState};
use crate::library::thumbs::ThumbResult;
use crate::ports::{Ledger, LinkSource, PhoneSide};
use crate::repository::Repository;
use std::sync::{Arc, Mutex};

/// What a visit needs of the device besides `Host` (Kotlin `LibraryHost`).
pub struct LibraryHost {
    pub link: Arc<dyn LinkSource>,
    pub phone: Arc<dyn PhoneSide>,
    pub ledger: Arc<dyn Ledger>,
    pub saved_cap: u64,
}

pub struct LibraryVisit {
    pub repo: Arc<Repository>,
    pub parts: LibraryHost,
    pub cancel: Arc<Cancel>,
    state: Mutex<LibraryState>,
}

impl LibraryVisit {
    pub fn new(repo: Arc<Repository>, parts: LibraryHost) -> Arc<LibraryVisit> {
        Arc::new(LibraryVisit { repo, parts, cancel: Cancel::new(), state: Mutex::new(LibraryState::Idle) })
    }

    /// Starts or refreshes the read; `allow_metered` answers `NeedsMeteredOk`.
    pub fn refresh(&self, allow_metered: bool) {
        todo!("S4: LibraryVisit.refresh")
    }

    pub fn state(&self) -> LibraryState {
        todo!("S4: LibraryVisit.state")
    }

    pub fn rows(&self) -> LibraryRows {
        todo!("S4: LibraryVisit.rows")
    }

    pub fn thumbnail(&self, entry: CloudEntry) -> ThumbResult {
        todo!("S4: LibraryVisit.thumbnail")
    }

    pub fn open(&self, entry: CloudEntry) -> OpenResult {
        todo!("S4: LibraryVisit.open")
    }

    pub fn close(&self) {
        self.cancel.cancel();
    }
}
