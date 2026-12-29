// The share service's public calls (docs/WEB_SHARING.md section 6, tier 2): `GET /api/shares/<id>` for the manifest's address and
// `POST /api/shares/<id>/urls` for the addresses of up to 60 objects. The service never sees a key. Its one answer for an unknown, a
// cancelled and an ended share is `404`, and every `404` here is the same `gone`, so nothing is learned from which it was.

import { ViewerError } from './errors.js';
import { readCapped } from './http.js';
import { parseStrict } from './json.js';
import { limited } from './signals.js';
import { strictUtf8 } from './text.js';

/** The most keys one `urls` call asks for. */
export const MAX_URL_KEYS = 60;
const MAX_ANSWER = 2 ** 20;
const KEY = /^(o|t)\/[0-9a-f]{64}$/;

const odd = () => new ViewerError('bad-answer', 'The share service gave an answer that cannot be used.');

/**
 * A client of the service at `origin` (the viewer's own origin, as the calls go through the same host). `fetch` is the platform's
 * unless a test gives its own. `info(id)` gives `{ exp, manifest }` and `urls(id, keys)` gives `{ urls, ttl }`; a `404` is `gone`, a
 * service that does not answer (or not within `timeoutMs`) is `unreachable`, and an answer that is not the shape is `bad-answer`.
 */
export function serviceClient({ origin, fetch = globalThis.fetch.bind(globalThis), timeoutMs = 15_000 }) {
  async function call(path, init) {
    let response;
    try {
      response = await fetch(`${origin}/api/shares/${path}`, { ...init, redirect: 'error', credentials: 'omit', referrerPolicy: 'no-referrer', cache: 'no-store', signal: limited(timeoutMs) });
    } catch {
      throw new ViewerError('unreachable', 'Could not reach the share service.');
    }
    if (response.status === 404) {
      response.body?.cancel().catch(() => {});
      throw new ViewerError('gone', 'This link has ended or was cancelled.');
    }
    if (response.status !== 200) {
      response.body?.cancel().catch(() => {});
      throw new ViewerError(response.status >= 500 || response.status === 429 ? 'unreachable' : 'bad-answer', 'The share service did not answer now.');
    }
    const text = strictUtf8(await readCapped(response, MAX_ANSWER));
    const parsed = text === null ? null : parseStrict(text);
    if (!(parsed?.value instanceof Map)) throw odd();
    return parsed.value;
  }

  return {
    async info(id) {
      const answer = await call(id, { method: 'GET' });
      const exp = answer.get('exp');
      const manifest = answer.get('manifest');
      if (typeof exp !== 'bigint' || exp < 0n || typeof manifest !== 'string') throw odd();
      return { exp: Number(exp), manifest };
    },

    async urls(id, keys) {
      if (keys.length < 1 || keys.length > MAX_URL_KEYS || new Set(keys).size !== keys.length || !keys.every((k) => KEY.test(k))) {
        throw new ViewerError('bad-answer', 'Too many or wrong objects were asked for.');
      }
      const answer = await call(`${id}/urls`, { method: 'POST', headers: { 'content-type': 'application/json' }, body: JSON.stringify({ keys }) });
      const urls = answer.get('urls');
      const ttl = answer.get('ttl');
      if (!(urls instanceof Map) || typeof ttl !== 'bigint' || ttl < 1n) throw odd();
      const out = {};
      for (const k of keys) {
        if (typeof urls.get(k) !== 'string') throw odd();
        out[k] = urls.get(k);
      }
      return { urls: out, ttl: Number(ttl) };
    },
  };
}
