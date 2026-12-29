//! Kotlin `ShareCreator` and `ShareHeaders` (docs/WEB_SHARING.md sections 3, 4 and 7): makes a link. Checks what was asked,
//! reads the items' headers (`LANES` at a time), derives `K_o` and `K_t`, (tier 1) presigns `s/<shareId>`, `o/<id>` and `t/<id>`
//! for the one same moment, builds and seals the manifest with a fresh `S`, `PUT`s `s/<shareId>`, and (tier 2) registers the
//! share. Blocking. A stop (or a closed session) ends it at the next step as `OpenWhy::Closed`: before the `PUT` nothing is
//! written; after it, at worst a stray `s/` object no link names; a stop after the registration cancels it again (best effort).
//! A tier 1 link makes no request to anyone but the bucket.
//!
//! The session it reads and writes through is `ShareBucket` (Kotlin `CloudReader` plus `ShareWriter`): S4's reader and S1's
//! client implement it once they land.

use crate::cancel::Cancel;
use crate::entry::CloudEntry;
use crate::error::{CloudError, CloudWhy, OpenWhy};
use crate::ports::{Clock, Log, Rng};
use crate::share::address;
use crate::share::expiry::{self, ShareExpiry};
use crate::share::link::{ShareId, ShareLink, tier_number};
use crate::share::list::ShareRecord;
use crate::share::registrar::{ServiceWhy, ShareRegistrar};
use gcb_core::format::{self, HEADER, KIND_ORIGINAL, KIND_THUMB};
use gcb_core::share::{Item, Manifest, Tier, Urls};
use gcb_core::sigv4::{self, Credentials};
use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, PoisonError};
use zeroize::Zeroizing;

/// Header reads at once.
pub const LANES: usize = 6;
/// Tries of one header read that fails in a way that clears up by itself.
pub const TRIES: u32 = 3;
pub const BACK_OFF_MS: u64 = 250;
/// How long a made fallback link waits, at most, for the cancel of the failed one.
pub const CANCEL_WAIT_MS: u64 = 2_000;
/// The longest optional title, in UTF-16 units as the sheet counts them.
pub const MAX_TITLE: usize = 200;
const TAG: &str = "ShareCreator";

/// A ranged read's answer as the bucket gave it.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Ranged {
    pub status: u16,
    pub content_range: Option<String>,
    pub bytes: Vec<u8>,
}

/// A read-only session of the destination as a link is made from it, and the manifest's one `PUT`. Names are relative to the
/// folder prefix.
pub trait ShareBucket: Send + Sync {
    /// `None` when a request may go now (`allow_metered`: the owner's tap for mobile data).
    fn gate(&self, allow_metered: bool) -> Option<OpenWhy>;
    /// The session's repository check, when it refused.
    fn refusal(&self) -> Option<(OpenWhy, Option<CloudWhy>)>;
    /// `GET name` with `Range: bytes=from-to`. A 404 is `CloudError::Missing`. `cancel` is the run's stop: it must end this read
    /// at once (Kotlin's reads client of their own, cancelled with the run: a client made with this `Cancel`).
    fn get_range(&self, name: &str, from: u64, to: u64, cancel: &Arc<Cancel>) -> Result<Ranged, CloudError>;
    fn put(&self, name: &str, bytes: Vec<u8>) -> Result<(), CloudError>;
    /// The master key for one use; `None` once the session is closed.
    fn master(&self) -> Option<Zeroizing<[u8; 32]>>;
    fn closed(&self) -> bool;
    /// The destination's stamp (a failed registration's headers are used again only for the same one).
    fn stamp(&self) -> String;
}

/// What tier 1 presigns with: the destination's signing pair, region and address as the gateway sends a request (`host` with
/// its port when it has one, `prefix` the folder prefix). `Debug` says nothing.
pub struct ShareSigning {
    pub signer: Credentials,
    pub region: String,
    pub host: String,
    pub bucket: String,
    pub prefix: String,
}

