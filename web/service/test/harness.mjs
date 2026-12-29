// A whole service in memory: both functions over one fake table, fake SSM, a settable clock, captured log lines.
// Credentials are made at run time. Each function's table access is limited like its IAM role.
import crypto from 'node:crypto';
import { createApp } from '../src/http.mjs';
import { createPresigner } from '../src/presign.mjs';
import { createSecrets } from '../src/secrets.mjs';
import { createReadStore, createWriteStore } from '../src/store.mjs';
import { publicRoutes } from '../src/public-routes.mjs';
import { ownerRoutes } from '../src/owner-routes.mjs';
import { fakeDynamo, fakeSsm } from './fakes.mjs';

export const START = Date.parse('2026-12-29T10:00:00Z');
export const hex = (n, width) => n.toString(16).padStart(width, '0');
export const shareId = (n = 1) => hex(n, 32);
export const objKey = (n = 1) => `o/${hex(n, 64)}`;
export const thumbKey = (n = 1) => `t/${hex(n, 64)}`;
export const sha256 = (text) => crypto.createHash('sha256').update(text).digest('hex');

/** The table as a role sees it: a command outside `allowed` is refused like IAM would (and noted in `denied`). */
export function limited(send, allowed, denied = []) {
  return async (name, input) => {
    if (!allowed.includes(name)) {
      denied.push(name);
      throw Object.assign(new Error('not allowed'), { name: 'AccessDeniedException' });
    }
    return send(name, input);
  };
}

export function harness({ send } = {}) {
  const clock = { t: START };
  const now = () => clock.t;
  const token = crypto.randomBytes(32).toString('base64url');
  const origin = crypto.randomBytes(24).toString('base64url');
  const db = fakeDynamo();
  const table = send ?? db.send;
  const ssm = fakeSsm({
    '/stk/b2-key-id': 'test-kid', '/stk/b2-app-key': 'test-app', '/stk/owner-token-sha256': sha256(token),
  });
  const logs = [];
  const log = (line) => logs.push(line);
  const denied = []; // commands a function tried that its role does not grant
  const publicApp = createApp({
    routes: publicRoutes({
      store: createReadStore({ table: 'shares', send: limited(table, ['GetItem'], denied) }),
      presign: createPresigner({ endpoint: 's3.test.example', region: 'test-1', bucket: 'bkt', prefix: 'pre/' }),
    }),
    originSecret: origin,
    prepare: createSecrets({ send: ssm.send, prefix: '/stk', params: { keyId: 'b2-key-id', appKey: 'b2-app-key' }, now }).get,
    now, log,
  });
  const ownerApp = createApp({
    routes: ownerRoutes({ store: createWriteStore({ table: 'shares', send: limited(table, ['GetItem', 'PutItem', 'UpdateItem'], denied) }) }),
    originSecret: origin,
    prepare: createSecrets({ send: ssm.send, prefix: '/stk', params: { ownerHash: 'owner-token-sha256' }, now }).get,
    now, log,
  });
  const seen = [];
  const run = (app) => async (method, path, { body, origin: o = origin, headers = {} } = {}) => {
    const h = { ...headers };
    if (o !== null) h['x-origin-secret'] = o;
    const res = await app({ method, path, headers: h, body });
    seen.push(res);
    return res;
  };
  const pub = run(publicApp);
  const ownRaw = run(ownerApp);
  /** An owner call with the token in X-Gallery-Owner (`auth: null` leaves it out). */
  const own = (method, path, { auth = token, ...rest } = {}) =>
    ownRaw(method, path, { ...rest, headers: { ...(auth === null ? {} : { 'x-gallery-owner': auth }), ...(rest.headers ?? {}) } });
  const json = (res) => JSON.parse(res.body);
  /** Creates a share through the owner function and returns its id. */
  async function create({ n = 1, exp = 0, keys = [] } = {}) {
    const id = shareId(n);
    const res = await own('PUT', `/api/owner/shares/${id}`, { body: JSON.stringify({ exp, keys: [`s/${id}`, ...keys] }) });
    if (res.status !== 201) throw new Error(`setup failed: ${res.status}`);
    return id;
  }
  return { clock, token, origin, db, ssm, logs, denied, pub, own, ownRaw, json, create, seen };
}

export const query = (url) => Object.fromEntries(new URL(url).searchParams);
