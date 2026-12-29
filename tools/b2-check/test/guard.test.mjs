// The rules no check can step around, tried directly: the prefix guard on names and deletes, bucket-level reads of another
// prefix, the upload budget, the endpoint, and the transport's host, scheme and port rules before any socket.

import { attempts } from './no-network.mjs';
import assert from 'node:assert/strict';
import { test } from 'node:test';

import { cleanup } from '../lib/checks/cleanup.mjs';
import { MAX_UPLOAD, makeClient } from '../lib/client.mjs';
import { GuardError } from '../lib/errors.mjs';
import { allowedUrl, httpsTransport } from '../lib/transport.mjs';
import { fakeKey, HOST } from './harness.mjs';
import { FakeB2 } from './fake-b2.mjs';

const PREFIX = 'check-0123456789ab/';

function client(prefix = PREFIX) {
  const key = fakeKey();
  const fake = new FakeB2({ host: HOST, region: 'us-west-004', bucket: 'gallery-check', keys: [key] });
  const env = { endpoint: HOST, region: 'us-west-004', bucket: 'gallery-check', keyId: key.id, secret: key.secret };
  return { fake, c: makeClient({ env, prefix, transport: fake.transport, now: () => fake.clock }) };
}

test('a DELETE, PUT or GET of a name outside the prefix, or one whose dot segments would leave it, is refused before anything is sent', async () => {
  const { fake, c } = client();
  const outside = [['DELETE', 'photos/keep.jpg'], ['DELETE', PREFIX], ['DELETE', 'check-0123456789ab'], ['PUT', 'check-0123456789abX/k'], ['GET', '../k'], ['DELETE', null]];
  const escaping = [['DELETE', `${PREFIX}../photos/keep.jpg`], ['DELETE', `${PREFIX}a/../../x`], ['PUT', `${PREFIX}./k`], ['DELETE', `${PREFIX}a//b`]];
  for (const [method, key] of [...outside, ...escaping]) {
    await assert.rejects(c.request({ method, key }), GuardError, `${method} ${key}`);
  }
  assert.throws(() => c.presignedUrl('photos/keep.jpg', 60), GuardError);
  assert.equal(fake.requests.length, 0);
});

test('bucket-level calls are reads of the own prefix only, plus the one root listing of a single key', async () => {
  const { fake, c } = client();
  await assert.rejects(c.request({ method: 'GET', query: [['list-type', '2'], ['prefix', 'photos/']] }), GuardError);
  await assert.rejects(c.request({ method: 'GET', query: [['versions', '']] }), GuardError);
  await assert.rejects(c.request({ method: 'POST', query: [['delete', ''], ['prefix', PREFIX]] }), GuardError);
  await assert.rejects(c.request({ method: 'GET', query: [['list-type', '2'], ['max-keys', '1000']], rootRead: true }), GuardError);
  assert.equal(fake.requests.length, 0);
  assert.equal((await c.request({ method: 'GET', query: [['list-type', '2'], ['max-keys', '1']], rootRead: true })).status, 200);
  assert.equal((await c.request({ method: 'GET', query: [['versions', ''], ['prefix', PREFIX]] })).status, 200);
});

test('a prefix that is not check-<12 hex>/ makes no client at all', () => {
  for (const p of ['', '/', 'photos/', 'check-0123456789ab', 'check-0123456789AB/', 'check-0123456789abc/', 'x/check-0123456789ab/']) {
    assert.throws(() => client(p), GuardError, p);
  }
});

test('the upload budget refuses the call that would pass 12 MiB, before it is sent', async () => {
  const { fake, c } = client();
  const big = Buffer.alloc(MAX_UPLOAD - 10);
  assert.equal((await c.request({ method: 'PUT', key: `${PREFIX}a`, body: big })).status, 200);
  await assert.rejects(c.request({ method: 'PUT', key: `${PREFIX}b`, body: Buffer.alloc(11) }), /12 MiB/);
  assert.equal(fake.requests.length, 1);
});

test('an address of another B2 host than the env file\'s is refused by the client', async () => {
  const { fake, c } = client();
  await assert.rejects(c.send({ url: 'https://s3.eu-central-003.backblazeb2.com/gallery-check/x' }), /not the endpoint/);
  assert.equal(fake.requests.length, 0);
});

test('the transport refuses another host, http, another port and a user name before any socket', async () => {
  const before = attempts.count;
  const send = httpsTransport();
  for (const url of [
    'https://example.com/x',
    'http://s3.us-west-004.backblazeb2.com/x',
    'https://s3.us-west-004.backblazeb2.com:8443/x',
    'https://user@s3.us-west-004.backblazeb2.com/x',
    'https://s3.us-west-004.backblazeb2.com.evil.example/x',
    'https://evil.example/s3.us-west-004.backblazeb2.com',
    'not an address',
  ]) {
    await assert.rejects(send({ method: 'GET', url, headers: {} }), GuardError, url);
  }
  send.close();
  assert.equal(attempts.count, before);
  assert.equal(allowedUrl('https://s3.us-west-004.backblazeb2.com:443/b').hostname, HOST);
});

test('the cleanup leaves alone a listed name outside the prefix (or one that climbs out of it) and says so', async () => {
  const { fake, c } = client();
  fake.faults.add('foreign-version');
  await c.request({ method: 'PUT', key: `${PREFIX}mine`, body: Buffer.from('x') });
  const r = await cleanup(c);
  assert.equal(r.verdict, 'PASS');
  assert.ok(r.details.some((d) => /3 listed names outside the check prefix were left alone/.test(d)), r.details.join('\n'));
  const deletes = fake.requests.filter((q) => q.method === 'DELETE').map((q) => decodeURIComponent(q.url.pathname));
  assert.deepEqual(deletes, [`/gallery-check/${PREFIX}mine`]);
});

test('the cleanup reads every page of versions', async () => {
  const { fake, c } = client();
  fake.versionPage = 1;
  for (let i = 0; i < 5; i++) await c.request({ method: 'PUT', key: `${PREFIX}k${i}`, body: Buffer.from('x') });
  const r = await cleanup(c);
  assert.equal(r.verdict, 'PASS', r.line);
  assert.equal(fake.remaining(PREFIX), 0);
});