impl core::fmt::Debug for ShareSigning {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("ShareSigning(hidden)")
    }
}

/// What a link is made of: the chosen items (in the order chosen), how long it works, its tier, the viewer's origin and a title.
#[derive(Debug, Clone)]
pub struct ShareRequest {
    pub items: Vec<CloudEntry>,
    pub expiry: ShareExpiry,
    pub tier: Tier,
    pub viewer: String,
    pub title: Option<String>,
    /// The owner's tap for mobile data; without it, a link is not made on mobile data.
    pub allow_metered: bool,
}

/// The headers of `o/<id>` and, when shared with one, `t/<id>`: their salts make the item keys.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Headers {
    pub original: [u8; HEADER],
    pub thumb: Option<[u8; HEADER]>,
}

#[derive(Debug, Clone, PartialEq, Eq)]
enum ItemHeaders {
    Read(Headers),
    Missing,
    Damaged,
}

/// Why a link was not made, in the library's words: `missing` and `damaged` name the items that cannot be shared, by id.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ShareFailed {
    pub why: OpenWhy,
    pub refused: Option<CloudWhy>,
    pub missing: Vec<String>,
    pub damaged: Vec<String>,
}

impl ShareFailed {
    fn of(why: OpenWhy) -> ShareFailed {
        ShareFailed { why, refused: None, missing: Vec::new(), damaged: Vec::new() }
    }
}

/// The share service did not take a tier 2 link (its `S` is wiped). Offer a tier 1 link instead (`fall_back`), never silently.
/// It keeps the items' headers (no key: a salt is in every object's header) and the stamp, so the fallback reads them once.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct ShareRegistrationFailed {
    pub id: ShareId,
    pub cause: ServiceWhy,
    headers: HashMap<String, Headers>,
    stamp: String,
}

#[derive(Debug, Clone, PartialEq, Eq)]
pub enum CreateError {
    Failed(ShareFailed),
    Registration(ShareRegistrationFailed),
    /// A sheet's mistake, never the owner's (Kotlin `IllegalArgumentException`): nothing was read or written.
    Refused(&'static str),
}

impl From<ShareFailed> for CreateError {
    fn from(f: ShareFailed) -> CreateError {
        CreateError::Failed(f)
    }
}

/// A link that was made: the link, the record for the list, and the exact moment it stops working (0: never).
#[derive(Debug)]
pub struct ShareCreated {
    pub link: ShareLink,
    pub record: ShareRecord,
    pub end_ms: i64,
}

/// A bucket's failure in the library's words: closed beats everything.
pub fn reason_of(e: &CloudError, closed: bool) -> (OpenWhy, Option<CloudWhy>) {
    match e {
        _ if closed => (OpenWhy::Closed, None),
        CloudError::Stopped => (OpenWhy::Closed, None),
        CloudError::Unavailable(why) => (OpenWhy::Refused, Some(*why)),
        CloudError::Format(_) => (OpenWhy::Damaged, None),
        CloudError::Missing => (OpenWhy::Missing, None),
        CloudError::BadAnswer(_) | CloudError::TooLarge => (OpenWhy::BadAnswers, None),
        // A dropped connection, a 5xx after the tries, or an answer of no known kind: Try again.
        CloudError::Transient(_) | CloudError::Refused { .. } => (OpenWhy::Unreachable, None),
    }
}

/// What a header read ended in, besides a header.
enum Refusal {
    Cloud(CloudError),
    Why(OpenWhy),
}

pub struct ShareCreator {
    pub bucket: Arc<dyn ShareBucket>,
    pub signing: ShareSigning,
    /// The share service, for tier 2 (`None`: only tier 1).
    pub registrar: Option<Arc<dyn ShareRegistrar>>,
    /// The clock links are signed and dated with.
    pub clock: Arc<dyn Clock>,
    pub rng: Arc<dyn Rng>,
    pub log: Arc<dyn Log>,
}

/// A manifest's name no link has, to try the signing facts with.
fn probe() -> String {
    format!("{}{}", ShareId::PREFIX, "0".repeat(2 * ShareId::BYTES))
}

impl ShareCreator {
    /// `progress` is told how many of the items' headers are read so far, of how many.
    pub fn create(&self, request: &ShareRequest, progress: &(dyn Fn(u32, u32) + Sync), cancel: &Arc<Cancel>) -> Result<ShareCreated, CreateError> {
        self.run(request, progress, cancel, &HashMap::new())
    }

