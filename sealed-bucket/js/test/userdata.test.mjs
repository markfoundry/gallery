// Kind 6, a batch of user data under u/ (vectors/userdata, made by the Kotlin UserDataFixturesTest): the container opens here as it
// does in the app, and the viewer's own read of a repository is the same with u/ in it. The viewer has no reader of u/ yet.

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { readdirSync, readFileSync } from 'node:fs';
import { test } from 'node:test';
import { fileURLToPath } from 'node:url';

import { parseCode } from '../lib/code.js';
import { chunkSize, KIND, objectLength, openSmall } from '../lib/container.js';
import { importIkm } from '../lib/hkdf.js';
import { openLibrary } from '../lib/library.js';
import { openKeyObject } from '../lib/repo.js';
import { segmentId } from '../lib/segname.js';
import { FakeS3 } from './helpers/fake-s3.mjs';
import { expected, loadBucket, refusal, sha256, vector } from './helpers/helpers.mjs';

const root = fileURLToPath(new URL('../../vectors/userdata/', import.meta.url));
const known = vector('userdata/expected.json');
const repo = loadBucket();
const batches = new Map(readdirSync(`${root}bucket/u`).map((name) => [name, new Uint8Array(readFileSync(`${root}bucket/u/${name}`))]));

async function masterIkm() {
  const code = await parseCode(expected.code);
  return importIkm(await openKeyObject(await importIkm(code.secret), repo.get('k')));
}

test('kind 6 has the chunk size of a segment', () => {
  assert.equal(KIND.USER_DATA, 6);
  assert.equal(known.kind, 6);
  assert.equal(chunkSize(KIND.USER_DATA), 2 ** known.chunkLog2);
  assert.equal(chunkSize(KIND.USER_DATA), chunkSize(KIND.INDEX));
});

test('every batch of the vectors opens under the master key of vectors/repo to the bytes the app sealed', async () => {
  const ikm = await masterIkm();
  assert.equal(known.batches.length, 3);
  assert.deepEqual([...batches.keys()].sort(), known.batches.map((b) => b.name).sort());
  for (const b of known.batches) {
    const sealed = batches.get(b.name);
    assert.equal(sealed.length, b.objectLength, b.label);
    assert.equal(sealed.length, objectLength(KIND.USER_DATA, b.size), b.label);
    assert.deepEqual([...sealed.subarray(0, 8)], [0x47, 0x43, 0x42, 1, 6, 16, 0, 0], b.label);
    assert.equal(Buffer.from(sealed.subarray(8, 24)).toString('hex'), b.salt, b.label);
    const plain = await openSmall(ikm, KIND.USER_DATA, segmentId(b.name), sealed);
    assert.equal(plain.length, b.size, b.label);
    assert.equal(sha256(plain), b.sha256, b.label);
  }
});

test('a batch opens as no other kind and under no other name, and a segment is no batch', async () => {
  const ikm = await masterIkm();
  const b = known.batches.find((x) => x.label === 'small');
  const sealed = batches.get(b.name);
  for (const kind of [KIND.THUMB, KIND.INDEX, KIND.KEY, KIND.SHARE]) {
    const e = await refusal(() => openSmall(ikm, kind, segmentId(b.name), sealed));
    assert.equal(e.why, 'damaged', `as kind ${kind}`);
  }
  const other = known.batches.find((x) => x.label === 'empty').name;
  assert.equal((await refusal(() => openSmall(ikm, KIND.USER_DATA, segmentId(other), sealed))).why, 'damaged');
  const seg = expected.segments[0].name;
  assert.equal((await refusal(() => openSmall(ikm, KIND.USER_DATA, segmentId(seg), repo.get(`x/${seg}`)))).why, 'damaged');
  // The first kind the format does not have is 7.
  const seven = sealed.slice();
  seven[4] = 7;
  assert.equal((await refusal(() => openSmall(ikm, 7, segmentId(b.name), seven))).why, 'damaged');
});

// Fake key values, made at run time.
const keyId = `key${randomBytes(6).toString('hex')}`;
const appKey = randomBytes(20).toString('base64url');

async function read(extra) {
  const s3 = new FakeS3({ keyId, secret: appKey }).load(repo, 'phone/');
  for (const [k, v] of extra) s3.objects.set(`phone/${k}`, v);
  const lib = await openLibrary({ endpoint: `https://${s3.host}/`, region: s3.region, bucket: s3.bucket, prefix: 'phone/', keyId, secret: appKey, code: expected.code, fetch: s3.fetch, now: () => Date.UTC(2026, 11, 29) });
  const thumb = sha256(await lib.thumbnail(expected.original.id));
  const asked = s3.requests.map((r) => (r.key === null ? `list ${r.query.prefix}` : r.key)).sort();
  return { entries: lib.entries, damage: lib.damage, thumb, asked, problems: [s3.badSignatures, s3.problems] };
}

/** The three batches, an object that is no container, one far past a batch's size, and two strays, under `folder`. */
const extras = (folder) => [
  ...[...batches].map(([name, bytes]) => [`${folder}${name}`, bytes]),
  [`${folder}${'0'.repeat(31)}4`, new Uint8Array([1, 2, 3])],
  [`${folder}${'0'.repeat(31)}5`, new Uint8Array(2 * 2 ** 20 + 500)],
  [`${folder}readme.txt`, new Uint8Array(10)],
  [`${folder}o/${'ab'.repeat(32)}`, new Uint8Array(40)],
];

test('the viewer reads vectors/repo the same with u/ in it, and asks for nothing under u/', async () => {
  const plain = await read([]);
  assert.deepEqual(plain.entries, expected.entries);
  const withU = await read(extras('u/'));
  assert.deepEqual(withU, plain);
  assert.ok(withU.asked.every((a) => !a.includes('/u/')), withU.asked.join(' '));
  // So that this test can fail: the same objects under x/, where the viewer does look, are seen.
  const seen = await read(extras('x/'));
  assert.notDeepEqual(seen.damage, plain.damage);
  assert.notDeepEqual(seen.asked, plain.asked);
});
