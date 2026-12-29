// Kind 5, the share manifest: opened with the link's own S, never with the master key. The Kotlin fixtures first, then every refusal.

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { test } from 'node:test';

import { decode } from '../viewer/lib/b64.js';
import { KIND, objectLength, openSmall } from '../viewer/lib/container.js';
import { importIkm } from '../viewer/lib/hkdf.js';
import { segmentId } from '../viewer/lib/segname.js';
import { MAX_MANIFEST, openManifest } from '../viewer/lib/manifest.js';
import { loadShareFixtures, refusal, sha256 } from './helpers.mjs';
import { chunkOf, seal, split } from './seal.mjs';

const { said, objects } = loadShareFixtures();
const s = decode(said.tier1.s);
const id = said.tier1.shareId;
const fixture = objects.get(`phone/s/${id}`);
const plain = Buffer.from('{"sv":1,"c":1,"e":0,"i":[]}');
const own = () => ({ s: randomBytes(32), id: randomBytes(16).toString('hex') });
const sealOwn = (k, extra) => seal(k.s, KIND.SHARE, segmentId(k.id), plain, extra);

test('the manifests the app made open with their own S, and only with it', async () => {
  const text = Buffer.from(await openManifest(s, id, fixture)).toString();
  assert.equal(sha256(Buffer.from(text)), said.tier1.manifestSha256);
  assert.equal(text, Buffer.from(said.tier1.manifest, 'base64url').toString());
  const two = Buffer.from(await openManifest(decode(said.tier2.s), said.tier2.shareId, objects.get(`phone/s/${said.tier2.shareId}`))).toString();
  assert.equal(sha256(Buffer.from(two)), said.tier2.manifestSha256);
  assert.equal((await refusal(() => openManifest(decode(said.tier2.s), id, fixture))).detail, 'tag', 'another link\'s S');
  assert.equal((await refusal(() => openManifest(s, said.tier2.shareId, fixture))).detail, 'tag', 'another name');
});

test('S is left as it was, and a manifest of the bytes we seal opens', async () => {
  const k = own();
  const copy = k.s.slice();
  assert.deepEqual(Buffer.from(await openManifest(k.s, k.id, sealOwn(k))), plain);
  assert.deepEqual(k.s, copy);
});

test('a header that is not kind 5 with exponent 16 is refused, however it was sealed', async () => {
  const k = own();
  for (const over of [{ kind: 3 }, { kind: 1 }, { kind: 6 }, { log2: 20 }, { log2: 15 }, { version: 2 }, { reserved: 1 }]) {
    const e = await refusal(() => openManifest(k.s, k.id, sealOwn(k, { over })));
    assert.equal(e.why, 'damaged', JSON.stringify(over));
    assert.notEqual(e.detail, 'tag', `${JSON.stringify(over)} is refused by the header, not by luck`);
  }
});

test('a name that is not 32 lower-case hex, and an S that is not 32 bytes, are refused before anything is read', async () => {
  const k = own();
  const sealed = sealOwn(k);
  for (const bad of [k.id.toUpperCase(), k.id.slice(2), `${k.id}00`, 's/' + k.id, '', 'g'.repeat(32)]) assert.equal((await refusal(() => openManifest(k.s, bad, sealed))).why, 'damaged', bad);
  for (const bad of [new Uint8Array(31), new Uint8Array(33), [...k.s], 'x']) assert.equal((await refusal(() => openManifest(bad, k.id, sealed))).why, 'damaged');
});

test('a chunk cut, reordered, with the wrong flag, or an object made of the master key is refused', async () => {
  const k = own();
  const big = Buffer.alloc(chunkOf(KIND.SHARE) + 10, 7);
  const chunks = split(big, chunkOf(KIND.SHARE));
  const whole = seal(k.s, KIND.SHARE, segmentId(k.id), big, { chunks });
  assert.equal((await openManifest(k.s, k.id, whole)).length, big.length);
  assert.equal((await refusal(() => openManifest(k.s, k.id, whole.subarray(0, whole.length - 1)))).why, 'damaged');
  assert.equal((await refusal(() => openManifest(k.s, k.id, seal(k.s, KIND.SHARE, segmentId(k.id), big, { chunks: [chunks[1], chunks[0]] })))).detail, 'tag');
  assert.equal((await refusal(() => openManifest(k.s, k.id, seal(k.s, KIND.SHARE, segmentId(k.id), big, { chunks: chunks.map((c) => ({ ...c, last: false })) })))).detail, 'tag');
  assert.equal((await refusal(() => openManifest(k.s, k.id, seal(randomBytes(32), KIND.SHARE, segmentId(k.id), plain)))).detail, 'tag', 'sealed with another key');
});

test('an object longer than the longest manifest is refused before anything is opened', async () => {
  const k = own();
  const max = objectLength(KIND.SHARE, MAX_MANIFEST);
  const e = await refusal(() => openManifest(k.s, k.id, new Uint8Array(max + 1)));
  assert.equal(e.why, 'too-large');
  // At the limit the length check passes and the header is what refuses.
  assert.equal((await refusal(() => openManifest(k.s, k.id, new Uint8Array(max)))).why, 'damaged');
});

test('the key of a manifest is not made from the master key: S stands where M stands', async () => {
  const k = own();
  const sealed = sealOwn(k);
  const ikm = await importIkm(k.s.slice());
  assert.deepEqual(Buffer.from(await openSmall(ikm, KIND.SHARE, segmentId(k.id), sealed)), plain);
});
