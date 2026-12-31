// A reference of the format 2 rules (spec/CLOUD_DELETE.md sections 3.2 to 3.7, 4 and 6.1) that checks every case of
// vectors/lines2: lines.json, merge.json, writes.json, markers.json, purge.json, putback.json, and repo-format2.json against vectors/repo. Node only, no
// packages. The strict JSON, UTF-8, line splitting and the sealed objects come from the viewer's version 1 readers
// (js/lib), which these rules build on; this file checks the format 2 rules, not that layer. Exits 1 when any case fails.
//
//   node tools/vectors/lines2.mjs

import { readFileSync } from 'node:fs';
import { isDeepStrictEqual } from 'node:util';
import { pathToFileURL } from 'node:url';
import { parseStrict } from '../../js/lib/json.js';
import { contentLines, strictUtf8 } from '../../js/lib/text.js';

const LONG_MIN = -(2n ** 63n);
const LONG_MAX = 2n ** 63n - 1n;
const INT_MIN = -(2n ** 31n);
const INT_MAX = 2n ** 31n - 1n;
const DAY = 86400000n;
const NEWER = { verdict: 'newer' };
const DAMAGE = { verdict: 'damage' };
const DAMAGED_TOMBSTONE = { verdict: 'damage', tombstone: true };

const isLong = (x) => typeof x === 'bigint' && x >= LONG_MIN && x <= LONG_MAX;
const isInt = (x) => typeof x === 'bigint' && x >= INT_MIN && x <= INT_MAX;
const isText = (x) => typeof x === 'string';
const isFlag = (x) => typeof x === 'boolean';
const isId = (x) => isText(x) && /^[0-9a-f]{64}$/.test(x);
const max = (...xs) => xs.reduce((m, x) => (x > m ? x : m));
const min = (...xs) => xs.reduce((m, x) => (x < m ? x : m));

/** Section 3.2: what one content line is, the first rule that fits deciding. `v2` says the line's `v` is an integer of 2 or more (section 4). */
export function classify(line) {
  const parsed = parseStrict(line);
  if (!parsed || !(parsed.value instanceof Map)) return DAMAGE;
  const o = parsed.value;
  const v = o.has('v') ? o.get('v') : 1n;
  if (!isLong(v)) return DAMAGE;
  const mark = (x) => ({ ...x, v2: v >= 2n });
  if (v > 2n) return mark(NEWER);
  if (v <= 1n) return entryOf(o);
  const k = o.get('k');
  if (!isText(k)) return mark(DAMAGE);
  if (k !== 'del') return mark(NEWER);
  const [id, at, pa] = ['id', 'at', 'pa'].map((f) => o.get(f));
  if (!isId(id) || !isLong(at) || at < 0n || !isLong(pa) || pa < at) return mark(DAMAGED_TOMBSTONE);
  return mark({ verdict: 'tombstone', id, at, pa });
}

/** A version 1 entry (spec/FORMAT.md section 5): types checked, never coerced; `id`, `n` and `s` required; a JSON null is no hash, an empty hash is damage. */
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

/** One segment's plaintext, or null when it is unreadable (it did not open, or its first content line is no header). */
function segmentOf(text) {
  if (text === null) return null;
  const [first, ...rest] = contentLines(text);
  const head = first === undefined ? null : parseStrict(first);
  const h = head && head.value instanceof Map ? header(head.value) : null;
  return h && { ...h, lines: rest.map(classify) };
}

/** Section 3.3 step 2: the greatest `at`, then the larger `pa`. */
const winningTombstone = (ts) => ts.reduce((w, t) => (!w || t.at > w.at || (t.at === w.at && t.pa > w.pa) ? t : w), null);

/** Section 3.3 step 1, the version 1 merge among entries: a full entry beats a rebuilt one, then the later `at`, a tie keeping the first listed; the merged hash. */
function shownEntry(entries) {
  const best = entries.reduce((b, e) => (!b || (b.rb !== e.rb ? b.rb : e.at > b.at) ? e : b), null);
  if (!best) return null;
  const hashed = entries.filter((e) => e.h256 !== null).reduce((b, e) => (!b || e.at > b.at ? e : b), null);
  return { ...best, h256: best.h256 ?? hashed?.h256 ?? null };
}

