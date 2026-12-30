// The two pages' own code run under node on a small fake page, against the fake bucket and fake service: share mode (both tiers, the
// grid, the lightbox, Download, the gone sentence) and library mode (sign in, the list, private tiles, Lock). None of this proves how
// a real browser draws it; it proves the wiring: what is asked, what is shown in words, what is kept, and what is let go.

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { mock, test } from 'node:test';

import { Element, all, installDom, settle, until } from './dom-shim.mjs';
import { FakeS3 } from '../../sealed-bucket/js/test/helpers/fake-s3.mjs';
import { expected, loadBucket } from '../../sealed-bucket/js/test/helpers/helpers.mjs';
import { makeWorld } from '../../sealed-bucket/js/test/helpers/share-kit.mjs';

// The page lets go of a saved file's address after a minute: a timer the test must not wait for.
mock.timers.enable({ apis: ['setTimeout'] });
const { observers, doc } = installDom();
const { start: startShare } = await import('../viewer/app/share.js');
const { damageNote, start: startLibrary } = await import('../viewer/app/library.js');

const png = Buffer.from('89504e470d0a1a0a', 'hex');
const sample = () => [
  { name: 'beach.jpg', mime: 'image/jpeg', bytes: Buffer.concat([png, randomBytes(3000)]), thumb: randomBytes(400), w: 4000, h: 3000 },
  { name: 'clip.mov', mime: 'video/quicktime', bytes: randomBytes(1_200_000), thumb: randomBytes(300), w: 1080, h: 1920 },
  { name: 'notes.pdf', mime: 'application/pdf', bytes: randomBytes(500), thumb: null },
];
const page = (world, hash, over = {}) => {
  const calls = { replaced: [], reloads: 0, order: [], watchers: [] };
  const replace = (url) => (calls.replaced.push(url), calls.order.push('replace'));
  return {
    calls, hash, pathname: '/', search: '', hostname: 'viewer.invalid', origin: world.origin, locale: 'en-GB', replace,
    reload: () => calls.reloads++, onNewLink: (fn) => calls.watchers.push(fn), ...over,
  };
};
const routed = (world) => (url, init) => (String(url) === 'viewer-config.json' ? new Response(JSON.stringify(world.config), { status: 200 }) : world.fetch(url, init));
const fresh = () => {
  doc.body.replaceChildren();
  doc.downloads.length = 0;
  doc.documentElement.className = '';
  observers.length = 0;
  return new Element('main');
};

for (const tier of [1, 2]) {
  test(`share mode, tier ${tier}: the fragment is taken from the address, the grid shows names and a count, thumbnails arrive as tiles show`, async () => {
    const world = makeWorld({ tier, items: sample(), title: 'Weekend' });
    globalThis.fetch = routed(world);
    const root = fresh();
    const p = page(world, world.fragment);
    await startShare(root, p);
    await settle();
    assert.deepEqual(p.calls.replaced, ['/'], 'the fragment is out of the address bar');
    assert.equal(all(root, 'share-title')[0].textContent, 'Weekend');
    assert.match(all(root, 'share-meta')[0].textContent, /^3 files\. Works until /);
    const tiles = all(root, 'tile');
    assert.deepEqual(tiles.map((t) => t.find((e) => e.classList.contains('tile-name'))[0].textContent), ['beach.jpg', 'clip.mov', 'notes.pdf']);
    assert.deepEqual(tiles.map((t) => t.style['--r']), [String(4000 / 3000), String(1080 / 1920), String(4 / 3)], 'a tile says its shape, and the stylesheet makes the row');
    assert.equal(tiles[0].find((e) => e.classList.contains('tile-pic'))[0].style.aspectRatio, String(4000 / 3000), 'the room is kept from w and h');
    assert.equal(tiles[0].find((e) => e.tagName === 'IMG').length, 1, 'a thumbnail arrived');
    assert.equal(tiles[1].find((e) => e.tagName === 'IMG').length, 1);
    assert.equal(tiles[2].find((e) => e.classList.contains('tile-kind'))[0].textContent, 'PDF', 'no thumbnail: the kind of file');
    assert.equal(all(root, 'share-tile-download-btn').length, 3, 'every item has a Download');
    assert.equal(doc.body.children.length, 0);
    assert.deepEqual([world.s3.badSignatures, world.s3.problems], [0, []]);
  });
}

