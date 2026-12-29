// The container (docs/CLOUD_BACKUP.md section 4): lengths, nonces, whole objects, the metadata block, ranged reads, and every
// refusal the section names. Objects come from seal.mjs (node:crypto), not from the code under test.

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { test } from 'node:test';

import {
  aad, chunkSize, contentReader, dataStart, decryptRange, importObjectKey, KIND, MAX_RANGE, nonce, objectLength, openKind1Meta, openOriginal, openSmall,
  openSmallWith, plainLength,
} from '../viewer/lib/container.js';
import { toHex } from '../viewer/lib/hex.js';
import { importIkm } from '../viewer/lib/hkdf.js';
import { memoryReader, refusal } from './helpers.mjs';
import { derive, entryJson, metaPlain, seal, split } from './seal.mjs';

const master = randomBytes(32);
const ikm = () => importIkm(new Uint8Array(master));
const id = randomBytes(32);
const C = chunkSize(KIND.THUMB);
const M = chunkSize(KIND.ORIGINAL);
const bytes = (n) => new Uint8Array(randomBytes(n));

/** The refusal of opening `sealed`: a header or a length (`tag` false) or a tag that failed (`tag` true). */
async function refused(sealed, { kind = KIND.THUMB, withId = id, tag }) {
  const e = await refusal(async () => openSmall(await ikm(), kind, withId, sealed));
  assert.equal(e.why, 'damaged', e.message);
  assert.equal(e.detail === 'tag', tag, `${e.message} (refused ${tag ? 'by the tag' : 'before any tag'})`);
}

test('the length is 24 [+2064] + P + 16 per chunk, and only canonical lengths have a content length', () => {
  assert.equal(objectLength(KIND.ORIGINAL, 2_411_724), 24 + 2064 + 2_411_724 + 48);
  assert.equal(objectLength(KIND.THUMB, 0), 40);
  for (const kind of [KIND.ORIGINAL, KIND.THUMB, KIND.INDEX, KIND.KEY]) {
    const c = chunkSize(kind);
    for (const p of [0, 1, 33, c - 1, c, c + 1, 2 * c, 3 * c + 5]) assert.equal(plainLength(kind, objectLength(kind, p)), p, `${kind}/${p}`);
  }
  assert.equal(plainLength(KIND.THUMB, 24 + 15), -1, 'a body under 16 bytes');
  assert.equal(plainLength(KIND.THUMB, 24 + C + 16 + 16), -1, 'an empty last chunk after a full one');
  for (let k = 1; k <= 16; k++) assert.equal(plainLength(KIND.THUMB, 24 + C + 16 + k), -1, `a last chunk of ${k} bytes`);
  assert.equal(plainLength(KIND.THUMB, 24 + C + 16 + 17), C + 1);
  assert.equal(dataStart(KIND.ORIGINAL), 2088);
});

test('the nonce is 3 zero bytes, the 64-bit counter big-endian, then the flag; the data binds the header and id', () => {
  assert.deepEqual(nonce(0x0102030405, true), new Uint8Array([0, 0, 0, 0, 0, 0, 1, 2, 3, 4, 5, 1]));
  assert.deepEqual(nonce(2 ** 40 + 7, false), new Uint8Array([0, 0, 0, 0, 0, 1, 0, 0, 0, 0, 7, 0]));
  const h = bytes(30);
  assert.deepEqual(aad(h, id), new Uint8Array(Buffer.concat([Buffer.from('gcb1'), h.subarray(0, 24), id])));
});

test('a small object of every size around a chunk opens to its content', async () => {
  for (const n of [0, 1, C - 1, C, C + 1, 2 * C + 3]) {
    const plain = bytes(n);
    assert.deepEqual(await openSmall(await ikm(), KIND.THUMB, id, seal(master, KIND.THUMB, id, plain)), plain, `${n}`);
  }
});

test('a header that is not ours is refused before any key is used: magic, version, kind, exponent, reserved', async () => {
  const plain = bytes(100);
  const bad = seal(master, KIND.THUMB, id, plain);
  bad[0] = 0x58;
  await refused(bad, { tag: false });
  for (const over of [{ version: 2 }, { version: 0 }, { log2: 20 }, { log2: 15 }, { reserved: 1 }]) {
    // Sealed with that very header, so only the header check can refuse it.
    await refused(seal(master, KIND.THUMB, id, plain, { over }), { tag: false });
  }
  await refused(seal(master, KIND.THUMB, id, plain), { kind: KIND.INDEX, tag: false });
  await refused(seal(master, KIND.INDEX, id, plain, { over: { kind: 5 } }), { kind: KIND.INDEX, tag: false });
  await refused(seal(master, KIND.THUMB, id, plain).subarray(0, 23), { tag: false });
  await refused(seal(master, KIND.THUMB, id, plain).subarray(0, 24), { tag: false });
});

