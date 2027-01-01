//! Kotlin `CloudOriginals` and `OriginalOpener`: originals of the bucket, opened by decrypting only what is needed (design
//! section 3.3, docs/CLOUD_BACKUP.md section 13.9). A photo whole or not at all (in memory up to `in_memory_max`, else
//! appended chunk by chunk to `cloud-open/<random>/original` in `Host.cache`), a video through a `ChunkSource` whose decrypted
//! chunks live **in memory only** (the last `MEMORY_CHUNKS`). The network rule and the repository check are asked before every
//! request, and only then. Not ported yet: the read through S2's `SealedStore` (saved copies) and its kept heads.

use crate::cancel::Cancel;
use crate::error::{CloudWhy, OpenWhy};
use crate::library::chunks::{head, window, ChunkError, ChunkSource, ChunkedObject, RangeFetch, CHUNK, PHOTO_WINDOW, VIDEO_WINDOW};
use crate::library::reader::{CloudReader, ObjectReads};
use crate::ports::{Rng, Store};
use crate::setup::caches::ChunkCache;
use std::collections::VecDeque;
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Arc, Condvar, Mutex, PoisonError};
use std::time::Duration;
use zeroize::Zeroizing;

/// Kotlin `OpenResult`. `InCache` names a file of `Host.cache` the host resolves with `Store::locate`, and gives back with
/// `CloudOriginals::release` when the viewer moves on.
#[derive(Debug, Clone, PartialEq, Eq)]
pub enum OpenResult {
    InMemory(Vec<u8>),
    InCache { name: String },
    Failed { why: OpenWhy, refused: Option<CloudWhy>, need_bytes: u64 },
}

impl OpenResult {
    fn failed(e: ChunkError) -> OpenResult {
        OpenResult::Failed { why: e.why(), refused: e.refused(), need_bytes: e.need_bytes() }
    }
}

/// A photo up to this size is opened in memory (never on disk).
pub const IN_MEMORY_MAX: u64 = 32 * 1024 * 1024;
pub const SCHEME: &str = "cloudvid";
/// The folder of `Host.cache` that holds what is open now (Kotlin `ChunkCache.DIR`).
pub const OPEN_DIR: &str = "cloud-open";
/// Free space that is never used for an open photo.
pub const RESERVE_BYTES: u64 = 1 << 30;
/// Decrypted chunks a video holds in memory: two windows (8 MiB).
pub const MEMORY_CHUNKS: usize = 2 * VIDEO_WINDOW as usize;
const MAX_FETCHES: usize = 4;

/// The list's size of an id (`None`: the list does not name it).
pub type SizeOf = Arc<dyn Fn(&str) -> Option<u64> + Send + Sync>;
/// How a client reads `o/<id>` (a test hands a maker of its own).
pub type FetchOf = Arc<dyn Fn(Arc<dyn ObjectReads>, &str) -> Box<RangeFetch<'static>> + Send + Sync>;

pub struct CloudOriginals {
    reader: Arc<CloudReader>,
    cache: Arc<dyn Store>,
    size_of: SizeOf,
    rng: Arc<dyn Rng>,
    in_memory_max: u64,
    fetch_of: Option<FetchOf>,
    handles: AtomicU64,
}

/// `fetch_of` (or the client's own ranged read) behind the network rule and the repository check, both asked before every
/// request: a photo opened on Wi-Fi does not go on over mobile data; another backup or a newer format says so, not "damaged".
fn guarded(reader: &Arc<CloudReader>, fetch_of: &Option<FetchOf>, reads: Arc<dyn ObjectReads>, id: &str, allow_metered: bool) -> Box<RangeFetch<'static>> {
    let inner: Box<RangeFetch<'static>> = match fetch_of {
        Some(f) => f(reads, id),
        None => {
            let (key, r) = (format!("o/{id}"), reader.clone());
            Box::new(move |a, b| reads.get_ranged(&key, a, b).map_err(|e| ChunkError::of_cloud(&e, r.closed())))
        }
    };
    let reader = reader.clone();
    Box::new(move |a, b| {
        if let Some(why) = reader.gate(allow_metered) {
            return Err(ChunkError::of(why, None));
        }
        if let Some((why, refused)) = reader.check_refusal() {
            return Err(ChunkError::of(why, refused));
        }
        inner(a, b)
    })
}

