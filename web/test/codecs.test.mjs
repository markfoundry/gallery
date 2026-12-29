// base64url, hex and HKDF (the RFC 5869 test cases 1 to 3).

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { test } from 'node:test';

import { decode, encode } from '../viewer/lib/b64.js';
import { fromHex, toHex } from '../viewer/lib/hex.js';
import { hkdf, importIkm } from '../viewer/lib/hkdf.js';

test('base64url without padding matches the platform and reads back', () => {
  for (let n = 0; n < 70; n++) {
    const bytes = new Uint8Array(randomBytes(n));
    const text = encode(bytes);
    assert.equal(text, Buffer.from(bytes).toString('base64url'));
    assert.deepEqual(decode(text), bytes);
  }
});

test('base64url that is not canonical is refused', () => {
  for (const bad of ['AA==', 'A', 'AAAAA', 'A+', 'A/', 'A A', 'AB', 'AAB']) assert.equal(decode(bad), null, bad);
  assert.deepEqual(decode('AA'), new Uint8Array([0]));
  assert.deepEqual(decode(''), new Uint8Array(0));
});

test('hex is lower case both ways', () => {
  assert.equal(toHex(new Uint8Array([0, 15, 16, 255])), '000f10ff');
  assert.deepEqual(fromHex('000f10ff'), new Uint8Array([0, 15, 16, 255]));
  for (const bad of ['0F', 'abc', 'zz', ' 00', null]) assert.equal(fromHex(bad), null, String(bad));
});

const h = (s) => new Uint8Array(Buffer.from(s, 'hex'));

test('HKDF-SHA256 gives the RFC 5869 answers, and the key material given is zeroed', async () => {
  const cases = [
    ['0b'.repeat(22), '000102030405060708090a0b0c', 'f0f1f2f3f4f5f6f7f8f9', 42, '3cb25f25faacd57a90434f64d0362f2a2d2d0a90cf1a5a4c5db02d56ecc4c5bf34007208d5b887185865'],
    [
      [...Array(80).keys()].map((i) => i.toString(16).padStart(2, '0')).join(''),
      [...Array(80).keys()].map((i) => (0x60 + i).toString(16).padStart(2, '0')).join(''),
      [...Array(80).keys()].map((i) => (0xb0 + i).toString(16).padStart(2, '0')).join(''),
      82,
      'b11e398dc80327a1c8e7f78c596a49344f012eda2d4efad8a050cc4c19afa97c59045a99cac7827271cb41c65e590e09da3275600c2f09b8367793a9aca3db71cc30c58179ec3e87c14c01d5c1f3434f1d87',
    ],
    ['0b'.repeat(22), '', '', 42, '8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8'],
  ];
  for (const [ikm, salt, info, length, okm] of cases) {
    const raw = h(ikm);
    const k = await importIkm(raw);
    assert.ok(raw.every((b) => b === 0), 'zeroed');
    assert.equal(toHex(await hkdf(k, h(salt), h(info), length)), okm);
  }
});
