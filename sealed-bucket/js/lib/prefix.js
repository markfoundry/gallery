// The folder prefix rule of docs/CLOUD_BACKUP.md section 1 (the app's BucketEndpoint.prefix and CloudFormat.prefixClashes).

/** Names a folder part may not be, at any depth: the repository's own (`o`, `t`, `x`, `k`, `repo.json`) and `s`, which sharing reserves. */
export const RESERVED = Object.freeze(['o', 't', 'x', 'k', 'repo.json', 's']);

// What Kotlin's trim() takes off: Unicode spaces and line and paragraph separators, ASCII white space and U+001C to U+001F (not U+FEFF).
const EDGE = /^[\t\n\v\f\r\u001c-\u001f \u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000]+|[\t\n\v\f\r\u001c-\u001f \u00a0\u1680\u2000-\u200a\u2028\u2029\u202f\u205f\u3000]+$/g;

/**
 * The prefix that goes before every key, `{ prefix }` (empty, or ending in one `/`), or `{ why }` when the typed text cannot be one:
 * `long` (over 100 characters), `character` (a control character or a backslash), `part` (an empty, `.` or `..` part) or `reserved`.
 */
export function folderPrefix(text) {
  const t = String(text).replace(EDGE, '').replace(/^\/+|\/+$/g, '');
  if (t === '') return { prefix: '' };
  if (t.length > 100) return { why: 'long' };
  if (/[\u0000-\u001f\u007f\\]/.test(t)) return { why: 'character' };
  const parts = t.split('/');
  if (parts.some((p) => p === '' || p === '.' || p === '..')) return { why: 'part' };
  if (parts.some((p) => RESERVED.includes(p))) return { why: 'reserved' };
  return { prefix: `${t}/` };
}
