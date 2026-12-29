// The manifest's plaintext: the Kotlin ones read back, then exactly what is refused (every field, the caps, sv, the pin on every address)
// and the type allow-list. Addresses are built at run time.

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { test } from 'node:test';

import { decode } from '../viewer/lib/b64.js';
import { MAX_ITEMS, MAX_MANIFEST, parseManifest } from '../viewer/lib/manifest.js';
import { makePinner } from '../viewer/lib/pin.js';
import { TYPES, typeClass } from '../viewer/lib/types.js';
import { loadShareFixtures, refusal } from './helpers.mjs';
import { AT, presign } from './share-kit.mjs';

const config = { host: 's3.us-west-004.fake.invalid', bucket: 'photos', prefix: 'phone/' };
const creds = { region: 'us-west-004', keyId: `key${randomBytes(6).toString('hex')}`, secret: randomBytes(20).toString('base64url') };
const pin = makePinner(config);
const sign = (key, over = {}) => presign({ host: config.host, path: `/photos/phone/${key}`, ...creds, at: AT, expires: 600, ...over });
const key32 = () => randomBytes(32).toString('base64url');
const bytes = (o) => Buffer.from(typeof o === 'string' ? o : JSON.stringify(o));
const idOf = () => randomBytes(32).toString('hex');

function item(over = {}, tier = 1) {
  const id = over.id ?? idOf();
  const base = { id, n: 'IMG_1.jpg', m: 'image/jpeg', s: 1234, w: 4000, h: 3000, dt: AT, k: key32(), tk: key32() };
  const out = { ...base, ...over };
  if (tier === 1 && !('u' in over)) out.u = { o: sign(`o/${id}`), ...(out.tk ? { th: sign(`t/${id}`) } : {}) };
  return out;
}
const mani = (items, over = {}) => ({ sv: 1, c: AT, e: AT + 1000, i: items, ...over });
const refused = async (obj, tier = 1, why = 'damaged') => assert.equal((await refusal(async () => parseManifest(bytes(obj), tier, pin))).why, why, JSON.stringify(obj).slice(0, 120));

test('the manifests the Kotlin code made are read, with every field and the keys the fixtures say', async () => {
  const { said } = loadShareFixtures();
  const kotlin = { host: said.bucket.host, bucket: said.bucket.bucket, prefix: said.bucket.prefix };
  for (const [tier, t] of [[1, said.tier1], [2, said.tier2]]) {
    const m = parseManifest(Buffer.from(t.manifest, 'base64url'), tier, makePinner(kotlin));
    assert.deepEqual([m.created, m.end, m.title, m.items.length], [said.signing.atMs, t.endMs, '', 1]);
    const i = m.items[0];
    assert.deepEqual([i.id, i.name, i.mime, i.kind, i.size, i.width, i.height, i.takenMs, i.k, i.tk], [said.item.id, said.item.name, said.item.mime, 'image', said.item.size, 28, 28, said.item.dt, said.item.ko, said.item.kt]);
    assert.deepEqual(decode(i.k), decode(said.item.ko));
    if (tier === 1) assert.match(i.urls.th, new RegExp(`/phone/t/${said.item.id}\\?`));
    else assert.equal(i.urls, null);
  }
});

test('an item is read as exactly the documented letters; an index line\'s folder and private flag are never read, and unknown keys are ignored', () => {
  const m = parseManifest(bytes(mani([item({ d: 'DCIM/Camera/', p: true, folder: 'x', h256: 'y', th: true, extra: { a: 1 } })], { title: 'Trip', extra: [1], d: 'z' })), 1, pin);
  assert.deepEqual(Object.keys(m).sort(), ['created', 'end', 'items', 'title']);
  assert.deepEqual(Object.keys(m.items[0]).sort(), ['height', 'id', 'k', 'kind', 'mime', 'name', 'size', 'takenMs', 'tk', 'urls', 'width']);
  assert.equal(m.title, 'Trip');
  const lean = parseManifest(bytes(mani([item({ m: undefined, w: undefined, h: undefined, dt: undefined, tk: undefined })], { e: 0 })), 1, pin).items[0];
  assert.deepEqual([lean.mime, lean.kind, lean.width, lean.height, lean.takenMs, lean.tk, lean.urls.th], ['', 'other', 0, 0, 0, null, null]);
});