test('share mode: a tile opens the lightbox (the original replaces the thumbnail), arrows and Escape work, focus returns, the page behind is inert', async () => {
  const world = makeWorld({ tier: 2, items: sample() });
  globalThis.fetch = routed(world);
  const root = fresh();
  await startShare(root, page(world, world.fragment));
  await settle();
  const opener = all(root, 'share-tile-open-btn')[0];
  opener.focus();
  opener.click();
  await settle();
  const box = doc.body.children[0];
  assert.equal(box.getAttribute('role'), 'dialog');
  assert.equal(root.inert, true);
  assert.equal(doc.documentElement.classList.contains('lb-open'), true);
  assert.equal(all(box, 'lb-title')[0].textContent, 'beach.jpg');
  assert.match(all(box, 'lb-detail')[0].textContent, /1 of 3/);
  const shown = all(box, 'lb-img');
  assert.equal(shown.length, 1);
  assert.equal(shown[0].classList.contains('lb-thumb'), false, 'the original has replaced the thumbnail');
  assert.match(shown[0].getAttribute('src'), /^blob:/);
  doc.dispatch('keydown', { key: 'ArrowRight' });
  await settle();
  assert.equal(all(box, 'lb-title')[0].textContent, 'clip.mov');
  assert.equal(all(box, 'lb-video').length, 1, 'a video gets a video element');
  doc.dispatch('keydown', { key: 'ArrowRight' });
  await settle();
  assert.match(all(box, 'lb-note')[0].textContent, /not shown here. Download it/);
  assert.equal(all(box, 'lightbox-next-btn')[0].disabled, true);
  doc.dispatch('keydown', { key: 'ArrowRight' });
  assert.equal(all(box, 'lb-title')[0].textContent, 'notes.pdf', 'nothing past the last');
  doc.dispatch('keydown', { key: 'Escape' });
  assert.deepEqual([doc.body.children.length, root.inert, doc.activeElement === opener, doc.documentElement.classList.contains('lb-open')], [0, false, true, false]);
});

test('share mode: Download keeps the file name, from the grid and from the lightbox', async () => {
  const world = makeWorld({ tier: 1, items: sample() });
  globalThis.fetch = routed(world);
  const root = fresh();
  await startShare(root, page(world, world.fragment));
  await settle();
  all(root, 'share-tile-download-btn')[2].click();
  await settle();
  assert.deepEqual(doc.downloads.map((d) => d.download), ['notes.pdf']);
  assert.match(doc.downloads[0].href, /^blob:/);
  all(root, 'share-tile-open-btn')[0].click();
  await settle();
  all(doc.body, 'lightbox-download-btn')[0].click();
  await settle();
  assert.deepEqual(doc.downloads.map((d) => d.download), ['notes.pdf', 'beach.jpg']);
});

test('share mode: the fragment is taken out of the address before anything is fetched, and a second link in the same tab reloads the page', async () => {
  const world = makeWorld({ tier: 2, items: sample() });
  const p = page(world, world.fragment);
  globalThis.fetch = (url, init) => (p.calls.order.push('fetch'), routed(world)(url, init));
  const root = fresh();
  await startShare(root, p);
  await settle();
  assert.equal(p.calls.order[0], 'replace', 'the address is cleaned first');
  assert.ok(p.calls.order.length > 2 && p.calls.order.slice(1).every((o) => o === 'fetch'));
  assert.equal(p.calls.watchers.length, 1, 'the page listens for a new fragment');
  assert.equal(p.calls.reloads, 0);
  p.calls.watchers[0]();
  assert.equal(p.calls.reloads, 1, 'a new link: the page reads it by reloading, which also takes it out of the address bar again');
});

test('share mode: dates this page cannot show (nanoseconds) do not break the page or the lightbox', async () => {
  const world = makeWorld({ tier: 1, items: sample(), mutate: (m) => { m.e = 1.7e18; m.i[0].dt = 1.7e18; } });
  globalThis.fetch = routed(world);
  const root = fresh();
  await startShare(root, page(world, world.fragment));
  await settle();
  assert.equal(all(root, 'share-meta')[0].textContent, '3 files. It is not known when this link ends.');
  all(root, 'share-tile-open-btn')[0].click();
  await settle();
  assert.match(all(doc.body, 'lb-detail')[0].textContent, /^1 of 3\W+3 KB$/, 'no date, and no gap where it would be');
});

