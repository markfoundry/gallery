import { test } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { harness, shareId, objKey, START } from './harness.mjs';

const MIN = 60_000;

test('each function knows only its own routes: the public one refuses owner paths, the owner one public paths', async () => {
  const h = harness();
  const id = await h.create({ keys: [objKey(1)] });
  const body = JSON.stringify({ exp: 0, keys: [`s/${shareId(8)}`] });
  const before = h.db.calls.length;
  // Owner paths sent to the public function, with a right token and a right origin secret: nothing happens.
  const ownerPaths = [['GET', '/api/owner/ping'], ['PUT', `/api/owner/shares/${shareId(8)}`], ['DELETE', `/api/owner/shares/${id}`], ['DELETE', '/api/owner/shares']];
  for (const [method, path] of ownerPaths) {
    const res = await h.pub(method, path, { body, headers: { 'x-gallery-owner': h.token } });
    assert.equal(res.status, 404, `public ${method} ${path}`);
    assert.deepEqual(h.json(res), { error: 'not_found' });
  }
  assert.equal(h.db.calls.length, before, 'no table access at all');
  // Public paths sent to the owner function.
  const publicPaths = [['GET', `/api/shares/${id}`], ['POST', `/api/shares/${id}/urls`], ['PUT', `/api/shares/${shareId(8)}`], ['DELETE', `/api/shares/${id}`]];
  for (const [method, path] of publicPaths) {
    const res = await h.own(method, path, { body: JSON.stringify({ keys: [objKey(1)] }) });
    assert.equal(res.status, 404, `owner ${method} ${path}`);
    assert.deepEqual(h.json(res), { error: 'not_found' });
  }
  assert.equal(h.db.calls.length, before);
  assert.equal((await h.pub('GET', `/api/shares/${id}`)).status, 200, 'the share is untouched');
});

test('without the origin secret nothing exists, not even for the owner, and nothing is read', async () => {
  const h = harness();
  const id = await h.create({ keys: [objKey(1)] });
  const before = h.db.calls.length;
  const storeReads = h.ssm.calls.length; // the setup above used the owner function, so its secrets are already cached
  const unknownPath = await h.pub('GET', '/nowhere');
  const requests = [
    ['own', 'GET', '/api/owner/ping', {}], ['own', 'PUT', `/api/owner/shares/${shareId(8)}`, { body: JSON.stringify({ exp: 0, keys: [`s/${shareId(8)}`] }) }],
    ['own', 'DELETE', `/api/owner/shares/${id}`, {}], ['own', 'DELETE', '/api/owner/shares', {}],
    ['pub', 'GET', `/api/shares/${id}`, {}], ['pub', 'POST', `/api/shares/${id}/urls`, { body: JSON.stringify({ keys: [objKey(1)] }) }],
  ];
  for (const [who, method, path, extra] of requests) {
    for (const o of [null, '', 'wrong', `${h.origin}x`, h.origin.slice(1)]) {
      const res = await h[who](method, path, { ...extra, origin: o });
      assert.equal(res.status, 404, `${who} ${method} ${path} ${o}`);
      assert.deepEqual(res.body, unknownPath.body);
    }
  }
  assert.equal(h.db.calls.length, before);
  assert.equal(h.ssm.calls.length, storeReads, 'not even the secret store is asked before the origin secret has been checked');
  assert.equal((await h.pub('GET', `/api/shares/${id}`)).status, 200);
  assert.ok(h.ssm.calls.length > storeReads, 'the counter works: a request that passed the origin check does read the store');
});

test('anything else is the same plain 404 that never echoes the input', async () => {
  const h = harness();
  const marker = 'zq9marker7x';
  const id = await h.create({ n: 0xabc });
  const odd = [
    ['GET', '/'], ['GET', '/api'], ['GET', '/api/'], ['GET', '/api/ping'], ['GET', '/api/shares'], ['GET', `/api/shares/${marker}`],
    ['GET', `/api/shares/${id.toUpperCase()}`], ['GET', `/api/shares/${id}/`], ['GET', `/api/shares/${id}/${marker}`], ['GET', `/${marker}`],
    ['POST', `/api/shares/${marker}/urls`], ['GET', `/api/ping?x=${marker}`], [undefined, undefined],
  ];
  for (const [method, path] of odd) {
    for (const who of ['pub', 'own']) {
      const res = await h[who](method, path, { body: marker, headers: { 'x-extra': marker } });
      assert.equal(res.status, 404, `${who} ${method} ${path}`);
      assert.deepEqual(h.json(res), { error: 'not_found' });
    }
  }
  const ownerOdd = [['GET', '/api/owner'], ['GET', '/api/owner/'], ['GET', '/api/owner/ping/'], ['PUT', '/api/owner/shares'], ['GET', `/api/owner/shares/${marker}`], ['PUT', `/api/owner/shares/${id.toUpperCase()}`]];
  for (const [method, path] of ownerOdd) {
    const res = await h.own(method, path, { body: marker });
    assert.equal(res.status, 404, `${method} ${path}`);
    assert.deepEqual(h.json(res), { error: 'not_found' });
  }
  const wrongPublic = [['PUT', `/api/shares/${id}`], ['POST', `/api/shares/${id}`], ['GET', `/api/shares/${id}/urls`], ['HEAD', `/api/shares/${id}`], ['OPTIONS', `/api/shares/${id}`], ['PATCH', `/api/shares/${id}`]];
  for (const [method, path] of wrongPublic) {
    const res = await h.pub(method, path);
    assert.equal(res.status, 404, `${method} ${path}`);
    assert.deepEqual(h.json(res), { error: 'not_found' });
  }
  const wrongOwner = [['POST', '/api/owner/ping'], ['HEAD', '/api/owner/ping'], ['GET', `/api/owner/shares/${id}`], ['POST', `/api/owner/shares/${id}`], ['GET', '/api/owner/shares'], ['POST', '/api/owner/shares']];
  for (const [method, path] of wrongOwner) assert.equal((await h.own(method, path, { auth: null })).status, 404, `${method} ${path}`);
  for (const r of h.seen) assert.ok(!r.body.includes(marker));
});

