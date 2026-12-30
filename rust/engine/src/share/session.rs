//! A link made over a session of the destination (Kotlin `ShareTools`, `Repository.reader`'s share half, and the body of
//! `LibraryVisit.make`): the creator reads each item's headers through the session's reader and writes the one manifest
//! through a client of the session's own. `SessionShareBucket` is the creator's `ShareBucket` over them. A run's stop ends a
//! header read at once: the reads of one run go through a client of their own (`CloudReader::new_reads`), whose `Cancel` the
//! run's is chained to.

use crate::cancel::Cancel;
use crate::error::{CloudError, CloudWhy, OpenWhy};
use crate::library::reader::{CloudReader, ObjectReads};
use crate::repository::{Ready, Repository, INTERACTIVE_TRIES};
use crate::share::creator::{CreateError, Ranged, ShareBucket, ShareCreated, ShareCreator, ShareFailed, ShareRegistrationFailed, ShareRequest, ShareSigning};
use crate::share::links::LinkFiles;
use crate::share::registrar::ShareRegistrar;
use gcb_core::sigv4::Credentials;
use std::sync::{Arc, Mutex, PoisonError, Weak};
use zeroize::Zeroizing;

const TAG: &str = "ShareSession";

/// The one write a link makes: the manifest's `PUT` (Kotlin `ShareWriter`). Names are relative to the folder prefix.
pub type ShareWriter = Arc<dyn Fn(&str, Vec<u8>) -> Result<(), CloudError> + Send + Sync>;

/// What a session makes links with besides its reader (Kotlin `ShareTools`). `Debug` says nothing.
pub struct ShareTools {
    pub writer: ShareWriter,
    pub signing: ShareSigning,
}

impl core::fmt::Debug for ShareTools {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("ShareTools(hidden)")
    }
}

impl ShareTools {
    /// The tools of `reader`'s session over `repo`'s destination: the manifest goes through a client of its own with the
    /// interactive tries, stopped with the session; its addresses are signed for the destination's host, as a door sends it.
    pub fn of(repo: &Arc<Repository>, reader: &Arc<CloudReader>) -> Result<ShareTools, CloudWhy> {
        let Ready { to, saved, .. } = repo.ready()?;
        // Another destination than the session's (changed since it opened): no link is made from this session.
        if to.target_id() != reader.target_id {
            return Err(CloudWhy::NoSecrets);
        }
        let signing = ShareSigning {
            signer: Credentials::new(&saved.access.key_id, saved.access.sk.as_str()),
            region: to.region.clone(),
            host: to.host.clone(),
            bucket: to.bucket.clone(),
            prefix: to.prefix.clone(),
        };
        let (repo, stop, access) = (repo.clone(), reader.cancel_handle(), saved.access.clone());
        let writer: ShareWriter = Arc::new(move |name: &str, bytes: Vec<u8>| {
            // A stop of its own, chained to the session's: the door goes once the put has answered (Kotlin's client is
            // per call too), never held by the session until it closes.
            let own = Cancel::new();
            stop.chain(own.clone());
            let put = repo.client(&to, &access, own.clone(), INTERACTIVE_TRIES).ok_or(CloudError::Unavailable(CloudWhy::WrongEndpoint)).and_then(|c| c.put(name, bytes, &[]).map(|_| ()));
            own.cancel();
            put
        });
        Ok(ShareTools { writer, signing })
    }
}

/// The run's reads client: the run's `Cancel` it serves, the client, and its own stop.
type RunReads = (Weak<Cancel>, Arc<dyn ObjectReads>, Arc<Cancel>);

/// The creator's `ShareBucket` over a session: its reader and its writer. The run's reads client ends with the run's stop,
/// with the session's close, and when this bucket goes (`make`'s end, as Kotlin's `ShareHeaders` cancels it), so the
/// links of one visit never pile up open clients.
pub struct SessionShareBucket {
    reader: Arc<CloudReader>,
    writer: ShareWriter,
    run: Mutex<Option<RunReads>>,
}

impl SessionShareBucket {
    pub fn new(reader: Arc<CloudReader>, writer: ShareWriter) -> SessionShareBucket {
        SessionShareBucket { reader, writer, run: Mutex::new(None) }
    }