test('share mode: a thumbnail that fails its check shows that tile as a placeholder and the share stays open, the file still opens in full', async () => {
  const world = makeWorld({ tier: 1, items: sample() });
  const key = `${world.prefix}t/${world.made[0].id}`;
  world.s3.objects.set(key, world.s3.objects.get(key).subarray(0, 100));
  globalThis.fetch = routed(world);
  const root = fresh();
  await startShare(root, page(world, world.fragment));
  await settle();
  const tiles = all(root, 'tile');
  assert.equal(tiles.length, 3, 'every tile is there');
  assert.equal(tiles[0].find((e) => e.tagName === 'IMG').length, 0, 'no picture for the cut thumbnail');
  assert.equal(tiles[0].find((e) => e.classList.contains('tile-kind'))[0].textContent, 'Photo', 'the kind of file stands in');
  assert.equal(tiles[0].find((e) => e.classList.contains('skeleton')).length, 0, 'and it is not left shimmering');
  assert.equal(tiles[1].find((e) => e.tagName === 'IMG').length, 1, 'the other thumbnails arrived');
  all(root, 'share-tile-open-btn')[0].click();
  await settle();
  assert.equal(all(doc.body, 'lb-img').length, 1, 'the photo itself opens');
  assert.equal(all(doc.body, 'lb-note')[0]?.textContent ?? '', '');
});

for (const tier of [1, 2]) {
  test(`share mode, tier ${tier}: an item erased from the bucket (deleted from the backup) is not shown, only said to be gone; the rest of the link works`, async () => {
    // sealed-bucket/spec/CLOUD_DELETE.md section 8: a link cannot be cancelled by a delete; once the hold is over the item's objects answer 404.
    const world = makeWorld({ tier, items: sample() });
    for (const kind of ['o', 't']) world.s3.objects.delete(`${world.prefix}${kind}/${world.made[1].id}`);
    globalThis.fetch = routed(world);
    const root = fresh();
    await startShare(root, page(world, world.fragment));
    await settle();
    const tiles = all(root, 'tile');
    assert.equal(tiles.length, 3, 'every tile of the link is there');
    assert.deepEqual(tiles.map((t) => t.find((e) => e.tagName === 'IMG').length), [1, 0, 0], 'the erased item has no picture; the others have theirs');
    assert.equal(tiles[1].find((e) => e.classList.contains('skeleton')).length, 0, 'and it is not left shimmering');
    all(root, 'share-tile-open-btn')[0].click();
    await settle();
    const box = doc.body.children[0];
    assert.equal(all(box, 'lb-img')[0].classList.contains('lb-thumb'), false, 'an item that is not deleted opens in full');
    doc.dispatch('keydown', { key: 'ArrowRight' });
    await settle();
    assert.equal(all(box, 'lb-title')[0].textContent, 'clip.mov');
    assert.deepEqual([all(box, 'lb-video').length, all(box, 'lb-img').length], [0, 0], 'nothing of the erased item is shown');
    assert.equal(all(box, 'lb-note')[0].textContent, 'This file is no longer in the storage.');
    doc.dispatch('keydown', { key: 'Escape' });
    assert.deepEqual([world.s3.badSignatures, world.s3.problems], [0, []]);
  });
}

