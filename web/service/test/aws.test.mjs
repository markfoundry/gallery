import { test } from 'node:test';
import assert from 'node:assert/strict';
import { loadAws } from '../src/aws.mjs';

function fakeSdk(clientName, commands) {
  const sent = [];
  const sdk = { [clientName]: class { async send(command) { sent.push(command); return { ok: true }; } } };
  for (const c of commands) sdk[`${c}Command`] = class { constructor(input) { this.name = c; this.input = input; } };
  return { sdk, sent };
}

const ALL_DYNAMO = ['GetItem', 'PutItem', 'UpdateItem', 'DeleteItem'];
const ALL_SSM = ['GetParameters', 'PutParameter'];

test('nothing is imported until asked, and the SDK commands are wired by name', async () => {
  const d = fakeSdk('DynamoDBClient', ALL_DYNAMO);
  const s = fakeSdk('SSMClient', ALL_SSM);
  const loaded = [];
  const aws = await loadAws({ dynamo: ['GetItem'], ssm: ['GetParameters'] }, async (name) => { loaded.push(name); return name.includes('dynamodb') ? d.sdk : s.sdk; });
  assert.deepEqual(loaded.sort(), ['@aws-sdk/client-dynamodb', '@aws-sdk/client-ssm']);
  assert.deepEqual(await aws.dynamoSend('GetItem', { a: 1 }), { ok: true });
  await aws.ssmSend('GetParameters', { b: 2 });
  assert.deepEqual(d.sent.map((c) => [c.name, c.input]), [['GetItem', { a: 1 }]]);
  assert.deepEqual(s.sent.map((c) => [c.name, c.input]), [['GetParameters', { b: 2 }]]);
});

test('only the commands a function was given can be sent', async () => {
  const d = fakeSdk('DynamoDBClient', ALL_DYNAMO);
  const s = fakeSdk('SSMClient', ALL_SSM);
  const aws = await loadAws({ dynamo: ['GetItem'], ssm: ['GetParameters'] }, async (name) => (name.includes('dynamodb') ? d.sdk : s.sdk));
  for (const name of ['PutItem', 'UpdateItem', 'DeleteItem', 'constructor']) assert.throws(() => aws.dynamoSend(name, {}), /unknown command/, name);
  assert.throws(() => aws.ssmSend('PutParameter', {}), /unknown command/);
});
