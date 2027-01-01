//! Row 10, the purge (Kotlin `Purge.kt`; spec/CLOUD_DELETE.md section 6): the only code that takes anything out of a
//! bucket. `types` is what it shares with the writer of deletions (`removals`), which runs it as its step 6. `run` is the
//! one file that may name the bucket's erase (`tests/st2_one_eraser.rs` holds it to that). Nothing here is reached by a
//! backup, a restore, the library, a setup or the host's facade.

pub mod run;
pub mod types;

/// The purge the writer of deletions runs.
pub fn step() -> Box<dyn types::PurgeStep> {
    run::step()
}
