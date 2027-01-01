//! The first part of the engine's facade for a host (docs/RUST_WIRING.md section 6, W1(a)): a repository made of the host's
//! ports, its state calls, the setup steps and the backup run. The library visit, the restore and the share links follow in
//! W2 and W3. Every object adapts the engine's 1:1 through the `Foreign*` adapters of [`crate::engine_ports`].
//!
//! A host builds one [`EngineRepository`] per destination it keeps, from its folders, device key, network, consent, clock,
//! randomness and log. The engine's own gateway (`GatewayDoors`) signs and checks every request over the host's transports.

use crate::engine_ports as m;
use gcb_engine::backup::target::{BucketBackupTarget, KeyedTarget};
use gcb_engine::bucket::gateway::{AccessKeys, GatewayDoors};
use gcb_engine::ports as p;
use gcb_engine::repository::{BackupOptions, BackupParts, Host, Repository};
use gcb_engine::setup::bucket_setup::{BucketSetup, Held, Opened, SetupAttempt, SetupKeys};
use gcb_engine::setup::code::{CloudCode, Parsed};
use gcb_engine::setup::cloud_setup::{Created, Probe};
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};
use zeroize::Zeroizing;

/// What a setup's first look found in the folder (the engine's `Probe`).
#[derive(Debug, Clone, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Enum))]
pub enum SetupProbe {
    /// Nothing: a new repository can be made here.
    New,
    /// A backup is there: its code is needed (`check` is what it must match).
    Existing { check: String },
    /// A key object and no usable marker: its own code finishes it.
    Partial,
    /// Files that are not a backup: nothing is made here.
    NotEmpty,
    Failed { why: Option<m::CloudWhy> },
}

impl From<Probe> for SetupProbe {
    fn from(v: Probe) -> SetupProbe {
        match v {
            Probe::New => SetupProbe::New,
            Probe::Existing { check } => SetupProbe::Existing { check },
            Probe::Partial => SetupProbe::Partial,
            Probe::NotEmpty => SetupProbe::NotEmpty,
            Probe::Failed(why) => SetupProbe::Failed { why: why.map(Into::into) },
        }
    }
}

/// What a write step of the setup made (the engine's `Created`).
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Enum))]
pub enum SetupCreated {
    Done,
    Failed { why: Option<m::CloudWhy> },
    /// Something is there already: nothing was written.
    Occupied,
    /// The attempt was stopped while it ran: nothing is written after that.
    Cancelled,
    /// The key is 32 zero bytes: nothing is read or written with it.
    EmptyKey,
}

impl From<Created> for SetupCreated {
    fn from(v: Created) -> SetupCreated {
        match v {
            Created::Done => SetupCreated::Done,
            Created::Failed(why) => SetupCreated::Failed { why: why.map(Into::into) },
            Created::Occupied => SetupCreated::Occupied,
            Created::Cancelled => SetupCreated::Cancelled,
            Created::EmptyKey => SetupCreated::EmptyKey,
        }
    }
}

/// What a typed code made of the key object of a backup that is there (the engine's `Opened`).
#[derive(Debug)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Enum))]
pub enum SetupOpened {
    /// The keys hold a copy of the code and the key, which never leaves the engine.
    Ok { keys: Arc<EngineSetupKeys> },
    /// The text is not the code of a cloud backup (its length, a character, its checksum, a Vault code): nothing was read.
    NotACode,
    WrongCode,
    Failed { why: Option<m::CloudWhy> },
}

/// What this device holds now against a setup's keys (the engine's `Held`): another key's records belong to another backup,
/// the same key's at another place to that place.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
#[cfg_attr(feature = "uniffi", derive(uniffi::Enum))]
pub enum SetupHeld {
    None,
    OtherKey,
    SameKeyOtherPlace,
    SameKeySamePlace,
}

impl From<Held> for SetupHeld {
    fn from(v: Held) -> SetupHeld {
        match v {
            Held::None => SetupHeld::None,
            Held::OtherKey => SetupHeld::OtherKey,
            Held::SameKeyOtherPlace => SetupHeld::SameKeyOtherPlace,
            Held::SameKeySamePlace => SetupHeld::SameKeySamePlace,
        }
    }
}

