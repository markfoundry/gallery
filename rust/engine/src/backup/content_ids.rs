//! Kotlin `ContentIds` and `ContentSource`: what the bucket already holds by content (docs/DEDUP.md section 3), read once a
//! run before the first upload; a list that cannot be read is `None` and the run uploads as before.
#![allow(unused_variables, dead_code)]

use std::collections::HashMap;

#[derive(Debug, Clone, PartialEq, Eq, Default)]
pub struct ContentIds {
    /// Content hash (hex SHA-256) to object id.
    pub by_hash: HashMap<String, String>,
}

impl ContentIds {
    pub fn id_of(&self, sha256: &str) -> Option<&str> {
        todo!("S3: ContentIds.idOf")
    }
}

pub trait ContentSource: Send + Sync {
    fn read(&self) -> Option<ContentIds>;
}