    /// The tier 1 link offered after `failed`: a **new** share id and `S`, and a best-effort cancel of the failed id (a
    /// registration whose answer was lost may have been made), sent at once on a thread of its own while the link is made; once
    /// made, the cancel gets at most `CANCEL_WAIT_MS` more (a stop ends that wait). Its answer never changes the outcome.
    pub fn fall_back(&self, failed: &ShareRegistrationFailed, request: &ShareRequest, progress: &(dyn Fn(u32, u32) + Sync), cancel: &Arc<Cancel>) -> Result<ShareCreated, CreateError> {
        if request.tier != Tier::Presigned {
            return Err(CreateError::Refused("a fallback is a tier 1 link"));
        }
        let done = Arc::new(AtomicBool::new(false));
        if let Some(service) = self.registrar.clone() {
            let (id, log, done) = (failed.id.clone(), self.log.clone(), done.clone());
            std::thread::spawn(move || {
                if let Err(why) = service.cancel(&id) {
                    log.w(TAG.to_owned(), format!("fallBack: the failed share could not be cancelled, {why:?}"));
                }
                done.store(true, Ordering::SeqCst);
            });
        } else {
            done.store(true, Ordering::SeqCst);
        }
        if cancel.is_cancelled() {
            return Err(ShareFailed::of(OpenWhy::Closed).into());
        }
        let known = if failed.stamp == self.bucket.stamp() { failed.headers.clone() } else { HashMap::new() };
        let made = self.run(request, progress, cancel, &known)?;
        let mut waited = 0;
        while !done.load(Ordering::SeqCst) && waited < CANCEL_WAIT_MS && self.clock.sleep_ms(50, cancel.clone()) {
            waited += 50;
        }
        Ok(made)
    }

    fn stopped(&self, cancel: &Cancel) -> bool {
        cancel.is_cancelled() || self.bucket.closed()
    }

    fn failure(&self, e: &CloudError) -> ShareFailed {
        let (why, refused) = reason_of(e, self.bucket.closed());
        ShareFailed { refused, ..ShareFailed::of(why) }
    }

    fn run(&self, request: &ShareRequest, progress: &(dyn Fn(u32, u32) + Sync), cancel: &Arc<Cancel>, known: &HashMap<String, Headers>) -> Result<ShareCreated, CreateError> {
        let items = self.checked(request)?;
        if let Some(why) = self.bucket.gate(request.allow_metered) {
            return Err(ShareFailed::of(why).into());
        }
        if let Some((why, refused)) = self.bucket.refusal() {
            return Err(ShareFailed { refused, ..ShareFailed::of(why) }.into());
        }
        let to_read: Vec<CloudEntry> = items.iter().filter(|e| !known.contains_key(&e.id)).cloned().collect();
        let reused = (items.len() - to_read.len()) as u32;
        let total = items.len() as u32;
        let read = self.read_headers(&to_read, &|n| progress(reused + n, total), cancel).map_err(|r| match r {
            Refusal::Cloud(e) => self.failure(&e),
            Refusal::Why(why) => ShareFailed::of(why),
        })?;
        if to_read.is_empty() {
            progress(total, total);
        }
        let mut headers: HashMap<String, Headers> = known.clone();
        let (mut missing, mut damaged) = (Vec::new(), Vec::new());
        for e in &items {
            match read.get(&e.id) {
                Some(ItemHeaders::Read(h)) => {
                    headers.insert(e.id.clone(), h.clone());
                }
                Some(ItemHeaders::Missing) => missing.push(e.id.clone()),
                Some(ItemHeaders::Damaged) => damaged.push(e.id.clone()),
                None => {}
            }
        }
        if !missing.is_empty() || !damaged.is_empty() {
            let why = if missing.is_empty() { OpenWhy::Damaged } else { OpenWhy::Missing };
            return Err(ShareFailed { why, refused: None, missing, damaged }.into());
        }
        if self.stopped(cancel) {
            return Err(ShareFailed::of(OpenWhy::Closed).into());
        }
        let id = ShareId::random(&*self.rng).map_err(|_| CreateError::Refused("no random bytes"))?;
        let s: Zeroizing<[u8; 32]> = Zeroizing::new(self.rng.bytes(32).ok().and_then(|b| b.try_into().ok()).ok_or(CreateError::Refused("no random bytes"))?);
        self.make(request, &items, &headers, &id, &s, cancel)
    }

