// The lines and segments of the index (docs/CLOUD_BACKUP.md section 5): types checked and never coerced, strict text, the header; and
// format 2's tombstone (docs/CLOUD_DELETE.md section 3.2, case for case in lines2.test.mjs).

import assert from 'node:assert/strict';
import { test } from 'node:test';

import { utf8 } from '../viewer/lib/bytes.js';
import { parseLine, parseSegment } from '../viewer/lib/entry.js';

const ID = 'ab'.repeat(32);
const line = (extra = '') => `{"id":"${ID}","n":"IMG_1.jpg","s":5${extra}}`;
const kind = (text) => parseLine(text).kind;
const entry = (text) => parseLine(text).entry;

test('only id, n and s are required, and every optional field has its default', () => {
  assert.deepEqual(entry(line()), {
    id: ID, name: 'IMG_1.jpg', folder: '', mime: '', size: 5, modifiedMs: 0, takenMs: 0, width: 0, height: 0,
    privateFolder: false, sha256: null, thumbnail: false, atMs: 0, rebuilt: false,
  });
  for (const missing of [`{"n":"a","s":1}`, `{"id":"${ID}","s":1}`, `{"id":"${ID}","n":"a"}`]) assert.equal(kind(missing), 'malformed', missing);
  assert.equal(entry(line(',"unknown":{"x":[1,2]}')).name, 'IMG_1.jpg');
});

test('a field of the wrong type is damage, optional or not', () => {
  for (const bad of ['"s":"5"', '"s":5.5', '"s":1e2', '"s":3.0', '"s":-1', '"s":9223372036854775808', '"s":null']) {
    assert.equal(kind(`{"id":"${ID}","n":"a",${bad}}`), 'malformed', bad);
  }
  for (const bad of [',"d":5', ',"m":null', ',"mod":"1"', ',"t":1.5', ',"at":true', ',"w":2147483648', ',"h":-2147483649', ',"p":1', ',"th":"true"', ',"rb":null', ',"v":"1"', ',"v":1.0', ',"h256":5', ',"h256":""']) {
    assert.equal(kind(line(bad)), 'malformed', bad);
  }
  assert.equal(entry(line(',"w":2147483647,"h":-2147483648')).height, -2147483648);
});

test('the id is exactly 64 lower-case hex characters, and the size is not negative', () => {
  for (const id of ['AB'.repeat(32), 'ab'.repeat(31), 'ab'.repeat(32) + 'a', 'g'.repeat(64)]) assert.equal(kind(`{"id":"${id}","n":"a","s":1}`), 'malformed', id);
  assert.equal(entry(`{"id":"${ID}","n":"a","s":0}`).size, 0);
});

test('a JSON null is no hash for h256 and only there; a hash is kept as written', () => {
  assert.equal(entry(line(',"h256":null')).sha256, null);
  assert.equal(entry(line(',"h256":"xyz"')).sha256, 'xyz');
});

test('a line of a newer format is skipped whatever else it holds, and is not damage', () => {
  // Format 2 is known here, so a newer format is a `v` above 2 (docs/CLOUD_DELETE.md section 3.2, rule 3).
  assert.equal(kind('{"v":3}'), 'newer');
  assert.equal(kind('{"v":3,"s":"x","id":5}'), 'newer');
  assert.equal(kind('{"v":2,"k":"later","s":"x","id":5}'), 'newer', 'a v 2 kind this reader does not know');
  assert.equal(kind(line(',"v":1')), 'entry');
  assert.equal(kind(line(',"v":-3')), 'entry');
  assert.equal(kind(line(',"v":9223372036854775808')), 'malformed');
});

test('lenient JSON is damage: a key twice, a leading zero, quotes, comments, a byte order mark, too deep', () => {
  for (const bad of [
    `{"id":"${ID}","n":"a","s":1,"\\u0073":2}`, `{"id":"${ID}","n":"a","s":01}`, `{'id':'${ID}','n':'a','s':1}`, `{"id":"${ID}","n":"a","s":1} // c`,
    `\ufeff${line()}`, line(`,"x":${'['.repeat(16)}${']'.repeat(16)}`), '[1]', 'not json',
  ]) {
    assert.equal(kind(bad), 'malformed', bad);
  }
  assert.equal(kind(line(`,"x":${'['.repeat(15)}${']'.repeat(15)}`)), 'entry', 'level 16 in all');
});

test('a whole number written -0 is 0, as the phone reads it; a time past 2^53 is kept exactly', () => {
  assert.equal(entry(line(',"t":-0')).takenMs, 0);
  assert.equal(entry(line(',"at":9007199254740993')).atMs, 9007199254740993n);
  assert.equal(entry(line(',"at":9007199254740991')).atMs, 9007199254740991);
});

