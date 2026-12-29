// What the worker answers (the pure part of sw.js): ranges, windows, the locked headers on every answer, and a download that fails
// part-way erroring its stream.

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { test } from 'node:test';

import { chunkSize, KIND } from '../viewer/lib/container.js';
import { askTimeout, attachment, CHUNK, lockedHeaders, mediaResponse, parseRange, READ_AHEAD, tokenOf, WINDOW } from '../viewer/lib/stream.js';

const N = 10 * 2 ** 20 + 123;
const plain = randomBytes(N);
const reads = [];
const signals = [];
const reader = (data = plain, failAt = Infinity) => async (from, to, signal) => {
  reads.push([from, to]);
  signals.push(signal);
  if (reads.length >= failAt) throw new Error('the page could not read');
  return new Uint8Array(data.subarray(from, to + 1));
};
const meta = (over = {}) => ({ size: N, mime: 'video/mp4', name: 'clip.mp4', ...over });
const ask = (over = {}) => {
  reads.length = 0;
  signals.length = 0;
  return mediaResponse({ meta: meta(over.meta), read: reader(over.data, over.failAt), ...over, meta: meta(over.meta) });
};
const bodyOf = async (r) => Buffer.from(await r.arrayBuffer());
const LOCKED = { 'content-security-policy': "default-src 'none'; sandbox", 'x-content-type-options': 'nosniff', 'cache-control': 'no-store' };
const locked = (r, what) => { for (const [k, v] of Object.entries(LOCKED)) assert.equal(r.headers.get(k), v, `${what}: ${k}`); };

test('a Range header is read exactly: one range of bytes, clamped to the end, and anything else is unsatisfiable', { timeout: 15_000 }, () => {
  const size = 1000;
  assert.equal(parseRange(null, size), null);
  assert.equal(parseRange('', size), null);
  assert.deepEqual(parseRange('bytes=0-1', size), { from: 0, to: 1 });
  assert.deepEqual(parseRange('bytes=0-', size), { from: 0, to: 999 });
  assert.deepEqual(parseRange('bytes=990-5000', size), { from: 990, to: 999 });
  assert.deepEqual(parseRange('bytes=999-999', size), { from: 999, to: 999 });
  assert.deepEqual(parseRange('bytes=-10', size), { from: 990, to: 999 });
  assert.deepEqual(parseRange('bytes=-5000', size), { from: 0, to: 999 });
  assert.deepEqual(parseRange(' bytes=5-9 ', size), { from: 5, to: 9 });
  for (const bad of ['bytes=1000-', 'bytes=1000-1005', 'bytes=5-2', 'bytes=-0', 'bytes=-', 'bytes=', 'bytes=0-1,5-6', 'items=0-1', 'Bytes=0-1', 'bytes=0-1x', 'bytes=a-b', 'bytes=0 -1', 'bytes=1e3-', 'bytes=-1-2', 'bytes=0-9999999999999999', 'bytes=99999999999999999-', 'bytes==0-1', '0-1']) {
    assert.equal(parseRange(bad, size), 'unsatisfiable', bad);
  }
  assert.equal(parseRange('bytes=0-', 0), 'unsatisfiable');
  assert.equal(parseRange('bytes=-5', 0), 'unsatisfiable');
});

test('the file name goes into Content-Disposition as RFC 6266 filename*, and a CR or LF is refused', { timeout: 15_000 }, () => {
  assert.equal(attachment('IMG_1.jpg'), "attachment; filename*=UTF-8''IMG_1.jpg");
  assert.equal(attachment('café 日本.jpg'), "attachment; filename*=UTF-8''caf%C3%A9%20%E6%97%A5%E6%9C%AC.jpg");
  assert.equal(attachment('a"b;c\\d/e\'(f)*g'), "attachment; filename*=UTF-8''a%22b%3Bc%5Cd%2Fe%27%28f%29%2Ag");
  assert.equal(attachment(''), "attachment; filename*=UTF-8''download");
  assert.equal(attachment('x\u0000y\u007f'), "attachment; filename*=UTF-8''x%00y%7F");
  for (const bad of ['a\nb', 'a\rb', 'a\r\nSet-Cookie: x=1', '\n', 'x\r', 'ok.jpg\n', '\ud800']) assert.equal(attachment(bad), null, JSON.stringify(bad));
  for (const odd of ['a b', 'a\u0085b']) assert.match(attachment(odd), /^attachment; filename\*=UTF-8''[A-Za-z0-9%._~!-]+$/);
});

