import { test } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { harness, shareId, objKey, thumbKey, START } from './harness.mjs';

const MIN = 60_000;

test('ping: the owner gets ok with version 2, anyone else 401', async () => {
  const h = harness();
  const res = await h.own('GET', '/api/owner/ping');
  assert.equal(res.status, 200);
  assert.deepEqual(h.json(res), { ok: true, v: 2 });
  for (const auth of [null, crypto.randomBytes(32).toString('base64url'), 'short', `${h.token}x`, `Bearer ${h.token}`, '']) {
    const r = await h.own('GET', '/api/owner/ping', { auth });
    assert.equal(r.status, 401, String(auth));
    assert.deepEqual(h.json(r), { error: 'unauthorized' });
  }
});

test('the token is read from X-Gallery-Owner only: Authorization is ignored, with or without it', async () => {
  const h = harness();
  const viaAuthorization = [`Bearer ${h.token}`, h.token];
  for (const value of viaAuthorization) {
    const r = await h.own('GET', '/api/owner/ping', { auth: null, headers: { authorization: value } });
    assert.equal(r.status, 401, 'a correct token in Authorization does not count');
  }
  const both = await h.own('GET', '/api/owner/ping', { auth: h.token, headers: { authorization: 'Bearer wrong' } });
  assert.equal(both.status, 200, 'a wrong Authorization does not hurt a right X-Gallery-Owner');
  const upper = await h.own('GET', '/api/owner/ping', { auth: null, headers: { 'X-Gallery-Owner': h.token } });
  assert.equal(upper.status, 200, 'header names are case-insensitive');
});

test('put: 201, then 409 for the same id, also when it is revoked or expired', async () => {
  const h = harness();
  const id = shareId(7);
  const body = JSON.stringify({ exp: START + 5 * MIN, keys: [`s/${id}`, objKey(1), thumbKey(1)] });
  const first = await h.own('PUT', `/api/owner/shares/${id}`, { body });
  assert.equal(first.status, 201);
  assert.deepEqual(h.json(first), { ok: true });
  assert.equal((await h.own('PUT', `/api/owner/shares/${id}`, { body })).status, 409);
  await h.own('DELETE', `/api/owner/shares/${id}`);
  assert.equal((await h.own('PUT', `/api/owner/shares/${id}`, { body })).status, 409, 'revoked');
  h.clock.t += 10 * MIN;
  const fresh = JSON.stringify({ exp: 0, keys: [`s/${id}`] });
  assert.equal((await h.own('PUT', `/api/owner/shares/${id}`, { body: fresh })).status, 409, 'expired');
});