const byId = (a, b) => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0);
const shown = (e) => e && { at: String(e.at), n: e.n, h256: e.h256 };

/** Sections 3.3 to 3.5: each id's lines, the view at `now`, the counts, and the index conditions of a purge (section 6.1). */
export function view(segments, now) {
  const read = segments.map((s) => segmentOf(s === null ? null : s.join('\n')));
  const opened = read.filter(Boolean);
  const replaced = new Set(opened.flatMap((s) => s.replaces.filter((n) => n !== s.seq)));
  const top = Math.max(0, ...opened.map((s) => s.seq));
  const numbers = new Set([...opened.map((s) => s.seq), ...replaced].filter((n) => n <= top));
  const damage = { unreadable: read.length - opened.length, gaps: top - numbers.size, badLines: 0, damagedTombstones: 0, newer: 0 };
  const ids = new Map();
  let raisesMarker = false;
  for (const s of opened.filter((x) => !replaced.has(x.seq))) {
    for (const l of s.lines) {
      if (l.v2) raisesMarker = true;
      if (l.verdict === 'damage') damage.badLines++;
      if (l.tombstone) damage.damagedTombstones++;
      if (l.verdict === 'newer') damage.newer++;
      if (l.verdict !== 'entry' && l.verdict !== 'tombstone') continue;
      if (!ids.has(l.id)) ids.set(l.id, { entries: [], tombstones: [] });
      ids.get(l.id)[l.verdict === 'entry' ? 'entries' : 'tombstones'].push(l);
    }
  }
  const live = [];
  const held = [];
  const due = [];
  const of = new Map();
  for (const [id, { entries, tombstones }] of ids) {
    const t = winningTombstone(tombstones);
    const latest = entries.length ? max(...entries.map((e) => e.at)) : null;
    const e = shownEntry(entries);
    const state = t && (latest === null || t.at > latest) ? (t.pa > now ? 'held' : 'due') : 'live';
    of.set(id, { state, entry: e, tombstone: t, latest, tombstones });
    if (state === 'live') live.push({ id, at: String(e.at), n: e.n, h256: e.h256 });
    else (state === 'held' ? held : due).push({ id, at: String(t.at), pa: String(t.pa), entry: shown(e) });
  }
  [live, held, due].forEach((xs) => xs.sort(byId));
  // Section 6.1: no damage and no newer line, and due for a whole day (now - pa, never pa + a day, which can pass the largest Long).
  const paused = Object.values(damage).some((n) => n > 0);
  const purgeable = paused ? [] : due.filter((d) => now - BigInt(d.pa) >= DAY).map((d) => d.id);
  return { live, held, due, damage, purgeable, raisesMarker, of };
}

/** The live ids whose merged hash is `h256`, smallest first (ContentIds): a held or due id is never a holder. */
const holdersOf = (v, h256) => v.live.filter((e) => e.h256 === h256).map((e) => e.id);

