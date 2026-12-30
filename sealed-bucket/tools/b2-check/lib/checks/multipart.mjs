// Check 7: a multipart upload of a 5 MiB part and a 100 KiB part as the app does it, read back across the part boundary, and
// an upload that is begun, listed and aborted (the listing of the prefix must show it, and only it, until the abort).

import { blocks, first } from '../xml.mjs';
import { count, desc, etagForm, OCTETS } from './common.mjs';

const PART1 = 5 * 1024 * 1024;
const PART2 = 100 * 1024;
const TOTAL = PART1 + PART2;

const begin = (ctx, key) => ctx.client.request({ method: 'POST', key, query: [['uploads', '']], headers: { 'content-type': OCTETS } });
const uploads = async (ctx) => {
  const r = await ctx.client.request({ method: 'GET', query: [['uploads', ''], ['prefix', ctx.prefix]] });
  return { r, list: blocks(r.body, 'Upload').map((u) => ({ key: first(u, 'Key'), id: first(u, 'UploadId') })) };
};

/** 7: CreateMultipartUpload, two parts, ListParts, Complete, the exact length and a read across the boundary; then begin, list and abort. */
export const multipart = {
  id: 7,
  name: 'multipart',
  title: 'multipart upload',
  uploads: TOTAL + 1024,
  async run(ctx, f) {
    const key = `${ctx.prefix}c7-multi.bin`;
    const parts = [ctx.rand(PART1), ctx.rand(PART2)];
    const made = await begin(ctx, key);
    const id = first(made.body, 'UploadId');
    f.note(`CreateMultipartUpload: ${desc(made)}`);
    if (!f.expect(made.status === 200 && id, `CreateMultipartUpload answered ${desc(made)} with ${id ? 'an' : 'no'} UploadId`)) return '';
    const etags = [];
    for (const [i, body] of parts.entries()) {
      const r = await ctx.client.request({ method: 'PUT', key, query: [['partNumber', String(i + 1)], ['uploadId', id]], headers: { 'content-type': OCTETS }, body });
      f.note(`UploadPart ${i + 1} (${body.length} bytes): ${desc(r)}, ETag ${etagForm(r.headers.etag, body)}`);
      if (!f.expect(r.status === 200 && r.headers.etag, `UploadPart ${i + 1} answered ${desc(r)}${r.headers.etag ? '' : ' with no ETag'}`)) return '';
      etags.push(r.headers.etag);
    }
    const lp = await ctx.client.request({ method: 'GET', key, query: [['uploadId', id]] });
    const sizes = blocks(lp.body, 'Part').map((p) => `${first(p, 'PartNumber')}:${first(p, 'Size')}`).join(' ');
    f.note(`ListParts: ${desc(lp)}, parts ${sizes || 'none'}`);
    f.expect(lp.status === 200 && sizes === `1:${PART1} 2:${PART2}`, `ListParts answered ${lp.status} with parts ${sizes || 'none'}, not 1:${PART1} 2:${PART2}`);
    const xml = `<CompleteMultipartUpload>${etags.map((e, i) => `<Part><PartNumber>${i + 1}</PartNumber><ETag>${e.replace(/"/g, '&quot;')}</ETag></Part>`).join('')}</CompleteMultipartUpload>`;
    const done = await ctx.client.request({ method: 'POST', key, query: [['uploadId', id]], headers: { 'content-type': 'application/xml' }, body: Buffer.from(xml) });
    const failedInside = String(done.body).includes('<Error>');
    f.note(`CompleteMultipartUpload: ${desc(done)}${failedInside ? ', with an error in its body' : ''}`);
    if (!f.expect(done.status === 200 && !failedInside, `CompleteMultipartUpload answered ${desc(done)}${failedInside ? ' with an error in its body' : ''}`)) return '';
    const head = await ctx.client.request({ method: 'HEAD', key });
    const form = etagForm(head.headers.etag, null);
    f.note(`HEAD: ${desc(head)}, Content-Length ${head.headers['content-length'] ?? 'none'}, ETag form ${form}`);
    f.expect(head.headers['content-length'] === String(TOTAL), `the joined object is ${head.headers['content-length'] ?? 'of no'} length, not ${TOTAL}`);
    const want = `bytes 5242870-5242890/${TOTAL}`;
    const across = await ctx.client.request({ method: 'GET', key, headers: { range: 'bytes=5242870-5242890' } });
    f.note(`GET Range bytes=5242870-5242890: ${desc(across)}, Content-Range ${across.headers['content-range'] ?? 'none'}`);
    const joined = Buffer.concat([parts[0].subarray(PART1 - 10), parts[1].subarray(0, 11)]);
    f.expect(across.status === 206 && across.headers['content-range'] === want && across.body.equals(joined), `a read across the part boundary answered ${across.status} with Content-Range ${across.headers['content-range'] ?? 'none'} (or other bytes), not 206 with ${want}`);
    const abortKey = `${ctx.prefix}c7-abort.bin`;
    const second = await begin(ctx, abortKey);
    const id2 = first(second.body, 'UploadId');
    if (!f.expect(second.status === 200 && id2, `a second CreateMultipartUpload answered ${desc(second)}`)) return '';
    const before = await uploads(ctx);
    const own = before.list.filter((u) => u.key === abortKey && u.id === id2).length;
    f.note(`ListMultipartUploads of the prefix: ${desc(before.r)}, ${count(before.list.length, 'upload')}, its own ${own ? 'among them' : 'missing'}`);
    f.expect(before.r.status === 200 && own === 1 && before.list.length === 1, `ListMultipartUploads of the prefix showed ${count(before.list.length, 'upload')} (${own ? 'its own among them' : 'not its own'}), not exactly its own`);
    const abort = await ctx.client.request({ method: 'DELETE', key: abortKey, query: [['uploadId', id2]] });
    const after = await uploads(ctx);
    f.note(`AbortMultipartUpload: ${desc(abort)}; ListMultipartUploads after it: ${count(after.list.length, 'upload')}`);
    f.expect(abort.status === 204 && after.list.length === 0, `AbortMultipartUpload answered ${abort.status} and ${count(after.list.length, 'upload')} still listed`);
    return `parts of 5 MiB and 100 KiB join to ${TOTAL} bytes, ETag ${form}, a read across the boundary is exact; an aborted upload is listed (alone) and then gone`;
  },
};
