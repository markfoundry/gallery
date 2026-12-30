// A share opened end to end: the links the app's Kotlin code made (against the fake bucket, with the exact bytes), then both tiers on a
// world of our own: reading, renewal, `gone` in every shape, and everything a hostile bucket or manifest can do.

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { test } from 'node:test';

import { parseLink } from '../lib/link.js';
import { openShare } from '../lib/share.js';
import { FakeS3 } from './helpers/fake-s3.mjs';
import { loadShareFixtures, refusal, sha256 } from './helpers/helpers.mjs';
import { AT, makeWorld, presign, VIEWER } from './helpers/share-kit.mjs';

const { said, objects, text } = loadShareFixtures();
const kotlin = { host: said.bucket.host, bucket: said.bucket.bucket, prefix: said.bucket.prefix };

function kotlinWorld() {
  const s3 = new FakeS3({ host: kotlin.host, region: said.bucket.region, bucket: kotlin.bucket, keyId: said.signing.id, secret: said.signing.value });
  s3.load(objects);
  const clock = { ms: said.signing.atMs + 60_000 };
  s3.now = () => clock.ms;
  const service = { calls: [], live: true };
  const signed = (key, life = 600) => presign({ host: kotlin.host, path: `/${kotlin.bucket}/${kotlin.prefix}${key}`, region: said.bucket.region, keyId: said.signing.id, secret: said.signing.value, at: clock.ms, expires: life });
  const json = (status, body) => new Response(JSON.stringify(body), { status });
  const fetch = async (url, init) => {
    if (!String(url).startsWith(`${VIEWER}/`)) return s3.fetch(url, init);
    const path = new URL(url).pathname;
    service.calls.push(path);
    if (!service.live) return json(404, { error: 'gone' });
    if (path === `/api/shares/${said.tier2.shareId}`) return json(200, { exp: said.tier2.endMs, manifest: signed(`s/${said.tier2.shareId}`) });
    const keys = JSON.parse(init.body).keys;
    return json(200, { urls: Object.fromEntries(keys.map((k) => [k, signed(k)])), ttl: 600 });
  };
  return { s3, clock, service, fetch, now: () => clock.ms };
}

const open = (w, link, over = {}) => openShare({ link: parseLink(link), config: kotlin, origin: VIEWER, fetch: w.fetch, now: w.now, tick: w.now, ...over });

test('the tier 1 link the app made opens against the fake bucket, and its thumbnail and original are the exact bytes', async () => {
  const w = kotlinWorld();
  const share = await open(w, text('link-tier1.txt').split('#')[1]);
  assert.deepEqual([share.tier, share.title, share.end, share.items.length], [1, '', said.tier1.endMs, 1]);
  const item = share.items[0];
  assert.deepEqual([item.name, item.mime, item.kind, item.size, item.width, item.height, item.hasThumb, item.takenMs], [said.item.name, said.item.mime, 'image', said.item.size, 28, 28, true, said.item.dt]);
  assert.equal(sha256(await share.thumbnail(item.id)), said.item.thumbSha256);
  const content = await share.original(item.id);
  assert.equal(sha256(await content.readAll()), said.item.sha256);
  assert.equal(sha256(await content.readRange(0, content.size)), said.item.sha256);
  assert.deepEqual([w.s3.badSignatures, w.s3.problems], [0, []]);
  assert.ok(w.s3.requests.every((r) => r.method === 'GET'));
});

test('share mode never reads an original\'s metadata block: its first request is 24 bytes and no request touches bytes 24 to 2087', async () => {
  const w = kotlinWorld();
  const share = await open(w, text('link-tier1.txt').split('#')[1]);
  const content = await share.original(share.items[0].id);
  await content.readAll();
  const ranges = w.s3.requests.filter((r) => r.key.includes('/o/')).map((r) => r.range);
  assert.equal(ranges[0], 'bytes=0-23');
  for (const r of ranges) {
    const [from, to] = r.slice(6).split('-').map(Number);
    assert.equal(to < 24 || from >= 2088, true, r);
  }
  assert.equal(ranges.length, 2);
});

