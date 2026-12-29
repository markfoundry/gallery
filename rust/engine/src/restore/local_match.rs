//! Kotlin `LocalMatch` and `library/PhoneCopies`: whether a backed-up file is on the phone already (ledger, then size,
//! then hash), and the phone's own copy a screen opens before the bucket's.
#![allow(unused_variables, dead_code)]

use crate::entry::CloudEntry;
use crate::library::rows::PhonePlace;
use crate::ports::{Ledger, PhoneSide};

pub fn place_of(entry: &CloudEntry, phone: &dyn PhoneSide, ledger: &dyn Ledger, target: &str) -> PhonePlace {
    todo!("S5: LocalMatch")
}