/// The kept state of one destination on this device, over the host's ports (the engine's `Repository`). Holds no key.
#[cfg_attr(feature = "uniffi", derive(uniffi::Object))]
pub struct EngineRepository {
    repo: Arc<Repository>,
    /// The repository's network, kept so a setup gets doors of its own that ask the setup's consent.
    transports: Arc<dyn p::Transports>,
    /// The target of the last `back_up`, for `listed` (Kotlin's worker keeps its target after the run): put down by the next
    /// run or by `release_run`, which wipes its keys.
    last_run: Mutex<Option<BucketBackupTarget>>,
}

impl EngineRepository {
    fn last_run(&self) -> MutexGuard<'_, Option<BucketBackupTarget>> {
        self.last_run.lock().unwrap_or_else(PoisonError::into_inner)
    }
}

impl core::fmt::Debug for EngineRepository {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("EngineRepository")
    }
}

/// The engine's randomness on a device: the operating system's, drawn in this library. A master key or a code drawn by the host
/// would sit in a host array that cannot be wiped once it is handed across.
pub struct OsRng;

impl OsRng {
    /// More than any key, salt or code takes.
    const MAX: u32 = 1 << 20;
}

impl p::Rng for OsRng {
    fn bytes(&self, len: u32) -> Result<Vec<u8>, p::PortError> {
        if len > Self::MAX {
            return Err(p::PortError::Failed { what: "more random bytes than any key or salt".to_owned() });
        }
        let mut out = vec![0u8; len as usize];
        gcb_core::random(&mut out).map_err(|_| p::PortError::Failed { what: "no random".to_owned() })?;
        Ok(out)
    }
}

#[cfg_attr(feature = "uniffi", uniffi::export)]
impl EngineRepository {
    /// `keep`: not in a device backup (secrets, journal, state, saved list, restore queue, share files); `cache`: may be
    /// cleared by the system. `places` is read at each call; `consent` before every request. Randomness is the system's,
    /// drawn here ([`OsRng`]): no key or code byte is made in the host's memory.
    #[cfg_attr(feature = "uniffi", uniffi::constructor)]
    #[allow(clippy::too_many_arguments)]
    pub fn new(
        keep: Arc<dyn m::StorePort>,
        cache: Arc<dyn m::StorePort>,
        wrap: Arc<dyn m::SecretWrapPort>,
        transports: Arc<dyn m::TransportsPort>,
        consent: Arc<dyn m::ConsentPort>,
        clock: Arc<dyn m::ClockPort>,
        log: Arc<dyn m::LogPort>,
        places: Arc<dyn m::PlacesPort>,
    ) -> Arc<Self> {
        let clock: Arc<dyn p::Clock> = Arc::new(m::ForeignClock(clock));
        let consent: Arc<dyn p::Consent> = Arc::new(m::ForeignConsent(consent));
        let transports: Arc<dyn p::Transports> = Arc::new(m::ForeignTransports(transports));
        let doors = Arc::new(GatewayDoors { transports: transports.clone(), consent: consent.clone(), clock: clock.clone() });
        let host = Arc::new(Host {
            keep: Arc::new(m::ForeignStore(keep)),
            cache: Arc::new(m::ForeignStore(cache)),
            wrap: Arc::new(m::ForeignSecretWrap(wrap)),
            doors,
            consent,
            clock,
            rng: Arc::new(OsRng),
            log: Arc::new(m::ForeignLog(log)),
        });
        Arc::new(EngineRepository { repo: Repository::new(host, Arc::new(m::ForeignPlaces(places))), transports, last_run: Mutex::new(None) })
    }

    /// Why nothing can start from what is saved, or `None`. No request is made.
    pub fn cannot_start(&self) -> Option<m::CloudWhy> {
        self.repo.cannot_start().map(Into::into)
    }

    /// Where the backup lives now, as the host's `PlacesPort` says at this call; `None`: no destination is chosen.
    pub fn destination(&self) -> Option<m::Destination> {
        self.repo.destination().map(Into::into)
    }

    /// The stamp the device's records of this key and place carry, or `None` when nothing could start.
    pub fn stamp(&self) -> Option<String> {
        self.repo.stamp()
    }

