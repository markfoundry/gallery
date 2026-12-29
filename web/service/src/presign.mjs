import crypto from 'node:crypto';

const hmac = (key, text) => crypto.createHmac('sha256', key).update(text, 'utf8').digest();

/** RFC 3986 percent-encoding as S3 SigV4 wants it: only A-Z a-z 0-9 - _ . ~ stay, and `/` stays in a path. */
export function encode(text, keepSlash = false) {
  let out = '';
  for (const byte of Buffer.from(text, 'utf8')) {
    const c = String.fromCharCode(byte);
    out += /[A-Za-z0-9\-_.~]/.test(c) || (keepSlash && c === '/') ? c : `%${byte.toString(16).toUpperCase().padStart(2, '0')}`;
  }
  return out;
}

const amzDate = (ms) => new Date(ms).toISOString().replace(/[-:]|\.\d{3}/g, '');

/** A SigV4 query-string presigned GET URL, signing only the `host` header with an unsigned payload. */
export function presignGet({ host, path, region, keyId, secret, nowMs, expires }) {
  const date = amzDate(nowMs);
  const day = date.slice(0, 8);
  const scope = `${day}/${region}/s3/aws4_request`;
  const query = [
    'X-Amz-Algorithm=AWS4-HMAC-SHA256',
    `X-Amz-Credential=${encode(`${keyId}/${scope}`)}`,
    `X-Amz-Date=${date}`,
    `X-Amz-Expires=${expires}`,
    'X-Amz-SignedHeaders=host',
  ].join('&'); // already in sorted name order
  const canonicalPath = encode(path, true);
  const canonical = ['GET', canonicalPath, query, `host:${host}\n`, 'host', 'UNSIGNED-PAYLOAD'].join('\n');
  const toSign = ['AWS4-HMAC-SHA256', date, scope, crypto.createHash('sha256').update(canonical).digest('hex')].join('\n');
  let key = hmac(`AWS4${secret}`, day);
  for (const part of [region, 's3', 'aws4_request']) key = hmac(key, part);
  const signature = crypto.createHmac('sha256', key).update(toSign).digest('hex');
  return `https://${host}${canonicalPath}?${query}&X-Amz-Signature=${signature}`;
}

/** Seconds a URL for a share may live: at most 600, at most what the share has left (rounded down), at least 1. */
export function urlSeconds(expMs, nowMs) {
  if (expMs === 0) return 600;
  return Math.max(1, Math.min(600, Math.floor((expMs - nowMs) / 1000)));
}

/** Builds the presigner the handler uses: path style `https://<endpoint>/<bucket>/<prefix><key>`. */
export function createPresigner({ endpoint, region, bucket, prefix, getCredentials }) {
  return (key, nowMs, expires) => {
    const { keyId, secret } = getCredentials();
    return presignGet({ host: endpoint, path: `/${bucket}/${prefix}${key}`, region, keyId, secret, nowMs, expires });
  };
}