test('a token is 22 to 64 characters of base64url after /_m/, and nothing else', { timeout: 15_000 }, () => {
  const t = randomBytes(16).toString('base64url');
  assert.equal(tokenOf(`/_m/${t}`), t);
  for (const bad of ['/_m/', '/_m/short', `/_m/${t}/`, `/_m/${t}/x`, `/x/${t}`, `_m/${t}`, `/_M/${t}`, `/_m/${t}.mp4`, `/_m/${t}%2f`, `/_m/${'a'.repeat(65)}`, '/', '']) assert.equal(tokenOf(bad), null, bad);
  assert.equal(tokenOf(`/_m/${'a'.repeat(64)}`), 'a'.repeat(64));
});

test('every answer carries the locked headers: the ranges, the whole file, HEAD, and each refusal', { timeout: 15_000 }, async () => {
  const cases = {
    'a window': ask({ rangeHeader: 'bytes=0-1' }), 'the whole file': ask({ meta: { size: 100 }, data: plain.subarray(0, 100) }), 'a download': ask({ download: true, rangeHeader: 'bytes=0-9' }),
    HEAD: ask({ method: 'HEAD' }), 'a range past the end': ask({ rangeHeader: `bytes=${N}-` }), 'a name with a line break': ask({ download: true, meta: { name: 'a\nb' } }),
    'a method that is not GET': ask({ method: 'POST' }), 'a page that cannot read': ask({ failAt: 1, rangeHeader: 'bytes=0-9' }), 'an empty file': ask({ meta: { size: 0 } }),
  };
  for (const [what, pending] of Object.entries(cases)) {
    const r = await pending;
    locked(r, what);
    assert.ok([200, 206, 400, 405, 416, 502].includes(r.status), `${what} ${r.status}`);
    await r.body?.cancel();
  }
  assert.deepEqual(Object.keys(lockedHeaders()).sort(), ['cache-control', 'content-security-policy', 'cross-origin-resource-policy', 'referrer-policy', 'x-content-type-options']);
});

test('windows: Safari\'s bytes=0-1 is two bytes with its own Content-Range and Content-Length, Chrome\'s bytes=0- is one bounded window', { timeout: 15_000 }, async () => {
  let r = await ask({ rangeHeader: 'bytes=0-1' });
  assert.deepEqual([r.status, r.headers.get('content-range'), r.headers.get('content-length'), r.headers.get('accept-ranges'), r.headers.get('content-type'), r.headers.get('content-disposition')], [206, `bytes 0-1/${N}`, '2', 'bytes', 'video/mp4', 'inline']);
  assert.deepEqual(await bodyOf(r), plain.subarray(0, 2));
  assert.deepEqual(reads, [[0, 1]], 'the page is asked for those two bytes and no more');

  r = await ask({ rangeHeader: 'bytes=0-' });
  assert.deepEqual([r.status, r.headers.get('content-range'), r.headers.get('content-length')], [206, `bytes 0-${WINDOW - 1}/${N}`, String(WINDOW)]);
  assert.deepEqual(await bodyOf(r), plain.subarray(0, WINDOW));

  r = await ask({ rangeHeader: 'bytes=5000000-' });
  assert.deepEqual([r.headers.get('content-range'), r.headers.get('content-length')], [`bytes 5000000-${8 * CHUNK - 1}/${N}`, String(8 * CHUNK - 5000000)], 'a window ends where a chunk ends');
  assert.deepEqual(await bodyOf(r), plain.subarray(5000000, 8 * CHUNK));
});