/** Section 3.7: what a writer writes for `c.id` over the view of `c.segments` by the writer clock, the bucket's (section 2.1). */
export function writeOf(c) {
  const phone = BigInt(c.phone);
  const clock = BigInt(c.bucket);
  const x = view(c.segments, clock).of.get(c.id) ?? { state: 'live', entry: null, tombstone: null, latest: null, tombstones: [] };
  // A tombstone stops two below the largest Long, so that a put back after it still fits; an entry stops one below it.
  const tombstoneAt = (at) => (at >= LONG_MAX - 1n ? null : at);
  const entryAt = (at) => (at >= LONG_MAX ? null : at);
  const tombstone = (at, pa) => ({ write: { kind: 'tombstone', at: String(at), pa: String(pa) } });
  const same = (t, w) => Boolean(t && w) && t.at === BigInt(w.at) && t.pa === BigInt(w.pa);
  if (c.action === 'delete') {
    if (c.wrote && x.tombstones.some((t) => same(t, c.wrote))) return { skip: x.state === 'live' ? 'putBackElsewhere' : 'written' };
    if (x.state !== 'live') return { skip: 'alreadyDeleted' };
    const at = tombstoneAt(x.latest === null ? clock : max(clock, x.latest + 1n));
    return at === null ? { skip: 'atMax' } : tombstone(at, min(at + BigInt(c.hold) * DAY, LONG_MAX));
  }
  if (c.action === 'eraseNow') {
    if (x.state === 'live') return { skip: 'putBackElsewhere' };
    if (!same(x.tombstone, c.seen)) return { skip: 'changed' };
    if (x.state === 'due' && c.kept !== true) return { skip: 'alreadyDue' };
    const at = tombstoneAt(max(clock, x.tombstone.at + 1n));
    return at === null ? { skip: 'atMax' } : tombstone(at, at);
  }
  if (c.action === 'putBack') {
    if (x.state === 'live') return { skip: 'alreadyLive' };
    if (!same(x.tombstone, c.seen)) return { skip: 'changed' };
    // A due id is put back during the day the purge waits (no purge can have started on it), and after that only when this phone's purge kept it.
    if (x.state === 'due' && clock - x.tombstone.pa >= DAY && c.kept !== true) return { skip: 'notHeld' };
    if (!x.entry) return { skip: 'noEntry' };
    const at = entryAt(max(clock, x.tombstone.at + 1n));
    if (at === null) return { skip: 'atMax' };
    return { write: { kind: 'entry', at: String(at), n: x.entry.n, h256: x.entry.h256, rb: x.entry.rb } };
  }
  if (c.action === 'upload') {
    const last = x.tombstones.length ? max(...x.tombstones.map((t) => t.at)) : null;
    const at = last === null ? phone : entryAt(max(clock, last + 1n));
    return at === null ? { skip: 'atMax' } : { write: { kind: 'entry', at: String(at) } };
  }
  return { skip: `unknown action ${c.action}` };
}

/**
 * Section 6.1: what a purge erases, by the purge clock (the earlier of the phone's and the bucket's). Per id: condition 4 over the data versions
 * (a delete marker is no write of the object), then every listed `t/` version, then `t/<id>` listed again, then every listed `o/` version.
 * `refuses` (section 6.2): the key may not erase a version, `known` before this purge or `found` in it; an erase is then one hide of the name.
 */
export function purgeOf(c) {
  const none = { erase: [], kept: [], gone: [] };
  const clock = min(BigInt(c.phone), BigInt(c.bucket));
  const m = markerOf(c.marker);
  if (m.verdict !== 'accepted' || m.version !== 2 || m.r === null || clock < BigInt(m.r) || clock - BigInt(m.r) < DAY) return { ...none, paused: 'marker' };
  const v = view(c.segments.map((x) => x && x.lines), clock);
  if (Object.values(v.damage).some((n) => n > 0)) return { ...none, paused: 'index' };
  const read = c.segments.map((x) => x && { ...segmentOf(x.lines.join('\n')), modified: BigInt(x.modified) }).filter((x) => x && x.lines);
  const replaced = new Set(read.flatMap((x) => x.replaces.filter((n) => n !== x.seq)));
  const out = { erase: [], kept: [], gone: [], paused: null, hidden: 0 };
  let refused = c.refuses === 'known';
  // A version with an id is hidden by its name when the key may not erase it; what has no id of its own is erased by name as ever.
  const eraseOne = (name, x) => {
    if (c.refuses !== undefined && x.id !== null) {
      out.erase.push({ name, hide: true });
      refused = true;
      return 'hidden';
    }
    out.erase.push({ name, version: x.id });
    return 'gone';
  };
  const hiddenAlready = (xs) => xs.length > 0 && xs.reduce((a, b) => (BigInt(b.modified) > BigInt(a.modified) ? b : a)).marker;
  for (const id of [...v.purgeable].sort()) {
    const t = v.of.get(id).tombstone;
    const holds = (l) => l.verdict === 'tombstone' && l.id === id && l.at === t.at && l.pa === t.pa;
    const since = min(...read.filter((x) => !replaced.has(x.seq) && x.lines.some(holds)).map((x) => x.modified));
    // A version id "null" (S3 or MinIO, for what was written while no versions were kept) is an id like any other for the erase; listed again
    // it is the same text, so it cannot say "this is the version that was there before".
    const unversioned = (x) => x.id === null || x.id === 'null';
    const listed = (name) => c.versions[name] ?? [];
    // Times in whole seconds (a HEAD's Last-Modified has no milliseconds); equal is kept.
    const late = (x) => !x.marker && BigInt(x.modified) / 1000n >= since / 1000n;
    const o = listed(`o/${id}`);
    const first = listed(`t/${id}`);
    const th = c.recheck?.[`t/${id}`] ?? first;
    if ([...o, ...first].some(late)) {
      out.kept.push(id);
      continue;
    }
    // A key known to be unable to erase: a name hidden already is left alone.
    if (refused && hiddenAlready(o) && (first.length === 0 || hiddenAlready(first))) {
      out.hidden += 1;
      continue;
    }
    if (th.some(late)) {
      out.kept.push(id);
      continue;
    }
    let hid = false;
    for (const x of th) {
      if (hid) break;
      hid = eraseOne(`t/${id}`, x) === 'hidden';
    }
    const again = c.relist?.[`t/${id}`] ?? [];
    if (again.some((x) => !x.marker && (unversioned(x) || !th.some((y) => y.id === x.id)))) {
      out.kept.push(id);
      continue;
    }
    for (const x of o) {
      if (hid && refused && x.marker) continue;
      if (eraseOne(`o/${id}`, x) === 'hidden') {
        hid = true;
        break;
      }
    }
    if (hid) out.hidden += 1;
    else out.gone.push(id);
  }
  if (c.refuses === undefined) delete out.hidden;
  return out;
}

