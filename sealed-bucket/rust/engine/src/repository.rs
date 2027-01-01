//! Kotlin `Repository`, `Host`, `BucketDoors` and `RepoFiles`: the package's front door (docs/PACKAGE_API.md). One
//! `Repository` per destination; it **holds no key**: each call that needs the keys loads the secrets, copies what it needs
//! and the rest is wiped on drop. The destination is read at each call. It hands out the facade objects (setup, backup
//! target, library visit, restore job, share links), each a plain `Arc` object, `Send + Sync`. Owned by S2: the backup
//! methods only delegate to S3's `backup::engine`, the others construct S4's and S5's objects.

use crate::backup::engine::BackupResult;
use crate::backup::target::BucketBackupTarget;
use crate::bucket::client::S3Client;
use crate::bucket::gateway::AccessKeys;
use crate::cancel::Cancel;
use crate::destination::Destination;
use crate::entry::repo;
use crate::error::{CloudError, CloudWhy};
use crate::library::reader::{CloudReader, MakeReads, ObjectReads, Page, RangedAnswer, ReaderParts, S3Head};
use crate::library::visit::{LibraryHost, LibraryVisit};
use crate::ports::{
    BackupSource, Call, Clock, Consent, Door, Ledger, LinkSource, Log, NetError, PhoneSide, Places, PortError, Response, Rng, SecretWrap, ShareDoors,
    SourceReader,
    Store, ThumbnailMaker,
};
use crate::restore::job::RestoreJob;
use crate::setup::caches::SavedCopies;
use crate::setup::secrets::{CloudSecrets, Saved};
use crate::share::links::ShareLinks;
use std::sync::{Arc, Mutex, MutexGuard, PoisonError};

const TAG: &str = "Repository";

/// The names of what one destination keeps on the device (Kotlin `RepoFiles`). A phone that holds them finds them again
/// by name only: a renamed one is a key that is gone, a journal never uploaded or a queue lost. Pinned by tests.
pub mod files {
    // In Host.keep.
    pub const SECRETS: &str = "cloud-secrets.bin";
    pub const JOURNAL: &str = "cloud-index.journal";
    pub const STATE: &str = "cloud-state.json";
    pub const LIBRARY: &str = "cloud-library";
    pub const RESTORE_QUEUE: &str = "cloud-restore.json";
    pub const SHARES: &str = "cloud-shares.json";
    pub const SHARE_SITE: &str = "share-site.bin";

    // The removal writer's two files are one pair for each place (`cloud-removals-<place>.json`, `cloud-removed-<place>.json`):
    // a request that waits, a put back above all, is never written over or lost because another place was used meanwhile,
    // and a Forget takes its own place's only.
    const REMOVALS: &str = "cloud-removals";
    const REMOVED: &str = "cloud-removed";

    /// The queue of requests of the place `target_id`.
    pub fn removal_queue(target_id: &str) -> String {
        format!("{REMOVALS}-{}.json", place_tag(target_id))
    }

    /// The purge's and the put backs' records of the place `target_id`.
    pub fn removal_records(target_id: &str) -> String {
        format!("{REMOVED}-{}.json", place_tag(target_id))
    }

    /// A removal file of any place, or one of the names a build before the files were kept for each place used: what a
    /// Forget with no place known takes.
    pub fn is_removal_file(name: &str) -> bool {
        let name = name.strip_suffix(".tmp").unwrap_or(name);
        let Some(rest) = name.strip_suffix(".json") else { return false };
        let Some(tag) = rest.strip_prefix(REMOVALS).or_else(|| rest.strip_prefix(REMOVED)) else { return false };
        tag.is_empty() || tag.strip_prefix('-').is_some_and(|t| t.len() == 16 && t.bytes().all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c)))
    }

    /// A place in a file name: the first 16 hex characters of the SHA-256 of its target id (no key is needed to find a
    /// place's files again).
    fn place_tag(target_id: &str) -> String {
        gcb_core::hash::sha256_hex(target_id.as_bytes())[..16].to_owned()
    }

    // In Host.cache.
    pub const THUMBS: &str = "cloud-thumbs";
    pub const OPEN: &str = "cloud-open";
    pub const MEDIA: &str = "cloud-media";
    /// The alias of the phone's device key behind `Host.wrap`, which sealed `SECRETS` and `SHARE_SITE`.
    pub const DEVICE_KEY: &str = "photos_cloud_device";
}

