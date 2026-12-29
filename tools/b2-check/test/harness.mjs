// What the check's tests share: a fake key made at runtime (no key-shaped literal in the source), an env file in the
// worktree's tmp folder, the real `main` driven against a FakeB2 with its clock, and a look for any secret in an output.

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { EventEmitter } from 'node:events';
import { chmodSync, mkdirSync, mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

import { main } from '../lib/main.mjs';
import { FakeB2 } from './fake-b2.mjs';

/** A host that passes the B2 rule: only the fake ever answers it (no-network.mjs refuses every socket). */
export const HOST = 's3.us-west-004.backblazeb2.com';
const REGION = 'us-west-004';
const BUCKET = 'gallery-check';

/** A key id and application key shaped as B2's, made at runtime. */
export function fakeKey() {
  return { id: ['004', randomBytes(6).toString('hex'), '000000000', String(1 + Math.floor(Math.random() * 9))].join(''), secret: `K004${randomBytes(21).toString('base64')}` };
}

/** A fresh folder under the worktree's tmp/ (never /tmp). */
export function scratch() {
  const root = fileURLToPath(new URL('../../../tmp/', import.meta.url));
  mkdirSync(root, { recursive: true });
  return mkdtempSync(join(root, 'b2-check-test-'));
}

/** Writes NAME=VALUE lines to `dir/name` with `mode`; answers the path. */
export function writeEnv(dir, name, vars, mode = 0o600) {
  const path = join(dir, name);
  writeFileSync(path, `${Object.entries(vars).map(([k, v]) => `${k}=${v}`).join('\n')}\n`, { mode });
  chmodSync(path, mode);
  return path;
}

/** The env vars of `key` for the fake's bucket. */
export const envVars = (key) => ({ B2_ENDPOINT: HOST, B2_REGION: REGION, B2_BUCKET: BUCKET, B2_KEY_ID: key.id, B2_APP_KEY: key.secret });

/** A CORS rule as the README asks for. */
export const GOOD_CORS = { origins: ['https://example.invalid'], methods: ['GET', 'HEAD'], headers: ['*'], expose: ['content-range', 'content-length', 'etag'], maxAge: 3600, onErrors: true };

/** A fake bucket with `faults`, a key (`keyOptions` such as canDelete), an env file for it, and `done()` to remove the folder. */
export function setup({ faults = [], cors = GOOD_CORS, keyOptions = {} } = {}) {
  const key = { ...fakeKey(), ...keyOptions };
  const fake = new FakeB2({ host: HOST, region: REGION, bucket: BUCKET, keys: [key] });
  for (const f of faults) fake.faults.add(f);
  fake.cors = cors;
  const dir = scratch();
  return { fake, key, dir, env: writeEnv(dir, 'b2.env', envVars(key)), done: () => rmSync(dir, { recursive: true, force: true }) };
}

/** Runs `main` with `argv` against `t.fake`; `sleep` moves the fake's clock. Answers `{ code, stdout, stderr }`. */
export async function run(t, argv, options = {}) {
  let stdout = '';
  let stderr = '';
  const code = await main({
    argv,
    transport: t.fake.transport,
    now: () => t.fake.clock,
    sleep: async (ms) => {
      t.fake.clock += ms;
    },
    out: (s) => (stdout += s),
    err: (s) => (stderr += s),
    signals: new EventEmitter(),
    ...options,
  });
  return { code, stdout, stderr };
}

/** The line of check `label` in an output, or undefined. */
export const lineOf = (text, label) => text.split('\n').find((l) => l.startsWith(`${label} `));

/** The verdict of check `label` in an output. */
export const verdictOf = (text, label) => lineOf(text, label)?.slice(16).trim().split(/\s+/)[0];

/** Fails when `text` holds a key id, an application key (raw or encoded), the account id inside the key id, a signature that reached the fake, or an address with a query. */
export function assertClean(text, keys, fake) {
  for (const k of keys) {
    for (const s of [k.id, k.secret, encodeURIComponent(k.secret), k.id.slice(3, 15)]) assert.ok(!text.includes(s), 'a key, or a part of one, is in the output');
  }
  for (const s of fake?.signatures ?? []) assert.ok(!text.includes(s), 'a signature is in the output');
  assert.doesNotMatch(text, /https?:\/\/\S*\?/, 'an address with a query is in the output');
  assert.doesNotMatch(text, /X-Amz-Signature=(?!\*\*\*)/i);
  assert.doesNotMatch(text, /authorization\s*[:=]\s*(?!\*\*\*)\S/i);
}