/** Section 5.2, step 4: what a put back does with its HEAD of `o/<id>` and `t/<id>`, before it writes and after its entry is written. */
export function checkOf(c) {
  const known = (status) => status === '200' || status === '404';
  if (!known(c.o)) return 'retry';
  if (c.o === '404') return c.left ? 'copyBack' : c.when === 'before' ? 'erased' : 'hide';
  if (!known(c.t)) return 'retry';
  if (c.t === '404') return 'emptyThumb';
  return c.when === 'before' ? 'go' : 'done';
}

const SAYS = /["']gcb["']\s*[:=]>?\s*["']?\+?(\d{1,64})/;

/** Section 4: what a `repo.json` text is to a format 2 reader. */
export function markerOf(text) {
  const parsed = strictUtf8(new TextEncoder().encode(text)) === null ? null : parseStrict(text);
  const o = parsed && parsed.value instanceof Map ? parsed.value : null;
  const gcb = o?.get('gcb');
  if (typeof gcb === 'bigint') {
    if (gcb > 2n) return { verdict: 'newer' };
    if (gcb >= 1n) {
      const r = o.get('r');
      return { verdict: 'accepted', version: Number(gcb), r: gcb === 2n && isLong(r) && r >= 0n ? String(r) : null };
    }
    return { verdict: 'damaged', says: null };
  }
  const found = SAYS.exec(text);
  const says = found ? BigInt(found[1]) : null;
  if (says !== null && says > 2n) return { verdict: 'newer' };
  return { verdict: 'damaged', says: says === 1n || says === 2n ? Number(says) : null };
}

/** Section 4: the version a repair writes. Never lower than anything this device has seen. */
export const repairOf = (r) => Math.max(1, r.says ?? 1, r.saved ?? 1, r.raises ? 2 : 1);

// The checks.

const WHOLE = /^(0|-?[1-9][0-9]*)$/;
const here = (path) => new URL(`../../${path}`, import.meta.url);
const load = (name) => JSON.parse(readFileSync(here(`vectors/lines2/${name}`), 'utf8'));
const failures = [];
const fail = (file, c, why, expected, got) => failures.push({ file, name: c?.name, why, expected, got });

function keysOk(file, c, allowed, required) {
  const unknown = Object.keys(c).filter((k) => !allowed.includes(k));
  const missing = required.filter((k) => !(k in c));
  if (unknown.length || missing.length) fail(file, c, `unknown keys ${unknown} / missing keys ${missing}`);
  return !unknown.length && !missing.length;
}

