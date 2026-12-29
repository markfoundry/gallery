import { test } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { createEntry } from '../src/index.mjs';
import { parseConfig } from '../src/config.mjs';
import { fromEvent, toResult } from '../src/lambda.mjs';
import { fakeDynamo, fakeSsm } from './fakes.mjs';
import { shareId, objKey, sha256 } from './harness.mjs';

const ENV = { STACK_NAME: 'gallery-share', TABLE_NAME: 'gallery-share-ShareTable-ABC', B2_ENDPOINT: 's3.test.example', B2_REGION: 'test-1', B2_BUCKET: 'bkt', KEY_PREFIX: 'pre/' };

function wire() {
  const token = crypto.randomBytes(32).toString('base64url');
  const origin = crypto.randomBytes(24).toString('base64url');
  const db = fakeDynamo();
  const ssm = fakeSsm({
    '/gallery-share/b2-key-id': 'test-kid', '/gallery-share/b2-app-key': 'test-app',
    '/gallery-share/owner-token-sha256': sha256(token), '/gallery-share/origin-secret': origin,
  });
  const client = (send) => class { send(command) { return send(command.name, command.input); } };
  const sdk = (clientName, send, commands) => ({ [clientName]: client(send), ...Object.fromEntries(commands.map((c) => [`${c}Command`, class { constructor(input) { this.name = c; this.input = input; } }])) });
  const load = async (name) => (name.includes('dynamodb') ? sdk('DynamoDBClient', db.send, ['GetItem', 'PutItem', 'UpdateItem']) : sdk('SSMClient', ssm.send, ['GetParameters']));
  const logs = [];
  const entry = createEntry({ env: ENV, load, now: () => Date.parse('2026-12-29T10:00:00Z'), log: (l) => logs.push(l) });
  const event = (method, path, { body, headers = {}, b64 = false } = {}) => ({
    rawPath: path, requestContext: { http: { method } }, isBase64Encoded: b64,
    body: b64 && body ? Buffer.from(body).toString('base64') : body, headers: { 'X-Origin-Secret': origin, Authorization: `Bearer ${token}`, ...headers },
  });
  return { entry, event, logs, db, token, origin };
}

test('a Function URL event goes in, a Function URL response comes out, SDK commands by name', async () => {
  const w = wire();
  const ping = await w.entry(w.event('GET', '/api/ping'));
  assert.equal(ping.statusCode, 200);
  assert.equal(ping.body, '{"ok":true,"v":1}');
  assert.equal(ping.headers['cache-control'], 'no-store');
  const id = shareId(0xa1);
  const body = JSON.stringify({ exp: 0, keys: [`s/${id}`, objKey(1)] });
  assert.equal((await w.entry(w.event('PUT', `/api/shares/${id}`, { body, b64: true }))).statusCode, 201, 'a base64 body is decoded');
  const got = await w.entry(w.event('GET', `/api/shares/${id}`, { headers: { Authorization: 'x' } }));
  assert.equal(got.statusCode, 200);
  assert.ok(JSON.parse(got.body).manifest.startsWith(`https://s3.test.example/bkt/pre/s/${id}?`));
  assert.deepEqual(w.db.calls.map((c) => c.name), ['PutItem', 'GetItem']);
  assert.equal(w.logs.length, 3);
});

test('a setup failure answers 500 with no detail, and the next request tries setup again', async () => {
  const w = wire();
  let loads = 0;
  const entry = createEntry({
    env: ENV, now: () => 0, log: (l) => w.logs.push(l),
    load: async () => { loads += 1; throw new Error(`cannot load ${ENV.B2_BUCKET}`); },
  });
  const res = await entry(w.event('GET', '/api/ping'));
  assert.equal(res.statusCode, 500);
  assert.equal(res.body, '{"error":"server"}');
  assert.deepEqual(w.logs.map((l) => JSON.parse(l)), [{ route: 'init', status: 500, ms: 0 }]);
  assert.equal((await entry(w.event('GET', '/api/ping'))).statusCode, 500);
  assert.equal(loads, 4, 'two SDK modules per attempt, one attempt per request');
  assert.equal(w.logs.length, 2);
});

test('a bad environment is refused without echoing a value', () => {
  assert.deepEqual(parseConfig(ENV), {
    table: ENV.TABLE_NAME, ssmPrefix: '/gallery-share', endpoint: 's3.test.example', region: 'test-1', bucket: 'bkt', prefix: 'pre/',
  });
  assert.equal(parseConfig({ ...ENV, KEY_PREFIX: undefined }).prefix, '');
  const secretish = 'leaky-value-zq';
  const bad = [
    { STACK_NAME: undefined }, { STACK_NAME: '9x' }, { TABLE_NAME: 'x' }, { B2_ENDPOINT: `https://${secretish}` }, { B2_ENDPOINT: 'a b' },
    { B2_REGION: 'US West' }, { B2_BUCKET: 'A' }, { B2_BUCKET: undefined }, { KEY_PREFIX: `${secretish}` }, { KEY_PREFIX: '/abs/' }, { KEY_PREFIX: 'a\\b/' },
    { KEY_PREFIX: 'a//b/' }, { KEY_PREFIX: `${'x'.repeat(101)}/` },
  ];
  for (const over of bad) {
    assert.throws(() => parseConfig({ ...ENV, ...over }), (e) => e.message === 'bad configuration', JSON.stringify(over));
  }
  assert.ok(parseConfig({ ...ENV, KEY_PREFIX: `${'x'.repeat(100)}/` }));
});

test('event glue: headers are lower-cased, a missing body is empty, a bad event does not throw', () => {
  assert.deepEqual(fromEvent({ rawPath: '/api/ping', requestContext: { http: { method: 'GET' } }, headers: { 'X-A': 'b', c: 1 } }), {
    method: 'GET', path: '/api/ping', headers: { 'x-a': 'b', c: '1' }, body: '',
  });
  assert.deepEqual(fromEvent(undefined), { method: undefined, path: undefined, headers: {}, body: '' });
  assert.deepEqual(toResult({ status: 204, headers: { a: 'b' }, body: '' }), { statusCode: 204, headers: { a: 'b' }, body: '' });
});