test('the tier 2 link the app made opens through the service, which hands out the addresses; the bytes are the same', async () => {
  const w = kotlinWorld();
  const share = await open(w, text('link-tier2.txt').split('#')[1]);
  assert.equal(share.tier, 2);
  assert.equal(sha256(await share.thumbnail(share.items[0].id)), said.item.thumbSha256);
  assert.equal(sha256(await (await share.original(share.items[0].id)).readAll()), said.item.sha256);
  assert.deepEqual(w.service.calls, [`/api/shares/${said.tier2.shareId}`, `/api/shares/${said.tier2.shareId}/urls`, `/api/shares/${said.tier2.shareId}/urls`]);
  assert.deepEqual([w.s3.badSignatures, w.s3.problems], [0, []]);
});

test('a link for another bucket, folder or host is refused before anything is fetched', async () => {
  const w = kotlinWorld();
  const link = text('link-tier1.txt').split('#')[1];
  for (const config of [{ ...kotlin, host: 'other.fake.invalid' }, { ...kotlin, bucket: 'other-bucket' }, { ...kotlin, prefix: 'other/' }, { ...kotlin, prefix: '' }]) {
    assert.equal((await refusal(() => open(w, link, { config }))).why, 'pin');
  }
  assert.equal(w.s3.requests.length, 0);
});

test('a wrong S, another link\'s manifest, and a changed byte are damaged, not shown', async () => {
  const w = kotlinWorld();
  const [head, , ...rest] = text('link-tier1.txt').split('#')[1].split('.');
  const other = randomBytes(32).toString('base64url');
  assert.equal((await refusal(() => open(w, [head, other, ...rest].join('.')))).why, 'damaged');
  const key = `${kotlin.prefix}s/${said.tier1.shareId}`;
  const whole = w.s3.objects.get(key);
  const flipped = whole.slice();
  flipped[whole.length - 5] ^= 1;
  w.s3.objects.set(key, flipped);
  assert.equal((await refusal(() => open(w, text('link-tier1.txt').split('#')[1]))).why, 'damaged');
  w.s3.objects.set(key, whole.subarray(0, whole.length - 1));
  assert.equal((await refusal(() => open(w, text('link-tier1.txt').split('#')[1]))).why, 'damaged');
});

const photo = randomBytes(5000);
const video = randomBytes(2 * 2 ** 20 + 12_345);
const sample = () => [
  { name: 'beach.jpg', mime: 'image/jpeg', bytes: photo, thumb: randomBytes(900) },
  { name: 'clip.mp4', mime: 'video/mp4', bytes: video, thumb: randomBytes(700) },
  { name: 'page.svg', mime: 'image/svg+xml', bytes: randomBytes(300), thumb: null },
  { name: 'empty.png', mime: 'image/png', bytes: Buffer.alloc(0), thumb: null },
];
const run = (w) => openShare({ link: parseLink(w.fragment), config: w.config, origin: w.origin, fetch: w.fetch, now: w.now, tick: () => w.clock.ms });