test('sv above 1 is a newer link whatever else the text holds; sv of 1 only is read', async () => {
  await refused({ sv: 2, c: 1, e: 0, i: [], newer: true }, 1, 'newer-link');
  await refused({ sv: 99, whatever: 'else' }, 2, 'newer-link');
  await refused({ sv: 2 ** 53 + 1 }, 2, 'newer-link');
  for (const sv of [0, -1, '1', 1.5, null, true, [1]]) await refused(JSON.parse(JSON.stringify({ ...mani([item()]), sv })), 1);
  await refused('{"sv":1.0,"c":1,"e":0,"i":[]}', 1);
  const { sv, ...none } = mani([item()]);
  await refused(none);
});

test('a date that cannot be shown is a date not known, never damage: nanoseconds, before 1970, past a JavaScript date, any Long', () => {
  const read = (items, over) => parseManifest(bytes(mani(items, over)), 1, pin);
  const odd = [1.7e18, -5, -(2 ** 62), 2 ** 62, 9_007_199_254_740_993, 8.64e15 + 2, 0];
  const m = read(odd.map((dt) => item({ dt })));
  assert.deepEqual(m.items.map((i) => i.takenMs), [0, 0, 0, 0, 0, 0, 0]);
  assert.deepEqual(read([item({ dt: 8.64e15 })]).items.map((i) => i.takenMs), [8.64e15], 'the last date a JavaScript date holds is shown');
  assert.deepEqual(read([item()], { c: 1.7e18 }).created, 0);
  for (const e of [1.7e18, -1, 2 ** 62, 8.64e15 + 2]) assert.equal(read([item()], { e }).end, null, `an end of ${e} is not known (and not "never")`);
  assert.equal(read([item()], { e: 0 }).end, 0, 'no end is still no end');
  assert.equal(read([item()], { e: AT + 1000 }).end, AT + 1000);
});

test('a field that is JSON null is damage, as on the phone, at every level; an unknown key is never read, so a null there is nothing', async () => {
  const top = ['sv', 'c', 'e', 'title', 'i'];
  const inItem = ['id', 'n', 'm', 's', 'w', 'h', 'dt', 'k', 'tk', 'u'];
  for (const key of top) await refused({ ...mani([item()]), [key]: null });
  for (const key of inItem) await refused(mani([item({ [key]: null })]), 1).catch((e) => { throw new Error(`item ${key}: ${e.message}`); });
  for (const key of ['o', 'th']) {
    const id = idOf();
    await refused(mani([item({ id, u: { o: sign(`o/${id}`), th: sign(`t/${id}`), [key]: null } })]), 1).catch((e) => { throw new Error(`address ${key}: ${e.message}`); });
  }
  await refused(mani([item({}, 2)].map((i) => ({ ...i, u: null }))), 2);
  await refused(mani([item(), null]));
  assert.equal(parseManifest(bytes({ ...mani([item({ extra: null })]), more: null }), 1, pin).items.length, 1, 'a key the viewer does not read is ignored, null or not');
});

test('the title is at most 200 characters', async () => {
  assert.equal(parseManifest(bytes(mani([item()], { title: 'a'.repeat(200) })), 1, pin).title.length, 200);
  assert.equal(parseManifest(bytes(mani([item()], { title: '\u{1F600}'.repeat(150) })), 1, pin).title, '\u{1F600}'.repeat(150), 'characters, not the halves of a pair');
  await refused(mani([item()], { title: 'a'.repeat(201) }));
  await refused(mani([item()], { title: '\u{1F600}'.repeat(201) }));
});

