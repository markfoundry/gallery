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
use crate::library::originals::{CloudOriginals, OpenResult};
use crate::library::reader::CloudReader;
use crate::library::rows::{LibraryRows, LibraryState, Marks, PhonePlace};
use crate::library::segments::SegmentCache;
use crate::library::thumbs::{ThumbResult, ThumbStore};
use crate::ports::{Clock, Ledger, LinkSource, Log, PhoneSide};
use crate::repository::Repository;
use crate::cancel::Cancel;
use crate::share::creator::{CreateError, ShareFailed, ShareRegistrationFailed, ShareRequest};
use crate::share::registrar::ShareRegistrar;
use crate::share::session::MadeLink;
use std::collections::HashMap;
use std::sync::atomic::{AtomicBool, Ordering};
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
    /// The address of the same file on this phone, checked now; asks nothing of the bucket.
    fn on_phone(&self, _id: &str) -> Option<String> {
        None
    }
    /// "Clear saved copies": the kept thumbnails go.
    fn clear(&self) {}
}

/// Originals, opened by decrypting only the chunks needed (Kotlin `OriginalOpener`, the photo half).
pub trait OriginalOpener: Send + Sync {
    fn photo(&self, id: &str, allow_metered: bool, progress: &mut dyn FnMut(u64, u64)) -> OpenResult;
    fn on_phone(&self, _id: &str) -> Option<String> {
        None
    }
}

impl ThumbSource for ThumbStore {
    fn jpeg(&self, id: &str, allow_metered: bool) -> ThumbResult {
        ThumbStore::jpeg(self, id, allow_metered)
    }

    fn clear(&self) {
        ThumbStore::clear(self);
    }
}

impl OriginalOpener for CloudOriginals {
    fn photo(&self, id: &str, allow_metered: bool, progress: &mut dyn FnMut(u64, u64)) -> OpenResult {
        CloudOriginals::photo(self, id, allow_metered, progress)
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
    /// Sizes of entries the rows on screen do not name (a viewer that came back before the list did).
    sizes: Mutex<HashMap<String, u64>>,
    me: Weak<LibraryVisit>,
}

fn lock<T>(m: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

impl LibraryVisit {
    /// The package's visit over `repo` (Kotlin `Repository.library`).
    pub fn new(repo: Arc<Repository>, host: LibraryHost) -> Arc<LibraryVisit> {
        let clock = repo.host.clock.clone();
        let log = repo.host.log.clone();
        LibraryVisit::with_parts(Arc::new(RepoParts { repo, host }), clock, log)
    }

    pub fn with_parts(parts: Arc<dyn LibraryParts>, clock: Arc<dyn Clock>, log: Arc<dyn Log>) -> Arc<LibraryVisit> {
        Arc::new_cyclic(|me| LibraryVisit {
            parts,
            clock,
            log,
            inner: Mutex::default(),
            metered_allowed: AtomicBool::new(false),
            reading: Mutex::new(None),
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
        let mut i = lock(&self.inner);
        if i.ended {
            return None;
        }
        if let Some(s) = i.session.as_ref().filter(|s| !s.reader.closed()) {
            return Some(s.clone());
        }
        if i.screens == 0 {
            return None;
        }
        match self.parts.open() {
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
        let round = {
            let mut i = lock(&self.inner);
            // A list checked against the bucket a moment ago in this visit is not listed again because a screen came back on.
            if !allow_metered && matches!(i.state, Some(LibraryState::Ready { fresh: true, .. })) && self.clock.now_ms() - i.fresh_at_ms < RECHECK_MS {
                return;
            }
            i.generation += 1;
            i.generation
        };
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
        let end = match v {
            Visit::Done { rows, health, saved_at_ms, .. } => {
                lock(&self.inner).fresh_at_ms = self.clock.now_ms();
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
        match self.session() {
            Some(s) => s.thumbs.jpeg(id, allow_metered || self.metered_allowed()),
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
        let Some(s) = self.session() else {
            let (why, refused) = self.why_not();
            return OpenResult::Failed { why, refused, need_bytes: 0 };
        };
        self.know_size(&s, id);
        s.originals.photo(id, allow_metered, progress)
    }

    pub fn original_on_phone(&self, id: &str) -> Option<String> {
        let s = self.session()?;
        s.looked.wait();
        s.originals.on_phone(id)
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

/// `rows` marked when the look at the phone came back; until then no row says it is on this phone.
fn marked_or_pending(rows: &LibraryRows, matched: &Pending<Match>) -> LibraryRows {
    match matched.now() {
        Some(m) => marked(rows, &m),
        None => rows.with_on_phone(&[]),
    }
}

/// `rows` with exactly the files the cheap tiers find on this phone marked; none when the look did not happen.
fn marked(rows: &LibraryRows, m: &Match) -> LibraryRows {
    let Some(m) = m else { return rows.with_on_phone(&[]) };
    let here: Vec<String> = (0..rows.size()).map(|i| rows.id(i)).filter(|id| m.is_here_cheaply(id)).collect();
    rows.with_on_phone(&here)
}

// ------------------------------------------------------------------------------------------------------------ the package's parts

/// The visit's parts over a `Repository` (Kotlin `Repository.libraryParts` with `LibraryCaches`).
struct RepoParts {
    repo: Arc<Repository>,
    host: LibraryHost,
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
        LibraryIndex::new(reader.clone(), cache, Marks::None, h.clock.clone(), h.log.clone())
    }

    fn thumbs(&self, reader: &Arc<CloudReader>, taken_of: TakenOf) -> Arc<dyn ThumbSource> {
        let h = &self.repo.host;
        Arc::new(ThumbStore::new(reader.clone(), h.cache.clone(), h.clock.clone(), h.log.clone()).with_taken(taken_of))
    }

    fn originals(&self, reader: &Arc<CloudReader>, size_of: SizeOf) -> Arc<dyn OriginalOpener> {
        let h = &self.repo.host;
        Arc::new(CloudOriginals::new(reader.clone(), h.cache.clone(), size_of, h.rng.clone()))
    }

    /// S5's `LocalMatch` over `host.phone` and `host.ledger` once it lands; until then the phone is not asked.
    fn phone_marks(&self, _reader: &Arc<CloudReader>) -> Option<Arc<dyn PhoneMarks>> {
        None
    }

    fn forget_saved(&self) {
        SegmentCache::forget(&*self.repo.host.keep);
    }

    fn clear_saved_copies(&self) {
        self.repo.clear_saved_copies();
    }

    fn make(&self, reader: &Arc<CloudReader>, request: &ShareRequest, service: Option<Arc<dyn ShareRegistrar>>, failed: Option<&ShareRegistrationFailed>, progress: &(dyn Fn(u32, u32) + Sync), cancel: &Arc<Cancel>) -> Result<MadeLink, CreateError> {
        crate::share::session::make(&self.repo, reader, request, service, failed, progress, cancel)
    }
}
