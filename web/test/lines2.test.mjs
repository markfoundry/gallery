// Format 2 (docs/CLOUD_DELETE.md sections 3.2 to 3.5) case for case from vectors/lines2, written by hand from the spec: every line
// through the viewer's own parseLine, every index through parseSegment and mergeSegments at the case's clock.

import assert from 'node:assert/strict';
import { test } from 'node:test';

import { utf8 } from '../viewer/lib/bytes.js';
import { parseLine, parseSegment } from '../viewer/lib/entry.js';
import { mergeSegments } from '../viewer/lib/merge.js';
import { vector } from './helpers.mjs';

const lines = vector('lines2/lines.json').cases;
const views = vector('lines2/merge.json').cases;
const byId = (a, b) => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0);

/** A line's verdict in the words of lines.json, with the fields its verdict carries (integers as decimal strings). */
function verdictOf(line) {
  const got = parseLine(line);
  if (got.kind === 'entry') return { verdict: 'entry', id: got.entry.id };
  if (got.kind === 'tombstone') {
    const t = got.tombstone;
    return { verdict: 'tombstone', id: t.id, at: String(t.atMs), pa: String(t.purgeAfterMs) };
  }
  return { verdict: got.kind === 'malformed' ? 'damage' : got.kind };
}

/** The view of a case in the words of merge.json. `purgeable` and `holders` are what the spec derives from the view (the viewer purges nothing). */
function viewOf(c) {
  const segments = c.segments.map((s) => (s === null ? null : parseSegment(utf8(s.join('\n')))));
  const { entries, held, due, stats } = mergeSegments(segments, 0, BigInt(c.now));
  const live = entries.flatMap((row) => [row, ...row.older]).sort(byId).map((e) => ({ id: e.id, at: String(e.atMs), n: e.name, h256: e.sha256 }));
  const tombstone = (t) => ({ id: t.id, at: String(t.atMs), pa: String(t.purgeAfterMs) });
  const damage = { unreadable: stats.unreadable, gaps: stats.gaps, badLines: stats.badLines };
  const clean = damage.unreadable === 0 && damage.gaps === 0 && damage.badLines === 0;
  const view = { live, held: held.map(tombstone), due: due.map(tombstone), damage, purgeable: clean ? due.map((t) => t.id) : [] };
  if (c.holders) view.holders = Object.fromEntries(Object.keys(c.holders).map((h) => [h, live.filter((e) => e.h256 === h).map((e) => e.id)]));
  return view;
}

test('lines.json: every line has the verdict the spec gives it', async (t) => {
  assert.ok(lines.length >= 73);
  for (const c of lines) {
    await t.test(c.name, () => {
      const { name, line, ...want } = c;
      assert.deepEqual(verdictOf(line), want);
    });
  }
});

test('merge.json: every index gives the live, held and due ids, the damage and what a purge may name', async (t) => {
  assert.ok(views.length >= 41);
  for (const c of views) {
    await t.test(c.name, () => {
      const { name, now, segments, ...want } = c;
      assert.deepEqual(viewOf(c), want);
    });
  }
});

test('held and due follow the clock given, to the millisecond, and a time past 2^53 is compared exactly', () => {
  const id = 'a'.repeat(64);
  const seg = (...l) => parseSegment(utf8(['{"seg":1,"seq":1}', `{"id":"${id}","n":"a","s":1,"at":100}`, ...l].join('\n')));
  const at = (now, pa) => mergeSegments([seg(`{"v":2,"k":"del","id":"${id}","at":200,"pa":${pa}}`)], 0, now);
  assert.deepEqual([at(4999, 5000).held.length, at(5000, 5000).due.length, at(5000n, 5000).due.length], [1, 1, 1]);
  const big = at(9007199254740993n, '9007199254740993');
  assert.deepEqual([big.due.length, big.due[0].purgeAfterMs], [1, 9007199254740993n]);
  assert.equal(at(9007199254740992n, '9007199254740993').held.length, 1, 'one before a purge time past 2^53 is still held');
  assert.equal(at(Number.MAX_SAFE_INTEGER, '9223372036854775807').held.length, 1);
});
