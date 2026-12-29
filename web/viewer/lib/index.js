// Reading the bucket's index (docs/CLOUD_BACKUP.md section 5, the app's LibraryIndex): list `x/`, fetch the segments, open each
// with its own name bound in, merge. Bounded whatever the bucket sends; nothing is skipped without being counted.

import { concat } from './bytes.js';
import { KIND, openSmall, plainLength } from './container.js';
import { parseSegment } from './entry.js';
import { fromHex } from './hex.js';
import { mergeSegments } from './merge.js';

const X = 'x/';
const LIST_PAGE = 1000;
/** The most segments a list is read with (a backup writes about one a run): past it the list is not whole. */
export const MAX_SEGMENTS = 10_000;
const MAX_LISTED = 2 * MAX_SEGMENTS;
const MAX_LIST_PAGES = 1000;
const MAX_TOKEN = 1024;
/** The largest sealed segment fetched (256 entries are about 80 KB). */
export const MAX_SEGMENT = 4 * 2 ** 20;
const LANES = 4;

/** What a segment's key and authentication bind: its 16 name bytes, then 16 zero bytes; null when the name is not 32 lower-case hex. */
export function segmentId(name) {
  const raw = name.length === 32 ? fromHex(name) : null;
  return raw ? concat(raw, new Uint8Array(16)) : null;
}

/**
 * The segments under `x/` in the order the bucket lists them: `{ names: [{ name, size }], strays, cut }`. A stray (a name that is not
 * 32 lower-case hex) is counted and never fetched. `cut`: the listing was not read to its end (too many, a page past 1,000, a token
 * given before or too long), so the list is not whole.
 */
export async function listSegments(client) {
  const names = [];
  const tokens = new Set();
  let strays = 0;
  let cut = false;
  let token = null;
  let pages = 0;
  let listed = 0;
  do {
    const page = await client.list(X, LIST_PAGE, token);
    if (page.objects.length > LIST_PAGE) cut = true;
    for (const o of page.objects.slice(0, LIST_PAGE)) {
      const name = o.key.startsWith(X) ? o.key.slice(X.length) : '';
      if (!segmentId(name)) strays++;
      else if (names.length < MAX_SEGMENTS) names.push({ name, size: o.size });
      else return { names, strays, cut: true };
    }
    listed += Math.min(page.objects.length, LIST_PAGE);
    token = page.next;
    if (token !== null && (token.length > MAX_TOKEN || ++pages >= MAX_LIST_PAGES || listed >= MAX_LISTED || tokens.has(token))) {
      cut = true;
      token = null;
    }
    if (token !== null) tokens.add(token);
  } while (token !== null);
  return { names, strays, cut };
}

/**
 * The plaintext of one segment, or null when it cannot be read: a size no sealed segment has (not fetched), gone, bigger than a
 * segment can be, another length than listed, or not opening under its own name. A refusal or a bucket that does not answer throws.
 */
async function plainOf(client, ikm, name, size) {
  if (size > MAX_SEGMENT || plainLength(KIND.INDEX, size) < 0) return null;
  let bytes;
  try {
    bytes = await client.get(X + name, MAX_SEGMENT);
  } catch (e) {
    if (e.why === 'too-large') return null;
    throw e;
  }
  if (bytes === null || bytes.length !== size) return null;
  try {
    return await openSmall(ikm, KIND.INDEX, segmentId(name), bytes);
  } catch (e) {
    if (e.why === 'damaged') return null;
    throw e;
  }
}

/** The whole index: `{ entries, stats, cut }` as `mergeSegments` gives them, segments fetched four at a time and merged in listed order. */
export async function readIndex(client, ikm) {
  const { names, strays, cut } = await listSegments(client);
  const sizes = new Map(names.map((n) => [n.name, n.size]));
  const queue = [...sizes.keys()];
  const parsed = new Map();
  let failed = null;
  async function lane() {
    while (queue.length > 0 && failed === null) {
      const name = queue.shift();
      try {
        const plain = await plainOf(client, ikm, name, sizes.get(name));
        parsed.set(name, plain === null ? null : parseSegment(plain));
      } catch (e) {
        failed ??= e;
      }
    }
  }
  await Promise.all(Array.from({ length: LANES }, lane));
  if (failed !== null) throw failed;
  const merged = mergeSegments(names.map((n) => parsed.get(n.name)), strays);
  return { ...merged, cut };
}
