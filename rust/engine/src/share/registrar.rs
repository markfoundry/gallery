//! Kotlin `ShareRegistrar` and `ServiceRegistrar` (docs/WEB_SHARING.md section 6, API version 2): the owner calls of the share
//! service over a `ShareDoor`, `ping`, `register`, `cancel` and `cancel_all`. Each expects exactly the status of the contract and
//! maps anything else to a plain `ServiceWhy`. **Nothing is tried again**: a `PUT` whose answer was lost would come back as
//! "exists", so the caller decides (a new id, or a tier 1 link). Logs say the call and the status only, never the claim, an id
//! or a key.

use crate::ports::{Log, Method, NetError, ShareAnswer, ShareDoor};
use crate::share::link::ShareId;
use crate::share::org_json::{self, Obj};
use gcb_core::json::{self, Value};
use std::sync::Arc;

/// The manifest and two objects for each of 500 items.
pub const MAX_KEYS: usize = 1 + 2 * gcb_core::share::MAX_ITEMS;

const TAG: &str = "ServiceRegistrar";

/// Why the share service did not take a call, as the screens say it.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ServiceWhy {
    /// Connecting is not allowed (no consent for its host, or an address the app may not use): nothing was sent.
    NotAllowed,
    /// No owner claim is saved (or not one the service could take): nothing was sent.
    NoClaim,
    /// The connection failed or broke.
    Unreachable,
    /// Something answered, but not as a share service (404 for an owner call, or a 200 that is not the service's).
    NotAService,
    /// The service refused the owner claim (401, 403).
    ClaimRefused,
    /// A share with that id is registered already (409).
    IdExists,
    /// The service found the call not valid (400, 413), or the caller asked for one the contract has not.
    Invalid,
    /// The service failed (5xx), redirected, or answered in a way that cannot be used.
    ServiceError,
    /// Stop or Back ended the call.
    Stopped,
    /// `503 {"error":"retry"}`: the caller tries again with a **new** id and `S`, never the same id.
    Retry,
}

/// The owner's share service as the phone uses it; the tests use a fake.
pub trait ShareRegistrar: Send + Sync {
    /// The service's host, kept with every tier 2 link it registered.
    fn host(&self) -> String;
    /// `PUT /api/owner/shares/{id}`: the share ends at `exp_ms` (0: never); `keys` relative to the folder prefix, `s/<id>` first.
    fn register(&self, id: &ShareId, exp_ms: i64, keys: &[String]) -> Result<(), ServiceWhy>;
    /// `DELETE /api/owner/shares/{id}`: at once, and again is fine.
    fn cancel(&self, id: &ShareId) -> Result<(), ServiceWhy>;
    /// `DELETE /api/owner/shares`: every share made before now.
    fn cancel_all(&self) -> Result<(), ServiceWhy>;
}

pub struct ServiceRegistrar {
    door: Arc<dyn ShareDoor>,
    log: Arc<dyn Log>,
}

/// What a status other than the one expected means.
pub fn failure(code: u16) -> ServiceWhy {
    match code {
        400 | 413 => ServiceWhy::Invalid,
        401 | 403 => ServiceWhy::ClaimRefused,
        404 => ServiceWhy::NotAService,
        409 => ServiceWhy::IdExists,
        _ => ServiceWhy::ServiceError,
    }
}

pub fn reason_of(e: &NetError) -> ServiceWhy {
    match e {
        NetError::ConsentRequired | NetError::HostNotAllowed | NetError::InsecureUrl | NetError::BadUrl => ServiceWhy::NotAllowed,
        NetError::BadRequestHeader { .. } => ServiceWhy::NoClaim,
        NetError::Unreachable | NetError::CertificateDates => ServiceWhy::Unreachable,
        NetError::Stopped => ServiceWhy::Stopped,
        _ => ServiceWhy::ServiceError,
    }
}

