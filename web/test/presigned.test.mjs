// The presigned reader: the exact 206 rules, renewal before an address ends, a network error near the end read as the end, and `gone`
// where nothing can be renewed. The clock is the world's (tests never read the real one: the fixtures' addresses are dated).

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { test } from 'node:test';

import { ViewerError } from '../viewer/lib/errors.js';
import { amzDateMs, presignedObject, RENEW_MARGIN_MS, urlEnd } from '../viewer/lib/presigned.js';
import { refusal } from './helpers.mjs';
import { AT, makeWorld } from './share-kit.mjs';

const payload = randomBytes(2 * 2 ** 20 + 777);
const world = (over = {}) => makeWorld({ items: [{ name: 'a.bin', mime: 'video/mp4', bytes: payload, thumb: null }], ...over });
const key = (w) => `o/${w.made[0].id}`;
const objectOf = (w, getUrl, extra = {}) => presignedObject({ getUrl, fetch: w.fetch, now: w.now, ...extra });
const size = (w) => w.s3.objects.get(`${w.prefix}${key(w)}`).length;

test('amzDateMs reads yyyyMMddTHHmmssZ only, and urlEnd is the address\'s own date plus its own life', () => {
  assert.equal(amzDateMs('20261229T103000Z'), AT);
  for (const bad of ['', '20261229', '2026-12-29T10:30:00Z', '20261329T103000Z', '20260230T103000Z', '20261229T253000Z', '20261229T103000', '20261229t103000Z', ' 20261229T103000Z']) assert.equal(amzDateMs(bad), null, bad);
  const w = world({ expires: 1234 });
  assert.equal(urlEnd(w.signed(key(w))), AT + 1234_000);
  for (const bad of ['', 'nope', 'https://h/x', 'https://h/x?X-Amz-Date=20261229T103000Z', 'https://h/x?X-Amz-Expires=5', 'https://h/x?X-Amz-Date=20261229T103000Z&X-Amz-Expires=-5', 'https://h/x?X-Amz-Date=20261229T103000Z&X-Amz-Expires=1e3']) assert.equal(urlEnd(bad), null, bad);
});

test('a ranged read is a 206 with exactly the range asked, carries no key, cookie or referrer, and the reader\'s length is the one it was given', async () => {
  const w = world();
  const reader = objectOf(w, async () => w.made[0].urls ?? w.signed(key(w))).reader(size(w));
  const a = 2088 + 2 ** 20 + 16 - 5;
  const got = await reader.readRange(a, 100);
  assert.equal(got.length, 100);
  assert.deepEqual(w.s3.requests.map((r) => [r.range, r.status]), [[`bytes=${a}-${a + 99}`, 206]]);
  assert.deepEqual([w.s3.badSignatures, w.s3.problems], [0, []]);
  assert.equal(reader.size, size(w));
  for (const [offset, length] of [[-1, 5], [0, 0], [size(w) - 4, 5], [1.5, 2], [Number.MAX_SAFE_INTEGER, 2]]) assert.equal((await refusal(() => reader.readRange(offset, length))).why, 'bad-answer');
  assert.equal(w.s3.requests.length, 1, 'a range outside the object asks nothing');
});

test('a server that ignores the range, says another total or another status is refused as the core refuses it', async () => {
  for (const [fault, why] of [[{ kind: 'ignore-range' }, 'bad-answer'], [{ kind: 'wrong-total' }, 'damaged'], [{ kind: 'status', status: 503 }, 'unreachable'], [{ kind: 'forbidden' }, 'refused']]) {
    const w = world();
    w.s3.fault = fault;
    assert.equal((await refusal(() => objectOf(w, async () => w.signed(key(w))).reader(size(w)).readRange(0, 24))).why, why, fault.kind);
  }
});

test('an address near its end is renewed before the request, and the old one is never sent', async () => {
  const w = world({ expires: 600 });
  const old = w.signed(key(w), AT, 600);
  const asked = [];
  const getUrl = async (fresh) => (asked.push(fresh), fresh ? w.signed(key(w), w.clock.ms, 600) : old);
  const reader = objectOf(w, getUrl).reader(size(w));
  await reader.readRange(0, 24);
  assert.deepEqual(asked, [false], 'far from the end: no renewal');
  w.clock.ms = AT + 600_000 - RENEW_MARGIN_MS + 1;
  await reader.readRange(0, 24);
  assert.deepEqual(asked, [false, false, true]);
  assert.equal(w.s3.requests.length, 2);
  assert.equal(w.s3.requests.every((r) => r.status === 206), true);
});

