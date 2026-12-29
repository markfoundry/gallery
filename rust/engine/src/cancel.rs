//! The stop a host presses (Kotlin's `stop: () -> Boolean`, a coroutine's cancel and `BucketDoor.cancel`). One `Cancel` per
//! run, visit or setup attempt; the facade hands it out as an `Arc`, so the ffi crate exports it as an object whose
//! `cancel()` the host calls from any thread. Every door a run opens is registered, so a stop also ends a call in flight.

use crate::ports::Door;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Arc, Mutex, PoisonError};

#[derive(Default)]
pub struct Cancel {
    stopped: AtomicBool,
    doors: Mutex<Vec<Arc<dyn Door>>>,
    chained: Mutex<Vec<Arc<Cancel>>>,
}

impl Cancel {
    pub fn new() -> Arc<Cancel> {
        Arc::new(Cancel::default())
    }

    /// Stops the run: every registered door is cancelled at once, later checks see it.
    pub fn cancel(&self) {
        self.stopped.store(true, Ordering::SeqCst);
        let doors = std::mem::take(&mut *self.doors.lock().unwrap_or_else(PoisonError::into_inner));
        for door in doors {
            door.cancel();
        }
        let chained = std::mem::take(&mut *self.chained.lock().unwrap_or_else(PoisonError::into_inner));
        for other in chained {
            other.cancel();
        }
    }

    pub fn is_cancelled(&self) -> bool {
        self.stopped.load(Ordering::SeqCst)
    }

    /// Cancels `door` with this stop (at once when the stop came already).
    pub fn watch(&self, door: Arc<dyn Door>) {
        let mut doors = self.doors.lock().unwrap_or_else(PoisonError::into_inner);
        if self.is_cancelled() {
            drop(doors);
            door.cancel();
        } else {
            doors.push(door);
        }
    }

    /// Cancels `other` with this stop (at once when the stop came already): a client made with a `Cancel` of its own, such as
    /// `CloudReader::new_reads` gives, then ends with the run.
    pub fn chain(&self, other: Arc<Cancel>) {
        let mut chained = self.chained.lock().unwrap_or_else(PoisonError::into_inner);
        if self.is_cancelled() {
            drop(chained);
            other.cancel();
        } else {
            chained.push(other);
        }
    }
}

impl core::fmt::Debug for Cancel {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.debug_struct("Cancel").field("stopped", &self.is_cancelled()).finish()
    }
}