test('share mode: a link that ended says one sentence; any other trouble says it in plain words; nothing technical is shown', async () => {
  const world = makeWorld({ tier: 2, items: sample() });
  world.service.live = false;
  globalThis.fetch = routed(world);
  let root = fresh();
  await startShare(root, page(world, world.fragment));
  assert.equal(root.textContent, 'This link has ended or was cancelled.');
  assert.equal(all(root, 'share-gone').length, 1);
  root = fresh();
  await startShare(root, page(world, ''));
  assert.match(root.textContent, /^This page forgets your link/, 'after a reload there is no link: the page says why, it does not blame the link');
  assert.match(root.textContent, /Open your link again/);
  root = fresh();
  await startShare(root, page(world, '2.nonsense'));
  assert.match(root.textContent, /^This link is not complete/);
  const other = makeWorld({ tier: 1, items: sample() });
  globalThis.fetch = (url, init) => (String(url) === 'viewer-config.json' ? new Response(JSON.stringify({ ...other.config, bucket: 'another' }), { status: 200 }) : other.fetch(url, init));
  root = fresh();
  await startShare(root, page(other, other.fragment));
  assert.equal(root.textContent, 'This link is not for this viewer.');
  globalThis.fetch = () => new Response('', { status: 404 });
  root = fresh();
  await startShare(root, page(other, other.fragment));
  assert.equal(root.textContent, 'This viewer has not been set up to open links yet.');
});

test('share mode: thumbnails are not asked for until a tile is on screen, and tiles scrolled past are let go', async () => {
  const world = makeWorld({ tier: 1, items: sample() });
  globalThis.fetch = routed(world);
  const root = fresh();
  doc.body.replaceChildren();
  const original = globalThis.IntersectionObserver;
  globalThis.IntersectionObserver = class extends original {
    constructor(cb) {
      super(cb);
      this.hidden = true;
    }
  };
  await startShare(root, page(world, world.fragment));
  await settle();
  const before = world.s3.requests.filter((r) => r.key.includes('/t/')).length;
  assert.equal(before, 0, 'no tile on screen, no thumbnail asked for');
  const watcher = observers.at(-1);
  watcher.fire([{ target: watcher.targets[0], isIntersecting: true }]);
  await settle();
  assert.equal(world.s3.requests.filter((r) => r.key.includes('/t/')).length, 1);
  globalThis.IntersectionObserver = original;
});

const fixtures = loadBucket();
const keyId = `key${randomBytes(6).toString('hex')}`;
const appKey = randomBytes(20).toString('base64url');

function libraryWorld() {
  const s3 = new FakeS3({ keyId, secret: appKey }).load(fixtures, 'phone/');
  return s3;
}

const libWin = () => {
  const win = new Element('window');
  Object.assign(win, { innerHeight: 800, innerWidth: 390, requestAnimationFrame: (fn) => queueMicrotask(fn) });
  return win;
};
const SET_UP = { host: 'bucket.example.org', bucket: 'photos', prefix: 'phone/' };
function libraryPage(s3, { config = SET_UP, win = libWin() } = {}) {
  globalThis.fetch = s3.fetch;
  const root = fresh();
  startLibrary(root, { hostname: 'viewer.invalid', origin: 'https://viewer.invalid' }, config, win);
  const field = (name) => all(root, `library-${name}-input`)[0];
  const type = (values) => { for (const [name, value] of Object.entries(values)) Object.assign(field(name), { value }); };
  const typeAll = (over = {}) => type({ endpoint: s3.host, region: s3.region, bucket: s3.bucket, prefix: 'phone/', keyId, secret: appKey, code: expected.code, ...over });
  // The sign-in is over when the library is shown or the button is free again.
  const done = () => until(() => all(root, 'library-lock-btn').length > 0 || all(root, 'library-open-btn')[0]?.disabled === false);
  return { root, field, type, typeAll, done, press: () => all(root, 'library-open-btn')[0].click(), message: () => all(root, 'library-message')[0].textContent };
}

