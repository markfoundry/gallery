//! Kotlin `ServiceRegistrar` and `ShareRegistrar`: registering a share with the owner's service over a `ShareDoor` (the
//! owner's claim of 256 random bits, base64url) so the short address works.
#![allow(unused_variables, dead_code)]

use crate::ports::ShareDoor;
use std::sync::Arc;

pub struct ServiceRegistrar {
    pub door: Arc<dyn ShareDoor>,
    /// The owner's claim on the service (43 base64url characters); wiped on drop.
    pub claim: zeroize::Zeroizing<String>,
}

impl ServiceRegistrar {
    pub fn register(&self, id: &str, manifest_url: &str, expires_ms: i64) -> Result<(), crate::ports::NetError> {
        todo!("S5: ServiceRegistrar.register")
    }

    pub fn unregister(&self, id: &str) -> Result<(), crate::ports::NetError> {
        todo!("S5: ServiceRegistrar.unregister")
    }
}
