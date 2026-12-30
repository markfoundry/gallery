//! DEDUP.md sections 3 and 4: the SHA-256 of a file's content, streamed through the host's buffer. A hash counts only for the
//! file as planned: exactly the planned number of bytes (the host also checks the file did not change while it was read).

use crate::crypto::Sha;
use crate::{Error, Result};

/// The SHA-256 of `data` in one call.
pub fn sha256(data: &[u8]) -> [u8; 32] {
    crate::crypto::sha256(data)
}

/// The SHA-256 of `data` as 64 lower-case hex characters (an entry's `h256`, a request's payload hash).
pub fn sha256_hex(data: &[u8]) -> String {
    crate::to_hex(&sha256(data))
}

pub struct ContentHasher {
    sha: Sha,
    expected: u64,
    seen: u64,
}

impl ContentHasher {
    /// A hasher for content the plan says is `expected` bytes long.
    pub fn new(expected: u64) -> Self {
        ContentHasher { sha: Sha::default(), expected, seen: 0 }
    }

    pub fn push(&mut self, data: &[u8]) {
        self.sha.update(data);
        self.seen = self.seen.saturating_add(data.len() as u64);
    }

    /// The hash in hex, or a refusal when the content was not the planned length.
    pub fn finish(self) -> Result<String> {
        if self.seen != self.expected {
            return Err(Error::Refused("the content is not the length it was said to be"));
        }
        Ok(crate::to_hex(&self.sha.finish()))
    }
}
