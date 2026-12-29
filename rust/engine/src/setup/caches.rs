//! Kotlin `LibraryCaches`, `CachePolicy`, `ChunkCache` and `SealedStore`: what one destination keeps in `Host.cache`
//! (thumbnails, open originals, saved copies), sealed at rest, swept to the owner's cap, the most recently used kept.
#![allow(unused_variables, dead_code)]

use crate::ports::Store;
use std::sync::Arc;

/// The saved copies' default cap.
pub const DEFAULT_CAP: u64 = 2 * 1024 * 1024 * 1024;

/// How much the saved copies hold.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub struct SavedCopies {
    pub count: u64,
    pub bytes: u64,
}

/// A store whose files are sealed with a key of the destination's (Kotlin `SealedStore`).
pub struct SealedStore {
    pub store: Arc<dyn Store>,
    pub dir: String,
}

impl SealedStore {
    pub fn read(&self, name: &str) -> Option<Vec<u8>> {
        todo!("S2: SealedStore.read")
    }

    pub fn write(&self, name: &str, plain: &[u8]) -> bool {
        todo!("S2: SealedStore.write")
    }

    /// Deletes the least recently used files until the rest fit `cap`.
    pub fn sweep(&self, cap: u64) {
        todo!("S2: SealedStore.sweep")
    }

    pub fn usage(&self) -> SavedCopies {
        todo!("S2: SealedStore.usage")
    }
}
