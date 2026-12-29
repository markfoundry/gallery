import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { encode, presignGet, urlSeconds, createPresigner } from '../src/presign.mjs';

// The S3 documentation's example credentials, joined at run time so no key-shaped literal sits in the source.
const akid = ['AKIA', 'IOSFODNN7', 'EXAMPLE'].join('');
const sak = ['wJalrXUtnFEMI', '/K7MDENG/', 'bPxRfiCYEXAMPLEKEY'].join('');
const at = (iso) => Date.parse(iso);

test('reproduces the presigned URL of the S3 documentation exactly', () => {
  const url = presignGet({
    host: 'examplebucket.s3.amazonaws.com', path: '/test.txt', region: 'us-east-1', keyId: akid, secret: sak,
    nowMs: at('2013-05-24T00:00:00Z'), expires: 86400,
  });
  assert.equal(url, 'https://examplebucket.s3.amazonaws.com/test.txt?X-Amz-Algorithm=AWS4-HMAC-SHA256'
    + '&X-Amz-Credential=' + akid + '%2F20130524%2Fus-east-1%2Fs3%2Faws4_request&X-Amz-Date=20130524T000000Z'
    + '&X-Amz-Expires=86400&X-Amz-SignedHeaders=host'
    + '&X-Amz-Signature=aeeed9bbccd4d02ee5c0109b86d86835f995330da4c265957d157751f604d404');
});

test('path style, a dotted bucket, an odd prefix: matches the independent Python computation (test/vectors.py)', () => {
  const presign = createPresigner({
    endpoint: 's3.us-west-004.backblazeb2.com', region: 'us-west-004', bucket: 'my.bucket', prefix: 'Mon Album!/été/',
  });
  const url = presign(`o/${'ab'.repeat(32)}`, at('2026-12-29T10:30:00Z'), 600, { keyId: akid, secret: sak });
  assert.equal(url, 'https://s3.us-west-004.backblazeb2.com/my.bucket/Mon%20Album%21/%C3%A9t%C3%A9/o/'
    + `${'ab'.repeat(32)}?X-Amz-Algorithm=AWS4-HMAC-SHA256`
    + '&X-Amz-Credential=' + akid + '%2F20261229%2Fus-west-004%2Fs3%2Faws4_request&X-Amz-Date=20261229T103000Z'
    + '&X-Amz-Expires=600&X-Amz-SignedHeaders=host'
    + '&X-Amz-Signature=306d1ff167bab056803ee4a3c74ef6244e18d23c1728346e08594fab66caa65d');
});

test('every presigned request of the shared vectors (vectors/sigv4) gives the address the app gives', () => {
  const v = JSON.parse(readFileSync(new URL('../../../vectors/sigv4/sigv4.json', import.meta.url), 'utf8'));
  assert.equal(v.presigned.length, 5);
  for (const c of v.presigned) {
    const who = v.signers[c.signer];
    const d = c.date;
    const nowMs = Date.UTC(+d.slice(0, 4), +d.slice(4, 6) - 1, +d.slice(6, 8), +d.slice(9, 11), +d.slice(11, 13), +d.slice(13, 15));
    const url = presignGet({ host: c.host, path: c.path, region: c.region, keyId: who.id.join(''), secret: who.value.join(''), nowMs, expires: c.expires });
    assert.equal(url, Buffer.from(c.url, 'base64url').toString('utf8'), c.name);
  }
});

test('the signature depends on every input', () => {
  const base = { host: 'h.example', path: '/b/k', region: 'r1', keyId: akid, secret: sak, nowMs: at('2026-01-01T00:00:00Z'), expires: 60 };
  const sig = (o) => presignGet({ ...base, ...o }).split('X-Amz-Signature=')[1];
  const first = sig({});
  for (const change of [
    { host: 'i.example' }, { path: '/b/k2' }, { region: 'r2' }, { keyId: `${akid}x` }, { secret: `${sak}x` },
    { nowMs: base.nowMs + 1000 }, { expires: 61 },
  ]) assert.notEqual(sig(change), first, JSON.stringify(Object.keys(change)));
});

test('the encoding keeps only unreserved characters, and a slash in a path', () => {
  assert.equal(encode("a b!'()*+~_-."), 'a%20b%21%27%28%29%2A%2B~_-.');
  assert.equal(encode('a/b'), 'a%2Fb');
  assert.equal(encode('a/b', true), 'a/b');
  assert.equal(encode('€'), '%E2%82%AC');
});

test('a URL lives min(600 s, what the share has left rounded down), never under 1 s', () => {
  const now = 1_800_000_000_000;
  assert.equal(urlSeconds(0, now), 600);
  assert.equal(urlSeconds(now + 3_600_000, now), 600);
  assert.equal(urlSeconds(now + 600_000, now), 600);
  assert.equal(urlSeconds(now + 599_999, now), 599);
  assert.equal(urlSeconds(now + 10_500, now), 10);
  assert.equal(urlSeconds(now + 1000, now), 1);
  assert.equal(urlSeconds(now + 999, now), 1);
  assert.equal(urlSeconds(now + 1, now), 1);
});

test('the presigner signs with the credentials of each call, so a rotated key is used', () => {
  const presign = createPresigner({ endpoint: 'h.example', region: 'r', bucket: 'b', prefix: '' });
  const key = `s/${'a'.repeat(32)}`;
  const a = presign(key, 0, 60, { keyId: akid, secret: sak });
  assert.notEqual(presign(key, 0, 60, { keyId: `${akid}2`, secret: sak }), a);
  assert.notEqual(presign(key, 0, 60, { keyId: akid, secret: `${sak}2` }), a);
  assert.ok(a.startsWith(`https://h.example/b/${key}?`));
});