/// What the repository puts first in its folder (Kotlin `CloudFormat.TOP_NAMES`).
const TOP_NAMES: [&str; 6] = ["o", "t", "x", "k", "s", "repo.json"];

/// Tries per request of a screen's or a restore's session (Kotlin `CloudReader.INTERACTIVE_TRIES`).
pub const INTERACTIVE_TRIES: u32 = 2;

/// One new door per client, so a cancel closes only that client's calls; `None`: not a destination the host may reach.
/// Engine side, as it returns a `Door`: `bucket::gateway::GatewayDoors` (over the host's `Transport`) ships, `testkit::MemDoors`
/// tests. A host never implements it.
pub trait BucketDoors: Send + Sync {
    fn open(&self, to: Destination, access: AccessKeys) -> Option<Arc<dyn Door>>;
}

/// Everything the package needs from the device: stores and ports, never a platform type.
pub struct Host {
    /// Not in a device backup: secrets, journal, state, saved list, restore queue, share files.
    pub keep: Arc<dyn Store>,
    /// May be cleared by the system: thumbnails, open originals, saved copies.
    pub cache: Arc<dyn Store>,
    pub wrap: Arc<dyn SecretWrap>,
    pub doors: Arc<dyn BucketDoors>,
    /// Read when a run is made (`CloudWhy::NotAllowed`); a host's door asks it again before every request.
    pub consent: Arc<dyn Consent>,
    pub clock: Arc<dyn Clock>,
    pub rng: Arc<dyn Rng>,
    pub log: Arc<dyn Log>,
}

/// Kotlin `BackupOptions`: `uploads` files at once; `skip_duplicates`: a file whose bytes the bucket holds is not sent again.
#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub struct BackupOptions {
    pub uploads: u32,
    pub skip_duplicates: bool,
}

impl Default for BackupOptions {
    fn default() -> BackupOptions {
        BackupOptions { uploads: crate::backup::slots::DEFAULT_UPLOADS, skip_duplicates: true }
    }
}

/// What a run needs of the device besides the bucket (Kotlin `BackupParts`, plus what the worker's one call reads).
pub struct BackupParts {
    pub thumbnails: Arc<dyn ThumbnailMaker>,
    pub ledger: Arc<dyn Ledger>,
    pub reader: Arc<dyn SourceReader>,
    /// The phone's library for this run.
    pub sources: Vec<BackupSource>,
    /// Kotlin `isPrivate`: relative paths whose files are private.
    pub private_folders: Vec<String>,
    /// The network now, for the run's read of the list (Kotlin `link`).
    pub link: Arc<dyn LinkSource>,
    /// The worker's hold, pacer and progress (`backup::engine::NoControl` when the host has none).
    pub control: Arc<dyn crate::backup::engine::Control>,
    /// The run's log notes (`backup::engine::NoNotes` when the host keeps none).
    pub notes: Arc<dyn crate::backup::engine::RunNotes>,
}

pub struct Repository {
    pub host: Arc<Host>,
    pub places: Arc<dyn Places>,
    /// The target of the last `back_up_kept`, for `listed`: see there for when it is put down.
    kept: Mutex<Option<BucketBackupTarget>>,
}

impl Repository {
    pub fn new(host: Arc<Host>, places: Arc<dyn Places>) -> Arc<Repository> {
        Arc::new(Repository { host, places, kept: Mutex::new(None) })
    }

    /// Where the backup lives now (the host's choice, read each time).
    pub fn destination(&self) -> Option<Destination> {
        self.places.destination()
    }

    /// The secrets file of this host.
    pub fn secrets(&self) -> CloudSecrets {
        CloudSecrets::new(self.host.keep.clone(), self.host.wrap.clone())
    }

    /// Why nothing can start from what is saved, or `None` (`why_not`). No request is made.
    pub fn cannot_start(&self) -> Option<CloudWhy> {
        why_not(self.destination().as_ref(), &*self.host.consent, self.secrets().load().as_ref())
    }

    /// The stamp the device's records of this key and place carry, or `None` when nothing could start.
    pub fn stamp(&self) -> Option<String> {
        self.ready().ok().map(|r| r.stamp)
    }

