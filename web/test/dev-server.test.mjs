// The local dev server, really started on free ports of this machine (loopback only): the viewer's files and headers, the fake bucket's CORS and
// ranged reads over real HTTP, and both kinds of link and the library opened through it the way a browser page would (the same modules).

import assert from 'node:assert/strict';
import { after, before, test } from 'node:test';

import { loadConfig } from '../viewer/lib/config.js';
import { parseLink } from '../viewer/lib/link.js';
import { openLibrary } from '../viewer/lib/library.js';
import { openShare } from '../viewer/lib/share.js';
import { libraryFetch, localUrl } from '../viewer/app/local.js';
import { startDev } from '../viewer/dev/serve.mjs';
import { expected, refusal } from '../../sealed-bucket/js/test/helpers/helpers.mjs';

let dev;
before(async () => {
  dev = await startDev({ port: 0, count: 60, useVideo: false, ttl: 600 });
});
after(() => dev.close());

const get = (path, init) => fetch(`${dev.viewer}${path}`, init);
const PNG = [137, 80, 78, 71];

test('the viewer is served as the deploy would: types, a policy that names the fake bucket, no referrer, and nothing from dev/, the tests or a parent folder', async () => {
  const page = await get('/');
  const html = await page.text();
  assert.equal(page.status, 200);
  assert.match(page.headers.get('content-type'), /^text\/html/);
  const policy = page.headers.get('content-security-policy');
  assert.ok(policy.includes(`connect-src 'self' http://${dev.bucketHost};`) && policy.includes("frame-ancestors 'none'") && policy.includes("default-src 'none'"));
  assert.ok(html.includes(`connect-src 'self' http://${dev.bucketHost};`), 'the page\'s own policy names it too');
  assert.deepEqual(['referrer-policy', 'x-content-type-options', 'x-frame-options', 'cache-control'].map((h) => page.headers.get(h)), ['no-referrer', 'nosniff', 'DENY', 'no-store']);
  assert.match((await get('/sw.js')).headers.get('content-type'), /^text\/javascript/);
  assert.match((await get('/assets/viewer.css')).headers.get('content-type'), /^text\/css/);
  assert.equal((await get('/lib/share.js')).status, 200);
  assert.deepEqual(await (await get('/viewer-config.json')).json(), { host: dev.bucketHost, bucket: 'photos', prefix: 'phone/' });
  for (const path of ['/dev/serve.mjs', '/dev/seed.mjs', '/README.md', '/%2e%2e/test/helpers.mjs', '/..%2ftest/helpers.mjs', '/nothing.js', '/lib/', '/app']) assert.equal((await get(path)).status, 404, path);
});