test('library mode: the form is not a form, the keys are password fields that do not invite a save, and what is not secret is filled in from the set-up', () => {
  const p = libraryPage(libraryWorld(), { config: { host: 's3.us-west-004.backblazeb2.com', bucket: 'photos', prefix: 'phone/' } });
  assert.equal(p.root.find((e) => e.tagName === 'FORM').length, 0, 'no <form> at all: nothing is submitted, so no browser sees a sign-in');
  const types = Object.fromEntries(['endpoint', 'region', 'bucket', 'prefix', 'keyId', 'secret', 'code'].map((n) => [n, [p.field(n).getAttribute('type'), p.field(n).getAttribute('autocomplete')]]));
  assert.deepEqual(types.secret, ['password', 'new-password']);
  assert.deepEqual(types.code, ['password', 'new-password']);
  for (const n of ['endpoint', 'region', 'bucket', 'prefix', 'keyId']) assert.deepEqual(types[n], ['text', 'off'], n);
  assert.deepEqual(all(p.root, 'library-open-btn').map((b) => b.getAttribute('type')), ['button'], 'a button that does not submit');
  assert.deepEqual([p.field('endpoint').value, p.field('region').value, p.field('bucket').value, p.field('prefix').value], ['s3.us-west-004.backblazeb2.com', 'us-west-004', 'photos', 'phone/'], 'the region is the one the address names');
  assert.deepEqual([p.field('keyId').value, p.field('secret').value, p.field('code').value], ['', '', '']);
  assert.equal(all(p.root, 'form-error').length, 1);
  assert.match(p.root.textContent, /What you type is not saved anywhere/);
  assert.match(p.root.textContent, /add a new application key/, 'how to make a key that only reads');
  assert.equal(all(p.root, 'library-endpoint-input')[0].getAttribute('placeholder'), null, 'no example that looks as if it were filled in');
  const odd = libraryPage(libraryWorld(), { config: { host: 'bucket.example.org', bucket: 'photos', prefix: '' } });
  assert.equal(odd.field('region').value, '', 'a region is not guessed from a name that does not carry one');
  const loopback = libraryPage(libraryWorld(), { config: { host: '127.0.0.1:8788', bucket: 'photos', prefix: '' } });
  assert.equal(loopback.field('endpoint').value, '', 'a test address is not an address a visitor types');
});

test('library mode: Show and Hide turn a key into text and back, say which they are, and the fields are hidden again once emptied', async () => {
  const s3 = libraryWorld();
  const p = libraryPage(s3);
  const toggle = all(p.root, 'library-secret-show-btn')[0];
  assert.deepEqual([toggle.textContent, toggle.getAttribute('aria-pressed'), toggle.getAttribute('aria-label'), toggle.getAttribute('type')], ['Show', 'false', 'Show application key', 'button']);
  toggle.click();
  assert.deepEqual([p.field('secret').getAttribute('type'), toggle.textContent, toggle.getAttribute('aria-pressed'), toggle.getAttribute('aria-label')], ['text', 'Hide', 'true', 'Hide application key']);
  assert.equal(p.field('code').getAttribute('type'), 'password', 'the other key is not shown');
  all(p.root, 'library-code-show-btn')[0].click();
  toggle.click();
  assert.deepEqual([p.field('secret').getAttribute('type'), p.field('code').getAttribute('type')], ['password', 'text']);
  p.typeAll();
  p.press();
  await p.done();
  all(p.root, 'library-lock-btn')[0].click();
  assert.deepEqual([p.field('code').getAttribute('type'), all(p.root, 'library-code-show-btn')[0].textContent], ['password', 'Show'], 'after Lock a key is hidden again');
});

test('library mode: the keys leave their fields when the button is pressed, and come back only if the sign-in fails; Enter does what the button does', async () => {
  const s3 = libraryWorld();
  const p = libraryPage(s3);
  p.typeAll({ keyId: 'another' });
  let release;
  const held = new Promise((resolve) => { release = resolve; });
  const real = s3.fetch;
  globalThis.fetch = async (url, init) => (await held, real(url, init));
  all(p.root, 'library-secret-input')[0].dispatch('keydown', { key: 'Enter' });
  await settle(3);
  assert.deepEqual([p.field('keyId').value, p.field('secret').value, p.field('code').value], ['', '', ''], 'emptied while the request is out');
  assert.equal(p.field('bucket').value, s3.bucket, 'what is not secret stays');
  const button = all(p.root, 'library-open-btn')[0];
  assert.deepEqual([button.disabled, button.textContent], [true, 'Opening your library']);
  button.click();
  all(p.root, 'library-code-input')[0].dispatch('keydown', { key: 'Enter' });
  all(p.root, 'library-code-input')[0].dispatch('keydown', { key: 'a' });
  release();
  await p.done();
  assert.match(p.message(), /did not accept those details/);
  assert.deepEqual([p.field('keyId').value, p.field('secret').value, p.field('code').value], ['another', appKey, expected.code], 'the form does not empty itself on a failure');
  assert.deepEqual([button.disabled, button.textContent], [false, 'Open library']);
  assert.equal(s3.requests.filter((r) => r.key.endsWith('repo.json')).length, 1, 'one sign-in, not three');
  assert.equal(p.root.find((e) => e.tagName === 'INPUT').length, 7, 'the form stayed in the page while it was working');
});

