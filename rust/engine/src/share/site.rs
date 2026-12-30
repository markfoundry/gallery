//! Kotlin `ShareSite` and `ShareSiteStore` (docs/WEB_SHARING.md section 7, Share links > Set up): the viewer's origin, the optional
//! owner claim of the share service (which answers on the same host), the host the user allowed it at (empty for none), and the
//! destination it belongs to. A tier 1 link needs the viewer only; a tier 2 link needs the claim and consent for this very host.
//! Changing the address to another host clears the consent. Kept in `Host.keep` as `share-site.bin`, sealed by the device key
//! (`SecretWrap`) with its own authenticated data. `Debug` says nothing.

use crate::ports::{PortError, SecretWrap, Store};
use crate::share::address;
use crate::share::org_json::{Obj, Wiped};
use gcb_core::json::{self, Value};
use std::sync::Arc;
use zeroize::Zeroizing;

/// The file's name in the kept folder.
pub const FILE: &str = "share-site.bin";
const AD: &[u8] = b"gcb1/share-site";

/// The owner claim as the service takes it: 256 random bits, base64url without padding (43 characters).
pub fn is_claim(text: &str) -> bool {
    text.len() == 43 && text.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'-' || c == b'_')
}

/// A site the store would not keep (a caller's mistake).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct NotASite;

#[derive(Clone, PartialEq, Eq)]
pub struct ShareSite {
    pub viewer: String,
    claim: Option<Zeroizing<String>>,
    pub consent_host: String,
    pub target_id: String,
}

impl core::fmt::Debug for ShareSite {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("ShareSite(hidden)")
    }
}

impl ShareSite {
    pub fn new(viewer: &str, claim: Option<&str>, consent_host: &str, target_id: &str) -> Result<ShareSite, NotASite> {
        if address::viewer(viewer).as_deref() != Some(viewer) || claim.is_some_and(|c| !is_claim(c)) {
            return Err(NotASite);
        }
        Ok(ShareSite { viewer: viewer.to_owned(), claim: claim.map(|c| Zeroizing::new(c.to_owned())), consent_host: consent_host.to_owned(), target_id: target_id.to_owned() })
    }

    /// The host of the viewer and of the share service.
    pub fn host(&self) -> String {
        address::host(&self.viewer).unwrap_or_default()
    }

    pub fn has_claim(&self) -> bool {
        self.claim.is_some()
    }

    /// The user allowed the share service at `host`, and it is this site's own host.
    pub fn consents(&self, host: &str) -> bool {
        !host.is_empty() && host == self.consent_host && host == self.host()
    }

    /// Links can go through the share service: a claim, and consent for this site's host.
    pub fn service_ready(&self) -> bool {
        self.has_claim() && self.consents(&self.host())
    }

    /// The claim for the one request that sends it.
    pub fn claim_text(&self) -> Option<Zeroizing<String>> {
        self.claim.clone()
    }

    /// Another address: the consent stays only when the host is the same.
    pub fn with_viewer(&self, origin: &str) -> Result<ShareSite, NotASite> {
        let same = address::host(origin).is_some_and(|h| h == self.host());
        ShareSite::new(origin, self.claim.as_deref().map(String::as_str), if same { &self.consent_host } else { "" }, &self.target_id)
    }

    /// Another claim, or none. The consent is the host's and stays.
    pub fn with_claim(&self, text: Option<&str>) -> Result<ShareSite, NotASite> {
        ShareSite::new(&self.viewer, text, &self.consent_host, &self.target_id)
    }

    pub fn with_consent(&self, on: bool) -> ShareSite {
        ShareSite { consent_host: if on { self.host() } else { String::new() }, ..self.clone() }
    }
}

/// The share site in one sealed file. Never logged; a site of another destination reads as none; it goes with Stop using.
pub struct ShareSiteStore {
    pub keep: Arc<dyn Store>,
    pub wrap: Arc<dyn SecretWrap>,
}

impl ShareSiteStore {
    /// The site of `target_id`, or `None` when none is saved, it is another destination's, or the device key cannot open it.
    pub fn load(&self, target_id: &str) -> Option<ShareSite> {
        let sealed = self.keep.read(FILE.to_owned()).ok()??;
        let plain = Zeroizing::new(self.wrap.open(sealed, AD.to_vec()).ok()?);
        let o = Wiped(json::parse_bytes(&plain).ok()?);
        let text = |k: &str| match o.get(k) {
            Some(Value::Str(s)) => Some(s.as_str()),
            _ => None,
        };
        if o.get("v") != Some(&Value::Int(1)) || text("t") != Some(target_id) {
            return None;
        }
        ShareSite::new(text("viewer")?, text("token"), text("consent").unwrap_or(""), target_id).ok()
    }

    pub fn save(&self, site: &ShareSite) -> Result<(), PortError> {
        // Sized once (escaping at most sixfold) so a growing buffer leaves no copy of the claim.
        let fields = site.viewer.len() + site.consent_host.len() + site.target_id.len() + site.claim.as_ref().map_or(0, |c| c.len());
        let mut o = Obj::with_capacity(64 + 6 * fields).int("v", 1).str("viewer", &site.viewer).str("consent", &site.consent_host).str("t", &site.target_id);
        if let Some(c) = &site.claim {
            o = o.str("token", c);
        }
        let plain = Zeroizing::new(o.end().into_bytes());
        let sealed = self.wrap.seal(plain.to_vec(), AD.to_vec())?;
        self.keep.replace(FILE.to_owned(), sealed)
    }

    pub fn clear(&self) -> Result<(), PortError> {
        self.keep.delete(FILE.to_owned())
    }
}
