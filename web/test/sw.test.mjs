// The real sw.js, run under node with a fake `self` and fake pages that answer through the real page-side bridge over real
// MessageChannels: routing by token across pages, the locked answers, no cache, no network, and the idle timeout.

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';
import { mock, test } from 'node:test';
import { fileURLToPath } from 'node:url';

import { answer, makeRegistry } from '../viewer/app/bridge.js';
import { askTimeout, CHUNK } from '../viewer/lib/stream.js';

const ORIGIN = 'https://viewer.invalid';
const handlers = {};
const calls = [];
let pages = [];
globalThis.self = {
  location: { origin: ORIGIN },
  addEventListener: (type, fn) => { handlers[type] = fn; },
  skipWaiting: () => { calls.push('skipWaiting'); return Promise.resolve(); },
  clients: { claim: () => { calls.push('claim'); return Promise.resolve(); }, matchAll: async (options) => { calls.push(['matchAll', options]); return pages; } },
};
const realFetch = globalThis.fetch;
globalThis.fetch = () => { throw new Error('the worker went to the network'); };
await import('../viewer/sw.js');
globalThis.fetch = realFetch;

const plain = randomBytes(300_000);
const reads = [];
function page(registry, { slow = false } = {}) {
  return { postMessage: (message, ports) => (slow ? undefined : answer(registry, message, ports[0])) };
}
const signals = [];
function openFile(registry, over = {}, bytes = plain) {
  return registry.add({ size: bytes.length, mime: 'video/mp4', name: 'clip.mp4', ...over }, async (from, to, signal) => (reads.push([from, to]), signals.push(signal), bytes.subarray(from, to + 1)));
}
async function fetchEvent(path, { range, method = 'GET', origin = ORIGIN } = {}) {
  const request = new Request(`${origin}${path}`, { method, headers: range ? { range } : {} });
  let answered;
  handlers.fetch({ request, respondWith: (p) => { answered = p; } });
  return answered ? await answered : undefined;
}
const flush = async (n = 30) => {
  for (let i = 0; i < n; i++) await new Promise((resolve) => setImmediate(resolve));
};
const LOCK = "default-src 'none'; sandbox";

test('install takes over at once and activate claims every page, so a first visit is controlled', { timeout: 15_000 }, async () => {
  handlers.install({});
  let waited;
  handlers.activate({ waitUntil: (p) => { waited = p; } });
  await waited;
  assert.deepEqual(calls.filter((c) => typeof c === 'string'), ['skipWaiting', 'claim']);
  handlers.message({ data: { gcb: 'ping' }, waitUntil: () => assert.fail('a keep-alive does not claim') });
});

test('a page that a hard reload left uncontrolled asks to be claimed, and only that message claims', { timeout: 15_000 }, async () => {
  calls.length = 0;
  let waited;
  handlers.message({ data: { gcb: 'claim' }, waitUntil: (p) => { waited = p; } });
  await waited;
  assert.deepEqual(calls.filter((c) => typeof c === 'string'), ['claim']);
  calls.length = 0;
  for (const data of [{ gcb: 'ask' }, { claim: true }, 'claim', null, undefined]) handlers.message({ data, waitUntil: () => assert.fail('claimed') });
  assert.deepEqual(calls.filter((c) => typeof c === 'string'), []);
});

test('only /_m/ on its own origin is answered; everything else is left to the network untouched', { timeout: 15_000 }, async () => {
  for (const [path, origin] of [['/index.html'], ['/lib/share.js'], ['/api/shares/x'], ['/_x/abc'], ['/'], ['/_m'], ['/_m/abc', 'https://elsewhere.invalid']]) {
    assert.equal(await fetchEvent(path, { origin: origin ?? ORIGIN }), undefined, path);
  }
});

