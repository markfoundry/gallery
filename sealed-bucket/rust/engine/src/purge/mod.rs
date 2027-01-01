//! Row 10, the purge (Kotlin `Purge.kt`; spec/CLOUD_DELETE.md section 6): the only code that takes anything out of a
//! bucket. `types` is what it shares with the writer of deletions (`removals`), which runs it as its step 6.

pub mod types;

/// The purge the writer of deletions runs. Until row 10 lands: one that erases nothing and fails.
pub fn step() -> Box<dyn types::PurgeStep> {
    Box::new(types::NoPurge)
}
