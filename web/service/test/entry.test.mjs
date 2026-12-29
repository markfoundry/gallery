import { test } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { readFileSync } from 'node:fs';
import { createOwnerEntry, createPublicEntry, OWNER_MAY, PUBLIC_MAY } from '../src/entry.mjs';
import { parseOwnerConfig, parsePublicConfig } from '../src/config.mjs';
import { fromEvent, toResult } from '../src/lambda.mjs';
import { fakeDynamo, fakeSsm } from './fakes.mjs';
import { shareId, objKey, sha256 } from './harness.mjs';

const tpl = JSON.parse(readFileSync(new URL('../template.yaml', import.meta.url), 'utf8'));
const NOW = Date.parse('2026-12-29T10:00:00Z');
const viaCloudFront = crypto.randomBytes(24).toString('base64url');
const ENV_PUBLIC = {
  STACK_NAME: 'gallery-share', TABLE_NAME: 'gallery-share-ShareTable-ABC', ORIGIN_SECRET: viaCloudFront,
  B2_ENDPOINT: 's3.test.example', B2_REGION: 'test-1', B2_BUCKET: 'bkt', KEY_PREFIX: 'pre/',
};
const ENV_OWNER = { STACK_NAME: 'gallery-share', TABLE_NAME: ENV_PUBLIC.TABLE_NAME, ORIGIN_SECRET: viaCloudFront };

/** What the template's role grants, as SDK command names (`dynamodb:GetItem` is `GetItem`, `ssm:GetParameters` is `GetParameters`). */
function granted(roleName) {
  const actions = tpl.Resources[roleName].Properties.Policies.flatMap((p) => p.PolicyDocument.Statement).flatMap((st) => [].concat(st.Action));
  return new Set(actions.filter((a) => !a.startsWith('logs:')).map((a) => a.split(':')[1]));
}

/** An SDK module whose client runs the command on a fake, but only if the role may. */
function sdk(clientName, send, commands, role) {
  const may = granted(role);
  const Client = class { send(command) { if (!may.has(command.name)) throw Object.assign(new Error('denied'), { name: 'AccessDeniedException' }); return send(command.name, command.input); } };
  return { [clientName]: Client, ...Object.fromEntries(commands.map((c) => [`${c}Command`, class { constructor(input) { this.name = c; this.input = input; } }])) };
}

function wire() {
  const token = crypto.randomBytes(32).toString('base64url');
  const db = fakeDynamo();
  const ssm = fakeSsm({
    '/gallery-share/b2-key-id': 'test-kid', '/gallery-share/b2-app-key': 'test-app', '/gallery-share/owner-token-sha256': sha256(token),
  });
  const loader = (role) => async (name) => (name.includes('dynamodb')
    ? sdk('DynamoDBClient', db.send, ['GetItem', 'PutItem', 'UpdateItem', 'DeleteItem', 'Scan'], role)
    : sdk('SSMClient', ssm.send, ['GetParameters', 'PutParameter'], role));
  const logs = [];
  const common = { now: () => NOW, log: (l) => logs.push(l) };
  const pub = createPublicEntry({ env: ENV_PUBLIC, load: loader('PublicRole'), ...common });
  const own = createOwnerEntry({ env: ENV_OWNER, load: loader('OwnerRole'), ...common });
  const event = (method, path, { body, headers = {}, b64 = false } = {}) => ({
    rawPath: path, requestContext: { http: { method } }, isBase64Encoded: b64,
    body: b64 && body ? Buffer.from(body).toString('base64') : body, headers: { 'X-Origin-Secret': viaCloudFront, ...headers },
  });
  return { pub, own, event, logs, db, ssm, token };
}

