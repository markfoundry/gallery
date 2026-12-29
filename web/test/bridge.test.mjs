// The page's side of the worker's asks, on real MessageChannels: what is answered, what is refused without a reason, a read that throws
// answered at once, a cancel from the worker aborting the read, a read that ends a download, and a reset that forgets everything.

import assert from 'node:assert/strict';
import { test } from 'node:test';

import { answer, makeRegistry } from '../viewer/app/bridge.js';

/** One ask on a new channel: gives `{ reply, port }` with the reply as a promise and the worker's end of the channel. */
function ask(registry, message) {
  const { port1, port2 } = new MessageChannel();
  const reply = new Promise((resolve) => {
    port1.onmessage = (event) => {
      port1.close();
      resolve(event.data);
    };
  });
  answer(registry, message, port2);
  return { reply, port: port1 };
}
const meta = { size: 100, mime: 'video/mp4', name: 'v.mp4' };
const flush = async () => {
  for (let i = 0; i < 20; i++) await new Promise((resolve) => setImmediate(resolve));
};

test('a known token answers its meta and a range as a copy; an unknown one says so; a bad ask or a message that is not an ask is refused or ignored', { timeout: 15_000 }, async () => {
  const registry = makeRegistry();
  const bytes = new Uint8Array([1, 2, 3, 4, 5, 6, 7, 8, 9, 10]);
  const token = registry.add({ ...meta, size: 10 }, async (from, to) => bytes.subarray(from, to + 1));
  assert.deepEqual(await ask(registry, { gcb: 'ask', token, op: 'meta' }).reply, { ok: true, meta: { ...meta, size: 10 } });
  const got = await ask(registry, { gcb: 'ask', token, op: 'read', from: 2, to: 4 }).reply;
  assert.deepEqual([...new Uint8Array(got.bytes)], [3, 4, 5]);
  assert.deepEqual(bytes, new Uint8Array([1, 2, 3, 4, 5, 6, 7, 8, 9, 10]), 'the page\'s own bytes were not detached');
  assert.deepEqual(await ask(registry, { gcb: 'ask', token: 'y'.repeat(22), op: 'meta' }).reply, { unknown: true });
  for (const bad of [{ op: 'read', from: 0, to: 10 }, { op: 'read', from: -1, to: 2 }, { op: 'read', from: 3, to: 2 }, { op: 'read', from: 0.5, to: 2 }, { op: 'write' }]) {
    assert.deepEqual(await ask(registry, { gcb: 'ask', token, ...bad }).reply, { ok: false }, JSON.stringify(bad));
  }
  const { port1, port2 } = new MessageChannel();
  answer(registry, { gcb: 'tell', token, op: 'meta' }, port2);
  answer(registry, null, port2);
  answer(registry, { gcb: 'ask', token: 5, op: 'meta' }, port2);
  port1.close();
});

test('a read that throws before it returns anything, or rejects, is answered at once as a failed read, saying nothing of why', { timeout: 15_000 }, async () => {
  const registry = makeRegistry();
  const sync = registry.add(meta, () => { throw new Error('a name: secret.mp4'); });
  const later = registry.add(meta, () => Promise.reject(new Error('a name: secret.mp4')));
  for (const token of [sync, later]) assert.deepEqual(await ask(registry, { gcb: 'ask', token, op: 'read', from: 0, to: 9 }).reply, { ok: false });
});

test('a cancel from the worker aborts the read that is going, and only that one', { timeout: 15_000 }, async () => {
  const registry = makeRegistry();
  const seen = [];
  const token = registry.add(meta, (from, to, signal) => new Promise((resolve, reject) => {
    seen.push(signal);
    signal.addEventListener('abort', () => reject(new Error('stopped')));
  }));
  const one = ask(registry, { gcb: 'ask', token, op: 'read', from: 0, to: 9 });
  const two = ask(registry, { gcb: 'ask', token, op: 'read', from: 10, to: 19 });
  await flush();
  assert.deepEqual(seen.map((s) => s.aborted), [false, false]);
  one.port.postMessage({ cancel: true });
  one.port.postMessage({ cancel: 'yes' });
  assert.deepEqual(await one.reply, { ok: false });
  assert.deepEqual(seen.map((s) => s.aborted), [true, false], 'the other read goes on');
  two.port.postMessage({ cancel: true });
  assert.deepEqual(await two.reply, { ok: false });
});

test('a read asked as the last of a download is answered and then the file is forgotten; one that fails is not', { timeout: 15_000 }, async () => {
  const registry = makeRegistry();
  let dropped = 0;
  const token = registry.add({ ...meta, size: 10 }, async (from, to) => new Uint8Array(to - from + 1), () => dropped++);
  assert.equal((await ask(registry, { gcb: 'ask', token, op: 'read', from: 0, to: 4 }).reply).ok, true);
  assert.deepEqual([registry.size, dropped], [1, 0], 'a read that is not the last leaves it');
  assert.equal((await ask(registry, { gcb: 'ask', token, op: 'read', from: 5, to: 9, done: true }).reply).ok, true);
  assert.deepEqual([registry.size, dropped], [0, 1]);
  assert.deepEqual(await ask(registry, { gcb: 'ask', token, op: 'meta' }).reply, { unknown: true });
  const failing = registry.add({ ...meta, size: 10 }, async () => { throw new Error('x'); });
  assert.deepEqual(await ask(registry, { gcb: 'ask', token: failing, op: 'read', from: 0, to: 9, done: true }).reply, { ok: false });
  assert.equal(registry.size, 1, 'a failed last read does not make the page forget a file that was not delivered');
});

test('reset forgets every token (each told once), aborts the reads going, and every later ask is answered at once as unknown', { timeout: 15_000 }, async () => {
  const registry = makeRegistry();
  const drops = [];
  let signal;
  const slow = registry.add(meta, (from, to, s) => new Promise((resolve, reject) => { signal = s; s.addEventListener('abort', () => reject(s.reason)); }), () => drops.push('slow'));
  const idle = registry.add(meta, async () => new Uint8Array(1), () => drops.push('idle'));
  const going = ask(registry, { gcb: 'ask', token: slow, op: 'read', from: 0, to: 9 });
  await flush();
  registry.drop(slow);
  assert.deepEqual(drops, ['slow']);
  registry.drop(slow);
  assert.deepEqual(drops, ['slow'], 'a token is dropped once');
  const again = registry.add(meta, async () => new Uint8Array(1), () => drops.push('again'));
  registry.reset();
  assert.deepEqual(drops.sort(), ['again', 'idle', 'slow']);
  assert.equal(registry.size, 0);
  assert.equal(signal.aborted, true, 'the read that was going was stopped');
  assert.deepEqual(await going.reply, { ok: false });
  for (const token of [slow, idle, again]) assert.deepEqual(await ask(registry, { gcb: 'ask', token, op: 'meta' }).reply, { unknown: true }, 'a token from before is refused at once');
  const fresh = registry.add(meta, async () => new Uint8Array(1));
  assert.equal((await ask(registry, { gcb: 'ask', token: fresh, op: 'meta' }).reply).ok, true, 'and the registry still works after');
});
