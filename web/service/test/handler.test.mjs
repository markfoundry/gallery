import { test } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { harness, shareId, objKey, thumbKey, query, START } from './harness.mjs';

const MIN = 60_000;

test('ping: the owner gets ok, anyone else 401', async () => {
  const h = harness();
  const res = await h.call('GET', '/api/ping');
  assert.equal(res.status, 200);
  assert.deepEqual(h.json(res), { ok: true, v: 1 });
  const bad = [null, crypto.randomBytes(32).toString('base64url'), 'short', `${h.token}x`];
  for (const auth of bad) {
    const r = await h.call('GET', '/api/ping', { auth });
    assert.equal(r.status, 401, String(auth));
    assert.deepEqual(h.json(r), { error: 'unauthorized' });
  }
  assert.equal((await h.call('GET', '/api/ping', { auth: null, headers: { authorization: h.token } })).status, 401, 'no Bearer word');
});

test('put: 201, then 409 for the same id, also when it is revoked or expired', async () => {
  const h = harness();
  const id = shareId(7);
  const body = JSON.stringify({ exp: START + 5 * MIN, keys: [`s/${id}`, objKey(1), thumbKey(1)] });
  const first = await h.call('PUT', `/api/shares/${id}`, { body });
  assert.equal(first.status, 201);
  assert.deepEqual(h.json(first), { ok: true });
  const again = await h.call('PUT', `/api/shares/${id}`, { body });
  assert.equal(again.status, 409);
  await h.call('DELETE', `/api/shares/${id}`);
  assert.equal((await h.call('PUT', `/api/shares/${id}`, { body })).status, 409, 'revoked');
  h.clock.t += 10 * MIN;
  const fresh = JSON.stringify({ exp: 0, keys: [`s/${id}`] });
  assert.equal((await h.call('PUT', `/api/shares/${id}`, { body: fresh })).status, 409, 'expired');
});

test('put: every rule of the contract, at its edge', async () => {
  const h = harness();
  const put = (o, n = 2) => h.call('PUT', `/api/shares/${shareId(n)}`, { body: typeof o === 'string' ? o : JSON.stringify(o) });
  const own = `s/${shareId(2)}`;
  assert.equal((await put({ exp: START + MIN - 1, keys: [own] })).status, 400, 'under 60 s');
  assert.equal((await put({ exp: START + MIN, keys: [own] }, 3)).status, 400, 'a different id: the manifest key is not its own');
  assert.equal((await put({ exp: START + MIN, keys: [own] })).status, 201, '60 s exactly');
  const ten = 10 * 365 * 24 * 3600 * 1000;
  assert.equal((await put({ exp: START + ten + 1, keys: [`s/${shareId(4)}`] }, 4)).status, 400, 'over ten years');
  assert.equal((await put({ exp: START + ten, keys: [`s/${shareId(4)}`] }, 4)).status, 201, 'ten years exactly');
  assert.equal((await put({ exp: 0, keys: [`s/${shareId(5)}`] }, 5)).status, 201, 'no expiry');
  for (const bad of ['', '{', '[]', 'null', '{"keys":["x"]}', { exp: 0, keys: [] }, { exp: 0, keys: [objKey(1)] }, { exp: 'soon', keys: [own] }]) {
    const r = await put(bad, 9);
    assert.equal(r.status, 400, JSON.stringify(bad));
    assert.deepEqual(h.json(r), { error: 'invalid' });
  }
  assert.equal(h.db.rows.has(shareId(9)), false);
});

test('put: 2001 keys pass, 2002 do not, and the body limit is 256 KB to the byte', async () => {
  const h = harness();
  const id = shareId(3);
  const many = (n) => Array.from({ length: n }, (_, i) => objKey(i + 1));
  assert.equal((await h.call('PUT', `/api/shares/${id}`, { body: JSON.stringify({ exp: 0, keys: [`s/${id}`, ...many(2001)] }) })).status, 400);
  assert.equal((await h.call('PUT', `/api/shares/${id}`, { body: JSON.stringify({ exp: 0, keys: [`s/${id}`, ...many(2000)] }) })).status, 201);
  const id2 = shareId(4);
  const ok = JSON.stringify({ exp: 0, keys: [`s/${id2}`] });
  assert.equal((await h.call('PUT', `/api/shares/${id2}`, { body: ok + ' '.repeat(256 * 1024 - ok.length + 1) })).status, 400, 'one byte over');
  assert.equal((await h.call('PUT', `/api/shares/${id2}`, { body: ok + ' '.repeat(256 * 1024 - ok.length) })).status, 201, 'exactly 256 KB');
});