test('every read asked of the page lies inside one chunk: a seek costs the rest of its chunk first, then whole chunks, and no chunk is asked for twice', { timeout: 15_000 }, async () => {
  assert.equal(CHUNK, chunkSize(KIND.ORIGINAL), 'the worker\'s chunk is the container\'s');
  const seek = 5_000_000;
  const r = await ask({ rangeHeader: `bytes=${seek}-` });
  assert.deepEqual(await bodyOf(r), plain.subarray(seek, 8 * CHUNK));
  assert.deepEqual(reads[0], [seek, 5 * CHUNK - 1], 'the first read ends where its chunk ends');
  for (const [i, [a, b]] of reads.entries()) {
    assert.equal(Math.floor(a / CHUNK), Math.floor(b / CHUNK), `read ${i} stays in one chunk`);
    if (i > 0) assert.equal(a, reads[i - 1][1] + 1, 'and they follow one another');
  }
  assert.equal(new Set(reads.map(([a]) => Math.floor(a / CHUNK))).size, reads.length, 'no chunk twice');
  assert.equal(reads.at(-1)[1], 8 * CHUNK - 1);
  const small = await ask({ rangeHeader: 'bytes=100-199' });
  assert.deepEqual(await bodyOf(small), plain.subarray(100, 200));
  assert.deepEqual(reads, [[100, 199]], 'a range inside one chunk is one read of just those bytes');
});

test('a browser that seeks and then plays, asking from where each answer ended, reads every chunk once in all', { timeout: 15_000 }, async () => {
  const seek = 2_500_000;
  const chunks = [];
  let from = seek;
  let windows = 0;
  while (from < N) {
    const r = await ask({ rangeHeader: `bytes=${from}-` });
    const [a, b] = /^bytes (\d+)-(\d+)\//.exec(r.headers.get('content-range')).slice(1).map(Number);
    assert.equal(a, from);
    assert.deepEqual(await bodyOf(r), plain.subarray(a, b + 1));
    for (const [x] of reads) chunks.push(Math.floor(x / CHUNK));
    assert.ok(b - a + 1 <= WINDOW, 'a window is at most four chunks');
    from = b + 1;
    windows++;
  }
  assert.ok(windows >= 3, `${windows} windows from a seek to the end`);
  assert.equal(new Set(chunks).size, chunks.length, 'no chunk was read twice across the windows');
  assert.deepEqual([...new Set(chunks)].sort((x, y) => x - y), Array.from({ length: Math.ceil(N / CHUNK) - 2 }, (_, i) => i + 2), 'and every chunk from the seek on was read');
});

test('the answer is streamed: at most two reads are ahead of the browser, none are asked of a browser that stops, and the first bytes need only one chunk', { timeout: 15_000 }, async () => {
  const gates = [];
  let running = 0;
  let most = 0;
  const slow = (from, to) => new Promise((resolve) => {
    running++;
    most = Math.max(most, running);
    gates.push(() => { running--; resolve(new Uint8Array(plain.subarray(from, to + 1))); });
  });
  const pending = mediaResponse({ meta: meta(), download: true, read: slow });
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(gates.length, 1, 'the answer waits for one chunk only, not for a window');
  gates.shift()();
  const r = await pending;
  assert.equal(r.status, 200);
  const reader = r.body.getReader();
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(gates.length, READ_AHEAD, 'two are asked ahead of the browser, and no more');
  const first = await reader.read();
  assert.equal(first.value.length, CHUNK);
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(gates.length, READ_AHEAD, 'the browser stopped reading, so no more were asked');
  assert.equal(READ_AHEAD, 2);
  const got = [first.value.length];
  while (got.reduce((a, b) => a + b) < N) {
    while (gates.length > 0) gates.shift()();
    const next = await reader.read();
    got.push(next.value.length);
    await new Promise((resolve) => setImmediate(resolve));
    assert.ok(running <= READ_AHEAD, `${running} reads at once`);
  }
  assert.equal(most, READ_AHEAD);
  assert.equal(got.reduce((a, b) => a + b), N);
  assert.equal((await reader.read()).done, true, 'and it ends cleanly');
});

