// The sealed container of spec/FORMAT.md section 4: header, lengths, nonces, authenticated data, keys, chunks, the
// metadata block of an original, whole small objects and ranged reads of originals. Written against the Reader seam only:
// a Reader is `{ size, readRange(offset, length) -> Promise<Uint8Array> }` (a signed bucket reader now, a pre-signed one later).

import { concat, utf8 } from './bytes.js';
import { damaged, ViewerError } from './errors.js';
import { parseLine } from './entry.js';
import { toHex } from './hex.js';
import { hkdf } from './hkdf.js';
import { strictUtf8 } from './text.js';

const subtle = globalThis.crypto.subtle;

export const KIND = Object.freeze({ ORIGINAL: 1, THUMB: 2, INDEX: 3, KEY: 4, SHARE: 5, USER_DATA: 6 });
export const HEADER = 24;
export const TAG = 16;
export const META_PLAIN = 2048;
export const META_BLOCK = META_PLAIN + TAG;
export const NO_ID = new Uint8Array(32);

/** The chunk exponent each kind must carry; a kind that is not here is refused. A share manifest (kind 5) and a batch of user data (kind 6, `u/<32 hex>`) have the exponent of a segment. */
const CHUNK_LOG2 = Object.freeze({ 1: 20, 2: 16, 3: 16, 4: 16, 5: 16, 6: 16 });

/** The most a caller may ask of an original in one ranged read: 64 MiB (a window, not a whole 4 GiB video). */
export const MAX_RANGE = 64 * 2 ** 20;

/** The chunk size of `kind`. */
export const chunkSize = (kind) => 2 ** CHUNK_LOG2[kind];

/** Where chunk 0 starts: after the header, and after the metadata block for an original. */
export const dataStart = (kind) => HEADER + (kind === KIND.ORIGINAL ? META_BLOCK : 0);

/** `max(1, ceil(P / C))`. */
export const chunkCount = (plain, chunk) => (plain <= 0 ? 1 : Math.ceil(plain / chunk));

/** What a complete object of `kind` weighs for `plain` bytes of content: `24 [+2064] + P + 16 * n`. */
export const objectLength = (kind, plain) => dataStart(kind) + plain + TAG * chunkCount(plain, chunkSize(kind));

/** Where chunk `i` starts. */
export const chunkStart = (kind, i) => dataStart(kind) + i * (chunkSize(kind) + TAG);

/**
 * The content length an object of `length` bytes holds, or -1 when no content has that length. The round trip through
 * `objectLength` is the canonical rule: a body under 16 bytes, a last chunk of 1 to 16 bytes after another, and an empty last
 * chunk after a full one all come out -1.
 */
export function plainLength(kind, length) {
  const body = length - dataStart(kind);
  if (!Number.isSafeInteger(length) || body < TAG) return -1;
  const n = Math.ceil(body / (chunkSize(kind) + TAG));
  const plain = body - TAG * n;
  return plain >= 0 && objectLength(kind, plain) === length ? plain : -1;
}

/** The 16-byte salt of a header, after checking it is ours: `GCB`, version 1, the expected kind, its exponent, reserved zero. */
export function parseHeader(header, expectedKind) {
  if (header.length < HEADER || header[0] !== 0x47 || header[1] !== 0x43 || header[2] !== 0x42) throw damaged('Not a backup object.');
  // Another version is not opened, as on the phone, where it is damage too: only repo.json says "a newer format".
  if (header[3] !== 1) throw damaged('Another version of the format.');
  if (!(expectedKind in CHUNK_LOG2) || header[4] !== expectedKind || header[5] !== CHUNK_LOG2[expectedKind] || header[6] !== 0 || header[7] !== 0) {
    throw damaged('A different kind of object.');
  }
  return header.slice(8, HEADER);
}

/** The 12-byte nonce of chunk `counter`: 3 zero bytes, the 64-bit counter big-endian, then the flag (1 on the last chunk). */
export function nonce(counter, last) {
  const out = new Uint8Array(12);
  new DataView(out.buffer).setBigUint64(3, BigInt(counter));
  out[11] = last ? 1 : 0;
  return out;
}

/** `"gcb1" || header || id`: the authenticated data of every chunk. */
export const aad = (header, id) => concat(utf8('gcb1'), header.subarray(0, HEADER), id);

