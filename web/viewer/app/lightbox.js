// The lightbox of both modes: a photo (its thumbnail at once, the original when it has been read), a video that seeks, and for any file
// a Download that keeps its name. Arrows and Esc work (a video keeps its own arrows, to seek), focus stays inside while it is open, and the
// page behind is inert. What is shown sits in a frame of the file's own shape, so the thumbnail, the original and the video fill one box.

import { knownDate } from '../lib/dates.js';
import { CANCELLED } from './loader.js';
import { fill, h } from './dom.js';
import { needsWorker } from './plan.js';
import { ratioOf } from './shape.js';
import { formatSize, monthLabel, say } from './words.js';

/** Between the parts of a caption (a middle dot, written as an escape: the files hold plain ASCII only). */
const SEP = ' \u00b7 ';
const NO_PREVIEW = () => h('div', { class: 'lb-kind' }, 'No preview');

/**
 * Opens the lightbox over `items` at `index`. `source` gives `original(id)` (a Reader); `thumbs` is from `makeThumbs`; `media` is media.js (`show`,
 * `showAgain`, `save`, `workerReady`, `controlled`); `behind` is the element made inert meanwhile; `shown(item)` says whether an item may be seen
 * (a private one not yet shown is not: neither its name nor its Download is offered) and `reveal(item)` shows it. `onClose()` runs once. Gives `{ close }`.
 */