    /// The chosen items, once, after every check of what was asked: all of them run before any request, so a link is never half
    /// made for a reason the sheet could have known.
    fn checked(&self, request: &ShareRequest) -> Result<Vec<CloudEntry>, CreateError> {
        let mut seen = std::collections::HashSet::new();
        let items: Vec<CloudEntry> = request.items.iter().filter(|e| seen.insert(e.id.clone())).cloned().collect();
        let refuse = |why| Err(CreateError::Refused(why));
        if !(1..=gcb_core::share::MAX_ITEMS).contains(&items.len()) {
            return refuse("1 to 500 items");
        }
        if items.iter().any(|e| !gcb_core::index::is_id(&e.id)) {
            return refuse("an item without an object id");
        }
        if !request.expiry.allows(request.tier) {
            return refuse("that time is not for this tier");
        }
        if request.tier == Tier::Service && self.registrar.is_none() {
            return refuse("no share service");
        }
        if address::viewer(&request.viewer).as_deref() != Some(request.viewer.as_str()) {
            return refuse("the viewer's address is not in its checked form");
        }
        if request.title.as_ref().is_some_and(|t| t.encode_utf16().count() > MAX_TITLE) {
            return refuse("the title is too long");
        }
        if request.tier == Tier::Presigned && !self.signs_objects() {
            return refuse("the bucket's signing facts make no address of an object");
        }
        Ok(items)
    }

    /// Whether the signing facts presign an address of an object of this bucket (a prefix without its slash would not).
    fn signs_objects(&self) -> bool {
        self.presigned(&probe(), &sigv4::amz_date(0), 1).is_some_and(|u| address::is_object_url(&u, &probe()))
    }

    fn presigned(&self, name: &str, amz_date: &str, life: u64) -> Option<String> {
        let path = format!("/{}/{}{name}", self.signing.bucket, self.signing.prefix);
        sigv4::presign(&self.signing.signer, &self.signing.region, &self.signing.host, &path, amz_date, life).ok().map(|(url, _)| url)
    }

