// A ListObjectsV2 page read without a parser library: only the few fields used. It is tolerant (attributes, namespaces, text
// around, fields in any order) and bounded: what it does not understand is left out, never thrown, never guessed at.

const ENTITIES = { lt: '<', gt: '>', quot: '"', apos: "'", amp: '&' };

/** XML text with its five named entities and numeric references resolved in one pass (so `&amp;lt;` is `&lt;`, not `<`). */
export function unescapeXml(text) {
  return text.replace(/&(lt|gt|quot|apos|amp|#[0-9]{1,7}|#x[0-9a-fA-F]{1,6});/g, (whole, name) => {
    if (name[0] !== '#') return ENTITIES[name];
    const code = name[1] === 'x' ? parseInt(name.slice(2), 16) : parseInt(name.slice(1), 10);
    return code <= 0x10ffff && !(code >= 0xd800 && code <= 0xdfff) ? String.fromCodePoint(code) : whole;
  });
}

// Every pattern stops at the next `<` or `>`, so a hostile page costs time in proportion to its length, never its square.
const fieldPattern = (name) => new RegExp(`<${name}(?:\\s[^<>]*)?>([^<]*)</${name}\\s*>`);
const KEY = fieldPattern('Key');
const SIZE = fieldPattern('Size');
const TRUNCATED = fieldPattern('IsTruncated');
const TOKEN = fieldPattern('NextContinuationToken');
const OPEN = /<Contents(?:\s[^<>]*)?>/g;

/** The text of the first element `pattern` matches in `xml` (unescaped), or null. */
function field(xml, pattern) {
  const m = pattern.exec(xml);
  return m ? unescapeXml(m[1]) : null;
}

/**
 * One page: `{ objects: [{ key, size }], next }`. A `<Contents>` without a `<Key>` is left out; a size that is not plain digits is
 * -1 (no object of ours has it); `next` is the continuation token only when the page says it is truncated.
 */
export function parseListPage(xml) {
  const objects = [];
  // The objects are taken out first, so a field inside one is never read as the page's own.
  const outside = [];
  let at = 0;
  for (;;) {
    OPEN.lastIndex = at;
    const open = OPEN.exec(xml);
    const close = open ? xml.indexOf('</Contents', OPEN.lastIndex) : -1;
    if (close < 0) break;
    const inner = xml.slice(OPEN.lastIndex, close);
    const key = field(inner, KEY);
    const size = field(inner, SIZE)?.trim();
    if (key !== null) objects.push({ key, size: size !== undefined && /^[0-9]{1,15}$/.test(size) ? Number(size) : -1 });
    outside.push(xml.slice(at, open.index));
    const end = xml.indexOf('>', close);
    at = end < 0 ? xml.length : end + 1;
  }
  const page = outside.join('') + xml.slice(at);
  return { objects, next: field(page, TRUNCATED)?.trim() === 'true' ? field(page, TOKEN) : null };
}