test('both functions run end to end on exactly the commands their IAM role grants', async () => {
  const w = wire();
  const ping = await w.own(w.event('GET', '/api/owner/ping', { headers: { 'X-Gallery-Owner': w.token } }));
  assert.equal(ping.statusCode, 200);
  assert.equal(ping.body, '{"ok":true,"v":2}');
  assert.equal(ping.headers['cache-control'], 'no-store');
  const id = shareId(0xa1);
  const body = JSON.stringify({ exp: 0, keys: [`s/${id}`, objKey(1)] });
  const put = await w.own(w.event('PUT', `/api/owner/shares/${id}`, { body, b64: true, headers: { 'X-Gallery-Owner': w.token } }));
  assert.equal(put.statusCode, 201, 'a base64 body is decoded');
  const got = await w.pub(w.event('GET', `/api/shares/${id}`));
  assert.equal(got.statusCode, 200);
  assert.ok(JSON.parse(got.body).manifest.startsWith(`https://s3.test.example/bkt/pre/s/${id}?`));
  const urls = await w.pub(w.event('POST', `/api/shares/${id}/urls`, { body: JSON.stringify({ keys: [objKey(1)] }) }));
  assert.equal(urls.statusCode, 200);
  assert.equal((await w.own(w.event('DELETE', `/api/owner/shares/${id}`, { headers: { 'X-Gallery-Owner': w.token } }))).statusCode, 204);
  assert.equal((await w.pub(w.event('GET', `/api/shares/${id}`))).statusCode, 404);
  assert.equal((await w.own(w.event('DELETE', '/api/owner/shares', { headers: { 'X-Gallery-Owner': w.token } }))).statusCode, 204);
  assert.equal(w.logs.length, 7);
  assert.ok(w.logs.every((l) => JSON.parse(l).status < 500), 'no call hit a denied command or a crash');
});

test('the commands each function sends are the ones its role grants, and no more', async () => {
  const w = wire();
  const id = shareId(0xb2);
  const hdr = { 'X-Gallery-Owner': w.token };
  await w.own(w.event('PUT', `/api/owner/shares/${id}`, { body: JSON.stringify({ exp: 0, keys: [`s/${id}`] }), headers: hdr }));
  await w.own(w.event('DELETE', `/api/owner/shares/${id}`, { headers: hdr }));
  await w.own(w.event('DELETE', '/api/owner/shares', { headers: hdr }));
  const ownerCommands = new Set(w.db.calls.map((c) => c.name));
  w.db.calls.length = 0;
  await w.pub(w.event('GET', `/api/shares/${id}`));
  await w.pub(w.event('POST', `/api/shares/${id}/urls`, { body: JSON.stringify({ keys: [`s/${id}`] }) }));
  const publicCommands = new Set(w.db.calls.map((c) => c.name));
  assert.deepEqual([...publicCommands], ['GetItem']);
  for (const c of ownerCommands) assert.ok(granted('OwnerRole').has(c), c);
  for (const c of publicCommands) assert.ok(granted('PublicRole').has(c), c);
  assert.ok(!granted('PublicRole').has('PutItem') && !granted('PublicRole').has('UpdateItem'));
  // The secret names each function asks SSM for are the parameters its role may read.
  const asked = w.ssm.calls.map((c) => c.input.Names.sort().map((n) => n.replace('/gallery-share/', '')));
  assert.deepEqual(asked, [['owner-token-sha256'], ['b2-app-key', 'b2-key-id']]);
});

test('the public entry knows no owner route and the owner entry no public route, even with a good token', async () => {
  const w = wire();
  const id = shareId(0xc3);
  const hdr = { 'X-Gallery-Owner': w.token };
  await w.own(w.event('PUT', `/api/owner/shares/${id}`, { body: JSON.stringify({ exp: 0, keys: [`s/${id}`] }), headers: hdr }));
  const writesBefore = w.db.calls.filter((c) => c.name !== 'GetItem').length;
  for (const [method, path] of [['GET', '/api/owner/ping'], ['PUT', `/api/owner/shares/${shareId(1)}`], ['DELETE', `/api/owner/shares/${id}`], ['DELETE', '/api/owner/shares']]) {
    const res = await w.pub(w.event(method, path, { headers: hdr, body: '{}' }));
    assert.equal(res.statusCode, 404, `public ${method} ${path}`);
  }
  assert.equal(w.db.calls.filter((c) => c.name !== 'GetItem').length, writesBefore, 'nothing was written');
  for (const [method, path] of [['GET', `/api/shares/${id}`], ['POST', `/api/shares/${id}/urls`]]) {
    assert.equal((await w.own(w.event(method, path, { headers: hdr, body: '{"keys":["s/x"]}' }))).statusCode, 404, `owner ${method} ${path}`);
  }
  assert.equal((await w.pub(w.event('GET', `/api/shares/${id}`))).statusCode, 200);
});

test('what each function may send in code is inside what its role grants (and the public one has no write)', () => {
  for (const [may, role] of [[PUBLIC_MAY, 'PublicRole'], [OWNER_MAY, 'OwnerRole']]) {
    for (const c of [...may.dynamo, ...may.ssm]) assert.ok(granted(role).has(c), `${role}: ${c}`);
  }
  assert.deepEqual(PUBLIC_MAY, { dynamo: ['GetItem'], ssm: ['GetParameters'] });
});

