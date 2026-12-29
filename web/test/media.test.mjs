// How a file gets to the screen or to disk: the worker when there is one (and the page answering its asks, a keep-alive every 20 s while a
// stream is open), a Blob otherwise (a photo, or up to 200 MB), and a clear refusal past that. The worker is faked; the page side is real.

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { mock, test } from 'node:test';

import { installDom, settle } from './dom-shim.mjs';
import { refusal } from './helpers.mjs';

const { doc } = installDom();
const fresh = (n) => import(`../viewer/app/media.js?${n}`);
const MB = 2 ** 20;
const content = (bytes) => ({ size: bytes.length, readAll: async () => bytes, readRange: async (from, length) => bytes.subarray(from, from + length) });
const item = (over = {}) => ({ id: 'a'.repeat(64), name: 'clip.mp4', mime: 'video/mp4', kind: 'video', size: 1000, ...over });

function fakeWorker({ controlled = true, registers = true } = {}) {
  const sent = [];
  const listeners = { message: [], controllerchange: [] };
  const sw = {
    controller: controlled ? { postMessage: (m) => sent.push(m) } : null,
    addEventListener: (type, fn) => listeners[type]?.push(fn),
    register: async (url, options) => (sent.push({ registered: [url, options] }), registers ? {} : Promise.reject(new Error('no'))),
  };
  Object.defineProperty(globalThis, 'navigator', { value: { serviceWorker: sw }, configurable: true });
  return { sent, listeners, sw };
}
const ask = (w, message) => new Promise((resolve) => {
  const { port1, port2 } = new MessageChannel();
  port1.onmessage = (e) => { port1.close(); resolve(e.data); };
  w.listeners.message[0]({ data: message, ports: [port2] });
});

test('a browser with no worker, one that cannot register, or one that never takes control is told so, and the page goes on without it', async () => {
  Object.defineProperty(globalThis, 'navigator', { value: {}, configurable: true });
  assert.equal(await (await fresh('none')).workerReady(), false);
  fakeWorker({ registers: false });
  assert.equal(await (await fresh('refused')).workerReady(), false);
  mock.timers.enable({ apis: ['setTimeout'] });
  try {
    fakeWorker({ controlled: false });
    const waiting = (await fresh('late')).workerReady();
    await settle(3);
    mock.timers.tick(4000);
    assert.equal(await waiting, false, 'not controlled after four seconds: the Blob way');
  } finally {
    mock.timers.reset();
  }
});

test('the worker is registered as a module, and a first visit waits until it controls the page before any media address is set', async () => {
  const w = fakeWorker({ controlled: false });
  const media = await fresh('first');
  const ready = media.workerReady();
  await settle(3);
  assert.deepEqual(w.sent[0].registered, ['sw.js', { type: 'module', updateViaCache: 'none' }]);
  w.sw.controller = {};
  w.listeners.controllerchange[0]();
  assert.equal(await ready, true);
});

test('a video streams through the worker: the page answers its asks, nothing is read until asked, and a keep-alive goes every 20 seconds until it is let go', async () => {
  const w = fakeWorker();
  const media = await fresh('stream');
  assert.equal(await media.workerReady(), true);
  const bytes = randomBytes(5000);
  mock.timers.enable({ apis: ['setInterval'] });
  try {
    const shown = await media.show(item({ size: 5000 }), content(bytes), true);
    assert.deepEqual([shown.how, shown.url.startsWith('/_m/')], ['worker', true]);
    const token = shown.url.slice(4);
    assert.deepEqual(await ask(w, { gcb: 'ask', token, op: 'meta' }), { ok: true, meta: { size: 5000, mime: 'video/mp4', name: 'clip.mp4' } });
    const got = await ask(w, { gcb: 'ask', token, op: 'read', from: 10, to: 19 });
    assert.deepEqual(Buffer.from(got.bytes), bytes.subarray(10, 20));
    assert.deepEqual(await ask(w, { gcb: 'ask', token: 'x'.repeat(22), op: 'meta' }), { unknown: true });
    assert.deepEqual(await ask(w, { gcb: 'ask', token, op: 'read', from: 10, to: 5000 }), { ok: false }, 'past the end is no read');
    w.sent.length = 0;
    mock.timers.tick(19_999);
    assert.equal(w.sent.length, 0);
    mock.timers.tick(1);
    mock.timers.tick(20_000);
    assert.deepEqual(w.sent, [{ gcb: 'ping' }, { gcb: 'ping' }]);
    shown.release();
    assert.deepEqual(await ask(w, { gcb: 'ask', token, op: 'meta' }), { unknown: true }, 'let go: the token is gone');
    w.sent.length = 0;
    mock.timers.tick(60_000);
    assert.equal(w.sent.length, 0, 'no stream open, no keep-alive');
  } finally {
    mock.timers.reset();
  }
});

test('without a worker a photo, and a video or download up to 200 MB, is a Blob; over that it says it needs a browser that can; a type not shown is download only', async () => {
  fakeWorker({ registers: false });
  const media = await fresh('blob');
  const photo = await media.show(item({ kind: 'image', mime: 'image/jpeg', size: 4 }), content(Buffer.from('abcd')), false);
  assert.deepEqual([photo.how, photo.url.startsWith('blob:')], ['blob', true]);
  photo.release();
  assert.equal((await media.show(item({ size: 200 * MB }), content(Buffer.from('x')), false)).how, 'blob');
  const big = await refusal(() => media.show(item({ size: 200 * MB + 1 }), content(Buffer.from('x')), false));
  assert.equal(big.why, 'too-large');
  assert.equal((await media.show(item({ kind: 'other', mime: 'application/pdf' }), content(Buffer.from('x')), false)).how, 'download');
  assert.equal((await media.showAgain(item({ size: 4 }), content(Buffer.from('abcd')))).how, 'blob', 'after a hard reload bypassed the worker');
  assert.equal((await refusal(() => media.showAgain(item({ size: 900 * MB }), content(Buffer.from('x'))))).why, 'too-large');
});

test('saving: through the worker as a file named as it was (streamed, never held), else from a Blob, else a refusal', async () => {
  doc.downloads.length = 0;
  const w = fakeWorker();
  const media = await fresh('save');
  await media.workerReady();
  mock.timers.enable({ apis: ['setTimeout', 'setInterval'] });
  try {
    await media.save(item({ name: 'Holiday é.mp4', size: 3_000 * MB }), content(Buffer.from('x')), true);
    assert.match(doc.downloads[0].href, /^\/_m\/[A-Za-z0-9_-]{22}\?dl=1$/);
    assert.equal(doc.downloads[0].download, 'Holiday é.mp4');
    assert.equal(doc.body.children.length, 0, 'the link is not left in the page');
    const token = doc.downloads[0].href.slice(4, 26);
    assert.equal((await ask(w, { gcb: 'ask', token, op: 'meta' })).ok, true);
    await media.save(item({ name: 'a.png', size: 5 }), content(Buffer.from('12345')), false);
    assert.deepEqual([doc.downloads[1].download, doc.downloads[1].href.startsWith('blob:')], ['a.png', true]);
    assert.equal((await refusal(() => media.save(item({ size: 3_000 * MB }), content(Buffer.from('x')), false))).why, 'too-large');
  } finally {
    mock.timers.reset();
  }
});