export function openLightbox({ items, index, source, thumbs, media, behind, shown = () => true, reveal = () => {}, onClose = () => {} }) {
  let at = index;
  let turn = 0;
  let current = null;
  let video = null;
  let ended = false;
  const opener = document.activeElement;
  const frame = h('div', { class: 'lb-frame' });
  const stage = h('div', { class: 'lb-stage' }, frame);
  const note = h('p', { class: 'lb-note', role: 'status', 'aria-live': 'polite', 'data-testid': 'lb-note' });
  const title = h('p', { class: 'lb-title', 'data-testid': 'lb-title' });
  const detail = h('p', { class: 'lb-detail', 'data-testid': 'lb-detail' });
  const save = h('button', { type: 'button', class: 'btn btn-primary', 'data-testid': 'lightbox-download-btn', onclick: () => run(download) }, 'Download');
  const show = h('button', { type: 'button', class: 'btn btn-primary', 'data-testid': 'lightbox-show-btn', onclick: () => revealThis() }, 'Show');
  const closeBtn = h('button', { type: 'button', class: 'lb-btn lb-close', 'aria-label': 'Close', 'data-testid': 'lightbox-close-btn', onclick: () => close() }, 'Close');
  const prev = h('button', { type: 'button', class: 'lb-btn lb-prev', 'aria-label': 'Previous', 'data-testid': 'lightbox-prev-btn', onclick: () => go(-1) }, 'Previous');
  const next = h('button', { type: 'button', class: 'lb-btn lb-next', 'aria-label': 'Next', 'data-testid': 'lightbox-next-btn', onclick: () => go(1) }, 'Next');
  const root = h('div', { class: 'lb', role: 'dialog', 'aria-modal': 'true', 'aria-label': 'File viewer', 'data-testid': 'lightbox' },
    stage, h('div', { class: 'lb-bar' }, h('div', { class: 'lb-caption' }, title, detail), h('div', { class: 'lb-actions' }, show, save)), note, closeBtn, prev, next);

  const say_ = (text) => (note.textContent = text);
  async function run(task) {
    say_('');
    try {
      await task();
    } catch (e) {
      say_(say(e));
      if (e?.why === 'gone') gone();
    }
  }

  // A link that is gone is gone for every file in it: no Download is offered again, whichever file is opened next.
  function gone() {
    ended = true;
    save.hidden = true;
  }

  async function download() {
    const item = items[at];
    await media.save(item, await source.original(item.id), await media.workerReady());
    say_(`Started saving ${item.name}. Your browser shows its progress.`);
  }

  function letGo() {
    turn++;
    video = null;
    current?.release?.();
    current = null;
  }

  function revealThis() {
    reveal(items[at]);
    run(view);
    save.focus();
  }

  // The words under a file that failed or ended: what stood there stays (its picture or a plain tile) and a link that is gone offers no Download.
  function failed(still, e) {
    fill(frame, still ?? NO_PREVIEW());
    say_(say(e));
    if (e?.why === 'gone') gone();
  }

  async function view() {
    letGo();
    const mine = turn;
    const item = items[at];
    const visible = shown(item);
    say_('');
    title.textContent = visible ? item.name : 'Private item';
    detail.textContent = [`${at + 1} of ${items.length}`, ...(visible ? [formatSize(item.size), knownDate(item.takenMs) ? monthLabel(item.takenMs) : ''] : [])].filter(Boolean).join(SEP);
    prev.disabled = at === 0;
    next.disabled = at === items.length - 1;
    save.hidden = !visible || ended;
    show.hidden = visible;
    frame.style.setProperty('--ar', String(ratioOf(item)));
    frame.style.setProperty('--w', String(item.width > 0 ? item.width : 100_000));
    if (!visible) return fill(frame, h('p', { class: 'lb-empty' }, 'This is a private item. Press Show to see it.'));
    fill(frame, h('div', { class: 'skeleton lb-skeleton' }));
    // The thumbnail first (a photo or a video's poster), so there is something to see while the original comes.
    let still = null;
    if (item.hasThumb) {
      const loaded = await thumbs.load(item.id).done.catch(() => null);
      if (mine !== turn) return;
      if (loaded && loaded !== CANCELLED) still = h('img', { class: 'lb-img lb-thumb', src: loaded, alt: item.name });
    }
    if (still && item.kind === 'image') fill(frame, still);
    if (item.kind === 'other') {
      fill(frame, still ?? NO_PREVIEW());
      say_('This kind of file is not shown here. Download it to open it.');
      return;
    }
    try {
      // A photo that fits is a Blob whatever the worker does, so it does not wait for one.
      const worker = needsWorker(item) ? await media.workerReady() : false;
      const content = await source.original(item.id);
      if (mine !== turn) return;
      const made = await media.show(item, content, worker);
      if (mine !== turn) return made.release?.();
      current = made;
      if (item.kind === 'image') await showImage(item, still, made, mine);
      else showVideo(item, still, content, made, mine);
    } catch (e) {
      if (mine === turn) failed(still, e);
    }
  }

  async function showImage(item, still, made, mine) {
    const full = h('img', { class: 'lb-img', src: made.url, alt: item.name });
    try {
      await full.decode();
    } catch {
      // A format this browser cannot draw (a HEIC outside Safari): the thumbnail stays and the file can still be saved.
      if (mine !== turn) return;
      fill(frame, still ?? NO_PREVIEW());
      say_('This browser cannot show this format in full. Download it to open it.');
      return;
    }
    if (mine === turn) fill(frame, full);
  }

  function showVideo(item, still, content, made, mine) {
    const el = h('video', { class: 'lb-video', controls: true, playsinline: true, preload: 'metadata', poster: still?.getAttribute('src') ?? undefined, 'aria-label': item.name });
    let retried = false;
    el.addEventListener('error', () => {
      // What a video that was let go of reports on its way out is nobody's business now.
      if (mine !== turn) return;
      // Only a failed fetch is tried again as a Blob (up to 200 MB); a codec that cannot be played would fail the same way, at the cost of the download.
      const fetchFailed = el.error?.code === 2 || !media.controlled();
      if (retried || !fetchFailed) return say_('This browser cannot play this video. Download it to watch it.');
      retried = true;
      media.showAgain(item, content).then((again) => {
        if (mine !== turn) return again.release();
        made.release?.();
        current = again;
        el.src = again.url;
      }, (e) => say_(say(e)));
    });
    el.src = made.url;
    video = el;
    fill(frame, el);
  }

  function go(by) {
    const to = at + by;
    if (to < 0 || to >= items.length) return;
    at = to;
    run(view);
  }

  function onKey(event) {
    // A video that has the keyboard keeps the arrows: they seek.
    if ((event.key === 'ArrowLeft' || event.key === 'ArrowRight') && event.target?.tagName === 'VIDEO') return;
    if (event.key === 'Escape') close();
    else if (event.key === 'ArrowLeft') go(-1);
    else if (event.key === 'ArrowRight') go(1);
    else if (event.key === 'Tab') {
      const stops = [closeBtn, prev, next, video, show, save].filter((b) => b && !b.disabled && !b.hidden);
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
