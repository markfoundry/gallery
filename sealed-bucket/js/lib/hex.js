// Lower-case hex, the only spelling the format uses for ids and segment names.

const DIGITS = '0123456789abcdef';

/** The bytes as lower-case hex. */
export function toHex(bytes) {
  let out = '';
  for (const b of bytes) out += DIGITS[b >> 4] + DIGITS[b & 15];
  return out;
}

/** The bytes of `text`, or null when it is not an even number of lower-case hex characters (upper case is refused, as the format never writes it). */
export function fromHex(text) {
  if (typeof text !== 'string' || text.length % 2 !== 0 || !/^[0-9a-f]*$/.test(text)) return null;
  const out = new Uint8Array(text.length / 2);
  for (let i = 0; i < out.length; i++) out[i] = parseInt(text.slice(2 * i, 2 * i + 2), 16);
  return out;
}
