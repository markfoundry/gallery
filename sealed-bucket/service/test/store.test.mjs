import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createReadStore, createWriteStore, CFG_ID } from '../src/store.mjs';
import { fakeDynamo } from './fakes.mjs';

const ID = 'c'.repeat(32);
const KEYS = [`s/${ID}`, `o/${'1'.repeat(64)}`];

function setup() {
  const db = fakeDynamo();
  return { db, read: createReadStore({ table: 'shares', send: db.send }), write: createWriteStore({ table: 'shares', send: db.send }) };
}

test('create writes the contract attributes, with a TTL a day after the expiry', async () => {
  const { db, write } = setup();
  assert.equal(await write.create({ id: ID, exp: 1_800_000_123_456, keys: KEYS, created: 1_700_000_000_000 }), true);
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
  const { db, write } = setup();
  await write.create({ id: ID, exp: 0, keys: KEYS, created: 5 });
  assert.equal('ttl' in db.rows.get(ID), false);
  assert.deepEqual(db.rows.get(ID).exp, { N: '0' });
});

test('create answers false for an id that exists, revoked or not, and keeps the first row', async () => {
  const { db, write } = setup();
  await write.create({ id: ID, exp: 0, keys: KEYS, created: 1 });
  assert.equal(await write.create({ id: ID, exp: 0, keys: [`s/${ID}`], created: 2 }), false);
  await write.revoke(ID);
  assert.equal(await write.create({ id: ID, exp: 0, keys: [`s/${ID}`], created: 3 }), false);
  assert.deepEqual(db.rows.get(ID).keys.SS, KEYS);
});

test('other errors from the table are not swallowed', async () => {
  const send = async () => { throw Object.assign(new Error('x'), { name: 'ThrottlingException' }); };
  const read = createReadStore({ table: 't', send });
  const write = createWriteStore({ table: 't', send });
  await assert.rejects(write.create({ id: ID, exp: 0, keys: KEYS, created: 1 }), { name: 'ThrottlingException' });
  await assert.rejects(write.revoke(ID), { name: 'ThrottlingException' });
  await assert.rejects(write.revokeAll(5), { name: 'ThrottlingException' });
  await assert.rejects(read.get(ID), { name: 'ThrottlingException' });
  await assert.rejects(read.revokedBefore(), { name: 'ThrottlingException' });
});

test('get reads strongly consistently and maps the row', async () => {
  const { db, read, write } = setup();
  assert.equal(await read.get(ID), null);
  await write.create({ id: ID, exp: 1_800_000_000_000, keys: KEYS, created: 77 });
  assert.deepEqual(await read.get(ID), { exp: 1_800_000_000_000, created: 77, revoked: false, keys: new Set(KEYS) });
  await read.revokedBefore();
  for (const c of db.calls.filter((x) => x.name === 'GetItem')) assert.equal(c.input.ConsistentRead, true);
});

test('revoke marks the row, and an unknown id changes nothing', async () => {
  const { db, read, write } = setup();
  await write.create({ id: ID, exp: 0, keys: KEYS, created: 1 });
  await write.revoke(ID);
  assert.equal((await read.get(ID)).revoked, true);
  const update = db.calls.find((c) => c.name === 'UpdateItem').input;
  assert.equal(update.ConditionExpression, 'attribute_exists(#id)');
  await write.revoke('d'.repeat(32));
  assert.equal(db.rows.has('d'.repeat(32)), false, 'no tombstone for an unknown id');
});

test('cancel all keeps one time in one row, only moving forward, and never scans', async () => {
  const { db, read, write } = setup();
  assert.equal(await read.revokedBefore(), 0);
  await write.revokeAll(1000);
  assert.equal(await read.revokedBefore(), 1000);
  await write.revokeAll(500);
  assert.equal(await read.revokedBefore(), 1000, 'an older time never lowers it');
  await write.revokeAll(2500);
  assert.equal(await read.revokedBefore(), 2500);
  assert.deepEqual([...db.rows.keys()], [CFG_ID]);
  assert.equal(CFG_ID.length < 32, true, 'no 32-hex id can equal the settings row');
  assert.ok(db.calls.every((c) => c.name !== 'Scan' && c.name !== 'Query'));
  assert.ok(!('ttl' in db.rows.get(CFG_ID)), 'the settings row is never swept');
});

test('a damaged row reads as gone, never as live', async () => {
  const { db, read } = setup();
  db.rows.set(ID, { id: { S: ID }, keys: { SS: KEYS } });
  assert.equal(await read.get(ID), null);
  db.rows.set(ID, { id: { S: ID }, exp: { N: '0' }, created: { N: '1' }, keys: { SS: KEYS } });
  assert.equal((await read.get(ID)).revoked, true, 'a missing revoked flag fails closed');
  db.rows.set(ID, { id: { S: ID }, exp: { N: '0' }, keys: { SS: KEYS }, revoked: { BOOL: false } });
  assert.equal(await read.get(ID), null, 'no created time');
  db.rows.set(CFG_ID, { id: { S: CFG_ID }, revokedBefore: { S: 'soon' } });
  assert.equal(await read.revokedBefore(), Number.POSITIVE_INFINITY, 'a damaged settings row cancels everything');
});
