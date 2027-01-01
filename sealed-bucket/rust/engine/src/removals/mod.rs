//! Row 9, the writer of deletions (Kotlin `Removals.kt`, `RemovalFiles.kt`, `RemovalRules.kt`; spec/CLOUD_DELETE.md
//! sections 3.7 and 5): the only code that writes a tombstone, raises the marker for one, puts an item back or starts the
//! purge (`crate::purge`, its step 6).

pub mod files;
pub mod rules;
pub mod writer;