test('every response says no-store and no-referrer, and none carries a CORS header', async () => {
  const h = harness();
  const id = await h.create({ keys: [objKey(1)] });
  await h.own('GET', '/api/owner/ping');
  await h.own('GET', '/api/owner/ping', { auth: null });
  await h.pub('GET', `/api/shares/${id}`);
  await h.pub('GET', `/api/shares/${shareId(9)}`);
  await h.own('DELETE', `/api/owner/shares/${id}`);
  await h.own('DELETE', '/api/owner/shares');
  await h.own('POST', '/api/owner/ping');
  await h.pub('GET', '/x', { origin: null });
  await h.pub('POST', `/api/shares/${id}/urls`, { body: '{}' });
  assert.ok(h.seen.length >= 10);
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
  await h.own('GET', '/api/owner/ping');
  assert.deepEqual(calls, [[32, 32], [32, 32]]);
  calls.length = 0;
  await h.pub('GET', `/api/shares/${shareId(1)}`);
  assert.deepEqual(calls, [[32, 32]], 'a public route compares only the origin secret');
});

test('a failing table or secret store answers a generic 500', async () => {
  const boom = async () => { throw new Error(`table down for ${shareId(1)} ${objKey(1)}`); };
  const h = harness({ send: boom });
  const res = await h.pub('GET', `/api/shares/${shareId(1)}`);
  assert.equal(res.status, 500);
  assert.deepEqual(h.json(res), { error: 'server' });
  assert.equal((await h.own('DELETE', `/api/owner/shares/${shareId(1)}`)).status, 500);
  assert.equal((await h.own('DELETE', '/api/owner/shares')).status, 500);
  const h2 = harness();
  delete h2.ssm.params['/stk/b2-app-key'];
  assert.equal((await h2.pub('GET', `/api/shares/${shareId(1)}`)).status, 500, 'a missing key refuses to run');
});

test('the log: one line per request with the route, the status and a duration, never an id, key, token or URL', async (t) => {
  const printed = [];
  for (const m of ['log', 'info', 'warn', 'error', 'debug']) t.mock.method(console, m, (...a) => printed.push(a.join(' ')));
  const h = harness();
  const id = shareId(0xabc123);
  const k1 = objKey(0xdef456);
  const sent = [];
  const note = async (p) => { const r = await p; sent.push(r.body); return r; };
  await note(h.own('GET', '/api/owner/ping'));
  await note(h.own('PUT', `/api/owner/shares/${id}`, { body: JSON.stringify({ exp: START + 5 * MIN, keys: [`s/${id}`, k1] }) }));
  const got = await note(h.pub('GET', `/api/shares/${id}`));
  const urls = await note(h.pub('POST', `/api/shares/${id}/urls`, { body: JSON.stringify({ keys: [k1] }) }));
  await note(h.own('GET', '/api/owner/ping', { auth: 'wrong-token-value' }));
  await note(h.pub('POST', `/api/shares/${id}/urls`, { body: JSON.stringify({ keys: [objKey(5)] }) }));
  await note(h.own('DELETE', `/api/owner/shares/${id}`));
  await note(h.own('DELETE', '/api/owner/shares'));
  await note(h.pub('GET', `/api/shares/${id}/nothing`, { origin: 'wrong-origin-value' }));
  const lines = [...h.logs, ...printed];
  assert.equal(h.logs.length, 9);
  assert.equal(printed.length, 0, 'the handlers print nothing themselves');
  const text = lines.join('\n');
  const secrets = [id, k1, h.token, h.origin, 'wrong-token-value', 'wrong-origin-value', 'test-app', 'test-kid', 's3.test.example', 'bkt/pre',
    new URL(h.json(got).manifest).searchParams.get('X-Amz-Signature'), ...Object.values(h.json(urls).urls), 'X-Amz', 'https://', '_cfg'];
  for (const s of secrets) assert.ok(!text.includes(s), `logged: ${s.slice(0, 12)}`);
  for (const line of h.logs) assert.match(line, /^\{"route":"[a-z_]+","status":\d{3},"ms":\d+\}$/);
  assert.deepEqual(h.logs.map((l) => JSON.parse(l).route), ['ping', 'put_share', 'get_share', 'post_urls', 'ping', 'post_urls', 'delete_share', 'delete_all', 'unknown']);
  assert.equal(sent.length, 9);
});

test('the log line of a crash holds no error text', async () => {
  const id = shareId(0xfeed);
  const h = harness({ send: async () => { throw new Error(`secret detail ${id}`); } });
  assert.equal((await h.pub('GET', `/api/shares/${id}`)).status, 500);
  assert.deepEqual(h.logs.map((l) => JSON.parse(l)), [{ route: 'get_share', status: 500, ms: 0 }]);
  assert.ok(!h.logs.join('').includes('secret detail'));
});
