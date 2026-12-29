// What the service worker answers a media request with (docs/WEB_SHARING.md section 5), as pure functions: the worker is glue that
// asks the page for bytes. The worker never holds a key and never answers from a cache. Every response, errors included, is locked:
// `Content-Security-Policy: default-src 'none'; sandbox`, `nosniff`, `no-store`, and a type from the allow-list only.

import { typeClass } from './types.js';

/** The path the worker answers. */
export const MEDIA_PATH = '/_m/';
/** The chunk of a sealed original (1 MiB, as `container.js`): every read asked of the page lies inside one, so no chunk is fetched twice. */
export const CHUNK = 2 ** 20;
/** The most one inline answer holds, counting from the start of the chunk it begins in (4 chunks): the media element asks again for what follows. */
export const WINDOW = 4 * CHUNK;
/** How many reads are asked of the page beyond what the browser has taken (a slow reader holds back the download). */
export const READ_AHEAD = 2;
const TOKEN = /^[A-Za-z0-9_-]{22,64}$/;
/** The longest file name used in a `Content-Disposition`. */
const MAX_NAME = 1024;

/** The token of a request path (`/_m/<token>`), or null when it is not one. */
export function tokenOf(pathname) {
  return pathname.startsWith(MEDIA_PATH) && TOKEN.test(pathname.slice(MEDIA_PATH.length)) ? pathname.slice(MEDIA_PATH.length) : null;
}

/**
 * The bytes a `Range` header asks for in an object of `size`: `{ from, to }` (inclusive, `to` cut to the end), `null` for no header, and
 * `'unsatisfiable'` for anything this worker does not serve: another unit, several ranges, a start past the end, an end before the
 * start, a number past what a script counts exactly, or any range of an empty object.
 */
export function parseRange(header, size) {
  if (header === null || header === undefined || header === '') return null;
  const m = /^bytes=([0-9]{1,15})?-([0-9]{1,15})?$/.exec(header.replace(/^[ \t]+|[ \t]+$/g, ''));
  if (!m || (m[1] === undefined && m[2] === undefined) || size === 0) return 'unsatisfiable';
  if (m[1] === undefined) {
    const n = Number(m[2]);
    return n === 0 ? 'unsatisfiable' : { from: Math.max(0, size - n), to: size - 1 };
  }
  const from = Number(m[1]);
  const to = m[2] === undefined ? size - 1 : Math.min(Number(m[2]), size - 1);
  return from >= size || (m[2] !== undefined && Number(m[2]) < from) ? 'unsatisfiable' : { from, to };
}

/**
 * `Content-Disposition` for a file name as RFC 6266 gives it (`attachment; filename*=UTF-8''...`, RFC 5987 escaping, so no quote or
 * header break is possible), or null when the name holds a CR or LF or cannot be encoded.
 */
