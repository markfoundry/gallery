// The cleanup that ends every run (and `--cleanup <prefix>`): abort every open upload and delete every version and delete
// marker under the check prefix, found by the listings and by the client's ledger of what this run made (so a refused
// listing does not leave them), then prove from the listings that nothing is left. A listed name outside the prefix is left
// alone and counted; the client refuses it too.

import { insidePrefix } from '../client.mjs';
import { blocks, first } from '../xml.mjs';
import { codeOf, count, finding } from './common.mjs';
import { listVersions } from './misc.mjs';

async function openUploads(client, prefix) {
  const r = await client.request({ method: 'GET', query: [['uploads', ''], ['prefix', prefix]] });
  return { status: r.status, code: codeOf(r), items: r.status === 200 ? blocks(r.body, 'Upload').map((u) => ({ key: first(u, 'Key'), id: first(u, 'UploadId') })) : [] };
}

const slot = (i) => `${i.upload ? 'upload' : 'version'}\n${i.key}\n${i.id}`;

/** Everything to remove: the listed items and the ledger's, once each. */
function gather(client, ups, vs) {
  const known = [...[...client.ledger.uploads.values()].map((u) => ({ ...u, upload: true })), ...client.ledger.versions.values()];
  const all = new Map([...ups.items.map((u) => ({ ...u, upload: true })), ...vs.items, ...known].map((i) => [slot(i), i]));
  return [...all.values()];
}

/** Removes everything under `client.prefix`; answers `{ verdict, line, details }` like a check. */
export async function cleanup(client) {
  const prefix = client.prefix;
  const f = finding();
  const mine = (i) => insidePrefix(prefix, i.key);
  let foreign = 0;
  let denied = null;
  for (let round = 0; round < 3; round++) {
    const items = gather(client, await openUploads(client, prefix), await listVersions(client, prefix));
    foreign = items.filter((i) => !mine(i)).length;
    // An item with no id is never sent: a DELETE with an empty versionId could hide the name again instead of removing a version.
    const todo = items.filter((i) => mine(i) && i.id);
    if (todo.length === 0) break;
    let removed = 0;
    for (const i of todo) {
      const r = await client.request({ method: 'DELETE', key: i.key, query: [[i.upload ? 'uploadId' : 'versionId', i.id]] });
      const gone = r.status === 204 || r.status === 200 || r.status === 404;
      if (gone) (i.upload ? client.ledger.uploads : client.ledger.versions).delete(`${i.key}\n${i.id}`);
      if (gone && r.status !== 404) removed++;
      else if (!gone && !i.upload && r.status === 403) denied = codeOf(r);
    }
    f.note(`round ${round + 1}: ${todo.length} versions, delete markers and open uploads found, ${removed} removed`);
    if (removed === 0) break;
  }
  if (foreign) f.note(`${foreign} listed names outside the check prefix were left alone`);
  const [ups, vs, objs] = [await openUploads(client, prefix), await listVersions(client, prefix), await client.request({ method: 'GET', query: [['list-type', '2'], ['prefix', prefix]] })];
  const left = new Set([...vs.items.filter(mine), ...client.ledger.versions.values()].map(slot)).size;
  const leftUps = new Set([...ups.items.filter(mine).map((u) => ({ ...u, upload: true })), ...[...client.ledger.uploads.values()].map((u) => ({ ...u, upload: true }))].map(slot)).size;
  const leftObjs = objs.status === 200 ? blocks(objs.body, 'Contents').length : 0;
  f.note(`after: ListObjectVersions ${vs.status} with ${left} left, ListMultipartUploads ${ups.status} with ${leftUps} open, ListObjectsV2 ${objs.status} with ${count(leftObjs, 'name')}`);
  const refused = [['ListObjectVersions', vs.status, vs.code], ['ListMultipartUploads', ups.status, ups.code], ['ListObjectsV2', objs.status, codeOf(objs)]].filter(([, s]) => s !== 200);
  const remain = `${left} ${left === 1 ? 'version or delete marker' : 'versions or delete markers'}, ${count(leftUps, 'open upload')} and ${count(leftObjs, 'listed name')} remain under ${prefix}`;
  if (denied && (left || leftObjs)) {
    f.expect(false, `the key has no deleteFiles, or the bucket has object lock (a DELETE of a version answered 403 ${denied}): ${remain}; delete them in the Backblaze website or with a key that has deleteFiles, then run --cleanup ${prefix}`);
  } else if (left || leftUps || leftObjs) {
    f.expect(false, `${remain}; run --cleanup ${prefix}`);
  } else if (refused.length || vs.truncated) {
    const which = refused.map(([n, s, c]) => `${n} answered ${s} ${c}`).join(', ') || 'ListObjectVersions has more than 50 pages';
    f.unsure(`${which}, so ${prefix} cannot be shown empty (every version and upload this run noted was removed); run --cleanup ${prefix} to try again`);
  }
  return f.result(`the check prefix ${prefix} is empty: no object, no version, no delete marker, no open upload`);
}
