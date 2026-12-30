// The env file is read only at 0600 or stricter, owned by this user, never through a symlink; its values are checked, and no
// refusal ever repeats a value. The endpoint rule refuses another host, http, a port and a path.

import './no-network.mjs';
import assert from 'node:assert/strict';
import { symlinkSync } from 'node:fs';
import { join } from 'node:path';
import { test } from 'node:test';

import { endpointHost, parseEnv, readEnv, readSecretFile } from '../lib/env.mjs';
import { Refusal } from '../lib/errors.mjs';
import { envVars, fakeKey, run, setup, writeEnv } from './harness.mjs';

test('a 0644 env file is refused by the reader and by the script, and nothing is sent', async () => {
  const t = setup();
  try {
    const loose = writeEnv(t.dir, 'loose.env', envVars(t.key), 0o644);
    assert.throws(() => readSecretFile(loose, 'the --env file'), /mode 644 lets others read it; run chmod 600/);
    for (const mode of [0o640, 0o604, 0o660]) assert.throws(() => readEnv(writeEnv(t.dir, `m${mode}.env`, envVars(t.key), mode)), Refusal);
    const r = await run(t, ['--env', loose]);
    assert.equal(r.code, 2);
    assert.match(r.stderr, /mode 644/);
    assert.equal(t.fake.requests.length, 0);
  } finally {
    t.done();
  }
});

test('0600 and 0400 are read; a file of another owner and a symlink are refused', () => {
  const t = setup();
  try {
    assert.equal(readEnv(t.env).keyId, t.key.id);
    assert.equal(readEnv(writeEnv(t.dir, 'ro.env', envVars(t.key), 0o400)).secret, t.key.secret);
    assert.throws(() => readEnv(t.env, { uid: process.getuid() + 1 }), /not owned by you/);
    const link = join(t.dir, 'link.env');
    symlinkSync(t.env, link);
    assert.throws(() => readEnv(link), /symlink is refused/);
    assert.throws(() => readEnv(t.dir), /not a regular file/);
  } finally {
    t.done();
  }
});

test('the endpoint must be an s3.<region>.backblazeb2.com host over https, with no port or path', () => {
  assert.equal(endpointHost('s3.us-west-004.backblazeb2.com'), 's3.us-west-004.backblazeb2.com');
  assert.equal(endpointHost('https://s3.eu-central-003.backblazeb2.com/'), 's3.eu-central-003.backblazeb2.com');
  for (const bad of ['http://s3.us-west-004.backblazeb2.com', 's3.amazonaws.com', 'evil.example', 's3.us-west-004.backblazeb2.com.evil.example', 'https://s3.us-west-004.backblazeb2.com:8443', 's3.us-west-004.backblazeb2.com/bucket', 'S3.US-WEST-004.BACKBLAZEB2.COM', '']) {
    assert.throws(() => endpointHost(bad), Refusal, bad);
  }
});

test('a script run with an env file for another host or http refuses before sending anything', async () => {
  const t = setup();
  try {
    for (const endpoint of ['http://s3.us-west-004.backblazeb2.com', 's3.example.com']) {
      const env = writeEnv(t.dir, `${endpoint.length}.env`, { ...envVars(t.key), B2_ENDPOINT: endpoint });
      const r = await run(t, ['--env', env]);
      assert.equal(r.code, 2);
      assert.match(r.stderr, /B2_ENDPOINT/);
    }
    assert.equal(t.fake.requests.length, 0);
  } finally {
    t.done();
  }
});

test('a bad line is refused by its number and a bad value by its name, never by its text', () => {
  const key = fakeKey();
  assert.throws(() => parseEnv(`B2_REGION=x\n${key.secret}\n`), (e) => e.message === 'env file line 2 is not NAME=VALUE');
  const t = setup();
  try {
    const bad = writeEnv(t.dir, 'bad.env', { ...envVars(t.key), B2_APP_KEY: `${key.secret} ;rm` });
    assert.throws(() => readEnv(bad), (e) => /B2_APP_KEY/.test(e.message) && !e.message.includes(key.secret));
    const missing = writeEnv(t.dir, 'missing.env', { B2_ENDPOINT: 's3.us-west-004.backblazeb2.com' });
    assert.throws(() => readEnv(missing), /B2_REGION is missing/);
  } finally {
    t.done();
  }
});

test('comments, export and quotes are read; the second key may hold only its pair and must not name another bucket', () => {
  const t = setup();
  try {
    assert.deepEqual(parseEnv('# a comment\n\nexport B2_REGION="us-west-004"\nB2_BUCKET=\'b\'\n'), { B2_REGION: 'us-west-004', B2_BUCKET: 'b' });
    const base = readEnv(t.env);
    const other = fakeKey();
    const env2 = readEnv(writeEnv(t.dir, 'two.env', { B2_KEY_ID: other.id, B2_APP_KEY: other.secret }), { keysOnly: true, base });
    assert.deepEqual([env2.endpoint, env2.bucket, env2.keyId], [base.endpoint, base.bucket, other.id]);
    const elsewhere = writeEnv(t.dir, 'three.env', { B2_KEY_ID: other.id, B2_APP_KEY: other.secret, B2_BUCKET: 'another-bucket' });
    assert.throws(() => readEnv(elsewhere, { keysOnly: true, base }), /its bucket is not the --env file's/);
  } finally {
    t.done();
  }
});
