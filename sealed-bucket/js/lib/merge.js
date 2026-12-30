// The merge of the index by the rules of version 1 (docs/CLOUD_BACKUP.md section 5; the app's IndexMerge and CloudEntry.merge) and the
// view of format 2 (spec/CLOUD_DELETE.md sections 3.3 to 3.5: live, held and due ids at a clock), then the rows a library shows: one per
// live file (folder and name), its older copies under it, newest first. Times are Numbers or BigInts, so they are only ever compared.

/** Whether `e` replaces `best` of the same id: a full entry beats a rebuilt one whatever the times, else the later `at` (a tie keeps the first listed). */
const beats = (e, best) => (best.rebuilt !== e.rebuilt ? best.rebuilt : e.atMs > best.atMs);

/** Whether tombstone `t` wins over `w` of the same id: the greater `at`, then the larger `pa` (two equal in both are the same). */
const laterTombstone = (t, w) => t.atMs > w.atMs || (!(t.atMs < w.atMs) && t.purgeAfterMs > w.purgeAfterMs);

const byId = (a, b) => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0);
const desc = (x, y) => (x > y ? -1 : x < y ? 1 : 0);

/** The copy of a file to show first: the newest `mod`, then the later `at`, then the smaller id (no order of reading decides it). */
const newerCopy = (a, b) => desc(a.modifiedMs, b.modifiedMs) || desc(a.atMs, b.atMs) || byId(a, b);

/** Rows: newest date taken first, no date (0) last, the smaller id first inside a date. */
const rowOrder = (a, b) => (a.takenMs == 0) - (b.takenMs == 0) || desc(a.takenMs, b.takenMs) || byId(a, b);

/**
 * `segments` in the order the bucket lists them, each a parsed segment or null (unreadable), and the clock `now` (ms). The lines of a
 * segment whose number another segment replaces are not read, even when that segment is replaced too. Gives `{ entries, held, due,
 * stats, raisesMarker }`: the rows of the live ids (each with `older`, its older copies); the winning tombstones of the ids deleted from
 * the backup, `{ id, atMs, purgeAfterMs, entry }` with the entry shown (merged hash) or null when no entry names the id, held while `pa` >
 * `now`, due once `pa` <= `now`, sorted by id; what was wrong, counted as the app counts it, with the damaged tombstones among the bad
 * lines and the newer lines; and whether a line read has a `v` of 2 or more.
 */
export function mergeSegments(segments, strays = 0, now = Date.now()) {
  const read = segments.filter(Boolean);
  const replaced = new Set();
  for (const s of read) for (const n of s.replaces) if (n !== s.seq) replaced.add(n);
  const kept = read.filter((s) => !replaced.has(s.seq));
  const best = new Map();
  const hash = new Map();
  const latest = new Map();
  const tombs = new Map();
  for (const s of kept) {
    for (const e of s.entries) {
      const b = best.get(e.id);
      if (!b || beats(e, b)) best.set(e.id, e);
      const h = hash.get(e.id);
      if (e.sha256 !== null && (!h || e.atMs > h.atMs)) hash.set(e.id, e);
      if (!latest.has(e.id) || e.atMs > latest.get(e.id)) latest.set(e.id, e.atMs);
    }
    for (const t of s.tombstones) {
      const w = tombs.get(t.id);
      if (!w || laterTombstone(t, w)) tombs.set(t.id, t);
    }
  }
  // A tombstone decides its id only when it is later than every entry of the id, rebuilt ones included: a tie goes to the entry.
  const decided = [...tombs.values()].filter((t) => !latest.has(t.id) || t.atMs > latest.get(t.id)).sort(byId);
  const gone = new Set(decided.map((t) => t.id));
  // The winner keeps its own hash; one without takes the hash of the latest write that has one (a file found again must not erase it).
  const shown = new Map([...best.values()].map((e) => [e.id, { ...e, sha256: e.sha256 ?? hash.get(e.id)?.sha256 ?? null }]));
  const deleted = decided.map((t) => ({ ...t, entry: shown.get(t.id) ?? null }));
  const seqs = read.map((s) => s.seq);
  const max = Math.max(0, ...seqs);
  const numbers = new Set([...seqs, ...replaced].filter((n) => n <= max));
  const count = (key) => kept.reduce((n, s) => n + s[key], 0);
  const stats = {
    segments: segments.length + strays,
    unreadable: segments.length - read.length,
    gaps: max - numbers.size,
    maxSeq: max,
    duplicateSeqs: seqs.length - new Set(seqs).size,
    strays,
    badLines: count('malformed'),
    damagedTombstones: count('damagedTombstones'),
    newer: count('newer'),
  };
  return {
    entries: rows([...shown.values()].filter((e) => !gone.has(e.id))),
    held: deleted.filter((t) => t.purgeAfterMs > now),
    due: deleted.filter((t) => t.purgeAfterMs <= now),
    stats,
    raisesMarker: kept.some((s) => s.raises),
  };
}

/** One row per folder and name: the copy to show first, with the others as `older` in the same order. */
function rows(entries) {
  const groups = new Map();
  for (const e of entries) {
    const key = JSON.stringify([e.folder, e.name]);
    if (!groups.has(key)) groups.set(key, []);
    groups.get(key).push(e);
  }
  return [...groups.values()]
    .map((copies) => {
      const [first, ...older] = copies.sort(newerCopy);
      return { ...first, older };
    })
    .sort(rowOrder);
}
