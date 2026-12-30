//! The format crate's opener for JavaScript (wasm-bindgen): the same strict reader the phones use, for a browser or node.
//! It only opens. Keys arrive as bytes and live in wasm memory until the call returns.
#![forbid(unsafe_code)]

use gcb_core::container;
use gcb_core::format::{ID, KIND_ORIGINAL};
use wasm_bindgen::prelude::*;

/// The plaintext of a whole object of `kind` (for an original, its content, after its metadata block is checked to be an
/// entry for this id). `ikm` is M (the code's 16 bytes for `k`, a link's S for kind 5); `id` the 32-byte id field.
#[wasm_bindgen(js_name = openObject)]
pub fn open_object(ikm: &[u8], kind: u8, id: &[u8], sealed: &[u8]) -> Result<Vec<u8>, JsError> {
    let id: [u8; ID] = id.try_into().map_err(|_| JsError::new("refused: an id field is 32 bytes"))?;
    let opened = if kind == KIND_ORIGINAL { container::open_original(ikm, &id, sealed).map(|(_, c)| c) } else { container::open_small(ikm, kind, &id, sealed) };
    opened.map_err(|e| JsError::new(&e.to_string()))
}
