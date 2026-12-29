// A share link's fragment (docs/WEB_SHARING.md section 3): `1.<S>.<shareId>.<manifest address>` or `2.<S>.<shareId>`, read exactly
// as the app's ShareLink.parse reads it and nothing more leniently. It only parses: whether the address is this viewer's is `pin.js`.

import { decode } from './b64.js';
import { ViewerError } from './errors.js';
import { strictUtf8 } from './text.js';

/** The longest fragment read: a presigned address is about 500 characters, so 8,192 leaves room and refuses a flood. */
const MAX_FRAGMENT = 8192;
const MAX_ADDRESS = 4096;

const bad = () => new ViewerError('link', 'This link is not complete.');

/**
 * The link in `fragment` (the text after `#`, a leading `#` is dropped): `{ tier, s, id, manifestUrl }` with `s` the link's 32 bytes,
 * `id` 32 lower-case hex and `manifestUrl` the presigned address (tier 1 only, else null). No fragment at all is `no-link` (the page
 * took the link out of the address on purpose, so a reload has none). Anything else is a `link` error: a tier
 * other than `1` or `2`, a wrong count of parts, `S` that is not canonical base64url of 32 bytes, an id that is not 32 lower-case hex,
 * an address that is not canonical base64url of strict UTF-8 or does not end with `/s/<its own id>`, or a text with a space in it.
 */
export function parseLink(fragment) {
  let text = typeof fragment === 'string' ? fragment : '';
  if (text.startsWith('#')) text = text.slice(1);
  if (text.length === 0) throw new ViewerError('no-link', 'There is no link in the address.');
  if (text.length > MAX_FRAGMENT) throw bad();
  const parts = text.split('.');
  const tier = parts[0] === '1' ? 1 : parts[0] === '2' ? 2 : 0;
  if (tier === 0 || parts.length !== (tier === 1 ? 4 : 3)) throw bad();
  const s = decode(parts[1]);
  if (!s || s.length !== 32 || !/^[0-9a-f]{32}$/.test(parts[2])) throw bad();
  if (tier === 2) return { tier, s, id: parts[2], manifestUrl: null };
  const raw = decode(parts[3]);
  const manifestUrl = raw && raw.length > 0 && raw.length <= MAX_ADDRESS ? strictUtf8(raw) : null;
  if (manifestUrl === null || /[\u0000- \u007f]/.test(manifestUrl)) throw bad();
  // A slip in the id is a link that is not complete, not an address for another viewer.
  if (!manifestUrl.split('?')[0].endsWith(`/s/${parts[2]}`)) throw bad();
  return { tier, s, id: parts[2], manifestUrl };
}
