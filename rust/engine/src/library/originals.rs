//! Kotlin `CloudOriginals` and `OriginalOpener`: an original fetched, opened and kept in the sealed cache.
#![allow(unused_variables, dead_code)]

use crate::error::{CloudWhy, OpenWhy};

/// Kotlin `OpenResult`. `InCache` names a file of `Host.cache` the host resolves with `Store::locate`.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum OpenResult {
    InMemory(Vec<u8>),
    InCache { name: String },
    Failed { why: OpenWhy, refused: Option<CloudWhy>, need_bytes: u64 },
}
