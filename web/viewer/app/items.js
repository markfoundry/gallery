// The list the library shows: one item per entry, in the order the index gives, except that a file whose date cannot be shown (a camera's
// nanoseconds, a date before 1970) is listed with the files that have no date, at the end, so the months stay in one run each.

import { dateOf } from '../lib/dates.js';
import { typeClass } from '../lib/manifest.js';

/** The items of `entries` (from the library) for the list: `{ id, name, mime, kind, size, width, height, takenMs, hasThumb, private }`; `takenMs` is 0 when not known. */
export function itemsOf(entries) {
  const items = entries.map((e) => ({
    id: e.id, name: e.name, mime: e.mime, kind: typeClass(e.mime), size: e.size, width: e.width, height: e.height,
    takenMs: dateOf(e.takenMs) ?? 0, hasThumb: e.thumbnail, private: e.privateFolder,
  }));
  // A stable sort: the files with a date keep their order, then the files without one, as they came.
  return items.map((item, n) => [item, n]).sort(([a, i], [b, j]) => (a.takenMs === 0) - (b.takenMs === 0) || i - j).map(([item]) => item);
}