test('a file a page holds is answered in windows: bytes=0-1 and bytes=0-, with the page asked for exactly those bytes', { timeout: 15_000 }, async () => {
  const registry = makeRegistry();
  pages = [page(registry)];
  const token = openFile(registry);
  reads.length = 0;
  let r = await fetchEvent(`/_m/${token}`, { range: 'bytes=0-1' });
  assert.deepEqual([r.status, r.headers.get('content-range'), r.headers.get('content-length'), r.headers.get('content-security-policy'), r.headers.get('x-content-type-options')], [206, 'bytes 0-1/300000', '2', LOCK, 'nosniff']);
  assert.deepEqual(Buffer.from(await r.arrayBuffer()), plain.subarray(0, 2));
  r = await fetchEvent(`/_m/${token}`, { range: 'bytes=0-' });
  assert.deepEqual(Buffer.from(await r.arrayBuffer()), plain.subarray(0, 300_000));
  r = await fetchEvent(`/_m/${token}`, { method: 'HEAD' });
  assert.deepEqual([r.status, r.headers.get('content-length')], [200, '300000']);
  r = await fetchEvent(`/_m/${token}?dl=1`);
  assert.deepEqual([r.status, r.headers.get('content-disposition'), r.headers.get('content-length')], [200, "attachment; filename*=UTF-8''clip.mp4", '300000']);
  assert.deepEqual(Buffer.from(await r.arrayBuffer()), plain);
  assert.equal(reads.some(([a, b]) => b < a || b >= plain.length), false);
});

test('the token is looked for in every page: the one that holds it answers, whatever order the others reply in', { timeout: 15_000 }, async () => {
  const [a, b, c] = [makeRegistry(), makeRegistry(), makeRegistry()];
  const token = openFile(b);
  const late = { postMessage: (message, ports) => setTimeout(() => answer(c, message, ports[0]), 5) };
  for (const order of [[page(a), page(b), late], [late, page(a), page(b)], [page(b), late, page(a)]]) {
    pages = order;
    const r = await fetchEvent(`/_m/${token}`, { range: 'bytes=10-19' });
    assert.equal(r.status, 206);
    assert.deepEqual(Buffer.from(await r.arrayBuffer()), plain.subarray(10, 20));
  }
  assert.ok(calls.some((c) => c[0] === 'matchAll' && c[1].includeUncontrolled === true && c[1].type === 'window'), 'pages that are not yet controlled are asked too');
});

test('a token no page holds, a malformed token and no page at all are a locked 404 that reads nothing', { timeout: 15_000 }, async () => {
  const registry = makeRegistry();
  pages = [page(registry)];
  reads.length = 0;
  for (const path of [`/_m/${randomBytes(16).toString('base64url')}`, '/_m/short', '/_m/', `/_m/${'a'.repeat(30)}/x`]) {
    const r = await fetchEvent(path);
    assert.deepEqual([r.status, r.headers.get('content-security-policy'), r.headers.get('x-content-type-options'), r.headers.get('referrer-policy'), r.headers.get('cross-origin-resource-policy')], [404, LOCK, 'nosniff', 'no-referrer', 'same-origin'], path);
  }
  pages = [];
  assert.equal((await fetchEvent(`/_m/${randomBytes(16).toString('base64url')}`)).status, 404);
  assert.equal(reads.length, 0);
});

test('a page that cannot read gives a locked 502, not a short or empty file; a reply that is not bytes is the same', { timeout: 15_000 }, async () => {
  const registry = makeRegistry();
  const token = registry.add({ size: 1000, mime: 'video/mp4', name: 'v.mp4' }, async () => { throw new Error('a name: secret.mp4'); });
  pages = [page(registry)];
  const r = await fetchEvent(`/_m/${token}`, { range: 'bytes=0-9' });
  assert.deepEqual([r.status, r.headers.get('content-security-policy')], [502, LOCK]);
  assert.equal(await r.text(), '', 'what failed is not said');
  const liar = { postMessage: (message, ports) => { ports[0].postMessage(message.op === 'meta' ? { ok: true, meta: { size: 10, mime: 'video/mp4', name: 'x' } } : { ok: true, bytes: 'not a buffer' }); } };
  pages = [liar];
  assert.equal((await fetchEvent(`/_m/${'b'.repeat(22)}`, { range: 'bytes=0-1' })).status, 502);
  const oddMeta = { postMessage: (message, ports) => ports[0].postMessage({ ok: true, meta: { size: -1, mime: 'video/mp4', name: 'x' } }) };
  pages = [oddMeta];
  assert.equal((await fetchEvent(`/_m/${'b'.repeat(22)}`)).status, 502);
});

