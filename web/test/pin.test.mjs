// The pin and viewer-config.json: an address is used only when it is this viewer's own bucket and folder, for the object it should be.
// Every address here is made at run time by share-kit's independent presigner (a presigned-looking text is never written in a file).

import assert from 'node:assert/strict';
import { randomBytes } from 'node:crypto';
import { test } from 'node:test';

import { loadConfig, parseConfig } from '../viewer/lib/config.js';
import { makePinner } from '../viewer/lib/pin.js';
import { encodePath } from '../viewer/lib/uri.js';
import { refusal } from './helpers.mjs';
import { AT, presign } from './share-kit.mjs';

const config = { host: 's3.us-west-004.fake.invalid', bucket: 'photos', prefix: 'my photos/phone/' };
const creds = { region: 'us-west-004', keyId: `key${randomBytes(6).toString('hex')}`, secret: randomBytes(20).toString('base64url') };
const id = randomBytes(32).toString('hex');
const shareId = randomBytes(16).toString('hex');
const make = (over = {}) => presign({ host: config.host, path: `/${config.bucket}/${config.prefix}o/${id}`, ...creds, at: AT, expires: 3600, ...over });
const pin = makePinner(config);
const pinned = (url, key = `o/${id}`) => refusal(async () => pin(url, key)).then((e) => e.why);

test('the address of the right object in the pinned bucket and folder is kept as it is', () => {
  const url = make();
  assert.equal(pin(url, `o/${id}`), url);
  assert.equal(pin(make({ path: `/${config.bucket}/${config.prefix}t/${id}` }), `t/${id}`).includes(`t/${id}`), true);
  assert.equal(pin(make({ path: `/${config.bucket}/${config.prefix}s/${shareId}` }), `s/${shareId}`).includes(`s/${shareId}`), true);
  assert.ok(url.includes('my%20photos'), 'the folder is as it is signed');
});

test('another host, bucket, folder or port is refused', async () => {
  for (const over of [{ host: 'other.fake.invalid' }, { host: `${config.host}:8443` }, { host: `sub.${config.host}` }, { path: `/other/${config.prefix}o/${id}` }, { path: `/${config.bucket}/phone/o/${id}` },
    { path: `/${config.bucket}/${config.prefix}x/o/${id}` }, { path: `/${config.prefix}o/${id}` }, { path: `/${config.bucket}/${config.bucket}/${config.prefix}o/${id}` }]) {
    assert.equal(await pinned(make(over)), 'pin', JSON.stringify(over));
  }
});

test('an address for another object is refused: another id, the thumbnail for the original, the manifest for an item', async () => {
  const other = randomBytes(32).toString('hex');
  assert.equal(await pinned(make({ path: `/${config.bucket}/${config.prefix}o/${other}` })), 'pin');
  assert.equal(await pinned(make({ path: `/${config.bucket}/${config.prefix}t/${id}` })), 'pin');
  assert.equal(await pinned(make({ path: `/${config.bucket}/${config.prefix}s/${shareId}` })), 'pin');
  assert.equal(await pinned(make(), `t/${id}`), 'pin');
  // A manifest address that does not end with s/<its own id>.
  assert.equal(await pinned(make({ path: `/${config.bucket}/${config.prefix}s/${randomBytes(16).toString('hex')}` }), `s/${shareId}`), 'pin');
  assert.equal(await pinned(make({ path: `/${config.bucket}/${config.prefix}o/${id}/x` })), 'pin');
  assert.equal(await pinned(make({ path: `/${config.bucket}/${config.prefix}o/${id}/` })), 'pin');
  assert.equal(await pinned(make({ path: `/${config.bucket}/${config.prefix}o/${id.toUpperCase()}` })), 'pin');
});

test('only https, and http to the same machine only for a page served from there', async () => {
  const http = make({ scheme: 'http' });
  assert.equal(await pinned(http), 'pin');
  assert.equal(await pinned(make().replace('https:', 'ftp:')), 'pin');
  assert.equal(await pinned(make().replace('https:', 'wss:')), 'pin');
  const local = { host: '127.0.0.1:9101', bucket: 'photos', prefix: 'phone/' };
  const here = make({ host: local.host, path: `/photos/phone/o/${id}`, scheme: 'http' });
  assert.equal(makePinner(local, '127.0.0.1')(here, `o/${id}`), here);
  assert.equal(makePinner({ ...local, host: 'localhost:9101' }, 'localhost')(here.replace('127.0.0.1', 'localhost'), `o/${id}`).startsWith('http://localhost:9101/'), true);
  for (const page of ['', 'viewer.invalid', 'd1234.cloudfront.net', 'localhost.evil.example']) {
    assert.equal((await refusal(async () => makePinner(local, page)(here, `o/${id}`))).why, 'pin', `a page on ${page || 'nothing'}`);
  }
  // A loopback page does not make any other http host acceptable.
  assert.equal((await refusal(async () => makePinner(config, '127.0.0.1')(make({ scheme: 'http' }), `o/${id}`))).why, 'pin');
});

