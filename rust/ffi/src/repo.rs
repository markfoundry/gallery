//! The key object `k` and repo.json's check, both made from the recovery code's 16-byte secret.

use crate::{FfiError, key_of, refused};
use gcb_core::{container, keys};
use zeroize::Zeroizing;

fn code_raw_of(code_raw: Vec<u8>) -> Result<Zeroizing<[u8; 16]>, FfiError> {
    let code_raw = Zeroizing::new(code_raw);
    code_raw.as_slice().try_into().map(Zeroizing::new).map_err(|_| refused("a code's secret is 16 bytes"))
}

/// `k`: M wrapped under a key from the code's secret, with a fresh salt.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn seal_key_object(code_raw: Vec<u8>, master: Vec<u8>) -> Result<Vec<u8>, FfiError> {
    let master = key_of(&Zeroizing::new(master))?;
    Ok(container::seal_key_object(&*code_raw_of(code_raw)?, &master)?)
}

/// M from `k` (a copy the caller wipes), as Kotlin's CloudRepo.unwrapMaster. A wrong code is [`FfiError::Tag`]; a plaintext that
/// is not a version 1 key is [`FfiError::Damaged`]; a key of zeros is returned as it is, and the caller refuses it (CloudRepo.usable).
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn open_key_object(code_raw: Vec<u8>, sealed: Vec<u8>) -> Result<Vec<u8>, FfiError> {
    Ok(container::unwrap_master(&*code_raw_of(code_raw)?, &sealed)?.to_vec())
}

/// repo.json's `check` for this code, base64url.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn repo_check(code_raw: Vec<u8>) -> Result<String, FfiError> {
    Ok(keys::repo_check(&*code_raw_of(code_raw)?))
}

/// Whether repo.json's `check` is this code's, compared in constant time.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn repo_check_matches(code_raw: Vec<u8>, check: String) -> Result<bool, FfiError> {
    Ok(keys::repo_check_matches(&*code_raw_of(code_raw)?, &check))
}
