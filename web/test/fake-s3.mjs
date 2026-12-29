// An in-process S3 for the tests, reached through its own `fetch`: path style, ListObjectsV2 with pages, ranged GETs answered
// 206 with Content-Range, and every request's Signature V4 verified from what arrived, on node:crypto (not the viewer's code).
// Fault switches make it ignore Range, say a wrong total, answer another status, or refuse with 403. A presigned request (the query
// carries X-Amz-Signature) is verified the same way and refused with 403 once its own date plus X-Amz-Expires has passed on `now`.

import { createHash, createHmac } from 'node:crypto';

const EMPTY = createHash('sha256').update('').digest('hex');
const amzMs = (d) => Date.UTC(+d.slice(0, 4), +d.slice(4, 6) - 1, +d.slice(6, 8), +d.slice(9, 11), +d.slice(11, 13), +d.slice(13, 15));
const uriEncode = (s, slash) => [...Buffer.from(s, 'utf8')].map((b) => (/[A-Za-z0-9\-._~]/.test(String.fromCharCode(b)) || (slash && b === 0x2f) ? String.fromCharCode(b) : `%${b.toString(16).toUpperCase().padStart(2, '0')}`)).join('');
const escapeXml = (s) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
const xmlError = (code) => `<?xml version="1.0" encoding="UTF-8"?><Error><Code>${code}</Code><Message>no</Message></Error>`;

export class FakeS3 {
  constructor({ host = 's3.us-west-004.fake.invalid', region = 'us-west-004', bucket = 'photos', keyId, secret, pageSize = 1000 }) {
    Object.assign(this, { host, region, bucket, keyId, secret, pageSize });
    /** Full key to bytes. */
    this.objects = new Map();
    /** Every request: `{ method, key, query, range, status }` (key null for the bucket). */
    this.requests = [];
    /** What a request did that the viewer must never do (an option, a header, a write); the tests expect none. */
    this.problems = [];
    this.badSignatures = 0;
    /** `{ kind: 'ignore-range' | 'wrong-total' | 'status' | 'forbidden', status, when(key) }`, or null. */
    this.fault = null;
    /** A test's own listing page (xml), when it wants a hostile one: `(prefix, token) => xml | null`. */
    this.listing = null;
    /** The clock a presigned address's end is checked against (a test sets it). */
    this.now = () => Date.now();
    this.fetch = this.fetch.bind(this);
  }

  /** Puts `bucket` (a Map of names to bytes) under `prefix`. */
  load(bucket, prefix = '') {
    for (const [k, v] of bucket) this.objects.set(prefix + k, v);
    return this;
  }

  async fetch(input, init = {}) {
    const url = new URL(input);
    const headers = new Headers(init.headers);
    const method = init.method ?? 'GET';
    if (init.redirect !== 'error' || init.credentials !== 'omit' || init.referrerPolicy !== 'no-referrer') this.problems.push('unsafe fetch options');
    for (const h of ['cookie', 'referer', 'user-agent', 'origin']) if (headers.has(h)) this.problems.push(`sent ${h}`);
    if (url.protocol !== 'https:' || url.host !== this.host) this.problems.push('another address');
    const parts = url.pathname.split('/').slice(1).map(decodeURIComponent);
    const key = parts.length > 1 ? parts.slice(1).join('/') : null;
    const query = url.search ? url.search.slice(1).split('&').map((p) => p.split(/=(.*)/s).slice(0, 2).map(decodeURIComponent)) : [];
    const record = { method, key, query: Object.fromEntries(query), range: headers.get('range') };
    this.requests.push(record);
    const answer = (status, body, extra = {}) => {
      record.status = status;
      return new Response(body, { status, headers: extra });
    };
    const presigned = url.searchParams.has('X-Amz-Signature');
    if (presigned && headers.has('authorization')) this.problems.push('both kinds of signature');
    if (!(presigned ? this.verifiedPresigned(method, url) : this.verified(method, url, headers))) {
      this.badSignatures++;
      return answer(403, xmlError('SignatureDoesNotMatch'));
    }
    if (presigned && this.now() > amzMs(url.searchParams.get('X-Amz-Date')) + Number(url.searchParams.get('X-Amz-Expires')) * 1000) {
      return answer(403, xmlError('AccessDenied'));
    }
    if (method !== 'GET') {
      this.problems.push(`a ${method}`);
      return answer(403, xmlError('AccessDenied'));
    }
    if (parts[0] !== this.bucket) return answer(404, xmlError('NoSuchBucket'));
    const f = this.fault && (this.fault.when ?? (() => true))(key) ? this.fault : null;
    if (f?.kind === 'forbidden') return answer(403, xmlError('AccessDenied'));
    if (f?.kind === 'status') return answer(f.status, xmlError('InternalError'));
    if (key === null) return answer(200, this.list(record.query), { 'content-type': 'application/xml' });
    const body = this.objects.get(key);
    if (!body) return answer(404, xmlError('NoSuchKey'));
    const m = /^bytes=(\d+)-(\d+)$/.exec(record.range ?? '');
    if (!m || f?.kind === 'ignore-range') return answer(200, body.slice(), { 'content-length': String(body.length) });
    const [from, to] = [Number(m[1]), Math.min(Number(m[2]), body.length - 1)];
    if (from >= body.length) return answer(416, xmlError('InvalidRange'), { 'content-range': `bytes */${body.length}` });
    const total = f?.kind === 'wrong-total' ? body.length + 1 : body.length;
    return answer(206, body.slice(from, to + 1), { 'content-range': `bytes ${from}-${to}/${total}` });
  }

