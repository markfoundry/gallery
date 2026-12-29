// The merge of the index by the rules of version 1 (docs/CLOUD_BACKUP.md section 5; the app's IndexMerge and CloudEntry.merge),
// then the rows a library shows: one per file (folder and name), its older copies under it, newest first.

/** Whether `e` replaces `best` of the same id: a full entry beats a rebuilt one whatever the times, else the later `at` (a tie keeps the first listed). */
const beats = (e, best) => (best.rebuilt !== e.rebuilt ? best.rebuilt : e.atMs > best.atMs);

const byId = (a, b) => (a.id < b.id ? -1 : a.id > b.id ? 1 : 0);
const desc = (x, y) => (x > y ? -1 : x < y ? 1 : 0);

/** The copy of a file to show first: the newest `mod`, then the later `at`, then the smaller id (no order of reading decides it). */
const newerCopy = (a, b) => desc(a.modifiedMs, b.modifiedMs) || desc(a.atMs, b.atMs) || byId(a, b);

/** Rows: newest date taken first, no date (0) last, the smaller id first inside a date. */
const rowOrder = (a, b) => (a.takenMs == 0) - (b.takenMs == 0) || desc(a.takenMs, b.takenMs) || byId(a, b);

/**
 * `segments` in the order the bucket lists them, each a parsed segment or null (unreadable). The entries of a segment whose number
 * another segment replaces are not read. Gives `{ entries, stats }`: the rows (each with `older`, its older copies) and what was
 * wrong, counted as the app counts it.
 */
export function mergeSegments(segments, strays = 0) {
  const read = segments.filter(Boolean);
  const replaced = new Set();
  for (const s of read) for (const n of s.replaces) if (n !== s.seq) replaced.add(n);
  const kept = read.filter((s) => !replaced.has(s.seq));
  const best = new Map();
  const hash = new Map();
  for (const s of kept) {
    for (const e of s.entries) {
      const b = best.get(e.id);
      if (!b || beats(e, b)) best.set(e.id, e);
      const h = hash.get(e.id);
      if (e.sha256 !== null && (!h || e.atMs > h.atMs)) hash.set(e.id, e);
    }
  }
  // The winner keeps its own hash; one without takes the hash of the latest write that has one (a file found again must not erase it).
  const merged = [...best.values()].map((e) => ({ ...e, sha256: e.sha256 ?? hash.get(e.id)?.sha256 ?? null }));
  const seqs = read.map((s) => s.seq);
  const max = Math.max(0, ...seqs);
  const numbers = new Set([...seqs, ...replaced].filter((n) => n <= max));
  const stats = {
    segments: segments.length + strays,
    unreadable: segments.length - read.length,
    gaps: max - numbers.size,
    maxSeq: max,
    duplicateSeqs: seqs.length - new Set(seqs).size,
    strays,
    badLines: kept.reduce((n, s) => n + s.malformed, 0),
  };
  return { entries: rows(merged), stats };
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
