// Strict JSON (RFC 8259 and nothing more lenient), as the app's StrictJson reads it (docs/CLOUD_BACKUP.md section 5).
// JSON.parse is strict already, but it keeps the last of a key given twice, has no depth limit and turns 3.0 into 3:
// this reader refuses the first two and keeps the difference between a whole number and any other.

/** A JSON number written with a fraction or an exponent (`5.5`, `1e2`, `3.0`): never a whole number, whatever its value. */
export class NotWhole {
  constructor(text) {
    this.text = text;
  }
}

/** Objects and arrays nested deeper than this are refused (the outermost one is level 1). */
export const MAX_DEPTH = 16;

const BAD = Symbol('bad');

/**
 * `{ value }` when `text` is strict JSON, else null. Objects are Maps (a key twice, however it was escaped, is refused), whole
 * numbers are BigInts, other numbers are NotWhole, strings, booleans and null are themselves.
 */
export function parseStrict(text) {
  const p = { s: text, i: 0 };
  try {
    space(p);
    const value = parseValue(p, 0);
    space(p);
    return p.i === text.length ? { value } : null;
  } catch (e) {
    if (e === BAD) return null;
    throw e;
  }
}

function space(p) {
  while (p.i < p.s.length && ' \t\n\r'.includes(p.s[p.i])) p.i++;
}

function peek(p) {
  if (p.i >= p.s.length) throw BAD;
  return p.s[p.i];
}

function expect(p, c) {
  if (peek(p) !== c) throw BAD;
  p.i++;
}

function parseValue(p, depth) {
  const c = peek(p);
  if (c === '{') return parseObject(p, depth + 1);
  if (c === '[') return parseArray(p, depth + 1);
  if (c === '"') return parseString(p);
  for (const [word, value] of [['true', true], ['false', false], ['null', null]]) {
    if (p.s.startsWith(word, p.i)) {
      p.i += word.length;
      return value;
    }
  }
  return parseNumber(p);
}

function parseObject(p, depth) {
  if (depth > MAX_DEPTH) throw BAD;
  expect(p, '{');
  const out = new Map();
  space(p);
  if (peek(p) === '}') {
    p.i++;
    return out;
  }
  for (;;) {
    space(p);
    if (peek(p) !== '"') throw BAD;
    const key = parseString(p);
    if (out.has(key)) throw BAD;
    space(p);
    expect(p, ':');
    space(p);
    out.set(key, parseValue(p, depth));
    space(p);
    const c = peek(p);
    p.i++;
    if (c === '}') return out;
    if (c !== ',') throw BAD;
  }
}

function parseArray(p, depth) {
  if (depth > MAX_DEPTH) throw BAD;
  expect(p, '[');
  const out = [];
  space(p);
  if (peek(p) === ']') {
    p.i++;
    return out;
  }
  for (;;) {
    space(p);
    out.push(parseValue(p, depth));
    space(p);
    const c = peek(p);
    p.i++;
    if (c === ']') return out;
    if (c !== ',') throw BAD;
  }
}

const ESCAPES = { '"': '"', '\\': '\\', '/': '/', b: '\b', f: '\f', n: '\n', r: '\r', t: '\t' };

function parseString(p) {
  expect(p, '"');
  let out = '';
  for (;;) {
    const c = peek(p);
    p.i++;
    if (c === '"') return out;
    if (c < ' ') throw BAD;
    if (c !== '\\') {
      out += c;
      continue;
    }
    const e = peek(p);
    p.i++;
    if (e in ESCAPES) {
      out += ESCAPES[e];
    } else if (e === 'u') {
      const hex = p.s.slice(p.i, p.i + 4);
      if (!/^[0-9a-fA-F]{4}$/.test(hex)) throw BAD;
      out += String.fromCharCode(parseInt(hex, 16));
      p.i += 4;
    } else {
      throw BAD;
    }
  }
}

// -?(0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)? and nothing else: no leading zero, no +, no .5, no 5., no hex.
const NUMBER = /-?(?:0|[1-9][0-9]*)(\.[0-9]+)?([eE][+-]?[0-9]+)?/y;

function parseNumber(p) {
  NUMBER.lastIndex = p.i;
  const m = NUMBER.exec(p.s);
  if (!m) throw BAD;
  p.i += m[0].length;
  return m[1] === undefined && m[2] === undefined ? BigInt(m[0]) : new NotWhole(m[0]);
}
