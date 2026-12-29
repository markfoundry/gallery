// The lightbox on its own, with a fake page, files and media: the keyboard (a video is reachable and keeps its own arrows), the frame that
// keeps the box of the file, the words under a failure, private items, the video's second try, and Download's status.

import assert from 'node:assert/strict';
import { test } from 'node:test';

import { ViewerError } from '../viewer/lib/errors.js';
import { Element, all, installDom, settle } from './dom-shim.mjs';

const { doc } = installDom();
const { openLightbox } = await import('../viewer/app/lightbox.js');

const item = (n, over = {}) => ({ id: `${n}`.repeat(64).slice(0, 64), name: `file${n}.jpg`, mime: 'image/jpeg', kind: 'image', size: 3000, width: 4000, height: 3000, takenMs: Date.UTC(2026, 11, 20), hasThumb: true, ...over });
const photo = item(1);
const clip = item(2, { name: 'clip.mp4', mime: 'video/mp4', kind: 'video', size: 5_000_000, width: 1080, height: 1920 });
const other = item(3, { name: 'notes.pdf', mime: 'application/pdf', kind: 'other', width: 0, height: 0, hasThumb: false });

let last = null;
function world(items, over = {}) {
  last?.close();
  const log = { shown: [], again: [], saved: [], released: 0, revealed: [], worker: 0 };
  const media = {
    workerReady: over.workerReady ?? (async () => (log.worker++, true)),
    controlled: () => over.controlled ?? true,
    show: async (it) => (log.shown.push(it.id), over.show ? over.show(it) : { how: 'blob', url: `blob:full-${it.id.slice(0, 2)}`, release: () => log.released++ }),
    showAgain: async (it) => (log.again.push(it.id), { how: 'blob', url: `blob:again-${it.id.slice(0, 2)}`, release: () => log.released++ }),
    save: async (it) => { if (over.saveFails) throw over.saveFails; log.saved.push(it.name); },
  };
  const source = { original: async (id) => { if (over.originalFails) throw over.originalFails; return { id }; } };
  const thumbs = { load: (id) => ({ done: Promise.resolve(over.noThumbs ? null : `blob:thumb-${id.slice(0, 2)}`), cancel() {} }) };
  const behind = new Element('main');
  doc.body.replaceChildren();
  doc.activeElement = null;
  const box = openLightbox({ items, index: over.index ?? 0, source, thumbs, media, behind, shown: over.shown, reveal: (it) => { log.revealed.push(it.id); over.reveal?.(it); } });
  last = box;
  return { log, box, behind, root: () => doc.body.children[0] };
}
const key = (k, extra = {}) => doc.dispatch('keydown', { key: k, ...extra });
const text = (root, c) => all(root, c)[0]?.textContent;

test('a photo comes as its thumbnail and then the original, in the one frame that has the file\'s shape and size; it never waits for the worker', async () => {
  const w = world([photo, clip], { workerReady: () => new Promise(() => {}) });
  const root = w.root();
  const frame = all(root, 'lb-frame')[0];
  assert.deepEqual([frame.style['--ar'], frame.style['--w']], [String(4000 / 3000), '4000']);
  assert.equal(all(root, 'lb-stage')[0].children.length, 1, 'the stage holds the frame and nothing else');
  assert.equal(all(frame, 'lb-skeleton').length, 1, 'the box is there before anything is');
  await settle();
  assert.deepEqual(all(frame, 'lb-img').map((i) => i.getAttribute('src')), ['blob:full-11'], 'the original has replaced the thumbnail, in the same frame');
  assert.equal(all(root, 'lb-frame')[0], frame, 'the same frame throughout');
  assert.equal(w.log.worker, 0, 'a photo that fits is a Blob: no worker is waited for');
  assert.equal(text(root, 'lb-detail'), '1 of 2 · 3 KB · December 2026', 'parts are told apart by a dot, not by a gap');
});