test('a stream cut, reordered, moved, or carrying the wrong flag does not open', async () => {
  const plain = bytes(2 * C + 5);
  const whole = seal(master, KIND.THUMB, id, plain);
  await refused(whole.subarray(0, 24 + 2 * (C + 16)), { tag: true });
  const swapped = whole.slice();
  swapped.set(whole.subarray(24, 24 + C + 16), 24 + C + 16);
  swapped.set(whole.subarray(24 + C + 16, 24 + 2 * (C + 16)), 24);
  await refused(swapped, { tag: true });
  await refused(whole, { withId: randomBytes(32), tag: true });
  await refused(seal(master, KIND.THUMB, id, bytes(9), { chunks: [{ plain: bytes(9), counter: 0, last: false }] }), { tag: true });
  const early = split(plain, C).map((c) => ({ ...c, last: c.counter === 0 ? true : c.last }));
  await refused(seal(master, KIND.THUMB, id, plain, { chunks: early }), { tag: true });
  const renumbered = split(plain, C).map((c) => ({ ...c, counter: c.counter + 1 }));
  await refused(seal(master, KIND.THUMB, id, plain, { chunks: renumbered }), { tag: true });
});

test('a full chunk then an empty last one is refused by its length, though every tag is good', async () => {
  const full = bytes(C);
  const sealed = seal(master, KIND.THUMB, id, full, { chunks: [{ plain: full, counter: 0, last: false }, { plain: new Uint8Array(0), counter: 1, last: true }] });
  assert.equal(sealed.length, 24 + C + 16 + 16);
  await refused(sealed, { tag: false });
});

test('an object a byte short or a byte long is refused', async () => {
  const sealed = seal(master, KIND.THUMB, id, bytes(2 * C));
  await refused(sealed.subarray(0, sealed.length - 1), { tag: true });
  await refused(new Uint8Array([...sealed, 0]), { tag: false });
  await refused(new Uint8Array([...seal(master, KIND.THUMB, id, bytes(5)), 0]), { tag: true });
});

const meta = (json, o = {}) => seal(master, KIND.ORIGINAL, id, bytes(10), { meta: metaPlain(json, o) }).subarray(0, 2088);

test('the metadata block opens with its own key and data; its padding must be zero and its length 2046 at most', async () => {
  const json = entryJson(toHex(id), 10);
  assert.equal(new TextDecoder().decode(await openKind1Meta(await ikm(), id, meta(json))), json);
  const longest = `{"n":"${'a'.repeat(2046 - 8)}"}`;
  assert.equal((await openKind1Meta(await ikm(), id, meta(longest))).length, 2046);
  for (const o of [{ pad: 1 }, { length: 2047 }, { length: 2048 + 100 }]) {
    const e = await refusal(async () => openKind1Meta(await ikm(), id, meta(json, o)));
    assert.deepEqual([e.why, e.detail], ['damaged', undefined], JSON.stringify(o));
  }
  const lastByte = metaPlain(json);
  lastByte[2047] = 1;
  const e = await refusal(async () => openKind1Meta(await ikm(), id, seal(master, KIND.ORIGINAL, id, bytes(1), { meta: lastByte }).subarray(0, 2088)));
  assert.deepEqual([e.why, e.detail], ['damaged', undefined]);
  assert.equal((await refusal(async () => openKind1Meta(await ikm(), randomBytes(32), meta(json)))).detail, 'tag');
  assert.equal((await refusal(async () => openKind1Meta(await ikm(), id, meta(json).subarray(0, 2087)))).why, 'damaged');
});

/** An original of `size` bytes with a block that says `json` (by default a true one), as a Reader. */
function original(size, json = entryJson(toHex(id), size), chunks) {
  const plain = bytes(size);
  const sealed = seal(master, KIND.ORIGINAL, id, plain, { meta: metaPlain(json), chunks: chunks?.(plain) });
  return { plain, reader: memoryReader(sealed, objectLength(KIND.ORIGINAL, size)) };
}

test('an original whose block is not this file is refused at its head', async () => {
  const tombstone = `{"v":2,"k":"del","id":"${toHex(id)}","at":1,"pa":1}`;
  for (const json of [entryJson(toHex(randomBytes(32)), 100), entryJson(toHex(id), 101), `{"v":2,"id":"${toHex(id)}","n":"a","s":100}`, tombstone, '{"n":"a"}', '{"id":1}']) {
    const { reader } = original(100, json);
    assert.equal((await refusal(async () => openOriginal(await ikm(), id, reader))).why, 'damaged', json);
  }
  const short = memoryReader(new Uint8Array(2100));
  assert.equal((await refusal(async () => openOriginal(await ikm(), id, short))).why, 'damaged');
});

