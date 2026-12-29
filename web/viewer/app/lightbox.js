// The lightbox of both modes: a photo (its thumbnail at once, the original when it has been read), a video that seeks, and for any file
// a Download that keeps its name. Arrows and Esc work, focus stays inside while it is open, and the page behind is inert.

import { knownDate } from '../lib/dates.js';
import { CANCELLED } from './loader.js';
import { fill, h } from './dom.js';
import { formatSize, monthLabel, say } from './words.js';

/**
 * Opens the lightbox over `items` at `index`. `source` gives `original(id)` (a Reader); `thumbs` is from `makeThumbs`; `media` is media.js (`show`,
 * `showAgain`, `save`, `workerReady`); `behind` is the element made inert meanwhile; `shown(item)` says whether an item may be seen (a private one
 * not yet tapped is not). `onClose()` runs once. Gives `{ close }`.
 */
export function openLightbox({ items, index, source, thumbs, media, behind, shown = () => true, onClose = () => {} }) {
  let at = index;
  let turn = 0;
  let current = null;
  const opener = document.activeElement;
  const stage = h('div', { class: 'lb-stage' });
  const note = h('p', { class: 'lb-note', role: 'status', 'aria-live': 'polite' });
  const title = h('p', { class: 'lb-title' });
  const detail = h('p', { class: 'lb-detail' });
  const save = h('button', { type: 'button', class: 'btn btn-primary', 'data-testid': 'lightbox-download-btn', onclick: () => run(download) }, 'Download');
  const closeBtn = h('button', { type: 'button', class: 'lb-btn lb-close', 'aria-label': 'Close', 'data-testid': 'lightbox-close-btn', onclick: () => close() }, 'Close');
  const prev = h('button', { type: 'button', class: 'lb-btn lb-prev', 'aria-label': 'Previous', 'data-testid': 'lightbox-prev-btn', onclick: () => go(-1) }, 'Previous');
  const next = h('button', { type: 'button', class: 'lb-btn lb-next', 'aria-label': 'Next', 'data-testid': 'lightbox-next-btn', onclick: () => go(1) }, 'Next');
  const root = h('div', { class: 'lb', role: 'dialog', 'aria-modal': 'true', 'aria-label': 'File viewer', 'data-testid': 'lightbox' },
    stage, h('div', { class: 'lb-bar' }, h('div', { class: 'lb-caption' }, title, detail), save), note, closeBtn, prev, next);

  const say_ = (text) => (note.textContent = text);
  async function run(task) {
    say_('');
    try {
      await task();
    } catch (e) {
      say_(say(e));
    }
  }

  async function download() {
    const item = items[at];
    await media.save(item, await source.original(item.id), await media.workerReady());
  }

  function letGo() {
    turn++;
    current?.release?.();
    current = null;
  }

  async function view() {
    letGo();
    const mine = turn;
    const item = items[at];
    say_('');
    title.textContent = item.name;
    detail.textContent = [`${at + 1} of ${items.length}`, formatSize(item.size), knownDate(item.takenMs) ? monthLabel(item.takenMs) : ''].filter(Boolean).join('  ');
    prev.disabled = at === 0;
    next.disabled = at === items.length - 1;
    fill(stage, h('div', { class: 'skeleton lb-skeleton' }));
    if (!shown(item)) return fill(stage, h('p', { class: 'lb-empty' }, 'Tap the picture in the list first to show it.'));
    // The thumbnail first (a photo or a video's poster), so there is something to see while the original comes.
    let still = null;
    if (item.hasThumb) {
      const loaded = await thumbs.load(item.id).done.catch(() => null);
      if (mine !== turn) return;
      if (loaded && loaded !== CANCELLED) still = h('img', { class: 'lb-img lb-thumb', src: loaded, alt: item.name });
    }
    if (still && item.kind === 'image') fill(stage, still);
    if (item.kind === 'other') {
      fill(stage, still ?? h('div', { class: 'lb-kind' }, 'No preview'));
      say_('This kind of file is not shown here. Download it to open it.');
      return;
    }
    try {
      const worker = await media.workerReady();
      const content = await source.original(item.id);
      if (mine !== turn) return;
      const made = await media.show(item, content, worker);
      if (mine !== turn) return made.release?.();
      current = made;
      if (item.kind === 'image') await showImage(item, still, made, mine);
      else showVideo(item, still, content, made, mine);
    } catch (e) {
      if (mine === turn) say_(say(e));
    }
  }

  async function showImage(item, still, made, mine) {
    const full = h('img', { class: 'lb-img', src: made.url, alt: item.name });
    try {
      await full.decode();
    } catch {
      // A format this browser cannot draw (a HEIC outside Safari): the thumbnail stays and the file can still be saved.
      if (mine === turn) say_('This browser cannot show this format in full. Download it to open it.');
      return;
    }
    if (mine === turn) fill(stage, full);
  }

  function showVideo(item, still, content, made, mine) {
    const video = h('video', { class: 'lb-video', controls: true, playsinline: true, preload: 'metadata', poster: still?.getAttribute('src') ?? undefined, 'aria-label': item.name });
    let retried = false;
    video.addEventListener('error', () => {
      if (mine !== turn || retried) return say_('This browser cannot play this video. Download it to watch it.');
      retried = true;
      media.showAgain(item, content).then((again) => {
        if (mine !== turn) return again.release();
        made.release?.();
        current = again;
        video.src = again.url;
      }, (e) => say_(say(e)));
    });
    video.src = made.url;
    fill(stage, video);
  }

  function go(by) {
    const to = at + by;
    if (to < 0 || to >= items.length) return;
    at = to;
    run(view);
  }

  function onKey(event) {
    if (event.key === 'Escape') close();
    else if (event.key === 'ArrowLeft') go(-1);
    else if (event.key === 'ArrowRight') go(1);
    else if (event.key === 'Tab') {
      const stops = [closeBtn, prev, next, save].filter((b) => !b.disabled);
      const i = stops.indexOf(document.activeElement);
      const to = event.shiftKey ? (i <= 0 ? stops.length - 1 : i - 1) : i === stops.length - 1 ? 0 : i + 1;
      event.preventDefault();
      stops[to].focus();
    } else return;
    if (event.key !== 'Tab') event.preventDefault();
  }

  // A swipe moves to the next or the one before; a video's own controls are left alone.
  let from = null;
  stage.addEventListener('pointerdown', (e) => (from = e.target.tagName === 'VIDEO' ? null : e.clientX));
  stage.addEventListener('pointerup', (e) => {
    if (from !== null && Math.abs(e.clientX - from) > 60) go(e.clientX < from ? 1 : -1);
    from = null;
  });

  let closed = false;
  function close() {
    if (closed) return;
    closed = true;
    letGo();
    document.removeEventListener('keydown', onKey);
    root.remove();
    behind.inert = false;
    document.documentElement.classList.remove('lb-open');
    opener?.focus?.();
    onClose();
  }

  document.addEventListener('keydown', onKey);
  document.body.append(root);
  behind.inert = true;
  document.documentElement.classList.add('lb-open');
  closeBtn.focus();
  run(view);
  return { close };
}

