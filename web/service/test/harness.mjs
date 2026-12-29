// A whole service in memory: fake table, fake SSM, a settable clock, captured log lines. Credentials are made at run time.
import crypto from 'node:crypto';
import { createHandler } from '../src/handler.mjs';
import { createPresigner } from '../src/presign.mjs';
import { createSecrets } from '../src/secrets.mjs';
import { createStore } from '../src/store.mjs';
import { fakeDynamo, fakeSsm } from './fakes.mjs';

export const START = Date.parse('2026-12-29T10:00:00Z');
export const hex = (n, width) => n.toString(16).padStart(width, '0');
export const shareId = (n = 1) => hex(n, 32);
export const objKey = (n = 1) => `o/${hex(n, 64)}`;
export const thumbKey = (n = 1) => `t/${hex(n, 64)}`;
export const sha256 = (text) => crypto.createHash('sha256').update(text).digest('hex');

export function harness({ send } = {}) {
  const clock = { t: START };
  const token = crypto.randomBytes(32).toString('base64url');
  const origin = crypto.randomBytes(24).toString('base64url');
  const db = fakeDynamo();
  const ssm = fakeSsm({
    '/stk/b2-key-id': 'test-kid', '/stk/b2-app-key': 'test-app', '/stk/owner-token-sha256': sha256(token), '/stk/origin-secret': origin,
  });
  const logs = [];
  const handle = createHandler({
    store: createStore({ table: 'shares', send: send ?? db.send }),
    secrets: createSecrets({ send: ssm.send, prefix: '/stk', now: () => clock.t }),
    presign: createPresigner({ endpoint: 's3.test.example', region: 'test-1', bucket: 'bkt', prefix: 'pre/' }),
    now: () => clock.t,
    log: (line) => logs.push(line),
  });
  const seen = [];
  /** One request. Pass `auth: null` or `origin: null` to leave a header out. */
  async function call(method, path, { body, auth = token, origin: o = origin, headers = {} } = {}) {
    const h = { ...headers };
    if (o !== null) h['x-origin-secret'] = o;
    if (auth !== null) h.authorization = `Bearer ${auth}`;
    const res = await handle({ method, path, headers: h, body });
    seen.push(res);
    return res;
  }
  const json = (res) => JSON.parse(res.body);
  /** PUTs a share and returns its id. */
  async function create({ n = 1, exp = 0, keys = [] } = {}) {
    const id = shareId(n);
    const res = await call('PUT', `/api/shares/${id}`, { body: JSON.stringify({ exp, keys: [`s/${id}`, ...keys] }) });
    if (res.status !== 201) throw new Error(`setup failed: ${res.status}`);
    return id;
  }
  return { clock, token, origin, db, ssm, logs, call, json, create, seen, handle };
}

export const query = (url) => Object.fromEntries(new URL(url).searchParams);
