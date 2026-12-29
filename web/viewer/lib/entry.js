// One file's metadata, as a segment line or an original's block holds it (docs/CLOUD_BACKUP.md section 5; the app's CloudEntry),
// and the tombstone line of format 2 (docs/CLOUD_DELETE.md sections 3.1 and 3.2). Types are checked and never coerced: a field of the
// wrong type is damage, optional or not.

import { parseStrict } from './json.js';
import { contentLines, strictUtf8 } from './text.js';

const LONG_MIN = -(2n ** 63n);
const LONG_MAX = 2n ** 63n - 1n;
const INT_MIN = -(2n ** 31n);
const INT_MAX = 2n ** 31n - 1n;
const SAFE = BigInt(Number.MAX_SAFE_INTEGER);
const DAMAGED = Symbol('damaged');
/** The highest line format this reader knows: a `v` above it is a later format's line. */
const LINE_MAX = 2n;

/** A whole number as a Number when no digit is lost, else as the BigInt itself (a time past 2^53 is still exact). */
const exact = (n) => (n >= -SAFE && n <= SAFE ? Number(n) : n);

function get(o, key, type) {
  if (!o.has(key)) return undefined;
  const v = o.get(key);
  if (typeof v !== type) throw DAMAGED;
  return v;
}

const text = (o, key) => get(o, key, 'string');
const flag = (o, key) => get(o, key, 'boolean');

function whole(o, key, min = LONG_MIN, max = LONG_MAX) {
  const v = get(o, key, 'bigint');
  if (v !== undefined && (v < min || v > max)) throw DAMAGED;
  return v;
}

const isId = (s) => typeof s === 'string' && /^[0-9a-f]{64}$/.test(s);

/**
 * What one line is, by the rules of docs/CLOUD_DELETE.md section 3.2 in their order: `{ kind: 'entry', entry }`, `{ kind: 'tombstone',
 * tombstone }`, `{ kind: 'newer' }` (a `v` above 2, or a `v` 2 kind this reader does not know: skipped, never guessed at, not damage) or
 * `{ kind: 'malformed' }` (damage: not strict JSON, not an object, a `v` that is no whole number, a `v` 2 line with no string `k`, a
 * tombstone or an entry with a field missing or of the wrong type).
 */
export function parseLine(line) {
  const parsed = parseStrict(line);
  if (!parsed || !(parsed.value instanceof Map)) return { kind: 'malformed' };
  try {
    return lineOf(parsed.value);
  } catch (e) {
    if (e === DAMAGED) return { kind: 'malformed' };
    throw e;
  }
}

function lineOf(o) {
  const v = whole(o, 'v') ?? 1n;
  if (v > LINE_MAX) return { kind: 'newer' };
  // A line without `v`, or with `v` 1 or less, is never a tombstone: `k` is one more field version 1 does not know.
  if (v <= 1n) return entryOf(o);
  const k = o.get('k');
  if (typeof k !== 'string') throw DAMAGED;
  return k === 'del' ? tombstoneOf(o) : { kind: 'newer' };
}

/** Section 3.1: `id` 64 lower-case hex, `at` 0 or more, `pa` not below `at`, all required; every other field is ignored, whatever its type. */
function tombstoneOf(o) {
  const id = text(o, 'id');
  const at = whole(o, 'at', 0n);
  const pa = at === undefined ? undefined : whole(o, 'pa', at);
  if (!isId(id) || pa === undefined) throw DAMAGED;
  return { kind: 'tombstone', tombstone: { id, atMs: exact(at), purgeAfterMs: exact(pa) } };
}

function entryOf(o) {
  const id = text(o, 'id');
  const name = text(o, 'n');
  const size = whole(o, 's', 0n);
  if (!isId(id) || name === undefined || size === undefined) throw DAMAGED;
  // A JSON null is "no hash" here and only here; an empty hash is damage.
  const h256 = o.get('h256') === null ? undefined : text(o, 'h256');
  if (h256 === '') throw DAMAGED;
  return {
    kind: 'entry',
    entry: {
      id,
      name,
      folder: text(o, 'd') ?? '',
      mime: text(o, 'm') ?? '',
      size: exact(size),
      modifiedMs: exact(whole(o, 'mod') ?? 0n),
      takenMs: exact(whole(o, 't') ?? 0n),
      width: Number(whole(o, 'w', INT_MIN, INT_MAX) ?? 0n),
      height: Number(whole(o, 'h', INT_MIN, INT_MAX) ?? 0n),
      privateFolder: flag(o, 'p') ?? false,
      sha256: h256 ?? null,
      thumbnail: flag(o, 'th') ?? false,
      atMs: exact(whole(o, 'at') ?? 0n),
      rebuilt: flag(o, 'rb') ?? false,
    },
  };
}

/** A segment's number and the numbers it replaces from its parsed first line, or null when it is not a segment's header. */
function header(o) {
  const inRange = (n) => typeof n === 'bigint' && n >= 1n && n <= INT_MAX;
  const seq = o.get('seq');
  if (o.get('seg') !== 1n || !inRange(seq)) return null;
  const replaces = o.has('replaces') ? o.get('replaces') : [];
  if (!Array.isArray(replaces) || !replaces.every(inRange)) return null;
  return { seq: Number(seq), replaces: replaces.map(Number) };
}

/**
 * A segment's plaintext as `{ seq, replaces, entries, tombstones, malformed }`, or null when it is unreadable: not UTF-8, or a first
 * non-blank line that is not `{"seg":1,"seq":N,...}`. Its damaged lines (a damaged tombstone too) are counted in `malformed` and its
 * good lines kept, in their order.
 */
export function parseSegment(bytes) {
  const text = strictUtf8(bytes);
  if (text === null) return null;
  const [first, ...rest] = contentLines(text);
  const head = first === undefined ? null : parseStrict(first);
  const h = head && head.value instanceof Map ? header(head.value) : null;
  if (!h) return null;
  const lines = rest.map(parseLine);
  const of = (kind) => lines.filter((l) => l.kind === kind);
  return { ...h, entries: of('entry').map((l) => l.entry), tombstones: of('tombstone').map((l) => l.tombstone), malformed: of('malformed').length };
}