impl CloudOriginals {
    /// The saved copy of `id` goes (the item was deleted from the backup and its hold is over).
    pub fn forget(&self, id: &str) {
        crate::setup::caches::forget_copies(&*self.cache, &self.reader.stamp, [id]);
    }

    pub fn new(reader: Arc<CloudReader>, cache: Arc<dyn Store>, size_of: SizeOf, rng: Arc<dyn Rng>) -> CloudOriginals {
        CloudOriginals { reader, cache, size_of, rng, in_memory_max: IN_MEMORY_MAX, fetch_of: None, handles: AtomicU64::new(0) }
    }

    pub fn with_in_memory_max(mut self, max: u64) -> CloudOriginals {
        self.in_memory_max = max;
        self
    }

    pub fn with_fetch(mut self, fetch_of: FetchOf) -> CloudOriginals {
        self.fetch_of = Some(fetch_of);
        self
    }

    /// The whole photo `id`, decrypted and checked chunk by chunk; `progress` gets (bytes done, bytes in all). Shown only when
    /// every chunk opened: a photo is never partial, and one that does not open leaves nothing behind.
    pub fn photo(&self, id: &str, allow_metered: bool, progress: &mut dyn FnMut(u64, u64)) -> OpenResult {
        self.photo_until(id, allow_metered, &Cancel::new(), progress)
    }

    /// `photo` that a dismissed viewer can stop: once `cancel` fired, no further window is asked for, and what was written
    /// goes (Kotlin's `ensureActive` between windows).
    pub fn photo_until(&self, id: &str, allow_metered: bool, cancel: &Cancel, progress: &mut dyn FnMut(u64, u64)) -> OpenResult {
        let Some(listed) = (self.size_of)(id) else { return OpenResult::failed(ChunkError::Missing) };
        let fetch = guarded(&self.reader, &self.fetch_of, self.reader.reads().clone(), id, allow_metered);
        match self.photo_of(id, listed, &*fetch, cancel, progress) {
            Ok(r) => r,
            Err(_) if self.reader.closed() => OpenResult::failed(ChunkError::Closed),
            Err(ChunkError::NoRoom { .. }) => {
                let need = (listed + RESERVE_BYTES).saturating_sub(self.cache.free_bytes()).max(1);
                OpenResult::failed(ChunkError::NoRoom { need_bytes: need })
            }
            Err(e) => OpenResult::failed(e),
        }
    }

    fn photo_of(&self, id: &str, listed: u64, fetch: &RangeFetch<'_>, cancel: &Cancel, progress: &mut dyn FnMut(u64, u64)) -> Result<OpenResult, ChunkError> {
        let obj = head(&self.reader, id, listed, fetch)?;
        if obj.size <= self.in_memory_max {
            let mut out = vec![0u8; obj.size as usize];
            self.windows(&obj, fetch, cancel, progress, &mut |i, p| {
                let at = (i * CHUNK) as usize;
                out[at..at + p.len()].copy_from_slice(p);
                Ok(())
            })?;
            return Ok(OpenResult::InMemory(out));
        }
        let need = (obj.size + RESERVE_BYTES).saturating_sub(self.cache.free_bytes());
        if need > 0 {
            return Err(ChunkError::NoRoom { need_bytes: need });
        }
        let name = self.open_name();
        let cache = &self.cache;
        // In order, chunk after chunk: the file is the photo or, at any failure, nothing.
        let result = self.windows(&obj, fetch, cancel, progress, &mut |_, p| cache.append(name.clone(), p.to_vec()).map_err(|_| ChunkError::NoRoom { need_bytes: 0 }));
        // A file that lost its start (deleted under it and made again by a later chunk) is not the photo.
        let whole = || cache.list(name.clone()).ok().is_some_and(|l| l.iter().any(|e| e.name == name && e.size == obj.size));
        match result {
            Ok(()) if whole() => Ok(OpenResult::InCache { name }),
            other => {
                let _ = self.cache.delete(name);
                Err(other.err().unwrap_or(ChunkError::Damaged))
            }
        }
    }