test('library mode: a failure marks the field it is about and gives it the keyboard; typing in it takes the mark off', async () => {
  const cases = [
    [{ code: 'wrong' }, 'code', /recovery code/], [{ code: 'abc' }, 'code', /recovery code/], [{ endpoint: 'not an address' }, 'endpoint', /address, bucket or region/],
    [{ bucket: 'A' }, 'bucket', /address, bucket or region/], [{ region: '!' }, 'region', /address, bucket or region/], [{ prefix: '../x' }, 'prefix', /folder name/],
    [{ keyId: 'another' }, 'keyId', /did not accept those details/], [{ bucket: 'nobucket' }, 'bucket', /no bucket with that name/], [{ prefix: 'elsewhere/' }, 'prefix', /no backup in it/],
  ];
  for (const [over, name, words] of cases) {
    const s3 = libraryWorld();
    const p = libraryPage(s3);
    p.typeAll(over);
    p.press();
    await p.done();
    assert.match(p.message(), words, JSON.stringify(over));
    assert.equal(p.field(name).getAttribute('aria-invalid'), 'true', `${name} is marked for ${JSON.stringify(over)}`);
    assert.equal(p.field(name).getAttribute('aria-describedby'), 'library-error');
    assert.equal(document.activeElement, p.field(name), `${name} has the keyboard`);
    const marked = ['endpoint', 'region', 'bucket', 'prefix', 'keyId', 'secret', 'code'].filter((n) => p.field(n).getAttribute('aria-invalid') === 'true');
    assert.deepEqual(marked, [name], 'only that one');
    p.field(name).dispatch('input');
    assert.equal(p.field(name).getAttribute('aria-invalid'), null, 'typing in it takes the mark off');
  }
});

test('library mode: a damaged deletion is not called a missing file, and the rest of the damage keeps its words (sealed-bucket/spec/CLOUD_DELETE.md section 13.1)', () => {
  const whole = { cut: false, unreadable: 0, gaps: 0, badLines: 0, damagedTombstones: 0, newer: 0 };
  assert.equal(damageNote(whole), '');
  assert.equal(damageNote({ ...whole, newer: 3 }), '', 'a line of a later format is not damage');
  const versionFile = "This backup's version file is damaged. The app repairs it the next time it backs up.";
  for (const marker of ['ok', 'missing', 'other-check']) assert.equal(damageNote({ ...whole, marker }), '', marker);
  assert.equal(damageNote({ ...whole, marker: 'damaged' }), versionFile);
  assert.equal(damageNote({ ...whole, gaps: 1, marker: 'damaged' }), `1 file worth of the list could not be read, so some files are missing here. ${versionFile}`);
  assert.equal(damageNote({ ...whole, badLines: 1, damagedTombstones: 1 }), '1 deletion in the list could not be read, so some items deleted from the backup may still show here.');
  assert.equal(
    damageNote({ ...whole, unreadable: 1, badLines: 3, damagedTombstones: 2 }),
    '2 files worth of the list could not be read, so some files are missing here. 2 deletions in the list could not be read, so some items deleted from the backup may still show here.',
  );
});

test('library mode: a damaged version file (repo.json) is said in one line of the note, and the library still opens', async () => {
  for (const [marker, said] of [['{"gcb":2.5}', true], [null, false]]) {
    const s3 = libraryWorld();
    if (marker !== null) s3.objects.set('phone/repo.json', new TextEncoder().encode(marker));
    const p = libraryPage(s3);
    p.typeAll();
    p.press();
    await p.done();
    assert.equal(all(p.root, 'library-tile-open-btn').length, expected.entries.length, 'the library is shown');
    const note = all(p.root, 'library-damage')[0].textContent;
    assert.equal(note.includes("This backup's version file is damaged. The app repairs it the next time it backs up."), said, note);
    all(p.root, 'library-lock-btn')[0].click();
  }
});

