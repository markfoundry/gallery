//! Kotlin `LibraryVisit`, `LibraryParts` and `LibraryOpen`: **one visit** of the library screen and its viewer. A visit holds
//! one read-only session at a time, closed (every request in flight ends, the key is wiped) when no screen of the visit is on
//! (`screen_stopped`) and opened again at the next need; `end` closes it for good. Over the session: the bucket's list
//! (`LibraryIndex`), the thumbnails and the originals. The list is read on a thread the visit owns, one read at a time; the
//! state is read from a `Mutex` (`state`).
//!
//! - **State:** the list saved on this phone at once, then the bucket's parts as they come (`Reading`); a read that ended is
//!   `Ready`; no network, `Offline` with what is saved; mobile data not allowed, `NeedsMeteredOk`; a bucket that did not
//!   answer, `Refused(NoConnection)` with what is saved; a refusal, `Refused(why)` with nothing.
//! - **Mobile data:** nothing is fetched on it until "Use mobile data this time"; the tap then holds for the list and the
//!   thumbnails until the library is left. An original asks for its own tap every time.
//! - **On this phone:** the rows are marked by the session's look at the phone (`PhoneMarks`); until it is back no row says it
//!   is on this phone.

use crate::entry::CloudEntry;
use crate::error::{CloudWhy, OpenWhy};
use crate::library::index::{LibraryIndex, Visit};
use crate::library::chunks::{ChunkError, ChunkSource};
use crate::library::originals::{CloudOriginals, OpenResult, VideoHandle, SCHEME};
use crate::library::reader::CloudReader;
use crate::library::rows::{LibraryHealth, LibraryRows, LibraryState, Marks, ObjectsCheck, PhonePlace};
use crate::library::segments::SegmentCache;
use crate::library::thumbs::{ThumbResult, ThumbStore};
use crate::ports::{Clock, Ledger, LinkSource, Log, PhoneSide};
use crate::ports::BackupSource;
use crate::repository::Repository;
use crate::restore::bucket::ChunkBucket;
use crate::restore::local_match::{on_low_thread, IdOf, LocalMatch, SessionPhone};
use crate::setup::caches::LibraryCaches;
use crate::cancel::Cancel;
use crate::share::creator::{CreateError, ShareFailed, ShareRegistrationFailed, ShareRequest};
use crate::share::registrar::ShareRegistrar;
use crate::share::session::MadeLink;
use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex, PoisonError, Weak};
use std::thread::JoinHandle;

const TAG: &str = "CloudLibrary";
/// A list checked this long ago in the same visit is not listed again when a screen comes back on.
pub const RECHECK_MS: i64 = 60_000;
/// A well-formed id that names no object: asking for it reads the phone's library and the ledger once.
pub const WARM_ID: &str = "0000000000000000000000000000000000000000000000000000000000000000";

/// What a visit needs of the device besides `Host` (Kotlin `LibraryHost`).
pub struct LibraryHost {
    pub link: Arc<dyn LinkSource>,
    pub phone: Arc<dyn PhoneSide>,
    pub ledger: Arc<dyn Ledger>,
    pub saved_cap: u64,
    /// Whether a folder (`DCIM/Camera/`) is private now (Kotlin `privateFolder`): asked at each look, so a folder marked
    /// private after its backup is blurred at the next draw. `Marks::None`: only the backup's own `p` flag counts.
    pub private_folder: Marks,
}

/// A read-only session for one visit, or why there is none (Kotlin `LibraryOpen`).
pub enum LibraryOpen {
    Ready(Arc<CloudReader>),
    Cannot(CloudWhy),
}

/// "Already on this phone" for the marks and Info (the library half of Kotlin `LocalMatch`, S5's `restore::local_match`).
pub trait PhoneMarks: Send + Sync {
    /// The cheap tiers only (the ledger, the id a backup would give a library file now).
    fn is_here_cheaply(&self, id: &str) -> bool;
    /// Info's "On this phone" for one file (the content tier too).
    fn place(&self, entry: &CloudEntry) -> PhonePlace;
}

/// A thumbnail, decrypted into memory only (Kotlin `ThumbSource`).
pub trait ThumbSource: Send + Sync {
    fn jpeg(&self, id: &str, allow_metered: bool) -> ThumbResult;
    /// `jpeg` for a tile that can scroll away: nothing is asked once `cancel` fired.
    fn jpeg_until(&self, id: &str, allow_metered: bool, cancel: &Cancel) -> ThumbResult {
        if cancel.is_cancelled() { ThumbResult::Unavailable { why: OpenWhy::Closed, refused: None } } else { self.jpeg(id, allow_metered) }
    }
    /// The address of the same file on this phone, checked now; asks nothing of the bucket.
    fn on_phone(&self, _id: &str) -> Option<String> {
        None
    }
    /// "Clear saved copies": the kept thumbnails go.
    fn clear(&self) {}
    /// The kept thumbnail of `id` goes (deleted from the backup, its hold over).
    fn forget(&self, _id: &str) {}
}

/// Originals, opened by decrypting only the chunks needed (Kotlin `OriginalOpener`).
pub trait OriginalOpener: Send + Sync {
    fn photo(&self, id: &str, allow_metered: bool, progress: &mut dyn FnMut(u64, u64)) -> OpenResult;
    /// `photo` that a dismissed viewer can stop between windows.
    fn photo_until(&self, id: &str, allow_metered: bool, cancel: &Cancel, progress: &mut dyn FnMut(u64, u64)) -> OpenResult {
        if cancel.is_cancelled() { OpenResult::Failed { why: OpenWhy::Closed, refused: None, need_bytes: 0 } } else { self.photo(id, allow_metered, progress) }
    }
    /// A video to play through its `ChunkSource` (ranged reads, one window ahead); nothing is fetched until the player
    /// opens it. `None`: these parts play no video.
    fn video(&self, _id: &str, _allow_metered: bool) -> Option<VideoHandle> {
        None
    }
    fn on_phone(&self, _id: &str) -> Option<String> {
        None
    }
    /// The saved copy of `id` goes (deleted from the backup, its hold over).
    fn forget(&self, _id: &str) {}
}

