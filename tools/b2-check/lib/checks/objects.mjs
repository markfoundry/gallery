// Checks 1 to 4: the key can list, a PUT keeps what it was sent, a wrong payload hash is refused, ranged GETs answer exactly.
// Each check uploads its own object, so `--only` can run any one of them alone.

import { blocks } from '../xml.mjs';
import { codeOf, desc, etagForm, putObject } from './common.mjs';

const list = (ctx, extra = []) => ctx.client.request({ method: 'GET', query: [['list-type', '2'], ['max-keys', '1'], ...extra], rootRead: extra.length === 0 });

/** 1: ListObjectsV2 of the prefix (200 asserted), and whether the key can list the bucket root (recorded). */
export const auth = {
  id: 1,
  name: 'auth',
  title: 'auth and listing',
  uploads: 0,
  async run(ctx, f) {
    const own = await list(ctx, [['prefix', ctx.prefix]]);
    f.note(`ListObjectsV2 of the check prefix, max-keys 1: ${desc(own)}${own.status === 200 ? `, ${blocks(own.body, 'Contents').length} keys` : ''}`);
    f.expect(own.status === 200, `listing the check prefix answered ${desc(own)}, not 200: the key cannot list (or sign) here; it must be a key for the whole bucket (not one name prefix) with listFiles, readFiles, writeFiles and deleteFiles`);
    const root = await list(ctx);
    const can = root.status === 200;
    f.note(`ListObjectsV2 of the bucket root, max-keys 1: ${desc(root)} (names are not shown)`);
    return `the key lists its own prefix (200); the bucket root: ${can ? 'it can list it' : `it cannot (${root.status} ${codeOf(root)})`}`;
  },
};

/** 2: a 3 KiB PUT with its SHA-256 and x-amz-meta-gcb-m; HEAD length asserted, the ETag form and the metadata recorded. */
export const put = {
  id: 2,
  name: 'put',
  title: 'small PUT and HEAD',
  uploads: 3072,
  async run(ctx, f) {
    const body = ctx.rand(3072);
    const meta = ctx.rand(16).toString('hex');
    const r = await putObject(ctx, 'c2-small.bin', body, { 'x-amz-meta-gcb-m': meta });
    const etag = etagForm(r.headers.etag, body);
    f.note(`PUT 3 KiB with x-amz-content-sha256 and x-amz-meta-gcb-m: ${desc(r)}, ETag ${etag}`);
    if (!f.expect(r.status === 200, `the PUT answered ${desc(r)}, not 200`)) return '';
    const head = await ctx.client.request({ method: 'HEAD', key: `${ctx.prefix}c2-small.bin` });
    const got = head.headers['x-amz-meta-gcb-m'];
    const metaWord = got === meta ? 'returned' : got === undefined ? 'not returned' : 'returned with another value';
    f.note(`HEAD: ${desc(head)}, Content-Length ${head.headers['content-length'] ?? 'missing'}, x-amz-meta-gcb-m ${metaWord}`);
    f.expect(head.status === 200, `HEAD answered ${desc(head)}, not 200`);
    f.expect(head.headers['content-length'] === '3072', `HEAD gave Content-Length ${head.headers['content-length'] ?? 'none'}, not 3072`);
    return `PUT 200, ETag ${etag === 'md5' ? 'is the MD5 of the body (md5)' : `is not the MD5 of the body (${etag})`}, HEAD length 3072, metadata ${metaWord}`;
  },
};

/** 3: after a PUT with the right hash works, a PUT whose x-amz-content-sha256 is wrong must be refused. */
export const payloadHash = {
  id: 3,
  name: 'payload-hash',
  title: 'wrong payload hash',
  uploads: 2048,
  async run(ctx, f) {
    const good = await putObject(ctx, 'c3-good.bin', ctx.rand(1024));
    f.note(`PUT with the right hash: ${desc(good)}`);
    if (good.status !== 200) {
      f.unsure(`a PUT with the right hash answered ${desc(good)}, so a refusal of the wrong one would say nothing`);
      return '';
    }
    const body = ctx.rand(1024);
    const wrong = ctx.rand(32).toString('hex');
    const r = await ctx.client.request({ method: 'PUT', key: `${ctx.prefix}c3-bad-hash.bin`, headers: { 'content-type': 'application/octet-stream' }, body, payloadHash: wrong });
    f.note(`PUT with a wrong x-amz-content-sha256: ${desc(r)}`);
    f.expect(r.status >= 400, `B2 accepted a PUT whose x-amz-content-sha256 is not the body's (${r.status}): it does not check the signed hash`);
    return `B2 refused a PUT whose x-amz-content-sha256 is not the body's: ${r.status} ${codeOf(r)}`;
  },
};

/** 4: header-signed ranged GETs: 206 and the exact Content-Range for a closed and an open range, a range past the end recorded, 200 with no Range. */
export const range = {
  id: 4,
  name: 'range',
  title: 'ranged GET (header signature)',
  uploads: 3072,
  async run(ctx, f) {
    const body = ctx.rand(3072);
    const key = `${ctx.prefix}c4-range.bin`;
    const up = await putObject(ctx, 'c4-range.bin', body);
    if (up.status !== 200) {
      f.unsure(`the test object could not be uploaded (${desc(up)})`);
      return '';
    }
    const get = (rng) => ctx.client.request({ method: 'GET', key, headers: rng ? { range: rng } : {} });
    for (const [rng, from, to] of [['bytes=10-99', 10, 99], ['bytes=100-', 100, 3071]]) {
      const r = await get(rng);
      const want = `bytes ${from}-${to}/3072`;
      f.note(`GET Range ${rng}: ${desc(r)}, Content-Range ${r.headers['content-range'] ?? 'none'}, Content-Length ${r.headers['content-length'] ?? 'none'}`);
      if (f.expect(r.status === 206, `GET Range ${rng} answered ${r.status}, not 206`)) {
        f.expect(r.headers['content-range'] === want, `GET Range ${rng} gave Content-Range ${r.headers['content-range'] ?? 'none'}, not ${want}`);
        f.expect(r.body.equals(body.subarray(from, to + 1)), `GET Range ${rng} gave other bytes than the range`);
      }
    }
    const past = await get('bytes=5000-5100');
    f.note(`GET Range bytes=5000-5100 (past the end): ${desc(past)}, Content-Range ${past.headers['content-range'] ?? 'none'}`);
    const whole = await get(null);
    f.note(`GET with no Range: ${desc(whole)}, Content-Length ${whole.headers['content-length'] ?? 'none'}`);
    f.expect(whole.status === 200 && whole.body.equals(body), `GET with no Range answered ${whole.status} or other bytes, not 200 with the object`);
    return `206 with the exact Content-Range for bytes=10-99 and bytes=100-; past the end: ${past.status}; no Range: 200`;
  },
};