test('put and delete need the owner, and the check comes before anything else', async () => {
  const h = harness();
  const id = shareId(1);
  const body = JSON.stringify({ exp: 0, keys: [`s/${id}`] });
  assert.equal((await h.call('PUT', `/api/shares/${id}`, { body, auth: null })).status, 401);
  assert.equal((await h.call('PUT', `/api/shares/${id}`, { body: 'not json', auth: 'x' })).status, 401);
  assert.equal(h.db.rows.size, 0);
  await h.create();
  assert.equal((await h.call('DELETE', `/api/shares/${id}`, { auth: null })).status, 401);
  assert.equal((await h.call('GET', `/api/shares/${id}`, { auth: null })).status, 200, 'still live, and the public read needs no token');
});

test('get: the share answers with its expiry and a presigned manifest URL', async () => {
  const h = harness();
  const exp = START + 2 * 3600_000;
  const id = await h.create({ n: 5, exp, keys: [objKey(1)] });
  const res = await h.call('GET', `/api/shares/${id}`, { auth: null });
  assert.equal(res.status, 200);
  const { exp: got, manifest } = h.json(res);
  assert.equal(got, exp);
  const url = new URL(manifest);
  assert.equal(url.origin, 'https://s3.test.example');
  assert.equal(url.pathname, `/bkt/pre/s/${id}`);
  const q = query(manifest);
  assert.equal(q['X-Amz-Expires'], '600');
  assert.equal(q['X-Amz-Credential'], `test-kid/20261229/test-1/s3/aws4_request`);
  assert.equal(q['X-Amz-SignedHeaders'], 'host');
  assert.match(q['X-Amz-Signature'], /^[0-9a-f]{64}$/);
  assert.deepEqual(Object.keys(h.json(res)), ['exp', 'manifest']);
});

test('get: a share with no expiry reports exp 0', async () => {
  const h = harness();
  const id = await h.create();
  assert.equal(h.json(await h.call('GET', `/api/shares/${id}`, { auth: null })).exp, 0);
});

test('get and urls: unknown, revoked and expired answer the very same 404', async () => {
  const h = harness();
  const live = await h.create({ n: 1, exp: START + 5 * MIN, keys: [objKey(1)] });
  const revoked = await h.create({ n: 2, exp: 0, keys: [objKey(1)] });
  const expired = await h.create({ n: 3, exp: START + 2 * MIN, keys: [objKey(1)] });
  await h.call('DELETE', `/api/shares/${revoked}`);
  h.clock.t += 3 * MIN;
  const urls = JSON.stringify({ keys: [objKey(1)] });
  const get = (id) => h.call('GET', `/api/shares/${id}`, { auth: null });
  const post = (id) => h.call('POST', `/api/shares/${id}/urls`, { auth: null, body: urls });
  assert.equal((await get(live)).status, 200);
  const unknown = await get(shareId(99));
  assert.equal(unknown.status, 404);
  assert.deepEqual(h.json(unknown), { error: 'gone' });
  for (const id of [revoked, expired]) assert.deepEqual(await get(id), unknown);
  const unknownPost = await post(shareId(99));
  assert.equal(unknownPost.status, 404);
  for (const id of [revoked, expired]) assert.deepEqual(await post(id), unknownPost);
  assert.deepEqual(unknownPost, unknown);
});

test('expiry is checked against the clock, exactly: live at exp - 1 ms, gone at exp', async () => {
  const h = harness();
  const exp = START + 5 * MIN;
  const id = await h.create({ exp, keys: [objKey(1)] });
  const keys = JSON.stringify({ keys: [objKey(1)] });
  h.clock.t = exp - 1;
  assert.equal((await h.call('GET', `/api/shares/${id}`, { auth: null })).status, 200);
  const last = await h.call('POST', `/api/shares/${id}/urls`, { auth: null, body: keys });
  assert.equal(last.status, 200);
  assert.equal(h.json(last).ttl, 1, 'one ms left still gives a 1 s URL');
  h.clock.t = exp;
  assert.equal((await h.call('GET', `/api/shares/${id}`, { auth: null })).status, 404);
  assert.equal((await h.call('POST', `/api/shares/${id}/urls`, { auth: null, body: keys })).status, 404);
  assert.equal(h.db.rows.has(id), true, 'the row is still there: the clock decides, not the table sweep');
});

