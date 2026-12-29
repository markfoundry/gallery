// The S3 calls of the check, each signed here and sent through one transport, with the rules no check can step around:
// the exact endpoint of the env file only; every object name under the one check prefix; at the bucket level only reads of
// that prefix (and the one root listing of check 1); at most 12 MiB uploaded in a run. It keeps a ledger of every version
// and upload it made, so the cleanup can remove them even when a listing is refused; a 500 or 503 is tried once more.

import { performance } from 'node:perf_hooks';

import { GuardError, Stopped } from './errors.mjs';
import { first } from './xml.mjs';
import { amzDate, canonicalQuery, presign, sha256Hex, signHeaders, uriEncode } from './sigv4.mjs';
import { allowedUrl } from './transport.mjs';

/** The upload budget of one run. */
export const MAX_UPLOAD = 12 * 1024 * 1024;

/** What a check prefix looks like; anything else is never used for a write or a delete. */
export const PREFIX_RULE = /^check-[0-9a-f]{12}\/$/;

/** True when `key` is a name under `prefix` that no address can move out of it (no `.` or `..` segment, no empty one). */
export const insidePrefix = (prefix, key) =>
  typeof key === 'string' && key.startsWith(prefix) && key.length > prefix.length && !key.slice(prefix.length).split('/').some((s) => s === '' || s === '.' || s === '..');

/** Waits `ms`, or rejects with Stopped when `signal` aborts first. */
export function realSleep(ms, signal) {
  return new Promise((resolve, reject) => {
    const t = setTimeout(resolve, ms);
    signal?.addEventListener('abort', () => {
      clearTimeout(t);
      reject(new Stopped('stopped'));
    }, { once: true });
  });
}

/** An empty ledger: the versions (and delete markers) and the multipart uploads a run made, each `{ key, id }`. */
export const newLedger = () => ({ versions: new Map(), uploads: new Map() });

/**
 * A client for `env` that may touch only `prefix`. `transport` sends, `now()` is the signing clock (ms), `signal` stops it,
 * `sleep(ms, signal)` waits before the one retry, `ledger` is shared by a run's clients. Each call answers
 * `{ status, headers, body, ms, date, retried }`, `date` being the wall-clock midpoint of the call.
 */
export function makeClient({ env, prefix, transport, now = Date.now, signal = null, sleep = realSleep, ledger = newLedger() }) {
  if (!PREFIX_RULE.test(prefix)) throw new GuardError('refused: a prefix that is not check-<12 hex>/');
  let uploaded = 0;

  const guard = ({ method, key, query, rootRead }) => {
    if (key !== null) {
      if (!insidePrefix(prefix, key)) throw new GuardError('refused: a name outside the check prefix');
      return;
    }
    if (method !== 'GET') throw new GuardError('refused: a bucket-level write');
    const q = new Map(query);
    if (rootRead && q.get('list-type') === '2' && q.get('max-keys') === '1' && !q.has('prefix')) return;
    if (q.get('prefix') !== prefix) throw new GuardError('refused: a bucket-level read of another prefix');
  };

  /**
   * Sends to an address of this endpoint as it is (signed or presigned already); a 3xx is answered as it came. A 500 or 503
   * is sent once more after its Retry-After (at most 5 s, 1 s without one), within the same budget.
   */
  async function send({ method = 'GET', url, headers = {}, body = null }) {
    if (allowedUrl(url).hostname !== env.endpoint) throw new GuardError('refused: not the endpoint of the env file');
    const sent = body ? { ...headers, 'content-length': String(body.length) } : headers;
    for (let attempt = 0; ; attempt++) {
      if (signal?.aborted) throw new Stopped('stopped');
      if (body) {
        if (uploaded + body.length > MAX_UPLOAD) throw new GuardError('refused: the upload budget of 12 MiB would be passed');
        uploaded += body.length;
      }
      const [t0, w0] = [performance.now(), now()];
      const r = await transport({ method, url, headers: sent, body, signal });
      if (signal?.aborted) throw new Stopped('stopped');
      if (attempt === 0 && (r.status === 500 || r.status === 503)) {
        await sleep(Math.min(5, Math.max(0, Number(r.headers['retry-after']) || 1)) * 1000, signal);
        continue;
      }
      return { ...r, ms: Math.round(performance.now() - t0), date: (w0 + now()) / 2, retried: attempt > 0 };
    }
  }

  /**
   * Notes what a write made (the version id of a PUT, a completed upload or a delete marker, the id of a begun upload) and
   * forgets what is gone (a version or upload deleted, or answered 404; an upload completed).
   */
  function remember(method, key, query, r) {
    if (key === null) return;
    const q = new Map(query);
    const at = (id) => `${key}\n${id}`;
    if (method === 'DELETE' && (q.has('versionId') || q.has('uploadId'))) {
      if (r.status < 300 || r.status === 404) (q.has('uploadId') ? ledger.uploads : ledger.versions).delete(at(q.get('uploadId') ?? q.get('versionId')));
      return;
    }
    if (r.status >= 300) return;
    if (method === 'POST' && q.has('uploadId')) ledger.uploads.delete(at(q.get('uploadId')));
    const vid = r.headers['x-amz-version-id'];
    const made = (method === 'PUT' && !q.has('partNumber')) || (method === 'POST' && q.has('uploadId')) || (method === 'DELETE' && !q.has('versionId') && !q.has('uploadId'));
    if (vid && made) ledger.versions.set(at(vid), { key, id: vid });
    const upload = method === 'POST' && q.has('uploads') ? first(r.body, 'UploadId') : null;
    if (upload) ledger.uploads.set(at(upload), { key, id: upload });
  }

  /**
   * One header-signed call (`auth: 'none'` sends it unsigned, as a preflight is). `headers` are signed, `unsigned` are not
   * (Origin, as a browser adds it). `payloadHash` overrides the body's own (check 3 lies with it on purpose).
   */
  async function request({ method, key = null, query = [], headers = {}, unsigned = {}, body = null, payloadHash, auth = 'header', rootRead = false }) {
    guard({ method, key, query, rootRead });
    const path = key === null ? `/${env.bucket}` : `/${env.bucket}/${key}`;
    const qs = canonicalQuery(query);
    const url = `https://${env.endpoint}${uriEncode(path, true)}${qs ? `?${qs}` : ''}`;
    const base = { host: env.endpoint, ...headers };
    const signed = auth === 'none' ? base : signHeaders({ keyId: env.keyId, secret: env.secret, region: env.region, method, path, query, headers: base, payloadHash: payloadHash ?? sha256Hex(body ?? ''), date: amzDate(now()) }).headers;
    const r = await send({ method, url, headers: { ...signed, ...unsigned }, body });
    remember(method, key, query, r);
    return r;
  }

  /** A presigned GET address of `key` living `expires` seconds, signed by `keys` (the env's own by default). */
  function presignedUrl(key, expires, keys = env) {
    guard({ method: 'GET', key, query: [] });
    return presign({ keyId: keys.keyId, secret: keys.secret, region: env.region, host: env.endpoint, path: `/${env.bucket}/${key}`, expires, date: amzDate(now()) }).url;
  }

  return { request, send, presignedUrl, prefix, ledger, uploaded: () => uploaded };
}
