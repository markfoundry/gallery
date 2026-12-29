//! Kotlin `CloudState`: the run state file in `Host.keep` (open multipart uploads, the last reconcile, the stamp).
#![allow(unused_variables, dead_code)]

use crate::ports::Store;
use std::sync::Arc;

pub const FILE: &str = "cloud-state.json";

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct State {
    pub stamp: String,
    pub reconciled_ms: i64,
    /// (key, upload id) of uploads begun and not finished.
    pub open_uploads: Vec<(String, String)>,
}

pub struct CloudState {
    pub keep: Arc<dyn Store>,
    pub stamp: String,
}

impl CloudState {
    pub fn load(&self) -> State {
        todo!("S3: CloudState.load")
    }

    pub fn save(&self, state: &State) -> Result<(), crate::ports::PortError> {
        todo!("S3: CloudState.save")
    }
}
