// The transport that a real run uses, on its success path: node:https is replaced by a stand-in that hands each request, as
// https.request was given it, to the fake, so the real path, query, headers, body and answer assembly are what is tested.

import { attempts } from './no-network.mjs';
import assert from 'node:assert/strict';
import { EventEmitter } from 'node:events';
import https from 'node:https';
import { Readable } from 'node:stream';
import { mock, test } from 'node:test';

import { CHECKS, label } from '../lib/checks/index.mjs';
import { run, setup, verdictOf } from './harness.mjs';

/** Routes every https.request into `fake`, checking the options a real connection would use. */
function routeInto(fake) {
  return mock.method(https, 'request', (opts, onResponse) => {
    const req = new EventEmitter();
    req.destroy = (e) => req.emit('error', e ?? new Error('destroyed'));
    req.end = (body) => {
      assert.equal(opts.port, 443);
      assert.equal(opts.servername, opts.hostname);
      fake.transport({ method: opts.method, url: `https://${opts.hostname}${opts.path}`, headers: opts.headers, body: body ?? null }).then((r) => {
        const res = Readable.from(r.body.length ? [r.body] : []);
        Object.assign(res, { statusCode: r.status, headers: r.headers });
        onResponse(res);
      }, (e) => req.emit('error', e));
    };
    return req;
  });
}

test('a whole run through the real transport passes against the fake, with no socket opened', async () => {
  const t = setup();
  const request = routeInto(t.fake);
  try {
    const before = attempts.count;
    const r = await run(t, ['--env', t.env], { transport: null });
    assert.equal(r.code, 0, r.stdout + r.stderr);
    for (const c of CHECKS) assert.equal(verdictOf(r.stdout, label(c)), 'PASS', r.stdout);
    assert.equal(verdictOf(r.stdout, 'cleanup'), 'PASS');
    assert.equal(request.mock.callCount(), t.fake.requests.length);
    assert.equal(attempts.count, before);
  } finally {
    request.mock.restore();
    t.done();
  }
});

test('a redirect through the real transport is one request, answered as it came', async () => {
  const t = setup({ faults: ['redirect'] });
  const request = routeInto(t.fake);
  try {
    const r = await run(t, ['--env', t.env, '--only', 'auth'], { transport: null });
    assert.match(r.stdout, /answered 301/);
    assert.equal(request.mock.callCount(), t.fake.requests.length);
  } finally {
    request.mock.restore();
    t.done();
  }
});

test('a dropped connection is a plain error with a code and no address', async () => {
  const t = setup();
  const request = mock.method(https, 'request', (opts) => {
    const req = new EventEmitter();
    req.destroy = () => {};
    req.end = () => setImmediate(() => req.emit('error', Object.assign(new Error(`socket hang up at https://${opts.hostname}${opts.path}`), { code: 'ECONNRESET' })));
    return req;
  });
  try {
    const r = await run(t, ['--env', t.env, '--only', 'auth'], { transport: null });
    assert.match(r.stdout, /the check stopped: the request failed \(ECONNRESET\)/);
    assert.ok(!(r.stdout + r.stderr).includes('backblazeb2.com'));
  } finally {
    request.mock.restore();
    t.done();
  }
});
