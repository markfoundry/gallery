//! Kotlin `CloudCode` (and the parts of `CloudCrypto` and `vault/RecoveryCode` it uses): the recovery code of a cloud
//! backup as the engine holds it, over `gcb_core::code`. 128 random bits and a 32-bit checksum, 32 Crockford base32
//! characters in 8 groups of 4, forgiving typing, and its own checksum label so a Vault code typed here is told apart.
//! The format never stores it; the phone keeps it sealed for "show the code again".

use crate::ports::{PortError, Rng};
use gcb_core::code::CodeBytes;
use zeroize::{Zeroize, Zeroizing};

const LENGTH: usize = 32;
const GROUP: usize = 4;

/// A cloud backup's recovery code. Its bytes are wiped on drop; it never prints itself.
pub struct CloudCode {
    secret: CodeBytes,
}

impl core::fmt::Debug for CloudCode {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("CloudCode(hidden)")
    }
}

/// What a typed code is (Kotlin `CloudCode.Parsed`).
#[derive(Debug)]
pub enum Parsed {
    Ok(CloudCode),
    WrongLength(u32),
    BadCharacter(char),
    /// Every character is valid but one or more is mistyped.
    BadChecksum,
    /// A correct code of the Vault: not the code of a cloud backup.
    VaultCode,
}

impl PartialEq for Parsed {
    fn eq(&self, other: &Parsed) -> bool {
        match (self, other) {
            (Parsed::Ok(a), Parsed::Ok(b)) => a.secret[..] == b.secret[..],
            (Parsed::WrongLength(a), Parsed::WrongLength(b)) => a == b,
            (Parsed::BadCharacter(a), Parsed::BadCharacter(b)) => a == b,
            (Parsed::BadChecksum, Parsed::BadChecksum) | (Parsed::VaultCode, Parsed::VaultCode) => true,
            _ => false,
        }
    }
}

impl CloudCode {
    /// A new code from the host's `Rng` (a host gets one only with its master key, through `SetupAttempt::new_keys`).
    pub fn generate(rng: &dyn Rng) -> Result<CloudCode, PortError> {
        let drawn = Zeroizing::new(rng.bytes(16)?);
        let mut secret = CodeBytes::default();
        if drawn.len() != secret.len() {
            return Err(PortError::Failed { what: "short random".to_owned() });
        }
        secret.copy_from_slice(&drawn);
        Ok(CloudCode { secret })
    }

    /// The code of these 16 bytes (tests, the vectors, a code read back from the secrets file).
    pub fn of_secret(raw: &[u8; 16]) -> CloudCode {
        CloudCode { secret: Zeroizing::new(*raw) }
    }

    /// The 16 bytes the keys are made from. Never leaves the engine.
    pub(crate) fn secret(&self) -> &[u8; 16] {
        &self.secret
    }

    /// The 8 groups of 4 characters.
    pub fn groups(&self) -> Vec<String> {
        let text = gcb_core::code::format(&self.secret);
        text.split('-').map(str::to_owned).collect()
    }

    /// The code with dashes, for display.
    pub fn text(&self) -> String {
        gcb_core::code::format(&self.secret).to_string()
    }

    /// The 4 characters the user types to confirm they saved the code.
    pub fn last_four(&self) -> String {
        self.groups().pop().unwrap_or_default()
    }

    pub fn matches_last_four(&self, input: &str) -> bool {
        *normalize(input) == self.last_four()
    }

    /// Each group spelled out for a screen reader: "K, 7, Q, M".
    pub fn for_speech(&self) -> Vec<String> {
        self.groups().iter().map(|g| g.chars().map(String::from).collect::<Vec<_>>().join(", ")).collect()
    }

    /// Another code of the same bytes, for a step that must not be wiped under by the one it was copied from.
    pub fn copy(&self) -> CloudCode {
        CloudCode::of_secret(&self.secret)
    }

    /// Zeroes the code's bytes: a wiped code opens nothing.
    pub fn wipe(&mut self) {
        self.secret.zeroize();
    }

    /// What was typed or pasted: ASCII letters upper-cased one by one, space, `-`, tab, `\n` and `\r` dropped, O as 0,
    /// I and L as 1; a Vault code is told apart.
    pub fn parse(input: &str) -> Parsed {
        match gcb_core::code::parse(input) {
            Ok(secret) => Parsed::Ok(CloudCode { secret }),
            Err(gcb_core::Error::CodeLength(n)) => Parsed::WrongLength(u32::try_from(n).unwrap_or(u32::MAX)),
            Err(gcb_core::Error::CodeCharacter(c)) => Parsed::BadCharacter(c),
            Err(gcb_core::Error::VaultCode) => Parsed::VaultCode,
            Err(_) => Parsed::BadChecksum,
        }
    }
}

/// The code as it is spelled (upper case, look-alikes mapped, no separators): what the last-four box compares.
pub fn normalize(input: &str) -> Zeroizing<String> {
    gcb_core::code::normalize(input)
}

/// What the entry field shows while typing: normalised, at most 32 characters, a dash after every 4.
pub fn format_partial(input: &str) -> String {
    let clean = normalize(input);
    let chars: Vec<char> = clean.chars().take(LENGTH).collect();
    chars.chunks(GROUP).map(|g| g.iter().collect::<String>()).collect::<Vec<_>>().join("-")
}
