//! Kotlin `BucketSetup`, `SetupAttempt` and `SetupKeys`: sets up a bucket and its key for a host (docs/CLOUD_BACKUP.md
//! section 6). A client of its own for each attempt, the recovery code and the master key held as `SetupKeys` (never as
//! bytes the host can read), and the secrets kept in `Host.keep`. The words, the order of the steps and the commit stay the
//! host's: probe, new_keys (show the code, confirm the last four), create; or probe, open (a typed, parsed code),
//! write_marker when the probe said `Partial`; then held_before and keep. Every call blocks: off the main thread.

use crate::bucket::client::S3Client;
use crate::bucket::gateway::AccessKeys;
use crate::cancel::Cancel;
use crate::destination::Destination;
use crate::entry::repo;
use crate::error::CloudWhy;
use crate::ports::{Call, Consent, Door, NetError, PortError, Response};
use crate::repository::Host;
use crate::setup::cloud_setup::{self, Created, Probe};
use crate::setup::code::CloudCode;
use crate::setup::secrets::CloudSecrets;
use std::sync::{Arc, Mutex, PoisonError};
use zeroize::{Zeroize, Zeroizing};

/// What this phone holds before a keep (Kotlin `SetupAttempt.Held`): `None` and `OtherKey` make the ledger's rows untrue;
/// anything but `SameKeySamePlace` the local records.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum Held {
    None,
    OtherKey,
    SameKeyOtherPlace,
    SameKeySamePlace,
}

/// What `SetupAttempt::open` made of a typed code.
pub enum Opened {
    /// The keys hold a copy of the code: the caller wipes its own.
    Ok(Arc<SetupKeys>),
    WrongCode,
    Failed(Option<CloudWhy>),
}

impl core::fmt::Debug for Opened {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        match self {
            Opened::Ok(_) => f.write_str("Ok(SetupKeys(hidden))"),
            Opened::WrongCode => f.write_str("WrongCode"),
            Opened::Failed(why) => write!(f, "Failed({why:?})"),
        }
    }
}

struct KeysInner {
    code: CloudCode,
    master: Zeroizing<[u8; 32]>,
    discarded: bool,
}

/// A recovery code and its master key, held for one setup. The master key is never readable from outside the engine.
/// `copy` gives a step keys of its own; `discard` zeroes both, and after it `copy` gives `None`.
pub struct SetupKeys {
    inner: Mutex<KeysInner>,
}

impl core::fmt::Debug for SetupKeys {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("SetupKeys(hidden)")
    }
}

impl SetupKeys {
    pub(crate) fn new(code: CloudCode, master: Zeroizing<[u8; 32]>) -> Arc<SetupKeys> {
        Arc::new(SetupKeys { inner: Mutex::new(KeysInner { code, master, discarded: false }) })
    }

    fn lock(&self) -> std::sync::MutexGuard<'_, KeysInner> {
        self.inner.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// A copy of the code, to show and confirm (it wipes itself on drop).
    pub fn code(&self) -> CloudCode {
        self.lock().code.copy()
    }

    /// The code as the page shows it, in groups.
    pub fn code_text(&self) -> String {
        self.lock().code.text()
    }

    /// Whether the master key can protect anything: 32 bytes, not all zero.
    pub fn usable(&self) -> bool {
        repo::usable(&self.lock().master[..])
    }

    pub fn copy(&self) -> Option<Arc<SetupKeys>> {
        let k = self.lock();
        if k.discarded { None } else { Some(SetupKeys::new(k.code.copy(), k.master.clone())) }
    }

    pub fn discard(&self) {
        let mut k = self.lock();
        k.discarded = true;
        k.master.zeroize();
        k.code.wipe();
    }

    /// The code and master as they are now, for one step (copies, wiped on drop).
    fn take(&self) -> (CloudCode, Zeroizing<[u8; 32]>) {
        let k = self.lock();
        (k.code.copy(), k.master.clone())
    }

    /// As `take`, but only for keys that can protect something, looked at under the same lock: a `discard` from another
    /// thread can never come between the look and the copy.
    fn take_usable(&self) -> Option<(CloudCode, Zeroizing<[u8; 32]>)> {
        let k = self.lock();
        (!k.discarded && repo::usable(&k.master[..])).then(|| (k.code.copy(), k.master.clone()))
    }
}

/// Tries per request, as a run's client has (Kotlin `SetupAttempt.TRIES`).
pub const TRIES: u32 = 5;

/// The setup page's object: plain, `Send + Sync`, so the ffi crate exports it as it is.
pub struct BucketSetup {
    host: Arc<Host>,
}

impl BucketSetup {
    pub fn new(host: Arc<Host>) -> Arc<BucketSetup> {
        Arc::new(BucketSetup { host })
    }

