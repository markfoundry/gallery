//! Kotlin `CloudSecrets`: the secrets of a cloud destination in one file of `Host.keep` (`cloud-secrets.bin`), sealed by the
//! host's device key (`SecretWrap`, authenticated data `gcb1/secrets`): the key id, the application key, the recovery code
//! (for "show the code again"), the master key and the place they are for. The plaintext is the JSON the Kotlin app wrote,
//! `{"k":..,"s":..,"c":"<code text>","m":"<base64>","t":"<target id>"}`, so a phone that updates keeps its key.

use crate::bucket::gateway::AccessKeys;
use crate::entry::JsonObject;
use crate::ports::{PortError, SecretWrap, Store};
use crate::setup::code::{CloudCode, Parsed};
use gcb_core::json::{self, Value};
use std::sync::Arc;
use zeroize::Zeroizing;

pub const FILE: &str = "cloud-secrets.bin";
/// What a Kotlin build wrote beside the file before its rename (removed by `clear`).
const TMP: &str = "cloud-secrets.bin.tmp";
const AD: &[u8] = b"gcb1/secrets";

/// What the file holds. Never prints itself.
pub struct Saved {
    pub access: AccessKeys,
    pub code: CloudCode,
    pub master: Zeroizing<[u8; 32]>,
    /// The destination these are for (`Destination::target_id`); empty in a file an earlier build made.
    pub target_id: String,
}

impl core::fmt::Debug for Saved {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("CloudSecrets.Saved(hidden)")
    }
}

pub struct CloudSecrets {
    pub keep: Arc<dyn Store>,
    pub wrap: Arc<dyn SecretWrap>,
}

impl CloudSecrets {
    pub fn new(keep: Arc<dyn Store>, wrap: Arc<dyn SecretWrap>) -> CloudSecrets {
        CloudSecrets { keep, wrap }
    }

    pub fn exists(&self) -> bool {
        matches!(self.keep.read(FILE.to_owned()), Ok(Some(_)))
    }

    /// Seals and keeps the secrets over what was there; a seal or a write that fails leaves the old file as it was.
    pub fn save(&self, access: &AccessKeys, code: &CloudCode, master: &[u8; 32], target_id: &str) -> Result<(), PortError> {
        // Every copy of the code and the key made here is wiped (Kotlin zeroes its JSON after sealing); the plaintext goes to
        // the port without another copy.
        let (code_text, m) = (Zeroizing::new(code.text()), Zeroizing::new(std_b64_encode(&master[..])));
        let mut plain = Zeroizing::new(JsonObject::new().text("k", &access.key_id).text("s", &access.sk).text("c", &code_text).text("m", &m).text("t", target_id).finish().into_bytes());
        let sealed = self.wrap.seal(std::mem::take(&mut *plain), AD.to_vec())?;
        self.keep.replace(FILE.to_owned(), sealed)
    }

    /// The secrets, or `None` when none are saved or the phone's key cannot open them (a restored or reset phone, a
    /// changed file): never a bucket error.
    pub fn load(&self) -> Option<Saved> {
        let sealed = self.keep.read(FILE.to_owned()).ok()??;
        let plain = Zeroizing::new(self.wrap.open(sealed, AD.to_vec()).ok()?);
        let o = json::parse_bytes(&plain).ok()?;
        let text = |key: &str| match o.get(key) {
            Some(Value::Str(s)) => Some(Zeroizing::new(s.clone())),
            _ => None,
        };
        let Parsed::Ok(code) = CloudCode::parse(&text("c")?) else { return None };
        let m = std_b64_decode(&text("m")?)?;
        // A key of another length is no key: kept as zeros, which nothing uses (`repo::usable`).
        let mut master = Zeroizing::new([0u8; 32]);
        if m.len() == master.len() {
            master.copy_from_slice(&m);
        }
        let access = AccessKeys { key_id: text("k")?.to_string(), sk: text("s")? };
        Some(Saved { access, code, master, target_id: text("t").map(|t| t.to_string()).unwrap_or_default() })
    }

    /// Forgets the secrets (the device key behind `wrap` stays).
    pub fn clear(&self) {
        let _ = self.keep.delete(FILE.to_owned());
        let _ = self.keep.delete(TMP.to_owned());
    }
}

/// Standard base64 with padding, as `java.util.Base64.getEncoder()` writes it.
fn std_b64_encode(bytes: &[u8]) -> String {
    let mut s: String = gcb_core::b64::encode(bytes).chars().map(|c| match c {
        '-' => '+',
        '_' => '/',
        c => c,
    }).collect();
    while s.len() % 4 != 0 {
        s.push('=');
    }
    s
}

/// Standard base64, padding optional, as `java.util.Base64.getDecoder()` reads it. The url-safe letters are refused.
fn std_b64_decode(text: &str) -> Option<Zeroizing<Vec<u8>>> {
    let body = match text.find('=') {
        Some(at) => {
            let pad = &text[at..];
            if text.len() % 4 != 0 || pad.len() > 2 || pad.bytes().any(|c| c != b'=') {
                return None;
            }
            &text[..at]
        }
        None => text,
    };
    if body.bytes().any(|c| c == b'-' || c == b'_') {
        return None;
    }
    let url: String = body.chars().map(|c| match c {
        '+' => '-',
        '/' => '_',
        c => c,
    }).collect();
    gcb_core::b64::decode(&url).ok().map(Zeroizing::new)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn base64_is_the_jdks_standard_form() {
        for n in 0..40usize {
            let bytes: Vec<u8> = (0..n).map(|i| (i * 37 + 250) as u8).collect();
            let text = std_b64_encode(&bytes);
            assert_eq!(text.len() % 4, 0);
            assert_eq!(std_b64_decode(&text).as_deref().map(Vec::as_slice), Some(&bytes[..]));
            assert_eq!(std_b64_decode(text.trim_end_matches('=')).as_deref().map(Vec::as_slice), Some(&bytes[..]), "padding is optional");
        }
        assert_eq!(std_b64_encode(&[0xfb, 0xff]), "+/8=");
        assert!(std_b64_decode("-_8=").is_none());
        assert!(std_b64_decode("+/8==").is_none());
        assert!(std_b64_decode("+/=8").is_none());
    }
}
