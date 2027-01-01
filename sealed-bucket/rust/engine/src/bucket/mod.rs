//! Stream S1, the bucket client: S3 calls over a `Door`, listing, retries, the error map, the gateway (consent and
//! signing over the host's `Transport`) and the `repo.json` and `k` checks. Kotlin: S3Client, CloudFailures (CloudErrors),
//! ThrottleGate, net/BucketGateway, net/BucketPolicy, net/BucketEndpoint (in `crate::destination`).

pub mod client;
pub mod clock;
pub mod errors;
pub mod gateway;
pub mod listing;
pub mod repo_check;
pub mod retry;
