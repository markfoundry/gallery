// The whole run against a fake that behaves: every check passes, the prefix is empty after, the report holds the same verdicts,
// and nothing secret reaches any output. A bucket with no CORS rule leaves check 6 unconfirmed, as it should.

import { attempts } from './no-network.mjs';
import assert from 'node:assert/strict';
import { readFileSync, statSync } from 'node:fs';
import { join } from 'node:path';
import { test } from 'node:test';

import { CHECKS, label } from '../lib/checks/index.mjs';
import { assertClean, lineOf, run, setup, verdictOf } from './harness.mjs';

const prefixOf = (out) => /prefix (check-[0-9a-f]{12}\/)/.exec(out)[1];

test('every check passes against a fake that behaves, the prefix ends empty, and the report says the same', async () => {
  const t = setup();
  try {
    const report = join(t.dir, 'report.md');
    const r = await run(t, ['--env', t.env, '--report', report]);
    assert.equal(r.code, 0, r.stdout + r.stderr);
    for (const c of CHECKS) assert.equal(verdictOf(r.stdout, label(c)), 'PASS', lineOf(r.stdout, label(c)));
    assert.equal(verdictOf(r.stdout, 'cleanup'), 'PASS');
    const prefix = prefixOf(r.stdout);
    assert.equal(t.fake.remaining(prefix), 0);
    assert.equal(t.fake.names.size + t.fake.uploads.size, 0);
    const md = readFileSync(report, 'utf8');
    assert.equal(statSync(report).mode & 0o777, 0o600);
    for (const c of CHECKS) assert.match(md, new RegExp(`\\| ${label(c)} \\| PASS \\|`));
    assert.match(md, /\| cleanup \| PASS \|/);
    assertClean(r.stdout + r.stderr + md, [t.key], t.fake);
    assert.equal(attempts.count, 0);
  } finally {
    t.done();
  }
});

test('every request stays under the one prefix, and the whole run uploads less than 12 MiB', async () => {
  const t = setup();
  try {
    const r = await run(t, ['--env', t.env]);
    const prefix = prefixOf(r.stdout);
    let uploaded = 0;
    for (const q of t.fake.requests) {
      const path = decodeURIComponent(q.url.pathname);
      if (path === '/gallery-check') {
        assert.equal(q.method, 'GET');
        if (q.url.searchParams.has('prefix')) assert.equal(q.url.searchParams.get('prefix'), prefix);
        else assert.equal(q.url.searchParams.get('max-keys'), '1');
      } else {
        assert.ok(path.startsWith(`/gallery-check/${prefix}`), path);
      }
      uploaded += Number(q.headers.get('content-length') ?? 0);
    }
    assert.ok(uploaded < 12 * 1024 * 1024 && uploaded > 5 * 1024 * 1024, String(uploaded));
  } finally {
    t.done();
  }
});

test('the plain lines name what was found: ETag forms, the root listing, the link lives and the clock', async () => {
  const t = setup();
  try {
    const r = await run(t, ['--env', t.env]);
    assert.match(lineOf(r.stdout, '2 put'), /ETag is the MD5 of the body \(md5\).*metadata returned/);
    assert.match(lineOf(r.stdout, '1 auth'), /it can list it/);
    assert.match(lineOf(r.stdout, '3 payload-hash'), /400 XAmzContentSHA256Mismatch/);
    assert.match(lineOf(r.stdout, '5 presign'), /604801: refused 400 AuthorizationQueryParametersError; 2592000: refused 400/);
    assert.match(lineOf(r.stdout, '7 multipart'), /ETag -2 suffix/);
    assert.match(lineOf(r.stdout, '8 misc'), /If-None-Match: \* honoured \(412\).*clock skew 0 s/);
    assert.match(r.stdout, /past the end\): 416 InvalidRange/);
  } finally {
    t.done();
  }
});

test('with no CORS rule on the bucket, check 6 is unconfirmed and says a page could read nothing; the run still exits 0', async () => {
  const t = setup({ cors: null });
  try {
    const r = await run(t, ['--env', t.env]);
    assert.equal(r.code, 0);
    assert.equal(verdictOf(r.stdout, '6 cors'), 'UNCONFIRMED');
    assert.match(lineOf(r.stdout, '6 cors'), /no CORS headers came back/);
  } finally {
    t.done();
  }
});

test('--only runs one check by number or by name, and the cleanup after it', async () => {
  for (const only of ['4', 'multipart', 'presign']) {
    const t = setup();
    try {
      const r = await run(t, ['--env', t.env, '--only', only]);
      assert.equal(r.code, 0, r.stdout);
      const ran = CHECKS.filter((c) => lineOf(r.stdout, label(c)));
      assert.equal(ran.length, 1);
      assert.ok(String(ran[0].id) === only || ran[0].name === only);
      assert.equal(verdictOf(r.stdout, 'cleanup'), 'PASS');
      assert.equal(t.fake.names.size + t.fake.uploads.size, 0);
    } finally {
      t.done();
    }
  }
});
