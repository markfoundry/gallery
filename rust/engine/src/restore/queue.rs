//! Kotlin `RestoreQueue` and `RestoreQueueFile`: the queue in `Host.keep`, written whole on each change, read after a
//! restart, tied to the stamp of its backup.
#![allow(unused_variables, dead_code)]

use crate::entry::CloudEntry;
use crate::ports::Store;
use std::sync::Arc;

pub const FILE_NAME: &str = "cloud-restore-queue.json";

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct Queue {
    pub allow_metered: bool,
    pub waiting: Vec<CloudEntry>,
    /// (entry id, the row's address) of items being written.
    pub writing: Vec<(String, String)>,
}

pub struct RestoreQueueFile {
    pub keep: Arc<dyn Store>,
    pub stamp: String,
}

impl RestoreQueueFile {
    pub fn load(&self) -> Option<Queue> {
        todo!("S5: RestoreQueueFile.load")
    }

    pub fn save(&self, queue: &Queue) -> Result<(), crate::ports::PortError> {
        todo!("S5: RestoreQueueFile.save")
    }

    pub fn clear(&self) {
        todo!("S5: RestoreQueueFile.clear")
    }
}
