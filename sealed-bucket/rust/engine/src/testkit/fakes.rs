//! In-memory host ports: a store, a clock that waits without sleeping, counted random bytes, a log that keeps its lines
//! and a consent switch.

use crate::cancel::Cancel;
use crate::ports::{Clock, Consent, Log, PortError, Rng, Store, StoreEntry};
use std::collections::BTreeMap;
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU64, Ordering};
use std::sync::{Arc, Mutex, PoisonError};

/// A `Store` in memory, with a room limit and a switch that makes every write fail (a full or broken disk).
#[derive(Default)]
pub struct MemStore {
    files: Mutex<BTreeMap<String, (Vec<u8>, i64)>>,
    /// The bytes the store may hold in all; `None` for no limit.
    pub room: Mutex<Option<u64>>,
    pub broken: AtomicBool,
    clock: AtomicI64,
}

impl MemStore {
    pub fn new() -> MemStore {
        MemStore::default()
    }

    pub fn names(&self) -> Vec<String> {
        self.lock().keys().cloned().collect()
    }

    pub fn get(&self, name: &str) -> Option<Vec<u8>> {
        self.lock().get(name).map(|(b, _)| b.clone())
    }

    fn lock(&self) -> std::sync::MutexGuard<'_, BTreeMap<String, (Vec<u8>, i64)>> {
        self.files.lock().unwrap_or_else(PoisonError::into_inner)
    }

    fn used(files: &BTreeMap<String, (Vec<u8>, i64)>) -> u64 {
        files.values().map(|(b, _)| b.len() as u64).sum()
    }

    fn check(&self, files: &BTreeMap<String, (Vec<u8>, i64)>, adding: u64, replacing: &str) -> Result<(), PortError> {
        if self.broken.load(Ordering::SeqCst) {
            return Err(PortError::Failed { what: "broken".to_owned() });
        }
        let room = *self.room.lock().unwrap_or_else(PoisonError::into_inner);
        let old = files.get(replacing).map_or(0, |(b, _)| b.len() as u64);
        match room {
            Some(r) if Self::used(files) - old + adding > r => Err(PortError::Full),
            _ => Ok(()),
        }
    }

    fn tick(&self) -> i64 {
        self.clock.fetch_add(1, Ordering::SeqCst) + 1
    }
}

impl Store for MemStore {
    fn read(&self, name: String) -> Result<Option<Vec<u8>>, PortError> {
        Ok(self.get(&name))
    }

    fn read_range(&self, name: String, offset: u64, len: u64) -> Result<Option<Vec<u8>>, PortError> {
        Ok(self.get(&name).map(|b| {
            let from = (offset as usize).min(b.len());
            let to = from.saturating_add(len as usize).min(b.len());
            b[from..to].to_vec()
        }))
    }

    fn replace(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError> {
        let mut files = self.lock();
        self.check(&files, bytes.len() as u64, &name)?;
        let at = self.tick();
        files.insert(name, (bytes, at));
        Ok(())
    }

    fn append(&self, name: String, bytes: Vec<u8>) -> Result<(), PortError> {
        let mut files = self.lock();
        let old = files.get(&name).map(|(b, _)| b.len() as u64).unwrap_or(0);
        self.check(&files, old + bytes.len() as u64, &name)?;
        let at = self.tick();
        let entry = files.entry(name).or_default();
        entry.0.extend_from_slice(&bytes);
        entry.1 = at;
        Ok(())
    }

    fn delete(&self, name: String) -> Result<(), PortError> {
        self.lock().remove(&name);
        Ok(())
    }

    fn list(&self, prefix: String) -> Result<Vec<StoreEntry>, PortError> {
        Ok(self.lock().iter().filter(|(k, _)| k.starts_with(&prefix)).map(|(k, (b, at))| StoreEntry { name: k.clone(), size: b.len() as u64, modified_ms: *at }).collect())
    }

    fn touch(&self, name: String) -> Result<(), PortError> {
        let at = self.tick();
        if let Some(e) = self.lock().get_mut(&name) {
            e.1 = at;
        }
        Ok(())
    }

    fn free_bytes(&self) -> u64 {
        let files = self.lock();
        let room = *self.room.lock().unwrap_or_else(PoisonError::into_inner);
        room.map_or(u64::MAX / 2, |r| r.saturating_sub(Self::used(&files)))
    }

    fn locate(&self, _name: String) -> Option<String> {
        None
    }
}

/// A clock a test sets; `sleep_ms` moves it on at once (and counts what was waited). The elapsed clock starts somewhere of
/// its own, so code that takes one clock for the other is seen. Time passing (`advance`, a wait) moves both; `set` is the
/// user changing the phone's time: the wall clock alone.
pub struct ManualClock {
    now: AtomicI64,
    elapsed: AtomicI64,
    pub slept_ms: AtomicU64,
}

/// Where a `ManualClock`'s elapsed clock starts: nowhere near any wall time a test uses.
pub const ELAPSED_START_MS: i64 = 86_400_123;

impl ManualClock {
    pub fn new(now_ms: i64) -> ManualClock {
        ManualClock { now: AtomicI64::new(now_ms), elapsed: AtomicI64::new(ELAPSED_START_MS), slept_ms: AtomicU64::new(0) }
    }

