//! Kotlin `CloudSecrets`: the secrets file in `Host.keep` (the place, the access key pair, the code, the master key), sealed
//! with the host's `SecretWrap`. A file that does not open is `CloudWhy::NoSecrets`, never a bucket error.
#![allow(unused_variables, dead_code)]

use crate::bucket::gateway::AccessKeys;
use crate::destination::Destination;
use crate::error::CloudWhy;
use crate::ports::{SecretWrap, Store};
use std::sync::Arc;

pub const FILE: &str = "cloud-secrets.bin";

/// What the file holds.
pub struct Saved {
    pub to: Destination,
    pub access: AccessKeys,
    pub code: gcb_core::code::CodeBytes,
    pub master: zeroize::Zeroizing<[u8; 32]>,
}

pub struct CloudSecrets {
    pub keep: Arc<dyn Store>,
    pub wrap: Arc<dyn SecretWrap>,
}

impl CloudSecrets {
    /// `Ok(None)` when nothing is saved, `Err(NoSecrets)` when the file does not open.
    pub fn load(&self) -> Result<Option<Saved>, CloudWhy> {
        todo!("S2: CloudSecrets.load")
    }

    pub fn save(&self, saved: &Saved) -> Result<(), CloudWhy> {
        todo!("S2: CloudSecrets.save")
    }

    pub fn clear(&self) {
        todo!("S2: CloudSecrets.clear")
    }
}
