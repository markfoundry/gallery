// Just enough XML for S3 answers: the text of named elements and the blocks of a repeated one. Nothing read here is printed
// except an error code that passes a strict shape.

const decode = (s) => s.replace(/&lt;/g, '<').replace(/&gt;/g, '>').replace(/&quot;/g, '"').replace(/&apos;/g, "'").replace(/&amp;/g, '&');

/** The raw inner text of every `<tag>` element (no attributes), in order. */
export const blocks = (xml, tag) => [...String(xml).matchAll(new RegExp(`<${tag}>([\\s\\S]*?)</${tag}>`, 'g'))].map((m) => m[1]);

/** The decoded text of the first `<tag>` element, or null. */
export const first = (xml, tag) => {
  const b = blocks(xml, tag)[0];
  return b === undefined ? null : decode(b);
};

/** The `<Code>` of an error answer when it is a plain word, `unreadable` when it is something else, or null when there is none. */
export function errorCode(body) {
  const c = first(body, 'Code');
  if (c === null) return null;
  return /^[A-Za-z][A-Za-z0-9.]{0,63}$/.test(c) ? c : 'unreadable';
}
