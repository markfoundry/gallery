// The folder prefix rule (docs/CLOUD_BACKUP.md section 1), and `s` reserved for sharing.

import assert from 'node:assert/strict';
import { test } from 'node:test';

import { folderPrefix } from '../viewer/lib/prefix.js';

test('a prefix is trimmed of spaces and slashes and always ends in one slash; empty is the root', () => {
  assert.deepEqual(folderPrefix(''), { prefix: '' });
  assert.deepEqual(folderPrefix(' / '), { prefix: '' });
  assert.deepEqual(folderPrefix('  phone '), { prefix: 'phone/' });
  assert.deepEqual(folderPrefix('/phone/'), { prefix: 'phone/' });
  assert.deepEqual(folderPrefix('\u3000a/b//'), { prefix: 'a/b/' });
  assert.deepEqual(folderPrefix('/ phone'), { prefix: ' phone/' });
  assert.deepEqual(folderPrefix('a'.repeat(100)), { prefix: `${'a'.repeat(100)}/` });
});

test('long, control characters, a backslash, and empty or dot parts are refused', () => {
  assert.deepEqual(folderPrefix('a'.repeat(101)), { why: 'long' });
  for (const t of ['a\\b', 'a\u0001b', 'a\u007fb', 'a\u001fb']) assert.deepEqual(folderPrefix(t), { why: 'character' }, JSON.stringify(t));
  for (const t of ['a//b', '.', 'a/./b', '..', 'a/..']) assert.deepEqual(folderPrefix(t), { why: 'part' }, t);
});

test('the repository names and s are refused at any depth, and nothing else is', () => {
  for (const t of ['o', 't', 'x', 'k', 'repo.json', 's', 'phone/o', 'a/s/b', 'x/phone']) assert.deepEqual(folderPrefix(t), { why: 'reserved' }, t);
  for (const t of ['oo', 'S', 'O', 'repo', 'repo.json2', 'ks', 'phone.o']) assert.equal(folderPrefix(t).prefix, `${t}/`, t);
});

test('a byte order mark is not trimmed (as the app trims), a file separator is', () => {
  assert.deepEqual(folderPrefix('\ufeffphone'), { prefix: '\ufeffphone/' });
  assert.deepEqual(folderPrefix('\u001fphone'), { prefix: 'phone/' });
});