/** A decrypt-only AES key from its 32 raw bytes (derived here, or a share manifest's `K_o` or `K_t`); **the bytes are zeroed**. */
export async function importObjectKey(raw) {
  try {
    return await subtle.importKey('raw', raw, 'AES-GCM', false, ['decrypt']);
  } finally {
    raw.fill(0);
  }
}

const aesKey = async (ikm, label, kind, id, salt) => importObjectKey(await hkdf(ikm, salt, concat(utf8(label), Uint8Array.of(kind), id)));

/** The key of one object: HKDF(ikm, salt, `"gcb1/obj" || kind || id`) as a decrypt-only AES key. */
export const objectKey = (ikm, kind, id, salt) => aesKey(ikm, 'gcb1/obj', kind, id, salt);

async function open(key, iv, additionalData, sealed, what) {
  try {
    return new Uint8Array(await subtle.decrypt({ name: 'AES-GCM', iv, additionalData, tagLength: 128 }, key, sealed));
  } catch {
    // `tag` tells a tag that failed (a wrong key, a changed byte) from a header or a length that is not ours.
    throw new ViewerError('damaged', what, 'tag');
  }
}

/** Chunk `index` (`sealed` = ciphertext and tag) opened with its own counter and the last flag the reader expects. */
export const decryptChunk = (key, header, id, index, last, sealed) => open(key, nonce(index, last), aad(header, id), sealed, 'A chunk does not open.');

/**
 * The JSON bytes of an original's metadata block (`headAndMeta`: its first 2088 bytes): its own key (info `"gcb1/meta"`), a zero
 * nonce, the data `"gcb1/meta" || "gcb1" || header || id`, then `u16 length || JSON || zero padding` with a length of 2046 at most.
 */
export async function openKind1Meta(ikm, id, headAndMeta) {
  if (headAndMeta.length < dataStart(KIND.ORIGINAL)) throw damaged('The metadata block is cut short.');
  const header = headAndMeta.subarray(0, HEADER);
  const key = await aesKey(ikm, 'gcb1/meta', KIND.ORIGINAL, id, parseHeader(header, KIND.ORIGINAL));
  const sealed = headAndMeta.subarray(HEADER, HEADER + META_BLOCK);
  const plain = await open(key, new Uint8Array(12), concat(utf8('gcb1/meta'), aad(header, id)), sealed, 'The metadata block does not open.');
  const n = (plain[0] << 8) | plain[1];
  if (n > META_PLAIN - 2 || plain.subarray(2 + n).some((b) => b !== 0)) throw damaged('The metadata block is damaged.');
  return plain.slice(2, 2 + n);
}

/** The content of a whole small object (kind 2, 3 or 4), its key made from `ikm` and the header's salt. */
export async function openSmall(ikm, kind, id, bytes) {
  if (bytes.length < HEADER) throw damaged('The object is cut short.');
  return openSmallWith(await objectKey(ikm, kind, id, parseHeader(bytes.subarray(0, HEADER), kind)), kind, id, bytes);
}

/** As `openSmall`, with the object's key given (a share manifest's `K_t`): the header is still checked, and the length worked out from `bytes.length`. */
export async function openSmallWith(key, kind, id, bytes) {
  if (kind === KIND.ORIGINAL || bytes.length < HEADER) throw damaged('The object is cut short.');
  const header = bytes.slice(0, HEADER);
  parseHeader(header, kind);
  const plain = plainLength(kind, bytes.length);
  if (plain < 0) throw damaged('The object is not a length the format makes.');
  const n = chunkCount(plain, chunkSize(kind));
  const out = new Uint8Array(plain);
  for (let i = 0; i < n; i++) {
    const start = chunkStart(kind, i);
    const sealed = bytes.subarray(start, Math.min(bytes.length, start + chunkSize(kind) + TAG));
    out.set(await decryptChunk(key, header, id, i, i === n - 1, sealed), i * chunkSize(kind));
  }
  return out;
}

/**
 * The library's way into an original (it holds `M`): one ranged read of the first 2088 bytes, whose block must open under `ikm`, be an
 * entry, name this id and say the size that `reader.size` implies. Gives `{ key, header, id32, size, block }`: what `decryptRange` takes.
 */
