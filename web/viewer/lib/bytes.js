// Byte helpers shared by the modules. No DOM and no Node API: this runs in a page, a service worker and node.

const encoder = new TextEncoder();

/** The UTF-8 bytes of a string. */
export const utf8 = (text) => encoder.encode(text);

/** One Uint8Array holding the parts in order. */
export function concat(...parts) {
  const out = new Uint8Array(parts.reduce((n, p) => n + p.length, 0));
  let at = 0;
  for (const p of parts) {
    out.set(p, at);
    at += p.length;
  }
  return out;
}

/** Whether two byte arrays hold the same bytes (not constant time: nothing secret is compared with it). */
export function equal(a, b) {
  if (a.length !== b.length) return false;
  for (let i = 0; i < a.length; i++) if (a[i] !== b[i]) return false;
  return true;
}