    /// Every window of `obj` in order. A failure of `sink` (the phone could not keep it) ends the photo.
    fn windows(&self, obj: &ChunkedObject, fetch: &RangeFetch<'_>, cancel: &Cancel, progress: &mut dyn FnMut(u64, u64), sink: &mut dyn FnMut(u64, &[u8]) -> Result<(), ChunkError>) -> Result<(), ChunkError> {
        let mut done = 0u64;
        progress(0, obj.size);
        let mut first = 0;
        while first < obj.chunk_count() {
            if cancel.is_cancelled() {
                return Err(ChunkError::Closed);
            }
            let mut failed = None;
            window(&self.reader, obj, first, PHOTO_WINDOW, fetch, &mut |i, p| {
                if failed.is_none() {
                    match sink(i, p) {
                        Ok(()) => done += p.len() as u64,
                        Err(e) => failed = Some(e),
                    }
                }
            })?;
            if let Some(e) = failed {
                return Err(e);
            }
            progress(done, obj.size);
            first += u64::from(PHOTO_WINDOW);
        }
        Ok(())
    }

    /// A folder of its own under `cloud-open/` (Kotlin `ChunkCache.newFolder`), random, so it says nothing of the object.
    /// It marks `cloud-open` swept for this process, so the start sweep never deletes a photo being opened.
    fn open_name(&self) -> String {
        let folder = ChunkCache::new_folder(&*self.cache, OPEN_DIR, &*self.rng).unwrap_or_else(|| {
            ChunkCache::sweep_once(&*self.cache, OPEN_DIR);
            format!("{OPEN_DIR}/{:032x}", self.handles.fetch_add(1, Ordering::SeqCst))
        });
        format!("{folder}/original")
    }

    /// The viewer moved on from an `InCache` photo: its file goes.
    pub fn release(&self, name: &str) {
        if name.starts_with(&format!("{OPEN_DIR}/")) {
            let _ = self.cache.delete(name.to_owned());
        }
    }

    /// A video to play through its `ChunkSource`; nothing is fetched until the player opens it. Close the handle when the
    /// viewer moves on.
    pub fn video(&self, id: &str, allow_metered: bool) -> VideoHandle {
        let n = self.handles.fetch_add(1, Ordering::SeqCst);
        // A session of its own and no object id: the player may put its source's address in its own error lines.
        let session = self.rng.bytes(8).map(|b| gcb_core::to_hex(&b)).unwrap_or_else(|_| format!("{n:016x}"));
        let video = Arc::new(Video {
            reader: self.reader.clone(),
            id: id.to_owned(),
            allow_metered,
            size_of: self.size_of.clone(),
            fetch_of: self.fetch_of.clone(),
            ended: AtomicBool::new(false),
            obj: Mutex::new(None),
            opening: Mutex::new(()),
            client: Mutex::new(None),
            in_flight: Mutex::new(None),
            memory: Mutex::new(VecDeque::new()),
        });
        VideoHandle { uri: format!("{SCHEME}://{session}"), source: Arc::new(VideoSource { video }) }
    }
}

/// One opened video: what the player reads (`source`, under its own `cloudvid://` address `uri`) and the end of it (`close`).
pub struct VideoHandle {
    pub uri: String,
    pub source: Arc<VideoSource>,
}

impl VideoHandle {
    /// Ends the video: its own connection is closed and its decrypted chunks are let go. Never waits for the network.
    pub fn close(&self) {
        self.source.close();
    }
}

/// The `ChunkSource` of one video: its own client (a far seek cancels a window in flight by cancelling that client, then takes
/// a new one), one window ahead of what was read last, its decrypted chunks in memory only.
pub struct VideoSource {
    video: Arc<Video>,
}

impl VideoSource {
    /// What the decrypted chunks of this video weigh in memory now (tests).
    pub fn memory_bytes(&self) -> u64 {
        lock(&self.video.memory).iter().map(|(_, c)| c.len() as u64).sum()
    }

    /// No window is being fetched now (tests).
    pub fn fetch_idle(&self) -> bool {
        lock(&self.video.in_flight).as_ref().is_none_or(|w| w.is_done())
    }
}

impl ChunkSource for VideoSource {
    fn open(&self) -> Result<u64, ChunkError> {
        self.video.open()
    }

    fn read(&self, position: u64, len: u32) -> Result<Option<Vec<u8>>, ChunkError> {
        self.video.read(position, len)
    }

    fn close(&self) {
        self.video.end();
    }
}

fn lock<T>(m: &Mutex<T>) -> std::sync::MutexGuard<'_, T> {
    m.lock().unwrap_or_else(PoisonError::into_inner)
}

struct Window {
    first: u64,
    last: u64,
    cancel: Arc<Cancel>,
    done: Mutex<Option<Result<(), ChunkError>>>,
    came: Condvar,
}

impl Window {
    fn covers(&self, index: u64) -> bool {
        (self.first..=self.last).contains(&index)
    }

