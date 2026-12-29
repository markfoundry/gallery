// The rules no check can step around, tried directly: the prefix guard on names and deletes, bucket-level reads of another
// prefix, the upload budget, the endpoint, and the transport's host, scheme and port rules before any socket.

import { attempts } from './no-network.mjs';
import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { test } from 'node:test';

import { cleanup } from '../lib/checks/cleanup.mjs';
import { MAX_UPLOAD, makeClient } from '../lib/client.mjs';
import { GuardError } from '../lib/errors.mjs';
import { allowedUrl, httpsTransport } from '../lib/transport.mjs';
import { fakeKey, HOST } from './harness.mjs';
import { FakeB2 } from './fake-b2.mjs';

const PREFIX = 'check-0123456789ab/';

/** The settings of `key` for the fake's bucket. */
const envOf = (key) => ({ endpoint: HOST, region: 'us-west-004', bucket: 'gallery-check', keyId: key.id, secret: key.secret });

/** A client of another run on the same fake: its ledger is empty, so only the listings tell it what is there. */
const laterClient = (fake) => makeClient({ env: envOf(fake.keys[0]), prefix: PREFIX, transport: fake.transport, now: () => fake.clock });

function client(prefix = PREFIX) {
  const key = fakeKey();
  const fake = new FakeB2({ host: HOST, region: 'us-west-004', bucket: 'gallery-check', keys: [key] });
  return { fake, c: makeClient({ env: envOf(key), prefix, transport: fake.transport, now: () => fake.clock }) };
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
  const r = await cleanup(laterClient(fake));
  assert.equal(r.verdict, 'PASS', r.line);
  assert.equal(fake.remaining(PREFIX), 0);
});

test('the cleanup of a later run (no ledger) aborts an upload another run began and deletes its versions', async () => {
  const { fake, c } = client();
  await c.request({ method: 'POST', key: `${PREFIX}left.bin`, query: [['uploads', '']] });
  await c.request({ method: 'PUT', key: `${PREFIX}kept.bin`, body: Buffer.from('x') });
  const r = await cleanup(laterClient(fake));
  assert.equal(r.verdict, 'PASS', r.line);
  assert.equal(fake.uploads.size + fake.names.size, 0);
});

test('the ledger forgets what is gone: a completed or aborted upload, and a deleted version', async () => {
  const { c } = client();
  const begin = async (name) => /<UploadId>([^<]+)</.exec(String((await c.request({ method: 'POST', key: `${PREFIX}${name}`, query: [['uploads', '']] })).body))[1];
  const a = await begin('a');
  const b = await begin('b');
  assert.equal(c.ledger.uploads.size, 2);
  await c.request({ method: 'DELETE', key: `${PREFIX}a`, query: [['uploadId', a]] });
  await c.request({ method: 'PUT', key: `${PREFIX}b`, query: [['partNumber', '1'], ['uploadId', b]], body: Buffer.from('x') });
  assert.equal(c.ledger.versions.size, 0);
  const done = await c.request({ method: 'POST', key: `${PREFIX}b`, query: [['uploadId', b]], body: Buffer.from(`<CompleteMultipartUpload><Part><PartNumber>1</PartNumber><ETag>"${createHash('md5').update('x').digest('hex')}"</ETag></Part></CompleteMultipartUpload>`) });
  assert.equal(done.status, 200);
  assert.equal(c.ledger.uploads.size, 0);
  assert.equal(c.ledger.versions.size, 1);
  const [{ id }] = c.ledger.versions.values();
  await c.request({ method: 'DELETE', key: `${PREFIX}b`, query: [['versionId', id]] });
  assert.equal(c.ledger.versions.size, 0);
});

test('a name the object listing still shows fails the cleanup even when the version listing shows nothing', async () => {
  const { fake, c } = client();
  await c.request({ method: 'PUT', key: `${PREFIX}seen.bin`, body: Buffer.from('x') });
  fake.faults.add('versions-empty');
  const r = await cleanup(laterClient(fake));
  assert.equal(r.verdict, 'FAIL');
  assert.match(r.line, /0 versions or delete markers, 0 open uploads and 1 listed name remain/);
});

test('a 503 is tried once more and only once', async () => {
  const { fake, c } = client();
  fake.faults.add('slowdown-always');
  const r = await c.request({ method: 'PUT', key: `${PREFIX}slow.bin`, body: Buffer.from('x') });
  assert.equal(r.status, 503);
  assert.equal(r.retried, true);
  assert.equal(fake.requests.length, 2);
});