test('a setup failure answers 500 with no detail, and the next request tries setup again', async () => {
  const logs = [];
  let loads = 0;
  const entry = createPublicEntry({
    env: ENV_PUBLIC, now: () => 0, log: (l) => logs.push(l),
    load: async () => { loads += 1; throw new Error(`cannot load ${ENV_PUBLIC.B2_BUCKET}`); },
  });
  const event = { rawPath: '/api/shares/x', requestContext: { http: { method: 'GET' } }, headers: {} };
  const res = await entry(event);
  assert.equal(res.statusCode, 500);
  assert.equal(res.body, '{"error":"server"}');
  assert.deepEqual(logs.map((l) => JSON.parse(l)), [{ route: 'init', status: 500, ms: 0 }]);
  assert.equal((await entry(event)).statusCode, 500);
  assert.equal(loads, 4, 'two SDK modules per attempt, one attempt per request');
  assert.equal(logs.length, 2);
});

test('a bad environment is refused without echoing a value', () => {
  assert.deepEqual(parsePublicConfig(ENV_PUBLIC), {
    table: ENV_PUBLIC.TABLE_NAME, ssmPrefix: '/gallery-share', originSecret: viaCloudFront, endpoint: 's3.test.example', region: 'test-1', bucket: 'bkt', prefix: 'pre/',
  });
  assert.deepEqual(parseOwnerConfig(ENV_OWNER), { table: ENV_PUBLIC.TABLE_NAME, ssmPrefix: '/gallery-share', originSecret: viaCloudFront });
  assert.equal(parsePublicConfig({ ...ENV_PUBLIC, KEY_PREFIX: undefined }).prefix, '');
  const leaky = 'leaky-value-zq';
  const bad = [
    { STACK_NAME: undefined }, { STACK_NAME: '9x' }, { TABLE_NAME: 'x' }, { ORIGIN_SECRET: undefined }, { ORIGIN_SECRET: '' }, { ORIGIN_SECRET: 'short' },
    { ORIGIN_SECRET: `${viaCloudFront}!` }, { B2_ENDPOINT: `https://${leaky}` }, { B2_ENDPOINT: 'a b' }, { B2_REGION: 'US West' }, { B2_BUCKET: 'A' },
    { B2_BUCKET: undefined }, { KEY_PREFIX: leaky }, { KEY_PREFIX: '/abs/' }, { KEY_PREFIX: 'a\\b/' }, { KEY_PREFIX: 'a//b/' }, { KEY_PREFIX: `${'x'.repeat(101)}/` },
  ];
  for (const over of bad) {
    assert.throws(() => parsePublicConfig({ ...ENV_PUBLIC, ...over }), (e) => e.message === 'bad configuration', JSON.stringify(over).replace(viaCloudFront, 'o'));
  }
  for (const over of [{ ORIGIN_SECRET: 'short' }, { TABLE_NAME: undefined }]) assert.throws(() => parseOwnerConfig({ ...ENV_OWNER, ...over }), /bad configuration/);
  assert.ok(parsePublicConfig({ ...ENV_PUBLIC, KEY_PREFIX: `${'x'.repeat(100)}/` }));
});

test('the owner function needs no bucket setting, and holds no B2 name', () => {
  assert.ok(parseOwnerConfig({ ...ENV_OWNER, B2_BUCKET: undefined }));
  assert.equal('endpoint' in parseOwnerConfig(ENV_OWNER), false);
});

test('event glue: headers are lower-cased, a missing body is empty, a bad event does not throw', () => {
  assert.deepEqual(fromEvent({ rawPath: '/api/owner/ping', requestContext: { http: { method: 'GET' } }, headers: { 'X-A': 'b', c: 1 } }), {
    method: 'GET', path: '/api/owner/ping', headers: { 'x-a': 'b', c: '1' }, body: '',
  });
  assert.deepEqual(fromEvent(undefined), { method: undefined, path: undefined, headers: {}, body: '' });
  assert.deepEqual(toResult({ status: 204, headers: { a: 'b' }, body: '' }), { statusCode: 204, headers: { a: 'b' }, body: '' });
});

test('the two entry files the template names export a handler', async () => {
  for (const f of ['public', 'owner']) assert.equal(typeof (await import(`../src/${f}.mjs`)).handler, 'function', f);
});
