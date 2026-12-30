// How a path and a query are written in an address that is signed: every byte but `A-Za-z0-9-._~` is `%XX` (and `/` is kept in a path).
// The pin compares addresses this way and the signed client sends them this way, so they live apart from the signing itself.

import { utf8 } from './bytes.js';

function encode(text, keepSlash) {
  let out = '';
  for (const b of utf8(text)) {
    const c = String.fromCharCode(b);
    out += /[A-Za-z0-9\-._~]/.test(c) || (keepSlash && c === '/') ? c : '%' + b.toString(16).toUpperCase().padStart(2, '0');
  }
  return out;
}

/** The path as it is sent and signed: every byte but `A-Za-z0-9-._~` and `/` is `%XX`. */
export const encodePath = (path) => encode(path, true);

/** One name or value of a query: as `encodePath`, and `/` is encoded too. */
export const encodeQueryPart = (text) => encode(text, false);
