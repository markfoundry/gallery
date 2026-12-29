//! Kotlin `RestoreEngine`: one pass over the queue. Each item is fetched by range, opened, written to a pending row with
//! `PhoneSide::write_at`, dated and published; a stop leaves the queue as it was.
#![allow(unused_variables, dead_code)]

use crate::cancel::Cancel;
use crate::error::RestoreWhy;
use crate::library::reader::CloudReader;
use crate::ports::PhoneSide;
use crate::restore::queue::RestoreQueueFile;
use std::sync::Arc;

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct RestorePass {
    pub restored: u32,
    pub failed: Vec<(String, RestoreWhyCode)>,
}

/// `RestoreWhy` as a pass reports it per item id.
pub type RestoreWhyCode = RestoreWhy;

pub struct RestoreEngine {
    pub reader: Arc<CloudReader>,
    pub phone: Arc<dyn PhoneSide>,
    pub queue: RestoreQueueFile,
}

impl RestoreEngine {
    pub fn run(&self, cancel: &Arc<Cancel>) -> RestorePass {
        todo!("S5: RestoreEngine.run")
    }
}

impl Default for RestoreWhyCode {
    fn default() -> RestoreWhyCode {
        RestoreWhy::NotWritten
    }
}