test('a user name, a fragment, an odd spelling of the path and a text that is no address are refused', async () => {
  const url = make();
  assert.equal(await pinned(url.replace('https://', 'https://user:pw@')), 'pin');
  assert.equal(await pinned(url.replace('https://', 'https://user@')), 'pin');
  assert.equal(await pinned(`${url}#x`), 'pin');
  assert.equal(await pinned(`${url}#`), 'pin');
  assert.equal(await pinned(url.replace('/o/', '//o/')), 'pin');
  assert.equal(await pinned(url.replace('/o/', '/o%2f')), 'pin');
  // What a browser would normalise (dot segments, a backslash) is what is fetched: the checked address, never the text it came from.
  for (const odd of [url.replace(`/${config.bucket}/`, `/${config.bucket}/%2e%2e/${config.bucket}/`), url.replace('/o/', '/./o/'), url.replace('/o/', '\\o\\')]) assert.equal(pin(odd, `o/${id}`), url);
  for (const bad of ['', 'not a url', '//host/x', '/photos/x', 'https://', 'https:///photos', 'https://[::1', null, undefined, 5]) assert.equal(await pinned(bad), 'pin', String(bad));
});

test('the query is exactly the six fields of a presigned GET, each once', async () => {
  const url = make();
  // Edited through URLSearchParams, so no field is written out as text here.
  const edit = (fn) => {
    const u = new URL(url);
    fn(u.searchParams);
    return u.href;
  };
  const sigOf = new URL(url).searchParams.get('X-Amz-Signature');
  const cases = {
    'an added option': edit((q) => q.append('response-content-type', 'text/html')), 'a repeated field': edit((q) => q.append('X-Amz-Date', q.get('X-Amz-Date'))),
    'a missing signature': edit((q) => q.delete('X-Amz-Signature')), 'a missing expiry': edit((q) => q.delete('X-Amz-Expires')), 'no query': url.split('?')[0],
    'an empty value': edit((q) => q.set('X-Amz-Credential', '')), 'another algorithm': edit((q) => q.set('X-Amz-Algorithm', 'AWS4-HMAC-SHA512')),
    'another signed header': edit((q) => q.set('X-Amz-SignedHeaders', 'host;range')), 'an expiry over 7 days': edit((q) => q.set('X-Amz-Expires', '604801')),
    'an expiry of zero': edit((q) => q.set('X-Amz-Expires', '0')), 'an expiry with a sign': edit((q) => q.set('X-Amz-Expires', '+3600')), 'an expiry with a fraction': edit((q) => q.set('X-Amz-Expires', '60.5')),
    'a date that is not one': edit((q) => q.set('X-Amz-Date', '20261329T103000Z')), 'a signature that is short': edit((q) => q.set('X-Amz-Signature', sigOf.slice(0, -2))),
    'a signature in capitals': edit((q) => q.set('X-Amz-Signature', sigOf.toUpperCase())),
    'a name with another case': edit((q) => { q.set('x-amz-date', q.get('X-Amz-Date')); q.delete('X-Amz-Date'); }),
  };
  for (const [name, bad] of Object.entries(cases)) assert.equal(await pinned(bad), 'pin', name);
  assert.equal(pin(edit((q) => q.set('X-Amz-Expires', '604800')), `o/${id}`).includes('604800'), true, 'seven days is the limit, and allowed');
});

test('the path is compared as it is signed: every byte but the unreserved ones and the slash is escaped', () => {
  const odd = { host: config.host, bucket: 'photos', prefix: 'a b/c+d/é/' };
  const url = presign({ host: odd.host, path: `/photos/${odd.prefix}o/${id}`, ...creds, at: AT, expires: 60 });
  assert.equal(makePinner(odd)(url, `o/${id}`), url);
  assert.equal(encodePath(`/photos/${odd.prefix}`), '/photos/a%20b/c%2Bd/%C3%A9/');
});

const parse = (o) => parseConfig(typeof o === 'string' ? o : JSON.stringify(o), '');