test('put: every rule of the contract, at its edge', async () => {
  const h = harness();
  const put = (o, n = 2) => h.own('PUT', `/api/owner/shares/${shareId(n)}`, { body: typeof o === 'string' ? o : JSON.stringify(o) });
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

test('put: 1001 keys pass, 1002 do not, and the body limit is 256 KB to the byte', async () => {
  const h = harness();
  const id = shareId(3);
  const many = (n) => Array.from({ length: n }, (_, i) => objKey(i + 1));
  assert.equal((await h.own('PUT', `/api/owner/shares/${id}`, { body: JSON.stringify({ exp: 0, keys: [`s/${id}`, ...many(1001)] }) })).status, 400);
  assert.equal((await h.own('PUT', `/api/owner/shares/${id}`, { body: JSON.stringify({ exp: 0, keys: [`s/${id}`, ...many(1000)] }) })).status, 201);
  const id2 = shareId(4);
  const ok = JSON.stringify({ exp: 0, keys: [`s/${id2}`] });
  assert.equal((await h.own('PUT', `/api/owner/shares/${id2}`, { body: ok + ' '.repeat(256 * 1024 - ok.length + 1) })).status, 400, 'one byte over');
  assert.equal((await h.own('PUT', `/api/owner/shares/${id2}`, { body: ok + ' '.repeat(256 * 1024 - ok.length) })).status, 201, 'exactly 256 KB');
});

test('every owner call needs the owner, and the check comes before anything else', async () => {
  const h = harness();
  const id = shareId(1);
  const body = JSON.stringify({ exp: 0, keys: [`s/${id}`] });
  assert.equal((await h.own('PUT', `/api/owner/shares/${id}`, { body, auth: null })).status, 401);
  assert.equal((await h.own('PUT', `/api/owner/shares/${id}`, { body: 'not json', auth: 'x' })).status, 401);
  assert.equal(h.db.rows.size, 0);
  await h.create();
  assert.equal((await h.own('DELETE', `/api/owner/shares/${id}`, { auth: null })).status, 401);
  assert.equal((await h.own('DELETE', '/api/owner/shares', { auth: null })).status, 401);
  assert.equal((await h.pub('GET', `/api/shares/${id}`)).status, 200, 'still live, and nothing was cancelled');
  assert.equal(h.db.rows.has('_cfg'), false);
});

test('delete: 204 at once, idempotent, also for an id that never existed (and then no row is made)', async () => {
  const h = harness();
  const id = await h.create({ keys: [objKey(1)] });
  assert.equal((await h.pub('GET', `/api/shares/${id}`)).status, 200);
  const del = await h.own('DELETE', `/api/owner/shares/${id}`);
  assert.equal(del.status, 204);
  assert.equal(del.body, '');
  assert.equal((await h.pub('GET', `/api/shares/${id}`)).status, 404, 'revoked, the next fetch fails');
  assert.equal((await h.pub('POST', `/api/shares/${id}/urls`, { body: JSON.stringify({ keys: [objKey(1)] }) })).status, 404);
  assert.equal((await h.own('DELETE', `/api/owner/shares/${id}`)).status, 204);
  assert.equal((await h.own('DELETE', `/api/owner/shares/${shareId(77)}`)).status, 204);
  assert.equal(h.db.rows.has(shareId(77)), false);
});

test('cancel all: every share made before now is gone at once, later ones are not', async () => {
  const h = harness();
  const keys = [objKey(1)];
  const a = await h.create({ n: 1, keys });
  h.clock.t += 5000;
  const b = await h.create({ n: 2, exp: START + 24 * 3600_000, keys });
  h.clock.t += 5000;
  const res = await h.own('DELETE', '/api/owner/shares');
  assert.equal(res.status, 204);
  assert.equal(res.body, '');
  const stamp = h.clock.t;
  for (const id of [a, b]) {
    assert.equal((await h.pub('GET', `/api/shares/${id}`)).status, 404);
    assert.equal((await h.pub('POST', `/api/shares/${id}/urls`, { body: JSON.stringify({ keys }) })).status, 404);
  }
  h.clock.t = stamp + 1;
  const c = await h.create({ n: 3, keys });
  assert.equal((await h.pub('GET', `/api/shares/${c}`)).status, 200, 'made after the cancel');
  assert.equal(h.db.rows.size, 4, 'two shares, one new share and the one settings row: nothing was written per share');
  assert.equal(h.db.rows.get(a).revoked.BOOL, false, 'the old rows were not touched');
  assert.equal((await h.own('DELETE', '/api/owner/shares')).status, 204, 'again, later: cancels c too');
  assert.equal((await h.pub('GET', `/api/shares/${c}`)).status, 404);
});

test('cancel all: a share made in the very same millisecond is cancelled too ("at or before")', async () => {
  const h = harness();
  const id = await h.create({});
  assert.equal((await h.own('DELETE', '/api/owner/shares')).status, 204);
  assert.equal((await h.pub('GET', `/api/shares/${id}`)).status, 404);
});

test('cancel all with a lagging clock never moves the time back', async () => {
  const h = harness();
  h.clock.t = START + 100_000;
  await h.own('DELETE', '/api/owner/shares');
  h.clock.t = START;
  assert.equal((await h.own('DELETE', '/api/owner/shares')).status, 204);
  // The stored time is still the later one: a clock between the two cannot make a share (it would be born cancelled).
  h.clock.t = START + 50_000;
  const id = shareId(9);
  const res = await h.own('PUT', `/api/owner/shares/${id}`, { body: JSON.stringify({ exp: 0, keys: [`s/${id}`] }) });
  assert.equal(res.status, 503);
  assert.deepEqual(h.json(res), { error: 'retry' });
});

test('a share is never made at or before the cancel-all time: the owner is told to retry, nothing is stored', async () => {
  const h = harness();
  h.clock.t = START + 100_000;
  await h.own('DELETE', '/api/owner/shares');
  const id = shareId(9);
  const put = () => h.own('PUT', `/api/owner/shares/${id}`, { body: JSON.stringify({ exp: 0, keys: [`s/${id}`] }) });
  for (const t of [START, START + 99_999, START + 100_000]) {
    h.clock.t = t;
    const res = await put();
    assert.equal(res.status, 503, `clock ${t - START}`);
    assert.deepEqual(h.json(res), { error: 'retry' });
  }
  assert.equal(h.db.calls.filter((c) => c.name === 'PutItem' && c.input.Item.id.S === id).length, 0, 'no row was written');
  h.clock.t = START + 100_001;
  assert.equal((await put()).status, 201, 'a clock past the cancel time makes shares again');
  assert.equal((await h.pub('GET', `/api/shares/${id}`)).status, 200);
});

test('with no cancel-all ever made, a share is made at any time, and a damaged settings row refuses every new share', async () => {
  const h = harness();
  h.clock.t = 1;
  assert.equal((await h.own('PUT', `/api/owner/shares/${shareId(3)}`, { body: JSON.stringify({ exp: 0, keys: [`s/${shareId(3)}`] }) })).status, 201);
  h.db.rows.set('_cfg', { id: { S: '_cfg' }, revokedBefore: { S: 'damaged' } });
  const res = await h.own('PUT', `/api/owner/shares/${shareId(4)}`, { body: JSON.stringify({ exp: 0, keys: [`s/${shareId(4)}`] }) });
  assert.equal(res.status, 503);
});
