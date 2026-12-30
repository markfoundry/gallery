// How a file gets to the screen or to disk: the worker when there is one (and the page answering its asks, a keep-alive every 20 s while a
// stream is open), a Blob otherwise (a photo, or up to 200 MB), and a clear refusal past that. The worker is faked; the page side is real.

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { mock, test } from 'node:test';

import { installDom, settle } from './dom-shim.mjs';
import { refusal } from '../../sealed-bucket/js/test/helpers/helpers.mjs';

const { doc } = installDom();
const fresh = (n) => import(`../viewer/app/media.js?${n}`);
const MB = 2 ** 20;
const content = (bytes) => ({ size: bytes.length, readAll: async () => bytes, readRange: async (from, length) => bytes.subarray(from, from + length) });
const item = (over = {}) => ({ id: 'a'.repeat(64), name: 'clip.mp4', mime: 'video/mp4', kind: 'video', size: 1000, ...over });

function fakeWorker({ controlled = true, registers = true, active = false } = {}) {
  const sent = [];
  const listeners = { message: [], controllerchange: [] };
  const sw = {
    controller: controlled ? { postMessage: (m) => sent.push(m) } : null,
    addEventListener: (type, fn) => listeners[type]?.push(fn),
    register: async (url, options) => (sent.push({ registered: [url, options] }), registers ? { active: active ? { postMessage: (m) => sent.push({ toWorker: m }) } : null } : Promise.reject(new Error('no'))),
  };
  Object.defineProperty(globalThis, 'navigator', { value: { serviceWorker: sw }, configurable: true });
  return { sent, listeners, sw };
}
const ask = (w, message) => new Promise((resolve) => {
  const { port1, port2 } = new MessageChannel();
  port1.onmessage = (e) => { port1.close(); resolve(e.data); };
  w.listeners.message[0]({ data: message, ports: [port2] });
});