/// The variant's name only (Kotlin's `javaClass.simpleName`): never a header, a host or a status text.
fn kind(e: &NetError) -> &'static str {
    match e {
        NetError::ConsentRequired => "ConsentRequired",
        NetError::BadUrl => "BadUrl",
        NetError::InsecureUrl => "InsecureUrl",
        NetError::HostNotAllowed => "HostNotAllowed",
        NetError::TooManyRedirects => "TooManyRedirects",
        NetError::HttpStatus { .. } => "HttpStatus",
        NetError::BadRequestHeader { .. } => "BadRequestHeader",
        NetError::BadAnswer { .. } => "BadAnswer",
        NetError::Unreachable => "Unreachable",
        NetError::CertificateDates => "CertificateDates",
        NetError::Stopped => "Stopped",
    }
}

/// The body as one strict JSON object (UTF-8 read strictly, no key twice), or `None`.
fn object(body: &[u8]) -> Option<Vec<(String, Value)>> {
    match json::parse_bytes(body).ok()? {
        Value::Obj(fields) => Some(fields),
        _ => None,
    }
}

/// Exactly `{"error":"retry"}` in strict JSON: the one 503 a new id can get past.
pub fn is_retry(body: &[u8]) -> bool {
    object(body).is_some_and(|f| f == [("error".to_owned(), Value::Str("retry".to_owned()))])
}

/// Exactly `{"ok":true,"v":2}` in strict JSON (any order, no other key).
pub fn is_pong(body: &[u8]) -> bool {
    object(body).is_some_and(|f| f.len() == 2 && f.contains(&("ok".to_owned(), Value::Bool(true))) && f.contains(&("v".to_owned(), Value::Int(2))))
}

impl ServiceRegistrar {
    pub fn new(door: Arc<dyn ShareDoor>, log: Arc<dyn Log>) -> ServiceRegistrar {
        ServiceRegistrar { door, log }
    }

    /// Ends the call that is waiting (Stop, Back) and refuses the ones after it.
    pub fn stop(&self) {
        self.door.cancel();
    }

    fn call(&self, op: &str, method: Method, path: String, body: Option<Vec<u8>>) -> Result<ShareAnswer, ServiceWhy> {
        match self.door.send(method, path, body) {
            Ok(a) => {
                self.log.i(TAG.to_owned(), format!("{op}: {}", a.status));
                Ok(a)
            }
            Err(e) => {
                self.log.i(TAG.to_owned(), format!("{op}: {}", if e == NetError::Stopped { "stopped" } else { kind(&e) }));
                Err(reason_of(&e))
            }
        }
    }

    /// `GET /api/owner/ping`: the service is there, takes the claim, and speaks version 2.
    pub fn ping(&self) -> Result<(), ServiceWhy> {
        let a = self.call("ping", Method::Get, "/api/owner/ping".to_owned(), None)?;
        if a.status != 200 {
            return Err(failure(a.status));
        }
        if is_pong(&a.body) { Ok(()) } else { Err(ServiceWhy::NotAService) }
    }
}

impl ShareRegistrar for ServiceRegistrar {
    fn host(&self) -> String {
        self.door.host()
    }

    fn register(&self, id: &ShareId, exp_ms: i64, keys: &[String]) -> Result<(), ServiceWhy> {
        if exp_ms < 0 || !(1..=MAX_KEYS).contains(&keys.len()) || keys.first() != Some(&id.object_name()) {
            return Err(ServiceWhy::Invalid);
        }
        let body = Obj::new().int("exp", exp_ms).raw("keys", &org_json::array(&keys.iter().map(|k| org_json::quoted(k)).collect::<Vec<_>>())).end();
        let a = self.call("register", Method::Put, format!("/api/owner/shares/{}", id.hex()), Some(body.into_bytes()))?;
        if a.status == 503 && is_retry(&a.body) {
            return Err(ServiceWhy::Retry);
        }
        if a.status == 201 { Ok(()) } else { Err(failure(a.status)) }
    }

    fn cancel(&self, id: &ShareId) -> Result<(), ServiceWhy> {
        let a = self.call("cancel", Method::Delete, format!("/api/owner/shares/{}", id.hex()), None)?;
        if a.status == 204 { Ok(()) } else { Err(failure(a.status)) }
    }

    fn cancel_all(&self) -> Result<(), ServiceWhy> {
        let a = self.call("cancelAll", Method::Delete, "/api/owner/shares".to_owned(), None)?;
        if a.status == 204 { Ok(()) } else { Err(failure(a.status)) }
    }
}
