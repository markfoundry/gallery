import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadAws } from '../src/aws.mjs';

function fakeSdk(clientName, commands) {
  const sent = [];
  const sdk = { [clientName]: class { async send(command) { sent.push(command); return { ok: true }; } } };
  for (const c of commands) sdk[`${c}Command`] = class { constructor(input) { this.name = c; this.input = input; } };
  return { sdk, sent };
}

test('the module imports nothing until asked, and wires the SDK commands by name', async () => {
  const d = fakeSdk('DynamoDBClient', ['GetItem', 'PutItem', 'UpdateItem']);
  const s = fakeSdk('SSMClient', ['GetParameters']);
  const loaded = [];
  const aws = await loadAws(async (name) => { loaded.push(name); return name.includes('dynamodb') ? d.sdk : s.sdk; });
  assert.deepEqual(loaded.sort(), ['@aws-sdk/client-dynamodb', '@aws-sdk/client-ssm']);
  assert.deepEqual(await aws.dynamoSend('GetItem', { a: 1 }), { ok: true });
  await aws.ssmSend('GetParameters', { b: 2 });
  assert.deepEqual(d.sent.map((c) => [c.name, c.input]), [['GetItem', { a: 1 }]]);
  assert.deepEqual(s.sent.map((c) => [c.name, c.input]), [['GetParameters', { b: 2 }]]);
});

test('only the commands the service needs can be sent', async () => {
  const d = fakeSdk('DynamoDBClient', ['GetItem', 'DeleteItem']);
  const s = fakeSdk('SSMClient', ['GetParameters', 'PutParameter']);
  const aws = await loadAws(async (name) => (name.includes('dynamodb') ? d.sdk : s.sdk));
  assert.throws(() => aws.dynamoSend('DeleteItem', {}), /unknown command/);
  assert.throws(() => aws.ssmSend('PutParameter', {}), /unknown command/);
  assert.throws(() => aws.dynamoSend('constructor', {}), /unknown command/);
});