    /// The client of `cancel`'s run: made once per run, ended by the run's stop and by the session's close.
    fn reads_for(&self, cancel: &Arc<Cancel>) -> Result<Arc<dyn ObjectReads>, CloudError> {
        let mut run = self.run.lock().unwrap_or_else(PoisonError::into_inner);
        if let Some((of, reads, _)) = run.as_ref()
            && of.upgrade().is_some_and(|c| Arc::ptr_eq(&c, cancel))
        {
            return Ok(reads.clone());
        }
        let (reads, own) = self.reader.new_reads().map_err(|_| CloudError::Stopped)?;
        cancel.chain(own.clone());
        // The run before this one is over: its client goes.
        if let Some((_, _, before)) = run.replace((Arc::downgrade(cancel), reads.clone(), own)) {
            before.cancel();
        }
        Ok(reads)
    }
}

impl Drop for SessionShareBucket {
    fn drop(&mut self) {
        if let Some((_, _, own)) = self.run.get_mut().unwrap_or_else(PoisonError::into_inner).take() {
            own.cancel();
        }
    }
}

impl ShareBucket for SessionShareBucket {
    fn gate(&self, allow_metered: bool) -> Option<OpenWhy> {
        self.reader.gate(allow_metered)
    }

    fn refusal(&self) -> Option<(OpenWhy, Option<CloudWhy>)> {
        self.reader.check_refusal()
    }

    fn get_range(&self, name: &str, from: u64, to: u64, cancel: &Arc<Cancel>) -> Result<Ranged, CloudError> {
        let reads = self.reads_for(cancel)?;
        let a = reads.get_ranged(name, from, to)?;
        Ok(Ranged { status: a.status, content_range: a.content_range, bytes: a.bytes })
    }

    fn put(&self, name: &str, bytes: Vec<u8>) -> Result<(), CloudError> {
        (self.writer)(name, bytes)
    }

    fn master(&self) -> Option<Zeroizing<[u8; 32]>> {
        self.reader.with_master(|m| Zeroizing::new(*m)).ok()
    }

    fn closed(&self) -> bool {
        self.reader.closed()
    }

    fn stamp(&self) -> String {
        self.reader.stamp.clone()
    }
}

/// A made link and whether the device's list of links took it (Kotlin `MadeLink`). A list that cannot take it leaves the link
/// working: the sheet says so (Copy it now).
#[derive(Debug)]
pub struct MadeLink {
    pub made: ShareCreated,
    pub listed: bool,
}

/// A link of `request` over `reader`'s session of `repo` (Kotlin `LibraryVisit.make`): `failed` is the tier 2 registration
/// that failed, for its tier 1 fallback; `service` the share service for tier 2.
pub fn make(
    repo: &Arc<Repository>,
    reader: &Arc<CloudReader>,
    request: &ShareRequest,
    service: Option<Arc<dyn ShareRegistrar>>,
    failed: Option<&ShareRegistrationFailed>,
    progress: &(dyn Fn(u32, u32) + Sync),
    cancel: &Arc<Cancel>,
) -> Result<MadeLink, CreateError> {
    let tools = ShareTools::of(repo, reader).map_err(|why| ShareFailed { why: OpenWhy::Refused, refused: Some(why), missing: Vec::new(), damaged: Vec::new() })?;
    let h = &repo.host;
    let creator = ShareCreator {
        bucket: Arc::new(SessionShareBucket::new(reader.clone(), tools.writer)),
        signing: tools.signing,
        registrar: service,
        clock: h.clock.clone(),
        rng: h.rng.clone(),
        log: h.log.clone(),
    };
    let made = match failed {
        None => creator.create(request, progress, cancel)?,
        Some(f) => creator.fall_back(f, request, progress, cancel)?,
    };
    let files = LinkFiles::of(repo);
    let listed = reader
        .with_master(|m| files.with_list(&reader.target_id, m, |list| list.add(made.record.clone())))
        .ok()
        .flatten()
        .is_some_and(|added| added.is_ok());
    if !listed {
        h.log.w(TAG.to_owned(), "make: the link could not be listed".to_owned());
    }
    Ok(MadeLink { made, listed })
}