test('the caps: 1 to 500 items, and a manifest of at most 8 MiB', async () => {
  const many = (n) => mani(Array.from({ length: n }, () => item({ tk: undefined }, 2)));
  assert.equal(parseManifest(bytes(many(MAX_ITEMS)), 2, pin).items.length, 500);
  await refused(many(MAX_ITEMS + 1), 2);
  await refused(many(0), 2);
  assert.equal((await refusal(async () => parseManifest(new Uint8Array(MAX_MANIFEST + 1).fill(32), 2, pin))).why, 'damaged');
  await refused({ ...mani([item()]), i: 'x' });
  await refused({ ...mani([item()]), i: { 0: item() } });
});

test('every field is checked and none is coerced', async () => {
  const bad = {
    'id upper case': { id: idOf().toUpperCase() }, 'id short': { id: 'ab' }, 'id a number': { id: 5 }, 'no name': { n: undefined }, 'name a number': { n: 5 }, 'type a number': { m: 5 }, 'type null': { m: null },
    'size missing': { s: undefined }, 'size a string': { s: '12' }, 'size negative': { s: -1 }, 'size fractional': { s: 1.5 }, 'size past 2^53': { s: 2 ** 60 }, 'size an object': { s: { a: 1 } },
    'width a string': { w: '4' }, 'width past int': { w: 2 ** 31 }, 'height fractional': { h: 2.5 }, 'date a string': { dt: 'x' }, 'date fractional': { dt: 1.5 }, 'date past a Long': { dt: 2 ** 64 }, 'date below a Long': { dt: -(2 ** 64) },
    'key missing': { k: undefined }, 'key a number': { k: 5 }, 'key 31 bytes': { k: randomBytes(31).toString('base64url') }, 'key 33 bytes': { k: randomBytes(33).toString('base64url') },
    'key padded': { k: `${key32()}=` }, 'key standard alphabet': { k: Buffer.alloc(32, 0xfb).toString('base64') }, 'key not canonical': { k: `${key32().slice(0, -1)}B` },
    'thumbnail key short': { tk: randomBytes(16).toString('base64url') }, 'thumbnail key a number': { tk: 5 },
  };
  for (const [name, over] of Object.entries(bad)) {
    const i = item(over);
    for (const [k, v] of Object.entries(over)) if (v === undefined) delete i[k];
    await refused(mani([i]), 1).catch((e) => { throw new Error(`${name}: ${e.message}`); });
  }
  for (const over of [{ c: undefined }, { c: '1' }, { c: 1.5 }, { e: undefined }, { e: '0' }, { e: 1.5 }, { e: 2 ** 64 }, { c: -(2 ** 64) }, { title: 5 }, { title: null }]) {
    const m = mani([item()], over);
    for (const [k, v] of Object.entries(over)) if (v === undefined) delete m[k];
    await refused(m);
  }
  const a = idOf();
  await refused(mani([item({ id: a }), item({ id: a })]), 1);
  await refused(mani([item(), 5]));
  await refused(mani([item(), null]));
  await refused(mani([[item()]]));
});

test('tier 1 needs an address for every item and a thumbnail address exactly when there is a thumbnail key; tier 2 has none', async () => {
  const id = idOf();
  await refused(mani([item({ id, u: undefined })]), 1);
  await refused(mani([item({ id, u: 'https://x.example/' })]), 1);
  await refused(mani([item({ id, u: {} })]), 1);
  await refused(mani([item({ id, u: { o: sign(`o/${id}`) } })]), 1);
  await refused(mani([item({ id, tk: undefined, u: { o: sign(`o/${id}`), th: sign(`t/${id}`) } })]), 1);
  await refused(mani([item({ id, u: { o: 5, th: sign(`t/${id}`) } })]), 1);
  await refused(mani([item({ id }, 1)]), 2);
  await refused(mani([item({ id, u: { o: sign(`o/${id}`) } })]), 2);
  assert.equal(parseManifest(bytes(mani([item({ id, tk: undefined })], {})), 1, pin).items[0].urls.th, null);
});

