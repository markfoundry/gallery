//! `Sealer`: a streamed seal the host pulls from. The host pushes at most 1 MiB at a time and gets back the sealed bytes that
//! are ready; Rust alone decides the framing, the counter and the last flag.

use crate::{FfiError, count_of, id_of, refused};
use gcb_core::container;
use std::sync::{Arc, Mutex};
use zeroize::Zeroizing;

/// The most one [`Sealer::push`] takes: one original chunk. A whole original never crosses in one call.
pub const MAX_PUSH: usize = 1 << 20;

struct State {
    sealer: Option<container::Sealer>,
    plain: u64,
}

/// One object being sealed, used by one upload. After [`Sealer::finish`], after a refused push, or once destroyed without
/// finishing, it is gone (its key wiped) and every call is refused: a cut stream can never come out as a valid short object.
#[cfg_attr(feature = "uniffi", derive(uniffi::Object))]
pub struct Sealer(Mutex<State>);

impl core::fmt::Debug for Sealer {
    fn fmt(&self, f: &mut core::fmt::Formatter<'_>) -> core::fmt::Result {
        f.write_str("Sealer(hidden)")
    }
}

impl Sealer {
    pub(crate) fn make(ikm: &[u8], kind: u8, id: &[u8], meta_json: Option<&[u8]>, expected: Option<i64>) -> Result<Self, FfiError> {
        let expected = expected.map(count_of).transpose()?;
        let sealer = container::Sealer::fresh(ikm, kind, &id_of(id)?, meta_json, expected)?;
        Ok(Sealer(Mutex::new(State { sealer: Some(sealer), plain: 0 })))
    }

    fn state(&self) -> Result<std::sync::MutexGuard<'_, State>, FfiError> {
        self.0.lock().map_err(|_| refused("the sealer failed"))
    }
}

#[cfg_attr(feature = "uniffi", uniffi::export)]
impl Sealer {
    /// A fresh salt under `ikm` (M, or a code's secret or a link's S). `meta_json` is required for kind 1 and refused for the
    /// others; `expected` is the promised content length, checked at [`Sealer::finish`].
    #[cfg_attr(feature = "uniffi", uniffi::constructor)]
    pub fn new(ikm: Vec<u8>, kind: u8, id: Vec<u8>, meta_json: Option<Vec<u8>>, expected: Option<i64>) -> Result<Arc<Self>, FfiError> {
        let ikm = Zeroizing::new(ikm);
        Self::make(&ikm, kind, &id, meta_json.as_deref(), expected).map(Arc::new)
    }

    /// The sealed bytes that are ready after `data` (the header and metadata block come with the first push). A chunk is held
    /// back until more follows, so a push may return nothing.
    pub fn push(&self, data: Vec<u8>) -> Result<Vec<u8>, FfiError> {
        let mut st = self.state()?;
        if data.len() > MAX_PUSH {
            st.sealer = None;
            return Err(refused("at most 1 MiB a push"));
        }
        let sealer = st.sealer.as_mut().ok_or_else(|| refused("the sealer has ended"))?;
        let mut out = Vec::with_capacity(data.len() + 2 * 1024 + 64);
        if let Err(e) = sealer.push(&data, &mut out) {
            st.sealer = None;
            return Err(e.into());
        }
        st.plain += data.len() as u64;
        Ok(out)
    }

    /// The rest: the held chunk sealed as the last. A stream of another length than promised is refused and ends here.
    pub fn finish(&self) -> Result<Vec<u8>, FfiError> {
        let sealer = self.state()?.sealer.take().ok_or_else(|| refused("the sealer has ended"))?;
        let mut out = Vec::with_capacity(MAX_PUSH + 2 * 1024 + 64);
        sealer.finish(&mut out)?;
        Ok(out)
    }

    /// The content bytes pushed so far.
    pub fn plain_bytes(&self) -> Result<i64, FfiError> {
        let plain = self.state()?.plain;
        i64::try_from(plain).map_err(|_| refused("too long"))
    }
}
