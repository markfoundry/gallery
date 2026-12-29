// Share mode (`index.html`): the link is in the fragment, which is read once and taken out of the address bar. The link opens the
// manifest, the grid shows the thumbnails, and a lightbox shows a file. A link that ended says one sentence and nothing more.

import { loadConfig } from '../lib/config.js';
import { parseLink } from '../lib/link.js';
import { openShare } from '../lib/share.js';
import { fill, h } from './dom.js';
import { buildGrid } from './grid.js';
import { openLightbox } from './lightbox.js';
import * as media from './media.js';
import { makeThumbs } from './thumbs.js';
import { countWords, describeEnd, GONE, say } from './words.js';

/**
 * Starts the page: `root` is where it draws, `page` is `{ hash, pathname, search, hostname, origin, locale, replace, reload, onNewLink }`
 * (the window's, or a test's). A second link pasted into the same tab only changes the fragment, so the page reloads to read it.
 */
export async function start(root, page) {
  page.onNewLink(page.reload);
  // The fragment is read once and then taken out of the address bar and out of history.
  const hash = page.hash;
  if (hash) page.replace(page.pathname + page.search);
  fill(root, h('div', { class: 'skeleton hero-skeleton', 'aria-label': 'Opening the link', role: 'status' }));
  try {
    const link = parseLink(hash);
    const config = await loadConfig(fetch, 'viewer-config.json', page.hostname);
    const share = await openShare({ link, config, origin: page.origin, pageHostname: page.hostname });
    show(root, share, page);
  } catch (e) {
    fill(root, e?.why === 'gone' ? h('p', { class: 'sentence', role: 'alert', 'data-testid': 'share-gone' }, GONE) : h('p', { class: 'sentence', role: 'alert', 'data-testid': 'share-error' }, say(e)));
  }
}

function show(root, share, page) {
  const thumbs = makeThumbs((id) => share.thumbnail(id));
  const note = h('p', { class: 'note', role: 'status' });
  const grid = buildGrid({
    items: share.items, thumbs, want: (ids) => share.prefetch(ids),
    open: (index) => openLightbox({ items: share.items, index, source: share, thumbs, media, behind: root }),
    save: async (item) => {
      note.textContent = '';
      try {
        await media.save(item, await share.original(item.id), await media.workerReady());
      } catch (e) {
        // The link may have ended while the page was open: the same one sentence.
        note.textContent = e?.why === 'gone' ? GONE : `${item.name}: ${say(e)}`;
      }
    },
  });
  fill(root,
    h('header', { class: 'top' }, h('p', { class: 'eyebrow' }, 'Shared with you'), h('h1', { class: 'title', 'data-testid': 'share-title' }, share.title || 'Shared files'),
      h('p', { class: 'meta', 'data-testid': 'share-meta' }, `${countWords(share.items.length)}. ${describeEnd(share.end, page.locale)}`)),
    note, grid.list);
}