    /// The destination, the secrets and the stamp when a session can start (Kotlin's shared head of `stamp`,
    /// `backupTarget` and `reader`); the loaded keys are wiped on drop either way.
    pub fn ready(&self) -> Result<Ready, CloudWhy> {
        let to = self.destination();
        let saved = self.secrets().load();
        if let Some(why) = why_not(to.as_ref(), &*self.host.consent, saved.as_ref()) {
            return Err(why);
        }
        let (Some(to), Some(saved)) = (to, saved) else { return Err(CloudWhy::NoSecrets) };
        let stamp = gcb_core::keys::CloudKeys::new(&saved.master).stamp(&to.target_id());
        Ok(Ready { to, saved, stamp })
    }

    pub fn setup(&self) -> Arc<crate::setup::bucket_setup::BucketSetup> {
        crate::setup::bucket_setup::BucketSetup::new(self.host.clone())
    }

    /// A backup target for one run, stopped by `cancel`.
    pub fn backup_target(&self, parts: BackupParts, options: BackupOptions, cancel: Arc<Cancel>) -> Result<BucketBackupTarget, CloudWhy> {
        crate::backup::engine::open_target(self, parts, options, cancel)
    }

    /// One whole run: plan, uploads, endings (the worker's single call). One run at a time in the process, a restore's and
    /// the host's own included (Kotlin `BackupWorker.doWork` over `BackupRunning.global`): a call that finds one going has
    /// nothing to do and answers `None`, having sent nothing and saved no ending (Kotlin returns with no outcome).
    /// `Err`: the ledger refused a write while the phone had room (`backup::engine::back_up_keeping`); no ending is saved.
    pub fn back_up(&self, parts: BackupParts, options: BackupOptions, cancel: Arc<Cancel>) -> Result<Option<BackupResult>, PortError> {
        let Some(_inside) = self.try_enter_run() else {
            self.host.log.i(TAG.to_owned(), "backUp: a run is going already, this one has nothing to do".to_owned());
            return Ok(None);
        };
        crate::backup::engine::back_up(self, parts, options, cancel).map(Some)
    }

    /// `back_up`, and the run's target kept for the host's question after the run (`listed`). A call that finds a run
    /// going changes nothing. **The target of the run before is put down when this run starts**, before anything of it
    /// can fail: a run that panics or fails (`Err`, as `back_up`) keeps none, so no later `listed` asks a target older
    /// than the journal's last writer.
    pub fn back_up_kept(&self, parts: BackupParts, options: BackupOptions, cancel: Arc<Cancel>) -> Result<Option<BackupResult>, PortError> {
        let Some(_inside) = self.try_enter_run() else {
            self.host.log.i(TAG.to_owned(), "backUp: a run is going already, this one has nothing to do".to_owned());
            return Ok(None);
        };
        self.release_run();
        let (result, target) = crate::backup::engine::back_up_keeping(self, parts, options, cancel)?;
        *self.kept() = target;
        Ok(Some(result))
    }

