// The strict JSON reader, case for case as the app's StrictJsonTest, and the values it gives.

import assert from 'node:assert/strict';
import { test } from 'node:test';

import { MAX_DEPTH, NotWhole, parseStrict } from '../viewer/lib/json.js';

const valid = (...texts) => texts.forEach((t) => assert.notEqual(parseStrict(t), null, `[${t}] is strict JSON`));
const invalid = (...texts) => texts.forEach((t) => assert.equal(parseStrict(t), null, `[${t}] is not`));

test('strict JSON of every shape is valid', () => {
  valid('{}', '[]', '{"a":1}', ' { "a" : [ 1 , 2 , { "b" : null } ] } ', '\t\r\n{"a":true,"b":false}', '0', '-0', '10', '-12', '1.5', '-0.25', '1e5', '1E+5', '1e-5', '2.5e10');
  valid('""', '"a"', '"\\" \\\\ \\/ \\b \\f \\n \\r \\t \\u0041 \\uD83D\\uDE00"', 'true', 'false', 'null', '[[[]]]', '{"a":{"b":{"c":1}}}', '{"a":1,"b":2}', '"\u00e9"');
});

test('a key twice in one object is refused, even spelled with an escape', () => {
  invalid('{"a":1,"a":2}', '{"a":1,"\\u0061":2}', '{"a":{"b":1,"b":2}}', '[{"a":1,"a":1}]');
  valid('{"a":{"a":1},"b":{"a":2}}', '[{"a":1},{"a":1}]');
});

test('numbers are written as JSON writes them, not as a lenient parser reads them', () => {
  invalid('010', '00', '-01', '0x10', '0X1F', '+1', '.5', '5.', '1.e3', '1e', '1e+', '-', '--1', '1 2', '0b1', '1_000', 'NaN', 'Infinity', '-Infinity', '01.5');
});

test('bare words, single quotes and other separators are refused', () => {
  invalid('abc', '{a:1}', '{"a":abc}', "{'a':1}", "{\"a\":'x'}", '{"a":1;"b":2}', '{"a"=1}', '{"a"=>1}', '{"a":1 "b":2}', '[1;2]', '[1 2]');
  invalid('True', 'NULL', 'tru', 'nul', '{"a":undefined}', '{"a"}', '{"a":}', '{:1}', '{1:1}', '{"a":1,}', '[1,]', '[,1]', '{,}', ',');
});

test('comments, trailing text and unfinished text are refused', () => {
  invalid('{} // c', '{} # c', '{/* c */}', '/* c */ {}', '{"a":1} x', '{}{}', '{} []', '', ' ', '{', '[', '{"a"', '{"a":', '{"a":1', '[1', '"abc', '{"a":"b}');
});

test('strings refuse bad escapes and raw control characters; a byte order mark is not JSON', () => {
  invalid('"\\q"', '"\\u12"', '"\\u12G4"', '"\\', '"a\tb"', '"a\nb"', '"\u0000"', '"\\x41"', "\"\\'\"", '"\\0"');
  invalid('\uFEFF{}', '\u00A0{}', '{}\u3000');
});

test('nesting deeper than the limit is refused, and a hostile depth does not overflow', () => {
  assert.equal(MAX_DEPTH, 16);
  valid('['.repeat(16) + ']'.repeat(16), '{"a":'.repeat(16) + '1' + '}'.repeat(16), '['.repeat(16) + '1' + ']'.repeat(16));
  invalid('['.repeat(17) + ']'.repeat(17), '{"a":'.repeat(17) + '1' + '}'.repeat(17), '['.repeat(18) + ']'.repeat(18));
  invalid('['.repeat(100_000));
});

test('objects are Maps, whole numbers BigInts, the rest NotWhole', () => {
  const { value } = parseStrict('{"s":5,"f":5.0,"e":1e2,"n":-0,"big":123456789012345678901234567890,"t":"x","__proto__":1}');
  assert.ok(value instanceof Map);
  assert.equal(value.get('s'), 5n);
  assert.equal(value.get('n'), 0n);
  assert.equal(value.get('big'), 123456789012345678901234567890n);
  assert.ok(value.get('f') instanceof NotWhole && value.get('e') instanceof NotWhole);
  assert.equal(value.get('__proto__'), 1n);
  assert.equal(parseStrict('null').value, null);
});