function compare(file, c, expected, got) {
  if (!isDeepStrictEqual(got, expected)) fail(file, c, 'differs', expected, got);
}

/** Runs `fn` for each case; a case whose rules throw is a failure of that case, not of the whole run. */
function each(file, cases, fn) {
  for (const c of cases) {
    try {
      fn(c);
    } catch (e) {
      fail(file, c, `threw: ${e.message}`);
    }
  }
}

function checkLines(cases) {
  const fields = { tombstone: ['id', 'at', 'pa'], entry: ['id'], newer: [], damage: [] };
  each('lines.json', cases, (c) => {
    const want = fields[c.verdict];
    if (!want) return fail('lines.json', c, `unknown verdict ${c.verdict}`);
    const extra = c.verdict === 'damage' ? ['tombstone'] : [];
    if (!keysOk('lines.json', c, ['name', 'line', 'verdict', ...want, ...extra], ['name', 'line', 'verdict', ...want])) return;
    if (['at', 'pa'].some((k) => k in c && !WHOLE.test(c[k]))) fail('lines.json', c, 'at and pa must be decimal strings');
    if (c.tombstone !== undefined && c.tombstone !== true) fail('lines.json', c, 'tombstone is true or absent');
    const got = classify(c.line);
    const seen = { verdict: got.verdict, ...(got.tombstone ? { tombstone: true } : {}) };
    for (const k of fields[got.verdict]) seen[k] = typeof got[k] === 'bigint' ? String(got[k]) : got[k];
    const expected = { verdict: c.verdict, ...(c.tombstone === true ? { tombstone: true } : {}), ...Object.fromEntries(want.map((k) => [k, c[k]])) };
    compare('lines.json', c, expected, seen);
  });
}

function checkMerge(cases) {
  const required = ['name', 'now', 'segments', 'live', 'held', 'due', 'damage', 'purgeable', 'raisesMarker'];
  each('merge.json', cases, (c) => {
    if (!keysOk('merge.json', c, [...required, 'holders'], required)) return;
    if (!WHOLE.test(c.now)) return fail('merge.json', c, 'now must be a decimal string');
    const { of, ...v } = view(c.segments, BigInt(c.now));
    const got = { ...v, ...(c.holders ? { holders: Object.fromEntries(Object.keys(c.holders).map((h) => [h, holdersOf(v, h)])) } : {}) };
    compare('merge.json', c, Object.fromEntries(Object.keys(got).map((k) => [k, c[k]])), got);
  });
}

function checkWrites(cases) {
  const allowed = ['name', 'action', 'id', 'segments', 'phone', 'bucket', 'hold', 'seen', 'wrote', 'kept', 'expect'];
  each('writes.json', cases, (c) => {
    if (!keysOk('writes.json', c, allowed, ['name', 'action', 'id', 'segments', 'phone', 'bucket', 'expect'])) return;
    if (![c.phone, c.bucket].every((x) => WHOLE.test(x))) fail('writes.json', c, 'phone and bucket must be decimal strings');
    compare('writes.json', c, c.expect, writeOf(c));
  });
}

function checkMarkers(file) {
  const fields = { accepted: ['version', 'r'], newer: [], damaged: ['says'] };
  each('markers.json', file.cases, (c) => {
    const want = fields[c.verdict];
    if (!want) return fail('markers.json', c, `unknown verdict ${c.verdict}`);
    if (!keysOk('markers.json', c, ['name', 'text', 'verdict', ...want], ['name', 'text', 'verdict', ...want])) return;
    const { name, text, ...expected } = c;
    compare('markers.json', c, expected, markerOf(text));
  });
  const keys = ['name', 'says', 'saved', 'raises', 'write'];
  each('markers.json', file.repairs, (r) => keysOk('markers.json', r, keys, keys) && compare('markers.json', r, r.write, repairOf(r)));
  return file.cases.length + file.repairs.length;
}