    fn kept(&self) -> MutexGuard<'_, Option<BucketBackupTarget>> {
        self.kept.lock().unwrap_or_else(PoisonError::into_inner)
    }

    /// Asked after `back_up_kept` (Kotlin `KeyedTarget.listed`, the worker's question once its run ended): whether every
    /// file the last run sent is in the list a restore reads. Entries still only in this device's journal are tried once
    /// more (the bucket is looked at first), and the answer is false while any is left. True when no target is kept.
    /// False while another run is going: nothing is asked of the bucket beside it.
    ///
    /// **The contract Kotlin keeps by construction** (`BackupWorker` asks `listed` inside its hold of the run flag and
    /// releases the target in `finally`, so nothing else writes the journal between the run and the question): here the
    /// target outlives the run, so the question is asked inside the run flag, **the journal and the state are read again
    /// first** (`reopen`: what another run, a removal or another process wrote since is never replaced from what this
    /// target read before), and the target is put down by the next run that starts, by `release_run`, and by
    /// `forget_keys` and `forget_local` ("Stop using": a target kept past them would write to the bucket that was left
    /// and make the journal and the state again).
    pub fn listed(&self) -> bool {
        let kept = self.kept();
        let Some(target) = kept.as_ref() else { return true };
        let Some(_inside) = self.try_enter_run() else { return false };
        target.reopen();
        crate::backup::target::KeyedTarget::listed(target)
    }

    /// The host is done with the last run's target (Kotlin `KeyedTarget.release`): its keys are wiped. `listed` answers
    /// true after it. A host calls it once it has asked `listed`, as Kotlin's worker does in its `finally`.
    pub fn release_run(&self) {
        self.kept().take();
    }

    /// The process's one run flag for a run the engine does not make itself (Kotlin `BackupRunning.global.tryEnter`: an
    /// album's move, a drive run): `None` while a backup, a restore or another such run is inside. The run is inside until
    /// `RunGuard::leave` (or the guard's drop). `back_up` and `RestoreJob::run` take the flag themselves.
    pub fn try_enter_run(&self) -> Option<Arc<RunGuard>> {
        let running = crate::restore::engine::process_running();
        running.try_enter().then(|| Arc::new(RunGuard { running, left: std::sync::atomic::AtomicBool::new(false) }))
    }

    /// True once no run is inside the process's flag, false when `timeout_ms` passes first (Kotlin
    /// `BackupRunning.global.awaitIdle`: Free up space, the worker's stop). Kotlin's own flag never sees an engine run.
    pub fn run_idle(&self, timeout_ms: u64) -> bool {
        crate::restore::engine::process_running().await_idle(timeout_ms)
    }

    /// A client of `to` over a new door of its own, so a cancel closes only its calls; `None` when the host may not reach
    /// `to`. The door is watched by `cancel`.
    pub fn client(&self, to: &Destination, access: &AccessKeys, cancel: Arc<Cancel>, tries: u32) -> Option<S3Client> {
        let door = self.host.doors.open(to.clone(), access.clone())?;
        cancel.watch(door.clone());
        Some(S3Client::new(door, &to.prefix, self.host.clock.clone(), self.host.log.clone(), cancel).with_tries(tries))
    }

    pub fn library(self: &Arc<Self>, parts: LibraryHost) -> Arc<LibraryVisit> {
        LibraryVisit::new(self.clone(), parts)
    }

    pub fn restore(self: &Arc<Self>, parts: LibraryHost) -> Arc<RestoreJob> {
        Arc::new(RestoreJob { repo: self.clone(), parts, cancel: Cancel::new() })
    }

    pub fn links(self: &Arc<Self>, doors: Arc<dyn ShareDoors>) -> Arc<ShareLinks> {
        Arc::new(ShareLinks { repo: self.clone(), doors })
    }

    /// A read-only session of the destination for a screen or the restore (Kotlin `reader`): the reasons not to start of a
    /// run, then no door to that place; its own clients with `INTERACTIVE_TRIES` tries, each over a new door. Closed with
    /// `CloudReader::close` (every call ends, the keys are wiped); `cancel` (the caller's scope) also ends every call of
    /// its clients at once.
    pub fn reader(&self, link: Arc<dyn LinkSource>, cancel: Arc<Cancel>) -> Result<Arc<CloudReader>, CloudWhy> {
        let Ready { to, saved, stamp } = self.ready()?;
        // The session's first door is opened now, so a place the host may not reach is a reason and not a later failure.
        let first = std::sync::Mutex::new(Some(self.host.doors.open(to.clone(), saved.access.clone()).ok_or(CloudWhy::WrongEndpoint)?));
        let (host, place, access, outer) = (self.host.clone(), to.clone(), saved.access.clone(), cancel);
        let make: MakeReads = Arc::new(move |cancel: Arc<Cancel>| -> Arc<dyn ObjectReads> {
            let door = first.lock().unwrap_or_else(std::sync::PoisonError::into_inner).take().or_else(|| host.doors.open(place.clone(), access.clone()));
            match door {
                Some(door) => {
                    cancel.watch(door.clone());
                    outer.watch(Arc::new(WeakDoor(Arc::downgrade(&door))));
                    Arc::new(S3Client::new(door, &place.prefix, host.clock.clone(), host.log.clone(), cancel).with_tries(INTERACTIVE_TRIES))
                }
                None => Arc::new(NoReads),
            }
        });
        let lost_ids = crate::backup::state::CloudState::new(Some(self.host.keep.clone()), Some(stamp.clone())).lost_ids().into_iter().collect();
        let Saved { code, master, .. } = saved;
        Ok(CloudReader::new(ReaderParts {
            make,
            master,
            code: zeroize::Zeroizing::new(*code.secret()),
            stamp,
            target_id: to.target_id(),
            link,
            lost_ids,
            log: self.host.log.clone(),
        }))
    }

    /// Free up space's session (Kotlin `checkReader`, for `library::copy_check::CopyCheck`): the same session as `reader`
    /// and only its `CloudReader`, whose reads cannot put, hide or delete anything.
    pub fn check_reader(&self, link: Arc<dyn LinkSource>, cancel: Arc<Cancel>) -> Result<Arc<CloudReader>, CloudWhy> {
        self.reader(link, cancel)
    }

    pub fn sweep_open(&self, cap: u64) {
        crate::setup::caches::LibraryCaches::new(self.host.clone()).sweep_open(cap);
    }

    /// What the saved copies of the destination in use hold now; copies kept under another key or place go now.
    pub fn saved_copies(&self, cap: u64) -> SavedCopies {
        match self.stamp() {
            Some(stamp) => crate::setup::caches::LibraryCaches::new(self.host.clone()).saved_of(&stamp, cap),
            None => SavedCopies::default(),
        }
    }

    pub fn sweep_saved(&self, cap: u64) {
        crate::setup::caches::LibraryCaches::new(self.host.clone()).sweep_saved(cap);
    }

    /// A removal settled and the purge time of `ids` has come: their saved thumbnails and copies go from this device now.
    /// The next read of the list would sweep them too; this does not wait for one. No file is touched when nothing could start from
    /// what is saved.
    pub fn forget_gone(&self, ids: &std::collections::HashSet<String>) {
        if let Some(stamp) = self.stamp() {
            crate::setup::caches::LibraryCaches::new(self.host.clone()).forget_ids(&stamp, ids);
        }
    }

    pub fn clear_saved_copies(&self) {
        crate::setup::caches::LibraryCaches::new(self.host.clone()).clear_saved();
    }

    /// The key, the code and the master key this device keeps go; the device key behind `Host.wrap` stays.
    pub fn forget_keys(&self) {
        // The last run's target holds the same keys and a client of the bucket: it goes with them.
        self.release_run();
        self.secrets().clear();
    }

    /// What the device keeps for the destination besides its keys, in this order: the last run's target; the library's saved list; the restore's
    /// queue (first the hidden rows it names, through `phone`, then the file); the caches; the links and the share site;
    /// then the index journal and the state; then the removal writer's queue and records **of this place** (left behind,
    /// the same place set up again with the same key would apply the old requests and look at the old put backs again).
    /// Another place's are not touched; with no destination known, every place's go. No key is read. Call with no
    /// restore running, and with no removal run going.
    pub fn forget_local(&self, phone: Arc<dyn PhoneSide>) {
        // First the last run's target: kept, its `listed` would store the journal it read in the bucket that is being
        // left, and write the journal and the state again.
        self.release_run();
        let keep = &*self.host.keep;
        delete_tree(keep, files::LIBRARY);
        // The queue's hidden rows go first (through `phone`, which deletes only a hidden row of the host's own), then the file.
        if crate::restore::job::forget_queue(self.host.keep.clone(), &*phone).is_err() {
            self.host.log.w(TAG.to_owned(), "forgetLocal: the restore queue could not be removed".to_owned());
        }
        crate::setup::caches::LibraryCaches::new(self.host.clone()).forget();
        for name in [files::SHARES, files::SHARE_SITE] {
            let _ = keep.delete(name.to_owned());
            let _ = keep.delete(format!("{name}.tmp"));
        }
        let _ = keep.delete(files::JOURNAL.to_owned());
        let _ = keep.delete(files::STATE.to_owned());
        let _ = keep.delete(format!("{}.tmp", files::STATE));
        self.forget_removal_files();
    }

    /// The requests that wait and the purge's records of the place in use go; with no place in use, those of every place.
    fn forget_removal_files(&self) {
        let keep = &*self.host.keep;
        let names: Vec<String> = match self.destination() {
            Some(to) => [files::removal_queue(&to.target_id()), files::removal_records(&to.target_id())].into_iter().flat_map(|n| [format!("{n}.tmp"), n]).collect(),
            None => keep.list("cloud-remov".to_owned()).map(|all| all.into_iter().map(|e| e.name).filter(|n| files::is_removal_file(n)).collect()).unwrap_or_default(),
        };
        let stayed = names.into_iter().filter(|n| keep.delete(n.clone()).is_err()).count();
        if stayed > 0 {
            self.host.log.w(TAG.to_owned(), format!("forgetLocal: {stayed} removal files could not be removed"));
        }
    }
}