impl ThumbSource for ThumbStore {
    fn jpeg(&self, id: &str, allow_metered: bool) -> ThumbResult {
        ThumbStore::jpeg(self, id, allow_metered)
    }

    fn jpeg_until(&self, id: &str, allow_metered: bool, cancel: &Cancel) -> ThumbResult {
        ThumbStore::jpeg_until(self, id, allow_metered, cancel)
    }

    fn clear(&self) {
        ThumbStore::clear(self);
    }

    fn forget(&self, id: &str) {
        ThumbStore::forget_id(self, id);
    }
}

impl OriginalOpener for CloudOriginals {
    fn photo(&self, id: &str, allow_metered: bool, progress: &mut dyn FnMut(u64, u64)) -> OpenResult {
        CloudOriginals::photo(self, id, allow_metered, progress)
    }

    fn photo_until(&self, id: &str, allow_metered: bool, cancel: &Cancel, progress: &mut dyn FnMut(u64, u64)) -> OpenResult {
        CloudOriginals::photo_until(self, id, allow_metered, cancel, progress)
    }

    fn video(&self, id: &str, allow_metered: bool) -> Option<VideoHandle> {
        Some(CloudOriginals::video(self, id, allow_metered))
    }

    fn forget(&self, id: &str) {
        CloudOriginals::forget(self, id);
    }
}

pub use crate::library::originals::SizeOf;
pub use crate::library::thumbs::TakenOf;

/// What a visit is made of (Kotlin `LibraryParts`): the package's own over a `Repository`, or a test's.
pub trait LibraryParts: Send + Sync {
    /// A read-only session of the destination, or why there is none. Reads saved files: off the main thread.
    fn open(&self) -> LibraryOpen;
    fn index(&self, reader: &Arc<CloudReader>) -> LibraryIndex;
    fn thumbs(&self, reader: &Arc<CloudReader>, taken_of: TakenOf) -> Arc<dyn ThumbSource>;
    fn originals(&self, reader: &Arc<CloudReader>, size_of: SizeOf) -> Arc<dyn OriginalOpener>;
    /// The session's look at the phone; `None` when the phone cannot be asked.
    fn phone_marks(&self, reader: &Arc<CloudReader>) -> Option<Arc<dyn PhoneMarks>>;
    /// "Clear saved copies" while there is no session: the saved list and thumbnails go all the same.
    fn forget_saved(&self);
    /// "Clear saved copies", the copies of what was opened, with or without a session.
    fn clear_saved_copies(&self);
    /// A share link over the session `reader` (S5's `share::session::make`); parts that make none say the session is closed.
    #[allow(clippy::too_many_arguments)]
    fn make(&self, _reader: &Arc<CloudReader>, _request: &ShareRequest, _service: Option<Arc<dyn ShareRegistrar>>, _failed: Option<&ShareRegistrationFailed>, _progress: &(dyn Fn(u32, u32) + Sync), _cancel: &Arc<Cancel>) -> Result<MadeLink, CreateError> {
        Err(CreateError::Failed(ShareFailed { why: OpenWhy::Closed, refused: None, missing: Vec::new(), damaged: Vec::new() }))
    }
}

/// A value one thread sets and others wait for (Kotlin's `Deferred`).
struct Pending<T: Clone> {
    value: Mutex<Option<T>>,
    ready: Condvar,
}

impl<T: Clone> Pending<T> {
    fn new() -> Arc<Pending<T>> {
        Arc::new(Pending { value: Mutex::new(None), ready: Condvar::new() })
    }

    fn set(&self, v: T) {
        *self.value.lock().unwrap_or_else(PoisonError::into_inner) = Some(v);
        self.ready.notify_all();
    }

    fn now(&self) -> Option<T> {
        self.value.lock().unwrap_or_else(PoisonError::into_inner).clone()
    }

    fn wait(&self) -> T {
        let mut v = self.value.lock().unwrap_or_else(PoisonError::into_inner);
        loop {
            if let Some(x) = v.as_ref() {
                return x.clone();
            }
            v = self.ready.wait(v).unwrap_or_else(PoisonError::into_inner);
        }
    }
}

type Match = Option<Arc<dyn PhoneMarks>>;

/// Answers `pending` with `fallback` when the thread that fills it ends without an answer, a panic in a host call
/// included (Kotlin catches `Throwable` around the first look): a waiter is never left blocked.
struct Answer<T: Clone> {
    pending: Arc<Pending<T>>,
    fallback: Option<T>,
}

impl<T: Clone> Answer<T> {
    fn new(pending: &Arc<Pending<T>>, fallback: T) -> Answer<T> {
        Answer { pending: pending.clone(), fallback: Some(fallback) }
    }
}

impl<T: Clone> Drop for Answer<T> {
    fn drop(&mut self) {
        if let Some(v) = self.fallback.take()
            && self.pending.now().is_none()
        {
            self.pending.set(v);
        }
    }
}

