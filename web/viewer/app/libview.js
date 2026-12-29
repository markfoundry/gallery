// The library's list: thousands of tiles under month headers, only the rows near the screen exist as elements, thumbnails are fetched six at a
// time as rows appear and taken back when rows are scrolled past, and a private item stays blurred until it is tapped (for this visit only).

import { CANCELLED } from './loader.js';
import { h } from './dom.js';
import { kindLabel } from './shape.js';
import { layout, visible } from './vlist.js';

/**
 * The list of `items` (newest first; each `{ id, name, kind, takenMs, hasThumb, private }`): `{ element, relayout(), reveal(id), stop() }`. `open(index)`
 * runs when a tile is chosen; `revealed` is the set of private ids shown so far (a tap, or `reveal(id)` from the lightbox); `thumbs` is from
 * `makeThumbs`. `win` is the window (scrolling and size). `onMonth(label)` is told which month is at the top, under a bar `barHeight` tall. A file with no picture of its own shows its kind, and a video has the play mark.
 */
export function buildLibraryList({ items, thumbs, open, revealed, win = globalThis, onMonth = () => {}, barHeight = 64 }) {
  const element = h('div', { class: 'vl', 'data-testid': 'library-list' });
  const shown = new Map();
  const drawn = new Map();
  let plan = null;
  let queued = false;
  let month = null;

  const unveil = (button, item) => {
    button.classList.remove('is-private');
    button.setAttribute('aria-label', `Open ${item.name}`);
  };

  function tile(index) {
    const item = items[index];
    const cover = h('span', { class: `sq${item.hasThumb ? ' skeleton' : ''}` }, item.hasThumb ? null : h('span', { class: 'tile-kind' }, kindLabel(item)));
    const hidden = item.private && !revealed.has(item.id);
    const button = h('button', { type: 'button', class: `sq-btn${item.kind === 'video' ? ' sq-video' : ''}${hidden ? ' is-private' : ''}`, 'aria-label': hidden ? 'Private item, tap to show' : `Open ${item.name}`, 'data-testid': 'library-tile-open-btn' }, cover);
    drawn.set(item.id, { button, item });
    button.addEventListener('click', () => {
      if (item.private && !revealed.has(item.id)) {
        revealed.add(item.id);
        unveil(button, item);
      } else open(index);
    });
    const job = item.hasThumb ? thumbs.load(item.id) : null;
    job?.done.then((url) => {
      if (url === CANCELLED) return;
      cover.classList.remove('skeleton');
      if (url) cover.append(h('img', { src: url, alt: '', decoding: 'async' }));
    }, () => cover.classList.remove('skeleton'));
    return { button, job, id: item.id };
  }

  function row(r) {
    const el = h('div', { class: r.kind === 'header' ? 'vl-month' : 'vl-row' });
    el.style.top = `${r.top}px`;
    el.style.height = `${r.height}px`;
    if (r.kind === 'header') {
      el.append(h('h2', {}, r.label));
      return { el, jobs: [], ids: [] };
    }
    el.style.gridTemplateColumns = `repeat(${plan.columns}, ${plan.size}px)`;
    el.style.gap = `${plan.gap}px`;
    const jobs = [];
    const ids = [];
    for (let i = r.from; i < r.to; i++) {
      const t = tile(i);
      jobs.push(t.job);
      ids.push(t.id);
      el.append(t.button);
    }
    return { el, jobs, ids };
  }

  function letGo(r) {
    for (const job of r.jobs) job?.cancel();
    for (const id of r.ids) drawn.delete(id);
    r.el.remove();
  }

  function draw() {
    queued = false;
    if (!plan) return;
    const top = -element.getBoundingClientRect().top;
    const [a, b] = visible(plan.rows, top, win.innerHeight);
    const label = plan.rows[visible(plan.rows, top + barHeight, 0, 0)[0]]?.label ?? '';
    if (label !== month) onMonth((month = label));
    for (const [n, r] of shown) {
      if (n < a || n >= b) {
        letGo(r);
        shown.delete(n);
      }
    }
    for (let n = a; n < b; n++) {
      if (shown.has(n)) continue;
      const r = row(plan.rows[n]);
      shown.set(n, r);
      element.append(r.el);
    }
  }

  const schedule = () => {
    if (!queued) {
      queued = true;
      win.requestAnimationFrame(draw);
    }
  };

  function relayout() {
    for (const r of shown.values()) letGo(r);
    shown.clear();
    plan = layout(items, Math.max(1, element.clientWidth || win.innerWidth - 32));
    element.style.height = `${plan.height}px`;
    schedule();
  }

  win.addEventListener('scroll', schedule, { passive: true });
  win.addEventListener('resize', relayout);
  return {
    element,
    relayout,
    reveal(id) {
      revealed.add(id);
      const tile = drawn.get(id);
      if (tile) unveil(tile.button, tile.item);
    },
    stop() {
      win.removeEventListener('scroll', schedule);
      win.removeEventListener('resize', relayout);
      for (const r of shown.values()) letGo(r);
      shown.clear();
      element.replaceChildren();
    },
  };
}