test('far from the end a network error is unreachable and renews nothing; near the end the old address is not even sent', async () => {
  const far = world({ expires: 3600 });
  const farUrl = far.signed(key(far), AT, 3600);
  let renewed = 0;
  const down = presignedObject({ getUrl: async (fresh) => (fresh ? (renewed++, farUrl) : farUrl), fetch: () => Promise.reject(new TypeError('Failed to fetch')), now: far.now }).reader(size(far));
  assert.equal((await refusal(() => down.readRange(0, 24))).why, 'unreachable');
  assert.equal(renewed, 0);

  const w = world({ expires: 600 });
  const old = w.signed(key(w), AT, 600);
  w.clock.ms = AT + 590_000;
  const sent = [];
  const reader = presignedObject({ getUrl: async (fresh) => (fresh ? w.signed(key(w), w.clock.ms, 600) : old), fetch: (url, init) => (sent.push(url), url === old ? Promise.reject(new TypeError('x')) : w.fetch(url, init)), now: w.now }).reader(size(w));
  assert.equal((await reader.readRange(0, 24)).length, 24);
  assert.equal(sent.includes(old), false);
});

test('a request that fails near the end is read as the end: one new address is asked for and the read is tried once more', async () => {
  const w = world({ expires: 600 });
  const old = w.signed(key(w), AT, 600);
  w.clock.ms = AT + 540_000 + 1;
  // Renewing in advance fails (the service is slow), so the old address is sent and breaks; the second ask works.
  let asks = 0;
  const getUrl = async (renew) => {
    if (!renew) return old;
    if (++asks === 1) throw new ViewerError('unreachable', 'x');
    return w.signed(key(w), w.clock.ms, 600);
  };
  const sent = [];
  const reader = presignedObject({ getUrl, fetch: (url, init) => (sent.push(url), url === old ? Promise.reject(new TypeError('x')) : w.fetch(url, init)), now: w.now }).reader(size(w));
  assert.equal((await reader.readRange(0, 24)).length, 24);
  assert.deepEqual([asks, sent.length, sent[0] === old], [2, 2, true]);
  // Twice is not a loop: a second break after the new address is unreachable.
  w.clock.ms = AT + 541_000;
  asks = 0;
  const always = presignedObject({ getUrl, fetch: () => Promise.reject(new TypeError('x')), now: w.now }).reader(size(w));
  assert.equal((await refusal(() => always.readRange(0, 24))).why, 'unreachable');
  assert.ok(asks <= 2);
});

const noRenewal = (url) => async (fresh) => {
  if (fresh) throw new ViewerError('gone', 'This link has ended or was cancelled.');
  return url;
};

test('where no address can be renewed (tier 1) the end is `gone`: before it a request still goes, after it none does', async () => {
  const w = world({ expires: 600 });
  const url = w.signed(key(w), AT, 600);
  const reader = objectOf(w, noRenewal(url)).reader(size(w));
  w.clock.ms = AT + 570_000;
  assert.equal((await reader.readRange(0, 24)).length, 24, 'within the last minute but still valid: the download goes on');
  w.clock.ms = AT + 601_000;
  const asked = w.s3.requests.length;
  assert.equal((await refusal(() => reader.readRange(0, 24))).why, 'gone');
  assert.equal(w.s3.requests.length, asked, 'past the end: nothing is sent');
});

test('a 403 after the address ended is the end; a 403 before it is a refusal', async () => {
  const w = world({ expires: 600 });
  const url = w.signed(key(w), AT, 600);
  // The bucket's clock is ahead of the viewer's: the address has ended there, not here.
  w.s3.now = () => AT + 700_000;
  w.clock.ms = AT + 10_000;
  const e = await refusal(() => objectOf(w, async () => url).reader(size(w)).readRange(0, 24));
  assert.equal(e.why, 'refused');
  w.clock.ms = AT + 650_000;
  w.s3.now = () => AT + 700_000;
  assert.equal((await refusal(() => objectOf(w, noRenewal(url)).reader(size(w)).readRange(0, 24))).why, 'gone');
});

test('a whole object is read to a cap; one that is not there is null; a refusal is a refusal', async () => {
  const w = world();
  const url = w.signed(`o/${w.made[0].id}`);
  const o = objectOf(w, async () => url);
  assert.equal((await o.get(size(w))).length, size(w));
  assert.equal((await refusal(() => o.get(100))).why, 'too-large');
  const missing = objectOf(w, async () => w.signed(`o/${randomBytes(32).toString('hex')}`));
  assert.equal(await missing.get(1000), null);
  const other = world();
  assert.equal((await refusal(() => objectOf(w, async () => other.signed(key(other))).get(1000))).why, 'refused', 'a signature the bucket does not know');
});
