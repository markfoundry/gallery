// A reader of one object through presigned addresses (docs/WEB_SHARING.md section 4): ranged `GET`s with the exact `206` rules of
// `ranged.js`, and an address renewed before it ends. An address ends at its own `X-Amz-Date` plus `X-Amz-Expires`; a network error
// near that time is read as the end, because a provider may send no CORS headers on an error answer and the page then sees only a
// broken request. Where an address cannot be renewed (tier 1) its end is the link's end and the answer is `gone`.

import { ViewerError } from './errors.js';
import { readCapped, statusError } from './http.js';
import { rangedGet } from './ranged.js';

/** How long before its end an address is renewed, and how near the end a network error counts as the end. */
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

/**
 * One object behind presigned addresses. `getUrl(fresh)` gives the address to use (`fresh` true asks for a new one: tier 2 asks the
 * service, tier 1 has none and throws `gone`). Gives `get(limit)`, the whole body to a cap (null when the object is not there), and
 * `reader(size)`, a Reader (`{ size, readRange }`) whose length is the authenticated `size`, never a server's.
 */
export function presignedObject({ getUrl, fetch = globalThis.fetch.bind(globalThis), now = Date.now }) {
  const nearEnd = (url) => {
    const end = urlEnd(url);
    return end !== null && end - now() < RENEW_MARGIN_MS;
  };
  const ended = (url) => {
    const end = urlEnd(url);
    return end !== null && now() >= end;
  };

  // The address to use: a new one when it is near its end, and the old one when no new one can be had and it still works.
  async function current() {
    const url = await getUrl(false);
    if (!nearEnd(url)) return url;
    try {
      return await getUrl(true);
    } catch (e) {
      if (ended(url)) throw e.why === 'gone' ? e : gone();
      return url;
    }
  }

  async function once(url, headers) {
    try {
      return await fetch(url, { method: 'GET', headers, redirect: 'error', credentials: 'omit', referrerPolicy: 'no-referrer', cache: 'no-store' });
    } catch {
      return null;
    }
  }

  async function send(headers) {
    let url = await current();
    let response = await once(url, headers);
    if (response === null ? nearEnd(url) : response.status === 403 && ended(url)) {
      // The end of the address, not a fault: ask for a new one once (tier 1 has none, and that is `gone`).
      response?.body?.cancel().catch(() => {});
      url = await getUrl(true);
      response = await once(url, headers);
    }
    if (response === null) throw new ViewerError('unreachable', 'Could not reach the bucket.');
    return response;
  }

  return {
    async get(limit) {
      const response = await send({});
      if (response.status === 200) return readCapped(response, limit);
      const error = await statusError(response);
      if (error.why === 'missing') return null;
      throw error;
    },

    reader(size) {
      return {
        size,
        readRange(offset, length) {
          if (!Number.isSafeInteger(offset) || !Number.isSafeInteger(length) || offset < 0 || length < 1 || offset + length > size) {
            return Promise.reject(new ViewerError('bad-answer', 'The range is outside the object.'));
          }
          return rangedGet(send, offset, offset + length - 1, size);
        },
      };
    },
  };
}
