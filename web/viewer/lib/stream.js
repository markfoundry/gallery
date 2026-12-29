// What the service worker answers a media request with (docs/WEB_SHARING.md section 5), as pure functions: the worker is glue that
// asks the page for bytes. The worker never holds a key and never answers from a cache. Every response, errors included, is locked:
// `Content-Security-Policy: default-src 'none'; sandbox`, `nosniff`, `no-store`, and a type from the allow-list only.

import { typeClass } from './manifest.js';

/** The path the worker answers, and the longest window one inline answer holds (4 MiB, a few chunks). */
export const MEDIA_PATH = '/_m/';
export const WINDOW = 4 * 2 ** 20;
/** How much of a download is asked of the page in one read (a run of whole chunks, 8 MiB). */
const PULL = 8 * 2 ** 20;
const TOKEN = /^[A-Za-z0-9_-]{22,64}$/;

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
  if (/[\r\n]/.test(name)) return null;
  try {
    const safe = encodeURIComponent(name === '' ? 'download' : name).replace(/['()*]/g, (c) => `%${c.charCodeAt(0).toString(16).toUpperCase()}`);
    return `attachment; filename*=UTF-8''${safe}`;
  } catch {
    return null;
  }
}

/** The headers every `/_m/` answer carries; `extra` adds the ones that depend on the answer. */
export function lockedHeaders(extra = {}) {
  return { 'content-security-policy': "default-src 'none'; sandbox", 'x-content-type-options': 'nosniff', 'cache-control': 'no-store', 'referrer-policy': 'no-referrer', 'cross-origin-resource-policy': 'same-origin', ...extra };
}

const refuse = (status, extra) => new Response(null, { status, headers: lockedHeaders(extra) });

/** A body that asks `read(from, to)` for the next window only when the reader wants it; a read that fails errors the stream (never a clean end). */
function streamOf(read, first, from, to) {
  let at = from + first.length;
  let sent = false;
  return new ReadableStream({
    async pull(controller) {
      try {
        if (!sent) {
          sent = true;
          controller.enqueue(first);
        } else if (at <= to) {
          const bytes = await read(at, Math.min(to, at + PULL - 1));
          if (bytes.length !== Math.min(to, at + PULL - 1) - at + 1) throw new Error('short');
          at += bytes.length;
          controller.enqueue(bytes);
        }
        if (at > to) controller.close();
      } catch (e) {
        controller.error(e);
      }
    },
  });
}

/**
 * The answer to a request for an object `{ size, mime, name }`: `rangeHeader` is the request's, `download` whether it was asked for as a
 * file, `read(from, to)` gives the plaintext bytes `from` to `to` (inclusive) or fails. Inline answers are bounded windows (`206` with
 * `Content-Range` and the window's own `Content-Length`: Safari asks `bytes=0-1`, Chrome `bytes=0-`); a download is the whole range, streamed, with
 * `Content-Length` set, so a cut file reads as failed. A type outside the allow-list is always an attachment of `application/octet-stream`.
 */
export async function mediaResponse({ method = 'GET', rangeHeader = null, meta, download = false, read }) {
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
  if (!download && !whole) to = Math.min(to, from + WINDOW - 1);
  const headers = lockedHeaders({
    'content-type': shown ? mime : 'application/octet-stream', 'content-disposition': disposition, 'accept-ranges': 'bytes', 'content-length': String(size === 0 ? 0 : to - from + 1),
    ...(whole ? {} : { 'content-range': `bytes ${from}-${to}/${size}` }),
  });
  const status = whole ? 200 : 206;
  if (method === 'HEAD' || size === 0) return new Response(null, { status, headers });
  let first;
  try {
    first = await read(from, Math.min(to, from + (download || whole ? PULL : WINDOW) - 1));
  } catch {
    return refuse(502);
  }
  const wanted = Math.min(to, from + (download || whole ? PULL : WINDOW) - 1) - from + 1;
  if (first.length !== wanted) return refuse(502);
  return new Response(first.length === to - from + 1 ? first : streamOf(read, first, from, to), { status, headers });
}
