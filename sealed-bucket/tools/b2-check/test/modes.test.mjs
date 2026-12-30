// The modes and the stops: --dry-run opens nothing, --save-link and --probe-link keep the link secret, --cleanup takes only a
// check prefix, and the cleanup runs after a check that threw, after a guard that stopped the run, and after Ctrl-C.

import { attempts } from './no-network.mjs';
import assert from 'node:assert/strict';
import https from 'node:https';
import { existsSync, readFileSync, statSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { mock, test } from 'node:test';

import { range } from '../lib/checks/objects.mjs';
import { writeNewFile } from '../lib/report.mjs';
import { assertClean, fakeKey, lineOf, run, setup, verdictOf, writeEnv } from './harness.mjs';

const prefixOf = (out) => /prefix (check-[0-9a-f]{12}\/)/.exec(out)[1];

test('--dry-run reads the env file, prints the plan and opens no connection with the real transport', async () => {
  const t = setup();
  const request = mock.method(https, 'request');
  try {
    const before = attempts.count;
    const r = await run(t, ['--env', t.env, '--dry-run'], { transport: null });
    assert.equal(r.code, 0, r.stderr);
    assert.match(r.stdout, /dry run: no connection was made/);
    assert.match(r.stdout, /checks: 1 auth, 2 put, .*9 versions; at most \d+ bytes uploaded/);
    assert.equal(request.mock.callCount(), 0);
    assert.equal(attempts.count, before);
    assert.equal(t.fake.requests.length, 0);
  } finally {
    request.mock.restore();
    t.done();
  }
});

test('--save-link saves a working link of the second key to a new 0600 file, never prints it, and keeps the object', async () => {
  const t = setup();
  const key2 = fakeKey();
  t.fake.keys.push(key2);
  try {
    const env2 = writeEnv(t.dir, 'two.env', { B2_KEY_ID: key2.id, B2_APP_KEY: key2.secret });
    const file = join(t.dir, 'link.txt');
    const saved = await run(t, ['--env', t.env, '--env2', env2, '--save-link', file]);
    assert.equal(saved.code, 0, saved.stdout + saved.stderr);
    assert.equal(statSync(file).mode & 0o777, 0o600);
    const url = readFileSync(file, 'utf8').trim();
    assert.ok(url.includes(`X-Amz-Credential=${key2.id}%2F`));
    const prefix = prefixOf(saved.stdout);
    assert.equal(t.fake.remaining(prefix), 1);
    assert.match(saved.stdout, /answers 200/);
    assert.match(saved.stdout, new RegExp(`--cleanup ${prefix}`));
    assertClean(saved.stdout + saved.stderr, [t.key, key2], t.fake);
    assert.ok(!(saved.stdout + saved.stderr).includes(url));

    const live = await run(t, ['--probe-link', file]);
    assert.match(live.stdout, /the saved link answers 200: it still works/);
    t.fake.throwWhen = () => `refused for ${key2.id} with ${url.split('X-Amz-Signature=')[1]}`;
    const echoed = await run(t, ['--probe-link', file]);
    assert.match(echoed.stderr, /stopped: refused for \*\*\* with \*\*\*/);
    assertClean(echoed.stdout + echoed.stderr, [t.key, key2], t.fake);
    t.fake.throwWhen = null;
    key2.deleted = true;
    const dead = await run(t, ['--probe-link', file]);
    assert.match(dead.stdout, /the saved link answers 401 InvalidAccessKeyId: it no longer works/);
    assertClean(live.stdout + dead.stdout + dead.stderr, [t.key, key2], t.fake);

    const again = await run(t, ['--env', t.env, '--env2', env2, '--save-link', file]);
    assert.equal(again.code, 2);
    assert.match(again.stderr, /the --save-link file exists/);

    const cleaned = await run(t, ['--env', t.env, '--cleanup', prefix.slice(0, -1)]);
    assert.equal(verdictOf(cleaned.stdout, 'cleanup'), 'PASS');
    assert.equal(t.fake.remaining(prefix), 0);
  } finally {
    t.done();
  }
});

test('--probe-link refuses a file others can read, and an address of another host or over http, without a request', async () => {
  const t = setup();
  try {
    const loose = join(t.dir, 'loose.txt');
    writeFileSync(loose, 'https://s3.us-west-004.backblazeb2.com/b/k?X-Amz-Signature=00\n', { mode: 0o644 });
    assert.match((await run(t, ['--probe-link', loose])).stderr, /mode 644/);
    for (const [i, url] of ['http://s3.us-west-004.backblazeb2.com/b/k?X-Amz-Signature=00', 'https://evil.example/b/k?X-Amz-Signature=00', 'https://s3.us-west-004.backblazeb2.com/b/k'].entries()) {
      const f = join(t.dir, `bad${i}.txt`);
      writeFileSync(f, `${url}\n`, { mode: 0o600 });
      const r = await run(t, ['--probe-link', f]);
      assert.equal(r.code, 2, url);
    }
    assert.equal(t.fake.requests.length, 0);
  } finally {
    t.done();
  }
});

test('--cleanup takes only check-<12 hex>/ and never an empty or other prefix', async () => {
  const t = setup();
  try {
    for (const p of ['', 'photos/', 'check-', 'check-0123456789abc/', '/']) {
      const r = await run(t, ['--env', t.env, '--cleanup', p]);
      assert.equal(r.code, 2, p);
    }
    assert.equal(t.fake.requests.length, 0);
  } finally {
    t.done();
  }
});

test('the cleanup runs after a check that threw, and the later checks still run', async () => {
  const t = setup();
  try {
    t.fake.throwWhen = (q) => (q.method === 'HEAD' && q.url.pathname.endsWith('c2-small.bin') ? 'socket hang up' : null);
    const r = await run(t, ['--env', t.env]);
    assert.equal(verdictOf(r.stdout, '2 put'), 'UNCONFIRMED');
    assert.match(lineOf(r.stdout, '2 put'), /the check stopped: socket hang up/);
    assert.equal(verdictOf(r.stdout, '9 versions'), 'PASS');
    assert.equal(verdictOf(r.stdout, 'cleanup'), 'PASS');
    assert.equal(t.fake.names.size + t.fake.uploads.size, 0);
  } finally {
    t.done();
  }
});

test('an upload left open by a multipart check that broke off is aborted by the cleanup', async () => {
  const t = setup();
  try {
    t.fake.throwWhen = (q) => (q.url.searchParams.get('partNumber') === '2' ? 'connection reset' : null);
    const r = await run(t, ['--env', t.env, '--only', 'multipart']);
    assert.equal(verdictOf(r.stdout, '7 multipart'), 'UNCONFIRMED');
    assert.equal(verdictOf(r.stdout, 'cleanup'), 'PASS', r.stdout);
    assert.equal(t.fake.uploads.size, 0);
    assert.ok(t.fake.requests.some((q) => q.method === 'DELETE' && q.url.searchParams.has('uploadId')));
  } finally {
    t.done();
  }
});

test('a guard that stops the run fails that check, skips the rest, and the cleanup still runs', async () => {
  const t = setup();
  const original = range.run;
  range.run = async (ctx) => {
    await ctx.client.request({ method: 'PUT', key: `${ctx.prefix}c4-first.bin`, body: Buffer.from('x') });
    return ctx.client.request({ method: 'DELETE', key: 'photos/keep.jpg' });
  };
  try {
    const r = await run(t, ['--env', t.env]);
    assert.equal(r.code, 1);
    assert.equal(verdictOf(r.stdout, '4 range'), 'FAIL');
    assert.match(lineOf(r.stdout, '4 range'), /the run stopped: refused: a name outside the check prefix/);
    assert.equal(lineOf(r.stdout, '5 presign'), undefined);
    assert.equal(verdictOf(r.stdout, 'cleanup'), 'PASS');
    assert.equal(t.fake.names.size, 0);
  } finally {
    range.run = original;
    t.done();
  }
});

test('Ctrl-C stops the checks, the cleanup still empties the prefix, and the run exits 130', async () => {
  const t = setup();
  const signals = new (await import('node:events')).EventEmitter();
  t.fake.onRequest = (q) => q.headers.get('range') === 'bytes=10-99' && q.url.searchParams.size === 0 && signals.emit('SIGINT');
  try {
    const r = await run(t, ['--env', t.env], { signals });
    assert.equal(r.code, 130);
    assert.match(r.stderr, /Ctrl-C: the checks stop, then the cleanup runs/);
    assert.match(lineOf(r.stdout, '4 range'), /stopped by Ctrl-C/);
    assert.match(lineOf(r.stdout, '9 versions'), /not run: stopped by Ctrl-C/);
    assert.equal(verdictOf(r.stdout, 'cleanup'), 'PASS');
    assert.equal(t.fake.names.size + t.fake.uploads.size, 0);
    assert.equal(signals.listenerCount('SIGINT'), 0);
  } finally {
    t.done();
  }
});

test('a second Ctrl-C stops the cleanup and says which prefix to clean', async () => {
  const t = setup();
  const signals = new (await import('node:events')).EventEmitter();
  t.fake.onRequest = (q) => {
    if (q.method === 'PUT' && q.url.pathname.endsWith('c2-small.bin')) signals.emit('SIGINT');
    if (q.url.searchParams.has('uploads') && q.method === 'GET') signals.emit('SIGINT');
  };
  try {
    const r = await run(t, ['--env', t.env, '--only', 'put'], { signals });
    const prefix = prefixOf(r.stdout);
    assert.equal(verdictOf(r.stdout, 'cleanup'), 'FAIL');
    assert.match(lineOf(r.stdout, 'cleanup'), new RegExp(`run --cleanup ${prefix}`));
    assert.match(r.stderr, new RegExp(`Ctrl-C again: the cleanup stops; finish it with --cleanup ${prefix}`));
  } finally {
    t.done();
  }
});

test('a new file is never written over an existing one, even when it appears after the first look', () => {
  const t = setup();
  try {
    const file = join(t.dir, 'late.md');
    writeFileSync(file, 'mine');
    assert.throws(() => writeNewFile(file, 'report'), /EEXIST/);
    assert.equal(readFileSync(file, 'utf8'), 'mine');
  } finally {
    t.done();
  }
});

test('an existing report file is refused before anything is sent; a value with no flag is never echoed', async () => {
  const t = setup();
  try {
    const report = join(t.dir, 'old.md');
    writeFileSync(report, 'mine');
    const r = await run(t, ['--env', t.env, '--report', report]);
    assert.equal(r.code, 2);
    assert.equal(readFileSync(report, 'utf8'), 'mine');
    const pasted = await run(t, ['--env', t.env, t.key.secret]);
    assert.equal(pasted.code, 2);
    assert.ok(!pasted.stderr.includes(t.key.secret));
    for (const argv of [['--env', t.env, '--dry-run', '--cleanup', 'check-0123456789ab/'], ['--env', t.env, '--origin', 'http://example.invalid'], ['--env', t.env, '--only', '10'], ['--save-link', 'x']]) {
      assert.equal((await run(t, argv)).code, 2, argv.join(' '));
    }
    assert.equal(t.fake.requests.length, 0);
    assert.ok(!existsSync(join(t.dir, 'x')));
  } finally {
    t.done();
  }
});
