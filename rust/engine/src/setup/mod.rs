//! Stream S2, setup and keys: making or joining a backup in a bucket, the recovery code, the secrets file, and the
//! device caches' policy. Kotlin: BucketSetup, CloudSetup, CloudSecrets, CloudCode, CloudCrypto, Repository (in
//! `crate::repository`), LibraryCaches, CachePolicy, ChunkCache, SealedStore.

pub mod bucket_setup;
pub mod caches;
pub mod cloud_setup;
pub mod code;
pub mod secrets;