test('every address of a tier 1 item must be the pinned bucket\'s own address of that item\'s own object', async () => {
  const id = idOf();
  const other = idOf();
  const good = { o: sign(`o/${id}`), th: sign(`t/${id}`) };
  assert.equal(parseManifest(bytes(mani([item({ id, u: good })])), 1, pin).items[0].urls.o, good.o);
  const cases = {
    'another id': { ...good, o: sign(`o/${other}`) }, 'a thumbnail address for another id': { ...good, th: sign(`t/${other}`) }, 'the thumbnail address for the original': { ...good, o: good.th },
    'the original for the thumbnail': { ...good, th: good.o }, 'another host': { ...good, o: presign({ host: 'evil.fake.invalid', path: `/photos/phone/o/${id}`, ...creds, at: AT, expires: 600 }) },
    'another bucket': { ...good, o: presign({ host: config.host, path: `/other/phone/o/${id}`, ...creds, at: AT, expires: 600 }) },
    'another folder': { ...good, th: presign({ host: config.host, path: `/photos/other/t/${id}`, ...creds, at: AT, expires: 600 }) },
    'http': { ...good, o: sign(`o/${id}`).replace('https:', 'http:') }, 'a manifest address in place of an object': { ...good, o: sign(`s/${randomBytes(16).toString('hex')}`) },
  };
  for (const [name, u] of Object.entries(cases)) {
    await refused(mani([item({ id, u })]), 1, 'pin').catch((e) => { throw new Error(`${name}: ${e.message}`); });
  }
});

test('the text must be strict JSON in strict UTF-8: a key twice, a lenient form, a byte order mark, nesting too deep, bytes that are not UTF-8', async () => {
  const good = JSON.stringify(mani([item({ tk: undefined }, 2)]));
  await refused(good.replace('"sv":1', '"sv":1,"sv":1'), 2);
  await refused(good.replace('"sv":1', '"sv":01'), 2);
  await refused(`${good},`, 2);
  await refused(`﻿${good}`, 2);
  await refused(good.replace('{"sv"', '{"sv" ').replace('"i":[', '"i":[ /*x*/ '), 2);
  await refused(`{"sv":1,"c":1,"e":0,"x":${'['.repeat(20)}${']'.repeat(20)},"i":[]}`, 2);
  await refused('', 2);
  await refused('[]', 2);
  await refused('"x"', 2);
  assert.equal((await refusal(async () => parseManifest(Buffer.concat([Buffer.from('{"sv":1,"c":1,"e":0,"title":"'), Buffer.from([0xc3, 0x28]), Buffer.from('","i":[]}')]), 2, pin))).why, 'damaged');
  assert.equal(parseManifest(bytes('{"sv":1,"c":1,"e":0,"title":"caf\\u00e9 \\ud83d\\ude00","i":[' + JSON.stringify(item({ tk: undefined }, 2)) + ']}'), 2, pin).title, 'café 😀');
});

test('the type allow-list: exactly the twelve types the app writes, matched exactly; anything else is a download', () => {
  assert.deepEqual([...TYPES.image, ...TYPES.video].sort(), ['image/avif', 'image/gif', 'image/heic', 'image/heif', 'image/jpeg', 'image/png', 'image/webp', 'video/3gpp', 'video/mp4', 'video/quicktime', 'video/webm', 'video/x-matroska'].sort());
  for (const m of TYPES.image) assert.equal(typeClass(m), 'image', m);
  for (const m of TYPES.video) assert.equal(typeClass(m), 'video', m);
  for (const m of ['image/svg+xml', 'text/html', 'application/pdf', 'application/octet-stream', 'image/x-icon', 'video/x-flv', 'video/ogg', 'audio/mpeg', 'image/*', 'image/', 'image', 'video/mp4 ', ' video/mp4', 'video/mp4; codecs=avc1', 'IMAGE/JPEG', 'Image/Jpeg', 'image/jpegx', 'ximage/jpeg', 'image/jpeg\n', '', 'text/javascript', 'application/xhtml+xml', 'image/svg']) {
    assert.equal(typeClass(m), 'other', JSON.stringify(m));
  }
  assert.equal(parseManifest(bytes(mani([item({ m: 'image/svg+xml' })])), 1, pin).items[0].kind, 'other');
});
