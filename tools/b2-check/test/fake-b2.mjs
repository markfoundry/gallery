// An in-process B2 for the check's tests, reached through its own `transport` (no socket): path style, names that keep every
// version (a DELETE by name adds a delete marker), multipart, ranged and presigned reads, a CORS rule, and fault switches
// that make it misbehave the ways the check must notice. `clock` is the time it checks links and dates against.

import { createHash, randomBytes } from 'node:crypto';

import { amzMs, verifyHeader, verifyPresigned } from './fake-sigv4.mjs';

const md5 = (b) => createHash('md5').update(b).digest('hex');
const sha256 = (b) => createHash('sha256').update(b).digest('hex');
const xml = (inner) => Buffer.from(`<?xml version="1.0" encoding="UTF-8"?>${inner}`);
const fail = (status, code) => ({ status, headers: { 'content-type': 'application/xml' }, body: xml(`<Error><Code>${code}</Code><Message>no</Message></Error>`) });
const ok = (status, body = Buffer.alloc(0), headers = {}) => ({ status, headers, body: Buffer.isBuffer(body) ? body : xml(body) });

export class FakeB2 {
  constructor({ host, region, bucket, keys }) {
    Object.assign(this, { host, region, bucket, keys });
    /** Name to its versions, oldest first: `{ id, body, type, meta, etag, marker }`. */
    this.names = new Map();
    /** Upload id to `{ key, parts: Map(number, { body, etag }) }`. */
    this.uploads = new Map();
    /** Names of the misbehaviours switched on. */
    this.faults = new Set();
    /** `{ origins, methods, headers, expose, maxAge, onErrors }`, or null for a bucket with no CORS rule. */
    this.cors = null;
    // A quarter past a second, as a real clock mostly is (Date counts whole seconds).
    this.clock = Date.UTC(2026, 11, 29, 10, 0, 0) + 250;
    this.skewMs = 0;
    this.maxExpires = 604800;
    this.requests = [];
    /** Every signature that arrived, so a test can look for it in the output. */
    this.signatures = new Set();
    /** `(request) => message | null`: a message makes the transport throw it, as a dropped connection would. */
    this.throwWhen = null;
    this.onRequest = null;
    this.transport = this.transport.bind(this);
  }

  /** Versions and open uploads left under `prefix`. */
  remaining(prefix) {
    let n = 0;
    for (const [k, v] of this.names) if (k.startsWith(prefix)) n += v.length;
    for (const u of this.uploads.values()) if (u.key.startsWith(prefix)) n++;
    return n;
  }

  async transport({ method, url, headers, body }) {
    const u = new URL(url);
    const h = new Map(Object.entries(headers).map(([k, v]) => [k.toLowerCase(), String(v)]));
    const rec = { method, url: u, headers: h, status: 0 };
    this.requests.push(rec);
    this.onRequest?.(rec);
    const thrown = this.throwWhen?.(rec);
    if (thrown) throw new Error(thrown);
    if (u.host !== this.host || u.protocol !== 'https:') throw new Error('the fake was asked for another address');
    const sig = u.searchParams.get('X-Amz-Signature') ?? /Signature=([0-9a-f]+)/.exec(h.get('authorization') ?? '')?.[1];
    if (sig) this.signatures.add(sig);
    const res = this.handle(method, u, h, body ?? Buffer.alloc(0));
    rec.status = res.status;
    res.headers.date = new Date(this.clock + this.skewMs).toUTCString();
    this.addCors(res, h);
    if (method === 'HEAD') res.body = Buffer.alloc(0);
    return res;
  }

