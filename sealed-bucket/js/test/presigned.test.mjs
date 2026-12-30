// The presigned reader: the exact 206 rules; the visitor's clock never stops a request; a refusal is the end of an address (tier 2 renews once and
// tries again, tier 1 says gone); a request with no answer is the end only near it (tier 2: the service's own ttl on a monotonic timer; tier 1: the
// link's own end); cancellation and time limits. The clock is the world's: the fixtures' addresses are dated.

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { test } from 'node:test';

import { ViewerError } from '../lib/errors.js';
import { amzDateMs, presignedObject, RENEW_MARGIN_MS, urlEnd } from '../lib/presigned.js';
import { refusal } from './helpers/helpers.mjs';
import { AT, makeWorld } from './helpers/share-kit.mjs';

const payload = randomBytes(2 * 2 ** 20 + 777);
const world = (over = {}) => makeWorld({ items: [{ name: 'a.bin', mime: 'video/mp4', bytes: payload, thumb: null }], ...over });
const key = (w) => `o/${w.made[0].id}`;
const entry = (url, expires = null) => ({ url, expires });
const fixed = (url) => async () => entry(url);
/** The getUrl of an address that cannot be renewed (tier 1). */
const noRenewal = (url) => async (fresh) => {
  if (fresh) throw new ViewerError('gone', 'This link has ended or was cancelled.');
  return entry(url);
};
const objectOf = (w, getUrl, extra = {}) => presignedObject({ getUrl, fetch: w.fetch, now: w.now, tick: () => w.clock.ms, ...extra });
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
  const reader = objectOf(w, fixed(w.signed(key(w)))).reader(size(w));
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
  for (const [fault, why] of [[{ kind: 'ignore-range' }, 'bad-answer'], [{ kind: 'wrong-total' }, 'damaged'], [{ kind: 'status', status: 503 }, 'unreachable'], [{ kind: 'forbidden' }, 'gone']]) {
    const w = world();
    w.s3.fault = fault;
    assert.equal((await refusal(() => objectOf(w, fixed(w.signed(key(w)))).reader(size(w)).readRange(0, 24))).why, why, fault.kind);
  }
});

test('the visitor\'s clock never stops a request: far ahead of the address\'s end the bucket is still asked, and a clock far behind is not believed either', async () => {
  const w = world({ expires: 600 });
  const url = w.signed(key(w), AT, 600);
  const reader = objectOf(w, noRenewal(url)).reader(size(w));
  w.clock.ms = AT + 40_000_000;
  w.s3.now = () => AT + 100_000;
  assert.equal((await reader.readRange(0, 24)).length, 24, 'the bucket says the address is good, so it is');
  assert.equal(w.s3.requests.length, 1);
  w.clock.ms = AT - 40_000_000;
  assert.equal((await reader.readRange(0, 24)).length, 24);
  w.s3.now = () => AT + 700_000;
  assert.equal((await refusal(() => reader.readRange(0, 24))).why, 'gone', 'only the bucket\'s own refusal ends it');
  assert.equal(w.s3.requests.length, 3);
});

test('tier 2: an address near the end of the service\'s ttl (a monotonic timer, not the date) is renewed before the request, and the old one is never sent', async () => {
  const w = world({ expires: 600 });
  const old = w.signed(key(w), AT, 600);
  const asked = [];
  const sent = [];
  const getUrl = async (fresh) => (asked.push(fresh), fresh ? entry(w.signed(key(w), w.clock.ms, 600), w.clock.ms + 600_000) : entry(old, AT + 1000 + 600_000));
  const reader = presignedObject({ getUrl, fetch: (url, init) => (sent.push(url), w.fetch(url, init)), now: () => 0, tick: () => w.clock.ms }).reader(size(w));
  await reader.readRange(0, 24);
  assert.deepEqual(asked, [false], 'far from the end: no renewal');
  w.clock.ms = AT + 1000 + 600_000 - RENEW_MARGIN_MS + 1;
  await reader.readRange(0, 24);
  assert.deepEqual(asked, [false, false, true]);
  assert.equal(sent.filter((u) => u === old).length, 1);
  assert.equal(w.s3.requests.every((r) => r.status === 206), true);
  // The date means nothing to it: a visitor's clock a day off changes no renewal.
  const skew = presignedObject({ getUrl: async (fresh) => (asked.push(`skew ${fresh}`), entry(old, w.clock.ms + 600_000)), fetch: w.fetch, now: () => AT + 86_400_000 * 3, tick: () => w.clock.ms }).reader(size(w));
  await skew.readRange(0, 24);
  assert.equal(asked.some((a) => a === 'skew true'), false);
});

test('a refused answer renews once and tries again (tier 2); a second refusal is gone; 401 is a refusal too', async () => {
  const w = world({ expires: 600 });
  let renewals = 0;
  const getUrl = async (fresh) => (fresh && renewals++, entry(w.signed(key(w), w.clock.ms, 600), w.clock.ms + 600_000));
  let n = 0;
  w.s3.fault = { kind: 'forbidden', when: () => n++ === 0 };
  const reader = objectOf(w, getUrl).reader(size(w));
  assert.equal((await reader.readRange(0, 24)).length, 24);
  assert.deepEqual([renewals, w.s3.requests.map((r) => r.status)], [1, [403, 206]]);
  w.s3.fault = { kind: 'forbidden' };
  renewals = 0;
  assert.equal((await refusal(() => reader.readRange(0, 24))).why, 'gone');
  assert.equal(renewals, 1, 'once, not in a loop');
  w.s3.fault = { kind: 'status', status: 401 };
  assert.equal((await refusal(() => objectOf(w, fixed(w.signed(key(w)))).reader(size(w)).readRange(0, 24))).why, 'gone');
});

