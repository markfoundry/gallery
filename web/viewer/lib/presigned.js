// A reader of one object through presigned addresses (docs/WEB_SHARING.md section 4): ranged `GET`s with the exact `206` rules of
// `ranged.js`, and an address renewed where it can be. The visitor's clock never stops a request: the bucket decides, and the clock only
// helps read a failure. A refused answer (401 or 403) is the end of an address: tier 2 asks the service for a new one once and tries again,
// tier 1 has none and says `gone`. A request that never got an answer is read as the end only near it: tier 2 measures that from the
// service's own `ttl` on a monotonic timer, tier 1 from the link's own end, and otherwise it is plainly unreachable (an offline visitor is not
// told the link ended). A provider may send no CORS headers on its error answer, which the page sees as a broken request.

import { ViewerError } from './errors.js';
import { readCapped, statusError } from './http.js';
import { rangedGet } from './ranged.js';
import { cancelled, limited } from './signals.js';

/** How long before its end an address is renewed (tier 2), in milliseconds. */
export const RENEW_MARGIN_MS = 60_000;

/** The time of an `X-Amz-Date` (`yyyyMMddTHHmmssZ`) in milliseconds, or null when it is not one. */
export function amzDateMs(text) {
  const m = /^(\d{4})(\d{2})(\d{2})T(\d{2})(\d{2})(\d{2})Z$/.exec(text);
  if (!m) return null;
  const [y, mo, d, h, mi, s] = m.slice(1).map(Number);
  const ms = Date.UTC(y, mo - 1, d, h, mi, s);
  return new Date(ms).toISOString().startsWith(`${m[1]}-${m[2]}-${m[3]}T${m[4]}:${m[5]}:${m[6]}`) ? ms : null;
}

/** When a presigned address ends, in milliseconds, from its own query; null when it does not say. */
export function urlEnd(url) {
  let q;
  try {
    q = new URL(url).searchParams;
  } catch {
    return null;
  }
  const start = amzDateMs(q.get('X-Amz-Date') ?? '');
  const life = /^[0-9]{1,7}$/.test(q.get('X-Amz-Expires') ?? '') ? Number(q.get('X-Amz-Expires')) : null;
  return start === null || life === null ? null : start + life * 1000;
}

const gone = () => new ViewerError('gone', 'This link has ended or was cancelled.');
const refusedStatus = (r) => r.status === 401 || r.status === 403;
const lost = (e) => (e.why === 'no-bucket' ? gone() : e);

/**
 * One object behind presigned addresses. `getUrl(fresh)` gives `{ url, expires }`: the address to use and when it ends on the monotonic
 * timer `tick` (null when that is not known: tier 1). `getUrl(true)` asks for a new one (tier 2 asks the service; tier 1 has none and throws
 * `gone`). `now` is the visitor's clock, used only to read a failure of tier 1. Gives `get(limit)`, the whole body to a cap (null when the
 * object is not there), and `reader(size)`, a Reader (`{ size, readRange(offset, length, signal) }`) whose length is the authenticated `size`.
 */
export function presignedObject({ getUrl, fetch = globalThis.fetch.bind(globalThis), now = Date.now, tick = () => globalThis.performance.now() }) {
  const near = (a) => a.expires !== null && tick() > a.expires - RENEW_MARGIN_MS;
  const endedByDate = (a) => {
    const end = urlEnd(a.url);
    return end !== null && now() >= end;
  };

  // The address to use: a new one when it is near its end, and the old one when no new one can be had and it has not yet ended.
  async function current() {
    const a = await getUrl(false);
    if (!near(a)) return a;
    try {
      return await getUrl(true);
    } catch (e) {
      if (a.expires !== null && tick() >= a.expires) throw e;
      return a;
    }
  }

  async function once(a, headers, signal) {
    try {
      return await fetch(a.url, { method: 'GET', headers, redirect: 'error', credentials: 'omit', referrerPolicy: 'no-referrer', cache: 'no-store', signal });
    } catch {
      if (cancelled(signal)) throw signal.reason;
      return null;
    }
  }

  async function send(headers, signal) {
    let a = await current();
    let response = await once(a, headers, signal);
    if (response !== null && !refusedStatus(response)) return response;
    // A refusal is the end of the address; a request that got no answer is its end only near it. Otherwise it is only unreachable.
    if (response === null && !(a.expires !== null ? near(a) : endedByDate(a))) throw new ViewerError('unreachable', 'Could not reach the bucket.');
    response?.body?.cancel().catch(() => {});
    a = await getUrl(true);
    response = await once(a, headers, signal);
    if (response === null) throw new ViewerError('unreachable', 'Could not reach the bucket.');
    if (refusedStatus(response)) {
      response.body?.cancel().catch(() => {});
      throw gone();
    }
    return response;
  }

  return {
    async get(limit, timeoutMs = 30_000) {
      try {
        const response = await send({}, limited(timeoutMs));
        if (response.status === 200) return await readCapped(response, limit);
        const error = await statusError(response);
        if (error.why === 'missing') return null;
        throw error;
      } catch (e) {
        throw lost(e);
      }
    },

    reader(size) {
      return {
        size,
        readRange(offset, length, signal) {
          if (!Number.isSafeInteger(offset) || !Number.isSafeInteger(length) || offset < 0 || length < 1 || offset + length > size) {
            return Promise.reject(new ViewerError('bad-answer', 'The range is outside the object.'));
          }
          return rangedGet(send, offset, offset + length - 1, size, signal).catch((e) => {
            throw lost(e);
          });
        },
      };
    },
  };
}
