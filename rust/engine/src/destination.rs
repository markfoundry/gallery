//! Where a backup lives and what the user may type for it (Kotlin `Destination` and `net.BucketEndpoint`). Stream S1.
#![allow(unused_variables, dead_code)]

/// A bucket folder. `target_id` is the ledger's id and the input of the stamp: its string must never change.
#[derive(Clone, PartialEq, Eq)]
pub struct Destination {
    pub host: String,
    pub bucket: String,
    pub prefix: String,
    pub region: String,
}

impl Destination {
    /// Kotlin `BackupTargetIds.cloud(host, bucket, prefix)`.
    pub fn target_id(&self) -> String {
        todo!("S1: BackupTargetIds.cloud")
    }
}

/// No part of the place, so a log line that prints a destination names no endpoint, bucket or folder.
impl core::fmt::Debug for Destination {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("Destination")
    }
}

/// What `endpoint_host` makes of a typed host.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum HostCheck {
    Ok(String),
    Empty,
    NotHttps,
    HasPortPathOrUser,
    NotAName,
    AnAddress,
}

/// Kotlin `BucketEndpoint.host`.
pub fn endpoint_host(text: &str) -> HostCheck {
    todo!("S1: BucketEndpoint.host")
}

/// Kotlin `BucketEndpoint.bucket`.
pub fn bucket_name(text: &str) -> Option<String> {
    todo!("S1: BucketEndpoint.bucket")
}

/// Kotlin `BucketEndpoint.prefix`: empty or `a/b/`.
pub fn folder_prefix(text: &str) -> Option<String> {
    todo!("S1: BucketEndpoint.prefix")
}

/// Kotlin `BucketEndpoint.region`.
pub fn region(text: &str) -> Option<String> {
    todo!("S1: BucketEndpoint.region")
}