test('the fake bucket answers a browser from another origin: a preflight that allows range, and a ranged read that exposes Content-Range', async () => {
  const pre = await fetch(`http://${dev.bucketHost}/photos/phone/k`, { method: 'OPTIONS' });
  assert.equal(pre.status, 204);
  assert.equal(pre.headers.get('access-control-allow-origin'), dev.viewer);
  for (const h of ['authorization', 'range', 'x-amz-date', 'x-amz-content-sha256']) assert.match(pre.headers.get('access-control-allow-headers'), new RegExp(h));
  const link = parseLink(new URL(dev.links.one).hash);
  const config = await loadConfig(fetch, `${dev.viewer}/viewer-config.json`, '127.0.0.1');
  const manifest = await fetch(link.manifestUrl, { headers: { range: 'bytes=0-23' } });
  assert.equal(manifest.status, 206);
  assert.match(manifest.headers.get('access-control-expose-headers'), /Content-Range/);
  assert.match(manifest.headers.get('content-range'), /^bytes 0-23\//);
  assert.equal(config.host, dev.bucketHost);
});

for (const [name, which] of [['tier 1', 'one'], ['tier 2', 'two']]) {
  test(`${name} link: opened through the real server, the items, thumbnails and originals open and are the pictures that were put there`, async () => {
    const share = await openShare({ link: parseLink(new URL(dev.links[which]).hash), config: await loadConfig(fetch, `${dev.viewer}/viewer-config.json`, '127.0.0.1'), origin: dev.viewer, pageHostname: '127.0.0.1' });
    assert.equal(share.items.length, 15);
    assert.deepEqual(share.items.slice(12).map((i) => [i.name.slice(0, 5), i.kind]), [['Clip ', 'video'], ['drawi', 'other'], ['notes', 'other']]);
    assert.deepEqual([...(await share.thumbnail(share.items[0].id)).subarray(0, 4)], PNG);
    const first = await share.original(share.items[0].id);
    assert.deepEqual([...(await first.readAll()).subarray(0, 4)], PNG);
    const clip = await share.original(share.items[12].id);
    assert.equal(clip.size, share.items[12].size);
    assert.equal((await clip.readRange(clip.size - 100, 100)).length, 100);
    assert.equal(await share.thumbnail(share.items[13].id), null);
  });
}

test('a tier 2 share that is cancelled is gone at once, and comes back when restored', async () => {
  const open = () => openShare({ link: parseLink(new URL(dev.links.two).hash), config: { host: dev.bucketHost, bucket: 'photos', prefix: 'phone/' }, origin: dev.viewer, pageHostname: '127.0.0.1' });
  await open();
  await get('/dev/cancel');
  assert.equal((await refusal(open)).why, 'gone');
  await get('/dev/restore');
  assert.equal((await open()).items.length, 15);
});

test('the library opens through the same server with the printed fake sign-in, newest first, private items flagged; the app\'s fixtures open in their own folder', async () => {
  const l = dev.library;
  const here = { hostname: '127.0.0.1', bucketHost: dev.bucketHost };
  const lib = await openLibrary({ ...l, fetch: libraryFetch(here) });
  assert.equal(lib.entries.length, 75);
  assert.ok(lib.entries.some((e) => e.privateFolder) && lib.entries.some((e) => !e.privateFolder));
  assert.deepEqual([lib.damage.cut, lib.damage.unreadable, lib.damage.gaps, lib.damage.marker], [false, 0, 0, 'ok']);
  assert.deepEqual(lib.entries.map((e) => e.takenMs), [...lib.entries.map((e) => e.takenMs)].sort((a, b) => b - a));
  assert.deepEqual([...(await lib.thumbnail(lib.entries[0].id)).subarray(0, 4)], PNG);
  const content = await lib.original(lib.entries[0]);
  assert.deepEqual([...(await content.readRange(0, 4))], PNG);
  lib.close();
  const fixtures = await openLibrary({ ...l, prefix: 'fixture/', code: l.fixtureCode, fetch: libraryFetch(here) });
  assert.equal(fixtures.entries.length, expected.entries.length);
  fixtures.close();
  assert.equal((await refusal(() => openLibrary({ ...l, secret: `${l.secret}x`, fetch: libraryFetch(here) }))).why, 'refused');
});

test('the local switch sends only an .invalid name to the local bucket, and only on a page served from this machine', () => {
  const page = { hostname: '127.0.0.1', bucketHost: '127.0.0.1:9' };
  assert.equal(localUrl('https://s3.dev.fake.invalid/photos/x?a=1', page), 'http://127.0.0.1:9/photos/x?a=1');
  for (const url of ['https://s3.example.com/photos/x', 'https://invalid/x', 'http://s3.dev.fake.invalid/x', 'https://s3.dev.fake.invalid.evil.example/x']) assert.equal(localUrl(url, page), url, url);
  for (const hostname of ['viewer.invalid', 'd1234.cloudfront.net', '', 'localhost.evil.example']) assert.equal(localUrl('https://s3.dev.fake.invalid/x', { ...page, hostname }), 'https://s3.dev.fake.invalid/x', hostname);
  for (const bucketHost of ['', 'evil.example:80', '10.0.0.1:9', '127.0.0.1.evil.example:9']) assert.equal(localUrl('https://s3.dev.fake.invalid/x', { ...page, bucketHost }), 'https://s3.dev.fake.invalid/x', bucketHost);
  assert.equal(localUrl('https://s3.dev.fake.invalid/x', { hostname: 'localhost', bucketHost: 'localhost:9' }), 'http://localhost:9/x');
});
