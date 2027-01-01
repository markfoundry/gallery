//! Kotlin `ChunkBucket` and the run's session (`Repository.restore`'s opener): the restore's `BucketReader` over S4's
//! `CloudReader` and `CloudChunks` (a read-only session of the worker's own, it holds no way to write), and the restore's
//! list over S4's `LibraryRestoreList`.

use crate::entry::CloudEntry;
use crate::error::OpenWhy;
use crate::library::chunks::{self, ChunkError, RangeFetch};
use crate::library::reader::{self, CloudReader};
use crate::library::rows::{self, LibraryRestoreList};
use crate::ports::{BackupSource, PortError};
use crate::restore::engine::{BucketReader, ChunkedObject, ListError, ReadFailure, RepoCheck, RestoreList, WindowError};
use crate::restore::job::RestoreSession;
use std::sync::{Arc, Mutex, PoisonError};

/// The real `BucketReader`. Only the file in hand keeps its head, for the windows that follow it: the engine restores
/// one file at a time and asks the head again for each, so a run of many files holds one head, never all of them.
pub struct ChunkBucket {
    reader: Arc<CloudReader>,
    head: Mutex<Option<(String, chunks::ChunkedObject)>>,
}

fn failure(e: ChunkError) -> ReadFailure {
    ReadFailure { why: e.why(), refused: e.refused() }
}

impl ChunkBucket {
    pub fn new(reader: Arc<CloudReader>) -> ChunkBucket {
        ChunkBucket { reader, head: Mutex::new(None) }
    }

    /// The id a backup gives `source` under this session's key (tier B of `LocalMatch`). Empty once the session is closed
    /// (Kotlin throws there): no file matches it, and the run's next request ends as the stop, so the run still ends
    /// Stopped and saved (tests/s5_restore_interop.rs, the closed session).
    pub fn id_of(&self, source: &BackupSource) -> String {
        self.reader
            .with_keys(|k| k.id(&source.key, source.size_bytes, source.modified_ms).map(|id| gcb_core::to_hex(&id)))
            .ok()
            .and_then(Result::ok)
            .unwrap_or_default()
    }

    fn fetch(&self, id: &str) -> Box<RangeFetch<'static>> {
        let reads = self.reader.reads().clone();
        let r = self.reader.clone();
        let key = format!("o/{id}");
        Box::new(move |a, b| reads.get_ranged(&key, a, b).map_err(|e| ChunkError::of_cloud(&e, r.closed())))
    }
}

impl BucketReader for ChunkBucket {
    fn check(&self) -> RepoCheck {
        match self.reader.check() {
            reader::RepoCheck::Ok { .. } => RepoCheck::Ok,
            reader::RepoCheck::Refused(why) => RepoCheck::Refused(why),
            reader::RepoCheck::Unreachable => RepoCheck::Unreachable,
            reader::RepoCheck::Closed => RepoCheck::Closed,
        }
    }

    fn gate(&self, allow_metered: bool) -> Option<OpenWhy> {
        self.reader.gate(allow_metered)
    }

    fn head(&self, id: &str, listed_size: u64) -> Result<ChunkedObject, ReadFailure> {
        let fetch = self.fetch(id);
        let obj = chunks::head(&self.reader, id, listed_size, &*fetch).map_err(failure)?;
        let size = obj.size;
        *self.head.lock().unwrap_or_else(PoisonError::into_inner) = Some((id.to_owned(), obj));
        Ok(ChunkedObject { id: id.to_owned(), size })
    }

    fn window(&self, obj: &ChunkedObject, first: u64, count: u32, sink: &mut dyn FnMut(u64, &[u8]) -> Result<(), PortError>) -> Result<(), WindowError> {
        let head = self.head.lock().unwrap_or_else(PoisonError::into_inner).as_ref().filter(|(id, _)| *id == obj.id).map(|(_, h)| h.clone());
        let head = head.ok_or(WindowError::Bucket(ReadFailure { why: OpenWhy::Damaged, refused: None }))?;
        let fetch = self.fetch(&obj.id);
        // CloudChunks hands every chunk of the window over; after a phone failure the rest are not written.
        let mut phone: Option<PortError> = None;
        let read = chunks::window(&self.reader, &head, first, count, &*fetch, &mut |i, plain| {
            if phone.is_none() {
                phone = sink(i, plain).err();
            }
        });
        if let Some(e) = phone {
            return Err(WindowError::Phone(e));
        }
        read.map_err(|e| WindowError::Bucket(failure(e)))
    }
}

/// The restore's list words S4's reasons as the engine acts on them.
impl RestoreList for LibraryRestoreList {
    fn entry(&self, id: &str) -> Result<Option<CloudEntry>, ListError> {
        LibraryRestoreList::entry(self, id).map_err(|e| match e {
            rows::ListError::Network(_) => ListError::Unreachable,
            rows::ListError::Refused(why) => ListError::Refused(why),
            rows::ListError::NotWhole => ListError::NotWhole,
            rows::ListError::Closed => ListError::Stopped,
        })
    }

    fn deleted(&self, id: &str) -> bool {
        LibraryRestoreList::deleted(self, id)
    }
}

/// A run's session over `reader`: its stamp and destination, the chunk bucket, `list`, and the id a backup gives a file.
pub fn session_of(reader: Arc<CloudReader>, list: Arc<dyn RestoreList>) -> RestoreSession {
    let bucket = Arc::new(ChunkBucket::new(reader.clone()));
    let ids = bucket.clone();
    RestoreSession { stamp: reader.stamp.clone(), target_id: reader.target_id.clone(), bucket, list, id_of: Arc::new(move |s| ids.id_of(s)) }
}
