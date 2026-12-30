// The owner's read path end to end against the fake S3 holding the Kotlin fixtures: type the code, open k, list, read a thumbnail,
// read the middle of the original; then what the bucket can do wrong.

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { test } from 'node:test';

import { parseCode } from '../viewer/lib/code.js';
import { KIND } from '../viewer/lib/container.js';
import { importIkm } from '../viewer/lib/hkdf.js';
import { openKeyObject } from '../viewer/lib/repo.js';
import { openLibrary } from '../viewer/lib/library.js';
import { segmentId } from '../viewer/lib/segname.js';
import { FakeS3 } from './fake-s3.mjs';
import { expected, loadBucket, refusal, repoFormat2, sha256 } from './helpers.mjs';
import { seal } from './seal.mjs';

// Fake key values, made at run time.
const keyId = `key${randomBytes(6).toString('hex')}`;
const appKey = randomBytes(20).toString('base64url');
const fixtures = loadBucket();

function bucket({ prefix = 'phone/', pageSize = 1000, extra = {} } = {}) {
  const s3 = new FakeS3({ keyId, secret: appKey, pageSize }).load(fixtures, prefix);
  for (const [k, v] of Object.entries(extra)) if (v === null) s3.objects.delete(prefix + k); else s3.objects.set(prefix + k, v);
  return s3;
}

const open = (s3, o = {}) =>
  openLibrary({ endpoint: `https://${s3.host}/`, region: s3.region, bucket: s3.bucket, prefix: ' /phone/ ', keyId, secret: appKey, code: expected.code, fetch: s3.fetch, now: () => Date.UTC(2026, 11, 29), ...o });