    fn is_done(&self) -> bool {
        lock(&self.done).is_some()
    }
}

struct Video {
    reader: Arc<CloudReader>,
    id: String,
    allow_metered: bool,
    size_of: SizeOf,
    fetch_of: Option<FetchOf>,
    ended: AtomicBool,
    obj: Mutex<Option<Arc<ChunkedObject>>>,
    /// Held while the head is read, so two opens read it once; `end` never takes it.
    opening: Mutex<()>,
    client: Mutex<Option<(Arc<dyn ObjectReads>, Arc<Cancel>)>>,
    in_flight: Mutex<Option<Arc<Window>>>,
    /// The last `MEMORY_CHUNKS` chunks read or fetched, decrypted, the most recently used last; nowhere else.
    memory: Mutex<VecDeque<(u64, Zeroizing<Vec<u8>>)>>,
}

impl Video {
    fn ended(&self) -> bool {
        self.ended.load(Ordering::SeqCst)
    }

    fn failure(&self, e: ChunkError) -> ChunkError {
        if self.ended() || self.reader.closed() { ChunkError::Closed } else { e }
    }

    fn object(&self) -> Option<Arc<ChunkedObject>> {
        lock(&self.obj).clone()
    }

    fn open(self: &Arc<Self>) -> Result<u64, ChunkError> {
        if self.ended() {
            return Err(ChunkError::Closed);
        }
        if let Some(o) = self.object() {
            return Ok(o.size);
        }
        let listed = (self.size_of)(&self.id).ok_or(ChunkError::Missing)?;
        // The network rule and the repository check, outside every lock of this video: a close never waits for them.
        if let Some(why) = self.reader.gate(self.allow_metered) {
            return Err(ChunkError::of(why, None));
        }
        if let Some((why, refused)) = self.reader.check_refusal() {
            return Err(self.failure(ChunkError::of(why, refused)));
        }
        let _opening = lock(&self.opening);
        if self.ended() {
            return Err(ChunkError::Closed);
        }
        if let Some(o) = self.object() {
            return Ok(o.size);
        }
        let (reads, _) = self.client()?;
        let fetch = guarded(&self.reader, &self.fetch_of, reads, &self.id, self.allow_metered);
        let o = head(&self.reader, &self.id, listed, &*fetch).map_err(|e| self.failure(e))?;
        if self.ended() {
            return Err(ChunkError::Closed);
        }
        let size = o.size;
        *lock(&self.obj) = Some(Arc::new(o));
        Ok(size)
    }

    fn read(self: &Arc<Self>, position: u64, len: u32) -> Result<Option<Vec<u8>>, ChunkError> {
        if self.ended() {
            return Err(ChunkError::Closed);
        }
        let o = match self.object() {
            Some(o) => o,
            None => {
                self.open()?;
                self.object().ok_or(ChunkError::Closed)?
            }
        };
        if len == 0 {
            return Ok(Some(Vec::new()));
        }
        if position >= o.size {
            return Ok(None);
        }
        let index = position / CHUNK;
        let within = position - index * CHUNK;
        let want = u64::from(len).min(o.plain_of(index) - within);
        for _ in 0..MAX_FETCHES {
            if let Some(b) = self.from_memory(index, within, want) {
                self.ahead(&o, index);
                return Ok(Some(b));
            }
            let w = self.window_for(&o, index)?;
            if let Err(e) = self.wait(&w) {
                // The window failed after the chunk asked for came in (a damaged chunk later in it): what is good still plays.
                return self.from_memory(index, within, want).map(Some).ok_or(e);
            }
        }
        Err(ChunkError::Unreachable)
    }

    fn from_memory(&self, index: u64, within: u64, want: u64) -> Option<Vec<u8>> {
        let mut memory = lock(&self.memory);
        let at = memory.iter().position(|(i, _)| *i == index)?;
        let entry = memory.remove(at)?;
        let from = (within as usize).min(entry.1.len());
        let to = from.saturating_add(want as usize).min(entry.1.len());
        let out = entry.1[from..to].to_vec();
        memory.push_back(entry);
        Some(out)
    }

    fn in_memory(&self, index: u64) -> bool {
        lock(&self.memory).iter().any(|(i, _)| *i == index)
    }

    fn remember(&self, index: u64, plain: &[u8]) {
        // Under the lock `end` clears under: a window that finishes during the end never leaves a decrypted chunk behind.
        let mut memory = lock(&self.memory);
        if self.ended() {
            return;
        }
        memory.retain(|(i, _)| *i != index);
        memory.push_back((index, Zeroizing::new(plain.to_vec())));
        while memory.len() > MEMORY_CHUNKS {
            memory.pop_front();
        }
    }