/// What a session starts from: the place, the loaded secrets (wiped on drop) and the stamp of this key and place.
pub struct Ready {
    pub to: Destination,
    pub saved: Saved,
    pub stamp: String,
}

/// Why nothing can start from `to`, `consent` and the loaded `saved`, or `None`, in this order: no destination, no
/// consent, a folder with one of the backup's own names in it, then secrets that are missing, kept for another place or
/// a master key of zeros. Secrets that do not open are their own reason: no request was made.
pub fn why_not(to: Option<&Destination>, consent: &dyn Consent, saved: Option<&Saved>) -> Option<CloudWhy> {
    let Some(to) = to else { return Some(CloudWhy::WrongEndpoint) };
    if !consent.allows(to.host.clone(), to.bucket.clone()) {
        return Some(CloudWhy::NotAllowed);
    }
    // A folder name an older build let through (the form refuses it now): checked again before anything is sent.
    if prefix_clashes(&to.prefix) {
        return Some(CloudWhy::BadFolder);
    }
    match saved {
        None => Some(CloudWhy::NoSecrets),
        // Kept for another destination (a process death between the keep and the choices, or an older file).
        Some(s) if s.target_id != to.target_id() => Some(CloudWhy::NoSecrets),
        // A master key of zeros (a setup an older build left half made) protects nothing.
        Some(s) if !repo::usable(&s.master[..]) => Some(CloudWhy::NoSecrets),
        Some(_) => None,
    }
}

