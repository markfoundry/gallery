//! Kotlin `UploadSlots`: how many uploads run at once within a memory budget (a large file takes several slots).
#![allow(unused_variables, dead_code)]

use std::sync::{Condvar, Mutex};

pub const DEFAULT_UPLOADS: u32 = 4;

pub struct UploadSlots {
    slots: u32,
    memory_budget: u64,
    used: Mutex<(u32, u64)>,
    freed: Condvar,
}

impl UploadSlots {
    pub fn new(slots: u32, memory_budget: u64) -> UploadSlots {
        UploadSlots { slots, memory_budget, used: Mutex::new((0, 0)), freed: Condvar::new() }
    }

    /// Waits for room for a file of `size`; false when stopped.
    pub fn take(&self, size: u64, cancel: &crate::cancel::Cancel) -> bool {
        todo!("S3: UploadSlots.take")
    }

    pub fn give(&self, size: u64) {
        todo!("S3: UploadSlots.give")
    }
}
