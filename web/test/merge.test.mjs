// The merge on its own, case for case as the app's IndexMergeTest: the fold by id, the rows, the replaced segments, the counts.

import assert from 'node:assert/strict';
import { createHash } from 'node:crypto';
import { test } from 'node:test';

import { mergeSegments } from '../viewer/lib/merge.js';

const id = (n) => createHash('sha256').update(`id${n}`).digest('hex');
const e = (n, o = {}) => ({
  id: id(n), name: `IMG_${n}.jpg`, folder: 'DCIM/', mime: 'image/jpeg', size: 1000 + n, modifiedMs: 10, takenMs: 100 + n, width: 0, height: 0,
  privateFolder: false, sha256: `h${n}`, thumbnail: true, atMs: 1, rebuilt: false, ...o,
});
const seg = (seq, entries, replaces = [], malformed = 0) => ({ seq, replaces, entries, tombstones: [], malformed, damagedTombstones: 0, newer: 0, raises: false });
const ids = (rows) => rows.map((r) => r.id);

test('rows are newest first, with no date last, and the id breaks a tie', () => {
  const { entries } = mergeSegments([seg(1, [e(1, { takenMs: 50 }), e(2, { takenMs: 0 }), e(3, { takenMs: 90 }), e(4, { takenMs: 50 }), e(5, { takenMs: 0 }), e(6, { takenMs: -7 })])]);
  assert.deepEqual(ids(entries), [id(3), ...[id(1), id(4)].sort(), id(6), ...[id(2), id(5)].sort()]);
});

test('the same folder and name is one row, the newest copy shown and the others older', () => {
  const a1 = e(1, { name: 'A.jpg', modifiedMs: 5, atMs: 9 });
  const a2 = e(2, { name: 'A.jpg', modifiedMs: 30, atMs: 1 });
  const a3 = e(3, { name: 'A.jpg', modifiedMs: 30, atMs: 2 });
  const a4 = e(4, { name: 'A.jpg', modifiedMs: 30, atMs: 2 });
  const other = e(5, { name: 'A.jpg', folder: 'Pictures/' });
  const same = e(6, { name: 'B.jpg' });
  const { entries } = mergeSegments([seg(1, [a1, a2, a3]), seg(2, [a4, other, same])]);
  assert.equal(entries.length, 3);
  const [shown, twin] = [a3.id, a4.id].sort();
  const row = entries.find((r) => r.id === shown);
  assert.deepEqual(row.older.map((o) => o.id), [twin, a2.id, a1.id]);
  assert.deepEqual(entries.filter((r) => r !== row).map((r) => r.older.length), [0, 0]);
  assert.equal(entries.find((r) => r.id === a1.id), undefined, 'an older copy is no row');
});

test('a segment another one replaces is not read, its lines are not counted, and it leaves no gap', () => {
  const merged = e(3, { name: 'NEW.jpg' });
  const all = [seg(1, [e(1, { name: 'OLD1.jpg' })], [], 1), seg(2, [e(2, { name: 'OLD2.jpg' })]), seg(3, [merged], [1, 2, 3, 40])];
  const { entries, stats } = mergeSegments(all);
  assert.deepEqual(ids(entries), [merged.id]);
  assert.deepEqual([stats.gaps, stats.badLines, stats.maxSeq, stats.unreadable], [0, 0, 3, 0]);
  assert.equal(mergeSegments(all.slice(0, 2)).entries.length, 2);
  assert.equal(mergeSegments([all[1]]).stats.gaps, 1);
  // The numbers a compacted segment stands in for are no gaps even when those segments are gone from the bucket.
  assert.deepEqual(mergeSegments([seg(3, [merged], [1, 2])]).stats.gaps, 0);
});

test('a segment that replaces only itself is still read', () => {
  const { entries, stats } = mergeSegments([seg(1, [e(1)], [1])]);
  assert.deepEqual([entries.length, stats.gaps], [1, 0]);
});

test('a number far beyond the others is a gap count, not a list of billions', () => {
  const { stats } = mergeSegments([seg(1, [e(1)]), seg(2147483647, [e(2)])]);
  assert.deepEqual([stats.gaps, stats.maxSeq], [2147483647 - 2, 2147483647]);
});

test('the first listed of equal writes stays, and a full entry always beats a rebuilt one', () => {
  const first = e(1, { name: 'FIRST.jpg', atMs: 5 });
  const second = e(1, { name: 'SECOND.jpg', atMs: 5 });
  assert.equal(mergeSegments([seg(1, [first]), seg(2, [second])]).entries[0].name, 'FIRST.jpg');
  assert.equal(mergeSegments([seg(2, [second]), seg(1, [first])]).entries[0].name, 'SECOND.jpg');
  const later = e(2, { name: 'LATER.jpg', atMs: 9 });
  const rebuilt = e(2, { name: 'REBUILT.jpg', atMs: 99, rebuilt: true, sha256: null });
  assert.equal(mergeSegments([seg(1, [later]), seg(2, [rebuilt])]).entries[0].name, 'LATER.jpg');
  assert.equal(mergeSegments([seg(1, [rebuilt]), seg(2, [later])]).entries[0].name, 'LATER.jpg');
  const r1 = e(3, { atMs: 1, rebuilt: true, sha256: null, name: 'R1.jpg' });
  const r2 = e(3, { atMs: 2, rebuilt: true, sha256: null, name: 'R2.jpg' });
  assert.equal(mergeSegments([seg(1, [r1]), seg(2, [r2])]).entries[0].name, 'R2.jpg');
});

test('the hash comes from the latest write that has one', () => {
  const withHash = e(1, { atMs: 3, sha256: 'old' });
  const latest = e(1, { atMs: 8, sha256: null, name: 'LATEST.jpg' });
  const newerHash = e(1, { atMs: 5, sha256: 'newer' });
  const [row] = mergeSegments([seg(1, [withHash]), seg(2, [latest]), seg(3, [newerHash])]).entries;
  assert.deepEqual([row.name, row.sha256], ['LATEST.jpg', 'newer']);
  assert.equal(mergeSegments([seg(1, [e(2, { sha256: null })])]).entries[0].sha256, null);
  // Equal times: the first listed hash.
  assert.equal(mergeSegments([seg(1, [e(4, { atMs: 1, sha256: 'a' })]), seg(2, [e(4, { atMs: 1, sha256: 'b' })]), seg(3, [e(4, { atMs: 2, sha256: null })])]).entries[0].sha256, 'a');
});

test('unreadable segments, duplicate numbers, strays and bad lines are counted, never skipped silently', () => {
  const { stats } = mergeSegments([seg(1, [e(1)], [], 2), null, seg(1, [e(2)]), null, seg(4, [e(3)], [], 1)], 3);
  assert.deepEqual(stats, { segments: 8, unreadable: 2, gaps: 2, maxSeq: 4, duplicateSeqs: 1, strays: 3, badLines: 3, damagedTombstones: 0, newer: 0 });
  assert.deepEqual(mergeSegments([]).stats, { segments: 0, unreadable: 0, gaps: 0, maxSeq: 0, duplicateSeqs: 0, strays: 0, badLines: 0, damagedTombstones: 0, newer: 0 });
});
