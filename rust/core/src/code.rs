//! CLOUD_BACKUP.md section 2: the recovery code. 32 Crockford base32 characters for the 16-byte secret and a 4-byte checksum.

use crate::crypto::{same, sha256};
use crate::{Error, Result};
use zeroize::Zeroizing;

const ALPHABET: &[u8; 32] = b"0123456789ABCDEFGHJKMNPQRSTVWXYZ";
const LENGTH: usize = 32;

/// The code's 16 raw bytes (the HKDF input), wiped when dropped.
pub type CodeBytes = Zeroizing<[u8; 16]>;

fn checksum(label: &[u8], raw: &[u8; 16]) -> [u8; 4] {
    let h = sha256(&[label, raw].concat());
    h.first_chunk::<4>().copied().unwrap_or_default()
}

fn value_of(c: u8) -> Option<u32> {
    ALPHABET.iter().position(|a| *a == c).and_then(|p| u32::try_from(p).ok())
}

/// ASCII only, as the app does: a to z upper-cased one by one, space, `-`, tab, `\n` and `\r` dropped, O as 0, I and L as 1.
/// (The spec says "upper-case it"; a language-aware upper case would read a dotless i as I and so as 1.)
pub fn normalize(input: &str) -> Zeroizing<String> {
    Zeroizing::new(
        input
            .chars()
            .filter(|c| !matches!(c, ' ' | '-' | '\t' | '\n' | '\r'))
            .map(|c| match c.to_ascii_uppercase() {
                'O' => '0',
                'I' | 'L' => '1',
                u => u,
            })
            .collect(),
    )
}

/// The secret of a typed code. A correct Vault code without a `\r` is told apart ([`Error::VaultCode`]); checksums are compared in
/// constant time.
pub fn parse(input: &str) -> Result<CodeBytes> {
    let clean = normalize(input);
    if let Some(bad) = clean.chars().find(|c| !c.is_ascii() || value_of(*c as u8).is_none()) {
        return Err(Error::CodeCharacter(bad));
    }
    if clean.len() != LENGTH {
        return Err(Error::CodeLength(clean.chars().count()));
    }
    let mut bytes = Zeroizing::new([0u8; 20]);
    let (mut acc, mut bits, mut at) = (0u32, 0, 0usize);
    for c in clean.bytes() {
        acc = (acc << 5 | value_of(c).unwrap_or(0)) & 0xfff;
        bits += 5;
        if bits >= 8 {
            bits -= 8;
            if let Some(slot) = bytes.get_mut(at) {
                *slot = (acc >> bits) as u8;
            }
            at += 1;
        }
    }
    let (head, check) = bytes.split_at(16);
    let mut raw = CodeBytes::default();
    raw.copy_from_slice(head);
    if same(check, &checksum(b"gcb1/recovery-check", &raw)) {
        Ok(raw)
    } else if !input.contains('\r') && same(check, &checksum(b"pv1/recovery-check", &raw)) {
        // As the app tells a Vault code apart: only when the Vault's own reading takes the input, and that reading drops no `\r` (Kotlin's
        // RecoveryCode.normalize), so a Vault code pasted with Windows line ends is a wrong checksum, not a Vault code.
        Err(Error::VaultCode)
    } else {
        Err(Error::CodeChecksum)
    }
}

/// The code as the app shows it: 8 groups of 4.
pub fn format(raw: &[u8; 16]) -> Zeroizing<String> {
    let all = Zeroizing::new([&raw[..], &checksum(b"gcb1/recovery-check", raw)].concat());
    let (mut acc, mut bits, mut out) = (0u32, 0, Zeroizing::new(String::with_capacity(LENGTH + 7)));
    for b in all.iter() {
        acc = (acc << 8 | u32::from(*b)) & 0xfff;
        bits += 8;
        while bits >= 5 {
            bits -= 5;
            if !out.is_empty() && out.len() % 5 == 4 {
                out.push('-');
            }
            out.push(ALPHABET.get((acc >> bits & 31) as usize).map_or('0', |c| char::from(*c)));
        }
    }
    out
}

/// A fresh code's secret from the operating system.
#[cfg(feature = "os-random")]
pub fn random() -> Result<CodeBytes> {
    let mut s = CodeBytes::default();
    crate::crypto::random(&mut s[..])?;
    Ok(s)
}