  handle(method, u, h, body) {
    if ((this.faults.has('slowdown-once') && !this.slowed && method === 'PUT') || (this.faults.has('slowdown-always') && method === 'PUT')) {
      this.slowed = true;
      return { ...fail(503, 'SlowDown'), headers: { 'retry-after': '2' } };
    }
    if (this.faults.has('redirect')) return ok(301, Buffer.alloc(0), { location: 'https://s3.other-1.backblazeb2.com/' });
    if (method === 'OPTIONS') return this.preflight(h);
    const q = u.searchParams;
    let who;
    if (q.has('X-Amz-Signature')) {
      who = verifyPresigned({ method, url: u, keys: this.keys, region: this.region, host: this.host, bucket: this.bucket });
      if (!who) return fail(403, 'SignatureDoesNotMatch');
      if (who.deleted) return fail(401, 'InvalidAccessKeyId');
      const life = Number(q.get('X-Amz-Expires'));
      if (life > this.maxExpires) return fail(400, 'AuthorizationQueryParametersError');
      if (this.clock > amzMs(q.get('X-Amz-Date')) + life * 1000 && !this.faults.has('accept-expired')) return fail(403, 'AccessDenied');
      if (method !== 'GET' && method !== 'HEAD') return fail(403, 'AccessDenied');
    } else {
      const v = verifyHeader({ method, url: u, headers: h, keys: this.keys, region: this.region });
      if (!v.key) return fail(v.status, v.code);
      if (Math.abs(this.clock - amzMs(v.date)) > 15 * 60 * 1000) return fail(403, 'RequestTimeTooSkewed');
      if (v.hash !== 'UNSIGNED-PAYLOAD' && v.hash !== sha256(body) && !this.faults.has('accept-bad-hash')) return fail(400, 'XAmzContentSHA256Mismatch');
      who = v.key;
    }
    const parts = u.pathname.split('/').slice(1).map(decodeURIComponent);
    if (parts[0] !== this.bucket) return fail(404, 'NoSuchBucket');
    return parts.length > 1 ? this.object(method, parts.slice(1).join('/'), q, h, body, who) : this.bucketLevel(method, q, who);
  }

  bucketLevel(method, q, who) {
    const prefix = q.get('prefix') ?? '';
    if (method !== 'GET') return fail(405, 'MethodNotAllowed');
    if (q.get('list-type') === '2') {
      if (this.faults.has('list-403') || (!q.has('prefix') && who.prefixOnly)) return fail(403, 'AccessDenied');
      const keys = [...this.names].filter(([k, v]) => k.startsWith(prefix) && !v.at(-1).marker).map(([k]) => k).sort().slice(0, Number(q.get('max-keys') ?? 1000));
      return ok(200, `<ListBucketResult><KeyCount>${keys.length}</KeyCount>${keys.map((k) => `<Contents><Key>${k}</Key></Contents>`).join('')}</ListBucketResult>`);
    }
    if (q.has('versions')) return this.faults.has('versions-501') ? fail(501, 'NotImplemented') : ok(200, this.faults.has('versions-empty') ? '<ListVersionsResult><IsTruncated>false</IsTruncated></ListVersionsResult>' : this.versionsXml(prefix, q));
    if (q.has('uploads')) {
      const ups = [...this.uploads].filter(([, x]) => x.key.startsWith(prefix)).map(([id, x]) => `<Upload><Key>${x.key}</Key><UploadId>${id}</UploadId><Initiator><ID>${who.id}</ID></Initiator></Upload>`);
      if (this.faults.has('foreign-upload')) ups.push(`<Upload><Key>${prefix}someone-else.bin</Key><UploadId>other</UploadId></Upload>`);
      return ok(200, `<ListMultipartUploadsResult>${ups.join('')}</ListMultipartUploadsResult>`);
    }
    return fail(400, 'InvalidRequest');
  }

