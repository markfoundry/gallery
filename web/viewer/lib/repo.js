// The repository's own objects (docs/CLOUD_BACKUP.md section 2): `repo.json` (a version and an informational check) and the key
// object `k`, which the recovery code opens to the master key. Opening `k` is the only test of the code. A `gcb` of 2 marks a bucket
// that holds tombstones (docs/CLOUD_DELETE.md section 4) and is opened; only a version above 2 refuses this reader, and a damaged
// marker is a warning.

import { utf8 } from './bytes.js';
import { encode } from './b64.js';
import { KIND, NO_ID, openSmall } from './container.js';
import { ViewerError } from './errors.js';
import { hkdf } from './hkdf.js';
import { parseStrict } from './json.js';
import { strictUtf8 } from './text.js';

const subtle = globalThis.crypto.subtle;
const INT_MAX = 2n ** 31n - 1n;
const INT_MIN = -(2n ** 31n);
const LONG_MAX = 2n ** 63n - 1n;
const SAFE = BigInt(Number.MAX_SAFE_INTEGER);

/** The highest `gcb` this reader opens: 1, and 2 for a bucket that something was deleted from. */
export const MARKER_MAX = 2;

/** The marker as a JSON object when its bytes are strict UTF-8 and strict JSON, else null. */
function strictObject(bytes) {
  const text = strictUtf8(bytes);
  const parsed = text === null ? null : parseStrict(text);
  return parsed && parsed.value instanceof Map ? parsed.value : null;
}

/** `{ version, check }` of a strict marker object, or null when its `gcb` is not a whole number (or is below the 32-bit range). */
function repoOf(o) {
  const gcb = o?.get('gcb');
  if (typeof gcb !== 'bigint' || gcb < INT_MIN) return null;
  const check = o.get('check');
  return { version: gcb > INT_MAX ? Number(INT_MAX) : Number(gcb), check: typeof check === 'string' ? check : null };
}

/**
 * What `repo.json` says when it is strict JSON: `{ version, check }` (`check` null when it is not a string). Null when it is not an
 * object with a whole `gcb`: damage, not a newer format. A version past the 32-bit range is a newer one, never damage.
 */
export const parseRepo = (bytes) => repoOf(strictObject(bytes));

// What a marker this reader cannot parse says of its version, in any spelling a lenient writer may have used (quotes, `=`, `=>`, `+`).
const GCB_FIELD = /["']gcb["'][ \t\n\x0B\f\r]*[:=]>?[ \t\n\x0B\f\r]*["']?\+?([0-9]{1,64})/;

function saidByText(bytes) {
  const m = GCB_FIELD.exec(new TextDecoder('utf-8', { ignoreBOM: true }).decode(bytes));
  if (!m) return null;
  const n = BigInt(m[1]);
  return n > INT_MAX ? Number(INT_MAX) : Number(n);
}

/** The version a marker's bytes say: strictly first, then by looking for the field itself; null when they say none. */
export const markerVersion = (bytes) => parseRepo(bytes)?.version ?? saidByText(bytes);

/** A strict marker's raise time `r`: a whole number of 0 to 2^63 - 1, else null ("just raised"). */
function raisedAt(o) {
  const r = o.get('r');
  if (typeof r !== 'bigint' || r < 0n || r > LONG_MAX) return null;
  return r <= SAFE ? Number(r) : r;
}

/**
 * What a marker is to this reader (docs/CLOUD_DELETE.md section 4). `{ verdict: 'newer' }` when it says a version above `MARKER_MAX` in
 * any spelling: the one thing in `repo.json` that refuses a reader. `{ verdict: 'accepted', version, check, r }` for a strict `gcb` of 1
 * or 2 (`r` null for a 1, and for a 2 with no valid raise time). Anything else is `{ verdict: 'damaged', says }`, a warning and never a
 * refusal: `says` is the 1 or 2 its text says (`{"gcb":2.5}` says 2), or null.
 */
export function readMarker(bytes) {
  const o = strictObject(bytes);
  const repo = repoOf(o);
  const says = repo ? repo.version : saidByText(bytes);
  if (says !== null && says > MARKER_MAX) return { verdict: 'newer' };
  if (repo) return repo.version >= 1 ? { verdict: 'accepted', ...repo, r: repo.version === 2 ? raisedAt(o) : null } : { verdict: 'damaged', says: null };
  return { verdict: 'damaged', says: says !== null && says >= 1 ? says : null };
}

/** The check `repo.json` should hold for a code: base64url of HMAC(HKDF(code, "gcb1", "gcb1/check"), "gcb1 key check"). */
export async function checkOf(codeIkm) {
  const raw = await hkdf(codeIkm, utf8('gcb1'), utf8('gcb1/check'));
  try {
    const k = await subtle.importKey('raw', raw, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
    return encode(new Uint8Array(await subtle.sign('HMAC', k, utf8('gcb1 key check'))));
  } finally {
    raw.fill(0);
  }
}

/**
 * The master key `k` wraps (kind 4, id 32 zero bytes, opened with the code's secret): a wrong code fails the tag (`wrong-code`), a
 * plaintext that is not `0x01` and 32 bytes is not ours, and a key of zeros is never used (anyone could open what it sealed).
 */
export async function openKeyObject(codeIkm, bytes) {
  let plain;
  try {
    plain = await openSmall(codeIkm, KIND.KEY, NO_ID, bytes);
  } catch (e) {
    // The header and the length are looked at first: only a tag that fails is a wrong code.
    if (e.detail === 'tag') throw new ViewerError('wrong-code', 'This is not the recovery code of this backup.');
    throw e;
  }
  try {
    if (plain.length !== 33 || plain[0] !== 1) throw new ViewerError('not-ours', 'This folder holds something else.');
    const master = plain.slice(1);
    if (master.every((b) => b === 0)) throw new ViewerError('unusable', 'This backup cannot be used.');
    return master;
  } finally {
    plain.fill(0);
  }
}
