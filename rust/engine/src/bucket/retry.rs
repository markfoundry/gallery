//! The tries of a bucket call (Kotlin `S3Client`'s retry loop and `ThrottleGate`): a retryable answer waits on the
//! `Clock` and goes again, a 429 or 503 slows every upload thread through one shared gate, a stop ends the wait.
#![allow(unused_variables, dead_code)]

use crate::cancel::Cancel;
use crate::error::CloudError;
use crate::ports::Clock;

/// How many tries and how long between them.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Tries {
    pub max: u32,
    pub first_wait_ms: u64,
    pub max_wait_ms: u64,
}

/// One gate the upload threads share: a throttled answer holds them all for a while.
#[derive(Default)]
pub struct ThrottleGate {
    until_ms: std::sync::atomic::AtomicI64,
}

impl ThrottleGate {
    pub fn hold(&self, until_ms: i64) {
        todo!("S1: ThrottleGate.hold")
    }

    /// Waits until the gate opens; false when stopped.
    pub fn pass(&self, clock: &dyn Clock, cancel: &std::sync::Arc<Cancel>) -> bool {
        todo!("S1: ThrottleGate.pass")
    }
}

/// Runs `call` until it works, fails for good, or the tries are used up.
pub fn with_tries<T>(tries: &Tries, clock: &dyn Clock, cancel: &std::sync::Arc<Cancel>, call: impl FnMut() -> Result<T, CloudError>) -> Result<T, CloudError> {
    todo!("S1: S3Client retry loop")
}
