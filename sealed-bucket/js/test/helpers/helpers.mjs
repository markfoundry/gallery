// Shared by the tests: the vectors the app's Kotlin code made (vectors/, see its README), and an in-memory Reader.

import { createHash } from 'node:crypto';
import { readdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const vectors = fileURLToPath(new URL('../../../vectors/', import.meta.url));
const root = `${vectors}repo/`;

/** One JSON file of vectors/ by its path there, e.g. `sigv4/sigv4.json`. */
export const vector = (path) => JSON.parse(readFileSync(`${vectors}${path}`, 'utf8'));

/** What the Kotlin code says the fixtures hold. */
export const expected = JSON.parse(readFileSync(`${root}expected.json`, 'utf8'));

const format2 = vector('lines2/repo-format2.json');

/**
 * vectors/repo read by format 2 rules: the values vectors/lines2/repo-format2.json gives over those of expected.json, which stays as
 * version 1 made it, and in each segment one more bad line for each line that file names there as damage to format 2 only. The two
 * counts format 2 adds are 0: that bucket holds no tombstone and no line of a later format.
 */
export const repoFormat2 = {
  stats: { ...expected.stats, ...format2.stats, damagedTombstones: 0, newer: 0 },
  badLines: (s) => s.badLines + format2.why.filter((w) => w.segment === `x/${s.name}` && w.format2 === 'damage' && w.v1 !== 'damage').length,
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