test('delete: 204 at once, idempotent, also for an id that never existed (and then no row is made)', async () => {
  const h = harness();
  const id = await h.create({ keys: [objKey(1)] });
  assert.equal((await h.call('GET', `/api/shares/${id}`, { auth: null })).status, 200);
  const del = await h.call('DELETE', `/api/shares/${id}`);
  assert.equal(del.status, 204);
  assert.equal(del.body, '');
  assert.equal((await h.call('GET', `/api/shares/${id}`, { auth: null })).status, 404, 'revoked, the next fetch fails');
  assert.equal((await h.call('POST', `/api/shares/${id}/urls`, { auth: null, body: JSON.stringify({ keys: [objKey(1)] }) })).status, 404);
  assert.equal((await h.call('DELETE', `/api/shares/${id}`)).status, 204);
  assert.equal((await h.call('DELETE', `/api/shares/${shareId(77)}`)).status, 204);
  assert.equal(h.db.rows.has(shareId(77)), false);
});

test('urls: a URL for each registered key, valid for min(600 s, what is left)', async () => {
  const h = harness();
  const id = await h.create({ n: 4, exp: START + 5 * MIN, keys: [objKey(1), thumbKey(1)] });
  const res = await h.call('POST', `/api/shares/${id}/urls`, { auth: null, body: JSON.stringify({ keys: [objKey(1), thumbKey(1), `s/${id}`] }) });
  assert.equal(res.status, 200);
  const { urls, ttl } = h.json(res);
  assert.equal(ttl, 300);
  assert.deepEqual(Object.keys(urls), [objKey(1), thumbKey(1), `s/${id}`]);
  for (const [key, url] of Object.entries(urls)) {
    assert.equal(new URL(url).pathname, `/bkt/pre/${key}`);
    assert.equal(query(url)['X-Amz-Expires'], '300');
  }
  assert.equal(new Set(Object.values(urls)).size, 3);
  h.clock.t += 4 * MIN + 30_500;
  assert.equal(h.json(await h.call('POST', `/api/shares/${id}/urls`, { auth: null, body: JSON.stringify({ keys: [objKey(1)] }) })).ttl, 29);
});

test('urls: a share without expiry and a long one both give 600 s', async () => {
  const h = harness();
  const a = await h.create({ n: 1, exp: 0, keys: [objKey(1)] });
  const b = await h.create({ n: 2, exp: START + 24 * 3600_000, keys: [objKey(1)] });
  for (const id of [a, b]) {
    const res = await h.call('POST', `/api/shares/${id}/urls`, { auth: null, body: JSON.stringify({ keys: [objKey(1)] }) });
    assert.equal(h.json(res).ttl, 600);
    assert.equal(query(h.json(res).urls[objKey(1)])['X-Amz-Expires'], '600');
  }
});

test('urls: one key the share did not register fails the whole request, with no partial answer', async () => {
  const h = harness();
  const id = await h.create({ keys: [objKey(1)] });
  const post = (keys) => h.call('POST', `/api/shares/${id}/urls`, { auth: null, body: JSON.stringify({ keys }) });
  const res = await post([objKey(1), objKey(2)]);
  assert.equal(res.status, 404);
  assert.deepEqual(h.json(res), { error: 'gone' });
  assert.equal((await post([thumbKey(1)])).status, 404, 'same hash, other kind');
  assert.equal((await post([`s/${shareId(50)}`])).status, 404, 'another share manifest');
  assert.equal((await post([objKey(1), objKey(1)])).status, 200, 'a repeated key is harmless');
});

test('urls: 60 keys pass, 61 or none are refused, and a bad shape is a 400 whatever the share', async () => {
  const h = harness();
  const keys = Array.from({ length: 61 }, (_, i) => objKey(i + 1));
  const id = await h.create({ keys });
  const post = (id2, list) => h.call('POST', `/api/shares/${id2}/urls`, { auth: null, body: JSON.stringify({ keys: list }) });
  assert.equal((await post(id, keys.slice(0, 60))).status, 200);
  assert.equal(Object.keys(h.json(await post(id, keys.slice(0, 60))).urls).length, 60);
  const over = await post(id, keys);
  assert.equal(over.status, 400);
  assert.deepEqual(h.json(over), { error: 'invalid' });
  assert.equal((await post(id, [])).status, 400);
  assert.equal((await post(id, ['nope'])).status, 400);
  assert.equal((await post(shareId(99), ['nope'])).status, 400, 'an unknown share: the shape is checked first, so the answer tells nothing');
  assert.equal((await h.call('POST', `/api/shares/${id}/urls`, { auth: null, body: '{' })).status, 400);
  assert.equal((await h.call('POST', `/api/shares/${id}/urls`, { auth: null })).status, 400);
});