for (const tier of [1, 2]) {
  test(`tier ${tier}: the items, their names, types and kinds come from the manifest, thumbnails and originals open, and no key is shown`, async () => {
    const w = makeWorld({ tier, items: sample(), title: 'Holiday' });
    const share = await run(w);
    assert.deepEqual([share.title, share.end, share.items.map((i) => [i.name, i.kind, i.hasThumb])], ['Holiday', w.clock.ms - 1000 + 86_400_000, [['beach.jpg', 'image', true], ['clip.mp4', 'video', true], ['page.svg', 'other', false], ['empty.png', 'image', false]]]);
    const [a, b, c, d] = share.items;
    assert.deepEqual(Buffer.from(await share.thumbnail(a.id)), w.made[0].thumb);
    assert.equal(await share.thumbnail(c.id), null);
    assert.deepEqual(Buffer.from(await (await share.original(a.id)).readAll()), photo);
    const clip = await share.original(b.id);
    assert.deepEqual(Buffer.from(await clip.readRange(2 ** 20 - 3, 10)), video.subarray(2 ** 20 - 3, 2 ** 20 + 7));
    assert.deepEqual(Buffer.from(await clip.readRange(clip.size - 5, 5)), video.subarray(-5));
    assert.deepEqual(Buffer.from(await clip.readAll()), video);
    assert.equal((await (await share.original(d.id)).readAll()).length, 0);
    const shown = JSON.stringify([share.items, share]);
    for (const m of w.made) assert.equal(shown.includes(Buffer.from(m.k).toString('base64url')), false);
    assert.deepEqual([w.s3.badSignatures, w.s3.problems], [0, []]);
  });

  test(`tier ${tier}: a thumbnail the manifest names and the bucket lacks is missing, and the original still opens`, async () => {
    const w = makeWorld({ tier, items: sample().slice(0, 1) });
    w.s3.objects.delete(`${w.prefix}t/${w.made[0].id}`);
    const share = await run(w);
    assert.equal((await refusal(() => share.thumbnail(share.items[0].id))).why, 'missing');
    assert.deepEqual(Buffer.from(await (await share.original(share.items[0].id)).readAll()), photo);
  });

  test(`tier ${tier}: a thumbnail cut short inside its one chunk, empty or changed is damaged for that item only: the share stays open and the others read`, async () => {
    const w = makeWorld({ tier, items: sample().slice(0, 2) });
    const key = `${w.prefix}t/${w.made[0].id}`;
    const whole = w.s3.objects.get(key);
    const share = await run(w);
    for (const [name, bytes] of [['cut short', whole.subarray(0, whole.length - 5)], ['cut to the header', whole.subarray(0, 24)], ['empty', new Uint8Array(0)], ['changed', Buffer.from(whole).fill(7, whole.length - 20)]]) {
      w.s3.objects.set(key, bytes);
      assert.equal((await refusal(() => share.thumbnail(share.items[0].id))).why, 'damaged', name);
    }
    assert.deepEqual(Buffer.from(await share.thumbnail(share.items[1].id)), w.made[1].thumb, 'the other item has its thumbnail');
    assert.deepEqual(Buffer.from(await (await share.original(share.items[0].id)).readAll()), photo, 'and this item still opens in full');
  });

  test(`tier ${tier}: an original that is cut, longer, changed in a chunk or sealed with another key is damaged, never shown`, async () => {
    const make = () => makeWorld({ tier, items: [{ name: 'v.mp4', mime: 'video/mp4', bytes: video, thumb: null }] });
    const damage = async (change, why) => {
      const w = make();
      const key = `${w.prefix}o/${w.made[0].id}`;
      w.s3.objects.set(key, change(w.s3.objects.get(key)));
      const share = await run(w);
      assert.equal((await refusal(async () => (await share.original(share.items[0].id)).readAll())).why, why);
    };
    await damage((b) => b.subarray(0, b.length - 1), 'damaged');
    await damage((b) => Buffer.concat([b, Buffer.from([1])]), 'damaged');
    await damage((b) => { const c = b.slice(); c[3000] ^= 1; return c; }, 'damaged');
    await damage((b) => { const c = b.slice(); c[10] ^= 1; return c; }, 'damaged');
    await damage((b) => { const c = b.slice(); c[4] = 2; return c; }, 'damaged');
  });

  test(`tier ${tier}: a link that ended is gone in every way it can end, and says nothing else`, async () => {
    if (tier === 1) {
      const w = makeWorld({ tier, items: sample().slice(0, 1) });
      w.s3.now = () => AT + 90_000_000;
      w.clock.ms = AT + 90_000_000;
      assert.equal((await refusal(() => run(w))).why, 'gone');
    }
    const missing = makeWorld({ tier, items: sample().slice(0, 1) });
    missing.s3.objects.delete(`${missing.prefix}s/${missing.shareId}`);
    assert.equal((await refusal(() => run(missing))).why, 'gone');
    const cancelled = makeWorld({ tier, items: sample().slice(0, 1) });
    cancelled.service.live = false;
    if (tier === 2) assert.equal((await refusal(() => run(cancelled))).why, 'gone');
  });
}

