// The arithmetic of the library's virtual list: items in square tiles, a header above each month, and which rows are on screen. Pure,
// so thousands of items cost only what a screen shows. Rows are of fixed heights, so the visible range is a binary search.

import { monthLabel } from './words.js';

/** The tile size and gap for a list `width` pixels wide: at least `min` wide, the columns filling the width exactly. */
export function tiles(width, min = 112, gap = 4) {
  const columns = Math.max(1, Math.floor((width + gap) / (min + gap)));
  return { columns, size: (width - gap * (columns - 1)) / columns, gap };
}

/**
 * The rows of `items` (each with `takenMs`, already newest first) for a list `width` wide: `{ rows, height }`. A row is
 * `{ kind: 'header', label, top, height }` or `{ kind: 'tiles', label, from, to, top, height }` (items `from` up to `to`, exclusive). A header
 * starts every month (in `zone`, the visitor's by default), and a month's tiles wrap at the column count.
 */
export function layout(items, width, { locale, zone, headerHeight = 44, ...options } = {}) {
  const { columns, size, gap } = tiles(width, options.min, options.gap);
  const rows = [];
  const labels = items.map((item) => monthLabel(item.takenMs, locale, zone));
  let top = 0;
  let i = 0;
  while (i < items.length) {
    const label = labels[i];
    let end = i;
    while (end < items.length && labels[end] === label) end++;
    rows.push({ kind: 'header', label, top, height: headerHeight });
    top += headerHeight;
    for (let from = i; from < end; from += columns) {
      rows.push({ kind: 'tiles', label, from, to: Math.min(end, from + columns), top, height: size + gap });
      top += size + gap;
    }
    i = end;
  }
  return { rows, height: top, size, gap, columns };
}

/** The indexes `[first, last)` of the rows that meet the window from `scrollTop` for `viewport` pixels, with `overscan` pixels more each side. */
export function visible(rows, scrollTop, viewport, overscan = 600) {
  const a = scrollTop - overscan;
  const b = scrollTop + viewport + overscan;
  let lo = 0;
  let hi = rows.length;
  while (lo < hi) {
    const mid = (lo + hi) >> 1;
    if (rows[mid].top + rows[mid].height <= a) lo = mid + 1;
    else hi = mid;
  }
  let end = lo;
  while (end < rows.length && rows[end].top < b) end++;
  return [lo, end];
}
