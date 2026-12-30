// The signed client on its own: names relative to the folder, a key the listing gives outside it, and close.

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { test } from 'node:test';

import { endpointHost } from '../lib/names.js';
import { bucketClient } from '../lib/s3.js';
import { FakeS3 } from './helpers/fake-s3.mjs';
import { refusal } from './helpers/helpers.mjs';

const keyId = `key${randomBytes(6).toString('hex')}`;
const appKey = randomBytes(20).toString('base64url');

function client(s3, prefix = 'phone/') {
  return bucketClient({ endpoint: s3.host, region: s3.region, bucket: s3.bucket, prefix, keyId, secret: appKey, fetch: s3.fetch, now: () => Date.UTC(2026, 0, 1) });
}

test('names are relative to the folder; a key the listing gives outside it is kept whole', async () => {
  const s3 = new FakeS3({ keyId, secret: appKey });
  s3.objects.set('phone/x/a', new Uint8Array(3));
  s3.listing = () => '<ListBucketResult><Contents><Key>phone/x/a</Key><Size>3</Size></Contents><Contents><Key>other/x/b</Key><Size>1</Size></Contents></ListBucketResult>';
  const c = client(s3);
  assert.deepEqual((await c.list('x/')).objects, [{ key: 'x/a', size: 3 }, { key: 'other/x/b', size: 1 }]);
  assert.deepEqual(await c.get('x/a', 10), new Uint8Array(3));
  assert.equal(await c.get('x/none', 10), null);
  assert.equal((await refusal(() => c.get('x/a', 2))).why, 'too-large');
  assert.deepEqual(s3.requests.map((r) => r.key ?? r.query.prefix), ['phone/x/', 'phone/x/a', 'phone/x/none', 'phone/x/a']);
});

test('close refuses every later request, and makes none', async () => {
  const s3 = new FakeS3({ keyId, secret: appKey });
  const c = client(s3);
  c.close();
  assert.equal((await refusal(() => c.get('k', 10))).why, 'closed');
  assert.equal((await refusal(() => c.reader('o/x', 100).readRange(0, 10))).why, 'closed');
  assert.equal(s3.requests.length, 0);
});

test('a request that was being signed when the client was closed is never sent', async () => {
  const s3 = new FakeS3({ keyId, secret: appKey });
  const c = client(s3);
  const pending = c.get('k', 10);
  c.close();
  assert.equal((await refusal(() => pending)).why, 'closed');
  assert.equal(s3.requests.length, 0);
});

test('a client that cannot be made says which of the address, the bucket and the region is wrong, so the page can mark that field', () => {
  const s3 = new FakeS3({ keyId, secret: appKey });
  const make = (over) => () => bucketClient({ endpoint: s3.host, region: s3.region, bucket: s3.bucket, prefix: '', keyId, secret: appKey, fetch: s3.fetch, ...over });
  for (const [over, detail] of [[{ endpoint: 'nope' }, 'host'], [{ bucket: 'A' }, 'bucket'], [{ region: '!' }, 'region']]) assert.throws(make(over), (e) => e.why === 'endpoint' && e.detail === detail, detail);
});

test('an endpoint is an https host name with a dot, and nothing else', () => {
  assert.equal(endpointHost(' HTTPS://S3.us-west-004.BackblazeB2.com/ '), 's3.us-west-004.backblazeb2.com');
  for (const bad of ['http://a.b', 'ftp://a.b', 'a.b:443', 'a.b/p', 'user@a.b', 'a', 'a..b', '-a.b', 'a-.b', '1.2.3.4', 'x.localhost', '[::1]', '', 'a b.c']) assert.equal(endpointHost(bad), null, bad);
});