test('a v 2 line with k del is a tombstone; one without a string k, or with a field missing or wrong, is damage and no tombstone', () => {
  const tomb = (extra = '') => `{"v":2,"k":"del","id":"${ID}","at":5,"pa":7${extra}}`;
  assert.deepEqual(parseLine(tomb()), { kind: 'tombstone', tombstone: { id: ID, atMs: 5, purgeAfterMs: 7 }, raises: true });
  assert.deepEqual(parseLine(`{"v":2,"k":"del","id":"${ID}","at":9007199254740993,"pa":9223372036854775807}`).tombstone, {
    id: ID, atMs: 9007199254740993n, purgeAfterMs: 9223372036854775807n,
  });
  const damaged = { kind: 'malformed', tombstone: true, raises: true };
  for (const [bad, want] of [
    ['{"v":2}', { kind: 'malformed', raises: true }], [`{"v":2,"id":"${ID}","n":"a","s":5}`, { kind: 'malformed', raises: true }],
    [`{"v":2,"k":null,"id":"${ID}","at":5,"pa":7}`, { kind: 'malformed', raises: true }], [tomb(',"pa":7'), { kind: 'malformed' }],
    [`{"v":2,"k":"del","id":"${ID}","at":5}`, damaged], [`{"v":2,"k":"del","id":"${ID}","at":5,"pa":4}`, damaged], [`{"v":2,"k":"del","id":"${ID.toUpperCase()}","at":5,"pa":7}`, damaged],
  ]) {
    assert.deepEqual(parseLine(bad), want, bad);
  }
  assert.deepEqual([parseLine('{"v":3}'), parseLine(`{"v":2,"k":"move"}`)], [{ kind: 'newer', raises: true }, { kind: 'newer', raises: true }]);
  assert.equal(parseLine(line(',"v":1')).raises, undefined, 'a version 1 line raises nothing');
  assert.equal(kind(`{"k":"del","id":"${ID}","n":"a","s":5,"at":5,"pa":7}`), 'entry', 'no v: never a tombstone');
});

const segment = (text) => parseSegment(utf8(text));

test('a segment is its first non-blank line and its entries; blank lines are ignored and damaged lines counted', () => {
  const s = segment(`\n  \r\n{"replaces":[],"seq":7,"seg":1}\n${line()}\n\t\n{"v":3}\nnot json\n${line(',"s":2')}`);
  assert.deepEqual([s.seq, s.replaces, s.entries.length, s.malformed], [7, [], 1, 2]);
  assert.deepEqual(segment('{"seg":1,"seq":1,"replaces":[3,2147483647]}').replaces, [3, 2147483647]);
});

test('a segment keeps its tombstones beside its entries, in their order, and counts damaged tombstones and newer lines on their own', () => {
  const t = (n, at) => `{"v":2,"k":"del","id":"${String(n).repeat(64)}","at":${at},"pa":${at}}`;
  const s = segment(`{"seg":1,"seq":2}\n${t(1, 9)}\n${line()}\n${t(2, 3)}\n{"v":2,"k":"del","id":"${ID}","at":1}\n{"v":2,"k":"undel"}\nnot json\n{"v":3}`);
  assert.deepEqual([s.entries.length, s.tombstones.map((x) => x.atMs), s.malformed, s.damagedTombstones, s.newer, s.raises], [1, [9, 3], 2, 1, 2, true]);
  const v1 = segment(`{"seg":1,"seq":2}\n${line()}\nnot json`);
  assert.deepEqual([v1.malformed, v1.damagedTombstones, v1.newer, v1.raises], [1, 0, 0, false]);
});

test('a segment without a valid first line is unreadable', () => {
  for (const head of ['{"seg":2,"seq":1}', '{"seg":1,"seq":0}', '{"seg":1,"seq":2147483648}', '{"seg":1}', '{"seq":1}', '{"seg":1.0,"seq":1}', '{"seg":1,"seq":"1"}',
    '{"seg":1,"seq":1,"replaces":[0]}', '{"seg":1,"seq":1,"replaces":["2"]}', '{"seg":1,"seq":1,"replaces":null}', '{"seg":1,"seq":1,"replaces":2}', '[{"seg":1,"seq":1}]',
    '{"seg":1,"seq":1,"seg":1}', line()]) {
    assert.equal(segment(`${head}\n${line()}`), null, head);
  }
  assert.equal(segment(''), null);
});

test('text is strict UTF-8 and lines end at \\n only', () => {
  const head = '{"seg":1,"seq":1}\n';
  for (const bad of [[0x80], [0xc0, 0x80], [0xed, 0xa0, 0x80], [0xe2, 0x82], [0xff]]) {
    assert.equal(parseSegment(new Uint8Array([...utf8(head + line()), 0x0a, ...bad])), null, bad.join(' '));
  }
  // Two entries joined by \r, U+2028 or U+0085 are one line that is no entry; a no-break space alone is content, and damage.
  for (const joiner of ['\r', '\u2028', '\u0085']) assert.equal(segment(head + line() + joiner + line()).malformed, 1, JSON.stringify(joiner));
  assert.equal(segment(`${head}\u00a0\n${line()}`).malformed, 1);
  assert.equal(segment(`${head}${line()}\r\n${line()}\r`).entries.length, 2);
});