const asked = (s3) => s3.requests.map((r) => (r.key === null ? `list ${r.query.prefix}${r.query['continuation-token'] ? ' +' : ''}` : r.key.replace(/^phone\//, '')));
const original = expected.original;

test('the code typed loosely opens k, the index is listed and merged as the app merges it, and nothing is written', async () => {
  const s3 = bucket({ pageSize: 1 });
  const code = ` ${expected.code.toLowerCase().replaceAll('-', ' ')} `;
  const lib = await open(s3, { code });
  assert.deepEqual(lib.entries, expected.entries);
  assert.deepEqual(lib.damage, { ...repoFormat2.stats, cut: false, marker: 'ok' });
  const segs = expected.segments.map((s) => `x/${s.name}`);
  assert.deepEqual(asked(s3).slice(0, 4), ['repo.json', 'k', 'list phone/x/', 'list phone/x/ +']);
  assert.deepEqual(asked(s3).slice(4).sort(), segs.sort());
  assert.deepEqual([s3.badSignatures, s3.problems], [0, []]);
  assert.ok(s3.requests.every((r) => r.method === 'GET'));
});

test('a thumbnail is one GET, and the middle of the original is the head and one ranged read', async () => {
  const s3 = bucket();
  const lib = await open(s3);
  const start = s3.requests.length;
  assert.equal(sha256(await lib.thumbnail(original.id)), expected.thumbnail.sha256);
  const entry = lib.entries.find((e) => e.id === original.id);
  const content = await lib.original(entry);
  assert.deepEqual([content.size, content.block], [original.size, original.block]);
  const r = original.ranges[1];
  assert.equal(sha256(await content.readRange(r.from, r.to - r.from + 1)), r.sha256);
  const reads = s3.requests.slice(start);
  assert.deepEqual(reads.map((q) => [q.key.replace(/^phone\//, ''), q.range, q.status]), [
    [`t/${original.id}`, null, 200],
    [`o/${original.id}`, 'bytes=0-2087', 206],
    [`o/${original.id}`, `bytes=2088-${2088 + 2 * (2 ** 20 + 16) - 1}`, 206],
  ]);
  assert.equal(sha256(await content.readAll()), original.sha256);
  assert.deepEqual([s3.badSignatures, s3.problems], [0, []]);
});

test('an entry with no thumbnail asks nothing; one whose thumbnail is gone is missing; an id not listed is no file', async () => {
  const s3 = bucket();
  const lib = await open(s3);
  const n = s3.requests.length;
  const noThumb = lib.entries.find((e) => !e.thumbnail);
  assert.equal(await lib.thumbnail(noThumb.id), null);
  assert.equal(await lib.thumbnail('f'.repeat(64)), null);
  assert.equal(s3.requests.length, n);
  const gone = lib.entries.find((e) => e.thumbnail && e.id !== original.id);
  assert.equal((await refusal(() => lib.thumbnail(gone.id))).why, 'missing');
  assert.equal((await refusal(() => lib.original({ id: 'f'.repeat(64) }))).why, 'missing');
  assert.equal((await refusal(() => lib.original(gone))).why, 'missing');
});

test('close forgets the keys: every later call is refused and asks nothing', async () => {
  const s3 = bucket();
  const lib = await open(s3);
  const content = await lib.original(lib.entries.find((e) => e.id === original.id));
  lib.close();
  const n = s3.requests.length;
  for (const call of [() => lib.thumbnail(original.id), () => lib.original(lib.entries[0]), () => content.readRange(0, 10), () => content.readAll()]) {
    assert.equal((await refusal(call)).why, 'closed');
  }
  assert.equal(s3.requests.length, n);
});

test('a code given already read is zeroed once used; a wrong, mistyped or Vault code is refused in its own words', async () => {
  const typed = await parseCode(expected.code);
  await open(bucket(), { code: typed });
  assert.ok(typed.secret.every((b) => b === 0));
  const other = randomBytes(16);
  const { ALPHABET } = await import('../viewer/lib/code.js');
  const { createHash } = await import('node:crypto');
  const check = createHash('sha256').update('gcb1/recovery-check').update(other).digest().subarray(0, 4);
  const bits = [...Buffer.concat([other, check])].map((b) => b.toString(2).padStart(8, '0')).join('');
  const wrongCode = bits.match(/.{5}/g).map((g) => ALPHABET[parseInt(g, 2)]).join('');
  assert.equal((await refusal(() => open(bucket(), { code: wrongCode }))).why, 'wrong-code');
  const vault = await refusal(() => open(bucket(), { code: expected.vaultCode }));
  assert.deepEqual([vault.why, vault.detail], ['code', 'vault']);
  const s3 = bucket();
  const short = await refusal(() => open(s3, { code: expected.code.slice(0, -2) }));
  assert.deepEqual([short.why, short.detail, s3.requests.length], ['code', 'length', 0]);
});

/** The fixture's own marker with another `gcb`, its check kept. */
const markerOf = (gcb) => new TextDecoder().decode(fixtures.get('repo.json')).replace('"gcb":1', `"gcb":${gcb}`);

test('repo.json refuses only a newer format, before k is read; missing, damaged or another check is only noted', async () => {
  for (const text of ["{'gcb':3}", markerOf(3), '{"gcb":"3"}']) {
    const newer = bucket({ extra: { 'repo.json': new TextEncoder().encode(text) } });
    assert.equal((await refusal(() => open(newer))).why, 'newer-format', text);
    assert.deepEqual(asked(newer), ['repo.json']);
  }
  // A bucket something was deleted from says 2 (docs/CLOUD_DELETE.md section 4): it opens, and its check is read as for 1.
  assert.equal((await open(bucket({ extra: { 'repo.json': new TextEncoder().encode(markerOf(2)) } }))).damage.marker, 'ok');
  assert.equal((await open(bucket({ extra: { 'repo.json': new TextEncoder().encode("{'gcb':2}") } }))).damage.marker, 'damaged');
  for (const [bytes, marker] of [[null, 'missing'], [new TextEncoder().encode('garbage'), 'damaged'], [new TextEncoder().encode('{"gcb":1,"check":"other"}'), 'other-check'], [new Uint8Array(5000), 'damaged']]) {
    assert.equal((await open(bucket({ extra: { 'repo.json': bytes } }))).damage.marker, marker);
  }
});

test('k missing, too big, or not opening to a usable key ends the open', async () => {
  assert.equal((await refusal(() => open(bucket({ extra: { k: null } })))).why, 'no-key-object');
  assert.equal((await refusal(() => open(bucket({ extra: { k: new Uint8Array(4097) } })))).why, 'not-ours');
  const changed = fixtures.get('k').slice();
  changed[40] ^= 1;
  assert.equal((await refusal(() => open(bucket({ extra: { k: changed } })))).why, 'wrong-code');
});

test('strays are counted and never fetched; a segment of an impossible size, changed, cut or moved is unreadable', async () => {
  const [a, b] = expected.segments.map((s) => s.name);
  const sealedA = fixtures.get(`x/${a}`);
  const flipped = sealedA.slice();
  flipped[100] ^= 1;
  const s3 = bucket({
    extra: {
      'x/.bzEmpty': new Uint8Array(0), [`x/${a.toUpperCase()}`]: sealedA, [`x/${a}0`]: sealedA, 'x/sub/thing': new Uint8Array(3),
      [`x/${'0'.repeat(32)}`]: new Uint8Array(10), [`x/${'1'.repeat(32)}`]: flipped, [`x/${'2'.repeat(32)}`]: sealedA, [`x/${b}`]: fixtures.get(`x/${b}`).subarray(0, 300),
    },
  });
  const lib = await open(s3);
  assert.deepEqual([lib.damage.strays, lib.damage.unreadable, lib.damage.segments], [4, 4, 9]);
  const fetched = asked(s3).filter((k) => k.startsWith('x/'));
  assert.deepEqual(fetched.sort(), [`x/${'1'.repeat(32)}`, `x/${'2'.repeat(32)}`, `x/${a}`, `x/${b}`].sort(), 'only names and sizes a segment can have are fetched');
  assert.ok(lib.entries.length > 0);
});

test('a listing that repeats a token, gives more than a page, or never ends is cut and said to be', async () => {
  const s3 = bucket();
  const page = (keys, token) => `<ListBucketResult><IsTruncated>${token !== null}</IsTruncated>${keys.map((k) => `<Contents><Key>phone/x/${k}</Key><Size>5</Size></Contents>`).join('')}${token === null ? '' : `<NextContinuationToken>${token}</NextContinuationToken>`}</ListBucketResult>`;
  s3.listing = (prefix, token) => (prefix === 'phone/x/' ? page(['.a'], token === null ? 't1' : token === 't1' ? 't2' : 't1') : null);
  assert.equal((await open(s3)).damage.cut, true);
  assert.equal(s3.requests.filter((r) => r.key === null).length, 3);
  s3.listing = (prefix) => (prefix === 'phone/x/' ? page(Array.from({ length: 1001 }, (_, i) => `.s${i}`), null) : null);
  const big = await open(s3);
  assert.deepEqual([big.damage.cut, big.damage.strays], [true, 1000]);
  let n = 0;
  s3.listing = (prefix) => (prefix === 'phone/x/' ? page([], `t${n++}`) : null);
  assert.equal((await open(s3)).damage.cut, true);
  assert.equal(n, 1000);
});

test('the bucket ignoring Range, giving another total, failing or refusing is never read as content', async () => {
  const o = (kind, extra = {}) => ({ kind, ...extra, when: (key) => key?.includes('/o/') });
  for (const [fault, why] of [[o('ignore-range'), 'bad-answer'], [o('wrong-total'), 'damaged'], [o('status', { status: 500 }), 'unreachable'], [o('status', { status: 503 }), 'unreachable'], [o('forbidden'), 'refused']]) {
    const s3 = bucket();
    const lib = await open(s3);
    s3.fault = fault;
    assert.equal((await refusal(() => lib.original(lib.entries.find((e) => e.id === original.id)))).why, why, fault.kind);
  }
  const s3 = bucket();
  s3.fault = { kind: 'forbidden' };
  const e = await refusal(() => open(s3));
  assert.deepEqual([e.why, e.detail], ['refused', 'AccessDenied']);
  assert.equal(s3.requests.length, 1);
});

test('a wrong application key is refused by the bucket, which checks every signature', async () => {
  const s3 = bucket();
  const e = await refusal(() => open(s3, { secret: `${appKey}x` }));
  assert.deepEqual([e.why, e.detail, s3.badSignatures], ['refused', 'SignatureDoesNotMatch', 1]);
});

test('a folder name, an endpoint, a bucket or a region that cannot be used is refused before any request', async () => {
  const s3 = bucket();
  for (const [o, why] of [
    [{ prefix: 'phone/o' }, 'folder'], [{ prefix: 'a/../b' }, 'folder'], [{ endpoint: `http://${s3.host}` }, 'endpoint'], [{ endpoint: '10.0.0.1' }, 'endpoint'],
    [{ endpoint: `${s3.host}:8443` }, 'endpoint'], [{ endpoint: 'localhost' }, 'endpoint'], [{ endpoint: `https://${s3.host}/path` }, 'endpoint'], [{ bucket: 'Photos' }, 'endpoint'],
    [{ bucket: 'a' }, 'endpoint'], [{ region: 'US East' }, 'endpoint'],
  ]) {
    assert.equal((await refusal(() => open(s3, o))).why, why, JSON.stringify(o));
  }
  assert.equal(s3.requests.length, 0);
});

test('a dropped connection or a redirect is a bucket that cannot be reached', async () => {
  const s3 = bucket();
  const e = await refusal(() => open(s3, { fetch: () => Promise.reject(new TypeError('redirect')) }));
  assert.equal(e.why, 'unreachable');
});

test('the listing stops at 10,000 segments, at 20,000 objects and at a token too long to be one, and says it is not whole', async () => {
  const s3 = bucket();
  const page = (keys, token) => `<ListBucketResult><IsTruncated>${token !== null}</IsTruncated>${keys.map((k) => `<Contents><Key>phone/x/${k}</Key><Size>5</Size></Contents>`).join('')}${token === null ? '' : `<NextContinuationToken>${token}</NextContinuationToken>`}</ListBucketResult>`;
  const hex = (n) => n.toString(16).padStart(32, '0');
  let pages = 0;
  s3.listing = (prefix, token) => (prefix === 'phone/x/' ? page(Array.from({ length: 1000 }, (_, i) => hex(pages * 1000 + i)), `p${++pages}`) : null);
  const many = await open(s3);
  assert.deepEqual([many.damage.cut, many.damage.segments, many.damage.unreadable, pages], [true, 10_000, 10_000, 11]);
  pages = 0;
  s3.listing = (prefix) => (prefix === 'phone/x/' ? page(Array.from({ length: 1000 }, (_, i) => `.s${i}`), `p${++pages}`) : null);
  const strays = await open(s3);
  assert.deepEqual([strays.damage.cut, strays.damage.strays, pages], [true, 20_000, 20]);
  s3.listing = (prefix) => (prefix === 'phone/x/' ? page(['.a'], 't'.repeat(1025)) : null);
  const before = s3.requests.length;
  assert.equal((await open(s3)).damage.cut, true);
  assert.equal(s3.requests.slice(before).filter((r) => r.key === null).length, 1);
});

test('a segment that is not its listed size, or sends more than a segment can be, is unreadable and ends nothing', async () => {
  const [a] = expected.segments.map((s) => s.name);
  const s3 = bucket({ extra: { [`x/${'3'.repeat(32)}`]: new Uint8Array(5 * 2 ** 20) } });
  // The listing says 300 bytes for a real segment (a size a segment can have) and 40 for one of 5 MiB.
  const xml = s3.list({ 'list-type': '2', prefix: 'phone/x/' }).replace(/(<Key>phone\/x\/[0-9a-f]+<\/Key><Size>)\d+/g, (m, k) => (k.includes(a) ? `${k}300` : k.includes('3'.repeat(32)) ? `${k}40` : m));
  s3.listing = (prefix) => (prefix === 'phone/x/' ? xml : null);
  const lib = await open(s3);
  assert.deepEqual([lib.damage.unreadable, lib.damage.segments], [2, 3]);
});

test('a thumbnail larger than any of ours is not opened, though it is a good one', async () => {
  const code = await parseCode(expected.code);
  const master = Buffer.from(await openKeyObject(await importIkm(code.secret), fixtures.get('k')));
  const big = seal(master, 2, Buffer.from(original.id, 'hex'), randomBytes(256 * 1024));
  assert.ok(big.length > 256 * 1024);
  const lib = await open(bucket({ extra: { [`t/${original.id}`]: big } }));
  assert.equal((await refusal(() => lib.thumbnail(original.id))).why, 'damaged');
});

// Format 2 (docs/CLOUD_DELETE.md sections 3 and 4): the fixture bucket marked 2, with one more segment of tombstones sealed with its key.
const DAY = 86_400_000;
const NOW = Date.UTC(2026, 11, 29);
const row = (name) => expected.entries.find((e) => e.name === name);

async function deletedFrom(lines) {
  const code = await parseCode(expected.code);
  const master = Buffer.from(await openKeyObject(await importIkm(code.secret), fixtures.get('k')));
  const name = randomBytes(16).toString('hex');
  const plain = Buffer.from(['{"seg":1,"seq":4,"replaces":[]}', ...lines].join('\n'));
  return bucket({ extra: { 'repo.json': new TextEncoder().encode(markerOf(2)), [`x/${name}`]: seal(master, KIND.INDEX, segmentId(name), plain) } });
}

test('a gcb 2 bucket: held and due items are not listed and cannot be read; a later or tied entry, or a damaged tombstone, keeps an item', async () => {
  const tomb = (id, at, pa) => `{"v":2,"k":"del","id":"${id}","at":${at},"pa":${pa}}`;
  const [due, held, older] = [row('IMG_0002.jpg'), row('Screenshot.png'), row('IMG_0005.jpg').older[0]];
  const s3 = await deletedFrom([
    tomb(due.id, NOW - 31 * DAY, NOW - DAY),
    tomb(held.id, NOW - DAY, NOW + 29 * DAY),
    tomb(older.id, NOW - DAY, NOW + 29 * DAY),
    tomb(row('IMG_0003.jpg').id, NOW - DAY, NOW + 29 * DAY), // its rebuilt entry is later (1799000000000)
    tomb(row('IMG_0004.jpg').id, row('IMG_0004.jpg').atMs, NOW), // a tie goes to the entry
    `{"v":2,"k":"del","id":"${original.id}","at":${NOW}}`, // damaged: no pa
    `{"v":2,"k":"move","id":"${original.id}","at":${NOW},"pa":${NOW}}`, // a kind this reader does not know
    tomb('e'.repeat(64), NOW - DAY, NOW - DAY), // an id no entry names
  ]);
  const lib = await open(s3);
  const shown = expected.entries.filter((e) => e !== due && e !== held).map((e) => (e.older.includes(older) ? { ...e, older: [] } : e));
  assert.deepEqual(lib.entries, shown);
  const { stats } = repoFormat2;
  assert.deepEqual(lib.damage, { ...stats, badLines: stats.badLines + 1, damagedTombstones: 1, newer: 1, segments: 3, maxSeq: 4, cut: false, marker: 'ok' });
  const n = s3.requests.length;
  for (const id of [due.id, held.id, older.id]) assert.equal(await lib.thumbnail(id), null, id);
  for (const e of [due, held, older, { id: 'e'.repeat(64) }]) assert.equal((await refusal(() => lib.original(e))).why, 'missing', e.id);
  assert.equal(s3.requests.length, n, 'nothing of a deleted item is asked for');
  assert.equal(sha256(await lib.thumbnail(original.id)), expected.thumbnail.sha256, 'the items that are not deleted still read');
  assert.equal(sha256(await (await lib.original(lib.entries.find((e) => e.id === original.id))).readAll()), original.sha256);
  assert.ok(s3.requests.every((r) => r.method === 'GET'));
});
