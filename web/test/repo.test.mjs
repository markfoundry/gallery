// The repository's own objects (docs/CLOUD_BACKUP.md section 2): repo.json read strictly, a newer one told in any spelling, and
// the key object opened to exactly 0x01 and 32 bytes.

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { test } from 'node:test';

import { utf8 } from '../viewer/lib/bytes.js';
import { KIND, NO_ID } from '../viewer/lib/container.js';
import { importIkm } from '../viewer/lib/hkdf.js';
import { openKeyObject, readMarker } from '../viewer/lib/repo.js';
import { refusal } from './helpers.mjs';
import { seal } from './seal.mjs';

test('repo.json: a whole gcb, a check when it is a string, unknown fields ignored, types never coerced', () => {
  const accepted = (version, check) => ({ verdict: 'accepted', version, check, r: null });
  assert.deepEqual(readMarker(utf8('{"gcb":1,"check":"abc","other":[1]}')), accepted(1, 'abc'));
  assert.deepEqual(readMarker(utf8('{"gcb":1}')), accepted(1, null));
  assert.deepEqual(readMarker(utf8('{"gcb":2,"check":"abc"}')), accepted(2, 'abc'));
  assert.deepEqual(readMarker(utf8('{"gcb":1,"check":5}')), accepted(1, null));
  assert.deepEqual(readMarker(utf8('{"gcb":99999999999999999999}')), { verdict: 'newer' });
  for (const [bad, says] of [['{"gcb":"1"}', 1], ['{"gcb":1.0}', 1], ['{"gcb":null}', null], ['{}', null], ['[1]', null], ['{"gcb":1,"gcb":1}', 1], ['\ufeff{"gcb":1}', 1], ['{"gcb":-99999999999}', null], ['', null]]) {
    assert.deepEqual(readMarker(utf8(bad)), { verdict: 'damaged', says }, bad);
  }
  assert.deepEqual(readMarker(new Uint8Array([0x7b, 0xff, 0x7d])), { verdict: 'damaged', says: null });
  // A strict gcb of 0 or less is damaged whatever else the text holds: what a string inside it says is never looked for.
  assert.deepEqual(readMarker(utf8(`{"x":"'gcb':3","gcb":-99999999999}`)), { verdict: 'damaged', says: null });
});

test('a marker that says a version above 2 is newer in any spelling; a strict 1 or 2 is accepted; anything else is damaged and says what it can', () => {
  for (const newer of ['{"gcb":3}', '{"gcb":3,"check":"x"}', '\ufeff{"gcb":3}', '{"gcb":3,"gcb":3}', "{'gcb':3}", '{"gcb"=3}', '{"gcb"=>3}', '{"gcb":"3"}', '{"gcb":+3}', '{"gcb":99999999999999999999999}', '{"gcb" : 3}']) {
    assert.deepEqual(readMarker(utf8(newer)), { verdict: 'newer' }, newer);
  }
  // A bucket something was deleted from says 2, and this reader opens it (docs/CLOUD_DELETE.md section 4); a lenient spelling of 2 is a
  // damaged marker that says 2: a warning, never a refusal (case for case in markers.json).
  assert.deepEqual(readMarker(utf8('{"gcb":2,"check":"x","r":7}')), { verdict: 'accepted', version: 2, check: 'x', r: 7 });
  assert.deepEqual(readMarker(utf8('{"gcb":1,"r":7}')), { verdict: 'accepted', version: 1, check: null, r: null });
  assert.equal(readMarker(utf8('{"gcb":2,"r":9223372036854775807}')).r, 9223372036854775807n);
  for (const r of ['-1', '1.5', '"5"', '9223372036854775808', 'null']) assert.equal(readMarker(utf8(`{"gcb":2,"r":${r}}`)).r, null, `r ${r}: just raised`);
  for (const two of ['\ufeff{"gcb":2}', "{'gcb':2}", '{"gcb"=>2}', '{"gcb":"2"}', '{"gcb":+2}', '{"gcb":2.5}']) assert.deepEqual(readMarker(utf8(two)), { verdict: 'damaged', says: 2 }, two);
  for (const [text, says] of [['{"gcb":01}', 1], ["{'gcb':1}", 1], ['{"gcb":1.5}', 1], ['{"gcb":0}', null], ['{"gcb":-1}', null], ['garbage', null], ['', null], ['{"check":"x"}', null]]) {
    assert.deepEqual(readMarker(utf8(text)), { verdict: 'damaged', says }, text);
  }
  assert.deepEqual(readMarker(utf8('{"gcb": 7')), { verdict: 'newer' }, 'a marker cut short still says its version');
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