test('the config holds exactly host, bucket and prefix as the deploy writes them, and anything else opens nothing', async () => {
  assert.deepEqual(parse({ host: 'S3.us-west-004.Backblazeb2.com', bucket: 'photos', prefix: 'phone/' }), { host: 's3.us-west-004.backblazeb2.com', bucket: 'photos', prefix: 'phone/' });
  assert.deepEqual(parse({ host: 's3.example.com', bucket: 'my.bucket', prefix: '', other: 1 }), { host: 's3.example.com', bucket: 'my.bucket', prefix: '' });
  const bad = {
    'empty values (the committed copy)': { host: '', bucket: '', prefix: '' }, 'no prefix': { host: 's3.example.com', bucket: 'photos' }, 'no host': { bucket: 'photos', prefix: '' },
    'a number': { host: 's3.example.com', bucket: 'photos', prefix: 5 }, 'a scheme': { host: 'https://s3.example.com', bucket: 'photos', prefix: '' }, 'a path': { host: 's3.example.com/x', bucket: 'photos', prefix: '' },
    'a port': { host: 's3.example.com:9000', bucket: 'photos', prefix: '' }, 'a space': { host: ' s3.example.com', bucket: 'photos', prefix: '' }, 'an address': { host: '10.0.0.1', bucket: 'photos', prefix: '' },
    'a bucket name that is no bucket': { host: 's3.example.com', bucket: 'A_B', prefix: '' }, 'a prefix with no slash': { host: 's3.example.com', bucket: 'photos', prefix: 'phone' },
    'a prefix with a leading slash': { host: 's3.example.com', bucket: 'photos', prefix: '/phone/' }, 'a reserved part': { host: 's3.example.com', bucket: 'photos', prefix: 'o/' }, 'a double slash': { host: 's3.example.com', bucket: 'photos', prefix: 'a//b/' },
    'not an object': [], 'a key twice': '{"host":"s3.example.com","host":"s3.example.org","bucket":"photos","prefix":""}', 'not json': 'host=s3.example.com', empty: '',
  };
  for (const [name, text] of Object.entries(bad)) assert.equal((await refusal(async () => parse(text))).why, 'config', name);
});

test('a host with a port is for a page served from this machine only', async () => {
  const c = { host: '127.0.0.1:9101', bucket: 'photos', prefix: 'phone/' };
  assert.deepEqual(parseConfig(JSON.stringify(c), '127.0.0.1'), c);
  assert.deepEqual(parseConfig(JSON.stringify({ ...c, host: 'localhost:9101' }), 'localhost'), { ...c, host: 'localhost:9101' });
  for (const page of ['', 'viewer.invalid', 'd1234.cloudfront.net']) assert.equal((await refusal(async () => parseConfig(JSON.stringify(c), page))).why, 'config', page);
  assert.equal((await refusal(async () => parseConfig(JSON.stringify({ ...c, host: '10.0.0.1:9101' }), '127.0.0.1'))).why, 'config');
});

test('a config that never arrives fails closed after the time limit', async () => {
  const seen = [];
  const hangs = (url, init) => new Promise((resolve, reject) => {
    seen.push(init.signal);
    init.signal?.addEventListener('abort', () => reject(init.signal.reason));
    setTimeout(() => reject(new Error('never given up on')), 500).unref();
  });
  assert.equal((await refusal(() => loadConfig(hangs, 'viewer-config.json', '', 20))).why, 'config');
  assert.equal(seen[0]?.reason?.name, 'TimeoutError', 'by the time limit the request carried');
});

test('the file is read from the page\'s own origin without cookies or a cache, and a missing or odd one fails closed', async () => {
  const ok = JSON.stringify({ host: 's3.example.com', bucket: 'photos', prefix: '' });
  const asked = [];
  const answer = (body, status = 200) => async (url, init) => (asked.push([url, init]), new Response(body, { status }));
  assert.equal((await loadConfig(answer(ok), 'viewer-config.json', '')).bucket, 'photos');
  assert.deepEqual([asked[0][0], asked[0][1].credentials, asked[0][1].cache], ['viewer-config.json', 'omit', 'no-store']);
  assert.equal((await refusal(() => loadConfig(answer(ok, 404), 'viewer-config.json', ''))).why, 'config');
  assert.equal((await refusal(() => loadConfig(async () => Promise.reject(new TypeError('x')), 'viewer-config.json', ''))).why, 'config');
  assert.equal((await refusal(() => loadConfig(answer('x'.repeat(5000)), 'viewer-config.json', ''))).why, 'config');
  assert.equal((await refusal(() => loadConfig(answer(new Uint8Array([0xff, 0xfe])), 'viewer-config.json', ''))).why, 'config');
});
