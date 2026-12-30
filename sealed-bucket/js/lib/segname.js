// The name of an index segment or of a share, as the bytes its key and its authentication bind: a small file of its own, so the share page
// can use it without loading the index reader.

import { concat } from './bytes.js';
import { fromHex } from './hex.js';

/** What a segment's key and authentication bind: its 16 name bytes, then 16 zero bytes; null when the name is not 32 lower-case hex. */
export function segmentId(name) {
  const raw = name.length === 32 ? fromHex(name) : null;
  return raw ? concat(raw, new Uint8Array(16)) : null;
}
