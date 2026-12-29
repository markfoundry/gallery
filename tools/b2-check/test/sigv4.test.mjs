// The check's own signer against the published S3 examples (four header ones, one presigned) and the app's two independently
// computed vectors. The example key is built at runtime from parts, so no key-shaped literal sits in the source.

import './no-network.mjs';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

import { amzDate, canonicalQuery, EMPTY_SHA256, presign, sha256Hex, signHeaders, uriEncode } from '../lib/sigv4.mjs';

const keyId = 'AKIA' + 'IOSFODNN7EXAMPLE';
const secret = ['wJalrXUtnFEMI', 'K7MDENG', 'bPxRfiCYEXAMPLEKEY'].join('/');
const date = '20130524T000000Z';
const host = 'examplebucket.s3.amazonaws.com';
const base = { keyId, secret, region: 'us-east-1', date, payloadHash: EMPTY_SHA256 };

test('GET with a Range matches the published signature', () => {
  const s = signHeaders({ ...base, method: 'GET', path: '/test.txt', headers: { Host: host, Range: 'bytes=0-9' } });
  assert.equal(s.signedHeaders, 'host;range;x-amz-content-sha256;x-amz-date');
  assert.equal(s.signature, 'f0e8bdb87c964420e857bd35b5d6ed310bd44f0170aba48dd91039c6036bdb41');
  assert.equal(s.headers.authorization, `AWS4-HMAC-SHA256 Credential=${keyId}/20130524/us-east-1/s3/aws4_request, SignedHeaders=${s.signedHeaders}, Signature=${s.signature}`);
});

test('PUT of a name with a dollar matches the published signature', () => {
  const hash = sha256Hex('Welcome to Amazon S3.');
  const headers = { Host: host, Date: 'Fri, 24 May 2013 00:00:00 GMT', 'x-amz-storage-class': 'REDUCED_REDUNDANCY' };
  const s = signHeaders({ ...base, method: 'PUT', path: '/test$file.text', headers, payloadHash: hash });
  assert.equal(s.signature, '98ad721746da40c64f1a55b78f14c238d841ea1380cd77a1b5971af0ece108bd');
});

test('a query name with no value keeps its equals sign, and parts are sorted by name', () => {
  assert.equal(signHeaders({ ...base, method: 'GET', path: '/', query: [['lifecycle', '']], headers: { Host: host } }).signature, 'fea454ca298b7da1c68078a5d1bdbfbbe0d65c699e0f91ac7a200a0136783543');
  assert.equal(signHeaders({ ...base, method: 'GET', path: '/', query: [['prefix', 'J'], ['max-keys', '2']], headers: { Host: host } }).signature, '34b48302e7b5fa45bde8084f4b7868a86f0a534bc59db6670ed5711ef69dc6f7');
  assert.equal(canonicalQuery([['prefix', 'J'], ['max-keys', '2'], ['uploads']]), 'max-keys=2&prefix=J&uploads=');
});

test('a path style part in a B2 region matches the app vector computed independently', () => {
  const headers = { Host: 's3.us-west-004.backblazeb2.com', 'Content-Type': 'application/octet-stream' };
  const s = signHeaders({ ...base, region: 'us-west-004', method: 'PUT', path: '/my.bucket/o/ab c', query: [['uploadId', 'a/b'], ['partNumber', '2']], headers, payloadHash: sha256Hex('abc'), date: '20261227T101500Z' });
  assert.equal(s.signature, '168b3c809931bac284ca2decbff6314b3981b31e7d880866251b00804a75f2a7');
});

test('the presigned GET of the documentation is reproduced, the signature last', () => {
  const p = presign({ ...base, host, path: '/test.txt', expires: 86400 });
  assert.equal(p.signature, 'aeeed9bbccd4d02ee5c0109b86d86835f995330da4c265957d157751f604d404');
  const fields = new URL(p.url).search.slice(1).split('&').map((f) => f.split('=')[0]);
  assert.deepEqual(fields, ['X-Amz-Algorithm', 'X-Amz-Credential', 'X-Amz-Date', 'X-Amz-Expires', 'X-Amz-SignedHeaders', 'X-Amz-Signature']);
  assert.ok(p.url.includes(`X-Amz-Credential=${keyId}%2F20130524%2Fus-east-1%2Fs3%2Faws4_request`));
});

test('a path style presigned address with a space and a dotted bucket matches the app vector', () => {
  const p = presign({ ...base, region: 'us-west-004', host: 's3.us-west-004.backblazeb2.com', path: '/my.bucket/my photos/s/0123456789abcdef0123456789abcdef', expires: 604800, date: '20261229T103000Z' });
  assert.equal(p.signature, 'c0c3fcb1dfd8344d0e50a135e218ffdf79547d328aab8f196fc64761cc698c86');
  assert.equal(p.url.split('?')[0], 'https://s3.us-west-004.backblazeb2.com/my.bucket/my%20photos/s/0123456789abcdef0123456789abcdef');
});

test('every request of the shared vectors (vectors/sigv4) gives the signature and the address the app gives', () => {
  const v = JSON.parse(readFileSync(new URL('../../../vectors/sigv4/sigv4.json', import.meta.url), 'utf8'));
  const who = (c) => {
    const s = v.signers[c.signer];
    return { keyId: s.id.join(''), secret: s.value.join(''), region: c.region, date: c.date };
  };
  assert.deepEqual([v.header.length, v.presigned.length], [9, 5]);
  for (const c of v.header) {
    const s = signHeaders({ ...who(c), method: c.method, path: c.path, query: c.query, headers: Object.fromEntries(c.headers), payloadHash: c.payload });
    assert.deepEqual([s.signedHeaders, s.signature], [c.signedHeaders, c.signature], c.name);
  }
  for (const c of v.presigned) {
    const p = presign({ ...who(c), host: c.host, path: c.path, expires: c.expires });
    assert.deepEqual([p.signature, p.url], [c.signature, Buffer.from(c.url, 'base64url').toString('utf8')], c.name);
  }
});

test('encoding keeps only unreserved characters, header values are trimmed, and a bad date or no host is refused', () => {
  assert.equal(uriEncode('/a b/c$d/\u20ac', true), '/a%20b/c%24d/%E2%82%AC');
  assert.equal(uriEncode('a/b+c*='), 'a%2Fb%2Bc%2A%3D');
  const one = (v) => signHeaders({ ...base, method: 'GET', path: '/', headers: { Host: host, 'x-amz-meta-a': v } }).signature;
  assert.equal(one('  a   b '), one('a b'));
  assert.equal(amzDate(Date.UTC(2026, 11, 27, 10, 15, 0, 999)), '20261227T101500Z');
  assert.throws(() => signHeaders({ ...base, method: 'GET', path: '/', headers: {} }));
  assert.throws(() => signHeaders({ ...base, method: 'GET', path: '/', headers: { Host: host }, date: '2013-05-24' }));
  assert.throws(() => presign({ ...base, host, path: '/k', expires: 1, date: 'x' }));
});
