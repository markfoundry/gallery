// Shape rules of the API contract. Pure: no clock reads, no I/O.

export const ID_RE = /^[0-9a-f]{32}$/;
export const KEY_RE = /^(s\/[0-9a-f]{32}|o\/[0-9a-f]{64}|t\/[0-9a-f]{64})$/;
export const MAX_BODY_BYTES = 256 * 1024;
export const MIN_EXP_MS = 60 * 1000;
export const MAX_EXP_MS = 10 * 365 * 24 * 3600 * 1000;
export const MAX_SHARE_KEYS = 2001;
export const MAX_URL_KEYS = 60;

/** Parses a JSON object body; null if too large, not JSON, or not an object. */
export function parseObject(body) {
  if (typeof body !== 'string' || Buffer.byteLength(body, 'utf8') > MAX_BODY_BYTES) return null;
  let value;
  try {
    value = JSON.parse(body);
  } catch {
    return null;
  }
  return value !== null && typeof value === 'object' && !Array.isArray(value) ? value : null;
}

function keyList(value, max) {
  if (!Array.isArray(value) || value.length < 1 || value.length > max) return null;
  return value.every((k) => typeof k === 'string' && KEY_RE.test(k)) ? value : null;
}

/** The body of PUT /api/shares/{id}: `{exp, keys}`, or null if anything is off. */
export function parseShare(body, shareId, nowMs) {
  const obj = parseObject(body);
  if (!obj) return null;
  const { exp } = obj;
  if (!Number.isSafeInteger(exp)) return null;
  if (exp !== 0 && (exp < nowMs + MIN_EXP_MS || exp > nowMs + MAX_EXP_MS)) return null;
  const keys = keyList(obj.keys, MAX_SHARE_KEYS);
  if (!keys || new Set(keys).size !== keys.length || !keys.includes(`s/${shareId}`)) return null;
  return { exp, keys };
}

/** The body of POST /api/shares/{id}/urls: the list of keys, or null. */
export function parseUrlKeys(body) {
  const obj = parseObject(body);
  return obj ? keyList(obj.keys, MAX_URL_KEYS) : null;
}