    pub fn set(&self, ms: i64) {
        self.now.store(ms, Ordering::SeqCst);
    }

    pub fn advance(&self, ms: i64) {
        self.now.fetch_add(ms, Ordering::SeqCst);
        self.elapsed.fetch_add(ms, Ordering::SeqCst);
    }
}

impl Clock for ManualClock {
    fn now_ms(&self) -> i64 {
        self.now.load(Ordering::SeqCst)
    }

    fn elapsed_ms(&self) -> i64 {
        self.elapsed.load(Ordering::SeqCst)
    }

    fn sleep_ms(&self, ms: u64, cancel: Arc<Cancel>) -> bool {
        if cancel.is_cancelled() {
            return false;
        }
        self.slept_ms.fetch_add(ms, Ordering::SeqCst);
        self.now.fetch_add(ms as i64, Ordering::SeqCst);
        self.elapsed.fetch_add(ms as i64, Ordering::SeqCst);
        !cancel.is_cancelled()
    }
}

/// Random bytes that are not random: a counter through SHA-256, the same run after run.
#[derive(Default)]
pub struct SeqRng {
    n: AtomicU64,
}

impl Rng for SeqRng {
    fn bytes(&self, len: u32) -> Result<Vec<u8>, PortError> {
        let mut out = vec![0u8; len as usize];
        for chunk in out.chunks_mut(32) {
            let n = self.n.fetch_add(1, Ordering::SeqCst);
            let block = gcb_core::hash::sha256(&n.to_le_bytes());
            chunk.copy_from_slice(&block[..chunk.len()]);
        }
        Ok(out)
    }
}

/// A log that keeps its lines (`level tag message`), so a test can check no line names what it must not.
#[derive(Default)]
pub struct VecLog {
    pub lines: Mutex<Vec<String>>,
}

impl VecLog {
    fn push(&self, level: &str, tag: &str, message: &str) {
        self.lines.lock().unwrap_or_else(PoisonError::into_inner).push(format!("{level} {tag} {message}"));
    }

    pub fn all(&self) -> Vec<String> {
        self.lines.lock().unwrap_or_else(PoisonError::into_inner).clone()
    }
}

impl Log for VecLog {
    fn d(&self, tag: String, message: String) {
        self.push("D", &tag, &message);
    }

    fn i(&self, tag: String, message: String) {
        self.push("I", &tag, &message);
    }

    fn w(&self, tag: String, message: String) {
        self.push("W", &tag, &message);
    }
}

/// A consent switch, on until a test turns it off.
pub struct Allow(pub AtomicBool);

impl Default for Allow {
    fn default() -> Allow {
        Allow(AtomicBool::new(true))
    }
}

impl Consent for Allow {
    fn allows(&self, _host: String, _bucket: String) -> bool {
        self.0.load(Ordering::SeqCst)
    }
}

#[cfg(test)]
mod clock_tests {
    use super::*;

    #[test]
    fn time_passing_moves_both_clocks_and_setting_the_phones_time_moves_the_wall_clock_alone() {
        let c = ManualClock::new(1_000);
        assert_eq!((c.now_ms(), c.elapsed_ms()), (1_000, ELAPSED_START_MS));
        c.advance(250);
        assert!(c.sleep_ms(50, Cancel::new()));
        assert_eq!((c.now_ms(), c.elapsed_ms()), (1_300, ELAPSED_START_MS + 300));
        c.set(5);
        assert_eq!((c.now_ms(), c.elapsed_ms()), (5, ELAPSED_START_MS + 300));
    }
}
