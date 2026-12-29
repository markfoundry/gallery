// The owner's read path: the recovery code opens `k`, the index is listed and merged, thumbnails and originals are read on demand.
// It never writes to the bucket, and keeps no secret anywhere but in memory (no storage of any kind, no cookie, no URL). An item deleted
// from the backup (held or due, docs/CLOUD_DELETE.md section 3.6) is not listed and cannot be read here.

import { parseCode } from './code.js';
import { contentReader, KIND, objectLength, openOriginal, openSmall } from './container.js';
import { ViewerError } from './errors.js';
import { fromHex } from './hex.js';
import { importIkm } from './hkdf.js';
import { readIndex } from './index.js';
import { folderPrefix } from './prefix.js';
import { checkOf, isNewer, MARKER_MAX, openKeyObject, parseRepo } from './repo.js';
import { bucketClient } from './s3.js';

/** `k` and `repo.json` are a few hundred bytes: more is not ours. */
const REPO_FILE_LIMIT = 4096;
/** A sealed thumbnail is at most this (about 320 px JPEG). */
const MAX_THUMB = 256 * 1024;

async function getCapped(client, name, limit, tooLarge) {
  try {
    return await client.get(name, limit);
  } catch (e) {
    if (e.why === 'too-large') return tooLarge();
    throw e;
  }
}

/** What the marker says, for information only (opening `k` is the test): `ok`, `missing`, `damaged` or `other-check`. */
async function markerState(marker, codeIkm) {
  if (marker === null) return 'missing';
  const repo = parseRepo(marker);
  if (!repo) return 'damaged';
  return repo.version >= 1 && repo.version <= MARKER_MAX && repo.check === (await checkOf(codeIkm)) ? 'ok' : 'other-check';
}

/**
 * Opens the library of one bucket and folder: `{ entries, damage, thumbnail(id), original(entry), close() }`. `code` is the typed
 * text or what `parseCode` gave (its secret is zeroed here); `secret` is the bucket's application key. Throws a ViewerError for a
 * code that cannot be read, a folder name, a refused or unreachable bucket, a newer format, a wrong code or a key object not ours.
 */
export async function openLibrary({ endpoint, region, bucket, prefix = '', keyId, secret, code, fetch, now }) {
  const folder = folderPrefix(prefix);
  if (folder.why) throw new ViewerError('folder', 'The folder name cannot be used.', folder.why);
  const typed = typeof code === 'string' ? await parseCode(code) : code;
  if (!typed?.ok) throw new ViewerError('code', 'The recovery code cannot be read.', typed?.why);
  const codeIkm = await importIkm(typed.secret);
  const client = bucketClient({ endpoint, region, bucket, prefix: folder.prefix, keyId, secret, fetch, now });
  let masterIkm;
  let index;
  let marker;
  try {
    const markerBytes = await getCapped(client, 'repo.json', REPO_FILE_LIMIT, () => new Uint8Array(0));
    if (markerBytes !== null && isNewer(markerBytes)) throw new ViewerError('newer-format', 'This backup was made by a newer version of the app.');
    const keyObject = await getCapped(client, 'k', REPO_FILE_LIMIT, () => {
      throw new ViewerError('not-ours', 'This folder holds something else.');
    });
    if (keyObject === null) throw new ViewerError('no-key-object', 'This folder has no backup key object.');
    masterIkm = await importIkm(await openKeyObject(codeIkm, keyObject));
    marker = await markerState(markerBytes, codeIkm);
    index = await readIndex(client, masterIkm, (now ?? Date.now)());
  } catch (e) {
    client.close();
    throw e;
  }

  const known = new Map();
  for (const row of index.entries) for (const e of [row, ...row.older]) known.set(e.id, e);
  const live = () => {
    if (!masterIkm) throw new ViewerError('closed', 'The library was closed.');
    return masterIkm;
  };

  return {
    /** One row per live file, newest taken first (no date last), each with `older`: its older copies, newest first. */
    entries: index.entries,
    /** What could not be read, counted (never skipped silently), and what the marker said. */
    damage: { ...index.stats, cut: index.cut, marker },

    /** The thumbnail of a listed entry (JPEG bytes), or null when the entry has none; a listed one that is gone is `missing`. */
    async thumbnail(id) {
      const ikm = live();
      if (!known.get(id)?.thumbnail) return null;
      const sealed = await getCapped(client, `t/${id}`, MAX_THUMB, () => {
        throw new ViewerError('damaged', 'The thumbnail is larger than any of ours.');
      });
      if (sealed === null) throw new ViewerError('missing', 'The thumbnail is not in the bucket.');
      return openSmall(ikm, KIND.THUMB, fromHex(id), sealed);
    },

    /**
     * A Reader of a listed entry's content (`{ size, block, readRange(offset, length), readAll() }`): its metadata block is read and
     * checked now (one ranged GET), and each readRange is one ranged GET of whole chunks.
     */
    async original(entry) {
      const ikm = live();
      const e = known.get(entry?.id);
      if (!e) throw new ViewerError('missing', 'The list does not name this file.');
      if (typeof e.size !== 'number') throw new ViewerError('too-large', 'The file is too large to read here.');
      const reader = client.reader(`o/${e.id}`, objectLength(KIND.ORIGINAL, e.size));
      const head = await openOriginal(ikm, fromHex(e.id), reader);
      const content = contentReader(reader, head);
      return {
        size: content.size,
        block: head.block,
        readRange(offset, length) {
          live();
          return content.readRange(offset, length);
        },
        readAll() {
          live();
          return content.readAll();
        },
      };
    },

    /** Forgets the keys (the code's and the master key's WebCrypto keys and the application key): every later call throws `closed`. */
    close() {
      masterIkm = null;
      client.close();
    },
  };
}
