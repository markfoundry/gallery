import { test } from 'node:test';
import assert from 'node:assert/strict';
import { createSecrets } from '../src/secrets.mjs';
import { fakeSsm } from './fakes.mjs';

const P = '/stack';
const params = () => ({ [`${P}/b2-key-id`]: 'kid-1', [`${P}/b2-app-key`]: 'app-1' });
const FIELDS = { keyId: 'b2-key-id', appKey: 'b2-app-key' };

function setup(over = {}) {
  const clock = { t: 1_000 };
  const ssm = fakeSsm({ ...params(), ...over });
  const secrets = createSecrets({ send: ssm.send, prefix: P, params: FIELDS, now: () => clock.t });
  return { clock, ssm, secrets };
}

test('one call reads the named parameters, decrypted', async () => {
  const { ssm, secrets } = setup();
  assert.deepEqual(await secrets.get(), { keyId: 'kid-1', appKey: 'app-1' });
  assert.equal(ssm.calls.length, 1);
  assert.equal(ssm.calls[0].input.WithDecryption, true);
  assert.deepEqual(ssm.calls[0].input.Names, [`${P}/b2-key-id`, `${P}/b2-app-key`]);
});

test('a function reads only its own parameters', async () => {
  const ssm = fakeSsm({ ...params(), [`${P}/owner-token-sha256`]: 'x'.repeat(64) });
  const owner = createSecrets({ send: ssm.send, prefix: P, params: { ownerHash: 'owner-token-sha256' }, now: () => 1 });
  assert.deepEqual(await owner.get(), { ownerHash: 'x'.repeat(64) });
  assert.deepEqual(ssm.calls[0].input.Names, [`${P}/owner-token-sha256`]);
});

test('the values are cached for 5 minutes, then re-read so a rotated key works', async () => {
  const { clock, ssm, secrets } = setup();
  await secrets.get();
  clock.t += 5 * 60 * 1000 - 1;
  await secrets.get();
  assert.equal(ssm.calls.length, 1);
  ssm.params[`${P}/b2-app-key`] = 'app-2';
  assert.equal((await secrets.get()).appKey, 'app-1', 'still inside the window');
  clock.t += 1;
  assert.equal((await secrets.get()).appKey, 'app-2');
  assert.equal(ssm.calls.length, 2);
});

test('simultaneous first calls share one read', async () => {
  const { ssm, secrets } = setup();
  await Promise.all([secrets.get(), secrets.get(), secrets.get()]);
  assert.equal(ssm.calls.length, 1);
});

test('a failed first read throws and the next call tries again', async () => {
  const ssm = fakeSsm(params());
  let fail = true;
  const flaky = createSecrets({ send: (n, i) => (fail ? Promise.reject(new Error('down')) : ssm.send(n, i)), prefix: P, params: FIELDS, now: () => 1 });
  await assert.rejects(flaky.get());
  fail = false;
  assert.equal((await flaky.get()).keyId, 'kid-1');
});

test('a failed re-read keeps serving the old values and waits 30 s before trying again', async () => {
  const clock = { t: 1_000 };
  const ssm = fakeSsm(params());
  let fail = false;
  let reads = 0;
  const secrets = createSecrets({
    send: (n, i) => { reads += 1; return fail ? Promise.reject(new Error('down')) : ssm.send(n, i); },
    prefix: P, params: FIELDS, now: () => clock.t,
  });
  await secrets.get();
  fail = true;
  clock.t += 5 * 60 * 1000;
  assert.equal((await secrets.get()).keyId, 'kid-1');
  assert.equal(reads, 2);
  clock.t += 29_999;
  await secrets.get();
  assert.equal(reads, 2, 'no retry inside 30 s');
  clock.t += 1;
  await secrets.get();
  assert.equal(reads, 3);
});

test('a missing or empty parameter refuses to run', async () => {
  for (const [name, value] of [['b2-key-id', ''], ['b2-key-id', '  '], ['b2-app-key', null]]) {
    const all = params();
    if (value === null) delete all[`${P}/${name}`];
    else all[`${P}/${name}`] = value;
    const secrets = createSecrets({ send: fakeSsm(all).send, prefix: P, params: FIELDS, now: () => 1 });
    await assert.rejects(secrets.get(), undefined, `${name}=${value}`);
  }
});
