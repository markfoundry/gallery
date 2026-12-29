//! Kotlin `CloudChunks` and `ChunkSource`: a sealed original read by chunk ranges (a video seeks without the whole file).
#![allow(unused_variables, dead_code)]

use crate::error::{CloudWhy, OpenWhy};

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct ChunkError {
    pub why: OpenWhy,
    pub refused: Option<CloudWhy>,
    pub need_bytes: u64,
}

/// A video's plain bytes by range (Kotlin `ChunkSource`), exported to the host's player as an object.
pub trait ChunkSource: Send + Sync {
    fn length(&self) -> u64;
    fn read(&self, offset: u64, len: u64) -> Result<Vec<u8>, ChunkError>;
    fn close(&self);
}
