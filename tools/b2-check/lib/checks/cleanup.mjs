// The cleanup that ends every run (and `--cleanup <prefix>`): abort every open upload and delete every version and delete
// marker under the check prefix, then prove from the listings that nothing is left. A name a listing gives that is outside the
// prefix is left alone and counted; the client refuses it too.

import { blocks, first } from '../xml.mjs';
import { codeOf, finding } from './common.mjs';
import { listVersions } from './misc.mjs';

async function openUploads(client, prefix) {
  const r = await client.request({ method: 'GET', query: [['uploads', ''], ['prefix', prefix]] });
  return { status: r.status, items: r.status === 200 ? blocks(r.body, 'Upload').map((u) => ({ key: first(u, 'Key'), id: first(u, 'UploadId') })) : [] };
}

/** Removes everything under `client.prefix`; answers `{ verdict, line, details }` like a check. */
export async function cleanup(client) {
  const prefix = client.prefix;
  const f = finding();
  const mine = (i) => typeof i.key === 'string' && i.key.startsWith(prefix) && i.key.length > prefix.length;
  let foreign = 0;
  let denied = null;
  for (let round = 0; round < 3; round++) {
    const ups = await openUploads(client, prefix);
    const vs = await listVersions(client, prefix);
    const items = [...ups.items.map((u) => ({ ...u, upload: true })), ...vs.items];
    foreign = items.filter((i) => !mine(i)).length;
    // An item with no id is never sent: a DELETE with an empty versionId could hide the name again instead of removing a version.
    const todo = items.filter((i) => mine(i) && i.id);
    if (todo.length === 0) break;
    let removed = 0;
    for (const i of todo) {
      const r = await client.request({ method: 'DELETE', key: i.key, query: [[i.upload ? 'uploadId' : 'versionId', i.id ?? '']] });
      if (r.status === 204 || r.status === 200) removed++;
      else if (!i.upload && r.status === 403) denied = codeOf(r);
    }
    f.note(`round ${round + 1}: ${todo.length} versions, delete markers and open uploads found, ${removed} removed`);
    if (removed === 0) break;
  }
  if (foreign) f.note(`${foreign} listed names outside the check prefix were left alone`);
  const [ups, vs, objs] = [await openUploads(client, prefix), await listVersions(client, prefix), await client.request({ method: 'GET', query: [['list-type', '2'], ['prefix', prefix]] })];
  const left = vs.items.filter(mine).length;
  const leftUps = ups.items.filter(mine).length;
  const leftObjs = blocks(objs.body, 'Contents').length;
  f.note(`after: ListObjectVersions ${vs.status} with ${left} left, ListMultipartUploads ${ups.status} with ${leftUps} open, ListObjectsV2 ${objs.status} with ${leftObjs} names`);
  const proven = vs.status === 200 && ups.status === 200 && objs.status === 200 && !vs.truncated;
  if (denied && left) {
    f.expect(false, `the key has no deleteFiles (a DELETE of a version answered 403 ${denied}): ${left} versions and delete markers remain under ${prefix}; delete them in the Backblaze website or with a key that has deleteFiles, then run --cleanup ${prefix}`);
  } else if (left || leftUps || leftObjs) {
    f.expect(false, `${left} versions and delete markers and ${leftUps} open uploads remain under ${prefix}; run --cleanup ${prefix}`);
  } else if (!proven) {
    f.unsure(`the listings that prove ${prefix} empty did not all answer 200; run --cleanup ${prefix}`);
  }
  return f.result(`the check prefix ${prefix} is empty: no object, no version, no delete marker, no open upload`);
}
