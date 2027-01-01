//! The cloud backup engine (docs/RUST_CORE.md): setup, backup, library, restore and share, over the format layer in
//! `gcb-core` and the host's ports (`ports`). std only: no async runtime, no network or file crate (`check-no-net.sh`).
//! Every module is declared here once; a stream fills its own files and never edits this one.
#![forbid(unsafe_code)]

pub mod cancel;
pub mod destination;
pub mod entry;
pub mod error;
pub mod index_view;
pub mod md5;
pub mod ports;
pub mod repository;

/// S1: the bucket client.
pub mod bucket;
/// S2: setup and keys, the device caches.
pub mod setup;
/// S3: the backup engine.
pub mod backup;
/// S4: the library reader.
pub mod library;
/// S5: restore.
pub mod restore;
/// S5: share links.
pub mod share;
/// Stage 5: the writer of deletions (row 9).
pub mod removals;
/// Stage 5: the purge (row 10).
pub mod purge;

/// The in-memory bucket and host ports the tests share.
#[cfg(any(test, feature = "testkit"))]
pub mod testkit;