test('a video is a Tab stop, keeps its own arrows (they seek), and the arrows move between files only when it does not have the keyboard', async () => {
  const w = world([clip, photo, other]);
  const root = w.root();
  await settle();
  const video = all(root, 'lb-video')[0];
  assert.ok(video, 'the video is shown');
  assert.equal(w.log.worker, 1, 'a video asks for the worker');
  const order = [];
  document.activeElement = all(root, 'lb-close')[0];
  for (let i = 0; i < 6; i++) {
    key('Tab');
    order.push(document.activeElement.getAttribute('data-testid') ?? document.activeElement.tagName);
  }
  assert.deepEqual(order, ['lightbox-next-btn', 'VIDEO', 'lightbox-download-btn', 'lightbox-close-btn', 'lightbox-next-btn', 'VIDEO'], 'the first file has no Previous, so the order is Next, the video, Download, and round again');
  const seek = key('ArrowRight', { target: video });
  assert.equal(seek.prevented, undefined, 'the video\'s own arrow is left alone');
  assert.equal(text(root, 'lb-title'), 'clip.mp4', 'and no other file was opened');
  key('ArrowLeft', { target: video });
  assert.equal(text(root, 'lb-title'), 'clip.mp4');
  const move = key('ArrowRight', { target: doc });
  assert.equal(move.prevented, true);
  await settle();
  assert.equal(text(root, 'lb-title'), 'file1.jpg', 'anywhere else the arrow opens the next file');
  const back = key('Tab', { shiftKey: true });
  assert.equal(back.prevented, true);
  assert.ok(all(root, 'lb-video').length === 0, 'the video is gone from the frame and out of the Tab order');
});

test('an original that fails leaves the thumbnail or a plain tile, never the loading box, and a link that is gone offers no Download; a failed Download keeps its button', async () => {
  let w = world([photo], { originalFails: new ViewerError('unreachable', 'x') });
  let root = w.root();
  await settle();
  assert.equal(all(root, 'lb-skeleton').length, 0, 'the loading box is gone');
  assert.equal(all(root, 'lb-img').length, 1, 'the thumbnail stays');
  assert.match(text(root, 'lb-note'), /storage could not be reached/);
  assert.equal(all(root, 'lightbox-download-btn')[0].hidden, false, 'a trouble that may pass keeps the Download');
  w = world([photo], { originalFails: new ViewerError('gone', 'x'), noThumbs: true });
  root = w.root();
  await settle();
  assert.deepEqual([all(root, 'lb-skeleton').length, all(root, 'lb-kind').length], [0, 1], 'no thumbnail: a plain tile stands in');
  assert.equal(text(root, 'lb-note'), 'This link has ended or was cancelled.');
  assert.equal(all(root, 'lightbox-download-btn')[0].hidden, true, 'nothing to download from a link that is gone');
  w = world([photo, other], { saveFails: new ViewerError('gone', 'x') });
  root = w.root();
  await settle();
  all(root, 'lightbox-download-btn')[0].click();
  await settle();
  assert.equal(all(root, 'lightbox-download-btn')[0].hidden, true, 'a Download that finds the link gone hides itself');
  key('ArrowRight', { target: doc });
  await settle();
  assert.equal(all(root, 'lb-title')[0].textContent, 'notes.pdf');
  assert.equal(all(root, 'lightbox-download-btn')[0].hidden, true, 'and it does not come back with the next file: the link is gone for all of them');
  w = world([clip], { show: () => { throw new ViewerError('needs-stream', 'x'); } });
  root = w.root();
  await settle();
  assert.match(text(root, 'lb-note'), /too big for this browser to hold/);
  assert.doesNotMatch(text(root, 'lb-note'), /Download instead/);
});

test('a format this browser cannot draw keeps the thumbnail and says so; with no thumbnail it is a plain tile; Download says it started', async () => {
  Element.canDecode = (el) => el.getAttribute('alt') !== 'file1.jpg';
  try {
    let w = world([photo]);
    let root = w.root();
    await settle();
    assert.deepEqual(all(root, 'lb-img').map((i) => i.getAttribute('src')), ['blob:thumb-11'], 'the thumbnail stays');
    assert.match(text(root, 'lb-note'), /cannot show this format in full/);
    w = world([photo], { noThumbs: true });
    root = w.root();
    await settle();
    assert.deepEqual([all(root, 'lb-skeleton').length, all(root, 'lb-kind').length], [0, 1]);
  } finally {
    Element.canDecode = () => true;
  }
  const w = world([photo]);
  const root = w.root();
  await settle();
  all(root, 'lightbox-download-btn')[0].click();
  await settle();
  assert.deepEqual(w.log.saved, ['file1.jpg']);
  assert.equal(text(root, 'lb-note'), 'Started saving file1.jpg. Your browser shows its progress.');
});

