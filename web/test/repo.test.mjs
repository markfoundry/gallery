// The repository's own objects (docs/CLOUD_BACKUP.md section 2): repo.json read strictly, a newer one told in any spelling, and
// the key object opened to exactly 0x01 and 32 bytes.

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { test } from 'node:test';

import { utf8 } from '../viewer/lib/bytes.js';
import { KIND, NO_ID } from '../viewer/lib/container.js';
import { importIkm } from '../viewer/lib/hkdf.js';
import { isNewer, markerVersion, openKeyObject, parseRepo } from '../viewer/lib/repo.js';
import { refusal } from './helpers.mjs';
import { seal } from './seal.mjs';

test('repo.json: a whole gcb, a check when it is a string, unknown fields ignored, types never coerced', () => {
  assert.deepEqual(parseRepo(utf8('{"gcb":1,"check":"abc","other":[1]}')), { version: 1, check: 'abc' });
  assert.deepEqual(parseRepo(utf8('{"gcb":1}')), { version: 1, check: null });
  assert.deepEqual(parseRepo(utf8('{"gcb":2,"check":"abc"}')), { version: 2, check: 'abc' });
  assert.deepEqual(parseRepo(utf8('{"gcb":1,"check":5}')), { version: 1, check: null });
  assert.deepEqual(parseRepo(utf8('{"gcb":99999999999999999999}')), { version: 2147483647, check: null });
  for (const bad of ['{"gcb":"1"}', '{"gcb":1.0}', '{"gcb":null}', '{}', '[1]', '{"gcb":1,"gcb":1}', '\ufeff{"gcb":1}', '{"gcb":-99999999999}', '']) {
    assert.equal(parseRepo(utf8(bad)), null, bad);
  }
  assert.equal(parseRepo(new Uint8Array([0x7b, 0xff, 0x7d])), null);
});

test('a marker that says a version above 2 is newer in any spelling; one that says 2 or less, or nothing of the kind, is not', () => {
  for (const newer of ['{"gcb":3}', '{"gcb":3,"check":"x"}', '\ufeff{"gcb":3}', '{"gcb":3,"gcb":3}', "{'gcb':3}", '{"gcb"=3}', '{"gcb"=>3}', '{"gcb":"3"}', '{"gcb":+3}', '{"gcb":99999999999999999999999}', '{"gcb" : 3}']) {
    assert.equal(isNewer(utf8(newer)), true, newer);
  }
  // A bucket something was deleted from says 2, and this reader opens it (docs/CLOUD_DELETE.md section 4), in any spelling.
  for (const not of ['{"gcb":2}', '{"gcb":2,"check":"x"}', '\ufeff{"gcb":2}', "{'gcb':2}", '{"gcb"=>2}', '{"gcb":"2"}', '{"gcb":+2}', '{"gcb":2.5}']) assert.equal(isNewer(utf8(not)), false, not);
  for (const not of ['{"gcb":1}', 'garbage', '', '{"gcb":01}', "{'gcb':1}", '{"gcb":0}', '{"gcb":1.5}', '{"check":"x"}']) assert.equal(isNewer(utf8(not)), false, not);
  assert.equal(markerVersion(utf8('{"gcb": 7')), 7);
  assert.equal(markerVersion(utf8('nothing')), null);
});

const code = randomBytes(16);
const codeIkm = () => importIkm(new Uint8Array(code));
const keyObject = (plain, o) => seal(code, KIND.KEY, NO_ID, plain, o);

test('k opens with the code to the master key', async () => {
  const m = randomBytes(32);
  assert.deepEqual(await openKeyObject(await codeIkm(), keyObject(Buffer.concat([Buffer.from([1]), m]))), new Uint8Array(m));
});

test('a plaintext that is not 0x01 and 32 bytes is not ours, and a key of zeros is never used', async () => {
  const m = randomBytes(32);
  for (const plain of [Buffer.concat([Buffer.from([2]), m]), Buffer.concat([Buffer.from([0]), m]), Buffer.concat([Buffer.from([1]), m.subarray(1)]), Buffer.concat([Buffer.from([1]), m, Buffer.from([0])]), Buffer.alloc(0)]) {
    assert.equal((await refusal(async () => openKeyObject(await codeIkm(), keyObject(plain)))).why, 'not-ours', plain.length + ' bytes');
  }
  assert.equal((await refusal(async () => openKeyObject(await codeIkm(), keyObject(Buffer.concat([Buffer.from([1]), Buffer.alloc(32)]))))).why, 'unusable');
});

test('another code fails the tag of k and is a wrong code; a damaged header is not', async () => {
  const k = keyObject(Buffer.concat([Buffer.from([1]), randomBytes(32)]));
  assert.equal((await refusal(async () => openKeyObject(await importIkm(new Uint8Array(randomBytes(16))), k))).why, 'wrong-code');
  const other = keyObject(Buffer.concat([Buffer.from([1]), randomBytes(32)]), { over: { kind: KIND.THUMB } });
  assert.equal((await refusal(async () => openKeyObject(await codeIkm(), other))).why, 'damaged');
  assert.equal((await refusal(async () => openKeyObject(await codeIkm(), k.subarray(0, 30)))).why, 'damaged');
});