test('without the origin secret nothing exists, not even for the owner, and nothing is read', async () => {
  const h = harness();
  const id = await h.create({ keys: [objKey(1)] });
  const before = h.db.calls.length;
  const unknownPath = await h.call('GET', '/nowhere', { auth: null });
  const requests = [
    ['GET', '/api/ping', {}], ['PUT', `/api/shares/${shareId(8)}`, { body: JSON.stringify({ exp: 0, keys: [`s/${shareId(8)}`] }) }],
    ['DELETE', `/api/shares/${id}`, {}], ['GET', `/api/shares/${id}`, {}],
    ['POST', `/api/shares/${id}/urls`, { body: JSON.stringify({ keys: [objKey(1)] }) }],
  ];
  for (const [method, path, extra] of requests) {
    for (const o of [null, '', 'wrong', `${h.origin}x`, h.origin.slice(1)]) {
      const res = await h.call(method, path, { ...extra, origin: o });
      assert.equal(res.status, 404, `${method} ${path} ${o}`);
      assert.deepEqual(res.body, unknownPath.body);
    }
  }
  assert.equal(h.db.calls.length, before);
  assert.equal((await h.call('GET', `/api/shares/${id}`, { auth: null })).status, 200);
});

test('anything else is a plain 404 or 405 that never echoes the input', async () => {
  const h = harness();
  const marker = 'zq9marker7x';
  const id = await h.create({ n: 0xabc });
  const odd = [
    ['GET', '/'], ['GET', '/api'], ['GET', '/api/'], ['GET', '/api/ping/'], ['GET', '/api/shares'], ['GET', `/api/shares/${marker}`],
    ['GET', `/api/shares/${id.toUpperCase()}`], ['GET', `/api/shares/${id}/`], ['GET', `/api/shares/${id}/${marker}`], ['GET', `/${marker}`],
    ['POST', `/api/shares/${marker}/urls`], ['GET', '/api/ping?x=' + marker], [undefined, undefined],
  ];
  for (const [method, path] of odd) {
    const res = await h.call(method, path, { body: marker, headers: { 'x-extra': marker } });
    assert.equal(res.status, 404, `${method} ${path}`);
    assert.deepEqual(h.json(res), { error: 'not_found' });
  }
  const wrong = [['POST', '/api/ping'], ['HEAD', '/api/ping'], ['PUT', `/api/shares/${id}/urls`], ['GET', `/api/shares/${id}/urls`],
    ['POST', `/api/shares/${id}`], ['PATCH', `/api/shares/${id}`], ['OPTIONS', `/api/shares/${id}`]];
  for (const [method, path] of wrong) {
    const res = await h.call(method, path, { auth: null });
    assert.equal(res.status, 405, `${method} ${path}`);
    assert.deepEqual(h.json(res), { error: 'method' });
  }
  for (const r of h.seen) assert.ok(!r.body.includes(marker));
});

test('every response says no-store and no-referrer, and none carries a CORS header', async () => {
  const h = harness();
  const id = await h.create({ keys: [objKey(1)] });
  await h.call('GET', '/api/ping');
  await h.call('GET', '/api/ping', { auth: null });
  await h.call('GET', `/api/shares/${id}`, { auth: null });
  await h.call('GET', `/api/shares/${shareId(9)}`, { auth: null });
  await h.call('DELETE', `/api/shares/${id}`);
  await h.call('POST', '/api/ping');
  await h.call('GET', '/x', { origin: null });
  await h.call('POST', `/api/shares/${id}/urls`, { auth: null, body: '{}' });
  assert.ok(h.seen.length >= 9);
  for (const r of h.seen) {
    assert.equal(r.headers['cache-control'], 'no-store');
    assert.equal(r.headers['referrer-policy'], 'no-referrer');
    assert.deepEqual(Object.keys(r.headers).filter((k) => k.startsWith('access-control-')), []);
    if (r.status !== 204) assert.match(r.headers['content-type'], /^application\/json/);
  }
});

