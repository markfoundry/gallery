//! The purge (spec/CLOUD_DELETE.md section 6; Kotlin `Purge.kt`): the only part of the engine that takes anything out of a
//! bucket. `run` is the one file that may name the bucket's erase (`tests/st2_one_eraser.rs` holds it to that); `types` is
//! what the writer of deletions and the purge hand each other. Nothing here is reached by a backup, a restore, the library,
//! a setup or the host's facade: only the writer of deletions runs it, after its own guards.

pub mod run;
pub mod types;
