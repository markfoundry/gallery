// The signed bucket client: path style (`https://host/bucket/key`), Signature V4 with the real payload hash, reads only.
// Every request goes to the one host the user typed, carries no cookie, referrer or identifier, and follows no redirect.

import { ViewerError } from './errors.js';
import { readCapped, statusError } from './http.js';
import { rangedGet } from './ranged.js';
import { cancelled } from './signals.js';
import { amzDate, canonicalQuery, EMPTY_SHA256, encodePath, sign } from './sigv4.js';
import { parseListPage } from './xml.js';

/** The most of a listing page that is read (as the app: 8 MiB). */
const MAX_XML = 8 * 2 ** 20;

/**
 * The host of an endpoint typed as `name` or `https://name/`: a DNS name with a dot, no port, path, user, address or `localhost`
 * (the app's BucketEndpoint.host). Null when it cannot be one.
 */
export function endpointHost(text) {
  let t = String(text).trim().toLowerCase();
  if (t.startsWith('https://')) t = t.slice(8);
  else if (t.includes('://')) return null;
  t = t.replace(/\/$/, '');
  if (!t || t.length > 253 || !/^[a-z0-9.-]+$/.test(t)) return null;
  const labels = t.split('.');
  if (labels.length < 2 || labels.some((l) => !l || l.length > 63 || l.startsWith('-') || l.endsWith('-'))) return null;
  if (/^[0-9]+$/.test(labels.at(-1)) || t.endsWith('.localhost')) return null;
  return t;
}

/** A bucket name as S3, R2 and B2 accept it (3 to 63 of `a-z 0-9 . -`, a letter or digit at both ends, no `..`, not an address), or null. */
export function bucketName(text) {
  const t = String(text).trim();
  if (!/^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$/.test(t) || t.includes('..') || /^\d+\.\d+\.\d+\.\d+$/.test(t)) return null;
  return t;
}

/** A signing region (`us-west-004`, `auto`, `eu-central-1`), or null. */
export const regionName = (text) => (/^[a-z0-9-]{2,40}$/.test(String(text).trim()) ? String(text).trim() : null);

/**
 * A read-only client of one bucket and folder. `prefix` is a folder prefix as `prefix.js` makes it; `fetch` and `now` are the
 * platform's unless a test gives its own. Names given to it are relative to the prefix.
 */
export function bucketClient({ endpoint, region, bucket, prefix, keyId, secret, fetch = globalThis.fetch.bind(globalThis), now = Date.now }) {
  const host = endpointHost(endpoint);
  if (!host) throw new ViewerError('endpoint', 'The endpoint must be an https host name.');
  if (!bucketName(bucket)) throw new ViewerError('endpoint', 'The bucket name cannot be used.');
  if (!regionName(region)) throw new ViewerError('endpoint', 'The region cannot be used.');
  let credentials = { keyId: String(keyId), secret: String(secret) };

  async function send(method, key, query, extra, signal) {
    if (!credentials) throw new ViewerError('closed', 'The library was closed.');
    const path = `/${bucket}` + (key === null ? '' : `/${key}`);
    const q = canonicalQuery(query);
    const signed = await sign({ ...credentials, region, method, path, query, headers: { host, ...extra }, payloadSha256: EMPTY_SHA256, amzDate: amzDate(now()) });
    // Signing takes a moment: a library locked in it must not send what it had begun.
    if (!credentials) throw new ViewerError('closed', 'The library was closed.');
    try {
      return await fetch(`https://${host}${encodePath(path)}${q ? `?${q}` : ''}`, {
        method,
        headers: { ...extra, ...signed.headers },
        redirect: 'error',
        credentials: 'omit',
        referrerPolicy: 'no-referrer',
        cache: 'no-store',
        signal,
      });
    } catch {
      if (cancelled(signal)) throw signal.reason;
      // A dropped connection, a redirect (never followed: the signature must not reach another host) or a CORS refusal.
      throw new ViewerError('unreachable', 'Could not reach the bucket.');
    }
  }

  return {
    /** One ListObjectsV2 page under `name`: `{ objects: [{ key, size }], next }`, each key relative to the prefix (one outside it is kept whole). */
    async list(name, maxKeys = 1000, token = null) {
      const query = [['list-type', '2'], ['max-keys', String(maxKeys)], ['prefix', prefix + name]];
      if (token !== null) query.push(['continuation-token', token]);
      const response = await send('GET', null, query, {});
      if (response.status !== 200) throw await statusError(response);
      const page = parseListPage(new TextDecoder().decode(await readCapped(response, MAX_XML)));
      return { objects: page.objects.map((o) => ({ key: o.key.startsWith(prefix) ? o.key.slice(prefix.length) : o.key, size: o.size })), next: page.next };
    },

    /** The bytes of `name`, at most `limit` of them (more is `too-large`), or null when it is not there. */
    async get(name, limit) {
      const response = await send('GET', prefix + name, [], {});
      if (response.status === 200) return readCapped(response, limit);
      const error = await statusError(response);
      if (error.why === 'missing') return null;
      throw error;
    },

    /** A Reader of `name`, whose length is known to be `size` (from authenticated metadata, never from the server). */
    reader(name, size) {
      return {
        size,
        readRange(offset, length, signal) {
          if (!Number.isSafeInteger(offset) || !Number.isSafeInteger(length) || offset < 0 || length < 1 || offset + length > size) {
            return Promise.reject(new ViewerError('bad-answer', 'The range is outside the object.'));
          }
          return rangedGet((extra, s) => send('GET', prefix + name, [], extra, s), offset, offset + length - 1, size, signal);
        },
      };
    },

    /** Forgets the key: every later request is refused. (A string cannot be wiped; this drops the last reference this client holds.) */
    close() {
      credentials = null;
    },
  };
}
