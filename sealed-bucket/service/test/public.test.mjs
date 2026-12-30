import { test } from 'node:test';
import assert from 'node:assert/strict';
import { harness, shareId, objKey, thumbKey, query, START } from './harness.mjs';

const MIN = 60_000;

test('get: the share answers with its expiry and a presigned manifest URL', async () => {
  const h = harness();
  const exp = START + 2 * 3600_000;
  const id = await h.create({ n: 5, exp, keys: [objKey(1)] });
  const res = await h.pub('GET', `/api/shares/${id}`);
  assert.equal(res.status, 200);
  const { exp: got, manifest } = h.json(res);
  assert.equal(got, exp);
  const url = new URL(manifest);
  assert.equal(url.origin, 'https://s3.test.example');
  assert.equal(url.pathname, `/bkt/pre/s/${id}`);
  const q = query(manifest);
  assert.equal(q['X-Amz-Expires'], '600');
  assert.equal(q['X-Amz-Credential'], 'test-kid/20261229/test-1/s3/aws4_request');
  assert.equal(q['X-Amz-SignedHeaders'], 'host');
  assert.match(q['X-Amz-Signature'], /^[0-9a-f]{64}$/);
  assert.deepEqual(Object.keys(h.json(res)), ['exp', 'manifest']);
});

test('get: a share with no expiry reports exp 0', async () => {
  const h = harness();
  const id = await h.create();
  assert.equal(h.json(await h.pub('GET', `/api/shares/${id}`)).exp, 0);
});

test('get and urls: unknown, revoked, cancelled-all and expired answer the very same 404', async () => {
  const h = harness();
  const live = await h.create({ n: 1, exp: START + 5 * MIN, keys: [objKey(1)] });
  const revoked = await h.create({ n: 2, exp: 0, keys: [objKey(1)] });
  const expired = await h.create({ n: 3, exp: START + 2 * MIN, keys: [objKey(1)] });
  await h.own('DELETE', `/api/owner/shares/${revoked}`);
  h.clock.t += 3 * MIN;
  const cancelled = await h.create({ n: 4, exp: 0, keys: [objKey(1)] });
  const urls = JSON.stringify({ keys: [objKey(1)] });
  const get = (id) => h.pub('GET', `/api/shares/${id}`);
  const post = (id) => h.pub('POST', `/api/shares/${id}/urls`, { body: urls });
  assert.equal((await get(live)).status, 200);
  assert.equal((await get(cancelled)).status, 200);
  await h.own('DELETE', '/api/owner/shares');
  assert.equal((await get(live)).status, 404, 'cancel all took it');
  const unknown = await get(shareId(99));
  assert.equal(unknown.status, 404);
  assert.deepEqual(h.json(unknown), { error: 'gone' });
  for (const id of [revoked, expired, cancelled, live]) assert.deepEqual(await get(id), unknown);
  const unknownPost = await post(shareId(99));
  assert.equal(unknownPost.status, 404);
  for (const id of [revoked, expired, cancelled, live]) assert.deepEqual(await post(id), unknownPost);
  assert.deepEqual(unknownPost, unknown);
});

test('expiry is checked against the clock, exactly: live at exp - 1 ms, gone at exp', async () => {
  const h = harness();
  const exp = START + 5 * MIN;
  const id = await h.create({ exp, keys: [objKey(1)] });
  const keys = JSON.stringify({ keys: [objKey(1)] });
  h.clock.t = exp - 1;
  assert.equal((await h.pub('GET', `/api/shares/${id}`)).status, 200);
  const last = await h.pub('POST', `/api/shares/${id}/urls`, { body: keys });
  assert.equal(last.status, 200);
  assert.equal(h.json(last).ttl, 1, 'one ms left still gives a 1 s URL');
  h.clock.t = exp;
  assert.equal((await h.pub('GET', `/api/shares/${id}`)).status, 404);
  assert.equal((await h.pub('POST', `/api/shares/${id}/urls`, { body: keys })).status, 404);
  assert.equal(h.db.rows.has(id), true, 'the row is still there: the clock decides, not the table sweep');
});

test('urls: a URL for each registered key, valid for min(600 s, what is left)', async () => {
  const h = harness();
  const id = await h.create({ n: 4, exp: START + 5 * MIN, keys: [objKey(1), thumbKey(1)] });
  const res = await h.pub('POST', `/api/shares/${id}/urls`, { body: JSON.stringify({ keys: [objKey(1), thumbKey(1), `s/${id}`] }) });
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
  assert.equal(h.json(await h.pub('POST', `/api/shares/${id}/urls`, { body: JSON.stringify({ keys: [objKey(1)] }) })).ttl, 29);
});

