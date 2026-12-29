import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createStore } from '../src/store.mjs';
import { fakeDynamo } from './fakes.mjs';

const ID = 'c'.repeat(32);
const KEYS = [`s/${ID}`, `o/${'1'.repeat(64)}`];

function setup() {
  const db = fakeDynamo();
  return { db, store: createStore({ table: 'shares', send: db.send }) };
}

test('create writes the contract attributes, with a TTL a day after the expiry', async () => {
  const { db, store } = setup();
  assert.equal(await store.create({ id: ID, exp: 1_800_000_123_456, keys: KEYS, created: 1_700_000_000_000 }), true);
  assert.deepEqual(db.rows.get(ID), {
    id: { S: ID }, exp: { N: '1800000123456' }, revoked: { BOOL: false }, keys: { SS: KEYS }, created: { N: '1700000000000' },
    ttl: { N: String(1_800_000_123 + 86400) },
  });
  const put = db.calls[0];
  assert.equal(put.input.TableName, 'shares');
  assert.equal(put.input.ConditionExpression, 'attribute_not_exists(#id)');
  assert.deepEqual(put.input.ExpressionAttributeNames, { '#id': 'id' });
});

test('create without an expiry writes no ttl attribute', async () => {
  const { db, store } = setup();
  await store.create({ id: ID, exp: 0, keys: KEYS, created: 5 });
  assert.equal('ttl' in db.rows.get(ID), false);
  assert.deepEqual(db.rows.get(ID).exp, { N: '0' });
});

test('create answers false for an id that exists, revoked or not, and keeps the first row', async () => {
  const { db, store } = setup();
  await store.create({ id: ID, exp: 0, keys: KEYS, created: 1 });
  assert.equal(await store.create({ id: ID, exp: 0, keys: [`s/${ID}`], created: 2 }), false);
  await store.revoke(ID);
  assert.equal(await store.create({ id: ID, exp: 0, keys: [`s/${ID}`], created: 3 }), false);
  assert.deepEqual(db.rows.get(ID).keys.SS, KEYS);
});

test('other errors from the table are not swallowed', async () => {
  const store = createStore({ table: 't', send: async () => { throw Object.assign(new Error('x'), { name: 'ThrottlingException' }); } });
  await assert.rejects(store.create({ id: ID, exp: 0, keys: KEYS, created: 1 }), { name: 'ThrottlingException' });
  await assert.rejects(store.get(ID), { name: 'ThrottlingException' });
  await assert.rejects(store.revoke(ID), { name: 'ThrottlingException' });
});

test('get reads strongly consistently and maps the row', async () => {
  const { db, store } = setup();
  assert.equal(await store.get(ID), null);
  await store.create({ id: ID, exp: 1_800_000_000_000, keys: KEYS, created: 1 });
  const share = await store.get(ID);
  assert.deepEqual(share, { exp: 1_800_000_000_000, revoked: false, keys: new Set(KEYS) });
  for (const c of db.calls.filter((x) => x.name === 'GetItem')) assert.equal(c.input.ConsistentRead, true);
});

test('revoke marks the row, and an unknown id changes nothing', async () => {
  const { db, store } = setup();
  await store.create({ id: ID, exp: 0, keys: KEYS, created: 1 });
  await store.revoke(ID);
  assert.equal((await store.get(ID)).revoked, true);
  const update = db.calls.find((c) => c.name === 'UpdateItem').input;
  assert.equal(update.ConditionExpression, 'attribute_exists(#id)');
  await store.revoke('d'.repeat(32));
  assert.equal(db.rows.has('d'.repeat(32)), false, 'no tombstone for an unknown id');
});

test('a damaged row reads as gone, never as live', async () => {
  const { db, store } = setup();
  db.rows.set(ID, { id: { S: ID }, keys: { SS: KEYS } });
  assert.equal(await store.get(ID), null);
  db.rows.set(ID, { id: { S: ID }, exp: { N: '0' }, keys: { SS: KEYS } });
  assert.equal((await store.get(ID)).revoked, true, 'a missing revoked flag fails closed');
});
