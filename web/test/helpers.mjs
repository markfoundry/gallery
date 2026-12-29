// Shared by the tests: the fixtures the app's Kotlin code made (WebFixturesTest), and an in-memory Reader.

import { createHash } from 'node:crypto';
import { readdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

const root = fileURLToPath(new URL('./fixtures/', import.meta.url));

/** What the Kotlin code says the fixtures hold. */
export const expected = JSON.parse(readFileSync(`${root}expected.json`, 'utf8'));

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
