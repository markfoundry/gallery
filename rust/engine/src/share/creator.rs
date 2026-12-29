//! Kotlin `ShareCreator`: a share's manifest sealed and uploaded beside its items, presigned with `gcb_core::sigv4`.
#![allow(unused_variables, dead_code)]

use crate::entry::CloudEntry;
use crate::error::CloudError;

#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ShareCreated {
    pub id: String,
    /// The link to send (its fragment holds the share key).
    pub url: String,
    pub expires_ms: i64,
}

pub fn create(items: &[CloudEntry], days: u32, title: Option<&str>) -> Result<ShareCreated, CloudError> {
    todo!("S5: ShareCreator.create")
}
