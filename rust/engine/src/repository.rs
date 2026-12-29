//! Kotlin `Repository`, `Host` and `BucketDoors`: the package's front door (docs/PACKAGE_API.md). One `Repository` per
//! destination; it hands out the facade objects (setup, backup target, library visit, restore job, share links), each a
//! plain `Arc` object, `Send + Sync`, with interior state, so the ffi crate exports them as they are. Owned by S2: the
//! backup methods only delegate to S3's `backup::engine`, the others construct S4's and S5's objects, so no other stream
//! edits this file.
#![allow(unused_variables, dead_code)]

use crate::backup::engine::BackupResult;
use crate::backup::target::BucketBackupTarget;
use crate::bucket::gateway::AccessKeys;
use crate::cancel::Cancel;
use crate::destination::Destination;
use crate::error::CloudWhy;
use crate::library::visit::{LibraryHost, LibraryVisit};
use crate::library::reader::CloudReader;
use crate::ports::{Clock, Consent, Door, LinkSource, Log, PhoneSide, Places, Rng, SecretWrap, ShareDoors, Store, ThumbnailMaker};
use crate::restore::job::RestoreJob;
use crate::setup::caches::SavedCopies;
use crate::share::links::ShareLinks;
use std::sync::Arc;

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
    pub consent: Arc<dyn Consent>,
    pub clock: Arc<dyn Clock>,
    pub rng: Arc<dyn Rng>,
    pub log: Arc<dyn Log>,
}

/// Kotlin `BackupOptions`.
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

/// Kotlin `BackupParts`.
pub struct BackupParts {
    pub thumbnails: Arc<dyn ThumbnailMaker>,
}

pub struct Repository {
    pub host: Arc<Host>,
    pub places: Arc<dyn Places>,
}

impl Repository {
    pub fn new(host: Arc<Host>, places: Arc<dyn Places>) -> Arc<Repository> {
        Arc::new(Repository { host, places })
    }

    /// Where the backup lives now (the host's choice, read each time).
    pub fn destination(&self) -> Option<Destination> {
        self.places.destination()
    }

    /// Why a run cannot start now, without a request (consent, secrets, folder).
    pub fn cannot_start(&self) -> Option<CloudWhy> {
        todo!("S2: Repository.cannotStart")
    }

    /// The destination's stamp (the id caches and queues are tied to).
    pub fn stamp(&self) -> Option<String> {
        todo!("S2: Repository.stamp")
    }

    pub fn setup(&self) -> Arc<crate::setup::bucket_setup::BucketSetup> {
        crate::setup::bucket_setup::BucketSetup::new(self.host.clone())
    }

    /// A backup target for one run, stopped by `cancel`.
    pub fn backup_target(&self, parts: BackupParts, options: BackupOptions, cancel: Arc<Cancel>) -> Result<BucketBackupTarget, CloudWhy> {
        crate::backup::engine::open_target(self, parts, options, cancel)
    }

    /// One whole run: plan, uploads, endings (the worker's single call).
    pub fn back_up(&self, parts: BackupParts, options: BackupOptions, cancel: Arc<Cancel>) -> BackupResult {
        crate::backup::engine::back_up(self, parts, options, cancel)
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

    /// A reader of the backup for one session, closed with `cancel` (Kotlin `reader(scope, link)`).
    pub fn reader(&self, link: Arc<dyn LinkSource>, cancel: Arc<Cancel>) -> Result<Arc<CloudReader>, CloudWhy> {
        todo!("S2: Repository.reader")
    }

    pub fn sweep_open(&self, cap: u64) {
        todo!("S2: Repository.sweepOpen")
    }

    /// Forgets what this phone keeps of the destination (journal, state, queue, caches) and the restore rows it tracks.
    pub fn forget_local(&self, phone: Arc<dyn PhoneSide>) {
        todo!("S2: Repository.forgetLocal")
    }

    pub fn saved_copies(&self) -> SavedCopies {
        todo!("S2: Repository.savedCopies")
    }

    pub fn sweep_saved(&self, cap: u64) {
        todo!("S2: Repository.sweepSaved")
    }

    pub fn clear_saved_copies(&self) {
        todo!("S2: Repository.clearSavedCopies")
    }

    /// Forgets the keys on this phone (the bucket keeps the backup).
    pub fn forget_keys(&self) {
        todo!("S2: Repository.forgetKeys")
    }
}
