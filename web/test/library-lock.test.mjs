// Lock with a worker in charge (a file of its own: the worker's state is kept for the whole run of a page): a video that streams through the
// worker has an address the worker may ask the page about, and Lock makes every such address unknown at once, a read that was going included.

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { test } from 'node:test';

import { Element, all, installDom, until } from './dom-shim.mjs';
import { FakeS3 } from '../../sealed-bucket/js/test/helpers/fake-s3.mjs';
import { expected, loadBucket } from '../../sealed-bucket/js/test/helpers/helpers.mjs';

const listeners = [];
const sw = {
  controller: { postMessage() {} },
  addEventListener: (type, fn) => type === 'message' && listeners.push(fn),
  register: async () => ({ active: {} }),
};
Object.defineProperty(globalThis, 'navigator', { value: { serviceWorker: sw }, configurable: true });
const { doc } = installDom();
const { start } = await import('../viewer/app/library.js');

const ask = (message) => new Promise((resolve) => {
  const { port1, port2 } = new MessageChannel();
  port1.onmessage = (e) => { port1.close(); resolve(e.data); };
  listeners[0]({ data: message, ports: [port2] });
});

test('Lock makes the address of a video the worker could ask about unknown at once, and a read that was going stops', { timeout: 15_000 }, async () => {
  const keyId = `key${randomBytes(6).toString('hex')}`;
  const appKey = randomBytes(20).toString('base64url');
  const s3 = new FakeS3({ keyId, secret: appKey }).load(loadBucket(), 'phone/');
  globalThis.fetch = s3.fetch;
  doc.body.replaceChildren();
  const root = new Element('main');
  const win = new Element('window');
  Object.assign(win, { innerHeight: 800, innerWidth: 390, requestAnimationFrame: (fn) => queueMicrotask(fn) });
  start(root, { hostname: 'viewer.invalid', origin: 'https://viewer.invalid' }, { host: 'bucket.example.org', bucket: 'photos', prefix: 'phone/' }, win);
  const type = (name, value) => Object.assign(all(root, `library-${name}-input`)[0], { value });
  for (const [name, value] of Object.entries({ endpoint: s3.host, region: s3.region, bucket: s3.bucket, prefix: 'phone/', keyId, secret: appKey, code: expected.code })) type(name, value);
  all(root, 'library-open-btn')[0].click();
  await until(() => all(root, 'library-lock-btn').length > 0);
  const video = all(root, 'library-tile-open-btn').find((t) => t.getAttribute('aria-label') === 'Open VID_0001.mp4');
  assert.ok(video, 'the video is in the list');
  video.click();
  await until(() => all(doc.body, 'lb-video').length > 0);
  const shown = all(doc.body, 'lb-video')[0];
  assert.ok(shown, 'the video is shown');
  const token = shown.src.slice('/_m/'.length);
  assert.equal((await ask({ gcb: 'ask', token, op: 'meta' })).ok, true, 'the worker may ask while it is open');
  const read = ask({ gcb: 'ask', token, op: 'read', from: 0, to: 1_000_000 });
  all(root, 'library-lock-btn')[0].click();
  assert.deepEqual(await ask({ gcb: 'ask', token, op: 'meta' }), { unknown: true }, 'after Lock the address is unknown, at once');
  assert.deepEqual(await ask({ gcb: 'ask', token, op: 'read', from: 0, to: 9 }), { unknown: true });
  assert.deepEqual((await read).ok === true ? 'bytes' : 'refused', 'refused', 'a read that had begun does not deliver after Lock');
});