  /** ListObjectVersions with pages of `versionPage` (newest first in each name), and a hostile name outside the prefix on a fault. */
  versionsXml(prefix, q) {
    const all = [];
    for (const [k, vs] of [...this.names].filter(([k]) => k.startsWith(prefix)).sort()) for (const v of [...vs].reverse()) all.push({ k, v });
    if (this.faults.has('foreign-version')) for (const k of ['photos/keep.jpg', `${prefix}../photos/keep.jpg`, `${prefix}./x`]) all.push({ k, v: { id: 'keep-1', marker: false } });
    const at = q.has('key-marker') ? all.findIndex((x) => x.k === q.get('key-marker') && x.v.id === q.get('version-id-marker')) + 1 : 0;
    const page = all.slice(at, at + (this.versionPage ?? 1000));
    const more = at + page.length < all.length;
    const items = page.map(({ k, v }) => (v.marker ? `<DeleteMarker><Key>${k}</Key><VersionId>${v.id}</VersionId></DeleteMarker>` : `<Version><Key>${k}</Key><VersionId>${v.id}</VersionId><Size>${v.body?.length ?? 0}</Size><Owner><ID>owner</ID></Owner></Version>`));
    const next = more ? `<NextKeyMarker>${page.at(-1).k}</NextKeyMarker><NextVersionIdMarker>${page.at(-1).v.id}</NextVersionIdMarker>` : '';
    return `<ListVersionsResult><IsTruncated>${more}</IsTruncated>${items.join('')}${next}</ListVersionsResult>`;
  }

  object(method, key, q, h, body, who) {
    const upload = q.get('uploadId');
    if (method === 'POST' && q.has('uploads')) {
      const id = randomBytes(8).toString('hex');
      this.uploads.set(id, { key, parts: new Map() });
      return ok(200, `<InitiateMultipartUploadResult><Key>${key}</Key><UploadId>${id}</UploadId></InitiateMultipartUploadResult>`);
    }
    if (upload !== null) return this.multipart(method, key, upload, q, body);
    const versions = this.names.get(key) ?? [];
    if (method === 'PUT') {
      if (this.faults.has('put-403')) return fail(403, 'AccessDenied');
      if (h.get('if-none-match') === '*' && versions.length && !versions.at(-1).marker && !this.faults.has('ignore-if-none-match')) return fail(412, 'PreconditionFailed');
      const meta = Object.fromEntries([...h].filter(([n]) => n.startsWith('x-amz-meta-')));
      return this.store(key, { body, type: h.get('content-type') ?? 'binary/octet-stream', meta, etag: md5(body) });
    }
    if (method === 'DELETE') return this.remove(key, q.get('versionId'), who);
    const v = q.has('versionId') ? versions.find((x) => x.id === q.get('versionId')) : versions.at(-1);
    if (!v || v.marker) return fail(404, 'NoSuchKey');
    return this.read(v, h.get('range'), method);
  }

  store(key, v) {
    const all = this.names.get(key) ?? [];
    const id = `4_z${randomBytes(10).toString('hex')}`;
    all.push({ id, ...v });
    this.names.set(key, all);
    return ok(200, Buffer.alloc(0), { etag: `"${v.etag}"`, 'x-amz-version-id': id });
  }

  remove(key, versionId, who) {
    const all = this.names.get(key) ?? [];
    if (versionId === null) {
      if (this.faults.has('delete-noop')) return ok(204);
      if (this.faults.has('hide-is-delete')) this.names.delete(key);
      if (this.faults.has('hide-is-delete') || !all.length) return ok(204);
      const id = `4_m${randomBytes(10).toString('hex')}`;
      all.push({ id, marker: true });
      return ok(204, Buffer.alloc(0), { 'x-amz-version-id': id });
    }
    if (who.canDelete === false || this.faults.has('delete-403')) return fail(403, 'AccessDenied');
    const rest = all.filter((v) => v.id !== versionId);
    if (rest.length) this.names.set(key, rest);
    else this.names.delete(key);
    return ok(204);
  }