struct Session {
    reader: Arc<CloudReader>,
    index: LibraryIndex,
    thumbs: Arc<dyn ThumbSource>,
    originals: Arc<dyn OriginalOpener>,
    /// The session's first look at the phone, asked when it opened; "on this phone" questions wait for it.
    looked: Arc<Pending<()>>,
    /// The index holds a list to read names from (a read of this session, or the saved list).
    primed: AtomicBool,
    priming: Mutex<()>,
    /// The newest read's "already on this phone".
    marks: Mutex<Match>,
}

#[derive(Default)]
struct Inner {
    session: Option<Arc<Session>>,
    screens: u32,
    ended: bool,
    cannot: Option<CloudWhy>,
    /// Bumped by every read and by Clear: what an older read finds later is not shown.
    generation: u64,
    fresh_at_ms: i64,
    state: Option<LibraryState>,
}

pub struct LibraryVisit {
    parts: Arc<dyn LibraryParts>,
    clock: Arc<dyn Clock>,
    log: Arc<dyn Log>,
    inner: Mutex<Inner>,
    metered_allowed: AtomicBool,
    reading: Mutex<Option<JoinHandle<()>>>,
    /// Held while a session opens (outside `inner`).
    opening: Mutex<()>,
    /// Sizes of entries the rows on screen do not name (a viewer that came back before the list did).
    sizes: Mutex<HashMap<String, u64>>,
    me: Weak<LibraryVisit>,
}

/// What `session` finds: the session in use, none and none may open, or none yet.
enum Have {
    Live(Arc<Session>),
    No,
    Open,
}