function checkPurge(cases) {
  const keys = ['name', 'phone', 'bucket', 'marker', 'segments', 'versions', 'recheck', 'relist', 'refuses', 'expect'];
  each('purge.json', cases, (c) => {
    if (!keysOk('purge.json', c, keys, keys.filter((k) => k !== 'recheck' && k !== 'relist' && k !== 'refuses'))) return;
    if (c.refuses !== undefined && !['found', 'known'].includes(c.refuses)) fail('purge.json', c, 'refuses is found or known');
    if (![c.phone, c.bucket].every((x) => WHOLE.test(x))) fail('purge.json', c, 'phone and bucket must be decimal strings');
    compare('purge.json', c, c.expect, purgeOf(c));
  });
}

/** repo-format2.json: opens vectors/repo with its own recovery code and counts the bad lines by the format 2 rules. */
async function checkRepo(file) {
  const { parseCode } = await import('../../js/lib/code.js');
  const { KIND, openSmall } = await import('../../js/lib/container.js');
  const { importIkm } = await import('../../js/lib/hkdf.js');
  const { segmentId } = await import('../../js/lib/segname.js');
  const { openKeyObject } = await import('../../js/lib/repo.js');
  const expected = JSON.parse(readFileSync(here('vectors/repo/expected.json'), 'utf8'));
  const object = (key) => new Uint8Array(readFileSync(here(`vectors/repo/bucket/${key}`)));
  const code = await parseCode(expected.code);
  const ikm = await importIkm(await openKeyObject(await importIkm(code.secret), object('k')));
  const segments = [];
  for (const key of expected.listing.filter((k) => k.startsWith('x/'))) {
    segments.push(strictUtf8(await openSmall(ikm, KIND.INDEX, segmentId(key.slice(2)), object(key))).split('\n'));
  }
  const counted = view(segments, 0n).damage.badLines;
  compare('repo-format2.json', { name: 'stats.badLines' }, file.stats.badLines, counted);
  compare('repo-format2.json', { name: 'one more than version 1' }, expected.stats.badLines + file.why.length, counted);
  for (const w of file.why) compare('repo-format2.json', { name: w.line }, w.format2, classify(w.line).verdict);
  return 1;
}
function checkPutback(cases) {
  const keys = ['name', 'when', 'o', 't', 'left', 'expect'];
  each('putback.json', cases, (c) => {
    if (!keysOk('putback.json', c, keys, keys)) return;
    if (!['before', 'after'].includes(c.when) || typeof c.left !== 'boolean') fail('putback.json', c, 'when is before or after, left a boolean');
    compare('putback.json', c, c.expect, { check: checkOf(c) });
  });
}

async function main() {
  const files = [
    ['lines.json', (f) => (checkLines(f.cases), f.cases.length)],
    ['merge.json', (f) => (checkMerge(f.cases), f.cases.length)],
    ['writes.json', (f) => (checkWrites(f.cases), f.cases.length)],
    ['markers.json', checkMarkers],
    ['purge.json', (f) => (checkPurge(f.cases), f.cases.length)],
    ['putback.json', (f) => (checkPutback(f.cases), f.cases.length)],
    ['repo-format2.json', checkRepo],
  ];
  for (const [name, check] of files) {
    const before = failures.length;
    const f = load(name);
    const names = [...(f.cases ?? []), ...(f.repairs ?? [])].map((c) => c.name);
    if (new Set(names).size !== names.length) fail(name, null, 'two cases share a name');
    let n = 0;
    try {
      n = await check(f);
    } catch (e) {
      fail(name, null, `the check threw: ${e.message}`);
    }
    if (!n) fail(name, null, 'no cases');
    console.log(`${name}: ${n} cases, ${failures.length - before} failed`);
  }
  for (const f of failures) {
    console.log(`FAIL ${f.file}: ${f.name ?? '(file)'}: ${f.why}`);
    if (f.expected !== undefined) console.log(`  expected ${JSON.stringify(f.expected)}\n  got      ${JSON.stringify(f.got)}`);
  }
  process.exit(failures.length ? 1 : 0);
}

if (import.meta.url === pathToFileURL(process.argv[1]).href) await main();