test('urls: a share without expiry and a long one both give 600 s', async () => {
  const h = harness();
  const a = await h.create({ n: 1, exp: 0, keys: [objKey(1)] });
  const b = await h.create({ n: 2, exp: START + 24 * 3600_000, keys: [objKey(1)] });
  for (const id of [a, b]) {
    const res = await h.pub('POST', `/api/shares/${id}/urls`, { body: JSON.stringify({ keys: [objKey(1)] }) });
    assert.equal(h.json(res).ttl, 600);
    assert.equal(query(h.json(res).urls[objKey(1)])['X-Amz-Expires'], '600');
  }
});

test('urls: one key the share did not register fails the whole request, with no partial answer', async () => {
  const h = harness();
  const id = await h.create({ keys: [objKey(1)] });
  const post = (keys) => h.pub('POST', `/api/shares/${id}/urls`, { body: JSON.stringify({ keys }) });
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
  const post = (id2, list) => h.pub('POST', `/api/shares/${id2}/urls`, { body: JSON.stringify({ keys: list }) });
  assert.equal(Object.keys(h.json(await post(id, keys.slice(0, 60))).urls).length, 60);
  const over = await post(id, keys);
  assert.equal(over.status, 400);
  assert.deepEqual(h.json(over), { error: 'invalid' });
  assert.equal((await post(id, [])).status, 400);
  assert.equal((await post(id, ['nope'])).status, 400);
  assert.equal((await post(shareId(99), ['nope'])).status, 400, 'an unknown share: the shape is checked first, so the answer tells nothing');
  assert.equal((await h.pub('POST', `/api/shares/${id}/urls`, { body: '{' })).status, 400);
  assert.equal((await h.pub('POST', `/api/shares/${id}/urls`)).status, 400);
});

test('the settings row cannot be fetched as a share, or written as one', async () => {
  const h = harness();
  await h.own('DELETE', '/api/owner/shares');
  assert.ok(h.db.rows.has('_cfg'));
  for (const id of ['_cfg', 'cfg', '_CFG']) {
    for (const [method, path, body] of [['GET', `/api/shares/${id}`], ['POST', `/api/shares/${id}/urls`, '{"keys":["s/x"]}']]) {
      const res = await h.pub(method, path, { body });
      assert.equal(res.status, 404);
      assert.deepEqual(h.json(res), { error: 'not_found' }, `${method} ${path}`);
    }
    const put = await h.own('PUT', `/api/owner/shares/${id}`, { body: JSON.stringify({ exp: 0, keys: [`s/${id}`] }) });
    assert.equal(put.status, 404);
  }
  assert.ok(!h.db.calls.some((c) => c.input.Key?.id?.S === '_cfg' && c.name === 'GetItem' && c.input.ConsistentRead !== true));
  assert.equal(h.db.calls.filter((c) => c.name === 'PutItem' && c.input.Item.id.S === '_cfg').length, 0, 'nothing wrote the row by PutItem');
});

test('the public function cannot write the table, whatever it is asked', async () => {
  const h = harness();
  const id = await h.create({ keys: [objKey(1)] });
  const writes = () => h.db.calls.filter((c) => c.name !== 'GetItem');
  const before = writes().length;
  for (let i = 0; i < 3; i += 1) {
    await h.pub('GET', `/api/shares/${id}`);
    await h.pub('POST', `/api/shares/${id}/urls`, { body: JSON.stringify({ keys: [objKey(1)] }) });
    for (const [method, path] of [['PUT', `/api/shares/${id}`], ['DELETE', `/api/shares/${id}`], ['DELETE', '/api/shares'], ['PUT', `/api/owner/shares/${id}`], ['DELETE', '/api/owner/shares']]) {
      const res = await h.pub(method, path, { body: '{}', headers: { 'x-gallery-owner': h.token } });
      assert.equal(res.status, 404, `${method} ${path}`);
    }
  }
  assert.equal(writes().length, before);
  assert.deepEqual(h.denied, [], 'it never even tried a write that its role would refuse');
  assert.equal((await h.pub('GET', `/api/shares/${id}`)).status, 200, 'and the share is still live');
});