test('a browser that drops the request cancels the reads that are going: the page is told through the signal, and nothing more is asked', { timeout: 15_000 }, async () => {
  const r = await ask({ download: true });
  const reader = r.body.getReader();
  await reader.read();
  await new Promise((resolve) => setImmediate(resolve));
  const asked = reads.length;
  assert.ok(asked >= 2 && signals.every((s) => s === signals[0]) && signals[0].aborted === false);
  await reader.cancel();
  assert.equal(signals[0].aborted, true, 'every read in flight carries the one signal, now aborted');
  await new Promise((resolve) => setImmediate(resolve));
  assert.equal(reads.length, asked, 'no read after the cancel');
  // The request's own signal ends a read that is still going before the answer is made.
  const request = new AbortController();
  let seen;
  const never = (from, to, signal) => new Promise((resolve, reject) => { seen = signal; signal.addEventListener('abort', () => reject(signal.reason)); });
  const pending = mediaResponse({ meta: meta(), download: true, read: never, signal: request.signal });
  await new Promise((resolve) => setImmediate(resolve));
  request.abort(new Error('gone'));
  assert.equal((await pending).status, 502);
  assert.equal(seen.aborted, true);
});

test('the time a page is given for a read grows with the read: 15 s and a second more for every 32 KiB', { timeout: 15_000 }, () => {
  assert.deepEqual([1, 32_768, 32_769, CHUNK, 4 * CHUNK].map(askTimeout), [16_000, 16_000, 17_000, 47_000, 143_000]);
  assert.ok(askTimeout(CHUNK) > askTimeout(1000));
});

test('a window that reaches the end is cut to it (the last chunk), a suffix is the tail, one past the end is 416', { timeout: 15_000 }, async () => {
  let r = await ask({ rangeHeader: `bytes=${N - 100}-` });
  assert.deepEqual([r.status, r.headers.get('content-range'), r.headers.get('content-length')], [206, `bytes ${N - 100}-${N - 1}/${N}`, '100']);
  assert.deepEqual(await bodyOf(r), plain.subarray(N - 100));
  r = await ask({ rangeHeader: `bytes=${N - 3}-${N + 500}` });
  assert.equal(r.headers.get('content-range'), `bytes ${N - 3}-${N - 1}/${N}`);
  r = await ask({ rangeHeader: 'bytes=-7' });
  assert.deepEqual(await bodyOf(r), plain.subarray(N - 7));
  for (const h of [`bytes=${N}-`, `bytes=${N + 5}-${N + 10}`, 'bytes=9-3', 'bytes=0-1,4-5', 'pages=1-2']) {
    r = await ask({ rangeHeader: h });
    assert.deepEqual([r.status, r.headers.get('content-range')], [416, `bytes */${N}`], h);
    assert.equal(reads.length, 0, `${h} reads nothing`);
  }
  r = await ask({ rangeHeader: 'bytes=0-1' , meta: { size: 2 }, data: plain.subarray(0, 2) });
  assert.equal(r.headers.get('content-range'), 'bytes 0-1/2');
});

test('a download is the whole file, streamed in order with its Content-Length, and a range asked of it (a resume) is served to the end', { timeout: 15_000 }, async () => {
  let r = await ask({ download: true, meta: { name: 'Holiday é.mp4' } });
  assert.deepEqual([r.status, r.headers.get('content-length'), r.headers.get('content-disposition'), r.headers.has('content-range')], [200, String(N), "attachment; filename*=UTF-8''Holiday%20%C3%A9.mp4", false]);
  assert.deepEqual(await bodyOf(r), plain);
  assert.ok(reads.length >= 2 && reads.every(([from, to], i) => Math.floor(from / CHUNK) === Math.floor(to / CHUNK) && (i === 0 ? from === 0 : from === reads[i - 1][1] + 1)));
  r = await ask({ download: true, rangeHeader: 'bytes=1000-' });
  assert.deepEqual([r.status, r.headers.get('content-range'), r.headers.get('content-length')], [206, `bytes 1000-${N - 1}/${N}`, String(N - 1000)]);
  assert.deepEqual(await bodyOf(r), plain.subarray(1000));
});

test('a download that fails after it started errors its stream, delivers what came before, and never ends cleanly', { timeout: 15_000 }, async () => {
  const r = await ask({ download: true, failAt: 2 });
  assert.equal(r.status, 200);
  assert.equal(r.headers.get('content-length'), String(N), 'the length is promised, so a cut file reads as failed');
  const stream = r.body.getReader();
  const first = await stream.read();
  assert.equal(first.done, false);
  assert.equal(first.value.length, CHUNK, 'a chunk comes before the failure');
  await assert.rejects(() => stream.read(), /could not read/);
  await assert.rejects(() => stream.read(), /could not read/, 'it stays failed: it never turns into a clean end');
  // A page that answers with the wrong number of bytes is a failure too, never a shorter file.
  const short = await ask({ download: true, data: plain.subarray(0, 9 * 2 ** 20) });
  await assert.rejects(async () => bodyOf(short));
});

