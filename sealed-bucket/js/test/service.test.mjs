// The share service's public calls (tier 2): the shapes asked and answered, and the same `gone` for every 404.

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { test } from 'node:test';

import { MAX_URL_KEYS, serviceClient } from '../lib/service.js';
import { refusal } from './helpers/helpers.mjs';

const origin = 'https://viewer.invalid';
const id = randomBytes(16).toString('hex');
const oKey = () => `o/${randomBytes(32).toString('hex')}`;
const tKey = () => `t/${randomBytes(32).toString('hex')}`;
const json = (status, body) => new Response(status === 204 ? null : typeof body === 'string' ? body : JSON.stringify(body), { status });
const client = (answer) => {
  const calls = [];
  return { calls, service: serviceClient({ origin, fetch: async (url, init) => (calls.push([url, init]), answer(url, init)) }) };
};

test('info asks the viewer\'s own host, with no cookie or referrer, and gives the end and the manifest address', async () => {
  const { calls, service } = client(() => json(200, { exp: 1790000000000, manifest: 'https://b.example/x' }));
  assert.deepEqual(await service.info(id), { exp: 1790000000000, manifest: 'https://b.example/x' });
  const [url, init] = calls[0];
  assert.equal(url, `${origin}/api/shares/${id}`);
  assert.deepEqual([init.method, init.credentials, init.referrerPolicy, init.cache, init.redirect], ['GET', 'omit', 'no-referrer', 'no-store', 'error']);
  assert.equal((await client(() => json(200, { exp: 0, manifest: 'm' })).service.info(id)).exp, 0);
});

test('every 404 is the same gone, however the service says it; other failures are told apart only as unreachable or unusable', async () => {
  for (const body of [{ error: 'gone' }, { error: 'not_found' }, '', 'x', { error: 'revoked' }]) {
    assert.equal((await refusal(() => client(() => json(404, body)).service.info(id))).why, 'gone');
    assert.equal((await refusal(() => client(() => json(404, body)).service.urls(id, [oKey()]))).why, 'gone');
  }
  for (const [status, why] of [[500, 'unreachable'], [502, 'unreachable'], [503, 'unreachable'], [429, 'unreachable'], [400, 'bad-answer'], [401, 'bad-answer'], [403, 'bad-answer'], [204, 'bad-answer'], [301, 'bad-answer']]) {
    assert.equal((await refusal(() => client(() => json(status, {})).service.info(id))).why, why, String(status));
  }
  assert.equal((await refusal(() => client(() => Promise.reject(new TypeError('x'))).service.info(id))).why, 'unreachable');
});

test('an answer that is not the shape is unusable: not JSON, not an object, a field of the wrong type, a key twice', async () => {
  for (const body of ['', 'not json', '[]', '"x"', '{}', { exp: 'x', manifest: 'm' }, { exp: 1.5, manifest: 'm' }, { exp: -1, manifest: 'm' }, { exp: 1, manifest: 5 }, { exp: 1 }, { manifest: 'm' }, '{"exp":1,"exp":2,"manifest":"m"}']) {
    assert.equal((await refusal(() => client(() => json(200, body)).service.info(id))).why, 'bad-answer', JSON.stringify(body));
  }
  assert.equal((await refusal(() => client(() => json(200, 'x'.repeat(2 ** 20 + 1))).service.info(id))).why, 'too-large');
});

test('urls posts exactly the keys, at most 60 of the o/ and t/ names, and gives every one back', async () => {
  const keys = [oKey(), tKey(), oKey()];
  const { calls, service } = client((url, init) => json(200, { urls: Object.fromEntries(JSON.parse(init.body).keys.map((k) => [k, `https://b.example/${k}`])), ttl: 600 }));
  const got = await service.urls(id, keys);
  assert.deepEqual(got.urls, Object.fromEntries(keys.map((k) => [k, `https://b.example/${k}`])));
  assert.equal(got.ttl, 600);
  assert.deepEqual([calls[0][0], calls[0][1].method, calls[0][1].body], [`${origin}/api/shares/${id}/urls`, 'POST', JSON.stringify({ keys })]);
  assert.equal(calls[0][1].headers['content-type'], 'application/json');
  assert.equal(MAX_URL_KEYS, 60);
});

test('asks that the service would refuse are not sent: none, more than 60, a repeat, a name that is not an object\'s', async () => {
  const { calls, service } = client(() => json(200, { urls: {}, ttl: 1 }));
  const sixty = Array.from({ length: 60 }, oKey);
  for (const keys of [[], [...sixty, oKey()], [sixty[0], sixty[0]], ['s/' + id], ['o/abc'], [`o/${'A'.repeat(64)}`], [`x/${'a'.repeat(64)}`], [5], [`o/${'a'.repeat(64)}/`]]) {
    assert.equal((await refusal(() => service.urls(id, keys))).why, 'bad-answer', JSON.stringify(keys).slice(0, 60));
  }
  assert.equal(calls.length, 0);
  await refusal(() => service.urls(id, sixty)).catch(() => {});
  assert.equal(calls.length, 1, 'sixty is allowed');
});

test('an answer to urls that misses a key or has no life is unusable', async () => {
  const [a, b] = [oKey(), oKey()];
  for (const body of [{ urls: { [a]: 'u' }, ttl: 600 }, { urls: { [a]: 'u', [b]: 5 }, ttl: 600 }, { urls: { [a]: 'u', [b]: 'u' } }, { urls: { [a]: 'u', [b]: 'u' }, ttl: 0 }, { urls: [], ttl: 5 }, { ttl: 5 }]) {
    assert.equal((await refusal(() => client(() => json(200, body)).service.urls(id, [a, b]))).why, 'bad-answer', JSON.stringify(body).slice(0, 50));
  }
});

test('a service that never answers is given up on after the time limit, as unreachable', async () => {
  const seen = [];
  const hangs = (url, init) => new Promise((resolve, reject) => {
    seen.push(init.signal);
    init.signal?.addEventListener('abort', () => reject(init.signal.reason));
    setTimeout(() => reject(new Error('never given up on')), 500).unref();
  });
  const service = serviceClient({ origin, fetch: hangs, timeoutMs: 20 });
  assert.equal((await refusal(() => service.info(id))).why, 'unreachable');
  assert.equal((await refusal(() => service.urls(id, [oKey()]))).why, 'unreachable');
  assert.deepEqual(seen.map((x) => x?.reason?.name), ['TimeoutError', 'TimeoutError'], 'both calls carried the time limit');
});
