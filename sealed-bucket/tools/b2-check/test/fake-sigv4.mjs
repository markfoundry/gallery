// How the fake B2 checks a signature, from what arrived. The header form is copied from js/test/helpers/fake-s3.mjs and taught the
// payload hash a write declares (that fake knows only empty bodies); the presigned form is that fake's own, wrapped.

import { createHash, createHmac } from 'node:crypto';

import { FakeS3 } from '../../../js/test/helpers/fake-s3.mjs';

const uriEncode = (s, slash) => [...Buffer.from(s, 'utf8')].map((b) => (/[A-Za-z0-9\-._~]/.test(String.fromCharCode(b)) || (slash && b === 0x2f) ? String.fromCharCode(b) : `%${b.toString(16).toUpperCase().padStart(2, '0')}`)).join('');

/** Milliseconds of an `x-amz-date`. */
export const amzMs = (d) => Date.UTC(+d.slice(0, 4), +d.slice(4, 6) - 1, +d.slice(6, 8), +d.slice(9, 11), +d.slice(11, 13), +d.slice(13, 15));

/** The key of a header-signed request when its signature holds: `{ key }`, or `{ status, code }` of the refusal. */
export function verifyHeader({ method, url, headers, keys, region }) {
  const m = /^AWS4-HMAC-SHA256 Credential=([^/]+)\/(\d{8})\/([^/]+)\/s3\/aws4_request, SignedHeaders=([a-z0-9;-]+), Signature=([0-9a-f]{64})$/.exec(headers.get('authorization') ?? '');
  if (!m) return { status: 403, code: 'AccessDenied' };
  const key = keys.find((k) => k.id === m[1] && !k.deleted);
  if (!key) return { status: 403, code: 'InvalidAccessKeyId' };
  const date = headers.get('x-amz-date') ?? '';
  const hash = headers.get('x-amz-content-sha256');
  const signed = m[4].split(';');
  const bad = { status: 403, code: 'SignatureDoesNotMatch' };
  if (m[3] !== region || !date.startsWith(m[2]) || !hash) return bad;
  for (const must of ['host', 'x-amz-date', 'x-amz-content-sha256', ...(headers.has('range') ? ['range'] : [])]) if (!signed.includes(must)) return bad;
  const path = url.pathname.split('/').map((p) => uriEncode(decodeURIComponent(p), false)).join('/');
  const query = url.search
    ? url.search.slice(1).split('&').map((p) => p.split(/=(.*)/s).slice(0, 2).map((x) => uriEncode(decodeURIComponent(x ?? ''), false)))
      .sort((a, b) => (a[0] === b[0] ? (a[1] < b[1] ? -1 : 1) : a[0] < b[0] ? -1 : 1)).map(([n, v]) => `${n}=${v}`).join('&')
    : '';
  const lines = signed.map((n) => `${n}:${(n === 'host' ? url.host : headers.get(n) ?? '').trim().replace(/ +/g, ' ')}`);
  const canonical = [method, path, query, ...lines, '', m[4], hash].join('\n');
  const scope = `${m[2]}/${region}/s3/aws4_request`;
  const toSign = `AWS4-HMAC-SHA256\n${date}\n${scope}\n${createHash('sha256').update(canonical).digest('hex')}`;
  let k = createHmac('sha256', `AWS4${key.secret}`).update(m[2]).digest();
  for (const part of [region, 's3', 'aws4_request']) k = createHmac('sha256', k).update(part).digest();
  return createHmac('sha256', k).update(toSign).digest('hex') === m[5] ? { key, date, hash, signature: m[5] } : bad;
}

/** The key of a presigned request when its signature holds (FakeS3's own check), or null. */
export function verifyPresigned({ method, url, keys, region, host, bucket }) {
  const id = (url.searchParams.get('X-Amz-Credential') ?? '').split('/')[0];
  const key = keys.find((k) => k.id === id);
  if (!key) return null;
  return new FakeS3({ host, region, bucket, keyId: key.id, secret: key.secret }).verifiedPresigned(method, url) ? key : null;
}
