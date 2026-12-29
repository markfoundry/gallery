//! The recovery code, with each verdict typed: the setup page says which one it is.

use crate::{FfiError, refused};
use gcb_core::{Error, code};
use zeroize::Zeroizing;

/// What a typed code reads as. Lengths count Unicode scalar values once the code is tidied; Kotlin counts UTF-16 units, so a
/// host that compares the two must count the same way.
#[derive(Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Enum))]
pub enum CodeRead {
    /// The code's 16 raw bytes, the secret it stands for (a copy the caller wipes).
    Ok { raw: Vec<u8> },
    /// Not 32 characters once tidied.
    WrongLength { characters: u32 },
    /// The first character outside the alphabet, as text.
    BadCharacter { character: String },
    /// The checksum does not match.
    BadChecksum,
    /// A correct Vault code, typed where the cloud backup's code is asked for.
    VaultCode,
}

impl core::fmt::Debug for CodeRead {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        match self {
            CodeRead::Ok { .. } => f.write_str("Ok(hidden)"),
            CodeRead::WrongLength { characters } => write!(f, "WrongLength({characters})"),
            CodeRead::BadCharacter { .. } => f.write_str("BadCharacter"),
            CodeRead::BadChecksum => f.write_str("BadChecksum"),
            CodeRead::VaultCode => f.write_str("VaultCode"),
        }
    }
}

/// The verdict on a typed code (tidied as [`code_normalize`] does).
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn code_parse(input: String) -> CodeRead {
    let input = Zeroizing::new(input);
    match code::parse(&input) {
        Ok(raw) => CodeRead::Ok { raw: raw.to_vec() },
        Err(Error::CodeLength(n)) => CodeRead::WrongLength { characters: u32::try_from(n).unwrap_or(u32::MAX) },
        Err(Error::CodeCharacter(c)) => CodeRead::BadCharacter { character: c.to_string() },
        Err(Error::VaultCode) => CodeRead::VaultCode,
        // The only other verdict parse gives.
        Err(_) => CodeRead::BadChecksum,
    }
}

/// The code of its 16 raw bytes as the app shows it: 8 groups of 4.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn code_format(raw: Vec<u8>) -> Result<String, FfiError> {
    let raw = Zeroizing::new(raw);
    let raw: Zeroizing<[u8; 16]> = Zeroizing::new(raw.as_slice().try_into().map_err(|_| refused("a code's secret is 16 bytes"))?);
    Ok(code::format(&raw).to_string())
}

/// A fresh code's 16 raw bytes from the operating system.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn code_random() -> Result<Vec<u8>, FfiError> {
    Ok(code::random()?.to_vec())
}

/// ASCII letters upper-cased, separators dropped, O as 0, I and L as 1.
#[cfg_attr(feature = "uniffi", uniffi::export)]
pub fn code_normalize(input: String) -> String {
    let input = Zeroizing::new(input);
    code::normalize(&input).to_string()
}
