//! The consent and policy half of the JDK's `ShareGateway` and `SharePolicy` (docs/WEB_SHARING.md section 6): every request to the
//! owner's share service goes through here, and the rules hold before the host's `Transport` opens a socket.
//!
//!  1. No consent for this host, no request (`NetError::ConsentRequired`), asked before every request.
//!  2. One owner call only (`GET /api/owner/ping`, `PUT` or `DELETE /api/owner/shares/<32 hex>`, `DELETE /api/owner/shares`) at
//!     `https://<the saved host>`, port 443, no user, query or fragment.
//!  3. Fixed headers: the owner claim in `X-Gallery-Owner` (never in an address; read for each request, so a removed claim stops
//!     the next one), `Accept`, `Content-Type` with a body, the host's fixed `User-Agent`. No cookie, referer or identifier.
//!  4. Any 3xx is an error (`NetError::HttpStatus`), never followed, so the claim cannot reach another host.
//!  5. An answer is read up to `MAX_ANSWER` bytes, a longer one is `NetError::BadAnswer`; a body sent is at most `MAX_BODY`.
//!
//! The whole-request deadline (30 s) is the host transport's: the engine has no timer thread.

use crate::ports::{Header, HttpRequest, Method, NetError, ShareAnswer, ShareDoor, Transport};
use crate::share::address;
use std::sync::Arc;
use zeroize::Zeroizing;

pub const OWNER_HEADER: &str = "X-Gallery-Owner";
pub const MAX_ANSWER: usize = 4096;
pub const MAX_BODY: usize = 256 * 1024;
const JSON: &str = "application/json";
const SHARES: &str = "/api/owner/shares";

/// Whether the user allowed the share service at `host`; asked before every request.
pub trait ShareConsent: Send + Sync {
    fn allows(&self, host: &str) -> bool;
}

/// The owner claim saved now, read for each request.
pub trait ClaimSource: Send + Sync {
    fn claim(&self) -> Option<Zeroizing<String>>;
}

fn is_share_path(path: &str) -> bool {
    path.strip_prefix(SHARES).and_then(|p| p.strip_prefix('/')).is_some_and(|h| h.len() == 32 && h.bytes().all(|c| matches!(c, b'0'..=b'9' | b'a'..=b'f')))
}

/// Exactly the four owner calls of the contract, each with its own method, and a body only for a `PUT`.
pub fn allowed(method: Method, path: &str, body: Option<&[u8]>) -> bool {
    if body.is_some_and(|b| method != Method::Put || b.len() > MAX_BODY) {
        return false;
    }
    match method {
        Method::Get => path == "/api/owner/ping",
        Method::Put => body.is_some() && is_share_path(path),
        Method::Delete => path == SHARES || is_share_path(path),
        _ => false,
    }
}

/// Where the gateway may connect: https only, port 443, exactly the host saved with the share site.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct SharePolicy {
    pub host: String,
}

impl SharePolicy {
    /// The policy of a saved site's `host`, or `None` when it is not a DNS name the app may connect to.
    pub fn for_site(host: &str) -> Option<SharePolicy> {
        address::dns_host(host).filter(|h| h == host).map(|host| SharePolicy { host })
    }

    pub fn url(&self, path: &str) -> String {
        format!("https://{}{path}", self.host)
    }
}

/// The fixed `User-Agent` of every share service request (Kotlin `ShareStores.USER_AGENT`, `"${AppInfo.NAME}-share-links"`):
/// never the host stack's own, which names the phone's model.
pub const USER_AGENT: &str = "Photos-share-links";

/// The share service door over the host's transport: one operation only, `cancel` ends it for good.
pub struct ShareGateway {
    pub policy: SharePolicy,
    pub transport: Arc<dyn Transport>,
    pub consent: Arc<dyn ShareConsent>,
    pub claim: Arc<dyn ClaimSource>,
    /// The fixed `User-Agent` (`USER_AGENT` in the app); `None` only in tests whose transport sets its own.
    pub user_agent: Option<String>,
}

impl ShareDoor for ShareGateway {
    fn host(&self) -> String {
        self.policy.host.clone()
    }

    fn send(&self, method: Method, path: String, body: Option<Vec<u8>>) -> Result<ShareAnswer, NetError> {
        if !allowed(method, &path, body.as_deref()) {
            return Err(NetError::BadUrl);
        }
        if !self.consent.allows(&self.policy.host) {
            return Err(NetError::ConsentRequired);
        }
        let owner = self.claim.claim().filter(|c| crate::share::site::is_claim(c)).ok_or(NetError::BadRequestHeader { header: OWNER_HEADER.to_owned() })?;
        let mut headers = vec![Header::new(OWNER_HEADER, &owner), Header::new("Accept", JSON)];
        if body.is_some() {
            headers.push(Header::new("Content-Type", JSON));
        }
        if let Some(ua) = &self.user_agent {
            headers.push(Header::new("User-Agent", ua));
        }
        let r = self.transport.send(HttpRequest { method, url: self.policy.url(&path), headers, body, max_body: None })?;
        if (300..=399).contains(&r.status) {
            return Err(NetError::HttpStatus { code: r.status });
        }
        let body = if (200..=299).contains(&r.status) {
            if r.body.len() > MAX_ANSWER {
                return Err(NetError::BadAnswer { what: "too long".to_owned() });
            }
            r.body
        } else {
            r.error_body.into_iter().take(MAX_ANSWER).collect()
        };
        Ok(ShareAnswer { status: r.status, body })
    }

    fn cancel(&self) {
        self.transport.cancel_all();
    }
}