  read(v, range, method) {
    const len = v.body.length;
    const meta = this.faults.has('drop-meta') ? {} : v.meta ?? {};
    const base = { etag: `"${v.etag}"`, 'content-type': this.faults.has('wrong-type') ? 'binary/octet-stream' : v.type, 'accept-ranges': 'bytes', ...meta };
    const m = /^bytes=(\d+)-(\d*)$/.exec(range ?? '');
    if (!m || this.faults.has('ignore-range')) return ok(200, Buffer.from(v.body), { ...base, 'content-length': String(this.faults.has('head-length') && method === 'HEAD' ? len + 1 : len) });
    const from = Number(m[1]);
    if (from >= len) return { ...fail(416, 'InvalidRange'), headers: { 'content-range': `bytes */${len}` } };
    const to = m[2] === '' ? len - 1 : Math.min(Number(m[2]), len - 1);
    const total = this.faults.has('wrong-total') ? len + 1 : len;
    return ok(206, Buffer.from(v.body.subarray(from, to + 1)), { ...base, 'content-range': `bytes ${from}-${to}/${total}`, 'content-length': String(to - from + 1) });
  }

  multipart(method, key, id, q, body) {
    const up = this.uploads.get(id);
    if (!up || up.key !== key) return fail(404, 'NoSuchUpload');
    if (method === 'PUT') {
      const etag = md5(body);
      up.parts.set(Number(q.get('partNumber')), { body, etag });
      return ok(200, Buffer.alloc(0), { etag: `"${etag}"` });
    }
    if (method === 'GET') return ok(200, `<ListPartsResult>${[...up.parts].sort((a, b) => a[0] - b[0]).map(([n, p]) => `<Part><PartNumber>${n}</PartNumber><ETag>"${p.etag}"</ETag><Size>${p.body.length}</Size></Part>`).join('')}</ListPartsResult>`);
    if (method === 'DELETE') {
      this.uploads.delete(id);
      return ok(204);
    }
    const asked = [...String(body).matchAll(/<PartNumber>(\d+)<\/PartNumber><ETag>(?:&quot;|")?([0-9a-f]{32})(?:&quot;|")?<\/ETag>/g)].map((m) => [Number(m[1]), m[2]]);
    if (asked.some(([n, e]) => up.parts.get(n)?.etag !== e)) return fail(400, 'InvalidPart');
    const used = this.faults.has('lose-part') ? asked.slice(0, -1) : asked;
    const joined = Buffer.concat(used.map(([n]) => up.parts.get(n).body));
    const etag = `${md5(Buffer.concat(used.map(([n]) => Buffer.from(up.parts.get(n).etag, 'hex'))))}-${used.length}`;
    this.uploads.delete(id);
    const made = this.store(key, { body: joined, type: 'application/octet-stream', meta: {}, etag });
    return ok(200, `<CompleteMultipartUploadResult><Key>${key}</Key><ETag>"${etag}"</ETag></CompleteMultipartUploadResult>`, { 'x-amz-version-id': made.headers['x-amz-version-id'] });
  }

  preflight(h) {
    const c = this.cors;
    const origin = h.get('origin');
    const asked = (h.get('access-control-request-headers') ?? '').split(',').map((s) => s.trim().toLowerCase()).filter(Boolean);
    const allowed = c && c.origins.includes(origin) && c.methods.includes(h.get('access-control-request-method')) && asked.every((a) => c.headers.includes('*') || c.headers.includes(a));
    if (!allowed) return fail(403, 'CORSResponse');
    return ok(200, Buffer.alloc(0), { 'access-control-allow-origin': origin, 'access-control-allow-methods': c.methods.join(', '), 'access-control-allow-headers': asked.join(', '), 'access-control-max-age': String(c.maxAge) });
  }

  addCors(res, h) {
    const c = this.cors;
    const origin = h.get('origin');
    if (!c || !origin || !c.origins.includes(origin) || res.headers['access-control-allow-origin'] || (res.status >= 400 && !c.onErrors)) return;
    res.headers['access-control-allow-origin'] = origin;
    if (!this.faults.has('cors-no-expose')) res.headers['access-control-expose-headers'] = c.expose.join(', ');
    res.headers.vary = 'Origin';
  }
}
