//! Kotlin `net/BucketGateway` and `BucketPolicy`: the shipped `Door`. Asks `Consent` before every call, builds the
//! path-style https address, signs it with `gcb_core::sigv4` on its own clock (moved by `adjust_clock`) and hands the
//! request to the host's `Transport`. Never follows a redirect; refuses a header it cannot send.
#![allow(unused_variables, dead_code)]

use crate::destination::Destination;
use crate::ports::{Call, Clock, Consent, Door, NetError, Response, Transport};
use std::sync::Arc;
use zeroize::Zeroizing;

/// The bucket's access key pair. `sk` is wiped on drop and never printed.
#[derive(Clone)]
pub struct AccessKeys {
    pub key_id: String,
    pub sk: Zeroizing<String>,
}

impl core::fmt::Debug for AccessKeys {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("AccessKeys")
    }
}

pub struct Gateway {
    pub to: Destination,
    pub access: AccessKeys,
    pub transport: Arc<dyn Transport>,
    pub consent: Arc<dyn Consent>,
    pub clock: Arc<dyn Clock>,
}

impl Door for Gateway {
    fn host(&self) -> String {
        self.to.host.clone()
    }

    fn bucket(&self) -> String {
        self.to.bucket.clone()
    }

    fn send(&self, call: Call) -> Result<Response, NetError> {
        todo!("S1: BucketGateway.send")
    }

    fn now_ms(&self) -> i64 {
        todo!("S1: BucketGateway.nowMs")
    }

    fn adjust_clock(&self, server_ms: i64) {
        todo!("S1: BucketGateway.adjustClock")
    }

    fn cancel(&self) {
        todo!("S1: BucketGateway.cancel")
    }
}

/// The shipped `BucketDoors`: one `Gateway` per client over the host's transport.
pub struct GatewayDoors {
    pub transport: Arc<dyn Transport>,
    pub consent: Arc<dyn Consent>,
    pub clock: Arc<dyn Clock>,
}

impl crate::repository::BucketDoors for GatewayDoors {
    fn open(&self, to: Destination, access: AccessKeys) -> Option<Arc<dyn Door>> {
        todo!("S1: BucketGateway as BucketDoors")
    }
}
