import { isOwner } from './auth.mjs';
import { parseShare } from './validate.mjs';
import { invalid, reply } from './http.mjs';

const PING = /^\/api\/owner\/ping$/;
const SHARE = /^\/api\/owner\/shares\/([0-9a-f]{32})$/;
const ALL = /^\/api\/owner\/shares$/;

// The token goes in X-Gallery-Owner: CloudFront may strip Authorization on a GET. Authorization is never read.
const auth = (headers, secrets) => isOwner(headers['x-gallery-owner'], secrets.ownerHash);

/** The owner function's routes. `store` writes; the secrets are `{ ownerHash }`, the SHA-256 of the owner token. */
export function ownerRoutes({ store }) {
  return [
    { name: 'ping', method: 'GET', re: PING, auth, run: async () => reply(200, { ok: true, v: 2 }) },
    {
      name: 'put_share', method: 'PUT', re: SHARE, auth,
      async run({ id, body, nowMs }) {
        const share = parseShare(body, id, nowMs);
        if (!share) return invalid();
        // This container's clock is at or behind the one that cancelled everything: the new share would be born cancelled.
        // The app tries again (with a new id) a moment later.
        if (nowMs <= (await store.revokedBefore())) return reply(503, { error: 'retry' });
        return (await store.create({ id, exp: share.exp, keys: share.keys, created: nowMs })) ? reply(201, { ok: true }) : reply(409, { error: 'exists' });
      },
    },
    {
      name: 'delete_share', method: 'DELETE', re: SHARE, auth,
      async run({ id }) {
        await store.revoke(id);
        return reply(204);
      },
    },
    {
      name: 'delete_all', method: 'DELETE', re: ALL, auth,
      async run({ nowMs }) {
        await store.revokeAll(nowMs);
        return reply(204);
      },
    },
  ];
}
