// Thumbnails as object URLs, loaded six at a time and kept (up to a number) so scrolling back is free. No file is written to disk:
// the URLs are in memory and are revoked when they are let go.

import { CANCELLED, makeLoader } from './loader.js';

/**
 * `read(id)` gives a thumbnail's JPEG bytes or null. Gives `{ peek(id), load(id), clear() }`: `peek` the URL held (or undefined),
 * `load` a `{ done, cancel }` (see loader.js) that resolves to the URL, null when there is none, or CANCELLED, and `clear` revokes all, takes
 * back what has not started and makes a thumbnail that arrives later (one in flight at Lock) fail to leave an address behind.
 */
export function makeThumbs(read, { limit = 6, keep = 800 } = {}) {
  const loader = makeLoader(limit);
  const held = new Map();
  let cleared = false;
  const remember = (id, url) => {
    held.delete(id);
    held.set(id, url);
    while (held.size > keep) {
      const [oldest, old] = held.entries().next().value;
      held.delete(oldest);
      if (old) URL.revokeObjectURL(old);
    }
  };
  return {
    peek: (id) => held.get(id),
    load(id) {
      if (cleared) return { done: Promise.resolve(CANCELLED), cancel() {} };
      if (held.has(id)) return { done: Promise.resolve(held.get(id)), cancel() {} };
      return loader.enqueue(async () => {
        const bytes = await read(id);
        if (cleared) return CANCELLED;
        const url = bytes ? URL.createObjectURL(new Blob([bytes], { type: 'image/jpeg' })) : null;
        remember(id, url);
        return url;
      });
    },
    clear() {
      cleared = true;
      loader.clear();
      for (const url of held.values()) if (url) URL.revokeObjectURL(url);
      held.clear();
    },
  };
}