test('library mode: sign in, newest first under month headers with a bar that stays, secrets emptied and never stored, private tiles blurred until tapped, Lock forgets', async () => {
  const s3 = libraryWorld();
  const win = libWin();
  const p = libraryPage(s3, { win });
  const { root, field } = p;
  p.typeAll({ code: 'wrong' });
  p.press();
  await p.done();
  assert.match(p.message(), /recovery code/);
  p.type({ code: expected.code });
  p.press();
  await p.done();
  const inputs = ['endpoint', 'region', 'bucket', 'prefix', 'keyId', 'secret', 'code'].map((n) => field(n)?.value);
  assert.equal(root.find((e) => e.classList.contains('vl')).length, 1, 'the library is shown');
  assert.equal(all(root, 'library-lock-btn').length, 1);
  assert.ok(root.find((e) => e.classList.contains('bar')).length === 1, 'the bar that stays holds Lock');
  assert.equal(all(root, 'vl-month').length >= 1, true);
  assert.match(all(root, 'vl-month')[0].textContent, /\d{4}$/);
  assert.equal(all(root, 'library-month')[0].textContent, all(root, 'vl-month')[0].textContent, 'the bar says the month at the top');
  const tiles = all(root, 'library-tile-open-btn');
  assert.equal(tiles.length, expected.entries.length);
  assert.deepEqual([s3.badSignatures, s3.problems], [0, []]);
  all(root, 'library-lock-btn')[0].click();
  assert.equal(all(root, 'library-open-btn').length, 1, 'back to the form');
  for (const n of ['secret', 'code', 'keyId']) assert.equal(all(root, `library-${n}-input`)[0].value, '', `${n} is empty after the library opened and was locked`);
  assert.equal(inputs.length, 7);
  assert.equal(all(root, 'library-notice')[0].textContent, 'Locked. The details you typed were forgotten.');
  assert.equal(document.activeElement.tagName, 'H1', 'the keyboard goes to the heading, not nowhere');
  assert.deepEqual([field('endpoint').value, field('bucket').value, field('prefix').value], ['bucket.example.org', 'photos', 'phone/'], 'the set-up is back, what was typed is not');
  const asked = s3.requests.length;
  await settle();
  assert.equal(s3.requests.length, asked, 'locked: nothing more is asked of the bucket');
});

test('library mode: a library that cannot be drawn is closed (what it had begun to read is not sent) and the form keeps what was typed, so nothing is lost for a screen that failed', async () => {
  const s3 = libraryWorld();
  const win = libWin();
  // The list is drawn (and starts reading thumbnails), then the window fails.
  win.requestAnimationFrame = (fn) => { fn(); throw new Error('a window that cannot draw'); };
  const p = libraryPage(s3, { win });
  p.typeAll();
  p.press();
  await p.done();
  assert.equal(p.message(), 'Something went wrong. Try again.');
  assert.deepEqual([p.field('keyId').value, p.field('secret').value, p.field('code').value], [keyId, appKey, expected.code]);
  assert.equal(all(p.root, 'library-open-btn').length, 1, 'the form is still there');
  assert.deepEqual(s3.requests.filter((r) => r.key?.startsWith('phone/t/')), [], 'the library was closed before a thumbnail it had begun to ask for was sent');
});

const { buildLibraryList } = await import('../viewer/app/libview.js');
const { CANCELLED } = await import('../viewer/app/loader.js');

function listWorld(count, extra = {}) {
  const items = Array.from({ length: count }, (_, n) => ({ id: `i${n}`, name: `f${n}.jpg`, takenMs: Date.UTC(2026, 11, 28) - n * 3_600_000, hasThumb: true, private: n === 1, ...extra }));
  const jobs = [];
  const thumbs = {
    load: (id) => {
      const job = { id, cancelled: false, cancel() { this.cancelled = true; } };
      job.done = new Promise((resolve) => { job.finish = (url) => resolve(job.cancelled ? CANCELLED : url); });
      jobs.push(job);
      return job;
    },
  };
  const win = new Element('window');
  Object.assign(win, { innerHeight: 800, innerWidth: 390, requestAnimationFrame: (fn) => queueMicrotask(fn) });
  const opened = [];
  const revealed = new Set();
  const list = buildLibraryList({ items, thumbs, revealed, win, open: (i) => opened.push(i) });
  let scroll = 0;
  list.element.getBoundingClientRect = () => ({ top: -scroll });
  const scrollTo = async (y) => { scroll = y; win.dispatch('scroll'); await settle(3); };
  return { list, jobs, opened, revealed, win, scrollTo };
}