/// Kotlin `CloudFormat.prefixClashes`: a folder with one of the repository's own names as any of its parts.
pub fn prefix_clashes(prefix: &str) -> bool {
    prefix.split('/').any(|part| TOP_NAMES.contains(&part))
}

/// Every name under `dir` (`dir/...`) and `dir` itself (Kotlin `deleteRecursively` over a store).
pub(crate) fn delete_tree(store: &dyn Store, dir: &str) {
    if let Ok(names) = store.list(format!("{dir}/")) {
        for n in names {
            let _ = store.delete(n.name);
        }
    }
    let _ = store.delete(dir.to_owned());
}

/// The reads of a session whose later door the host would not give: every call is the place the host may not reach.
/// A backup run inside the process's flag: it leaves however the run ends.
/// A run inside the process's one flag (`Repository::try_enter_run`): it leaves once, at `leave` or at the drop.
pub struct RunGuard {
    running: Arc<crate::backup::engine::BackupRunning>,
    left: std::sync::atomic::AtomicBool,
}

impl RunGuard {
    /// The run is over. Asked again, nothing: a second leave never lets another run's entry go.
    pub fn leave(&self) {
        if !self.left.swap(true, std::sync::atomic::Ordering::SeqCst) {
            self.running.exit();
        }
    }
}

impl Drop for RunGuard {
    fn drop(&mut self) {
        self.leave();
    }
}

impl core::fmt::Debug for RunGuard {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("RunGuard")
    }
}

/// What the caller's cancel watches for each door of a session: it ends the door's calls but does not keep it, so a client the
/// session let go of (CloudReader drops a client cancelled alone) frees its door.
struct WeakDoor(std::sync::Weak<dyn Door>);

impl Door for WeakDoor {
    fn host(&self) -> String {
        self.0.upgrade().map(|d| d.host()).unwrap_or_default()
    }

    fn bucket(&self) -> String {
        self.0.upgrade().map(|d| d.bucket()).unwrap_or_default()
    }

    fn send(&self, call: Call) -> Result<Response, NetError> {
        self.0.upgrade().map_or(Err(NetError::Stopped), |d| d.send(call))
    }

    fn now_ms(&self) -> i64 {
        self.0.upgrade().map_or(0, |d| d.now_ms())
    }

    fn adjust_clock(&self, server_ms: i64) {
        if let Some(d) = self.0.upgrade() {
            d.adjust_clock(server_ms);
        }
    }

    fn cancel(&self) {
        if let Some(d) = self.0.upgrade() {
            d.cancel();
        }
    }
}

struct NoReads;

impl ObjectReads for NoReads {
    fn list_page(&self, _prefix: &str, _max_keys: u32, _token: Option<&str>) -> Result<Page, CloudError> {
        Err(CloudError::Unavailable(CloudWhy::WrongEndpoint))
    }

    fn get_limited(&self, _key: &str, _limit: u64) -> Result<Option<Vec<u8>>, CloudError> {
        Err(CloudError::Unavailable(CloudWhy::WrongEndpoint))
    }

    fn get_ranged(&self, _key: &str, _from: u64, _to_inclusive: u64) -> Result<RangedAnswer, CloudError> {
        Err(CloudError::Unavailable(CloudWhy::WrongEndpoint))
    }

    fn head(&self, _key: &str) -> Result<Option<S3Head>, CloudError> {
        Err(CloudError::Unavailable(CloudWhy::WrongEndpoint))
    }
}
