// Shared by the tests: the vectors the app's Kotlin code made (vectors/, see its README), and an in-memory Reader.

import { createHash } from 'node:crypto';
import { readdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const vectors = fileURLToPath(new URL('../../vectors/', import.meta.url));
const root = `${vectors}repo/`;

/** One JSON file of vectors/ by its path there, e.g. `sigv4/sigv4.json`. */
export const vector = (path) => JSON.parse(readFileSync(`${vectors}${path}`, 'utf8'));

/** What the Kotlin code says the fixtures hold. */
export const expected = JSON.parse(readFileSync(`${root}expected.json`, 'utf8'));

/**
 * The fixtures' bad lines as a reader of format 2 counts them. The version 1 reader that made vectors/repo skips the line
 * `{"v":2,"id":"later",...}` of segment 1 as a newer format's; format 2 reads a `v` 2 line with no `k` as damage (docs/CLOUD_DELETE.md
 * section 3.2, rule 5), so segment 1 and the totals count one more. The vector is unchanged: this is the one place that says so.
 */
export const format2 = {
  stats: { ...expected.stats, badLines: expected.stats.badLines + 1 },
  badLines: (segment) => segment.badLines + (segment.seq === 1 ? 1 : 0),
};

/** The fixture repository as a bucket: key (relative to its folder) to bytes. */
export function loadBucket() {
  const out = new Map();
  for (const name of readdirSync(`${root}bucket`, { recursive: true, withFileTypes: true })) {
    if (!name.isFile()) continue;
    const path = `${name.parentPath}/${name.name}`;
    out.set(path.slice(`${root}bucket/`.length), new Uint8Array(readFileSync(path)));
  }
  return out;
}

/** What the Kotlin share code says its fixtures hold (vectors/share), and the fixture bucket as a Map of full keys (`phone/...`) to bytes. */
export function loadShareFixtures() {
  const dir = `${vectors}share/`;
  const said = JSON.parse(readFileSync(`${dir}expected.json`, 'utf8'));
  const objects = new Map();
  for (const f of readdirSync(`${dir}bucket`, { recursive: true, withFileTypes: true })) {
    if (f.isFile()) objects.set(`${f.parentPath}/${f.name}`.slice(`${dir}bucket/`.length), new Uint8Array(readFileSync(`${f.parentPath}/${f.name}`)));
  }
  return { said, objects, text: (name) => readFileSync(`${dir}${name}`, 'utf8').trim() };
}

/** Lower-case hex SHA-256. */
export const sha256 = (bytes) => createHash('sha256').update(bytes).digest('hex');

/** A Reader over bytes in memory that counts its reads (`reads`) and may be told to answer something else (`answer`). */
export function memoryReader(bytes, size = bytes.length) {
  const reader = {
    size,
    reads: 0,
    async readRange(offset, length) {
      reader.reads++;
      return bytes.slice(offset, offset + length);
    },
  };
  return reader;
}

/** Runs `fn` and gives the ViewerError it threw (failing when it threw nothing). */
export async function refusal(fn) {
  try {
    await fn();
  } catch (e) {
    return e;
  }
  throw new Error('expected a refusal, got an answer');
}