fn lock<T>(m: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

impl LibraryVisit {
    /// The package's visit over `repo` (Kotlin `Repository.library`).
    pub fn new(repo: Arc<Repository>, host: LibraryHost) -> Arc<LibraryVisit> {
        let clock = repo.host.clock.clone();
        let log = repo.host.log.clone();
        LibraryVisit::with_parts(Arc::new(RepoParts { repo, host, phones: Mutex::new(Vec::new()) }), clock, log)
    }

    pub fn with_parts(parts: Arc<dyn LibraryParts>, clock: Arc<dyn Clock>, log: Arc<dyn Log>) -> Arc<LibraryVisit> {
        Arc::new_cyclic(|me| LibraryVisit {
            parts,
            clock,
            log,
            inner: Mutex::default(),
            metered_allowed: AtomicBool::new(false),
            reading: Mutex::new(None),
            opening: Mutex::new(()),
            sizes: Mutex::default(),
            me: me.clone(),
        })
    }

    /// What the library screen shows now.
    pub fn state(&self) -> LibraryState {
        lock(&self.inner).state.clone().unwrap_or(LibraryState::Idle)
    }

    /// The rows the state shows (empty when it shows none).
    pub fn rows(&self) -> LibraryRows {
        self.state().rows().cloned().unwrap_or_else(LibraryRows::empty)
    }

    /// "Use mobile data this time" was tapped in this visit.
    pub fn metered_allowed(&self) -> bool {
        self.metered_allowed.load(Ordering::SeqCst)
    }

    // ------------------------------------------------------------------------------------------------ the visit and its screens

    /// A screen of the visit (the library, the viewer) came on.
    pub fn screen_started(&self) {
        lock(&self.inner).screens += 1;
    }

    /// A screen of the visit went off. With none on, the session closes: every request in flight ends and the key is wiped.
    pub fn screen_stopped(&self) {
        let closing = {
            let mut i = lock(&self.inner);
            i.screens = i.screens.saturating_sub(1);
            if i.screens == 0 { i.session.take() } else { None }
        };
        if let Some(s) = closing {
            s.reader.close();
        }
    }

    /// The library was left: the session closes and nothing of this visit runs on.
    pub fn end(&self) {
        let closing = {
            let mut i = lock(&self.inner);
            i.ended = true;
            i.session.take()
        };
        if let Some(s) = closing {
            s.reader.close();
        }
    }

    pub fn close(&self) {
        self.end();
    }

    /// The visit's session, opened when there is none. `None` when the bucket cannot be read now, the visit is over, or no
    /// screen of it is on: nothing opens a session behind a screen that went off.
    fn session(&self) -> Option<Arc<Session>> {
        if let Have::Live(s) = self.have() {
            return Some(s);
        }
        // One opener at a time, and the state's lock is not held while the session reads saved files: `state()` and the
        // screens' calls never wait for an open.
        let _opening = lock(&self.opening);
        match self.have() {
            Have::Live(s) => return Some(s),
            Have::No => return None,
            Have::Open => {}
        }
        let opened = self.parts.open();
        let mut i = lock(&self.inner);
        if i.ended || i.screens == 0 {
            // The visit ended or its last screen went while it opened.
            if let LibraryOpen::Ready(r) = opened {
                r.close();
            }
            return None;
        }
        match opened {
            LibraryOpen::Cannot(why) => {
                i.cannot = Some(why);
                self.log.i(TAG.to_owned(), format!("session: cannot, why={why:?}"));
                None
            }
            LibraryOpen::Ready(reader) => {
                i.cannot = None;
                let (taken, sized) = (self.me.clone(), self.me.clone());
                let taken_of: TakenOf = Arc::new(move |id| taken.upgrade().and_then(|v| v.taken_of(id)));
                let size_of: SizeOf = Arc::new(move |id| sized.upgrade().and_then(|v| v.size_of(id)));
                let thumbs = self.parts.thumbs(&reader, taken_of);
                let looked = Pending::new();
                // The first "on this phone" question of a session reads the whole library and the ledger: asked here, on a thread
                // of its own, so no tile waits for it; the others wait for it.
                let (t, l) = (thumbs.clone(), looked.clone());
                std::thread::spawn(move || {
                    let _answer = Answer::new(&l, ());
                    let _ = t.on_phone(WARM_ID);
                    l.set(());
                });
                let s = Arc::new(Session {
                    index: self.parts.index(&reader),
                    originals: self.parts.originals(&reader, size_of),
                    reader,
                    thumbs,
                    looked,
                    primed: AtomicBool::new(false),
                    priming: Mutex::new(()),
                    marks: Mutex::new(None),
                });
                i.session = Some(s.clone());
                Some(s)
            }
        }
    }

    /// The session in use; else whether one may open now.
    fn have(&self) -> Have {
        let i = lock(&self.inner);
        if i.ended {
            return Have::No;
        }
        if let Some(s) = i.session.as_ref().filter(|s| !s.reader.closed()) {
            return Have::Live(s.clone());
        }
        if i.screens == 0 { Have::No } else { Have::Open }
    }

    /// A share link of `request` over the visit's session (Kotlin `make`): `failed` is a tier 2 registration that failed, for
    /// its tier 1 fallback; `service` the share service for tier 2. No session: why there is none.
    pub fn make(&self, request: &ShareRequest, service: Option<Arc<dyn ShareRegistrar>>, failed: Option<&ShareRegistrationFailed>, progress: &(dyn Fn(u32, u32) + Sync), cancel: &Arc<Cancel>) -> Result<MadeLink, CreateError> {
        let Some(s) = self.session() else {
            let (why, refused) = self.why_not();
            return Err(CreateError::Failed(ShareFailed { why, refused, missing: Vec::new(), damaged: Vec::new() }));
        };
        self.parts.make(&s.reader, request, service, failed, progress, cancel)
    }

    /// Why nothing can be had now: the visit is over or no screen is on (closed), or the bucket refuses (the reason beside it).
    fn why_not(&self) -> (OpenWhy, Option<CloudWhy>) {
        let i = lock(&self.inner);
        if i.ended || i.screens == 0 { (OpenWhy::Closed, None) } else { (OpenWhy::Refused, Some(i.cannot.unwrap_or(CloudWhy::NoSecrets))) }
    }

    // ------------------------------------------------------------------------------------------------------------ the list

    /// Reads (or reads again: Try again, "Use mobile data this time") the list on the visit's own thread. `allow_metered` is
    /// the per-visit tap. One read at a time: a read waits for the one before to end, whose answers are no longer shown.
    pub fn refresh(&self, allow_metered: bool) {
        if allow_metered {
            self.metered_allowed.store(true, Ordering::SeqCst);
        }
        // Asked before the state's lock is taken: `settle` and a new read hold this one alone.
        let reading_now = lock(&self.reading).as_ref().is_some_and(|h| !h.is_finished());
        let round = {
            let mut i = lock(&self.inner);
            // A list checked against the bucket a moment ago in this visit is not listed again because a screen came back on
            // (the viewer closed, a turn). One whose look at the bucket's objects could not be finished is: its Try again
            // must ask again. "Checking" counts only while the comparison is running: one the screen's stop cut short left
            // that state behind, and nothing ends it but a new read.
            let settled = match &i.state {
                Some(LibraryState::Ready { fresh: true, health, .. }) => health.complete() || (health.objects == ObjectsCheck::Checking && reading_now),
                _ => false,
            };
            if !allow_metered && settled && self.clock.now_ms() - i.fresh_at_ms < RECHECK_MS {
                return;
            }
            i.generation += 1;
            i.generation
        };
        // The read before this one ends at its next look (Kotlin `cancelAndJoin`): its updates would be dropped anyway.
        self.stop_reading();
        let Some(me) = self.me.upgrade() else { return };
        let mut reading = lock(&self.reading);
        let before = reading.take();
        *reading = Some(std::thread::spawn(move || {
            if let Some(b) = before {
                let _ = b.join();
            }
            me.visit(round);
        }));
    }

    /// Ends the session's read in flight at its next look; what it saved stays.
    fn stop_reading(&self) {
        let session = lock(&self.inner).session.clone();
        if let Some(s) = session {
            s.index.stop_read();
        }
    }

    /// Waits for the read in flight (tests; a host never needs it).
    pub fn settle(&self) {
        let handle = lock(&self.reading).take();
        if let Some(h) = handle {
            let _ = h.join();
        }
    }

    fn visit(&self, round: u64) {
        let Some(s) = self.session() else {
            let why = {
                let i = lock(&self.inner);
                i.cannot.filter(|_| !i.ended && i.screens > 0)
            };
            if let Some(why) = why {
                self.emit(round, LibraryState::Refused { why, rows: None, saved_at_ms: 0 });
            }
            return;
        };
        let allow = self.metered_allowed();
        // The marks are read beside the list.
        let matched: Arc<Pending<Match>> = Pending::new();
        {
            let (parts, reader, m, sess) = (self.parts.clone(), s.reader.clone(), matched.clone(), s.clone());
            std::thread::spawn(move || {
                let _answer = Answer::new(&m, None);
                let found = parts.phone_marks(&reader);
                *lock(&sess.marks) = found.clone();
                m.set(found);
            });
        }
        // Offline or on mobile data the index answers at once with the saved list: no "Checking" for that moment.
        let asks = s.reader.gate(allow).is_none();
        let before = self.state();
        let mut shown = before.rows().cloned();
        let mut saved_at = saved_at_of(&before);
        // The first read of a visit shows the list saved on this phone at once while the bucket is asked what is new.
        if shown.is_none()
            && asks
            && let Some(saved) = s.index.saved()
        {
            s.primed.store(true, Ordering::SeqCst);
            shown = Some(marked_or_pending(&saved.rows, &matched));
            saved_at = saved.saved_at_ms;
        }
        let first = shown.is_none();
        let going = Mutex::new((0u32, 0u32, shown));
        let reading = |g: &(u32, u32, Option<LibraryRows>)| LibraryState::Reading { done: g.0, total: g.1, rows: g.2.clone(), saved_at_ms: saved_at };
        if asks {
            self.emit(round, reading(&lock(&going)));
        }
        let progress = |done: u32, total: u32| {
            let mut g = lock(&going);
            (g.0, g.1) = (done, total);
            self.emit(round, reading(&g));
        };
        // A first read shows the tiles of the parts that came; a list that was saved changes only at the end.
        let partial = |rows: LibraryRows| {
            s.primed.store(true, Ordering::SeqCst);
            let mut g = lock(&going);
            g.2 = Some(marked_or_pending(&rows, &matched));
            self.emit(round, reading(&g));
        };
        // The look at the bucket's own objects is a part of this read: a stop of the read ends it too.
        let mark = s.index.stop_mark();
        let v = s.index.visit(allow, &progress, if first { Some(&partial) } else { None });
        let saved = match &v {
            Visit::Offline(s) | Visit::Unreachable(s) | Visit::NeedsMetered { saved: s, .. } => s.clone(),
            _ => None,
        };
        if saved.is_some() || matches!(v, Visit::Done { .. }) {
            s.primed.store(true, Ordering::SeqCst);
        }
        let saved_rows = saved.as_ref().map(|x| marked(&x.rows, &matched.wait()));
        let saved_ms = saved.as_ref().map_or(0, |x| x.saved_at_ms);
        let was_done = matches!(v, Visit::Done { .. });
        let end = match v {
            Visit::Done { rows, health, saved_at_ms, .. } => {
                lock(&self.inner).fresh_at_ms = self.clock.now_ms();
                // The list is shown at once; the look at the bucket's own objects goes on behind it ("Checking your library").
                let health = LibraryHealth { objects: ObjectsCheck::Checking, ..health };
                Some(LibraryState::Ready { rows: marked(&rows, &matched.wait()), health, saved_at_ms, fresh: true })
            }
            Visit::Offline(_) => Some(LibraryState::Offline { rows: saved_rows, saved_at_ms: saved_ms }),
            Visit::NeedsMetered { estimate_bytes, .. } => Some(LibraryState::NeedsMeteredOk { estimate_bytes, rows: saved_rows, saved_at_ms: saved_ms }),
            // The bucket did not answer: Try again, with what is saved meanwhile.
            Visit::Unreachable(_) => Some(LibraryState::Refused { why: CloudWhy::NoConnection, rows: saved_rows, saved_at_ms: saved_ms }),
            // Not this phone's backup, a newer format, the key, the consent: nothing of it is shown.
            Visit::Refused(why) => Some(LibraryState::Refused { why, rows: None, saved_at_ms: 0 }),
            // The screen went off or the visit ended: what is shown stays.
            Visit::Closed => None,
        };
        let count = end.as_ref().and_then(|e| e.rows().map(LibraryRows::size)).unwrap_or(0);
        if let Some(e) = end {
            self.emit(round, e);
        }
        if was_done {
            // An item deleted from the backup keeps its saved thumbnail and copy while it is held; once its purge time has
            // come they go from this phone too (spec/CLOUD_DELETE.md section 9), at every read of the list. As in Kotlin
            // this runs after any read that ended, whole or not: what goes is a saved copy, never the bucket's, and an
            // item a part not read now puts back is fetched again when it is opened.
            let now = self.clock.now_ms();
            let due: Vec<String> = s.index.deleted().map(|d| d.values().filter(|t| t.purge_after_ms <= now).map(|t| t.id.clone()).collect()).unwrap_or_default();
            for id in &due {
                s.thumbs.forget(id);
                s.originals.forget(id);
            }
            if !due.is_empty() {
                self.log.i(TAG.to_owned(), format!("visit: saved copies dropped for due ids={}", due.len()));
            }
            // Files the list does not name yet are added from their own records; a look that could not be finished says
            // so, and the list is not called complete.
            if let Some(checked) = s.index.check_objects_since(mark, allow, &|_, _| {}) {
                self.emit(round, LibraryState::Ready { rows: marked(&checked.rows, &matched.wait()), health: checked.health, saved_at_ms: checked.saved_at_ms, fresh: true });
            }
        }
        self.log.i(TAG.to_owned(), format!("visit: rows {count}"));
    }

    fn emit(&self, round: u64, state: LibraryState) {
        let mut i = lock(&self.inner);
        if i.generation == round {
            i.state = Some(state);
        }
    }

    // ------------------------------------------------------------------------------------------------ names, on demand

    /// The entry of `id` with its name and folder (Info, restore); `None` when the list does not name it.
    pub fn details(&self, id: &str) -> Option<CloudEntry> {
        let s = self.session()?;
        self.prime(&s);
        s.index.entry(id)
    }

    /// The older copies of the file `id` is the newest of, newest first.
    pub fn older_copies(&self, id: &str) -> Vec<CloudEntry> {
        let Some(s) = self.session() else { return Vec::new() };
        self.prime(&s);
        s.index.older_copies(id)
    }

    /// Info's "On this phone": where the file of `id` is, as far as it was checked.
    pub fn phone_place(&self, id: &str) -> PhonePlace {
        let Some(s) = self.session() else { return PhonePlace::NotChecked };
        self.prime(&s);
        let Some(entry) = s.index.entry(id) else { return PhonePlace::NotChecked };
        // The look at the phone as it is now, else the visit's own when the phone cannot be asked now.
        let now = self.parts.phone_marks(&s.reader);
        if now.is_some() {
            lock(&s.marks).clone_from(&now);
        }
        match now.or_else(|| lock(&s.marks).clone()) {
            Some(m) => m.place(&entry),
            None => PhonePlace::NotChecked,
        }
    }

    /// What the list says was deleted from the backup, each id with the line that decides it (Kotlin `deleted`): for the
    /// screen that lists them. `None` when no list was read whole in this visit (a part that was not read may hold a later
    /// line), so a screen never offers a put back from a guess. Reads nothing from the bucket.
    pub fn deleted(&self) -> Option<Arc<HashMap<String, gcb_core::index::Tombstone>>> {
        let s = self.session()?;
        self.prime(&s);
        if s.index.read_whole() == Some(true) { s.index.deleted() } else { None }
    }

    /// A session that read no list yet reads the saved one first, so names can be had.
    fn prime(&self, s: &Session) {
        if s.primed.load(Ordering::SeqCst) {
            return;
        }
        let _once = lock(&s.priming);
        if s.primed.load(Ordering::SeqCst) {
            return;
        }
        s.index.saved();
        s.primed.store(true, Ordering::SeqCst);
    }

    /// "Clear saved copies": the saved list and the saved thumbnails of this phone go, and the copies of what was opened; the
    /// bucket is not touched. Waits for the read in flight, whose answers are not shown.
    pub fn clear_saved(&self) {
        lock(&self.inner).generation += 1;
        // The read in flight is stopped, not waited out: Clear never holds its caller for a whole first read.
        self.stop_reading();
        self.settle();
        match self.session() {
            Some(s) => {
                s.index.clear();
                s.thumbs.clear();
                s.primed.store(false, Ordering::SeqCst);
            }
            None => self.parts.forget_saved(),
        }
        self.parts.clear_saved_copies();
        lock(&self.sizes).clear();
        let mut i = lock(&self.inner);
        i.fresh_at_ms = 0;
        i.state = Some(LibraryState::Idle);
    }

    fn taken_of(&self, id: &str) -> Option<i64> {
        let rows = self.state().rows().cloned()?;
        let row = rows.index_of(id);
        (row >= 0).then(|| rows.taken_ms(row as u32)).filter(|t| *t > 0)
    }

    fn size_of(&self, id: &str) -> Option<u64> {
        if let Some(rows) = self.state().rows().cloned() {
            let row = rows.index_of(id);
            if row >= 0 {
                return Some(rows.size_bytes(row as u32));
            }
        }
        lock(&self.sizes).get(id).copied()
    }

    fn know_size(&self, s: &Session, id: &str) {
        let on_screen = self.state().rows().is_some_and(|r| r.index_of(id) >= 0);
        if on_screen || lock(&self.sizes).contains_key(id) {
            return;
        }
        self.prime(s);
        if let Some(e) = s.index.entry(id) {
            lock(&self.sizes).insert(id.to_owned(), e.size);
        }
    }

    // ------------------------------------------------------------------------------------------------ thumbnails and originals

    /// A thumbnail; the tap of this visit holds for every thumbnail of it.
    pub fn thumbnail(&self, id: &str, allow_metered: bool) -> ThumbResult {
        self.thumbnail_until(id, allow_metered, &Cancel::new())
    }

    /// `thumbnail` for a tile that can scroll away: once `cancel` fired, a call still waiting for a lane asks for nothing.
    pub fn thumbnail_until(&self, id: &str, allow_metered: bool, cancel: &Cancel) -> ThumbResult {
        match self.session() {
            Some(s) => s.thumbs.jpeg_until(id, allow_metered || self.metered_allowed(), cancel),
            None => {
                let (why, refused) = self.why_not();
                ThumbResult::Unavailable { why, refused }
            }
        }
    }

    /// The phone's own file for a tile, after the session's first look; asks nothing of the bucket.
    pub fn thumbnail_on_phone(&self, id: &str) -> Option<String> {
        let s = self.session()?;
        s.looked.wait();
        s.thumbs.on_phone(id)
    }

    /// The whole photo `id`; originals ask for their own tap on mobile data (the visit's is not passed on).
    pub fn photo(&self, id: &str, allow_metered: bool, progress: &mut dyn FnMut(u64, u64)) -> OpenResult {
        self.photo_until(id, allow_metered, &Cancel::new(), progress)
    }

    /// `photo` that a dismissed viewer stops: once `cancel` fired no further window is asked for, and nothing is left.
    pub fn photo_until(&self, id: &str, allow_metered: bool, cancel: &Cancel, progress: &mut dyn FnMut(u64, u64)) -> OpenResult {
        let Some(s) = self.session() else {
            let (why, refused) = self.why_not();
            return OpenResult::Failed { why, refused, need_bytes: 0 };
        };
        self.know_size(&s, id);
        s.originals.photo_until(id, allow_metered, cancel, progress)
    }

    pub fn original_on_phone(&self, id: &str) -> Option<String> {
        let s = self.session()?;
        s.looked.wait();
        s.originals.on_phone(id)
    }

    /// A video of `id` for the player (Kotlin `LazyVideo`). Nothing is asked here: its session is had at the player's first
    /// read, on the player's thread. On mobile data only `allow_metered` (this file's own tap) lets it fetch.
    pub fn video(&self, id: &str, allow_metered: bool) -> Arc<LibraryVideo> {
        let n = VIDEOS.fetch_add(1, Ordering::SeqCst);
        Arc::new(LibraryVideo {
            uri: format!("{SCHEME}://{n:016x}"),
            visit: self.me.clone(),
            id: id.to_owned(),
            allow_metered,
            ended: AtomicBool::new(false),
            real: Mutex::new(None),
        })
    }
}

/// Numbers the visit's video addresses: a `cloudvid://` address says nothing of the object.
static VIDEOS: AtomicU64 = AtomicU64::new(1);

/// A video of the visit (Kotlin `LazyVideo`): the player reads it through `ChunkSource` under its own `uri`. A session
/// that closed while the video stayed open (the app went to the background and came back) is replaced at the next read:
/// the video goes on through the new one. `close` ends it for good.
pub struct LibraryVideo {
    pub uri: String,
    visit: Weak<LibraryVisit>,
    id: String,
    allow_metered: bool,
    ended: AtomicBool,
    real: Mutex<Option<(Arc<dyn ChunkSource>, Arc<CloudReader>)>>,
}

impl LibraryVideo {
    /// The video of the session in use, made when there is none or its session closed.
    fn current(&self) -> Result<(Arc<dyn ChunkSource>, Arc<CloudReader>), ChunkError> {
        let mut real = lock(&self.real);
        if self.ended.load(Ordering::SeqCst) {
            return Err(ChunkError::Closed);
        }
        if let Some((src, reader)) = real.as_ref().filter(|(_, r)| !r.closed()) {
            return Ok((src.clone(), reader.clone()));
        }
        if let Some((old, _)) = real.take() {
            old.close();
        }
        let visit = self.visit.upgrade().ok_or(ChunkError::Closed)?;
        let Some(s) = visit.session() else {
            let (why, refused) = visit.why_not();
            return Err(ChunkError::of(why, refused));
        };
        visit.know_size(&s, &self.id);
        let handle = s.originals.video(&self.id, self.allow_metered).ok_or(ChunkError::Closed)?;
        let src: Arc<dyn ChunkSource> = handle.source;
        *real = Some((src.clone(), s.reader.clone()));
        Ok((src, s.reader.clone()))
    }

    fn reading<T>(&self, read: impl Fn(&dyn ChunkSource) -> Result<T, ChunkError>) -> Result<T, ChunkError> {
        let (src, reader) = self.current()?;
        match read(&*src) {
            // Closed under it by the visit's session, not by the viewer: once more through a new session.
            Err(ChunkError::Closed) if !self.ended.load(Ordering::SeqCst) && reader.closed() => read(&*self.current()?.0),
            other => other,
        }
    }
}

impl ChunkSource for LibraryVideo {
    fn open(&self) -> Result<u64, ChunkError> {
        self.reading(|s| s.open())
    }

    fn read(&self, position: u64, len: u32) -> Result<Option<Vec<u8>>, ChunkError> {
        self.reading(|s| s.read(position, len))
    }

    fn close(&self) {
        self.ended.store(true, Ordering::SeqCst);
        let real = lock(&self.real).take();
        if let Some((src, _)) = real {
            src.close();
        }
    }
}

fn saved_at_of(state: &LibraryState) -> i64 {
    match state {
        LibraryState::Idle => 0,
        LibraryState::Reading { saved_at_ms, .. }
        | LibraryState::Ready { saved_at_ms, .. }
        | LibraryState::Offline { saved_at_ms, .. }
        | LibraryState::NeedsMeteredOk { saved_at_ms, .. }
        | LibraryState::Refused { saved_at_ms, .. } => *saved_at_ms,
    }
}

/// `rows` marked when the look at the phone came back; until then the marks are pending (`marks_known` is false).
fn marked_or_pending(rows: &LibraryRows, matched: &Pending<Match>) -> LibraryRows {
    match matched.now() {
        Some(m) => marked(rows, &m),
        None => rows.marks_pending(),
    }
}

/// `rows` with exactly the files the cheap tiers find on this phone marked; pending when the phone could not be asked
/// (Kotlin `MarksPending`: nothing is marked either way).
fn marked(rows: &LibraryRows, m: &Match) -> LibraryRows {
    let Some(m) = m else { return rows.marks_pending() };
    let here: Vec<String> = (0..rows.size()).map(|i| rows.id(i)).filter(|id| m.is_here_cheaply(id)).collect();
    rows.with_on_phone(&here)
}

// ------------------------------------------------------------------------------------------------------------ the package's parts

/// The visit's parts over a `Repository` (Kotlin `Repository.libraryParts` with `LibraryCaches`).
struct RepoParts {
    repo: Arc<Repository>,
    host: LibraryHost,
    /// One look at the phone a session (Kotlin's `phones`), made at its first question; it holds the session only weakly.
    phones: Mutex<Vec<(Weak<CloudReader>, Arc<SessionPhone>)>>,
}

impl RepoParts {
    /// The session's look at the phone (S5's `SessionPhone`): the marks, Info, and the phone's own copy of a tile or an original.
    fn phone(&self, reader: &Arc<CloudReader>) -> Arc<SessionPhone> {
        let mut phones = lock(&self.phones);
        phones.retain(|(r, _)| r.strong_count() > 0);
        if let Some((_, p)) = phones.iter().find(|(r, _)| r.upgrade().is_some_and(|r| Arc::ptr_eq(&r, reader))) {
            return p.clone();
        }
        let (ledger, target) = (self.host.ledger.clone(), reader.target_id.clone());
        let records = Arc::new(move || ledger.records(target.clone()).into_iter().map(|r| (r.key.clone(), r)).collect::<HashMap<_, _>>());
        let weak = Arc::downgrade(reader);
        // The id a backup gives a library file under this session's key; none once the session is over.
        let id_of: IdOf = Arc::new(move |s: &BackupSource| weak.upgrade().map(|r| ChunkBucket::new(r).id_of(s)).unwrap_or_default());
        let clock = self.repo.host.clock.clone();
        let made = SessionPhone::new(self.host.phone.clone(), records, id_of, Arc::new(move || clock.elapsed_ms()), on_low_thread(), self.repo.host.log.clone());
        phones.push((Arc::downgrade(reader), made.clone()));
        made
    }
}

/// The marks and Info over S5's `LocalMatch` of the session's look.
struct MatchMarks(Arc<Mutex<LocalMatch>>);

impl PhoneMarks for MatchMarks {
    fn is_here_cheaply(&self, id: &str) -> bool {
        lock(&self.0).is_here_cheaply(id)
    }

    /// Info is asked for one file: the content tier too.
    fn place(&self, entry: &CloudEntry) -> PhonePlace {
        lock(&self.0).place(entry, true)
    }
}

/// The session's thumbnails, with the phone's own file of each (Kotlin `ThumbStore(phone = ...)`).
struct PhoneThumbs {
    store: ThumbStore,
    phone: Arc<SessionPhone>,
}

impl ThumbSource for PhoneThumbs {
    fn jpeg(&self, id: &str, allow_metered: bool) -> ThumbResult {
        self.store.jpeg(id, allow_metered)
    }

    fn jpeg_until(&self, id: &str, allow_metered: bool, cancel: &Cancel) -> ThumbResult {
        self.store.jpeg_until(id, allow_metered, cancel)
    }

    fn on_phone(&self, id: &str) -> Option<String> {
        self.phone.uri_of(id)
    }

    fn clear(&self) {
        self.store.clear();
    }

    fn forget(&self, id: &str) {
        self.store.forget_id(id);
    }
}

/// The session's originals, with the phone's own file of each (Kotlin `CloudOriginals(phone = ...)`).
struct PhoneOriginals {
    originals: CloudOriginals,
    phone: Arc<SessionPhone>,
}

impl OriginalOpener for PhoneOriginals {
    fn photo(&self, id: &str, allow_metered: bool, progress: &mut dyn FnMut(u64, u64)) -> OpenResult {
        self.originals.photo(id, allow_metered, progress)
    }

    fn photo_until(&self, id: &str, allow_metered: bool, cancel: &Cancel, progress: &mut dyn FnMut(u64, u64)) -> OpenResult {
        self.originals.photo_until(id, allow_metered, cancel, progress)
    }

    fn video(&self, id: &str, allow_metered: bool) -> Option<VideoHandle> {
        Some(self.originals.video(id, allow_metered))
    }

    fn on_phone(&self, id: &str) -> Option<String> {
        self.phone.uri_of(id)
    }

    fn forget(&self, id: &str) {
        self.originals.forget(id);
    }
}

impl LibraryParts for RepoParts {
    fn open(&self) -> LibraryOpen {
        match self.repo.reader(self.host.link.clone(), crate::cancel::Cancel::new()) {
            Ok(r) => LibraryOpen::Ready(r),
            Err(why) => LibraryOpen::Cannot(why),
        }
    }

    fn index(&self, reader: &Arc<CloudReader>) -> LibraryIndex {
        let h = &self.repo.host;
        let cache = Arc::new(SegmentCache::new(h.keep.clone(), &reader.stamp, h.log.clone()));
        LibraryIndex::new(reader.clone(), cache, self.host.private_folder.clone(), h.clock.clone(), h.log.clone())
    }

    fn thumbs(&self, reader: &Arc<CloudReader>, taken_of: TakenOf) -> Arc<dyn ThumbSource> {
        let h = &self.repo.host;
        let store = ThumbStore::new(reader.clone(), h.cache.clone(), h.clock.clone(), h.log.clone()).with_taken(taken_of);
        Arc::new(PhoneThumbs { store, phone: self.phone(reader) })
    }

    fn originals(&self, reader: &Arc<CloudReader>, size_of: SizeOf) -> Arc<dyn OriginalOpener> {
        let h = &self.repo.host;
        let originals = CloudOriginals::new(reader.clone(), h.cache.clone(), size_of, h.rng.clone());
        Arc::new(PhoneOriginals { originals, phone: self.phone(reader) })
    }

    /// The session's `LocalMatch` (read again once it is `FRESH_MS` old); `None` when the phone cannot be asked now.
    fn phone_marks(&self, reader: &Arc<CloudReader>) -> Option<Arc<dyn PhoneMarks>> {
        self.phone(reader).matcher().map(|m| Arc::new(MatchMarks(m)) as Arc<dyn PhoneMarks>)
    }

    /// The saved list and the saved thumbnails (Kotlin `forgetSaved`).
    fn forget_saved(&self) {
        LibraryCaches::new(self.repo.host.clone()).forget_saved();
    }

    fn clear_saved_copies(&self) {
        self.repo.clear_saved_copies();
    }

    fn make(&self, reader: &Arc<CloudReader>, request: &ShareRequest, service: Option<Arc<dyn ShareRegistrar>>, failed: Option<&ShareRegistrationFailed>, progress: &(dyn Fn(u32, u32) + Sync), cancel: &Arc<Cancel>) -> Result<MadeLink, CreateError> {
        crate::share::session::make(&self.repo, reader, request, service, failed, progress, cancel)
    }
}
