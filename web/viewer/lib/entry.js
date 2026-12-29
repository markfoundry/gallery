// One file's metadata, as a segment line or an original's block holds it (docs/CLOUD_BACKUP.md section 5; the app's CloudEntry).
// Types are checked and never coerced: a field of the wrong type is damage, optional or not.

import { parseStrict } from './json.js';
import { contentLines, strictUtf8 } from './text.js';

const LONG_MIN = -(2n ** 63n);
const LONG_MAX = 2n ** 63n - 1n;
const INT_MIN = -(2n ** 31n);
const INT_MAX = 2n ** 31n - 1n;
const SAFE = BigInt(Number.MAX_SAFE_INTEGER);
const DAMAGED = Symbol('damaged');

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
 * What one line is: `{ kind: 'entry', entry }`, `{ kind: 'newer' }` (a `v` above 1: skipped, never guessed at, not damage) or
 * `{ kind: 'malformed' }` (not strict JSON, not an object, a field of the wrong type, or no `id`, `n` or `s`: damage).
 */
export function parseLine(line) {
  const parsed = parseStrict(line);
  if (!parsed || !(parsed.value instanceof Map)) return { kind: 'malformed' };
  try {
    return entryOf(parsed.value);
  } catch (e) {
    if (e === DAMAGED) return { kind: 'malformed' };
    throw e;
  }
}

function entryOf(o) {
  const v = whole(o, 'v') ?? 1n;
  if (v > 1n) return { kind: 'newer' };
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
 * A segment's plaintext as `{ seq, replaces, entries, malformed }`, or null when it is unreadable: not UTF-8, or a first non-blank
 * line that is not `{"seg":1,"seq":N,...}`. Its damaged lines are counted in `malformed` and its good lines kept.
 */
export function parseSegment(bytes) {
  const text = strictUtf8(bytes);
  if (text === null) return null;
  const [first, ...rest] = contentLines(text);
  const head = first === undefined ? null : parseStrict(first);
  const h = head && head.value instanceof Map ? header(head.value) : null;
  if (!h) return null;
  const lines = rest.map(parseLine);
  return { ...h, entries: lines.filter((l) => l.kind === 'entry').map((l) => l.entry), malformed: lines.filter((l) => l.kind === 'malformed').length };
}
