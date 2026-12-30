// The recovery code (docs/CLOUD_BACKUP.md section 2): forgiving typing, the checksum, a Vault code told apart.

import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { test } from 'node:test';

import { ALPHABET, normalize, parseCode } from '../lib/code.js';
import { expected, vector } from './helpers/helpers.mjs';

/** A code of `secret` under `label`, written independently of code.js (bits most significant first, 5 at a time). */
function write(secret, label) {
  const check = createHash('sha256').update(label).update(secret).digest().subarray(0, 4);
  const bits = [...Buffer.concat([secret, check])].map((b) => b.toString(2).padStart(8, '0')).join('');
  return bits.match(/.{5}/g).map((g) => ALPHABET[parseInt(g, 2)]).join('').match(/.{4}/g).join('-');
}

test('the code the app shows is read to its secret, typed any forgiving way', async () => {
  const code = await parseCode(expected.code);
  assert.equal(code.ok, true);
  assert.equal(code.secret.length, 16);
  const messy = ` ${expected.code.toLowerCase().replaceAll('0', 'o').replaceAll('1', 'l')}\r\n`.replaceAll('-', ' -\t');
  assert.deepEqual((await parseCode(messy)).secret, code.secret);
  assert.equal(write(Buffer.from(code.secret), 'gcb1/recovery-check'), expected.code);
});

test('a character outside the alphabet is named before the length is looked at', async () => {
  assert.deepEqual(await parseCode('!' + expected.code), { ok: false, why: 'character', char: '!' });
  assert.deepEqual(await parseCode('U'), { ok: false, why: 'character', char: 'U' });
  // Only a to z are made upper case: a dotless i is not an I, so not a 1.
  assert.deepEqual(await parseCode('\u0131'), { ok: false, why: 'character', char: '\u0131' });
  assert.deepEqual(await parseCode('ABCDE'), { ok: false, why: 'length', count: 5 });
  assert.deepEqual(await parseCode(''), { ok: false, why: 'length', count: 0 });
});

test('one mistyped character fails the checksum; a Vault code is told as one', async () => {
  const chars = [...expected.code.replaceAll('-', '')];
  chars[5] = chars[5] === 'A' ? 'B' : 'A';
  assert.deepEqual(await parseCode(chars.join('')), { ok: false, why: 'checksum' });
  assert.deepEqual(await parseCode(expected.vaultCode), { ok: false, why: 'vault' });
  const secret = Buffer.alloc(16, 7);
  assert.deepEqual(await parseCode(write(secret, 'pv1/recovery-check')), { ok: false, why: 'vault' });
  assert.deepEqual((await parseCode(write(secret, 'gcb1/recovery-check'))).secret, new Uint8Array(secret));
});

test('the shared code vectors (vectors/code) are written, read and refused as the app does', async () => {
  const v = vector('code/codes.json');
  assert.equal(v.alphabet, ALPHABET);
  const hex = (r) => Buffer.from(r.secret).toString('hex');
  for (const c of v.codes) {
    const raw = Buffer.from(c.raw, 'hex');
    assert.deepEqual([write(raw, 'gcb1/recovery-check'), write(raw, 'pv1/recovery-check')], [c.text, c.vault]);
    assert.equal(hex(await parseCode(c.text)), c.raw);
    assert.equal((await parseCode(c.vault)).why, 'vault');
  }
  for (const t of v.typed) assert.equal(hex(await parseCode(t.text)), t.raw, JSON.stringify(t.text));
  for (const r of v.refused) {
    const { text, ...verdict } = r;
    assert.deepEqual(await parseCode(text), { ok: false, ...verdict }, JSON.stringify(text));
  }
});

test('normalising keeps what it does not know, to be refused as it is', () => {
  assert.equal(normalize('ab-c d\te\nf\rg'), 'ABCDEFG');
  assert.equal(normalize('oOiIlL'), '001111');
  assert.equal(normalize('\u00e9_'), '\u00e9_');
});
