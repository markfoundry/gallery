import { urlSeconds } from './presign.mjs';
import { parseUrlKeys } from './validate.mjs';
import { gone, invalid, reply } from './http.mjs';

const SHARE = /^\/api\/shares\/([0-9a-f]{32})$/;
const URLS = /^\/api\/shares\/([0-9a-f]{32})\/urls$/;

/** Live: not revoked, made after any cancel-all, and not past its end (the clock decides, never the table's TTL sweep). */
const isLive = (share, revokedBefore, nowMs) =>
  share !== null && !share.revoked && share.created > revokedBefore && (share.exp === 0 || nowMs < share.exp);

/**
 * The public function's routes. `store` can only read; `presign(key, nowMs, seconds, credentials)` signs a URL;
 * the secrets are `{ keyId, appKey }`, the read-only B2 key.
 */
export function publicRoutes({ store, presign }) {
  const sign = (s, key, nowMs, seconds) => presign(key, nowMs, seconds, { keyId: s.keyId, secret: s.appKey });
  // Always both reads, so an unknown, a revoked and an expired share cost the same.
  const lookup = (id) => Promise.all([store.get(id), store.revokedBefore()]);

  return [
    {
      name: 'get_share', method: 'GET', re: SHARE,
      async run({ id, nowMs, secrets }) {
        const [share, revokedBefore] = await lookup(id);
        if (!isLive(share, revokedBefore, nowMs)) return gone();
        return reply(200, { exp: share.exp, manifest: sign(secrets, `s/${id}`, nowMs, urlSeconds(share.exp, nowMs)) });
      },
    },
    {
      name: 'post_urls', method: 'POST', re: URLS,
      async run({ id, body, nowMs, secrets }) {
        const keys = parseUrlKeys(body);
        if (!keys) return invalid(); // a shape check only: it says nothing about whether the share exists
        const [share, revokedBefore] = await lookup(id);
        if (!isLive(share, revokedBefore, nowMs) || !keys.every((k) => share.keys.has(k))) return gone();
        const ttl = urlSeconds(share.exp, nowMs);
        const urls = {};
        for (const k of keys) urls[k] = sign(secrets, k, nowMs, ttl);
        return reply(200, { urls, ttl });
      },
    },
  ];
}