test('a request with no answer is the end only near it: far away it is unreachable, near the ttl (tier 2) it renews once and retries', async () => {
  const w = world({ expires: 3600 });
  const url = w.signed(key(w), AT, 3600);
  let renewed = 0;
  const down = presignedObject({ getUrl: async (fresh) => (fresh && renewed++, entry(url, w.clock.ms + 3_600_000)), fetch: () => Promise.reject(new TypeError('Failed to fetch')), now: w.now, tick: () => w.clock.ms }).reader(size(w));
  assert.equal((await refusal(() => down.readRange(0, 24))).why, 'unreachable');
  assert.equal(renewed, 0, 'an offline visitor is not told the link ended');

  const old = w.signed(key(w), AT, 600);
  const sent = [];
  let asks = 0;
  w.clock.ms = AT + 540_000 + 1;
  // Renewing in advance fails (the service is slow), so the old address is sent and breaks; the second ask works.
  const getUrl = async (fresh) => {
    if (!fresh) return entry(old, AT + 600_000);
    if (++asks === 1) throw new ViewerError('unreachable', 'x');
    return entry(w.signed(key(w), w.clock.ms, 600), w.clock.ms + 600_000);
  };
  const reader = presignedObject({ getUrl, fetch: (u, init) => (sent.push(u), u === old ? Promise.reject(new TypeError('x')) : w.fetch(u, init)), now: w.now, tick: () => w.clock.ms }).reader(size(w));
  assert.equal((await reader.readRange(0, 24)).length, 24);
  assert.deepEqual([asks, sent.length, sent[0] === old], [2, 2, true]);
  w.clock.ms = AT + 541_000;
  asks = 0;
  const always = presignedObject({ getUrl, fetch: () => Promise.reject(new TypeError('x')), now: w.now, tick: () => w.clock.ms }).reader(size(w));
  assert.equal((await refusal(() => always.readRange(0, 24))).why, 'unreachable');
  assert.ok(asks <= 2);
});

test('tier 1: a refusal is gone whatever the clock says; a request with no answer is gone only once the link\'s own end has passed, else unreachable', async () => {
  const w = world({ expires: 600 });
  const url = w.signed(key(w), AT, 600);
  const broken = (clock) => presignedObject({ getUrl: noRenewal(url), fetch: () => Promise.reject(new TypeError('Failed to fetch')), now: () => clock, tick: () => 0 }).reader(size(w));
  assert.equal((await refusal(() => broken(AT + 100_000).readRange(0, 24))).why, 'unreachable', 'before the end: not the end');
  assert.equal((await refusal(() => broken(AT + 599_999).readRange(0, 24))).why, 'unreachable');
  assert.equal((await refusal(() => broken(AT + 600_000).readRange(0, 24))).why, 'gone', 'the link\'s own end has passed');
  assert.equal((await refusal(() => broken(AT + 9_000_000).readRange(0, 24))).why, 'gone');
  w.s3.now = () => AT + 700_000;
  w.clock.ms = AT + 10;
  assert.equal((await refusal(() => objectOf(w, noRenewal(url)).reader(size(w)).readRange(0, 24))).why, 'gone', 'a refusal ends it even when the visitor\'s clock says otherwise');
});

test('a bucket that is not there and a missing object are told apart; a whole object is read to a cap, with a time limit', async () => {
  const w = world();
  const o = objectOf(w, fixed(w.signed(`o/${w.made[0].id}`)));
  assert.equal((await o.get(size(w))).length, size(w));
  assert.equal((await refusal(() => o.get(100))).why, 'too-large');
  assert.equal(await objectOf(w, fixed(w.signed(`o/${randomBytes(32).toString('hex')}`))).get(1000), null);
  const other = world();
  assert.equal((await refusal(() => objectOf(w, fixed(other.signed(key(other)))).get(1000))).why, 'gone', 'a signature the bucket does not know is a refusal, so the end');
  const nobucket = new Response('<Error><Code>NoSuchBucket</Code></Error>', { status: 404 });
  assert.equal((await refusal(() => presignedObject({ getUrl: fixed('https://h.example/x'), fetch: async () => nobucket }).get(10))).why, 'gone');
  const seen = [];
  const hangs = (url, init) => new Promise((resolve, reject) => {
    seen.push(init.signal);
    init.signal?.addEventListener('abort', () => reject(init.signal.reason));
    setTimeout(() => reject(new Error('never given up on')), 500).unref();
  });
  assert.equal((await refusal(() => presignedObject({ getUrl: fixed('https://h.example/x'), fetch: hangs, now: () => 0 }).get(10, 20))).why, 'unreachable', 'a service that hangs is given up on');
  assert.equal(seen[0]?.reason?.name, 'TimeoutError', 'by the time limit the request carried');
});

test('a read that is cancelled stops at once with its own reason, is not reported as unreachable, and the signal reaches the request', async () => {
  const w = world();
  const seen = [];
  const hangs = (url, init) => new Promise((resolve, reject) => { seen.push(init.signal); init.signal.addEventListener('abort', () => reject(init.signal.reason)); });
  const reader = presignedObject({ getUrl: fixed(w.signed(key(w))), fetch: hangs, now: w.now }).reader(size(w));
  const controller = new AbortController();
  const pending = reader.readRange(0, 24, controller.signal);
  await new Promise((resolve) => setImmediate(resolve));
  controller.abort(new DOMException('stop', 'AbortError'));
  const e = await pending.then(() => null, (x) => x);
  assert.equal(e.name, 'AbortError');
  assert.equal(seen[0], controller.signal);
});