test('a video that fails is tried again as a Blob only when the fetch failed (or the worker is not in charge); a codec that cannot play, or a video let go of, says nothing wrong', async () => {
  const play = async (over, code) => {
    const w = world([clip, photo], over);
    await settle();
    const video = all(w.root(), 'lb-video')[0];
    video.error = { code };
    video.dispatch('error');
    await settle();
    return { w, video };
  };
  let r = await play({}, 2);
  assert.deepEqual([r.w.log.again, r.video.src], [[clip.id], 'blob:again-22'], 'a network error: the Blob way, once');
  r.video.dispatch('error');
  await settle();
  assert.match(text(r.w.root(), 'lb-note'), /cannot play this video/, 'and a second failure is the end of it');
  assert.equal(r.w.log.again.length, 1);
  r = await play({}, 3);
  assert.deepEqual(r.w.log.again, [], 'a codec that cannot play is not worth up to 200 MB of reading');
  assert.match(text(r.w.root(), 'lb-note'), /cannot play this video\. Download it to watch it\./);
  r = await play({ controlled: false }, 4);
  assert.deepEqual(r.w.log.again, [clip.id], 'a page the worker does not control: the Blob way');
  const w = world([clip, photo]);
  await settle();
  const old = all(w.root(), 'lb-video')[0];
  key('ArrowRight', { target: doc });
  await settle();
  old.error = { code: 2 };
  old.dispatch('error');
  await settle();
  assert.equal(text(w.root(), 'lb-note'), '', 'the error of a video that was let go of is not written under the next file');
  assert.deepEqual(w.log.again, []);
});

test('a private item shows neither its name nor a Download until Show is pressed, whichever way it was reached', async () => {
  const hidden = new Set([photo.id]);
  const w = world([clip, photo, other], { shown: (it) => !hidden.has(it.id), reveal: (it) => hidden.delete(it.id) });
  const root = w.root();
  await settle();
  key('ArrowRight', { target: doc });
  await settle();
  assert.equal(text(root, 'lb-title'), 'Private item');
  assert.equal(text(root, 'lb-detail'), '2 of 3');
  assert.doesNotMatch(root.textContent, /file1\.jpg/, 'the name is nowhere in the box');
  assert.deepEqual([all(root, 'lightbox-download-btn')[0].hidden, all(root, 'lightbox-show-btn')[0].hidden], [true, false]);
  assert.equal(all(root, 'lb-img').length, 0, 'and nothing was read');
  assert.deepEqual(w.log.shown, [clip.id]);
  document.activeElement = all(root, 'lb-close')[0];
  key('Tab');
  key('Tab');
  key('Tab');
  assert.equal(document.activeElement.getAttribute('data-testid'), 'lightbox-show-btn', 'Show is reachable by Tab, and Download is not offered');
  all(root, 'lightbox-show-btn')[0].click();
  await settle();
  assert.deepEqual(w.log.revealed, [photo.id]);
  assert.equal(text(root, 'lb-title'), 'file1.jpg');
  assert.deepEqual([all(root, 'lightbox-download-btn')[0].hidden, all(root, 'lightbox-show-btn')[0].hidden], [false, true]);
  assert.equal(all(root, 'lb-img').length, 1, 'now it is read and shown');
  assert.equal(document.activeElement.getAttribute('data-testid'), 'lightbox-download-btn', 'focus stays on something that is still there');
});

test('a date that cannot be shown is left out of the caption, with no gap', async () => {
  const w = world([item(4, { takenMs: 1.7e18 }), item(5, { takenMs: 0 })]);
  await settle();
  assert.equal(text(w.root(), 'lb-detail'), '1 of 2 · 3 KB');
  w.box.close();
  assert.equal(doc.body.children.length, 0);
});
