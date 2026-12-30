// Opening a share link (spec/WEB_SHARING.md sections 3 to 5): the link, the pinned address of the manifest (tier 1 holds it, tier 2
// asks the service), the manifest opened with `S`, and then each item read through presigned addresses with the keys the manifest
// carries. Share mode never reads an original's metadata block: the name, type and size come from the manifest.

import { decode } from './b64.js';
import { contentReader, HEADER, importObjectKey, KIND, objectLength, openSmallWith } from './container.js';
import { ViewerError } from './errors.js';
import { fromHex } from './hex.js';
import { makePinner } from './pin.js';
import { openManifest, parseManifest, MAX_MANIFEST } from './manifest.js';
import { presignedObject } from './presigned.js';
import { MAX_URL_KEYS, serviceClient } from './service.js';

/** A sealed thumbnail is at most this (about 320 px JPEG), as in the library. */
const MAX_THUMB = 256 * 1024;

const gone = () => new ViewerError('gone', 'This link has ended or was cancelled.');

/** The `getUrl` of an address that cannot be renewed (tier 1, and the manifest of both): it ends when the bucket says so. */
const once = (url) => async (fresh) => (fresh ? Promise.reject(gone()) : { url, expires: null });

/**
 * Tier 2's addresses: asked of the service, at most 60 keys a call, the asks of one moment sharing a call, and every answer pinned. An
 * address ends `ttl` seconds (the service's own word) after the request that got it was sent, on the monotonic timer `tick`.
 */
function urlBook({ service, id, pin, tick }) {
  const cache = new Map();
  const waiting = new Map();
  async function flush() {
    const batch = [...waiting];
    waiting.clear();
    for (let i = 0; i < batch.length; i += MAX_URL_KEYS) {
      const part = batch.slice(i, i + MAX_URL_KEYS);
      try {
        const sent = tick();
        const { urls, ttl } = await service.urls(id, part.map(([k]) => k));
        for (const [k, ws] of part) {
          const entry = { url: pin(urls[k], k), expires: sent + ttl * 1000 };
          cache.set(k, entry);
          for (const w of ws) w.resolve(entry);
        }
      } catch (e) {
        for (const [, ws] of part) for (const w of ws) w.reject(e);
      }
    }
  }
  return {
    url(key, fresh = false) {
      if (!fresh && cache.has(key)) return Promise.resolve(cache.get(key));
      return new Promise((resolve, reject) => {
        if (waiting.size === 0) Promise.resolve().then(flush);
        if (!waiting.has(key)) waiting.set(key, []);
        waiting.get(key).push({ resolve, reject });
      });
    },
  };
}

/**
 * Opens the share of `link` (from `parseLink`) for the bucket pinned in `config`: `{ tier, created, end, title, items, thumbnail(id),
 * original(id), prefetch(ids), close() }`. An item is `{ id, name, mime, kind, size, width, height, takenMs, hasThumb }` (no key).
 * `origin` is the viewer's own (tier 2's calls go to it); `pageHostname` lets a page on `127.0.0.1` or `localhost` use an `http`
 * bucket there; `now` is the visitor's clock (only ever used to read a failure) and `tick` a monotonic timer in milliseconds (tier 2 measures its
 * addresses' life on it). A link that ended, was cancelled or whose manifest is not there is `gone`. The link's `S` is zeroed once it has
 * been used, whether or not the share opened.
 */
export async function openShare(options) {
  try {
    return await open(options);
  } finally {
    options.link.s.fill(0);
  }
}

async function open({ link, config, origin, pageHostname = '', fetch = globalThis.fetch.bind(globalThis), now = Date.now, tick = () => globalThis.performance.now() }) {
  const pin = makePinner(config, pageHostname);
  const service = link.tier === 2 ? serviceClient({ origin, fetch }) : null;
  const manifestUrl = pin(service ? (await service.info(link.id)).manifest : link.manifestUrl, `s/${link.id}`);
  const sealed = await presignedObject({ getUrl: once(manifestUrl), fetch, now, tick }).get(objectLength(KIND.SHARE, MAX_MANIFEST));
  if (sealed === null) throw gone();
  const plain = await openManifest(link.s, link.id, sealed);
  let manifest;
  try {
    manifest = parseManifest(plain, link.tier, pin);
  } finally {
    plain.fill(0);
  }

  const book = service ? urlBook({ service, id: link.id, pin, tick }) : null;
  const byId = new Map(manifest.items.map((i) => [i.id, i]));
  let open = true;
  const live = (id) => {
    if (!open) throw new ViewerError('closed', 'The link was closed.');
    return byId.get(id);
  };
  const objectOf = (item, key, field) => presignedObject({ getUrl: book ? (fresh) => book.url(key, fresh) : once(item.urls[field]), fetch, now, tick });

  return {
    tier: link.tier,
    created: manifest.created,
    end: manifest.end,
    title: manifest.title,
    items: manifest.items.map(({ id, name, mime, kind, size, width, height, takenMs, tk }) => ({ id, name, mime, kind, size, width, height, takenMs, hasThumb: tk !== null })),

    /** The thumbnail's bytes (a JPEG), or null when the item has none; one that the manifest names and the bucket lacks is `missing`. */
    async thumbnail(id) {
      const item = live(id);
      if (!item) throw new ViewerError('missing', 'The link does not name this file.');
      if (item.tk === null) return null;
      const bytes = await objectOf(item, `t/${id}`, 'th').get(MAX_THUMB).catch((e) => {
        throw e.why === 'too-large' ? new ViewerError('damaged', 'The thumbnail is larger than any of ours.') : e;
      });
      if (bytes === null) throw new ViewerError('missing', 'The thumbnail is not in the bucket.');
      return openSmallWith(await importObjectKey(decode(item.tk)), KIND.THUMB, fromHex(id), bytes);
    },

    /** A Reader of the item's content (`{ size, readRange(offset, length), readAll() }`): the 24-byte header is read, the block after it never. */
    async original(id) {
      const item = live(id);
      if (!item) throw new ViewerError('missing', 'The link does not name this file.');
      const reader = objectOf(item, `o/${id}`, 'o').reader(objectLength(KIND.ORIGINAL, item.size));
      const header = await reader.readRange(0, HEADER);
      const content = contentReader(reader, { key: await importObjectKey(decode(item.k)), header, id32: fromHex(id), size: item.size });
      const guard = (read) => (open ? read() : Promise.reject(new ViewerError('closed', 'The link was closed.')));
      return { size: content.size, readRange: (o, n, signal) => guard(() => content.readRange(o, n, signal)), readAll: () => guard(() => content.readAll()) };
    },

    /** Asks tier 2 for the thumbnails' addresses of these items in as few calls as possible (60 a call); a failure shows when one is used. */
    prefetch(ids) {
      if (!book) return;
      for (const id of ids) if (byId.get(id)?.tk) book.url(`t/${id}`).catch(() => {});
    },

    /** Forgets the manifest and its keys: every later call throws `closed`. */
    close() {
      open = false;
      byId.clear();
    },
  };
}
