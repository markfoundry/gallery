//! Kotlin `ThumbStore` and `ThumbSource`: thumbnails fetched, opened and kept in the sealed cache.
#![allow(unused_variables, dead_code)]

use crate::error::{CloudWhy, OpenWhy};

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum ThumbResult {
    Jpeg(Vec<u8>),
    None,
    Damaged,
    Unavailable { why: OpenWhy, refused: Option<CloudWhy> },
}
