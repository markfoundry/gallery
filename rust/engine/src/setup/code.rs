//! Kotlin `CloudCode` and `CloudCrypto`: the recovery code as the engine holds it (over `gcb_core::code`) and the keys
//! derived from it.
#![allow(unused_variables, dead_code)]

use gcb_core::code::CodeBytes;

/// The key that seals `k`, derived from the code.
pub fn code_key(code: &CodeBytes) -> zeroize::Zeroizing<[u8; 32]> {
    todo!("S2: CloudCrypto.codeKey")
}
