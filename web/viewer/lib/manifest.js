// A share manifest (docs/WEB_SHARING.md section 3; the app's ShareManifest): kind 5, sealed with the link's own `S`, never with the
// master key, and its plaintext, one strict JSON object. Read as the app reads it: types never coerced, an unknown key ignored (and
// none of an index line's keys is ever read: no folder, no `p`), `sv` above 1 is a newer link, and in tier 1 every address must be the
// pinned bucket's own address of that item's own object.

import { objectLength, openSmall, KIND } from './container.js';
import { decode } from './b64.js';
import { dateOf } from './dates.js';
import { ViewerError, damaged } from './errors.js';
import { importIkm } from './hkdf.js';
import { segmentId } from './index.js';
import { parseStrict } from './json.js';
import { strictUtf8 } from './text.js';

/** The most items a link holds, and the most a manifest's plaintext is (8 MiB). */
export const MAX_ITEMS = 500;
export const MAX_MANIFEST = 8 * 2 ** 20;

/** The types the app writes, and the only ones shown inline; anything else is offered as a download (matched exactly, lower case). */
export const TYPES = Object.freeze({
  image: ['image/jpeg', 'image/png', 'image/webp', 'image/heic', 'image/heif', 'image/avif', 'image/gif'],
  video: ['video/mp4', 'video/quicktime', 'video/webm', 'video/x-matroska', 'video/3gpp'],
});

/** `'image'`, `'video'` or `'other'` for a type from a manifest: the exact strings above and nothing else (no case, no parameter, no prefix). */
export function typeClass(mime) {
  return TYPES.image.includes(mime) ? 'image' : TYPES.video.includes(mime) ? 'video' : 'other';
}

/**
 * The plaintext of the manifest `shareId` (32 lower-case hex) in `sealed`, opened with the link's `S` (32 bytes; the copy given is
 * not kept, and `s` itself is left as it was). A name, an `S`, a kind, an exponent or a chunk that is not right is `damaged`.
 */
export async function openManifest(s, shareId, sealed) {
  const id = /^[0-9a-f]{32}$/.test(shareId) ? segmentId(shareId) : null;
  if (!id || !(s instanceof Uint8Array) || s.length !== 32) throw damaged('This link is not a share.');
  if (sealed.length > objectLength(KIND.SHARE, MAX_MANIFEST)) throw new ViewerError('too-large', 'The manifest is larger than any link makes.');
  return openSmall(await importIkm(s.slice()), KIND.SHARE, id, sealed);
}

const bad = () => damaged('The link\'s list is not one this viewer can read.');
const key = (text) => {
  const raw = typeof text === 'string' ? decode(text) : null;
  if (!raw || raw.length !== 32) throw bad();
  raw.fill(0);
  return text;
};
const whole = (o, name, { min = 0n, max = BigInt(Number.MAX_SAFE_INTEGER), required = false } = {}) => {
  const v = o.get(name);
  if (v === undefined) {
    if (required) throw bad();
    return 0;
  }
  if (typeof v !== 'bigint' || v < min || v > max) throw bad();
  return Number(v);
};
/** A date as the app writes it, any Long: milliseconds when they can be shown, else `null` (not known). Not a Long at all is damage. */
const date = (o, name, required = false) => {
  const v = o.get(name);
  if (v === undefined && !required) return null;
  if (typeof v !== 'bigint' || v < -(2n ** 63n) || v >= 2n ** 63n) throw bad();
  return dateOf(v);
};
const text = (o, name, required = false) => {
  const v = o.get(name);
  if (v === undefined && !required) return undefined;
  if (typeof v !== 'string') throw bad();
  return v;
};

function itemOf(o, tier, pin) {
  if (!(o instanceof Map)) throw bad();
  const id = text(o, 'id', true);
  if (!/^[0-9a-f]{64}$/.test(id)) throw bad();
  const mime = text(o, 'm') ?? '';
  const tk = text(o, 'tk');
  if (tk !== undefined) key(tk);
  const item = {
    id,
    name: text(o, 'n', true),
    mime,
    kind: typeClass(mime),
    size: whole(o, 's', { required: true }),
    width: whole(o, 'w', { min: -(2n ** 31n), max: 2n ** 31n - 1n }),
    height: whole(o, 'h', { min: -(2n ** 31n), max: 2n ** 31n - 1n }),
    takenMs: date(o, 'dt') ?? 0,
    k: key(text(o, 'k', true)),
    tk: tk ?? null,
    urls: null,
  };
  const u = o.get('u');
  if ((u !== undefined) !== (tier === 1)) throw bad();
  if (u !== undefined) {
    if (!(u instanceof Map) || (text(u, 'th') !== undefined) !== (tk !== undefined)) throw bad();
    item.urls = { o: pin(text(u, 'o', true), `o/${id}`), th: tk === undefined ? null : pin(text(u, 'th'), `t/${id}`) };
  }
  return item;
}

/**
 * The manifest in `plain` for a link of `tier`: `{ created, end, title, items }` (`end` 0 for none and null when it is a date this page
 * cannot show, `created` and an item's `takenMs` 0 when not known; each item `{ id, name, mime, kind,
 * size, width, height, takenMs, k, tk, urls }` with `urls` `{ o, th }` pinned in tier 1 and null in tier 2). `pin(url, key)` is
 * from `makePinner`. `sv` above 1 is `newer-link`; anything else that is not exactly a manifest is `damaged`.
 */
export function parseManifest(plain, tier, pin) {
  const t = plain.length <= MAX_MANIFEST ? strictUtf8(plain) : null;
  const parsed = t === null ? null : parseStrict(t);
  const o = parsed?.value;
  if (!(o instanceof Map) || typeof o.get('sv') !== 'bigint') throw bad();
  if (o.get('sv') > 1n) throw new ViewerError('newer-link', 'This link was made by a newer version.');
  if (o.get('sv') < 1n || !Array.isArray(o.get('i')) || o.get('i').length < 1 || o.get('i').length > MAX_ITEMS) throw bad();
  const items = o.get('i').map((x) => itemOf(x, tier, pin));
  if (new Set(items.map((i) => i.id)).size !== items.length) throw bad();
  const end = o.get('e') === 0n ? 0 : date(o, 'e', true);
  return { created: date(o, 'c', true) ?? 0, end, title: text(o, 'title') ?? '', items };
}
