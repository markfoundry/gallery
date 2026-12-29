// The grid of share mode: rows that fill the width, every tile holding the room of its picture before it arrives (from `w` and `h`),
// thumbnails fetched as tiles come near the screen (six at a time) and let go when they are scrolled past.

import { CANCELLED } from './loader.js';
import { h } from './dom.js';

/** The width over height of an item, 4 to 3 when the manifest does not say. */
export const ratioOf = (item) => (item.width > 0 && item.height > 0 ? Math.min(4, Math.max(0.25, item.width / item.height)) : 4 / 3);

const label = (item) => (item.kind === 'video' ? 'Video' : item.kind === 'image' ? 'Photo' : (item.name.split('.').pop() ?? 'File').slice(0, 5).toUpperCase());

/**
 * Builds the tiles of `items` in a list. `open(index)` runs when a tile is chosen, `save(item)` when its Download is, `thumbs` is from
 * `makeThumbs`, `want(ids)` is told which ids are about to be needed (tier 2 asks the service for their addresses in one call).
 */
export function buildGrid({ items, thumbs, open, save, want = () => {} }) {
  const list = h('ul', { class: 'grid', 'data-testid': 'share-grid' });
  const byId = new Map(items.map((i) => [i.id, i]));
  const jobs = new Map();
  const watcher = new IntersectionObserver((entries) => {
    const coming = entries.filter((e) => e.isIntersecting).map((e) => e.target.dataset.id);
    want(coming);
    for (const entry of entries) {
      const tile = entry.target;
      const id = tile.dataset.id;
      if (entry.isIntersecting && !jobs.has(id) && !tile.dataset.done && tile.dataset.thumb) {
        const job = thumbs.load(id);
        jobs.set(id, job);
        job.done.then((url) => {
          jobs.delete(id);
          if (url === CANCELLED || tile.dataset.done) return;
          tile.dataset.done = '1';
          const holder = tile.querySelector('.tile-pic');
          holder.classList.remove('skeleton');
          if (url) holder.append(h('img', { src: url, alt: '', decoding: 'async' }));
        }, () => {
          // A thumbnail that cannot be had leaves the kind of file in its place, and the file can still be opened.
          jobs.delete(id);
          const holder = tile.querySelector('.tile-pic');
          holder.classList.remove('skeleton');
          holder.append(h('span', { class: 'tile-kind' }, label(byId.get(id))));
        });
      } else if (!entry.isIntersecting && jobs.has(id)) {
        jobs.get(id).cancel();
        jobs.delete(id);
      }
    }
  }, { rootMargin: '400px 0px' });

  items.forEach((item, index) => {
    const ratio = ratioOf(item);
    const pic = h('span', { class: `tile-pic${item.hasThumb ? ' skeleton' : ''}` }, item.hasThumb ? null : h('span', { class: 'tile-kind' }, label(item)));
    pic.style.aspectRatio = String(ratio);
    const tile = h('li', { class: `tile tile-${item.kind}`, 'data-id': item.id, 'data-thumb': item.hasThumb ? '1' : null },
      h('button', { type: 'button', class: 'tile-open', 'aria-label': `Open ${item.name}`, 'data-testid': 'share-tile-open-btn', onclick: () => open(index) }, pic),
      h('div', { class: 'tile-line' }, h('span', { class: 'tile-name', title: item.name }, item.name),
        h('button', { type: 'button', class: 'btn-quiet', 'aria-label': `Download ${item.name}`, 'data-testid': 'share-tile-download-btn', onclick: () => save(item) }, 'Download')));
    tile.style.flexGrow = String(Math.round(ratio * 100));
    tile.style.flexBasis = `${Math.round(ratio * 160)}px`;
    list.append(tile);
    watcher.observe(tile);
  });
  return { list, stop() { watcher.disconnect(); for (const job of jobs.values()) job.cancel(); jobs.clear(); } };
}