    /// The video's client, made once (and again after a far seek abandoned the last one's window).
    fn client(&self) -> Result<(Arc<dyn ObjectReads>, Arc<Cancel>), ChunkError> {
        let mut client = lock(&self.client);
        if let Some(c) = client.as_ref() {
            return Ok(c.clone());
        }
        let made = self.reader.new_reads().map_err(|_| ChunkError::Closed)?;
        if self.ended() {
            made.1.cancel();
            return Err(ChunkError::Closed);
        }
        *client = Some(made.clone());
        Ok(made)
    }

    /// The window that brings chunk `index`: the one in flight when it covers it, else a new one (one in flight elsewhere is
    /// abandoned: its client is cancelled, which cuts its body short).
    fn window_for(self: &Arc<Self>, o: &Arc<ChunkedObject>, index: u64) -> Result<Arc<Window>, ChunkError> {
        let mut slot = lock(&self.in_flight);
        if let Some(cur) = slot.as_ref().filter(|w| !w.is_done()) {
            if cur.covers(index) {
                return Ok(cur.clone());
            }
            cur.cancel.cancel();
            let mut client = lock(&self.client);
            if client.as_ref().is_some_and(|(_, c)| Arc::ptr_eq(c, &cur.cancel)) {
                *client = None;
            }
        }
        self.start(o, index, &mut slot)
    }

    /// One window ahead of what was read: the first chunk after `index` (within a window's reach) not in memory starts one.
    fn ahead(self: &Arc<Self>, o: &Arc<ChunkedObject>, index: u64) {
        let mut slot = lock(&self.in_flight);
        // On a network the video may not use now, nothing is read ahead (what is asked for says why).
        if self.ended() || slot.as_ref().is_some_and(|w| !w.is_done()) || self.reader.gate(self.allow_metered).is_some() {
            return;
        }
        let reach = (o.chunk_count() - 1).min(index + u64::from(VIDEO_WINDOW));
        if let Some(next) = (index + 1..=reach).find(|i| !self.in_memory(*i)) {
            let _ = self.start(o, next, &mut slot);
        }
    }

    fn start(self: &Arc<Self>, o: &Arc<ChunkedObject>, first: u64, slot: &mut Option<Arc<Window>>) -> Result<Arc<Window>, ChunkError> {
        // Asked again before each window: a video opened on Wi-Fi does not go on over mobile data; offline, a part not here
        // says so at once.
        if let Some(why) = self.reader.gate(self.allow_metered) {
            return Err(ChunkError::of(why, None));
        }
        let (reads, cancel) = self.client()?;
        let fetch = guarded(&self.reader, &self.fetch_of, reads, &self.id, self.allow_metered);
        let last = (o.chunk_count() - 1).min(first + u64::from(VIDEO_WINDOW) - 1);
        let w = Arc::new(Window { first, last, cancel, done: Mutex::new(None), came: Condvar::new() });
        let (video, obj, window_of) = (self.clone(), o.clone(), w.clone());
        std::thread::spawn(move || {
            let r = window(&video.reader, &obj, first, VIDEO_WINDOW, &*fetch, &mut |i, p| video.remember(i, p)).map_err(|e| video.failure(e));
            *lock(&window_of.done) = Some(r);
            window_of.came.notify_all();
        });
        *slot = Some(w.clone());
        Ok(w)
    }

    /// Waits for `w`: `Ok` when it came in, else why it failed.
    fn wait(&self, w: &Window) -> Result<(), ChunkError> {
        let mut done = lock(&w.done);
        loop {
            if let Some(r) = *done {
                return r;
            }
            if self.ended() {
                return Err(ChunkError::Closed);
            }
            done = w.came.wait_timeout(done, Duration::from_millis(50)).unwrap_or_else(PoisonError::into_inner).0;
        }
    }

    /// The viewer moved on: the connection closes, the window in flight ends, the decrypted chunks are let go.
    fn end(&self) {
        self.ended.store(true, Ordering::SeqCst);
        if let Some((_, cancel)) = lock(&self.client).take() {
            cancel.cancel();
        }
        if let Some(w) = lock(&self.in_flight).as_ref() {
            w.cancel.cancel();
        }
        lock(&self.memory).clear();
    }
}

