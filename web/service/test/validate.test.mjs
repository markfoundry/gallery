import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import {
  KEY_RE, MAX_BODY_BYTES, MIN_EXP_MS, MAX_EXP_MS, parseShare, parseUrlKeys,
} from '../src/validate.mjs';

const ID = 'a'.repeat(32);
const NOW = 1_800_000_000_000;
const hex = (c, n) => c.repeat(n);
const body = (o) => JSON.stringify(o);
const shareBody = (exp, keys = [`s/${ID}`]) => body({ exp, keys });

test('keys: exactly the contract shapes', () => {
  for (const good of [`s/${hex('0', 32)}`, `o/${hex('f', 64)}`, `t/${hex('1', 64)}`]) assert.ok(KEY_RE.test(good), good);
  const bad = [
    `s/${hex('0', 64)}`, `o/${hex('0', 32)}`, `t/${hex('0', 63)}`, `x/${hex('0', 32)}`, `s/${hex('A', 32)}`,
    `/s/${hex('0', 32)}`, `s/${hex('0', 32)}/`, `s/${hex('0', 32)}\n`, `../s/${hex('0', 32)}`, `s//${hex('0', 32)}`, '',
  ];
  for (const k of bad) assert.ok(!KEY_RE.test(k), JSON.stringify(k));
});

test('a share body: exp 0 or within [now + 60 s, now + 10 years], to the millisecond', () => {
  assert.deepEqual(parseShare(shareBody(0), ID, NOW), { exp: 0, keys: [`s/${ID}`] });
  assert.ok(parseShare(shareBody(NOW + MIN_EXP_MS), ID, NOW));
  assert.equal(parseShare(shareBody(NOW + MIN_EXP_MS - 1), ID, NOW), null);
  assert.ok(parseShare(shareBody(NOW + MAX_EXP_MS), ID, NOW));
  assert.equal(parseShare(shareBody(NOW + MAX_EXP_MS + 1), ID, NOW), null);
  for (const exp of [-1, 1, NOW, 1.5, '0', null, undefined, NaN, 1e300]) assert.equal(parseShare(body({ exp, keys: [`s/${ID}`] }), ID, NOW), null, String(exp));
  assert.equal(parseShare(body({ keys: [`s/${ID}`] }), ID, NOW), null);
});

test('a share body: 1 to 1001 distinct keys, which must include the share manifest', () => {
  const many = (n) => Array.from({ length: n }, (_, i) => `o/${i.toString(16).padStart(64, '0')}`);
  assert.equal(parseShare(shareBody(0, []), ID, NOW), null);
  assert.equal(parseShare(shareBody(0, [`o/${hex('1', 64)}`]), ID, NOW), null, 'no manifest key');
  assert.equal(parseShare(shareBody(0, [`s/${hex('b', 32)}`]), ID, NOW), null, 'another share manifest');
  assert.equal(parseShare(shareBody(0, [`s/${ID}`, `s/${ID}`]), ID, NOW), null, 'duplicate');
  assert.ok(parseShare(shareBody(0, [`s/${ID}`, ...many(1000)]), ID, NOW));
  assert.equal(parseShare(shareBody(0, [`s/${ID}`, ...many(1001)]), ID, NOW), null);
  assert.equal(parseShare(shareBody(0, [`s/${ID}`, 'o/zz']), ID, NOW), null, 'bad key shape');
  assert.equal(parseShare(shareBody(0, [`s/${ID}`, 5]), ID, NOW), null);
  assert.equal(parseShare(body({ exp: 0, keys: `s/${ID}` }), ID, NOW), null);
});

test('bodies that are not an object, not JSON, or too large are refused', () => {
  for (const b of ['', 'null', '[]', '"x"', '{', '5', undefined, null, {}]) assert.equal(parseShare(b, ID, NOW), null, String(b));
  const ok = shareBody(0);
  assert.ok(parseShare(ok + ' '.repeat(MAX_BODY_BYTES - ok.length), ID, NOW), 'exactly 256 KB');
  assert.equal(parseShare(ok + ' '.repeat(MAX_BODY_BYTES - ok.length + 1), ID, NOW), null, 'one byte over');
  // The limit counts bytes, not characters.
  const wide = `{"exp":0,"keys":["s/${ID}"],"x":"${'€'.repeat(MAX_BODY_BYTES / 3)}"}`;
  assert.equal(parseShare(wide, ID, NOW), null);
});

test('the registration the app made for the tier 2 share of the vectors (vectors/share) is accepted as it is', () => {
  const said = JSON.parse(readFileSync(new URL('../../../vectors/share/expected.json', import.meta.url), 'utf8'));
  const { registered, shareId } = said.tier2;
  assert.deepEqual(parseShare(body(registered), shareId, said.signing.atMs), registered);
  assert.equal(said.tier1.registered, null, 'tier 1 registers nothing');
});

test('unknown fields are ignored', () => {
  assert.deepEqual(parseShare(body({ exp: 0, keys: [`s/${ID}`], v: 1 }), ID, NOW), { exp: 0, keys: [`s/${ID}`] });
});

test('a urls body: 1 to 60 keys of the contract shape', () => {
  const many = (n) => Array.from({ length: n }, (_, i) => `t/${i.toString(16).padStart(64, '0')}`);
  assert.deepEqual(parseUrlKeys(body({ keys: many(1) })), many(1));
  assert.equal(parseUrlKeys(body({ keys: many(60) })).length, 60);
  assert.equal(parseUrlKeys(body({ keys: many(61) })), null);
  assert.equal(parseUrlKeys(body({ keys: [] })), null);
  assert.equal(parseUrlKeys(body({})), null);
  assert.equal(parseUrlKeys(body({ keys: ['nope'] })), null);
  assert.equal(parseUrlKeys('[]'), null);
});
