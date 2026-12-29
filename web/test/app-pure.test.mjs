// The pure parts of the screens: words and formats, the plans for showing and saving, the six-at-a-time loader, and the virtual list's
// arithmetic (thousands of items must cost what a screen shows). Every `why` the reader can throw has words.

import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

import { itemsOf } from '../viewer/app/items.js';
import { CANCELLED, makeLoader } from '../viewer/app/loader.js';
import { makeThumbs } from '../viewer/app/thumbs.js';
import { BLOB_LIMIT, needsWorker, planAfterFailure, planDownload, planView } from '../viewer/app/plan.js';
import { layout, tiles, visible } from '../viewer/app/vlist.js';
import { countWords, describeEnd, formatSize, GONE, KNOWN, monthLabel, say } from '../viewer/app/words.js';

const lib = fileURLToPath(new URL('../viewer/lib/', import.meta.url));
const app = fileURLToPath(new URL('../viewer/app/', import.meta.url));

test('every why the reader can throw has plain words, and no sentence is technical, capitalised wrongly or uses a dash', () => {
  const whys = new Set();
  for (const f of [...readdirSync(lib).map((n) => lib + n), ...readdirSync(app).map((n) => app + n)]) {
    const text = readFileSync(f, 'utf8');
    for (const [, why] of text.matchAll(/new ViewerError\('([a-z-]+)'/g)) whys.add(why);
    if (/\bdamaged\(/.test(text)) whys.add('damaged');
  }
  assert.ok(whys.size >= 15, [...whys].join());
  for (const why of whys) assert.ok(KNOWN.includes(why), `${why} has no words`);
  for (const why of KNOWN) {
    const sentence = say({ why });
    assert.match(sentence, /^[A-Z][^]*[.]$/, why);
    assert.doesNotMatch(sentence, /[–—]|colour|\bNothing\b|exception|stack|undefined|null|HTTP|CORS|403|404|\bkey\b|token/i, `${why}: ${sentence}`);
  }
  assert.equal(say({ why: 'gone' }), 'This link has ended or was cancelled.');
  assert.equal(GONE, say({ why: 'gone' }));
  assert.match(say(new TypeError('x')), /^Something went wrong/);
  for (const detail of ['character', 'length', 'checksum', 'vault']) assert.match(say({ why: 'code', detail }), /recovery code|code/);
  assert.notEqual(say({ why: 'code', detail: 'vault' }), say({ why: 'code', detail: 'length' }));
});

test('sizes, counts and the end of a link read as people read them, in the visitor\'s own time zone', () => {
  assert.deepEqual([0, 640, 999, 1000, 12_400, 2_411_724, 1_500_000_000, 123_456_789].map(formatSize), ['0 B', '640 B', '999 B', '1 KB', '12.4 KB', '2.4 MB', '1.5 GB', '123 MB']);
  assert.deepEqual([1, 2, 0].map(countWords), ['1 file', '2 files', '0 files']);
  const end = Date.UTC(2026, 11, 31, 10, 30);
  assert.match(describeEnd(end, 'en-GB', 'Asia/Kolkata'), /^Works until .*31 Dec 2026.*16:00/);
  assert.match(describeEnd(end, 'en-GB', 'UTC'), /10:30/);
  assert.notEqual(describeEnd(end, 'en-GB', 'UTC'), describeEnd(end, 'en-GB', 'America/New_York'));
  assert.equal(describeEnd(0, 'en-GB', 'UTC'), 'This link does not end.');
  assert.equal(monthLabel(0, 'en-GB', 'UTC'), 'No date');
  assert.equal(monthLabel(Date.UTC(2026, 11, 31, 23, 30), 'en-GB', 'UTC'), 'December 2026');
  assert.equal(monthLabel(Date.UTC(2026, 11, 31, 23, 30), 'en-GB', 'Asia/Kolkata'), 'January 2027');
});

test('a date that cannot be shown reads as no date: words, the list and its layout never throw, and such files sit with the undated at the end', () => {
  for (const odd of [-5, 1.7e18, 8.64e15 + 2, 2 ** 60, 1.5, NaN, Infinity, 10n ** 18n, '5', null, undefined]) {
    assert.equal(monthLabel(odd, 'en-GB', 'UTC'), 'No date', String(odd));
    assert.equal(describeEnd(odd, 'en-GB', 'UTC'), 'It is not known when this link ends.', String(odd));
  }
  assert.equal(describeEnd(null, 'en-GB', 'UTC'), 'It is not known when this link ends.');
  assert.match(monthLabel(8.64e15, 'en-GB', 'UTC'), /\d{4}$/, 'the last date a JavaScript date holds is a date');
  const at = (day) => Date.UTC(2026, 11, day);
  const entries = [
    { id: 'a', takenMs: at(20), mime: 'image/jpeg' }, { id: 'b', takenMs: 10n ** 18n, mime: 'image/jpeg' }, { id: 'c', takenMs: at(10), mime: 'video/mp4' },
    { id: 'd', takenMs: -7, mime: 'image/png' }, { id: 'e', takenMs: 0, mime: 'application/pdf' }, { id: 'f', takenMs: 9_007_199_254_740_993n, mime: 'image/jpeg' },
  ];
  const items = itemsOf(entries);
  assert.deepEqual(items.map((i) => i.id), ['a', 'c', 'b', 'd', 'e', 'f'], 'dated first in the order given, then the undated in the order given');
  assert.deepEqual(items.map((i) => i.takenMs), [at(20), at(10), 0, 0, 0, 0]);
  assert.deepEqual(items.map((i) => i.kind), ['image', 'video', 'image', 'image', 'other', 'image']);
  const labels = layout(items, 360, { locale: 'en-GB', zone: 'UTC' }).rows.filter((r) => r.kind === 'header').map((r) => r.label);
  assert.deepEqual(labels, ['December 2026', 'No date'], 'one run of undated files, not one per file');
});

test('only a video, or a photo past the Blob limit, ever waits for the worker; a file that is not shown here does not', () => {
  assert.deepEqual([{ kind: 'image', size: 5 }, { kind: 'image', size: BLOB_LIMIT }, { kind: 'image', size: BLOB_LIMIT + 1 }, { kind: 'video', size: 5 }, { kind: 'other', size: 5 * BLOB_LIMIT }].map(needsWorker), [false, false, true, true, false]);
});

test('showing and saving: a photo is a Blob, a video streams or (up to 200 MB) is a Blob, a type not allowed is download only', () => {
  const MB = 2 ** 20;
  assert.equal(BLOB_LIMIT, 200 * MB);
  for (const worker of [true, false]) {
    assert.equal(planView({ kind: 'image', size: 5 * MB, worker }), 'blob');
    assert.equal(planView({ kind: 'other', size: 5, worker }), 'download');
  }
  assert.equal(planView({ kind: 'video', size: 900 * MB, worker: true }), 'worker');
  assert.equal(planView({ kind: 'video', size: 900 * MB, worker: false }), 'too-big');
  assert.equal(planView({ kind: 'video', size: 200 * MB, worker: false }), 'blob');
  assert.equal(planView({ kind: 'video', size: 200 * MB + 1, worker: false }), 'too-big');
  assert.equal(planView({ kind: 'image', size: 300 * MB, worker: true }), 'worker');
  assert.equal(planView({ kind: 'image', size: 300 * MB, worker: false }), 'too-big');
  assert.equal(planDownload({ size: 3000 * MB, worker: true }), 'worker');
  assert.equal(planDownload({ size: 100 * MB, worker: false }), 'blob');
  assert.equal(planDownload({ size: 3000 * MB, worker: false }), 'too-big');
  assert.equal(planAfterFailure({ size: 50 * MB }), 'blob');
  assert.equal(planAfterFailure({ size: 500 * MB }), 'too-big');
});

const wait = () => new Promise((resolve) => setImmediate(resolve));

test('the loader runs six at a time, oldest first, and takes back what has not started', async () => {
  const loader = makeLoader(6);
  let running = 0;
  let most = 0;
  const gates = [];
  const started = [];
  const task = (n) => () => new Promise((resolve) => {
    started.push(n);
    running++;
    most = Math.max(most, running);
    gates.push(() => { running--; resolve(n); });
  });
  const jobs = Array.from({ length: 20 }, (_, n) => loader.enqueue(task(n)));
  assert.deepEqual([started.length, loader.state.waiting], [6, 14]);
  jobs[10].cancel();
  jobs[11].cancel();
  assert.equal(await jobs[10].done, CANCELLED);
  assert.equal(loader.state.waiting, 12, 'cancelled before it started: out of the queue');
  gates.splice(0).forEach((open) => open());
  await wait();
  assert.deepEqual(started.slice(6, 12), [6, 7, 8, 9, 12, 13], 'the two taken back never start');
  while (loader.state.running + loader.state.waiting > 0) {
    gates.splice(0).forEach((open) => open());
    await wait();
  }
  assert.equal(most, 6);
  assert.equal(await jobs[3].done, 3);
  assert.equal(started.includes(10) || started.includes(11), false);
});

test('a task that is running when it is cancelled finishes, but its result is never handed on; an error goes to the one who asked', async () => {
  const loader = makeLoader(1);
  let open;
  const running = loader.enqueue(() => new Promise((resolve) => { open = () => resolve('late'); }));
  running.cancel();
  open();
  assert.equal(await running.done, CANCELLED);
  const failing = loader.enqueue(async () => { throw new Error('no'); });
  await assert.rejects(() => failing.done, /no/);
  const gone = loader.enqueue(async () => { throw new Error('no'); });
  gone.cancel();
  assert.equal(await gone.done, CANCELLED, 'a cancelled task\'s error is nobody\'s');
  assert.equal(await loader.enqueue(async () => 'after').done, 'after', 'a failure does not stop the queue');
  gone.cancel();
});

test('clear takes back what has not started, and a thumbnail that arrives afterwards leaves no address behind', async () => {
  const loader = makeLoader(1);
  let open;
  const running = loader.enqueue(() => new Promise((resolve) => { open = () => resolve('late'); }));
  const waiting = loader.enqueue(async () => 'never');
  loader.clear();
  assert.equal(await waiting.done, CANCELLED);
  open();
  assert.equal(await running.done, 'late', 'a running task finishes; whoever holds it was told by the caller');
  const made = [];
  const revoked = [];
  const real = [URL.createObjectURL, URL.revokeObjectURL];
  URL.createObjectURL = (blob) => (made.push(blob), `blob:x${made.length}`);
  URL.revokeObjectURL = (url) => revoked.push(url);
  try {
    let arrive;
    const thumbs = makeThumbs(() => new Promise((resolve) => { arrive = () => resolve(Buffer.from('jpeg')); }), { limit: 1 });
    const inFlight = thumbs.load('a');
    const queued = thumbs.load('b');
    await wait();
    thumbs.clear();
    arrive();
    assert.equal(await inFlight.done, CANCELLED);
    assert.equal(await queued.done, CANCELLED);
    assert.equal(made.length, 0, 'no object URL was made after Lock');
    assert.equal(await thumbs.load('c').done, CANCELLED, 'and none is made for a late request');
    assert.equal(thumbs.peek('a'), undefined);
  } finally {
    [URL.createObjectURL, URL.revokeObjectURL] = real;
  }
});

const item = (n) => ({ takenMs: Date.UTC(2026, 11, 1) - n * 3_600_000 });

test('the virtual list: tiles fill the width, months get headers, and what is on screen is found by search', () => {
  assert.deepEqual(tiles(360), { columns: 3, size: (360 - 8) / 3, gap: 4 });
  assert.equal(tiles(50).columns, 1);
  assert.equal(tiles(1200).columns, 10);
  const items = [...Array.from({ length: 5 }, (_, n) => ({ takenMs: Date.UTC(2026, 11, 20 - n) })), { takenMs: Date.UTC(2026, 10, 3) }, { takenMs: 0 }];
  const l = layout(items, 360, { locale: 'en-GB', zone: 'UTC' });
  assert.deepEqual(l.rows.map((r) => (r.kind === 'header' ? r.label : [r.from, r.to])), ['December 2026', [0, 3], [3, 5], 'November 2026', [5, 6], 'No date', [6, 7]]);
  let top = 0;
  for (const r of l.rows) {
    assert.equal(r.top, top);
    top += r.height;
  }
  assert.equal(l.height, top);
  assert.deepEqual(layout([], 360, { locale: 'en-GB' }), { rows: [], height: 0, size: (360 - 8) / 3, gap: 4, columns: 3 });
});

test('twenty thousand items lay out at once and a screen of them is found in a blink', () => {
  const items = Array.from({ length: 20_000 }, (_, n) => item(n * 5));
  const t0 = performance.now();
  const l = layout(items, 390, { locale: 'en-GB', zone: 'UTC' });
  const built = performance.now() - t0;
  assert.ok(built < 1500, `${built} ms`);
  const t1 = performance.now();
  let shown = 0;
  for (let n = 0; n < 1000; n++) {
    const [a, b] = visible(l.rows, (n * 7919) % l.height, 800);
    shown = b - a;
  }
  assert.ok(performance.now() - t1 < 200);
  assert.ok(shown > 0 && shown < 40, `${shown} rows for a screen`);
  const [a, b] = visible(l.rows, 5000, 800, 0);
  assert.ok(l.rows[a].top + l.rows[a].height > 5000 && (a === 0 || l.rows[a - 1].top + l.rows[a - 1].height <= 5000));
  assert.ok(l.rows[b - 1].top < 5800 && (b === l.rows.length || l.rows[b].top >= 5800));
  assert.deepEqual(visible(l.rows, l.height + 5000, 800, 0), [l.rows.length, l.rows.length]);
  assert.deepEqual(visible([], 0, 800), [0, 0]);
});

test('thumbnails are fetched six at a time by default, kept as object URLs up to a number, and let go (revoked) when evicted or cleared', async () => {
  const gates = [];
  let running = 0;
  let most = 0;
  const read = (id) => new Promise((resolve) => {
    running++;
    most = Math.max(most, running);
    gates.push(() => { running--; resolve(id === 'none' ? null : Buffer.from(id)); });
  });
  const thumbs = makeThumbs(read, { keep: 3 });
  const jobs = ['a', 'b', 'c', 'd', 'e', 'f', 'g', 'h'].map((id) => thumbs.load(id));
  await wait();
  assert.equal(gates.length, 6, 'six at a time with no number given');
  while (gates.length > 0) {
    gates.splice(0).forEach((open) => open());
    await wait();
  }
  assert.equal(most, 6);
  const urls = await Promise.all(jobs.map((j) => j.done));
  assert.ok(urls.every((u) => u.startsWith('blob:')));
  assert.equal(thumbs.peek('a'), undefined, 'evicted: only the last three are kept');
  assert.equal(thumbs.peek('h'), urls[7]);
  assert.equal(await thumbs.load('h').done, urls[7], 'one held is not read again');
  const none = thumbs.load('none');
  await wait();
  gates.splice(0).forEach((open) => open());
  assert.equal(await none.done, null, 'an item with no thumbnail is null, not an error');
  thumbs.clear();
  assert.equal(thumbs.peek('h'), undefined);
});
