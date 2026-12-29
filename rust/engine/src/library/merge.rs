//! Kotlin `IndexMerge`: entries from many segments and phones merged into one row per file (newest wins, deletes hide).
#![allow(unused_variables, dead_code)]

use crate::entry::CloudEntry;

pub fn merge(entries: Vec<CloudEntry>) -> Vec<CloudEntry> {
    todo!("S4: IndexMerge.merge")
}
