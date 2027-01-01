//! Share fakes for the tests (feature `testkit`): a stand-in for the list's AES-GCM and a share service door.

use crate::ports::{Method, NetError, ShareAnswer, ShareDoor};
use crate::share::list::ListSeal;
use gcb_core::hash::sha256;
use std::collections::VecDeque;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::{Mutex, PoisonError};
use zeroize::Zeroizing;

/// Seals as `Gcm` lays it out (nonce, ciphertext, a 16-byte tag) with a SHA-256 keystream and tag: nothing in it is readable,
/// and a wrong key, a wrong authenticated data or a changed byte does not open. Not AES-GCM: only the layout and the checks.
pub struct HashSeal;

fn stream(key: &[u8; 32], nonce: &[u8], len: usize) -> Vec<u8> {
    let mut out = Vec::with_capacity(len + 32);
    let mut n = 0u64;
    while out.len() < len {
        out.extend_from_slice(&sha256(&[&key[..], nonce, &n.to_be_bytes()].concat()));
        n += 1;
    }
    out.truncate(len);
    out
}

fn tag(key: &[u8; 32], ad: &[u8], nonce: &[u8], ct: &[u8]) -> [u8; 16] {
    let h = sha256(&[&key[..], &(ad.len() as u64).to_be_bytes(), ad, nonce, ct].concat());
    let mut t = [0u8; 16];
    t.copy_from_slice(&h[..16]);
    t
}

impl ListSeal for HashSeal {
    fn seal(&self, key: &[u8; 32], nonce: &[u8; 12], plain: &[u8], ad: &[u8]) -> Option<Vec<u8>> {
        let ks = stream(key, nonce, plain.len());
        let ct: Vec<u8> = plain.iter().zip(ks).map(|(p, k)| p ^ k).collect();
        Some([&nonce[..], &ct, &tag(key, ad, nonce, &ct)].concat())
    }

    fn open(&self, key: &[u8; 32], sealed: &[u8], ad: &[u8]) -> Option<Zeroizing<Vec<u8>>> {
        if sealed.len() < 28 {
            return None;
        }
        let (nonce, rest) = sealed.split_at(12);
        let (ct, t) = rest.split_at(rest.len() - 16);
        if tag(key, ad, nonce, ct) != t {
            return None;
        }
        Some(Zeroizing::new(ct.iter().zip(stream(key, nonce, ct.len())).map(|(c, k)| c ^ k).collect()))
    }
}

/// One request a `FakeDoor` was sent.
#[derive(Debug, Clone, PartialEq, Eq)]
pub struct Sent {
    pub method: Method,
    pub path: String,
    pub body: Option<Vec<u8>>,
}

/// A share service that answers from a queue (a 500 when it runs dry) and keeps every request.
pub struct FakeDoor {
    pub host: String,
    pub answers: Mutex<VecDeque<Result<ShareAnswer, NetError>>>,
    pub sent: Mutex<Vec<Sent>>,
    pub cancelled: AtomicBool,
}

impl FakeDoor {
    pub fn new(host: &str) -> FakeDoor {
        FakeDoor { host: host.to_owned(), answers: Mutex::new(VecDeque::new()), sent: Mutex::new(Vec::new()), cancelled: AtomicBool::new(false) }
    }

    pub fn answer(&self, status: u16, body: &str) -> &FakeDoor {
        self.answers.lock().unwrap_or_else(PoisonError::into_inner).push_back(Ok(ShareAnswer { status, body: body.as_bytes().to_vec() }));
        self
    }

    pub fn fail(&self, e: NetError) -> &FakeDoor {
        self.answers.lock().unwrap_or_else(PoisonError::into_inner).push_back(Err(e));
        self
    }

    pub fn sent(&self) -> Vec<Sent> {
        self.sent.lock().unwrap_or_else(PoisonError::into_inner).clone()
    }
}

impl ShareDoor for FakeDoor {
    fn host(&self) -> String {
        self.host.clone()
    }

    fn send(&self, method: Method, path: String, body: Option<Vec<u8>>) -> Result<ShareAnswer, NetError> {
        if self.cancelled.load(Ordering::SeqCst) {
            return Err(NetError::Stopped);
        }
        self.sent.lock().unwrap_or_else(PoisonError::into_inner).push(Sent { method, path, body });
        self.answers.lock().unwrap_or_else(PoisonError::into_inner).pop_front().unwrap_or(Ok(ShareAnswer { status: 500, body: Vec::new() }))
    }

    fn cancel(&self) {
        self.cancelled.store(true, Ordering::SeqCst);
    }
}