test('a page that cannot give the first bytes is an error answer, not an empty success', { timeout: 15_000 }, async () => {
  for (const over of [{ failAt: 1 }, { failAt: 1, download: true }, { data: Buffer.alloc(0) }]) {
    const r = await ask({ rangeHeader: over.download ? null : 'bytes=0-9', ...over });
    assert.equal(r.status, 502);
    assert.equal(r.headers.get('content-length'), null);
  }
});

test('a type outside the allow-list is only ever an attachment of application/octet-stream; an allowed one is shown inline', { timeout: 15_000 }, async () => {
  for (const mime of ['image/svg+xml', 'text/html', 'application/pdf', '', 'IMAGE/JPEG', 'image/jpeg; charset=utf-8', 'application/javascript']) {
    const r = await ask({ meta: { mime, size: 100, name: 'f.bin' }, data: plain.subarray(0, 100), rangeHeader: 'bytes=0-9' });
    assert.equal(r.headers.get('content-type'), 'application/octet-stream', mime);
    assert.equal(r.headers.get('content-disposition'), "attachment; filename*=UTF-8''f.bin", mime);
    await r.body.cancel();
  }
  for (const mime of ['image/jpeg', 'image/heic', 'video/webm', 'video/quicktime', 'video/x-matroska']) {
    const r = await ask({ meta: { mime, size: 100, name: 'f.bin' }, data: plain.subarray(0, 100), rangeHeader: 'bytes=0-9' });
    assert.deepEqual([r.headers.get('content-type'), r.headers.get('content-disposition')], [mime, 'inline']);
    await r.body.cancel();
  }
  const dl = await ask({ meta: { mime: 'image/png', size: 100, name: 'p.png' }, data: plain.subarray(0, 100), download: true });
  assert.deepEqual([dl.headers.get('content-type'), dl.headers.get('content-disposition')], ['image/png', "attachment; filename*=UTF-8''p.png"]);
  await dl.body.cancel();
});

test('HEAD asks nothing of the page and has no body; an empty file is a 200 of no bytes and a range of it is 416; other methods are 405', { timeout: 15_000 }, async () => {
  let r = await ask({ method: 'HEAD', rangeHeader: 'bytes=0-1' });
  assert.deepEqual([r.status, r.headers.get('content-length'), r.body, reads.length], [206, '2', null, 0]);
  r = await ask({ meta: { size: 0 } });
  assert.deepEqual([r.status, r.headers.get('content-length'), reads.length], [200, '0', 0]);
  r = await ask({ meta: { size: 0 }, rangeHeader: 'bytes=0-0' });
  assert.equal(r.status, 416);
  for (const method of ['POST', 'PUT', 'DELETE', 'PATCH', 'OPTIONS']) {
    r = await ask({ method });
    assert.deepEqual([r.status, r.headers.get('allow')], [405, 'GET, HEAD']);
  }
});

test('a file name with a line break is refused wherever it would be used, and an inline media answer does not need it', { timeout: 15_000 }, async () => {
  assert.equal((await ask({ download: true, meta: { name: 'a\r\nb' } })).status, 400);
  assert.equal((await ask({ meta: { name: 'a\nb', mime: 'text/html' } })).status, 400, 'forced to an attachment, so the name is used');
  const inline = await ask({ rangeHeader: 'bytes=0-1', meta: { name: 'a\nb' } });
  assert.equal(inline.status, 206);
});

test('a very long file name is no reason to refuse a video, only to refuse to name a download', { timeout: 15_000 }, async () => {
  const name = `${'x'.repeat(2000)}.mp4`;
  assert.equal(attachment(name), null);
  assert.equal(attachment('x'.repeat(1024)).startsWith('attachment;'), true);
  const inline = await ask({ rangeHeader: 'bytes=0-1', meta: { name } });
  assert.deepEqual([inline.status, inline.headers.get('content-disposition')], [206, 'inline']);
  assert.equal((await ask({ download: true, meta: { name } })).status, 400);
});
