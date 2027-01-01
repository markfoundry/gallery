//! Stream S1, the bucket client: S3 calls over a `Door`, listing, retries, the error map, the gateway (consent and
//! signing over the host's `Transport`), the bucket's own clock, the versions of a name with the one erase and the copy
//! back (`erase`, for the purge alone) and the `repo.json` and `k` checks. Kotlin: S3Client, CloudFailures (CloudErrors),
//! ThrottleGate, net/BucketGateway, net/BucketPolicy, net/BucketEndpoint (in `crate::destination`).

pub mod client;
pub mod clock;
pub mod erase;
pub mod errors;
pub mod gateway;
pub mod listing;
pub mod repo_check;
pub mod retry;