    fn make(&self, request: &ShareRequest, items: &[CloudEntry], headers: &HashMap<String, Headers>, id: &ShareId, s: &[u8; 32], cancel: &Arc<Cancel>) -> Result<ShareCreated, CreateError> {
        // One moment for every address and for the manifest's own times, to the second (a signature's date has none).
        let at = expiry::second(self.clock.now_ms());
        let end_ms = request.expiry.end_ms(at);
        let life = request.expiry.duration_ms().unwrap_or(0) as u64 / 1000;
        let amz_date = sigv4::amz_date(at);
        let presigned = request.tier == Tier::Presigned;
        let url = |name: &str| self.presigned(name, &amz_date, life).ok_or(CreateError::Refused("an address that cannot be presigned"));
        let master = self.bucket.master().ok_or(ShareFailed::of(OpenWhy::Closed))?;
        let mut list = Vec::with_capacity(items.len());
        for e in items {
            let h = headers.get(&e.id).ok_or(CreateError::Refused("an item without its headers"))?;
            let raw: [u8; 32] = gcb_core::hex_array(&e.id).map_err(|_| CreateError::Refused("an item without an object id"))?;
            let (original, thumb) = gcb_core::share::item_keys(&master, &raw, &h.original, h.thumb.as_ref().map(|t| &t[..])).map_err(|_| ShareFailed::of(OpenWhy::Damaged))?;
            let urls = if presigned { Some(Urls { original: url(&format!("o/{}", e.id))?, thumb: if thumb.is_some() { Some(url(&format!("t/{}", e.id))?) } else { None } }) } else { None };
            list.push(Item { id: e.id.clone(), name: e.name.clone(), mime: e.mime.clone(), size: e.size, width: e.width, height: e.height, taken_ms: e.taken_ms, original, thumb, urls });
        }
        drop(master);
        let manifest = Manifest { created_ms: at, end_ms, title: request.title.clone(), items: list };
        let sealed = gcb_core::share::seal_manifest(s, id.hex(), &manifest).map_err(|_| CreateError::Refused("a manifest that cannot be sealed"))?;
        drop(manifest);
        if self.stopped(cancel) {
            return Err(ShareFailed::of(OpenWhy::Closed).into());
        }
        self.bucket.put(&id.object_name(), sealed).map_err(|e| self.failure(&e))?;
        // From here a stop leaves a stray s/ object: never read, never named by a link that was shown.
        if self.stopped(cancel) {
            return Err(ShareFailed::of(OpenWhy::Closed).into());
        }
        let link = if presigned {
            ShareLink::presigned(&request.viewer, s, id, &url(&id.object_name())?).map_err(|_| CreateError::Refused("not a link"))?
        } else {
            self.register(&request.viewer, s, id, end_ms, items, headers, cancel)?
        };
        let photos = items.iter().filter(|e| !e.mime.starts_with("video/")).count() as u32;
        let host = if presigned { None } else { self.registrar.as_ref().map(|r| r.host()) };
        let record = ShareRecord::new(id.clone(), s, request.tier, at, end_ms, photos, items.len() as u32 - photos, &link.text(), host.as_deref(), false).map_err(|_| CreateError::Refused("not a record"))?;
        self.log.i(TAG.to_owned(), format!("create: tier {}, {} items", tier_number(request.tier), items.len()));
        Ok(ShareCreated { link, record, end_ms })
    }

    #[allow(clippy::too_many_arguments)]
    fn register(&self, viewer: &str, s: &[u8; 32], id: &ShareId, end_ms: i64, items: &[CloudEntry], headers: &HashMap<String, Headers>, cancel: &Arc<Cancel>) -> Result<ShareLink, CreateError> {
        let service = self.registrar.as_ref().ok_or(CreateError::Refused("no share service"))?;
        let mut keys = vec![id.object_name()];
        for e in items {
            keys.push(format!("o/{}", e.id));
            if headers.get(&e.id).is_some_and(|h| h.thumb.is_some()) {
                keys.push(format!("t/{}", e.id));
            }
        }
        if let Err(cause) = service.register(id, end_ms, &keys) {
            let kept = items.iter().filter_map(|e| headers.get(&e.id).map(|h| (e.id.clone(), h.clone()))).collect();
            return Err(CreateError::Registration(ShareRegistrationFailed { id: id.clone(), cause, headers: kept, stamp: self.bucket.stamp() }));
        }
        if self.stopped(cancel) {
            if let Err(why) = service.cancel(id) {
                self.log.w(TAG.to_owned(), format!("register: a share made under a stop could not be cancelled, {why:?}"));
            }
            return Err(ShareFailed::of(OpenWhy::Closed).into());
        }
        ShareLink::service(viewer, s, id).map_err(|_| CreateError::Refused("not a link"))
    }

    // ------------------------------------------------------------------------------------------------------- the headers