test('a page that never answers is given up on after the timeout, and its answer would be a locked 404', { timeout: 15_000 }, async () => {
  mock.timers.enable({ apis: ['setTimeout'] });
  try {
    pages = [page(makeRegistry(), { slow: true })];
    const pending = fetchEvent(`/_m/${'c'.repeat(22)}`);
    await new Promise((resolve) => setImmediate(resolve));
    mock.timers.tick(14_999);
    await new Promise((resolve) => setImmediate(resolve));
    mock.timers.tick(1);
    assert.equal((await pending).status, 404);
  } finally {
    mock.timers.reset();
  }
});

test('a page that says what a file is and then does not answer a read is given as long as the read is big, then it is a 502', { timeout: 15_000 }, async () => {
  mock.timers.enable({ apis: ['setTimeout'] });
  try {
    const registry = makeRegistry();
    const token = openFile(registry);
    pages = [{ postMessage: (message, ports) => (message.op === 'meta' ? answer(registry, message, ports[0]) : undefined) }];
    let settled = false;
    const pending = fetchEvent(`/_m/${token}`, { range: 'bytes=0-' }).then((r) => ((settled = true), r));
    await flush();
    mock.timers.tick(askTimeout(plain.length) - 1);
    await flush();
    assert.equal(settled, false, 'a read of this size is still being waited for a moment before its time');
    mock.timers.tick(1);
    assert.equal((await pending).status, 502);
    assert.ok(askTimeout(plain.length) > 15_000 && askTimeout(plain.length) < askTimeout(CHUNK), 'the time is the size\'s, not a flat one');
  } finally {
    mock.timers.reset();
  }
});

test('a request the browser drops tells the page to stop: the reads still going are aborted there', { timeout: 15_000 }, async () => {
  const registry = makeRegistry();
  const big = randomBytes(3 * CHUNK + 5);
  pages = [page(registry)];
  const stopped = [];
  // The first chunk comes at once; the others are slow, and end only by being aborted.
  const token = registry.add({ size: big.length, mime: 'video/mp4', name: 'clip.mp4' }, (from, to, signal) => (from < CHUNK
    ? Promise.resolve(big.subarray(from, to + 1))
    : new Promise((resolve, reject) => signal.addEventListener('abort', () => (stopped.push(from), reject(new Error('stopped')))))));
  const r = await fetchEvent(`/_m/${token}?dl=1`);
  const reader = r.body.getReader();
  await reader.read();
  await flush();
  assert.deepEqual(stopped, [], 'the reads ahead are waiting');
  await reader.cancel();
  await flush();
  assert.deepEqual(stopped, [CHUNK, 2 * CHUNK], 'both reads that were ahead were told to stop');
});

test('the last read of a download lets the page forget the file; a cut-off download and a media window that reaches the end do not', { timeout: 15_000 }, async () => {
  const registry = makeRegistry();
  const big = randomBytes(3 * CHUNK + 5);
  pages = [page(registry)];
  const token = openFile(registry, {}, big);
  let r = await fetchEvent(`/_m/${token}?dl=1`);
  const reader = r.body.getReader();
  await reader.read();
  await reader.cancel();
  await flush();
  assert.ok(registry.get(token), 'a download that was cut off can be asked for again');
  r = await fetchEvent(`/_m/${token}`, { range: `bytes=${big.length - 10}-` });
  assert.equal(Buffer.from(await r.arrayBuffer()).length, 10);
  assert.ok(registry.get(token), 'a media window that reaches the end does not make the page forget the file');
  r = await fetchEvent(`/_m/${token}?dl=1`);
  assert.deepEqual(Buffer.from(await r.arrayBuffer()), big);
  assert.equal(registry.get(token), undefined, 'the whole download came through: the page forgot the file');
});

test('the worker\'s source never touches a cache or the network, loads nothing but the response builder, and has no eval', { timeout: 15_000 }, () => {
  const source = readFileSync(fileURLToPath(new URL('../viewer/sw.js', import.meta.url)), 'utf8');
  const code = source.split('\n').filter((l) => !/^\s*\/\//.test(l)).join('\n');
  assert.doesNotMatch(code, /\bcaches\b|\bfetch\(|importScripts|\beval\b|new Function|XMLHttpRequest|indexedDB|localStorage|WebSocket/);
  assert.deepEqual([...code.matchAll(/^import .* from '([^']+)';$/gm)].map((m) => m[1]), ['./lib/stream.js']);
});