test('owner and origin comparisons go through timingSafeEqual on 32-byte digests', async (t) => {
  const h = harness();
  const calls = [];
  const real = crypto.timingSafeEqual;
  t.mock.method(crypto, 'timingSafeEqual', (a, b) => { calls.push([a.length, b.length]); return real(a, b); });
  await h.call('GET', '/api/ping');
  assert.deepEqual(calls, [[32, 32], [32, 32]]);
  calls.length = 0;
  await h.call('GET', '/api/shares/' + shareId(1), { auth: null });
  assert.deepEqual(calls, [[32, 32]], 'a public route compares only the origin secret');
});

test('a failing table or secret store answers a generic 500', async () => {
  const boom = async () => { throw new Error(`table down for ${shareId(1)} ${objKey(1)}`); };
  const h = harness({ send: boom });
  const res = await h.call('GET', `/api/shares/${shareId(1)}`, { auth: null });
  assert.equal(res.status, 500);
  assert.deepEqual(h.json(res), { error: 'server' });
  assert.equal((await h.call('DELETE', `/api/shares/${shareId(1)}`)).status, 500);
  const h2 = harness();
  h2.ssm.params['/stk/origin-secret'] = 'short';
  assert.equal((await h2.call('GET', '/api/ping')).status, 500, 'a short origin secret refuses to run');
});

test('the log: one line per request with the route, the status and a duration, never an id, key, token or URL', async (t) => {
  const printed = [];
  for (const m of ['log', 'info', 'warn', 'error', 'debug']) t.mock.method(console, m, (...a) => printed.push(a.join(' ')));
  const h = harness();
  const id = shareId(0xabc123);
  const k1 = objKey(0xdef456);
  const sent = [];
  const call = async (...a) => { const r = await h.call(...a); sent.push(r.body); return r; };
  await call('GET', '/api/ping');
  await call('PUT', `/api/shares/${id}`, { body: JSON.stringify({ exp: START + 5 * MIN, keys: [`s/${id}`, k1] }) });
  const got = await call('GET', `/api/shares/${id}`, { auth: null });
  const urls = await call('POST', `/api/shares/${id}/urls`, { auth: null, body: JSON.stringify({ keys: [k1] }) });
  await call('GET', `/api/shares/${id}`, { auth: 'wrong-token-value' });
  await call('POST', `/api/shares/${id}/urls`, { auth: null, body: JSON.stringify({ keys: [objKey(5)] }) });
  await call('DELETE', `/api/shares/${id}`);
  await call('GET', `/api/shares/${id}/nothing`, { origin: 'wrong-origin-value' });
  const lines = [...h.logs, ...printed];
  assert.equal(h.logs.length, 8);
  assert.equal(printed.length, 0, 'the handler prints nothing itself');
  const text = lines.join('\n');
  const secrets = [id, k1, h.token, h.origin, 'wrong-token-value', 'wrong-origin-value', 'test-app', 'test-kid', 's3.test.example', 'bkt/pre',
    new URL(h.json(got).manifest).searchParams.get('X-Amz-Signature'), ...Object.values(h.json(urls).urls), 'X-Amz', 'https://'];
  for (const s of secrets) assert.ok(!text.includes(s), `logged: ${s.slice(0, 12)}`);
  for (const line of h.logs) assert.match(line, /^\{"route":"[a-z_]+","status":\d{3},"ms":\d+\}$/);
  assert.deepEqual(h.logs.map((l) => JSON.parse(l).route), ['ping', 'put_share', 'get_share', 'post_urls', 'get_share', 'post_urls', 'delete_share', 'unknown']);
  assert.ok(sent.length === 8);
});

test('the log line of a crash holds no error text, and logging itself cannot fail a request', async () => {
  const id = shareId(0xfeed);
  const h = harness({ send: async () => { throw new Error(`secret detail ${id}`); } });
  assert.equal((await h.call('GET', `/api/shares/${id}`, { auth: null })).status, 500);
  assert.deepEqual(h.logs.map((l) => JSON.parse(l)), [{ route: 'get_share', status: 500, ms: 0 }]);
  assert.ok(!h.logs.join('').includes('secret detail'));
});
