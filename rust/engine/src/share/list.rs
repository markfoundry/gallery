//! Kotlin `ShareList` and `ShareRecord`: the saved list of links in `Host.keep`.
#![allow(unused_variables, dead_code)]

use crate::ports::Store;
use std::sync::Arc;

pub const FILE: &str = "cloud-shares.json";

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ShareRecord {
    pub id: String,
    pub made_ms: i64,
    pub expires_ms: i64,
    pub items: u32,
    pub title: Option<String>,
}

pub struct ShareList {
    pub keep: Arc<dyn Store>,
}

impl ShareList {
    pub fn load(&self) -> Vec<ShareRecord> {
        todo!("S5: ShareList.load")
    }

    pub fn save(&self, records: &[ShareRecord]) -> Result<(), crate::ports::PortError> {
        todo!("S5: ShareList.save")
    }
}
