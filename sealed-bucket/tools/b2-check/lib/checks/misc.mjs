// Checks 8 and 9: a conditional PUT, the content type kept, the clock of the server, and a DELETE by name that hides a name
// while its version stays (the removal of every version is the cleanup's, which runs after every run).

import { blocks, first } from '../xml.mjs';
import { codeOf, count, desc, OCTETS, putObject, skewSeconds } from './common.mjs';

/** 8: If-None-Match: * on an existing name (recorded: the app does not use it), Content-Type asserted, the Date skew recorded. */
export const misc = {
  id: 8,
  name: 'misc',
  title: 'conditional PUT, content type, clock',
  uploads: 2048,
  async run(ctx, f) {
    const key = `${ctx.prefix}c8-misc.bin`;
    const up = await putObject(ctx, 'c8-misc.bin', ctx.rand(1024));
    f.note(`PUT as ${OCTETS}: ${desc(up)}`);
    if (up.status !== 200) {
      f.unsure(`the test object could not be uploaded (${desc(up)})`);
      return '';
    }
    const skew = skewSeconds(up);
    const again = await putObject(ctx, 'c8-misc.bin', ctx.rand(1024), { 'if-none-match': '*' });
    const inm = again.status === 412 ? 'honoured (412)' : again.status === 200 ? 'not honoured: the PUT replaced the object' : `answered ${again.status} ${codeOf(again)}`;
    f.note(`PUT with If-None-Match: * over the existing name: ${desc(again)}: ${inm}`);
    const head = await ctx.client.request({ method: 'HEAD', key });
    const type = head.headers['content-type'] ?? 'none';
    f.note(`HEAD: ${desc(head)}, Content-Type ${type}`);
    f.expect(type === OCTETS, `an object uploaded as ${OCTETS} came back as ${type}`);
    f.note(`the server's Date is ${skew === null ? 'missing' : `${skew} s from this machine's clock (positive: B2 is ahead)`}`);
    return `If-None-Match: * ${inm}; Content-Type kept as ${OCTETS}; clock skew ${skew ?? 'unknown'} s`;
  },
};

/** Every version and delete marker under the prefix: `{ key, id, marker }`, page by page (at most 50 pages). */
export async function listVersions(client, prefix) {
  const out = [];
  let marks = [];
  for (let page = 0; page < 50; page++) {
    const r = await client.request({ method: 'GET', query: [['versions', ''], ['prefix', prefix], ...marks] });
    if (r.status !== 200) return { status: r.status, code: codeOf(r), items: out };
    for (const [tag, marker] of [['Version', false], ['DeleteMarker', true]]) for (const b of blocks(r.body, tag)) out.push({ key: first(b, 'Key'), id: first(b, 'VersionId'), marker });
    if (first(r.body, 'IsTruncated') !== 'true') return { status: 200, items: out };
    marks = [['key-marker', first(r.body, 'NextKeyMarker') ?? ''], ['version-id-marker', first(r.body, 'NextVersionIdMarker') ?? '']];
  }
  return { status: 200, items: out, truncated: true };
}

/** 9: a DELETE by name hides: ListObjectsV2 no longer shows the name, ListObjectVersions still has its version and a delete marker. */
export const versions = {
  id: 9,
  name: 'versions',
  title: 'DELETE by name hides',
  uploads: 1024,
  async run(ctx, f) {
    const key = `${ctx.prefix}c9-hide.bin`;
    const up = await putObject(ctx, 'c9-hide.bin', ctx.rand(1024));
    if (up.status !== 200) {
      f.unsure(`the test object could not be uploaded (${desc(up)})`);
      return '';
    }
    const del = await ctx.client.request({ method: 'DELETE', key });
    f.note(`DELETE by name: ${desc(del)}`);
    if (!f.expect(del.status === 204 || del.status === 200, `a DELETE by name answered ${desc(del)}`)) return '';
    const listed = await ctx.client.request({ method: 'GET', query: [['list-type', '2'], ['prefix', ctx.prefix]] });
    const shown = blocks(listed.body, 'Key').map((k) => k.trim()).includes(key);
    const v = await listVersions(ctx.client, ctx.prefix);
    const mine = v.items.filter((i) => i.key === key);
    const kept = mine.filter((i) => !i.marker).length;
    const markers = mine.length - kept;
    f.note(`ListObjectsV2 after it: ${desc(listed)}, the name ${shown ? 'still shown' : 'not shown'}; ListObjectVersions: ${v.status}, ${count(kept, 'version')} and ${count(markers, 'delete marker')} of the name`);
    if (listed.status !== 200 || v.status !== 200) {
      f.unsure(`the listings answered ${listed.status} and ${v.status} ${v.code ?? ''}, so what the DELETE did cannot be seen`.trim());
      return '';
    }
    f.expect(!shown, 'the listing still shows the name after a DELETE by name');
    f.expect(kept === 1, `ListObjectVersions has ${count(kept, 'version')} of the name, not 1: a DELETE by name ${kept === 0 ? 'removed it for good' : 'did something else'}`);
    return `a DELETE by name hides: the listing no longer shows it, ListObjectVersions still has its version (and ${count(markers, 'delete marker')})`;
  },
};