test('tier 2: the addresses are asked for 60 at a time, in one call for one moment, and each is pinned', async () => {
  const items = Array.from({ length: 130 }, (_, n) => ({ name: `p${n}.jpg`, mime: 'image/jpeg', bytes: randomBytes(50), thumb: randomBytes(40) }));
  const w = makeWorld({ tier: 2, items });
  const share = await run(w);
  const before = w.service.calls.length;
  share.prefetch(share.items.map((i) => i.id));
  await Promise.all(share.items.map((i) => share.thumbnail(i.id)));
  assert.equal(w.service.calls.length - before, 3);
  assert.equal(share.items.length, 130);
  const six = await Promise.all(share.items.slice(0, 6).map((i) => share.thumbnail(i.id)));
  assert.equal(six.length, 6);
  assert.equal(w.service.calls.length - before, 3, 'addresses already held are not asked for again');
  w.service.calls.length = 0;
  await Promise.all(share.items.slice(0, 6).map((i) => share.original(i.id)));
  assert.deepEqual(w.service.calls, ['POST /api/shares/' + w.shareId + '/urls']);
  assert.equal(w.service.asked.length, 6);
  assert.ok(w.service.asked.every((k) => k.startsWith('o/')));
});

test('tier 2: an address near its end is replaced by a new one from the service, and a share that ends meanwhile is gone', async () => {
  const w = makeWorld({ tier: 2, items: [{ name: 'v.mp4', mime: 'video/mp4', bytes: video, thumb: null }], expires: 86_400 });
  const share = await run(w);
  const clip = await share.original(share.items[0].id);
  await clip.readRange(0, 100);
  const asks = w.service.calls.length;
  w.clock.ms += 9 * 60_000 + 30_000;
  assert.deepEqual(Buffer.from(await clip.readRange(5, 100)), video.subarray(5, 105));
  assert.equal(w.service.calls.length, asks + 1, 'one renewal, for the original');
  w.clock.ms += 20 * 60_000;
  w.service.live = false;
  assert.equal((await refusal(() => clip.readRange(5, 100))).why, 'gone');
});

test('tier 2: addresses the service gives for another bucket are refused, not fetched', async () => {
  const w = makeWorld({ tier: 2, items: sample().slice(0, 1) });
  const evil = presign({ host: 'evil.fake.invalid', path: `/photos/phone/o/${w.made[0].id}`, region: w.region, keyId: w.keyId, secret: w.secret, at: AT, expires: 600 });
  const fetch = async (url, init) => (String(url).endsWith('/urls') ? new Response(JSON.stringify({ urls: { [`o/${w.made[0].id}`]: evil }, ttl: 600 }), { status: 200 }) : w.fetch(url, init));
  const share = await openShare({ link: parseLink(w.fragment), config: w.config, origin: w.origin, fetch, now: w.now, tick: () => w.clock.ms });
  const seen = w.s3.requests.length;
  assert.equal((await refusal(async () => (await share.original(share.items[0].id)).readAll())).why, 'pin');
  assert.equal(w.s3.requests.length, seen);
});

test('a manifest of the right shape for the wrong bucket, sealed with the real S, is refused at its addresses', async () => {
  const w = makeWorld({ tier: 1, items: sample().slice(0, 1), mutate: (m) => { m.i[0].u.o = presign({ host: 'evil.fake.invalid', path: `/photos/phone/o/${m.i[0].id}`, region: 'us-west-004', keyId: 'k', secret: 's', at: AT, expires: 600 }); } });
  assert.equal((await refusal(() => run(w))).why, 'pin');
});

test('a newer manifest says so; a manifest with a cap broken or an id twice is damaged', async () => {
  assert.equal((await refusal(() => run(makeWorld({ tier: 2, items: sample().slice(0, 1), mutate: (m) => { m.sv = 2; m.future = true; } })))).why, 'newer-link');
  assert.equal((await refusal(() => run(makeWorld({ tier: 2, items: sample().slice(0, 2), mutate: (m) => { m.i[1].id = m.i[0].id; } })))).why, 'damaged');
  assert.equal((await refusal(() => run(makeWorld({ tier: 2, items: sample().slice(0, 1), mutate: (m) => { m.i = []; } })))).why, 'damaged');
});

