// A whole share, made the way the app makes one, for the tests: originals and thumbnails sealed on node:crypto, a manifest sealed with
// its own S, presigned addresses signed independently of the viewer's code, a fake bucket that verifies them, and (tier 2) a fake
// share service. Nothing here opens a socket; `world.fetch` answers for the viewer, the bucket and the service. Keys are made at run time.

import { createHash, createHmac, randomBytes } from 'node:crypto';

import { FakeS3 } from './fake-s3.mjs';
import { derive, metaPlain, entryJson, seal } from './seal.mjs';

/** The moment every test starts at (the app's fixture time, 29 Dec 2026 10:30:00 UTC). */
export const AT = Date.UTC(2026, 11, 29, 10, 30, 0);
export const VIEWER = 'https://viewer.invalid';

const uri = (s, slash) => [...Buffer.from(s)].map((b) => (/[A-Za-z0-9\-._~]/.test(String.fromCharCode(b)) || (slash && b === 0x2f) ? String.fromCharCode(b) : `%${b.toString(16).toUpperCase().padStart(2, '0')}`)).join('');
export const amz = (ms) => new Date(ms).toISOString().replace(/[-:]|\.\d{3}/g, '');

/** A presigned GET as the app makes it (path style, only `host` signed, an unsigned payload): `https://host/path?...&X-Amz-Signature=...`. */
export function presign({ host, path, region, keyId, secret, at, expires, scheme = 'https' }) {
  const date = amz(at);
  const day = date.slice(0, 8);
  const scope = `${day}/${region}/s3/aws4_request`;
  const query = ['X-Amz-Algorithm=AWS4-HMAC-SHA256', `X-Amz-Credential=${uri(`${keyId}/${scope}`)}`, `X-Amz-Date=${date}`, `X-Amz-Expires=${expires}`, 'X-Amz-SignedHeaders=host'].join('&');
  const canonical = ['GET', uri(path, true), query, `host:${host}`, '', 'host', 'UNSIGNED-PAYLOAD'].join('\n');
  const toSign = `AWS4-HMAC-SHA256\n${date}\n${scope}\n${createHash('sha256').update(canonical).digest('hex')}`;
  let k = createHmac('sha256', `AWS4${secret}`).update(day).digest();
  for (const part of [region, 's3', 'aws4_request']) k = createHmac('sha256', k).update(part).digest();
  return `${scheme}://${host}${uri(path, true)}?${query}&X-Amz-Signature=${createHmac('sha256', k).update(toSign).digest('hex')}`;
}

const b64 = (bytes) => Buffer.from(bytes).toString('base64url');
const idBytes = (hex) => Buffer.from(hex, 'hex');
/** The 32 bytes a manifest's name binds: its 16 bytes then 16 zeros. */
export const shareId32 = (hex) => Buffer.concat([idBytes(hex), Buffer.alloc(16)]);

/**
 * A world: `items` are `{ name, mime, bytes, thumb }` (bytes a Buffer; `thumb` a Buffer or null). Options: `tier`, `host`, `bucket`, `prefix`,
 * `expires` (seconds of a tier 1 address), `endMs`, `title`, `mutate(manifestObject)` and `raw(text)` to change the manifest before it is
 * sealed, `lacking` (ids of objects to leave out of the bucket). Gives the link fragment, the config, the fake bucket and service, and `fetch`.
 */
export function makeWorld({ tier = 1, items, host = 's3.us-west-004.fake.invalid', bucket = 'photos', prefix = 'phone/', expires = 86_400, endMs = AT + expires * 1000, title, mutate, raw, lacking = [] }) {
  const region = 'us-west-004';
  const keyId = `key${randomBytes(6).toString('hex')}`;
  const secret = randomBytes(20).toString('base64url');
  const clock = { ms: AT + 1000 };
  const s3 = new FakeS3({ host, region, bucket, keyId, secret });
  s3.now = () => clock.ms;
  const master = randomBytes(32);
  const shareId = randomBytes(16).toString('hex');
  const s = randomBytes(32);
  const signed = (key, at = AT, life = expires) => presign({ host, path: `/${bucket}/${prefix}${key}`, region, keyId, secret, at, expires: life });

  const made = items.map((it) => {
    const id = randomBytes(32).toString('hex');
    const original = seal(master, 1, idBytes(id), it.bytes, { meta: metaPlain(entryJson(id, it.bytes.length)) });
    const out = { ...it, id, k: derive(master, original.subarray(8, 24), 'gcb1/obj', 1, idBytes(id)) };
    if (!lacking.includes(`o/${id}`)) s3.objects.set(`${prefix}o/${id}`, original);
    if (it.thumb) {
      const t = seal(master, 2, idBytes(id), it.thumb);
      out.tk = derive(master, t.subarray(8, 24), 'gcb1/obj', 2, idBytes(id));
      if (!lacking.includes(`t/${id}`)) s3.objects.set(`${prefix}t/${id}`, t);
    }
    return out;
  });

  const manifest = {
    sv: 1, c: AT, e: endMs, ...(title === undefined ? {} : { title }),
    i: made.map((m) => ({
      id: m.id, n: m.name, m: m.mime, s: m.bytes.length, w: m.w ?? 40, h: m.h ?? 30, dt: AT - 86_400_000, k: b64(m.k), ...(m.tk ? { tk: b64(m.tk) } : {}),
      ...(tier === 1 ? { u: { o: signed(`o/${m.id}`), ...(m.tk ? { th: signed(`t/${m.id}`) } : {}) } } : {}),
    })),
  };
  mutate?.(manifest);
  const text = raw ? raw(JSON.stringify(manifest)) : JSON.stringify(manifest);
  s3.objects.set(`${prefix}s/${shareId}`, seal(s, 5, shareId32(shareId), Buffer.from(text)));

  const service = { live: true, calls: [], ttl: 600, keys: new Set(made.flatMap((m) => [`o/${m.id}`, ...(m.tk ? [`t/${m.id}`] : [])])) };
  const json = (status, body) => new Response(JSON.stringify(body), { status, headers: { 'content-type': 'application/json' } });
  async function serve(url, init) {
    const path = new URL(url).pathname;
    service.calls.push(`${init?.method ?? 'GET'} ${path}`);
    if (!service.live) return json(404, { error: 'gone' });
    if (path === `/api/shares/${shareId}` && (init?.method ?? 'GET') === 'GET') return json(200, { exp: endMs, manifest: signed(`s/${shareId}`, clock.ms, service.ttl) });
    if (path === `/api/shares/${shareId}/urls` && init?.method === 'POST') {
      const { keys } = JSON.parse(init.body);
      service.asked = keys;
      if (keys.length > 60 || !keys.every((k) => service.keys.has(k))) return json(404, { error: 'gone' });
      return json(200, { urls: Object.fromEntries(keys.map((k) => [k, signed(k, clock.ms, service.ttl)])), ttl: service.ttl });
    }
    return json(404, { error: 'not_found' });
  }

  const fragment = tier === 1 ? `1.${b64(s)}.${shareId}.${b64(Buffer.from(signed(`s/${shareId}`)))}` : `2.${b64(s)}.${shareId}`;
  return {
    tier, s3, service, clock, shareId, s, fragment, made, master, signed, host, bucket, prefix, region, keyId, secret,
    config: { host, bucket, prefix },
    origin: VIEWER,
    now: () => clock.ms,
    fetch: (url, init) => (String(url).startsWith(`${VIEWER}/`) ? serve(url, init) : s3.fetch(url, init)),
  };
}