export async function openOriginal(ikm, id32, reader) {
  const start = dataStart(KIND.ORIGINAL);
  if (reader.size < start + TAG) throw damaged('Not an original of ours.');
  const head = await reader.readRange(0, start);
  const header = head.slice(0, HEADER);
  const salt = parseHeader(header, KIND.ORIGINAL);
  const text = strictUtf8(await openKind1Meta(ikm, id32, head));
  const line = text === null ? null : parseLine(text);
  if (line?.kind !== 'entry') throw damaged('The metadata block is not an entry.');
  const block = line.entry;
  if (block.id !== toHex(id32)) throw damaged('The metadata block is for another object.');
  if (typeof block.size !== 'number' || objectLength(KIND.ORIGINAL, block.size) !== reader.size) throw damaged('The metadata block says another size.');
  return { key: await objectKey(ikm, KIND.ORIGINAL, id32, salt), header, id32, size: block.size, block };
}

/**
 * Bytes `a` to `b` (inclusive) of an original's content, given its key, header, id and **authenticated** content size (from its metadata
 * block, or from a share manifest, which never reads the block): the object must be exactly `24 + 2064 + size + 16 n` bytes. **One** ranged
 * read of the whole chunks `a / C` to `b / C`; each is opened with its own counter, the last flag on the object's last chunk only, and the
 * excess is dropped. `signal` (optional) is handed to the reader and checked between chunks, so a cancelled read stops fetching and decrypting.
 */
export async function decryptRange(reader, { key, header, id32, size }, a, b, signal) {
  parseHeader(header, KIND.ORIGINAL);
  const kind = KIND.ORIGINAL;
  const length = Number.isSafeInteger(size) && size >= 0 ? objectLength(kind, size) : -1;
  if (reader.size !== length) throw damaged('The object is not the length its size says.');
  if (!Number.isSafeInteger(a) || !Number.isSafeInteger(b) || a < 0 || b < a || b >= size) throw new ViewerError('bad-answer', 'The range is outside the file.');
  if (b - a + 1 > MAX_RANGE) throw new ViewerError('too-large', 'The range is too large for one read.');
  const c = chunkSize(kind);
  const lastChunk = chunkCount(size, c) - 1;
  const first = Math.floor(a / c);
  const last = Math.floor(b / c);
  const from = chunkStart(kind, first);
  const to = Math.min(length, chunkStart(kind, last) + c + TAG) - 1;
  const sealed = await reader.readRange(from, to - from + 1, signal);
  if (sealed.length !== to - from + 1) throw new ViewerError('bad-answer', 'The range came back another length.');
  const out = new Uint8Array(b - a + 1);
  for (let i = first; i <= last; i++) {
    signal?.throwIfAborted();
    const at = chunkStart(kind, i) - from;
    const end = Math.min(length, chunkStart(kind, i) + c + TAG) - from;
    const plain = await decryptChunk(key, header, id32, i, i === lastChunk, sealed.subarray(at, end));
    const base = i * c;
    out.set(plain.subarray(Math.max(a, base) - base, Math.min(b, base + plain.length - 1) - base + 1), Math.max(a, base) - a);
  }
  return out;
}

/** Chunks a whole read asks for at a time (8 MiB, as the app's photo window). */
const WHOLE_WINDOW = 8;

/**
 * An original's content as a Reader of its own: `{ size, readRange(offset, length), readAll() }`, over `decryptRange` with the same
 * arguments. `readAll` reads it whole, 8 chunks a request; an empty file is no request at all.
 */
export function contentReader(reader, original) {
  const size = original.size;
  const readRange = (offset, length, signal) =>
    length === 0 && Number.isSafeInteger(offset) && offset >= 0 && offset <= size ? Promise.resolve(new Uint8Array(0)) : decryptRange(reader, original, offset, offset + length - 1, signal);
  return {
    size,
    readRange,
    async readAll() {
      const out = new Uint8Array(size);
      const step = WHOLE_WINDOW * chunkSize(KIND.ORIGINAL);
      for (let at = 0; at < size; at += step) out.set(await readRange(at, Math.min(step, size - at)), at);
      return out;
    },
  };
}