    /// The setup of a destination under `consent`: the form's, for exactly the host and bucket typed in it (Kotlin
    /// `CloudSession.setup(context, consent)`). Never the repository's saved consent, so a setup reaches no host the user has
    /// not typed in the form. Its attempts each have their own doors and stop.
    pub fn setup(&self, consent: Arc<dyn m::ConsentPort>) -> Arc<EngineSetup> {
        let consent: Arc<dyn p::Consent> = Arc::new(m::ForeignConsent(consent));
        let h = &self.repo.host;
        let doors = Arc::new(GatewayDoors { transports: self.transports.clone(), consent: consent.clone(), clock: h.clock.clone() });
        let host = Host { keep: h.keep.clone(), cache: h.cache.clone(), wrap: h.wrap.clone(), doors, consent, clock: h.clock.clone(), rng: h.rng.clone(), log: h.log.clone() };
        Arc::new(EngineSetup(BucketSetup::new(Arc::new(host))))
    }

    /// One whole backup run (the worker's single call): `None` when a run is going in this process, with nothing sent or
    /// saved. `uploads` files at once (kept from 1 to 4); `skip_duplicates`: bytes the bucket holds are not sent again.
    #[allow(clippy::too_many_arguments)]
    pub fn back_up(
        &self,
        thumbnails: Arc<dyn m::ThumbnailMakerPort>,
        ledger: Arc<dyn m::LedgerPort>,
        reader: Arc<dyn m::SourceReaderPort>,
        sources: Vec<m::BackupSource>,
        private_folders: Vec<String>,
        link: Arc<dyn m::LinkSourcePort>,
        control: Arc<dyn m::BackupControlPort>,
        notes: Arc<dyn m::RunNotesPort>,
        uploads: i32,
        skip_duplicates: bool,
        cancel: Arc<m::Cancel>,
    ) -> Option<m::BackupResult> {
        let parts = BackupParts {
            thumbnails: Arc::new(m::ForeignThumbnailMaker(thumbnails)),
            ledger: Arc::new(m::ForeignLedger(ledger)),
            reader: Arc::new(m::ForeignSourceReader(reader)),
            sources: sources.into_iter().map(Into::into).collect(),
            private_folders,
            link: Arc::new(m::ForeignLinkSource(link)),
            control: Arc::new(m::ForeignControl(control)),
            notes: Arc::new(m::ForeignRunNotes(notes)),
        };
        let options = BackupOptions { uploads: u32::try_from(uploads).unwrap_or(0), skip_duplicates };
        let (result, target) = self.repo.back_up_keeping(parts, options, cancel.engine())?;
        // The run before this one is put down only now: a call that found a run going changed nothing.
        *self.last_run() = target;
        Some(result.into())
    }

    /// Asked after `back_up` (Kotlin `KeyedTarget.listed`, the worker's question once its run ended): whether every file the
    /// last run sent is in the list a restore reads. Entries still only in this device's journal are tried once more (the
    /// bucket is looked at first), and the answer is false while any is left: such a file is in the bucket and no other
    /// device can find it. True when no run's target is kept (none ran, it could not be made so nothing was sent, or
    /// `release_run` put it down). False while another run is going: nothing is asked of the bucket beside it. The run's own
    /// stop still ends it. Never fails.
    pub fn listed(&self) -> bool {
        let kept = self.last_run();
        let Some(target) = kept.as_ref() else { return true };
        let Some(_inside) = self.repo.try_enter_run() else { return false };
        target.listed()
    }

    /// The host is done with the last run's target (Kotlin `KeyedTarget.release`): its keys are wiped. `listed` answers
    /// true after it.
    pub fn release_run(&self) {
        self.last_run().take();
    }

    /// The process's one run flag for a run of the host's own (an album's move, a drive run): `None` while a backup, a
    /// restore or another such run is inside. Never around `back_up`, which takes the flag itself.
    pub fn try_enter_run(&self) -> Option<Arc<m::RunGuard>> {
        self.repo.try_enter_run().map(m::RunGuard::of)
    }
}

/// The setup of a destination (the engine's `BucketSetup`).
#[cfg_attr(feature = "uniffi", derive(uniffi::Object))]
pub struct EngineSetup(Arc<BucketSetup>);

impl core::fmt::Debug for EngineSetup {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("EngineSetup")
    }
}

