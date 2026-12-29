//! Kotlin `BucketSetup`, `SetupAttempt` and `SetupKeys`: the setup page's object. One attempt per press of Connect: it
//! asks consent itself, reads the folder, then makes a backup or opens the one there with the typed code.
#![allow(unused_variables, dead_code)]

use crate::cancel::Cancel;
use crate::destination::Destination;
use crate::error::CloudWhy;
use crate::bucket::gateway::AccessKeys;
use crate::repository::Host;
use gcb_core::code::CodeBytes;
use std::sync::{Arc, Mutex};

/// Whether this phone already holds keys for a place (Kotlin `SetupAttempt.Held`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Held {
    None,
    OtherKey,
    SameKeyOtherPlace,
    SameKeySamePlace,
}

/// What a folder turned out to be.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum Found {
    /// No backup: `make` starts one with a fresh code.
    Empty,
    /// A backup: `open` needs its code.
    Backup,
    Cannot(CloudWhy),
}

/// What `open` made of a typed code.
pub enum Opened {
    Ok(Arc<SetupKeys>),
    WrongCode,
    Failed(Option<CloudWhy>),
}

/// The keys of a backup, held until `save`: the code to show once, the master key (wiped on drop).
pub struct SetupKeys {
    pub code: CodeBytes,
    master: zeroize::Zeroizing<[u8; 32]>,
}

impl SetupKeys {
    /// The code as the page shows it, in groups.
    pub fn code_text(&self) -> String {
        todo!("S2: SetupKeys.code")
    }
}

/// The setup page's object: plain, `Send + Sync`, so the ffi crate exports it as it is.
pub struct BucketSetup {
    host: Arc<Host>,
    attempt: Mutex<Option<Arc<SetupAttempt>>>,
}

impl BucketSetup {
    pub fn new(host: Arc<Host>) -> Arc<BucketSetup> {
        Arc::new(BucketSetup { host, attempt: Mutex::new(None) })
    }

    /// A new attempt for `to` with `access`; the one before is cancelled.
    pub fn attempt(&self, to: Destination, access: AccessKeys) -> Arc<SetupAttempt> {
        todo!("S2: BucketSetup.attempt")
    }
}

pub struct SetupAttempt {
    pub to: Destination,
    pub cancel: Arc<Cancel>,
}

impl SetupAttempt {
    pub fn held(&self) -> Held {
        todo!("S2: SetupAttempt.held")
    }

    pub fn look(&self) -> Found {
        todo!("S2: SetupAttempt.look")
    }

    /// Makes a backup in an empty folder: `repo.json`, `k` sealed to a fresh master key, a fresh code.
    pub fn make(&self) -> Result<Arc<SetupKeys>, CloudWhy> {
        todo!("S2: SetupAttempt.make")
    }

    pub fn open(&self, typed_code: &str) -> Opened {
        todo!("S2: SetupAttempt.open")
    }

    /// Saves the keys and the place: from now on `Repository` reaches it.
    pub fn save(&self, keys: &SetupKeys) -> Result<(), CloudWhy> {
        todo!("S2: SetupAttempt.save")
    }
}