export function attachment(name) {
  if (/[\r\n]/.test(name) || name.length > MAX_NAME) return null;
  try {
    const safe = encodeURIComponent(name === '' ? 'download' : name).replace(/['()*]/g, (c) => `%${c.charCodeAt(0).toString(16).toUpperCase()}`);
    return `attachment; filename*=UTF-8''${safe}`;
  } catch {
    return null;
  }
}

/**
 * How long the page may take to answer a read of `bytes`: 15 s and 1 s more for every 32 KiB, so a one-chunk read has about 47 s (a link
 * of about 0.2 Mbit/s) and a slow link is not turned into an error that a bigger read would have been.
 */
export const askTimeout = (bytes) => 15_000 + Math.ceil(bytes / 32_768) * 1000;

/** The headers every `/_m/` answer carries; `extra` adds the ones that depend on the answer. */
export function lockedHeaders(extra = {}) {
  return { 'content-security-policy': "default-src 'none'; sandbox", 'x-content-type-options': 'nosniff', 'cache-control': 'no-store', 'referrer-policy': 'no-referrer', 'cross-origin-resource-policy': 'same-origin', ...extra };
}

const refuse = (status, extra) => new Response(null, { status, headers: lockedHeaders(extra) });

/** The last byte of the read that begins at `at`: the end of its chunk, or `to`. */
const windowEnd = (at, to) => Math.min(to, (Math.floor(at / CHUNK) + 1) * CHUNK - 1);

/**
 * The rest of an answer, `at` to `to`, one chunk a read, with at most READ_AHEAD reads asked and not yet taken by the browser (a browser
 * that stops reading stops the reads after those). A read that fails or is short errors the stream (never a clean end), and a stream that
 * is cancelled or fails aborts `control`, which the reads carry to the page so it stops fetching and decrypting.
 */
function streamOf(read, first, at, to, control) {
  const flight = [];
  let next = at;
  const ahead = () => {
    while (flight.length < READ_AHEAD && next <= to) {
      const end = windowEnd(next, to);
      const bytes = Promise.resolve(read(next, end, control.signal));
      bytes.catch(() => {});
      flight.push({ bytes, length: end - next + 1 });
      next = end + 1;
    }
  };
  return new ReadableStream({
    start(controller) {
      controller.enqueue(first);
      ahead();
    },
    async pull(controller) {
      try {
        ahead();
        const head = flight.shift();
        const got = await head.bytes;
        if (got.length !== head.length) throw new Error('short');
        controller.enqueue(got);
        if (flight.length === 0 && next > to) controller.close();
        else ahead();
      } catch (e) {
        control.abort(e);
        controller.error(e);
      }
    },
    cancel: (reason) => control.abort(reason),
  }, { highWaterMark: 0 });
}

/**
 * The answer to a request for an object `{ size, mime, name }`: `rangeHeader` is the request's, `download` whether it was asked for as a
 * file, `read(from, to, signal)` gives the plaintext bytes `from` to `to` (inclusive, within one chunk) or fails, and `signal` (the
 * request's own, optional) ends reads that are still going. Inline answers are bounded windows (`206` with `Content-Range` and the window's
 * own `Content-Length`: Safari asks `bytes=0-1`, Chrome `bytes=0-`); a download is the whole range, with `Content-Length` set, so a cut file
 * reads as failed. The first bytes (at most one chunk) are read before the answer is made, so a page that cannot give them is a `502`.
 * A type outside the allow-list is always an attachment of `application/octet-stream`.
 */
export async function mediaResponse({ method = 'GET', rangeHeader = null, meta, download = false, read, signal }) {
  if (method !== 'GET' && method !== 'HEAD') return refuse(405, { allow: 'GET, HEAD' });
  const { size, mime, name } = meta;
  const shown = typeClass(mime) !== 'other';
  const disposition = download || !shown ? attachment(name) : 'inline';
  if (disposition === null) return refuse(400);
  const range = parseRange(rangeHeader, size);
  if (range === 'unsatisfiable') return refuse(416, { 'content-range': `bytes */${size}`, 'accept-ranges': 'bytes' });
  const whole = range === null;
  const from = whole ? 0 : range.from;
  let to = whole ? size - 1 : range.to;
  // An inline answer ends where a chunk ends, so the next window (the browser asks from where this one ended) never starts inside a chunk this one read.
  if (!download && !whole) to = Math.min(to, (Math.floor(from / CHUNK) + WINDOW / CHUNK) * CHUNK - 1);
  const headers = lockedHeaders({
    'content-type': shown ? mime : 'application/octet-stream', 'content-disposition': disposition, 'accept-ranges': 'bytes', 'content-length': String(size === 0 ? 0 : to - from + 1),
    ...(whole ? {} : { 'content-range': `bytes ${from}-${to}/${size}` }),
  });
  const status = whole ? 200 : 206;
  if (method === 'HEAD' || size === 0) return new Response(null, { status, headers });
  const control = new AbortController();
  signal?.addEventListener('abort', () => control.abort(signal.reason), { once: true });
  const end = windowEnd(from, to);
  let first;
  try {
    first = await read(from, end, control.signal);
  } catch {
    control.abort();
    return refuse(502);
  }
  if (first.length !== end - from + 1) {
    control.abort();
    return refuse(502);
  }
  return new Response(end === to ? first : streamOf(read, first, end + 1, to, control), { status, headers });
}