    /// What the headers of `items` said, by id, read `LANES` at a time. The first failure in the items' order ends it (the lanes
    /// stop at their next item); a stop is `OpenWhy::Closed`.
    fn read_headers(&self, items: &[CloudEntry], done: &(dyn Fn(u32) + Sync), cancel: &Arc<Cancel>) -> Result<HashMap<String, ItemHeaders>, Refusal> {
        let next = AtomicUsize::new(0);
        let count = AtomicU32::new(0);
        let broken = AtomicBool::new(false);
        let answers: Mutex<Vec<Option<Result<ItemHeaders, Refusal>>>> = Mutex::new((0..items.len()).map(|_| None).collect());
        std::thread::scope(|scope| {
            for _ in 0..LANES.min(items.len()) {
                scope.spawn(|| {
                    loop {
                        let n = next.fetch_add(1, Ordering::SeqCst);
                        let Some(e) = items.get(n) else { break };
                        if broken.load(Ordering::SeqCst) || self.stopped(cancel) {
                            break;
                        }
                        let answer = self.item(e, cancel);
                        if answer.is_err() {
                            broken.store(true, Ordering::SeqCst);
                        } else {
                            done(count.fetch_add(1, Ordering::SeqCst) + 1);
                        }
                        if let Some(slot) = answers.lock().unwrap_or_else(PoisonError::into_inner).get_mut(n) {
                            *slot = Some(answer);
                        }
                    }
                });
            }
        });
        let answers = answers.into_inner().unwrap_or_else(PoisonError::into_inner);
        let mut out = HashMap::new();
        for (e, answer) in items.iter().zip(answers) {
            match answer {
                Some(Ok(h)) => {
                    out.insert(e.id.clone(), h);
                }
                Some(Err(r)) => return Err(r),
                // Not read: a stop, or a lane that stopped after a failure (which comes first in this order or later).
                None => {}
            }
        }
        if out.len() < items.len() {
            if self.stopped(cancel) {
                return Err(Refusal::Why(OpenWhy::Closed));
            }
            return Err(Refusal::Why(OpenWhy::Unreachable));
        }
        Ok(out)
    }

    fn item(&self, e: &CloudEntry, cancel: &Arc<Cancel>) -> Result<ItemHeaders, Refusal> {
        if self.stopped(cancel) {
            return Err(Refusal::Why(OpenWhy::Closed));
        }
        let total = format::object_length(KIND_ORIGINAL, e.size).map_err(|_| Refusal::Why(OpenWhy::Damaged))?;
        let original = match self.header(&format!("o/{}", e.id), KIND_ORIGINAL, Some(total), cancel)? {
            Read::Missing => return Ok(ItemHeaders::Missing),
            Read::Damaged => return Ok(ItemHeaders::Damaged),
            Read::Header(h) => h,
        };
        // A thumbnail that is not there or not ours makes the item go without one, never the share fail.
        let thumb = if e.thumbnail {
            match self.header(&format!("t/{}", e.id), KIND_THUMB, None, cancel)? {
                Read::Header(h) => Some(h),
                Read::Missing | Read::Damaged => None,
            }
        } else {
            None
        };
        Ok(ItemHeaders::Read(Headers { original, thumb }))
    }

    /// `once`, tried again after a failure that clears up by itself, `BACK_OFF_MS` and then twice that later.
    fn header(&self, name: &str, kind: u8, total: Option<u64>, cancel: &Arc<Cancel>) -> Result<Read, Refusal> {
        let mut tries = 0;
        loop {
            match self.once(name, kind, total, cancel) {
                Err(Refusal::Cloud(CloudError::Transient(e))) => {
                    tries += 1;
                    if tries >= TRIES {
                        return Err(Refusal::Cloud(CloudError::Transient(e)));
                    }
                }
                other => return other,
            }
            if !self.clock.sleep_ms(BACK_OFF_MS * u64::from(tries), cancel.clone()) || self.stopped(cancel) {
                return Err(Refusal::Why(OpenWhy::Closed));
            }
        }
    }

