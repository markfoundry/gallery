// The recovery code (docs/CLOUD_BACKUP.md section 2; the app's CloudCode): 32 Crockford base32 characters for the 16-byte secret
// and a 4-byte checksum, typed forgivingly. A Vault code (the same shape, its own checksum label) is told apart.

import { concat, equal, utf8 } from './bytes.js';

/** The Crockford alphabet the code is written in (no I, L, O or U). */
export const ALPHABET = '0123456789ABCDEFGHJKMNPQRSTVWXYZ';
const LENGTH = 32;

/**
 * What was typed, as the code spells it, ASCII only: a to z made upper case one by one, the separators a paste brings (space, `-`,
 * tab, `\n`, `\r`) dropped, and the look-alikes O, I and L read as 0, 1 and 1. Any other character stays, to be refused as it is.
 */
export function normalize(input) {
  let out = '';
  for (let i = 0; i < input.length; i++) {
    let c = input[i];
    if (' -\t\n\r'.includes(c)) continue;
    if (c >= 'a' && c <= 'z') c = c.toUpperCase();
    out += c === 'O' ? '0' : c === 'I' || c === 'L' ? '1' : c;
  }
  return out;
}

async function checksum(label, secret) {
  return new Uint8Array(await globalThis.crypto.subtle.digest('SHA-256', concat(utf8(label), secret))).slice(0, 4);
}

/**
 * The typed code read: `{ ok: true, secret }` (the 16 raw bytes, the HKDF input), or `{ ok: false, why }` with why `character`
 * (and `char`), `length` (and `count`), `checksum`, or `vault` (a correct Vault code, not a cloud backup's).
 */
export async function parseCode(input) {
  const clean = normalize(String(input));
  const bad = [...clean].find((c) => !ALPHABET.includes(c));
  if (bad !== undefined) return { ok: false, why: 'character', char: bad };
  if (clean.length !== LENGTH) return { ok: false, why: 'length', count: clean.length };
  const bytes = new Uint8Array(20);
  let buffer = 0;
  let bits = 0;
  let at = 0;
  for (const c of clean) {
    buffer = ((buffer << 5) | ALPHABET.indexOf(c)) & 0xfff;
    bits += 5;
    if (bits >= 8) {
      bits -= 8;
      bytes[at++] = (buffer >> bits) & 0xff;
    }
  }
  const secret = bytes.slice(0, 16);
  const check = bytes.subarray(16);
  if (equal(check, await checksum('gcb1/recovery-check', secret))) return { ok: true, secret };
  const vault = equal(check, await checksum('pv1/recovery-check', secret));
  secret.fill(0);
  return { ok: false, why: vault ? 'vault' : 'checksum' };
}
