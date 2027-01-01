//! Kotlin `ShareId`, `ShareTier`, `ShareText` and `ShareLink` (docs/WEB_SHARING.md sections 2 and 3) over `gcb_core::share`,
//! which holds the fragment's strict reading. Here: the viewer's origin in front of it, the id's random draw from `Rng`, and the
//! tier's number. `Debug` never prints `S` or an id.

use crate::ports::{PortError, Rng};
use crate::share::address;
use gcb_core::share::{Link, Tier};
use zeroize::Zeroizing;

/// The number a tier is written as (`#1.`, `#2.`, the list's `tier`).
pub fn tier_number(tier: Tier) -> i64 {
    tier as i64
}

pub fn tier_of(number: i64) -> Option<Tier> {
    match number {
        1 => Some(Tier::Presigned),
        2 => Some(Tier::Service),
        _ => None,
    }
}

/// A 32-byte key (`S`, `K_o`, `K_t`) as canonical base64url without padding, or `None`.
pub fn key_of(text: &str) -> Option<Zeroizing<[u8; 32]>> {
    gcb_core::b64::decode32(text).ok()
}

/// The name of one share: 16 random bytes, kept in the bucket as `s/<32 lower-case hex>`. Not a secret, but an id.
#[derive(Clone, PartialEq, Eq, Hash)]
pub struct ShareId {
    hex: String,
}

impl core::fmt::Debug for ShareId {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("ShareId(hidden)")
    }
}

impl ShareId {
    pub const BYTES: usize = 16;
    pub const PREFIX: &'static str = "s/";

    pub fn random(rng: &dyn Rng) -> Result<ShareId, PortError> {
        let raw = rng.bytes(Self::BYTES as u32)?;
        if raw.len() != Self::BYTES {
            return Err(PortError::Failed { what: "random".to_owned() });
        }
        Ok(ShareId { hex: gcb_core::to_hex(&raw) })
    }

    /// Exactly 32 lower-case hex characters, or `None`.
    pub fn parse(hex: &str) -> Option<ShareId> {
        (hex.len() == 2 * Self::BYTES && gcb_core::from_hex(hex).is_ok()).then(|| ShareId { hex: hex.to_owned() })
    }

    pub fn hex(&self) -> &str {
        &self.hex
    }

    /// The manifest's object name, relative to the folder prefix.
    pub fn object_name(&self) -> String {
        format!("{}{}", Self::PREFIX, self.hex)
    }
}

/// Why a link could not be made: a caller's mistake the reader would refuse too.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct NotALink;

/// A share link: `<viewer>/#<fragment>`, everything that opens the share in the fragment a browser never sends.
pub struct ShareLink {
    pub viewer: String,
    link: Link,
    id: ShareId,
}

impl core::fmt::Debug for ShareLink {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        write!(f, "ShareLink(tier {}, hidden)", tier_number(self.link.tier))
    }
}

impl ShareLink {
    /// A tier 1 link: `manifest_url` must be the https address of `s/<id>`.
    pub fn presigned(viewer: &str, s: &[u8; 32], id: &ShareId, manifest_url: &str) -> Result<ShareLink, NotALink> {
        Self::made(viewer, Link::presigned(s, id.hex(), manifest_url), id)
    }

    /// A tier 2 link: the viewer asks the share service for the addresses.
    pub fn service(viewer: &str, s: &[u8; 32], id: &ShareId) -> Result<ShareLink, NotALink> {
        Self::made(viewer, Link::service(s, id.hex()), id)
    }

    fn made(viewer: &str, link: gcb_core::Result<Link>, id: &ShareId) -> Result<ShareLink, NotALink> {
        if address::viewer(viewer).as_deref() != Some(viewer) {
            return Err(NotALink);
        }
        Ok(ShareLink { viewer: viewer.to_owned(), link: link.map_err(|_| NotALink)?, id: id.clone() })
    }

    /// The link in `text`, or `None` when it is not exactly `https://<DNS name>/#` and one of the two fragments.
    pub fn parse(text: &str) -> Option<ShareLink> {
        let (viewer, fragment) = address::split_link(text)?;
        let link = Link::parse_fragment(&fragment).ok()?;
        let id = ShareId::parse(&link.share_id)?;
        Some(ShareLink { viewer, link, id })
    }

    pub fn tier(&self) -> Tier {
        self.link.tier
    }

    pub fn id(&self) -> &ShareId {
        &self.id
    }

    pub fn s(&self) -> &[u8; 32] {
        self.link.s()
    }

    pub fn manifest_url(&self) -> Option<&str> {
        self.link.manifest_url.as_deref()
    }

    /// The link as it is copied and shared. It holds `S`, so it is wiped when dropped.
    pub fn text(&self) -> Zeroizing<String> {
        Zeroizing::new(format!("{}/#{}", self.viewer, self.link.fragment().as_str()))
    }
}