test('a range is one read of whole chunks, each with its own counter, and the excess is dropped', async () => {
  const size = 2 * M + 1000;
  const { plain, reader } = original(size);
  const head = await openOriginal(await ikm(), id, reader);
  assert.deepEqual([head.size, head.id32, reader.reads], [size, id, 1]);
  const asked = [];
  const spy = { size: reader.size, readRange: (o, l) => (asked.push([o, l]), reader.readRange(o, l)) };
  for (const [a, b, from, length] of [
    [0, 0, 2088, M + 16],
    [M - 1, M, 2088, 2 * (M + 16)],
    [2 * M, size - 1, 2088 + 2 * (M + 16), 1016],
    [5, size - 1, 2088, reader.size - 2088],
  ]) {
    asked.length = 0;
    assert.deepEqual(await decryptRange(spy, head, a, b), plain.subarray(a, b + 1), `${a}-${b}`);
    assert.deepEqual(asked, [[from, length]], `${a}-${b}`);
  }
  for (const [a, b] of [[-1, 3], [3, 2], [0, size], [0.5, 2]]) assert.equal((await refusal(() => decryptRange(spy, head, a, b))).why, 'bad-answer');
  assert.equal((await refusal(() => decryptRange({ ...spy, size: objectLength(KIND.ORIGINAL, 2 ** 30) }, { ...head, size: 2 ** 30 }, 0, MAX_RANGE))).why, 'too-large');
  const cut = { size: reader.size, readRange: async (o, l) => (await reader.readRange(o, l)).subarray(1) };
  assert.equal((await refusal(() => decryptRange(cut, head, 0, 10))).why, 'bad-answer');
});

test('a changed chunk, or a last chunk sealed as if more followed, does not open; the chunks before it do', async () => {
  const size = M + 10;
  const { reader } = original(size, undefined, (plain) => split(plain, M).map((c) => ({ ...c, last: false })));
  const head = await openOriginal(await ikm(), id, reader);
  assert.equal((await decryptRange(reader, head, 0, 9)).length, 10);
  assert.equal((await refusal(() => decryptRange(reader, head, M, M + 1))).detail, 'tag');
  const good = original(size);
  const head2 = await openOriginal(await ikm(), id, good.reader);
  const changed = { size: good.reader.size, readRange: async (o, l) => (await good.reader.readRange(o, l)).map((b, i) => (i === 7 ? b ^ 1 : b)) };
  assert.equal((await refusal(() => decryptRange(changed, head2, 0, 9))).detail, 'tag');
});

test('share mode: the key, header, id and the manifest size are enough, and the metadata block is never read', async () => {
  const size = M + 77;
  const { plain, reader } = original(size);
  const header = (await reader.readRange(0, 24)).slice();
  const salt = Buffer.from(header.subarray(8, 24));
  const raw = new Uint8Array(derive(master, salt, 'gcb1/obj', KIND.ORIGINAL, id));
  const key = await importObjectKey(raw);
  assert.ok(raw.every((b) => b === 0), 'the raw key is zeroed');
  const asked = [];
  const spy = { size: reader.size, readRange: (o, l) => (asked.push(o), reader.readRange(o, l)) };
  const share = { key, header, id32: id, size };
  assert.deepEqual(await decryptRange(spy, share, 10, M + 5), plain.subarray(10, M + 6));
  assert.ok(asked.every((o) => o >= 2088), 'nothing of the first 2088 bytes is read');
  asked.length = 0;
  for (const wrong of [{ size: size + 1 }, { size: -1 }, { size: 1.5 }, { header: new Uint8Array(header).fill(0, 0, 3) }, { header: Object.assign(new Uint8Array(header), { 4: 2 }) }]) {
    assert.equal((await refusal(() => decryptRange(spy, { ...share, ...wrong }, 0, 0))).why, 'damaged', JSON.stringify(Object.keys(wrong)));
  }
  assert.deepEqual(asked, [], 'a size or a header that does not fit is refused before any read');
  assert.equal((await refusal(() => decryptRange(spy, { ...share, id32: randomBytes(32) }, 0, 0))).detail, 'tag');
});

test('the content reader reads a whole original in windows of 8 chunks, and an empty one with no request', async () => {
  const size = 8 * M + 5;
  const { plain, reader } = original(size);
  const head = await openOriginal(await ikm(), id, reader);
  const before = reader.reads;
  const content = contentReader(reader, head);
  assert.deepEqual(await content.readAll(), plain);
  assert.equal(reader.reads - before, 2);
  assert.deepEqual(await content.readRange(size, 0), new Uint8Array(0));
  const empty = original(0);
  const emptyHead = await openOriginal(await ikm(), id, empty.reader);
  const at = empty.reader.reads;
  assert.deepEqual(await contentReader(empty.reader, emptyHead).readAll(), new Uint8Array(0));
  assert.equal(empty.reader.reads, at);
});

test('a small object opens with its key given (a share manifest key), and not with another', async () => {
  const plain = bytes(C + 9);
  const salt = randomBytes(16);
  const sealed = seal(master, KIND.THUMB, id, plain, { salt });
  const key = () => importObjectKey(new Uint8Array(derive(master, salt, 'gcb1/obj', KIND.THUMB, id)));
  assert.deepEqual(await openSmallWith(await key(), KIND.THUMB, id, sealed), plain);
  assert.equal((await refusal(async () => openSmallWith(await importObjectKey(new Uint8Array(randomBytes(32))), KIND.THUMB, id, sealed))).detail, 'tag');
  assert.equal((await refusal(async () => openSmallWith(await key(), KIND.INDEX, id, sealed))).detail, undefined);
});
