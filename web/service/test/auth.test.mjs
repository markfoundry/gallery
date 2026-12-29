import { test, mock } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { isOwner, sameSecret } from '../src/auth.mjs';

const token = crypto.randomBytes(32).toString('base64url');
const hash = crypto.createHash('sha256').update(token).digest('hex');

test('the owner token is its 43 base64url characters, hashed as text', () => {
  assert.equal(token.length, 43);
  assert.equal(isOwner(`Bearer ${token}`, hash), true);
});

test('wrong, missing and malformed credentials are refused', () => {
  const other = crypto.randomBytes(32).toString('base64url');
  const refused = [
    `Bearer ${other}`, `bearer ${token}`, `Bearer ${token} `, ` Bearer ${token}`, `Bearer ${token}x`, `Bearer ${token.slice(1)}`,
    `Basic ${token}`, token, 'Bearer ', '', undefined, null, 5,
  ];
  for (const h of refused) assert.equal(isOwner(h, hash), false, String(h));
});

test('a malformed stored hash refuses everyone, even the empty token', () => {
  for (const bad of ['', 'zz', hash.toUpperCase(), hash.slice(1), undefined, null]) {
    assert.equal(isOwner(`Bearer ${token}`, bad), false, String(bad));
  }
  const emptyHash = crypto.createHash('sha256').update('').digest('hex');
  assert.equal(isOwner('', emptyHash), false);
  assert.equal(isOwner(undefined, emptyHash), false);
});

test('comparisons go through timingSafeEqual on two 32-byte digests', () => {
  const calls = [];
  const real = crypto.timingSafeEqual;
  mock.method(crypto, 'timingSafeEqual', (a, b) => {
    calls.push([a.length, b.length]);
    return real(a, b);
  });
  try {
    isOwner(`Bearer ${token}`, hash);
    isOwner('garbage', hash);
    isOwner(`Bearer ${token}`, 'not a hash');
    sameSecret('abc', 'abc');
    sameSecret(undefined, 'abc');
    sameSecret('a much longer value than the expected one', 'abc');
  } finally {
    mock.restoreAll();
  }
  assert.equal(calls.length, 6, 'every check compares, even when the input is malformed');
  for (const c of calls) assert.deepEqual(c, [32, 32]);
});

test('sameSecret: equal strings only, whatever their length', () => {
  assert.equal(sameSecret('abc', 'abc'), true);
  for (const g of ['abd', 'ab', 'abcd', '', undefined, null, 5, ['abc']]) assert.equal(sameSecret(g, 'abc'), false, String(g));
});