    /// The header of `name`, `Missing` when it is not there, or `Damaged`. `total` is the object's length when the index says it.
    fn once(&self, name: &str, kind: u8, total: Option<u64>, cancel: &Arc<Cancel>) -> Result<Read, Refusal> {
        let last = HEADER as u64 - 1;
        let answer = match self.bucket.get_range(name, 0, last, cancel) {
            Ok(a) => a,
            Err(CloudError::Missing) => return Ok(Read::Missing),
            // Nothing of the range is there: an object shorter than the list says. A body longer than asked is refused unread.
            Err(CloudError::Refused { status: 416, .. }) => return Ok(Read::Damaged),
            Err(CloudError::TooLarge) => return Err(Refusal::Why(OpenWhy::BadAnswers)),
            Err(e) => return Err(Refusal::Cloud(e)),
        };
        if answer.status == 416 {
            return Ok(Read::Damaged);
        }
        let range = answer.content_range.as_deref().unwrap_or("");
        match total {
            Some(total) => {
                if answer.status != 206 {
                    return Err(Refusal::Why(OpenWhy::BadAnswers));
                }
                if !gcb_core::container::content_range_is(range, 0, last, total) {
                    // Another length than the list says: this object's damage, not a bucket that misreads ranges.
                    return match total_of(range) {
                        Some(said) if said != total => Ok(Read::Damaged),
                        _ => Err(Refusal::Why(OpenWhy::BadAnswers)),
                    };
                }
                if answer.bytes.len() != HEADER {
                    return Err(Refusal::Why(OpenWhy::BadAnswers));
                }
            }
            None => {
                if answer.status != 206 {
                    return Err(Refusal::Why(OpenWhy::BadAnswers));
                }
                let got = answer.bytes.len();
                // The whole object, shorter than a header: a thumbnail cut short, not a bucket that misreads ranges.
                if (1..HEADER).contains(&got) && starts(range, got, Some(got as u64)) {
                    return Ok(Read::Damaged);
                }
                if got != HEADER || !starts(range, HEADER, None) {
                    return Err(Refusal::Why(OpenWhy::BadAnswers));
                }
                let length = total_of(range).ok_or(Refusal::Why(OpenWhy::BadAnswers))?;
                if format::plain_length(kind, length).is_err() {
                    return Ok(Read::Damaged);
                }
            }
        }
        let mut header = [0u8; HEADER];
        header.copy_from_slice(&answer.bytes);
        if format::parse_header(&header, kind).is_err() {
            return Ok(Read::Damaged);
        }
        Ok(Read::Header(header))
    }
}

enum Read {
    Header([u8; HEADER]),
    Missing,
    Damaged,
}

/// `bytes a-b/N` read loosely (the unit in any case, spaces after it, no leading zeros): its three numbers.
fn parts(range: &str) -> Option<(u64, u64, Option<u64>)> {
    let v = range.trim_matches(' ');
    let rest = v.get(..5).filter(|u| u.eq_ignore_ascii_case("bytes")).and(v.get(5..))?;
    let nums = rest.trim_start_matches(' ');
    if nums.len() == rest.len() {
        return None;
    }
    let num = |s: &str| (!s.is_empty() && s.bytes().all(|c| c.is_ascii_digit()) && (s == "0" || !s.starts_with('0'))).then(|| s.parse::<u64>().ok()).flatten();
    let (range, n) = nums.split_once('/')?;
    let (x, y) = range.split_once('-')?;
    let total = if n.bytes().all(|c| c.is_ascii_digit()) && !n.is_empty() { Some(num(n)?) } else { return None };
    Some((num(x)?, num(y)?, total))
}

/// The total of a `Content-Range` (any numbers), only to tell another length from another range.
fn total_of(range: &str) -> Option<u64> {
    parts(range).and_then(|(_, _, t)| t)
}

/// Kotlin `contentRangeStarts`: `bytes 0-(count-1)/N`, and `N == total` when one is given.
fn starts(range: &str, count: usize, total: Option<u64>) -> bool {
    parts(range).is_some_and(|(a, b, n)| a == 0 && b + 1 == count as u64 && total.is_none_or(|t| n == Some(t)))
}