test('after close nothing is read, and an id the link does not name is missing', async () => {
  const w = makeWorld({ tier: 1, items: sample().slice(0, 1) });
  const share = await run(w);
  const id = share.items[0].id;
  assert.equal((await refusal(() => share.thumbnail('0'.repeat(64)))).why, 'missing');
  assert.equal((await refusal(() => share.original('0'.repeat(64)))).why, 'missing');
  const content = await share.original(id);
  share.close();
  const seen = w.s3.requests.length;
  for (const f of [() => share.thumbnail(id), () => share.original(id), () => content.readRange(0, 10), () => content.readAll()]) assert.equal((await refusal(f)).why, 'closed');
  assert.equal(w.s3.requests.length, seen);
});

test('tier 1: a bucket that has ended the address while the visitor\'s clock has not is the same gone', async () => {
  const w = makeWorld({ tier: 1, items: sample().slice(0, 1) });
  w.s3.now = () => AT + 90_000_000;
  assert.equal((await refusal(() => run(w))).why, 'gone');
});

test('tier 1: a visitor whose clock is far ahead of the link\'s end still opens a live link: the bucket decides, not the date on the visitor\'s device', async () => {
  const w = makeWorld({ tier: 1, items: sample().slice(0, 1) });
  w.clock.ms = AT + 40 * 86_400_000;
  w.s3.now = () => AT + 5000;
  const share = await run(w);
  assert.deepEqual(Buffer.from(await (await share.original(share.items[0].id)).readAll()), photo);
  const slow = makeWorld({ tier: 1, items: sample().slice(0, 1) });
  slow.clock.ms = AT - 40 * 86_400_000;
  slow.s3.now = () => AT + 90_000_000;
  assert.equal((await refusal(() => run(slow))).why, 'gone', 'and a clock far behind does not keep an ended link alive');
});

test('tier 2: an address lives as long as the service said (ttl) on a monotonic timer, a refusal renews once and retries, and the date is never read', async () => {
  const w = makeWorld({ tier: 2, items: [{ name: 'v.mp4', mime: 'video/mp4', bytes: video, thumb: null }] });
  w.service.ttl = 120;
  const share = await run(w);
  const clip = await share.original(share.items[0].id);
  await clip.readRange(0, 100);
  const asks = w.service.calls.length;
  w.clock.ms += 50_000;
  await clip.readRange(0, 100);
  assert.equal(w.service.calls.length, asks, 'inside the ttl: no renewal');
  w.clock.ms += 15_000;
  await clip.readRange(0, 100);
  assert.equal(w.service.calls.length, asks + 1, 'near the end of the 120 s the service named');
  let n = 0;
  w.s3.fault = { kind: 'forbidden', when: () => n++ === 0 };
  const before = w.service.calls.length;
  assert.deepEqual(Buffer.from(await clip.readRange(5, 100)), video.subarray(5, 105));
  assert.equal(w.service.calls.length, before + 1, 'a refused answer renews once and the read goes again');
});

test('the link\'s S is zeroed once it has been used, whether the share opened or not', async () => {
  const w = makeWorld({ tier: 1, items: sample().slice(0, 1) });
  const link = parseLink(w.fragment);
  assert.ok(link.s.some((b) => b !== 0));
  await openShare({ link, config: w.config, origin: w.origin, fetch: w.fetch, now: w.now, tick: () => w.clock.ms });
  assert.ok(link.s.every((b) => b === 0));
  const gone = makeWorld({ tier: 2, items: sample().slice(0, 1) });
  gone.service.live = false;
  const other = parseLink(gone.fragment);
  await refusal(() => openShare({ link: other, config: gone.config, origin: gone.origin, fetch: gone.fetch, now: gone.now, tick: () => gone.clock.ms }));
  assert.ok(other.s.every((b) => b === 0));
});
