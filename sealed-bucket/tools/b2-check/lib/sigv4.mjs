// AWS Signature Version 4 for S3 on node:crypto, written for this check alone: it shares no code with the app or the viewer,
// because the point is to test the provider, not them. Header form and query (presigned) form, path style, pure functions of
// their input (the time comes in as an `x-amz-date` string).

import { createHash, createHmac } from 'node:crypto';

/** The payload hash of an empty body. */
export const EMPTY_SHA256 = createHash('sha256').update('').digest('hex');

/** Lower-case hex SHA-256 of a Buffer or string. */
export const sha256Hex = (data) => createHash('sha256').update(data).digest('hex');

/** SigV4 URI encoding: `A-Za-z0-9-._~` stay, every other UTF-8 byte is `%XX`; `/` stays only when `keepSlash`. */
export function uriEncode(text, keepSlash = false) {
  let out = '';
  for (const b of Buffer.from(String(text), 'utf8')) {
    const c = String.fromCharCode(b);
    out += /[A-Za-z0-9\-._~]/.test(c) || (keepSlash && c === '/') ? c : `%${b.toString(16).toUpperCase().padStart(2, '0')}`;
  }
  return out;
}

/** A query as it is signed and sent: each name and value encoded, sorted by name then value; a name with no value keeps its `=`. */
export function canonicalQuery(pairs) {
  return pairs
    .map(([n, v]) => [uriEncode(n), uriEncode(v ?? '')])
    .sort(([a, x], [b, y]) => (a < b ? -1 : a > b ? 1 : x < y ? -1 : x > y ? 1 : 0))
    .map(([n, v]) => `${n}=${v}`)
    .join('&');
}

/** `yyyyMMddTHHmmssZ` of a time in milliseconds. */
export const amzDate = (ms) => new Date(ms).toISOString().replace(/\.\d{3}Z$/, 'Z').replace(/[-:]/g, '');

function signature(secret, region, date, canonical) {
  if (!/^\d{8}T\d{6}Z$/.test(date)) throw new Error('sign: a bad date');
  const day = date.slice(0, 8);
  const scope = `${day}/${region}/s3/aws4_request`;
  const toSign = ['AWS4-HMAC-SHA256', date, scope, sha256Hex(canonical)].join('\n');
  let k = createHmac('sha256', `AWS4${secret}`).update(day).digest();
  for (const part of [region, 's3', 'aws4_request']) k = createHmac('sha256', k).update(part).digest();
  return { scope, sig: createHmac('sha256', k).update(toSign).digest('hex') };
}

/**
 * Header form. Every header in `headers` is signed (names in lower case, values trimmed, inner runs of spaces made one) and
 * `host` must be one of them. Returns the headers to send: those, `x-amz-date`, `x-amz-content-sha256` and `authorization`.
 * `path` is the raw path (`/bucket/key`), encoded here.
 */
export function signHeaders({ keyId, secret, region, method, path, query = [], headers, payloadHash, date }) {
  const all = new Map(Object.entries(headers).map(([n, v]) => [n.toLowerCase(), String(v).trim().replace(/ +/g, ' ')]));
  if (!all.has('host')) throw new Error('sign: host must be signed');
  all.set('x-amz-date', date);
  all.set('x-amz-content-sha256', payloadHash);
  const names = [...all.keys()].sort();
  const signedHeaders = names.join(';');
  const canonical = [method, uriEncode(path, true), canonicalQuery(query), ...names.map((n) => `${n}:${all.get(n)}`), '', signedHeaders, payloadHash].join('\n');
  const { scope, sig } = signature(secret, region, date, canonical);
  const out = Object.fromEntries(all);
  out.authorization = `AWS4-HMAC-SHA256 Credential=${keyId}/${scope}, SignedHeaders=${signedHeaders}, Signature=${sig}`;
  return { headers: out, signedHeaders, signature: sig };
}

/**
 * Query form: the full https address of a `method` (GET by default) of `path` on `host`, signing `host` only, with an unsigned
 * payload, living `expires` seconds from `date`; the signature is the last field.
 */
export function presign({ keyId, secret, region, host, path, expires, date, method = 'GET' }) {
  const day = date.slice(0, 8);
  const query = [
    ['X-Amz-Algorithm', 'AWS4-HMAC-SHA256'],
    ['X-Amz-Credential', `${keyId}/${day}/${region}/s3/aws4_request`],
    ['X-Amz-Date', date],
    ['X-Amz-Expires', String(expires)],
    ['X-Amz-SignedHeaders', 'host'],
  ];
  const signedQuery = canonicalQuery(query);
  const canonical = [method, uriEncode(path, true), signedQuery, `host:${host}`, '', 'host', 'UNSIGNED-PAYLOAD'].join('\n');
  const { sig } = signature(secret, region, date, canonical);
  return { url: `https://${host}${uriEncode(path, true)}?${signedQuery}&X-Amz-Signature=${sig}`, signature: sig };
}
