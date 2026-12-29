//! Kotlin `ShareLinks`: the share screen's object. Plain, `Send + Sync`.
#![allow(unused_variables, dead_code)]

use crate::entry::CloudEntry;
use crate::error::CloudWhy;
use crate::repository::Repository;
use crate::share::creator::ShareCreated;
use crate::share::list::ShareRecord;
use std::sync::Arc;

pub struct ShareLinks {
    pub repo: Arc<Repository>,
    pub doors: Arc<dyn crate::ports::ShareDoors>,
}

impl ShareLinks {
    pub fn make(&self, items: Vec<CloudEntry>, days: u32) -> Result<ShareCreated, CloudWhy> {
        todo!("S5: ShareLinks.make")
    }

    pub fn list(&self) -> Vec<ShareRecord> {
        todo!("S5: ShareLinks.list")
    }

    pub fn revoke(&self, id: String) -> Result<(), CloudWhy> {
        todo!("S5: ShareLinks.revoke")
    }
}
