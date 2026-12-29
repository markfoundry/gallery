// The library's list: thousands of tiles under month headers, only the rows near the screen exist as elements, thumbnails are fetched six at a
// time as rows appear and taken back when rows are scrolled past, and a private item stays blurred until it is tapped (for this visit only).

import { CANCELLED } from './loader.js';
import { h } from './dom.js';
import { layout, visible } from './vlist.js';

/**
 * The list of `items` (newest first; each `{ id, name, takenMs, hasThumb, private }`): `{ element, relayout(), stop() }`. `open(index)` runs when a
 * tile is chosen; `revealed` is the set of private ids tapped so far; `thumbs` is from `makeThumbs`. `win` is the window (scrolling and size).
 */
export function buildLibraryList({ items, thumbs, open, revealed, win = globalThis }) {
  const element = h('div', { class: 'vl', 'data-testid': 'library-list' });
  const shown = new Map();
  let plan = null;
  let queued = false;

  function tile(index) {
    const item = items[index];
    const cover = h('span', { class: `sq${item.hasThumb ? ' skeleton' : ''}` });
    const button = h('button', { type: 'button', class: `sq-btn${item.private && !revealed.has(item.id) ? ' is-private' : ''}`, 'aria-label': item.private && !revealed.has(item.id) ? 'Private item, tap to show' : `Open ${item.name}`, 'data-testid': 'library-tile-open-btn' }, cover);
    button.addEventListener('click', () => {
      if (item.private && !revealed.has(item.id)) {
        revealed.add(item.id);
        button.classList.remove('is-private');
        button.setAttribute('aria-label', `Open ${item.name}`);
      } else open(index);
    });
    const job = item.hasThumb ? thumbs.load(item.id) : null;
    job?.done.then((url) => {
      if (url === CANCELLED) return;
      cover.classList.remove('skeleton');
      if (url) cover.append(h('img', { src: url, alt: '', decoding: 'async' }));
    }, () => cover.classList.remove('skeleton'));
    return { button, job };
  }

  function row(r) {
    const el = h('div', { class: r.kind === 'header' ? 'vl-month' : 'vl-row' });
    el.style.top = `${r.top}px`;
    el.style.height = `${r.height}px`;
    if (r.kind === 'header') {
      el.append(h('h2', {}, r.label));
      return { el, jobs: [] };
    }
    el.style.gridTemplateColumns = `repeat(${plan.columns}, ${plan.size}px)`;
    el.style.gap = `${plan.gap}px`;
    const jobs = [];
    for (let i = r.from; i < r.to; i++) {
      const t = tile(i);
      jobs.push(t.job);
      el.append(t.button);
    }
    return { el, jobs };
  }

  function draw() {
    queued = false;
    if (!plan) return;
    const top = -element.getBoundingClientRect().top;
    const [a, b] = visible(plan.rows, top, win.innerHeight);
    for (const [n, r] of shown) {
      if (n < a || n >= b) {
        for (const job of r.jobs) job?.cancel();
        r.el.remove();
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
    for (const r of shown.values()) {
      for (const job of r.jobs) job?.cancel();
      r.el.remove();
    }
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
    stop() {
      win.removeEventListener('scroll', schedule);
      win.removeEventListener('resize', relayout);
      for (const r of shown.values()) for (const job of r.jobs) job?.cancel();
      shown.clear();
      element.replaceChildren();
    },
  };
}
