// A ranged GET as section 4 allows it, and the Content-Range spellings of section 12.

import assert from 'node:assert/strict';
import { test } from 'node:test';

import { contentRangeIs, rangedGet } from '../lib/ranged.js';
import { refusal } from './helpers/helpers.mjs';

test('Content-Range: the unit in any case, ASCII spaces, digits with no leading zero, the numbers exactly as asked', () => {
  for (const ok of ['bytes 0-9/10', 'BYTES 0-9/10', 'Bytes  0-9/10', '  bytes 0-9/10  ', 'bYtEs 0-9/10']) assert.equal(contentRangeIs(ok, 0, 9, 10), true, ok);
  for (const bad of [
    '\tbytes 0-9/10', 'bytes 0-9/10\u00a0', 'bytes 00-9/10', 'bytes 0-09/10', 'bytes 0-9/010', 'bytes 0-9/*', 'bytes=0-9/10', 'bytes0-9/10', 'bytes 0-9/11',
    'bytes 1-9/10', 'bytes 0-8/10', 'bytes \uff10-9/10', 'bytes 0-9/10, bytes 0-9/10', 'octets 0-9/10', 'bytes 0 - 9/10', '', null, undefined,
  ]) {
    assert.equal(contentRangeIs(bad, 0, 9, 10), false, JSON.stringify(bad));
  }
  assert.equal(contentRangeIs('bytes 0-0/1', 0, 0, 1), true);
  assert.equal(contentRangeIs('bytes 9007199254740993-9007199254740993/9007199254740994', 9007199254740992, 9007199254740992, 9007199254740994), false);
});

/** A server answer for the request made: `status`, `range` (the Content-Range) and `body`. */
function answer(status, range, body = new Uint8Array(0)) {
  const sent = [];
  const send = async (headers) => {
    sent.push(headers);
    return new Response(status === 204 ? null : body, { status, headers: range === null ? {} : { 'content-range': range } });
  };
  return { send, sent };
}

const ten = new Uint8Array(10).map((_, i) => i);

test('a 206 with exactly the range asked and that many bytes is read, and the Range header is bytes=a-b', async () => {
  const a = answer(206, 'bytes 100-109/1000', ten);
  assert.deepEqual(await rangedGet(a.send, 100, 109, 1000), ten);
  assert.deepEqual(a.sent, [{ range: 'bytes=100-109' }]);
});

test('a 200 is never read, another range or a wrong body is a bad answer, another total is damage', async () => {
  for (const [status, range, body, why] of [
    [200, null, ten, 'bad-answer'],
    [200, 'bytes 0-9/10', ten, 'bad-answer'],
    [206, null, ten, 'bad-answer'],
    [206, 'bytes 0-9/*', ten, 'bad-answer'],
    [206, 'bytes 0-8/1000', ten, 'bad-answer'],
    [206, 'bytes 0-9/999', ten, 'damaged'],
    [206, 'bytes 0-9/0010', ten, 'damaged'],
    [206, 'bytes 0-9/1000', ten.subarray(1), 'bad-answer'],
    [206, 'bytes 0-9/1000', new Uint8Array(11), 'bad-answer'],
    [206, 'bytes 0-9/1000', new Uint8Array(100_000), 'bad-answer'],
    [416, null, new Uint8Array(0), 'damaged'],
    [404, null, new Uint8Array(0), 'missing'],
    [403, null, new Uint8Array(0), 'refused'],
    [503, null, new Uint8Array(0), 'unreachable'],
    [204, null, null, 'bad-answer'],
  ]) {
    assert.equal((await refusal(() => rangedGet(answer(status, range, body).send, 0, 9, 1000))).why, why, `${status} ${range} ${body?.length}`);
  }
});

test('a 404 that names no such bucket is told apart, and a refusal keeps its S3 code', async () => {
  const xml = (code) => new TextEncoder().encode(`<Error><Code>${code}</Code><Message>x</Message></Error>`);
  const nb = await refusal(() => rangedGet(answer(404, null, xml('NoSuchBucket')).send, 0, 9, 10));
  assert.deepEqual([nb.why, nb.detail], ['no-bucket', 'NoSuchBucket']);
  const skew = await refusal(() => rangedGet(answer(403, null, xml('RequestTimeTooSkewed')).send, 0, 9, 10));
  assert.deepEqual([skew.why, skew.detail], ['refused', 'RequestTimeTooSkewed']);
});

test('nothing is read from a 200: the whole object a server sends when it ignores Range', async () => {
  let pulls = 0;
  const body = new ReadableStream({ pull(c) { pulls++; c.enqueue(new Uint8Array(1000)); } }, { highWaterMark: 0 });
  const e = await refusal(() => rangedGet(async () => new Response(body, { status: 200 }), 0, 9, 1000));
  assert.deepEqual([e.why, pulls], ['bad-answer', 0]);
});