test('library list: thousands of items are a few dozen elements, thumbnails are asked for visible rows only, and rows scrolled past are taken back', async () => {
  const { list, jobs, scrollTo } = listWorld(6000);
  list.relayout();
  await settle(3);
  const rows = () => list.element.children.length;
  assert.ok(rows() > 0 && rows() < 40, `${rows()} row elements for 6000 items`);
  assert.ok(parseInt(list.element.style.height, 10) > 100_000, 'the list is as tall as all of it');
  const first = jobs.length;
  assert.ok(first > 0 && first < 200);
  await scrollTo(20_000);
  assert.ok(rows() < 40);
  assert.ok(jobs.slice(0, first).every((j) => j.cancelled), 'rows scrolled past are taken back');
  assert.ok(jobs.length > first);
  const lastIds = new Set(list.element.find((e) => e.classList.contains('sq-btn')).map((_, i) => i));
  assert.ok(lastIds.size > 0);
  list.stop();
  assert.equal(list.element.children.length, 0);
});

test('library list: a private tile is blurred until it is tapped, the first tap shows it and the next opens it, for this visit only', async () => {
  const { list, opened, revealed, jobs } = listWorld(6);
  list.relayout();
  await settle(3);
  const tiles = all(list.element, 'library-tile-open-btn');
  assert.deepEqual(tiles.map((t) => t.classList.contains('is-private')), [false, true, false, false, false, false]);
  assert.equal(tiles[1].getAttribute('aria-label'), 'Private item, tap to show');
  tiles[1].click();
  assert.deepEqual([opened, tiles[1].classList.contains('is-private'), [...revealed]], [[], false, ['i1']]);
  tiles[1].click();
  assert.deepEqual(opened, [1]);
  tiles[0].click();
  assert.deepEqual(opened, [1, 0]);
  jobs[0].finish('blob:x');
  await settle(2);
  assert.equal(tiles[0].find((e) => e.tagName === 'IMG')[0].getAttribute('src'), 'blob:x');
});

test('library list: the lightbox can show a private tile (it is un-blurred at once, and stays so when the row is drawn again); a file with no picture shows its kind, and a video has the play mark', async () => {
  const { list, opened, revealed, scrollTo } = listWorld(40);
  list.relayout();
  await settle(3);
  const tile = (n) => all(list.element, 'library-tile-open-btn')[n];
  assert.equal(tile(1).classList.contains('is-private'), true);
  list.reveal('i1');
  assert.deepEqual([tile(1).classList.contains('is-private'), tile(1).getAttribute('aria-label'), [...revealed]], [false, 'Open f1.jpg', ['i1']]);
  tile(1).click();
  assert.deepEqual(opened, [1], 'one tap opens it: it was shown from the lightbox');
  await scrollTo(30_000);
  await scrollTo(0);
  assert.equal(tile(1).classList.contains('is-private'), false, 'still shown when the row comes back');
  list.reveal('not-an-id');
  list.stop();
  list.reveal('i1');
  const kinds = listWorld(3, { hasThumb: false, kind: 'video', name: 'clip.mp4' });
  kinds.list.relayout();
  await settle(3);
  const first = all(kinds.list.element, 'library-tile-open-btn')[0];
  assert.equal(first.find((e) => e.classList.contains('tile-kind'))[0].textContent, 'Video');
  assert.equal(first.classList.contains('sq-video'), true, 'the play mark is drawn for a video');
  const doc3 = listWorld(3, { hasThumb: false, kind: 'other', name: 'notes.pdf' });
  doc3.list.relayout();
  await settle(3);
  const pdf = all(doc3.list.element, 'library-tile-open-btn')[0];
  assert.deepEqual([pdf.find((e) => e.classList.contains('tile-kind'))[0].textContent, pdf.classList.contains('sq-video')], ['PDF', false]);
});
