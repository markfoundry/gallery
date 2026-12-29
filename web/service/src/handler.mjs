import { isOwner, sameSecret } from './auth.mjs';
import { urlSeconds } from './presign.mjs';
import { parseShare, parseUrlKeys } from './validate.mjs';

const HEADERS = { 'cache-control': 'no-store', 'referrer-policy': 'no-referrer', 'x-content-type-options': 'nosniff' };

function reply(status, body) {
  if (body === undefined) return { status, headers: { ...HEADERS }, body: '' };
  return { status, headers: { ...HEADERS, 'content-type': 'application/json; charset=utf-8' }, body: JSON.stringify(body) };
}

// Fixed bodies that never echo input. Unknown, revoked and expired shares all answer `gone`.
const gone = () => reply(404, { error: 'gone' });
const invalid = () => reply(400, { error: 'invalid' });

const SHARE = /^\/api\/shares\/([0-9a-f]{32})$/;
const URLS = /^\/api\/shares\/([0-9a-f]{32})\/urls$/;

const isLive = (share, nowMs) => share !== null && !share.revoked && (share.exp === 0 || nowMs < share.exp);

/**
 * The API. `store` is the share table, `secrets.get()` the cached secrets, `presign(key, nowMs, seconds, credentials)` the URL
 * signer, `now()` the clock in ms, `log(line)` the only output: one line of route, status and duration, nothing else.
 */
export function createHandler({ store, secrets, presign, now, log }) {
  const sign = (s, key, nowMs, seconds) => presign(key, nowMs, seconds, { keyId: s.keyId, secret: s.appKey });

  const routes = [
    { name: 'ping', method: 'GET', re: /^\/api\/ping$/, owner: true, run: async () => reply(200, { ok: true, v: 1 }) },
    {
      name: 'put_share', method: 'PUT', re: SHARE, owner: true,
      async run({ id, body, nowMs }) {
        const share = parseShare(body, id, nowMs);
        if (!share) return invalid();
        return (await store.create({ id, exp: share.exp, keys: share.keys, created: nowMs })) ? reply(201, { ok: true }) : reply(409, { error: 'exists' });
      },
    },
    {
      name: 'delete_share', method: 'DELETE', re: SHARE, owner: true,
      async run({ id }) {
        await store.revoke(id);
        return reply(204);
      },
    },
    {
      name: 'get_share', method: 'GET', re: SHARE,
      async run({ id, nowMs, s }) {
        const share = await store.get(id);
        if (!isLive(share, nowMs)) return gone();
        return reply(200, { exp: share.exp, manifest: sign(s, `s/${id}`, nowMs, urlSeconds(share.exp, nowMs)) });
      },
    },
    {
      name: 'post_urls', method: 'POST', re: URLS,
      async run({ id, body, nowMs, s }) {
        const keys = parseUrlKeys(body);
        if (!keys) return invalid(); // a shape check only: it says nothing about whether the share exists
        const share = await store.get(id);
        if (!isLive(share, nowMs) || !keys.every((k) => share.keys.has(k))) return gone();
        const ttl = urlSeconds(share.exp, nowMs);
        const urls = {};
        for (const k of keys) urls[k] = sign(s, k, nowMs, ttl);
        return reply(200, { urls, ttl });
      },
    },
  ];

  async function dispatch(req, ctx) {
    const s = await secrets.get();
    const headers = {};
    for (const [k, v] of Object.entries(req.headers ?? {})) headers[k.toLowerCase()] = v;
    // Without the origin secret nothing exists: the request did not come through CloudFront.
    if (!sameSecret(headers['x-origin-secret'], s.originSecret)) return reply(404, { error: 'not_found' });
    const path = typeof req.path === 'string' ? req.path : '';
    let pathMatched = false;
    for (const route of routes) {
      const m = route.re.exec(path);
      if (!m) continue;
      pathMatched = true;
      if (route.method !== req.method) continue;
      ctx.route = route.name;
      if (route.owner && !isOwner(headers.authorization, s.ownerHash)) return reply(401, { error: 'unauthorized' });
      return route.run({ id: m[1], body: req.body, nowMs: now(), s });
    }
    return pathMatched ? reply(405, { error: 'method' }) : reply(404, { error: 'not_found' });
  }

  return async function handle(req) {
    const started = now();
    const ctx = { route: 'unknown' };
    let res;
    try {
      res = await dispatch(req, ctx);
    } catch {
      res = reply(500, { error: 'server' }); // the error itself is dropped: its text could hold an id or a URL
    }
    try {
      log(JSON.stringify({ route: ctx.route, status: res.status, ms: Math.max(0, now() - started) }));
    } catch {
      // logging must never fail a request
    }
    return res;
  };
}
