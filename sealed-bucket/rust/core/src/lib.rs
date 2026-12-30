//! The cloud backup format (docs/CLOUD_BACKUP.md sections 2 to 5, spec/WEB_SHARING.md sections 3 and 4) as a sans-io core:
//! bytes in, bytes or request descriptions out. No sockets, no files, no clock of its own (the host passes the time in).
#![forbid(unsafe_code)]

pub mod b64;
pub mod code;
pub mod container;
mod crypto;
pub mod format;
pub mod hash;
pub mod index;
pub mod json;
pub mod keys;
pub mod repo;
pub mod share;
pub mod sigv4;
pub mod view;

#[cfg(feature = "os-random")]
pub use crypto::random;

/// Why something was refused. Never carries a key, a name, an id or a byte of content.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[non_exhaustive]
pub enum Error {
    /// Bytes no writer of this version makes: a header, a length, a block, a JSON text, a line, a link.
    Damaged(&'static str),
    /// An AES-GCM tag that does not verify: a wrong key, a changed byte, a chunk out of place or cut.
    Tag,
    /// Made by a newer version of the format (a manifest's `sv` above 1, a marker's `gcb` above 2).
    Newer,
    /// A caller's mistake: an argument out of range, a stream of another length than promised.
    Refused(&'static str),
    /// The operating system gave no random bytes.
    NoRandom,
    /// A typed recovery code that is not 32 characters once tidied.
    CodeLength(usize),
    /// A typed recovery code with a character outside the alphabet.
    CodeCharacter(char),
    /// A typed recovery code whose checksum does not match.
    CodeChecksum,
    /// A correct Vault code, typed where the cloud backup's code is asked for.
    VaultCode,
}

impl core::fmt::Display for Error {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        match self {
            Error::Damaged(why) => write!(f, "damaged: {why}"),
            Error::Tag => f.write_str("the authentication tag does not verify"),
            Error::Newer => f.write_str("made by a newer version"),
            Error::Refused(why) => write!(f, "refused: {why}"),
            Error::NoRandom => f.write_str("no random bytes"),
            Error::CodeLength(n) => write!(f, "a recovery code has 32 characters, not {n}"),
            Error::CodeCharacter(_) => f.write_str("a character that is not in a recovery code"),
            Error::CodeChecksum => f.write_str("the recovery code's checksum does not match"),
            Error::VaultCode => f.write_str("a Vault code, not a cloud backup code"),
        }
    }
}

impl std::error::Error for Error {}

pub type Result<T> = core::result::Result<T, Error>;

/// Lower-case hex, as the format writes ids and hashes.
pub fn to_hex(bytes: &[u8]) -> String {
    let digit = |n: u8| char::from_digit(u32::from(n), 16).unwrap_or('0');
    let mut s = String::with_capacity(bytes.len() * 2);
    for b in bytes {
        s.push(digit(b >> 4));
        s.push(digit(b & 15));
    }
    s
}

/// Lower-case hex only: upper case is another name in a bucket.
pub fn from_hex(text: &str) -> Result<Vec<u8>> {
    let val = |c: u8| match c {
        b'0'..=b'9' => Ok(c - b'0'),
        b'a'..=b'f' => Ok(c - b'a' + 10),
        _ => Err(Error::Damaged("not lower-case hex")),
    };
    let t = text.as_bytes();
    let (pairs, rest) = t.as_chunks::<2>();
    if !rest.is_empty() {
        return Err(Error::Damaged("not lower-case hex"));
    }
    pairs.iter().map(|[hi, lo]| Ok(val(*hi)? << 4 | val(*lo)?)).collect()
}

/// Exactly `N` bytes of lower-case hex (`2 N` characters).
pub fn hex_array<const N: usize>(text: &str) -> Result<[u8; N]> {
    from_hex(text)?.try_into().map_err(|_| Error::Damaged("not the length of an id"))
}
