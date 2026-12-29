// The four worked examples of the S3 documentation for Signature V4 and the app's fifth vector, as SigV4Test checks them.
// The example key is built at runtime from two halves, as there, so no key-shaped literal sits in the source.

import assert from 'node:assert/strict';
import { test } from 'node:test';

import { utf8 } from '../viewer/lib/bytes.js';
import { amzDate, canonicalQuery, EMPTY_SHA256, sha256Hex, sign } from '../viewer/lib/sigv4.js';
import { encodePath, encodeQueryPart } from '../viewer/lib/uri.js';
import { vector } from './helpers.mjs';

const keyId = 'AKIA' + 'IOSFODNN7EXAMPLE';
const secret = ['wJalrXUtnFEMI', 'K7MDENG', 'bPxRfiCYEXAMPLEKEY'].join('/');
const date = '20130524T000000Z';
const host = 'examplebucket.s3.amazonaws.com';
const base = { keyId, secret, region: 'us-east-1', amzDate: date, payloadSha256: EMPTY_SHA256 };

test('GET with a Range matches the published signature', async () => {
  const s = await sign({ ...base, method: 'GET', path: '/test.txt', headers: { Host: host, Range: 'bytes=0-9' } });
  assert.equal(s.signedHeaders, 'host;range;x-amz-content-sha256;x-amz-date');
  assert.equal(s.signature, 'f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41');
  assert.equal(s.headers.authorization, `AWS4-HMAC-SHA256 Credential=${keyId}/20130524/us-east-1/s3/aws4_request, SignedHeaders=${s.signedHeaders}, Signature=${s.signature}`);
  assert.deepEqual([s.headers['x-amz-date'], s.headers['x-amz-content-sha256']], [date, EMPTY_SHA256]);
});

test('PUT of a name with a dollar matches the published signature', async () => {
  const hash = await sha256Hex(utf8('Welcome to Amazon S3.'));
  assert.equal(hash, '44ce7dd67c959e0d3524ffac1771dfbba87d2b6b4b4e99e42034a8b803f8b072');
  const headers = { Host: host, Date: 'Fri, 24 May 2013 00:00:00 GMT', 'x-amz-storage-class': 'REDUCED_REDUNDANCY' };
  const s = await sign({ ...base, method: 'PUT', path: '/test$file.text', headers, payloadSha256: hash });
  assert.equal(s.signedHeaders, 'date;host;x-amz-content-sha256;x-amz-date;x-amz-storage-class');
  assert.equal(s.signature, '98ad721746da40c64f1a55b78f14c238d841ea1380cd77a1b5971af0ece108bd');
});

test('a query name with no value keeps its equals sign, and two parts are sorted by name', async () => {
  assert.equal((await sign({ ...base, method: 'GET', path: '/', query: [['lifecycle', '']], headers: { Host: host } })).signature, 'fea454ca298b7da1c68078a5d1bdbfbbe0d65c699e0f91ac7a200a0136783543');
  const list = await sign({ ...base, method: 'GET', path: '/', query: [['prefix', 'J'], ['max-keys', '2']], headers: { Host: host } });
  assert.equal(list.signature, '34b48302e7b5fa45bde8084f4b7868a86f0a534bc59db6670ed5711ef69dc6f7');
  assert.equal(canonicalQuery([['prefix', 'J'], ['max-keys', '2']]), 'max-keys=2&prefix=J');
});

test('a path style part in another region matches the app vector computed independently', async () => {
  const hash = await sha256Hex(utf8('abc'));
  const headers = { Host: 's3.us-west-004.backblazeb2.com', 'Content-Type': 'application/octet-stream' };
  const s = await sign({ ...base, region: 'us-west-004', method: 'PUT', path: '/my.bucket/o/ab c', query: [['uploadId', 'a/b'], ['partNumber', '2']], headers, payloadSha256: hash, amzDate: '20261227T101500Z' });
  assert.equal(s.signedHeaders, 'content-type;host;x-amz-content-sha256;x-amz-date');
  assert.equal(s.signature, '168b3c809931bac284ca2decbff6314b3981b31e7d880866251b00804a75f2a7');
});

test('every header request of the shared vectors (vectors/sigv4) signs as the app signs it', async () => {
  const v = vector('sigv4/sigv4.json');
  assert.equal(v.header.length, 9);
  for (const c of v.header) {
    const who = v.signers[c.signer];
    const s = await sign({
      keyId: who.id.join(''), secret: who.value.join(''), region: c.region, method: c.method, path: c.path, query: c.query,
      headers: Object.fromEntries(c.headers), payloadSha256: c.payload, amzDate: c.date,
    });
    assert.deepEqual([s.signedHeaders, s.signature], [c.signedHeaders, c.signature], c.name);
  }
});

test('the signature depends on every part of the request', async () => {
  const one = async (o = {}) => (await sign({ ...base, method: 'GET', path: '/b/k', headers: { Host: host }, ...o })).signature;
  const first = await one();
  for (const [what, o] of Object.entries({
    region: { region: 'eu-west-1' }, method: { method: 'HEAD' }, path: { path: '/b/k2' }, host: { headers: { Host: 'other.example' } },
    payload: { payloadSha256: await sha256Hex(new Uint8Array([1])) }, time: { amzDate: '20130524T000001Z' }, secret: { secret: secret + 'x' }, query: { query: [['a', '1']] },
  })) {
    assert.notEqual(await one(o), first, what);
  }
});

test('encoding keeps only unreserved characters (and the slash of a path); header values are trimmed', async () => {
  assert.equal(encodePath('/a b/c$d/\u20ac'), '/a%20b/c%24d/%E2%82%AC');
  assert.equal(encodePath('A-Za-z0-9._~'), 'A-Za-z0-9._~');
  assert.equal(encodeQueryPart('a/b+c*='), 'a%2Fb%2Bc%2A%3D');
  assert.equal(encodePath('%'), '%25');
  const a = await sign({ ...base, method: 'GET', path: '/', headers: { Host: host, 'x-amz-meta-a': '  a   b ' } });
  const b = await sign({ ...base, method: 'GET', path: '/', headers: { Host: host, 'x-amz-meta-a': 'a b' } });
  assert.equal(a.signature, b.signature);
});

test('the date is yyyyMMddTHHmmssZ in UTC, and a request without host or with a bad date is not signed', async () => {
  assert.equal(amzDate(Date.UTC(2026, 11, 27, 10, 15, 0, 999)), '20261227T101500Z');
  await assert.rejects(sign({ ...base, method: 'GET', path: '/', headers: {} }));
  await assert.rejects(sign({ ...base, method: 'GET', path: '/', headers: { Host: host }, amzDate: '2013-05-24' }));
});
