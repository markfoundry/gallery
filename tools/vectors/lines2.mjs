// A reference of the format 2 line and view rules (docs/CLOUD_DELETE.md sections 3.2 to 3.5) that checks every case of
// vectors/lines2/lines.json and merge.json. Node only, no packages; strict JSON and line splitting come from the viewer's
// version 1 readers (web/viewer/lib/json.js, text.js), which these rules build on. Exits 1 when any case fails.
//
//   node tools/vectors/lines2.mjs

import { readFileSync } from 'node:fs';
import { isDeepStrictEqual } from 'node:util';
import { parseStrict } from '../../web/viewer/lib/json.js';
import { contentLines } from '../../web/viewer/lib/text.js';

const LONG_MIN = -(2n ** 63n);
const LONG_MAX = 2n ** 63n - 1n;
const INT_MIN = -(2n ** 31n);
const INT_MAX = 2n ** 31n - 1n;
const DAMAGE = { verdict: 'damage' };
const NEWER = { verdict: 'newer' };

const isLong = (x) => typeof x === 'bigint' && x >= LONG_MIN && x <= LONG_MAX;
const isInt = (x) => typeof x === 'bigint' && x >= INT_MIN && x <= INT_MAX;
const isText = (x) => typeof x === 'string';
const isFlag = (x) => typeof x === 'boolean';
const isId = (x) => isText(x) && /^[0-9a-f]{64}$/.test(x);

/** Section 3.2: what one content line is, the first rule that fits deciding. */
export function classify(line) {
  const parsed = parseStrict(line);
  if (!parsed || !(parsed.value instanceof Map)) return DAMAGE;
  const o = parsed.value;
  const v = o.has('v') ? o.get('v') : 1n;
  if (!isLong(v)) return DAMAGE;
  if (v > 2n) return NEWER;
  if (v <= 1n) return entryOf(o);
  const k = o.get('k');
  if (!isText(k)) return DAMAGE;
  if (k !== 'del') return NEWER;
  const [id, at, pa] = ['id', 'at', 'pa'].map((f) => o.get(f));
  if (!isId(id) || !isLong(at) || at < 0n || !isLong(pa) || pa < at) return DAMAGE;
  return { verdict: 'tombstone', id, at, pa };
}

/** A version 1 entry (CLOUD_BACKUP.md section 5): types checked, never coerced; `id`, `n` and `s` required; a JSON null is no hash, an empty hash is damage. */
function entryOf(o) {
  const optional = (keys, ok) => keys.every((key) => !o.has(key) || ok(o.get(key)));
  const id = o.get('id');
  const s = o.get('s');
  const h = o.get('h256');
  const fine =
    isId(id) &&
    isText(o.get('n')) &&
    isLong(s) &&
    s >= 0n &&
    optional(['d', 'm'], isText) &&
    optional(['mod', 't', 'at'], isLong) &&
    optional(['w', 'h'], isInt) &&
    optional(['p', 'th', 'rb'], isFlag) &&
    (h === null || optional(['h256'], (x) => isText(x) && x !== ''));
  if (!fine) return DAMAGE;
  return { verdict: 'entry', id, n: o.get('n'), at: o.get('at') ?? 0n, h256: h ?? null, rb: o.get('rb') === true };
}

/** A segment's number and the numbers it replaces from its first line, or null when that line is no segment header. */
function header(o) {
  const inRange = (n) => typeof n === 'bigint' && n >= 1n && n <= INT_MAX;
  const replaces = o.has('replaces') ? o.get('replaces') : [];
  if (o.get('seg') !== 1n || !inRange(o.get('seq')) || !Array.isArray(replaces) || !replaces.every(inRange)) return null;
  return { seq: Number(o.get('seq')), replaces: replaces.map(Number) };
}

/** One segment's plaintext lines as read, or null when it is unreadable (it did not open, or its first content line is no header). */
function segmentOf(lines) {
  if (lines === null) return null;
  const [first, ...rest] = contentLines(lines.join('\n'));
  const head = first === undefined ? null : parseStrict(first);
  const h = head && head.value instanceof Map ? header(head.value) : null;
  return h && { ...h, lines: rest.map(classify) };
}

/** Section 3.3 step 2: the greatest `at`, then the larger `pa`. */
const winningTombstone = (ts) => ts.reduce((w, t) => (!w || t.at > w.at || (t.at === w.at && t.pa > w.pa) ? t : w), null);

/** Section 3.3 step 1, the version 1 merge among entries: a full entry beats a rebuilt one, then the later `at`, a tie keeping the first listed. */
function shownEntry(entries) {
  const best = entries.reduce((b, e) => (!b || (b.rb !== e.rb ? b.rb : e.at > b.at) ? e : b), null);
  const hashed = entries.filter((e) => e.h256 !== null).reduce((b, e) => (!b || e.at > b.at ? e : b), null);
  return { ...best, h256: best.h256 ?? hashed?.h256 ?? null };
}

const byId = (a, b) => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0);