  list(q) {
    if (q['list-type'] !== '2') return xmlError('NotImplemented');
    const own = this.listing?.(q.prefix ?? '', q['continuation-token'] ?? null);
    if (own) return own;
    const keys = [...this.objects.keys()].filter((k) => k.startsWith(q.prefix ?? '')).sort((a, b) => Buffer.compare(Buffer.from(a), Buffer.from(b)));
    const after = q['continuation-token'] ? Buffer.from(q['continuation-token'], 'base64url').toString('utf8') : null;
    const rest = after === null ? keys : keys.filter((k) => Buffer.compare(Buffer.from(k), Buffer.from(after)) > 0);
    const page = rest.slice(0, Math.min(this.pageSize, Number(q['max-keys'] ?? 1000)));
    const more = rest.length > page.length;
    const contents = page.map((k) => `<Contents><Key>${escapeXml(k)}</Key><Size>${this.objects.get(k).length}</Size></Contents>`).join('');
    const token = more ? `<NextContinuationToken>${Buffer.from(page.at(-1)).toString('base64url')}</NextContinuationToken>` : '';
    return `<?xml version="1.0" encoding="UTF-8"?><ListBucketResult><IsTruncated>${more}</IsTruncated>${contents}${token}</ListBucketResult>`;
  }

  /** Signature V4 of a presigned GET as it arrived: the query without the signature, `host` signed, an unsigned payload. */
  verifiedPresigned(method, url) {
    const q = url.searchParams;
    const credential = (q.get('X-Amz-Credential') ?? '').split('/');
    const date = q.get('X-Amz-Date') ?? '';
    if (q.get('X-Amz-Algorithm') !== 'AWS4-HMAC-SHA256' || q.get('X-Amz-SignedHeaders') !== 'host' || credential.length !== 5) return false;
    const [id, day, region, service, end] = credential;
    if (id !== this.keyId || region !== this.region || service !== 's3' || end !== 'aws4_request' || !date.startsWith(day)) return false;
    const path = url.pathname.split('/').map((p) => uriEncode(decodeURIComponent(p), false)).join('/');
    const query = url.search.slice(1).split('&').map((p) => p.split(/=(.*)/s).slice(0, 2).map((x) => uriEncode(decodeURIComponent(x ?? ''), false)))
      .filter(([n]) => n !== 'X-Amz-Signature').sort((a, b) => (a[0] === b[0] ? (a[1] < b[1] ? -1 : 1) : a[0] < b[0] ? -1 : 1)).map(([n, v]) => `${n}=${v}`).join('&');
    const canonical = [method, path, query, `host:${url.host}`, '', 'host', 'UNSIGNED-PAYLOAD'].join('\n');
    const scope = `${day}/${region}/s3/aws4_request`;
    const toSign = `AWS4-HMAC-SHA256\n${date}\n${scope}\n${createHash('sha256').update(canonical).digest('hex')}`;
    let k = createHmac('sha256', `AWS4${this.secret}`).update(day).digest();
    for (const part of [region, 's3', 'aws4_request']) k = createHmac('sha256', k).update(part).digest();
    return createHmac('sha256', k).update(toSign).digest('hex') === q.get('X-Amz-Signature');
  }

  /** Signature V4 of the request as it arrived, computed here from its address and headers alone. */
  verified(method, url, headers) {
    const m = /^AWS4-HMAC-SHA256 Credential=([^/]+)\/(\d{8})\/([^/]+)\/s3\/aws4_request, SignedHeaders=([a-z0-9;-]+), Signature=([0-9a-f]{64})$/.exec(headers.get('authorization') ?? '');
    const date = headers.get('x-amz-date') ?? '';
    if (!m || m[1] !== this.keyId || m[3] !== this.region || !date.startsWith(m[2]) || headers.get('x-amz-content-sha256') !== EMPTY) return false;
    const signed = m[4].split(';');
    for (const must of ['host', 'x-amz-date', 'x-amz-content-sha256', ...(headers.has('range') ? ['range'] : [])]) if (!signed.includes(must)) return false;
    const path = url.pathname.split('/').map((p) => uriEncode(decodeURIComponent(p), false)).join('/');
    const query = url.search
      ? url.search.slice(1).split('&').map((p) => p.split(/=(.*)/s).slice(0, 2).map((x) => uriEncode(decodeURIComponent(x ?? ''), false)))
        .sort((a, b) => (a[0] === b[0] ? (a[1] < b[1] ? -1 : 1) : a[0] < b[0] ? -1 : 1)).map(([n, v]) => `${n}=${v}`).join('&')
      : '';
    const lines = signed.map((n) => `${n}:${(n === 'host' ? url.host : headers.get(n) ?? '').trim().replace(/ +/g, ' ')}`);
    const canonical = [method, path, query, ...lines, '', m[4], EMPTY].join('\n');
    const scope = `${m[2]}/${this.region}/s3/aws4_request`;
    const toSign = `AWS4-HMAC-SHA256\n${date}\n${scope}\n${createHash('sha256').update(canonical).digest('hex')}`;
    let k = createHmac('sha256', `AWS4${this.secret}`).update(m[2]).digest();
    for (const part of [this.region, 's3', 'aws4_request']) k = createHmac('sha256', k).update(part).digest();
    return createHmac('sha256', k).update(toSign).digest('hex') === m[5];
  }
}