    /// A client of `to` for one attempt, over a new door of its own, so its `cancel` closes only its calls. Each of its
    /// requests asks `Host.consent` for exactly `to`'s host and bucket first. `None` when the host may not reach `to`
    /// (`CloudWhy::WrongEndpoint`) or gives a door to another place. No request is made yet.
    pub fn attempt(&self, to: Destination, access: AccessKeys) -> Option<Arc<SetupAttempt>> {
        let door = self.host.doors.open(to.clone(), access.clone())?;
        if door.host() != to.host || door.bucket() != to.bucket {
            door.cancel();
            return None;
        }
        let asked: Arc<dyn Door> = Arc::new(OnlyAsked { door, consent: self.host.consent.clone() });
        let cancel = Cancel::new();
        cancel.watch(asked.clone());
        let s3 = S3Client::new(asked, &to.prefix, self.host.clock.clone(), self.host.log.clone(), cancel.clone()).with_tries(TRIES);
        let secrets = CloudSecrets::new(self.host.keep.clone(), self.host.wrap.clone());
        Some(Arc::new(SetupAttempt { to, access, s3, secrets, host: self.host.clone(), cancel }))
    }
}

/// A door that asks `consent` for its own host and bucket before every request, whatever the host's door asks itself.
struct OnlyAsked {
    door: Arc<dyn Door>,
    consent: Arc<dyn Consent>,
}

impl Door for OnlyAsked {
    fn host(&self) -> String {
        self.door.host()
    }

    fn bucket(&self) -> String {
        self.door.bucket()
    }

    fn send(&self, call: Call) -> Result<Response, NetError> {
        if !self.consent.allows(self.door.host(), self.door.bucket()) {
            return Err(NetError::ConsentRequired);
        }
        self.door.send(call)
    }

    fn now_ms(&self) -> i64 {
        self.door.now_ms()
    }

    fn adjust_clock(&self, server_ms: i64) {
        self.door.adjust_clock(server_ms);
    }

    fn cancel(&self) {
        self.door.cancel();
    }
}

/// One setup of `to` in progress: its client and the user's key for it, in memory only. It keeps no code and no master
/// key: those are the `SetupKeys` its caller holds and discards.
pub struct SetupAttempt {
    pub to: Destination,
    access: AccessKeys,
    s3: S3Client,
    secrets: CloudSecrets,
    host: Arc<Host>,
    pub cancel: Arc<Cancel>,
}

impl SetupAttempt {
    /// Closes this attempt's calls and refuses its next ones; a write step asked after it writes nothing (`Cancelled`).
    pub fn cancel(&self) {
        self.cancel.cancel();
    }

    fn live(&self) -> bool {
        !self.cancel.is_cancelled()
    }

    /// What the folder holds of ours. Writes nothing.
    pub fn probe(&self) -> Probe {
        cloud_setup::probe(&self.s3)
    }

    /// A new recovery code and master key from the host's `Rng`, for a repository made here (`create`).
    pub fn new_keys(&self) -> Result<Arc<SetupKeys>, PortError> {
        let code = CloudCode::generate(&*self.host.rng)?;
        let master = repo::new_master(&*self.host.rng)?;
        Ok(SetupKeys::new(code, master))
    }

    /// Makes the repository with `keys`: `live`, then this attempt's cancel (the last thing looked at), is asked before each write.
    pub fn create(&self, keys: &SetupKeys, live: &dyn Fn() -> bool) -> Created {
        let (code, master) = keys.take();
        cloud_setup::create(&self.s3, &code, &master, &|| live() && self.live())
    }

    /// Opens the key object with a typed and parsed `code`; the keys of `Ok` hold a copy of it.
    pub fn open(&self, code: &CloudCode) -> Opened {
        match cloud_setup::open(&self.s3, code) {
            cloud_setup::Opened::Ok(master) => Opened::Ok(SetupKeys::new(code.copy(), master)),
            cloud_setup::Opened::WrongCode => Opened::WrongCode,
            cloud_setup::Opened::Failed(why) => Opened::Failed(why),
        }
    }

    /// Writes only `repo.json` for keys `open` gave: `live` is asked before the write.
    pub fn write_marker(&self, keys: &SetupKeys, live: &dyn Fn() -> bool) -> Created {
        let (code, master) = keys.take();
        cloud_setup::write_marker(&self.s3, &code, &master, &|| live() && self.live())
    }

    /// What this phone holds now against `keys`: another key's records belong to another repository, the same key's at
    /// another place to that place. A saved file that names no place (an earlier build) counts as this place.
    pub fn held_before(&self, keys: &SetupKeys) -> Held {
        let Some(stored) = self.secrets.load() else { return Held::None };
        let (_, master) = keys.take();
        if !cloud_setup::same(&stored.master[..], &master[..]) {
            return Held::OtherKey;
        }
        if stored.target_id.is_empty() || stored.target_id == self.to.target_id() { Held::SameKeySamePlace } else { Held::SameKeyOtherPlace }
    }

    /// Keeps the key id, the application key, `keys` and the place in the secrets file, over what was there. Keys that
    /// cannot protect anything (discarded ones) are never written over the saved key.
    pub fn keep(&self, keys: &SetupKeys) -> Result<(), PortError> {
        let Some((code, master)) = keys.take_usable() else {
            return Err(PortError::Failed { what: "empty keys".to_owned() });
        };
        self.secrets.save(&self.access, &code, &master, &self.to.target_id())
    }
}