/** Sections 3.3 to 3.5: the view of `segments` (listing order; null for one that did not open) at the clock `now`. */
export function view(segments, now) {
  const read = segments.map(segmentOf);
  const opened = read.filter(Boolean);
  const replaced = new Set(opened.flatMap((s) => s.replaces.filter((n) => n !== s.seq)));
  const max = Math.max(0, ...opened.map((s) => s.seq));
  const numbers = new Set([...opened.map((s) => s.seq), ...replaced].filter((n) => n <= max));
  const damage = { unreadable: read.length - opened.length, gaps: max - numbers.size, badLines: 0 };
  const ids = new Map();
  for (const s of opened.filter((x) => !replaced.has(x.seq))) {
    for (const l of s.lines) {
      if (l.verdict === 'damage') damage.badLines++;
      if (l.verdict !== 'entry' && l.verdict !== 'tombstone') continue;
      if (!ids.has(l.id)) ids.set(l.id, { entries: [], tombstones: [] });
      ids.get(l.id)[l.verdict === 'entry' ? 'entries' : 'tombstones'].push(l);
    }
  }
  const live = [];
  const held = [];
  const due = [];
  for (const [id, { entries, tombstones }] of ids) {
    const t = winningTombstone(tombstones);
    const latest = entries.reduce((m, e) => (m === null || e.at > m ? e.at : m), null);
    if (t && (latest === null || t.at > latest)) {
      (t.pa > now ? held : due).push({ id, at: String(t.at), pa: String(t.pa) });
    } else {
      const e = shownEntry(entries);
      live.push({ id, at: String(e.at), n: e.n, h256: e.h256 });
    }
  }
  [live, held, due].forEach((xs) => xs.sort(byId));
  const clean = damage.unreadable === 0 && damage.gaps === 0 && damage.badLines === 0;
  return { live, held, due, damage, purgeable: clean ? due.map((d) => d.id) : [] };
}

/** The live ids whose merged hash is `h256`, smallest first (ContentIds): a held or due id is never a holder. */
const holdersOf = (v, h256) => v.live.filter((e) => e.h256 === h256).map((e) => e.id);

// The checks.

const WHOLE = /^(0|-?[1-9][0-9]*)$/;
const load = (name) => JSON.parse(readFileSync(new URL(`../../vectors/lines2/${name}`, import.meta.url), 'utf8')).cases;
const failures = [];
const fail = (file, c, why, expected, got) => failures.push({ file, name: c?.name, why, expected, got });

function shapeOf(file, c, allowed, required) {
  const unknown = Object.keys(c).filter((k) => !allowed.includes(k));
  const missing = required.filter((k) => !(k in c));
  if (unknown.length || missing.length) fail(file, c, `unknown keys ${unknown} / missing keys ${missing}`);
  return !unknown.length && !missing.length;
}

function checkLines(cases) {
  const fields = { tombstone: ['id', 'at', 'pa'], entry: ['id'], newer: [], damage: [] };
  for (const c of cases) {
    const want = fields[c.verdict];
    if (!want) {
      fail('lines.json', c, `unknown verdict ${c.verdict}`);
      continue;
    }
    if (!shapeOf('lines.json', c, ['name', 'line', 'verdict', ...want], ['name', 'line', 'verdict', ...want])) continue;
    if (['at', 'pa'].some((k) => k in c && !WHOLE.test(c[k]))) fail('lines.json', c, 'at and pa must be decimal strings');
    const got = classify(c.line);
    const shown = { verdict: got.verdict };
    for (const k of fields[got.verdict]) shown[k] = typeof got[k] === 'bigint' ? String(got[k]) : got[k];
    const expected = Object.fromEntries(['verdict', ...want].map((k) => [k, c[k]]));
    if (!isDeepStrictEqual(shown, expected)) fail('lines.json', c, 'verdict differs', expected, shown);
  }
}

function checkMerge(cases) {
  const required = ['name', 'now', 'segments', 'live', 'held', 'due', 'damage', 'purgeable'];
  for (const c of cases) {
    if (!shapeOf('merge.json', c, [...required, 'holders'], required)) continue;
    if (!WHOLE.test(c.now)) {
      fail('merge.json', c, 'now must be a decimal string');
      continue;
    }
    const v = view(c.segments, BigInt(c.now));
    const got = { ...v, ...(c.holders ? { holders: Object.fromEntries(Object.keys(c.holders).map((h) => [h, holdersOf(v, h)])) } : {}) };
    const expected = Object.fromEntries(Object.keys(got).map((k) => [k, c[k]]));
    if (!isDeepStrictEqual(got, expected)) fail('merge.json', c, 'view differs', expected, got);
  }
}

const files = [
  ['lines.json', checkLines],
  ['merge.json', checkMerge],
];
for (const [name, check] of files) {
  const cases = load(name);
  if (!Array.isArray(cases) || cases.length === 0) {
    fail(name, null, 'no cases');
    continue;
  }
  const names = cases.map((c) => c.name);
  if (new Set(names).size !== names.length) fail(name, null, 'two cases share a name');
  const before = failures.length;
  check(cases);
  console.log(`${name}: ${cases.length} cases, ${failures.length - before} failed`);
}
for (const f of failures) {
  console.log(`FAIL ${f.file}: ${f.name ?? '(file)'}: ${f.why}`);
  if (f.expected !== undefined) console.log(`  expected ${JSON.stringify(f.expected)}\n  got      ${JSON.stringify(f.got)}`);
}
process.exit(failures.length ? 1 : 0);
