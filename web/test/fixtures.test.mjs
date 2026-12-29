// The known answers of WebFixturesTest (made by the app's own Kotlin format code), read back by the viewer's modules.

import assert from 'node:assert/strict';
import { createHmac } from 'node:crypto';
import { test } from 'node:test';

import { parseCode } from '../viewer/lib/code.js';
import { decryptRange, KIND, NO_ID, openOriginal, openSmall } from '../viewer/lib/container.js';
import { parseSegment } from '../viewer/lib/entry.js';
import { fromHex } from '../viewer/lib/hex.js';
import { importIkm } from '../viewer/lib/hkdf.js';
import { segmentId } from '../viewer/lib/index.js';
import { mergeSegments } from '../viewer/lib/merge.js';
import { checkOf, deriveIdKey, openKeyObject, parseRepo } from '../viewer/lib/repo.js';
import { expected, loadBucket, memoryReader, refusal, sha256 } from './helpers.mjs';

const bucket = loadBucket();

async function codeIkm() {
  const code = await parseCode(expected.code);
  assert.equal(code.ok, true);
  return importIkm(code.secret);
}

async function masterIkm() {
  return importIkm(await openKeyObject(await codeIkm(), bucket.get('k')));
}

test('the code typed as the app shows it opens k, and the check is the one the app wrote', async () => {
  const ikm = await codeIkm();
  const master = await openKeyObject(ikm, bucket.get('k'));
  assert.equal(master.length, 32);
  assert.equal(await checkOf(ikm), expected.check);
  assert.deepEqual(parseRepo(bucket.get('repo.json')), { version: 1, check: expected.check });
});

test('the Vault code of the app is told apart from a mistyped one', async () => {
  assert.deepEqual(await parseCode(expected.vaultCode), { ok: false, why: 'vault' });
});

test('the thumbnail opens to the bytes the app sealed', async () => {
  const plain = await openSmall(await masterIkm(), KIND.THUMB, fromHex(expected.thumbnail.id), bucket.get(`t/${expected.thumbnail.id}`));
  assert.equal(plain.length, expected.thumbnail.size);
  assert.equal(sha256(plain), expected.thumbnail.sha256);
});

test('the original opens its block and every range the app read, each with one read', async () => {
  const o = expected.original;
  const sealed = bucket.get(`o/${o.id}`);
  assert.equal(sealed.length, o.objectLength);
  const reader = memoryReader(sealed);
  const head = await openOriginal(await masterIkm(), fromHex(o.id), reader);
  assert.equal(head.size, o.size);
  assert.deepEqual(head.block, o.block);
  for (const r of o.ranges) {
    const before = reader.reads;
    const got = await decryptRange(reader, head, r.from, r.to);
    assert.equal(reader.reads - before, 1, `one read for ${r.from}-${r.to}`);
    assert.equal(got.length, r.to - r.from + 1);
    assert.equal(sha256(got), r.sha256, `${r.from}-${r.to}`);
  }
  assert.equal(o.ranges.at(-1).sha256, o.sha256);
});

test('the segments parse as the app parses them, damaged lines counted', async () => {
  const ikm = await masterIkm();
  for (const s of expected.segments) {
    const seg = parseSegment(await openSmall(ikm, KIND.INDEX, segmentId(s.name), bucket.get(`x/${s.name}`)));
    assert.deepEqual([seg.seq, seg.entries.length, seg.malformed], [s.seq, s.entries, s.badLines], s.name);
  }
});

test('the merge gives the rows, the older copies and the counts the app gives', async () => {
  const ikm = await masterIkm();
  const segs = [];
  for (const name of expected.listing.filter((k) => k.startsWith('x/'))) segs.push(parseSegment(await openSmall(ikm, KIND.INDEX, segmentId(name.slice(2)), bucket.get(name))));
  const { entries, stats } = mergeSegments(segs);
  assert.deepEqual(entries, expected.entries);
  assert.deepEqual(stats, expected.stats);
});

test('idKey is the one the app makes ids with', async () => {
  const idKey = await deriveIdKey(await masterIkm());
  const c = expected.idCheck;
  const source = Buffer.from(c.source, 'utf8');
  const u64 = (n) => {
    const b = Buffer.alloc(8);
    b.writeBigUInt64BE(BigInt(n));
    return b;
  };
  const len = Buffer.from([source.length >> 8, source.length & 255]);
  const id = createHmac('sha256', idKey).update(Buffer.concat([Buffer.from('gcb1/id'), len, source, u64(c.size), u64(c.modifiedMs)])).digest('hex');
  assert.equal(id, c.id);
});

test('the key object binds an id field of 32 zero bytes', async () => {
  assert.deepEqual(NO_ID, new Uint8Array(32));
  assert.equal((await openSmall(await codeIkm(), KIND.KEY, NO_ID, bucket.get('k'))).length, 33);
  const other = await refusal(async () => openSmall(await codeIkm(), KIND.KEY, new Uint8Array(32).fill(1), bucket.get('k')));
  assert.equal(other.detail, 'tag');
});
