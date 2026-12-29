import crypto from 'node:crypto';

// The default import (not named ones) so a test can spy on timingSafeEqual.
const sha256 = (text) => crypto.createHash('sha256').update(text, 'utf8').digest();
const TOKEN_RE = /^Bearer ([A-Za-z0-9_-]{43})$/;
const HASH_RE = /^[0-9a-f]{64}$/;

/** Constant-time equality of two strings, through equal-length digests. */
export function sameSecret(given, expected) {
  return crypto.timingSafeEqual(sha256(typeof given === 'string' ? given : ''), sha256(expected));
}

/** True if the Authorization header carries the owner token whose SHA-256 (hex) is `expectedHex`. */
export function isOwner(authorization, expectedHex) {
  const match = TOKEN_RE.exec(typeof authorization === 'string' ? authorization : '');
  const digest = sha256(match ? match[1] : '');
  const wanted = HASH_RE.test(expectedHex) ? Buffer.from(expectedHex, 'hex') : Buffer.alloc(32);
  // Always compare, so a malformed header or a bad stored hash costs the same as a wrong token.
  return crypto.timingSafeEqual(digest, wanted) && match !== null && HASH_RE.test(expectedHex);
}
