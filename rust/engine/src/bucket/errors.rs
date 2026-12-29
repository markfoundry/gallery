//! Kotlin `CloudErrors`: a status, an S3 error code and a door's `NetError` to a `CloudError` the caller acts on.
#![allow(unused_variables, dead_code)]

use crate::error::CloudError;
use crate::ports::{NetError, Response};

/// The S3 error code in an error body (`<Code>...</Code>`), if any.
pub fn error_code(error_body: &[u8]) -> Option<String> {
    todo!("S1: CloudErrors.code")
}

/// What a non-2xx answer means for a call to `key` (None for a bucket-level call).
pub fn of_response(response: &Response, key: Option<&str>) -> CloudError {
    todo!("S1: CloudErrors.of")
}

/// What a door's error means (consent, a redirect to another region, a stop, a broken connection).
pub fn of_net(e: &NetError) -> CloudError {
    todo!("S1: CloudErrors.ofNet")
}