test('a browser with no worker, one that cannot register, or one that never takes control is told so, and the page goes on without it', { timeout: 15_000 }, async () => {
  Object.defineProperty(globalThis, 'navigator', { value: {}, configurable: true });
  assert.equal(await (await fresh('none')).workerReady(), false);
  fakeWorker({ registers: false, controlled: false });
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

test('a page a worker is already active for but does not control (a hard reload) asks it to claim, waits half a second, then uses the Blob way, not four seconds', { timeout: 15_000 }, async () => {
  mock.timers.enable({ apis: ['setTimeout'] });
  try {
    let w = fakeWorker({ controlled: false, active: true });
    let waiting = (await fresh('reload-slow')).workerReady();
    await settle(3);
    assert.deepEqual(w.sent.filter((m) => m.toWorker), [{ toWorker: { gcb: 'claim' } }], 'the worker is asked to claim this page');
    mock.timers.tick(499);
    let done = false;
    waiting.then(() => (done = true));
    await settle(3);
    assert.equal(done, false);
    mock.timers.tick(1);
    assert.equal(await waiting, false, 'it did not claim: the Blob way at once');
    w = fakeWorker({ controlled: false, active: true });
    const late = await fresh('reload-late');
    waiting = late.workerReady();
    await settle(3);
    mock.timers.tick(500);
    assert.equal(await waiting, false, 'the claim did not come in time');
    w.sw.controller = {};
    assert.equal(await late.workerReady(), true, 'but when it comes later the next file streams');
    w = fakeWorker({ controlled: false, active: true });
    waiting = (await fresh('reload-claimed')).workerReady();
    await settle(3);
    w.sw.controller = {};
    w.listeners.controllerchange[0]();
    assert.equal(await waiting, true, 'it claimed: the worker is used');
    w = fakeWorker({ controlled: true, active: true });
    assert.equal(await (await fresh('reload-controlled')).workerReady(), true);
    assert.deepEqual(w.sent.filter((m) => m.toWorker), [], 'a controlled page asks for nothing');
    w = fakeWorker({ controlled: false, active: false });
    waiting = (await fresh('first-visit')).workerReady();
    await settle(3);
    assert.deepEqual(w.sent.filter((m) => m.toWorker), [], 'a first visit has no active worker to ask');
    mock.timers.tick(3999);
    done = false;
    waiting.then(() => (done = true));
    await settle(3);
    assert.equal(done, false, 'a first visit still waits for its worker');
    mock.timers.tick(1);
    assert.equal(await waiting, false);
  } finally {
    mock.timers.reset();
  }
});

test('the worker is registered as a module, and a first visit waits until it controls the page before any media address is set', { timeout: 15_000 }, async () => {
  const w = fakeWorker({ controlled: false });
  const media = await fresh('first');
  const ready = media.workerReady();
  await settle(3);
  assert.deepEqual(w.sent[0].registered, ['sw.js', { type: 'module', updateViaCache: 'none' }]);
  w.sw.controller = {};
  w.listeners.controllerchange[0]();
  assert.equal(await ready, true);
});

test('a video streams through the worker: the page answers its asks, nothing is read until asked, and a keep-alive goes every 20 seconds until it is let go', { timeout: 15_000 }, async () => {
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

test('without a worker a photo, and a video or download up to 200 MB, is a Blob; over that it says it needs a browser that can; a type not shown is download only', { timeout: 15_000 }, async () => {
  fakeWorker({ registers: false });
  const media = await fresh('blob');
  const photo = await media.show(item({ kind: 'image', mime: 'image/jpeg', size: 4 }), content(Buffer.from('abcd')), false);
  assert.deepEqual([photo.how, photo.url.startsWith('blob:')], ['blob', true]);
  photo.release();
  assert.equal((await media.show(item({ size: 200 * MB }), content(Buffer.from('x')), false)).how, 'blob');
  const big = await refusal(() => media.show(item({ size: 200 * MB + 1 }), content(Buffer.from('x')), false));
  assert.equal(big.why, 'needs-stream', 'its own sentence, which does not send the visitor to a Download that cannot work either');
  assert.equal((await media.show(item({ kind: 'other', mime: 'application/pdf' }), content(Buffer.from('x')), false)).how, 'download');
  assert.equal((await media.showAgain(item({ size: 4 }), content(Buffer.from('abcd')))).how, 'blob', 'after a hard reload bypassed the worker');
  assert.equal((await refusal(() => media.showAgain(item({ size: 900 * MB }), content(Buffer.from('x'))))).why, 'needs-stream');
});

test('saving: through the worker as a file named as it was (streamed, never held), else from a Blob, else a refusal', { timeout: 15_000 }, async () => {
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
    assert.equal((await refusal(() => media.save(item({ size: 3_000 * MB }), content(Buffer.from('x')), false))).why, 'needs-stream');
  } finally {
    mock.timers.reset();
  }
});

test('a saved file by Blob has a type the page may hold: one outside the allow-list is opaque, whatever the manifest said', { timeout: 15_000 }, async () => {
  fakeWorker({ registers: false });
  const media = await fresh('blobtype');
  const made = [];
  const real = URL.createObjectURL;
  URL.createObjectURL = (blob) => (made.push(blob.type), real(blob));
  try {
    for (const mime of ['text/html', 'image/svg+xml', 'application/pdf', '', 'IMAGE/PNG', 'image/jpeg; charset=utf-8']) await media.save(item({ mime, size: 4 }), content(Buffer.from('abcd')), false);
    await media.save(item({ mime: 'image/png', size: 4 }), content(Buffer.from('abcd')), false);
    await media.save(item({ mime: 'video/mp4', size: 4 }), content(Buffer.from('abcd')), false);
  } finally {
    URL.createObjectURL = real;
  }
  assert.deepEqual(made, ['application/octet-stream', 'application/octet-stream', 'application/octet-stream', 'application/octet-stream', 'application/octet-stream', 'application/octet-stream', 'image/png', 'video/mp4']);
});

test('Lock forgets every address the worker could be asked for, stops the keep-alive, and an old address fails at once; a download that ends frees its address and its keep-alive', { timeout: 15_000 }, async () => {
  const w = fakeWorker();
  const media = await fresh('reset');
  await media.workerReady();
  mock.timers.enable({ apis: ['setTimeout', 'setInterval'] });
  try {
    const bytes = randomBytes(5000);
    const shown = await media.show(item({ size: 5000 }), content(bytes), true);
    const token = shown.url.slice(4);
    doc.downloads.length = 0;
    await media.save(item({ size: 5000, name: 'a.mp4' }), content(bytes), true);
    const saved = doc.downloads[0].href.slice(4, 26);
    w.sent.length = 0;
    mock.timers.tick(20_000);
    assert.equal(w.sent.length, 1, 'one keep-alive for the streams that are open');
    media.reset();
    for (const t of [token, saved]) assert.deepEqual(await ask(w, { gcb: 'ask', token: t, op: 'meta' }), { unknown: true }, 'an old address is answered at once');
    w.sent.length = 0;
    mock.timers.tick(120_000);
    assert.equal(w.sent.length, 0, 'no keep-alive after Lock');
    media.reset();
    // A download is forgotten with its last read, and its keep-alive stops with it.
    doc.downloads.length = 0;
    await media.save(item({ size: 5000, name: 'b.mp4' }), content(bytes), true);
    const again = doc.downloads[0].href.slice(4, 26);
    assert.equal((await ask(w, { gcb: 'ask', token: again, op: 'read', from: 0, to: 2499 })).ok, true);
    w.sent.length = 0;
    mock.timers.tick(20_000);
    assert.equal(w.sent.length, 1, 'half of it read: still kept alive');
    assert.equal((await ask(w, { gcb: 'ask', token: again, op: 'read', from: 2500, to: 4999, done: true })).ok, true);
    assert.deepEqual(await ask(w, { gcb: 'ask', token: again, op: 'meta' }), { unknown: true });
    w.sent.length = 0;
    mock.timers.tick(60_000);
    assert.equal(w.sent.length, 0, 'the last read ended the keep-alive');
    // A download that never ends lets go of its address after six hours.
    await media.save(item({ size: 5000, name: 'c.mp4' }), content(bytes), true);
    const stuck = doc.downloads[1].href.slice(4, 26);
    mock.timers.tick(6 * 3600_000);
    assert.deepEqual(await ask(w, { gcb: 'ask', token: stuck, op: 'meta' }), { unknown: true });
  } finally {
    mock.timers.reset();
  }
});

test('controlled says whether the worker is in charge of this page right now', { timeout: 15_000 }, async () => {
  const media = await fresh('controlled');
  Object.defineProperty(globalThis, 'navigator', { value: {}, configurable: true });
  assert.equal(media.controlled(), false);
  fakeWorker({ controlled: false });
  assert.equal(media.controlled(), false);
  fakeWorker({ controlled: true });
  assert.equal(media.controlled(), true);
});
