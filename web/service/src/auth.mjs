import crypto from 'node:crypto';

// The default import (not named ones) so a test can spy on timingSafeEqual.
const sha256 = (text) => crypto.createHash('sha256').update(text, 'utf8').digest();
const TOKEN_RE = /^[A-Za-z0-9_-]{43}$/;
const HASH_RE = /^[0-9a-f]{64}$/;

/** Constant-time equality of two strings, through equal-length digests. */
export function sameSecret(given, expected) {
  return crypto.timingSafeEqual(sha256(typeof given === 'string' ? given : ''), sha256(expected));
}

/** True if the X-Gallery-Owner header is the owner token whose SHA-256 (hex of the token text) is `expectedHex`. */
export function isOwner(headerValue, expectedHex) {
  const well = typeof headerValue === 'string' && TOKEN_RE.test(headerValue);
  const digest = sha256(well ? headerValue : '');
  const wanted = HASH_RE.test(expectedHex) ? Buffer.from(expectedHex, 'hex') : Buffer.alloc(32);
  // Always compare, so a malformed header or a bad stored hash costs the same as a wrong token.
  return crypto.timingSafeEqual(digest, wanted) && well && HASH_RE.test(expectedHex);
}
