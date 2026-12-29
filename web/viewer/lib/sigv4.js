// AWS Signature Version 4, header form, over WebCrypto: a pure function of the request and the time, as the app's SigV4.
// Path style and the real payload hash (a GET or HEAD carries the hash of an empty body); never UNSIGNED-PAYLOAD.

import { utf8 } from './bytes.js';
import { toHex } from './hex.js';

const subtle = globalThis.crypto.subtle;

/** The SHA-256 of an empty body, the payload hash of every GET. */
export const EMPTY_SHA256 = 'e3b0c44298fc1c149afbf4c8996fb92427ae41e4649b934ca495991b7852b855';

/** Lower-case hex SHA-256 of `bytes`. */
export const sha256Hex = async (bytes) => toHex(new Uint8Array(await subtle.digest('SHA-256', bytes)));

function encode(text, keepSlash) {
  let out = '';
  for (const b of utf8(text)) {
    const c = String.fromCharCode(b);
    out += /[A-Za-z0-9\-._~]/.test(c) || (keepSlash && c === '/') ? c : '%' + b.toString(16).toUpperCase().padStart(2, '0');
  }
  return out;
}

/** The path as it is sent and signed: every byte but `A-Za-z0-9-._~` and `/` is `%XX`. */
export const encodePath = (path) => encode(path, true);

/** One name or value of a query: as `encodePath`, and `/` is encoded too. */
export const encodeQueryPart = (text) => encode(text, false);

/** `name=value` pairs, each part encoded, sorted by name and then value; a name with no value keeps its `=`. */
export function canonicalQuery(pairs) {
  return pairs
    .map(([n, v]) => [encodeQueryPart(n), encodeQueryPart(v)])
    .sort((x, y) => (x[0] === y[0] ? (x[1] < y[1] ? -1 : x[1] > y[1] ? 1 : 0) : x[0] < y[0] ? -1 : 1))
    .map(([n, v]) => `${n}=${v}`)
    .join('&');
}

/** `yyyyMMddTHHmmssZ` of a time in milliseconds. */
export const amzDate = (ms) => new Date(ms).toISOString().replace(/[-:]/g, '').replace(/\.\d{3}/, '');

async function hmac(raw, data) {
  const k = await subtle.importKey('raw', raw, { name: 'HMAC', hash: 'SHA-256' }, false, ['sign']);
  return new Uint8Array(await subtle.sign('HMAC', k, utf8(data)));
}

/**
 * The headers that sign a request: `x-amz-date`, `x-amz-content-sha256` and `authorization`, with the signed header list and the
 * signature. `headers` must hold `host`; every name is signed in lower case. `path` is the raw path, starting with `/`.
 */
export async function sign({ keyId, secret, region, method, path, query = [], headers, payloadSha256, amzDate: date, service = 's3' }) {
  if (!/^\d{8}T\d{6}Z$/.test(date)) throw new Error('sign: a bad date');
  const all = new Map(Object.entries(headers).map(([k, v]) => [k.toLowerCase(), String(v)]));
  if (!all.has('host')) throw new Error('sign: host is signed');
  all.set('x-amz-date', date);
  all.set('x-amz-content-sha256', payloadSha256);
  const names = [...all.keys()].sort();
  const signedHeaders = names.join(';');
  const canonical = [
    method,
    encodePath(path),
    canonicalQuery(query),
    ...names.map((n) => `${n}:${all.get(n).trim().replace(/ +/g, ' ')}`),
    '',
    signedHeaders,
    payloadSha256,
  ].join('\n');
  const day = date.slice(0, 8);
  const scope = `${day}/${region}/${service}/aws4_request`;
  const toSign = `AWS4-HMAC-SHA256\n${date}\n${scope}\n${await sha256Hex(utf8(canonical))}`;
  let k = await hmac(utf8('AWS4' + secret), day);
  for (const part of [region, service, 'aws4_request']) k = await hmac(k, part);
  const signature = toHex(await hmac(k, toSign));
  k.fill(0);
  return {
    headers: { 'x-amz-date': date, 'x-amz-content-sha256': payloadSha256, authorization: `AWS4-HMAC-SHA256 Credential=${keyId}/${scope}, SignedHeaders=${signedHeaders}, Signature=${signature}` },
    signedHeaders,
    signature,
  };
}
