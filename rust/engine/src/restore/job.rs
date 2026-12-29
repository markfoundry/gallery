//! Kotlin `RestoreJob` and `RestoreSession`: the restore screen's and the worker's object. Plain, `Send + Sync`.
#![allow(unused_variables, dead_code)]

use crate::cancel::Cancel;
use crate::entry::CloudEntry;
use crate::error::{CloudWhy, RestoreRefusal, RestoreStatus};
use crate::library::visit::LibraryHost;
use crate::repository::Repository;
use std::sync::Arc;

/// Kotlin `RestoreState`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct RestoreState {
    pub status: RestoreStatus,
    pub total: u32,
    pub done: u32,
    pub failed: u32,
    pub bytes_left: u64,
}

/// Kotlin `RestoreJob.Run`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum RestoreRun {
    Ended(RestoreState),
    Cannot(Option<CloudWhy>),
    NoQueue,
}

pub struct RestoreJob {
    pub repo: Arc<Repository>,
    pub parts: LibraryHost,
    pub cancel: Arc<Cancel>,
}

impl RestoreJob {
    /// Checks the phone can take `entries`, then queues them.
    pub fn queue(&self, entries: Vec<CloudEntry>, allow_metered: bool) -> Result<RestoreState, RestoreRefusal> {
        todo!("S5: RestoreJob.queue")
    }

    /// One pass of the worker.
    pub fn run(&self) -> RestoreRun {
        todo!("S5: RestoreJob.run")
    }

    pub fn state(&self) -> Option<RestoreState> {
        todo!("S5: RestoreJob.state")
    }

    pub fn clear(&self) {
        todo!("S5: RestoreJob.clear")
    }
}