#[cfg_attr(feature = "uniffi", uniffi::export)]
impl EngineSetup {
    /// One attempt at `to` with the typed access keys; `None` when the host may not reach `to`. The keys are held wiped.
    pub fn attempt(&self, to: m::Destination, key_id: String, application_key: String) -> Option<Arc<EngineSetupAttempt>> {
        let access = AccessKeys { key_id, sk: Zeroizing::new(application_key) };
        self.0.attempt(to.into(), access).map(|a| Arc::new(EngineSetupAttempt(a)))
    }
}

/// One attempt of the setup page (the engine's `SetupAttempt`), stopped by `cancel` from any thread.
#[cfg_attr(feature = "uniffi", derive(uniffi::Object))]
pub struct EngineSetupAttempt(Arc<SetupAttempt>);

impl core::fmt::Debug for EngineSetupAttempt {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("EngineSetupAttempt")
    }
}

#[cfg_attr(feature = "uniffi", uniffi::export)]
impl EngineSetupAttempt {
    pub fn cancel(&self) {
        self.0.cancel();
    }

    pub fn probe(&self) -> SetupProbe {
        self.0.probe().into()
    }

    /// A new recovery code and master key, drawn from the system's randomness in this library.
    pub fn new_keys(&self) -> Result<Arc<EngineSetupKeys>, m::HostError> {
        self.0.new_keys().map(|k| Arc::new(EngineSetupKeys(k))).map_err(Into::into)
    }

    /// Writes the key object and the marker of a new backup (only into an empty folder).
    pub fn create(&self, keys: Arc<EngineSetupKeys>) -> SetupCreated {
        self.0.create(&keys.0, &|| true).into()
    }

    /// Keeps the keys on this device (the secrets file, sealed by the device key).
    pub fn keep(&self, keys: Arc<EngineSetupKeys>) -> Result<(), m::HostError> {
        self.0.keep(&keys.0).map_err(Into::into)
    }

    /// Opens the folder's key object with `code` as it was typed or pasted: parsed here, the text and the parsed code wiped after.
    pub fn open(&self, code: String) -> SetupOpened {
        let text = Zeroizing::new(code);
        let Parsed::Ok(mut parsed) = CloudCode::parse(&text) else { return SetupOpened::NotACode };
        let opened = self.0.open(&parsed);
        parsed.wipe();
        match opened {
            Opened::Ok(keys) => SetupOpened::Ok { keys: Arc::new(EngineSetupKeys(keys)) },
            Opened::WrongCode => SetupOpened::WrongCode,
            Opened::Failed(why) => SetupOpened::Failed { why: why.map(Into::into) },
        }
    }

    /// Writes only the marker (`repo.json`) for keys `open` gave, as a key object without one is finished.
    pub fn write_marker(&self, keys: Arc<EngineSetupKeys>) -> SetupCreated {
        self.0.write_marker(&keys.0, &|| true).into()
    }

    /// What this device holds now against `keys`, before they are kept over it.
    pub fn held_before(&self, keys: Arc<EngineSetupKeys>) -> SetupHeld {
        self.0.held_before(&keys.0).into()
    }
}

/// A recovery code and its master key for one setup (the engine's `SetupKeys`). The master key never leaves the engine.
#[cfg_attr(feature = "uniffi", derive(uniffi::Object))]
pub struct EngineSetupKeys(Arc<SetupKeys>);

impl core::fmt::Debug for EngineSetupKeys {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("EngineSetupKeys(hidden)")
    }
}

#[cfg_attr(feature = "uniffi", uniffi::export)]
impl EngineSetupKeys {
    /// The recovery code as the page shows it.
    pub fn code_text(&self) -> String {
        self.0.code_text()
    }

    pub fn usable(&self) -> bool {
        self.0.usable()
    }

    /// Zeroes the code and the key; the keys are unusable after it.
    pub fn discard(&self) {
        self.0.discard();
    }
}

#[cfg(test)]
mod tests {
    use super::OsRng;
    use gcb_engine::ports::Rng;

    #[test]
    fn the_device_randomness_is_the_systems_and_refuses_more_than_a_key_takes() {
        let (a, b) = (OsRng.bytes(32).unwrap(), OsRng.bytes(32).unwrap());
        assert_eq!((a.len(), b.len()), (32, 32));
        assert_ne!(a, b, "two draws differ");
        assert_ne!(a, vec![0u8; 32]);
        assert!(OsRng.bytes(0).unwrap().is_empty());
        assert!(OsRng.bytes(u32::MAX).is_err());
    }
}
