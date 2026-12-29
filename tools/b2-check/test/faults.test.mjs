// Each check notices the fake misbehaving the way that check is about, and still cleans up after itself.

import './no-network.mjs';
import assert from 'node:assert/strict';
import { test } from 'node:test';

import { lineOf, run, setup, verdictOf } from './harness.mjs';

const cases = [
  ['1 auth', ['list-403'], 'FAIL', /listing the check prefix answered 403/, 'UNCONFIRMED'],
  ['2 put', ['head-length'], 'FAIL', /Content-Length 3073, not 3072/],
  ['3 payload-hash', ['accept-bad-hash'], 'FAIL', /B2 accepted a PUT whose x-amz-content-sha256 is not the body's/],
  ['4 range', ['ignore-range'], 'FAIL', /answered 200, not 206/],
  ['4 range', ['wrong-total'], 'FAIL', /Content-Range bytes 10-99\/3073, not bytes 10-99\/3072/],
  ['5 presign', ['accept-expired'], 'FAIL', /2-second link still answered 4 s later/],
  ['5 presign', ['ignore-range'], 'FAIL', /unsigned Range answered 200/],
  ['5 presign', ['wrong-total'], 'FAIL', /unsigned Range answered 206 with Content-Range bytes 10-99\/3073/],
  ['6 cors', ['cors-no-expose'], 'FAIL', /a page could not read Content-Range/],
  ['6 cors', ['ignore-range'], 'UNCONFIRMED', /the presigned ranged GET answered 200, not 206/],
  ['7 multipart', ['lose-part'], 'FAIL', /joined object is 5242880 length, not 5345280/],
  ['7 multipart', ['ignore-range'], 'FAIL', /read across the part boundary answered 200/],
  ['7 multipart', ['foreign-upload'], 'FAIL', /showed 2 uploads/, 'FAIL'],
  ['8 misc', ['wrong-type'], 'FAIL', /came back as binary\/octet-stream/],
  ['9 versions', ['hide-is-delete'], 'FAIL', /has 0 versions of the name, not 1: a DELETE by name removed it for good/],
  ['9 versions', ['delete-noop'], 'FAIL', /the listing still shows the name after a DELETE by name/],
  ['3 payload-hash', ['put-403'], 'UNCONFIRMED', /a PUT with the right hash answered 403 AccessDenied/],
];

// The last field is the cleanup's verdict when it is not PASS: a listing that is refused cannot prove the prefix empty, and an
// upload that stays listed after its abort is a leftover.
for (const [label, faults, verdict, words, after = 'PASS'] of cases) {
  test(`${label} says ${verdict} when the fake has ${faults.join(', ')}`, async () => {
    const t = setup({ faults });
    try {
      const r = await run(t, ['--env', t.env, '--only', label.split(' ')[1]]);
      assert.equal(verdictOf(r.stdout, label), verdict, r.stdout);
      assert.match(lineOf(r.stdout, label), words);
      assert.equal(r.code, verdict === 'FAIL' ? 1 : 0);
      assert.equal(verdictOf(r.stdout, 'cleanup'), after, r.stdout);
    } finally {
      t.done();
    }
  });
}

test('a key without deleteFiles fails the cleanup in plain words, counts what remains and names the prefix to clean', async () => {
  const t = setup({ keyOptions: { canDelete: false } });
  try {
    const r = await run(t, ['--env', t.env, '--only', 'put']);
    const prefix = /prefix (check-[0-9a-f]{12}\/)/.exec(r.stdout)[1];
    assert.equal(verdictOf(r.stdout, 'cleanup'), 'FAIL');
    assert.match(lineOf(r.stdout, 'cleanup'), new RegExp(`the key has no deleteFiles, or the bucket has object lock \\(a DELETE of a version answered 403 AccessDenied\\): 1 version or delete marker, 0 open uploads and 1 listed name remain under ${prefix}.*--cleanup ${prefix}`));
    assert.equal(t.fake.remaining(prefix), 1);
    assert.equal(r.code, 1);
  } finally {
    t.done();
  }
});

test('a 403 on every DELETE of a version is the same failure', async () => {
  const t = setup({ faults: ['delete-403'] });
  try {
    const r = await run(t, ['--env', t.env, '--only', 'versions']);
    assert.equal(verdictOf(r.stdout, 'cleanup'), 'FAIL');
    assert.match(lineOf(r.stdout, 'cleanup'), /no deleteFiles.*2 versions or delete markers, 0 open uploads and 0 listed names remain/);
  } finally {
    t.done();
  }
});

test('a key restricted to its prefix is told plainly that it cannot list the root, and still passes check 1', async () => {
  const t = setup({ keyOptions: { prefixOnly: true } });
  try {
    const r = await run(t, ['--env', t.env, '--only', 'auth']);
    assert.equal(verdictOf(r.stdout, '1 auth'), 'PASS');
    assert.match(lineOf(r.stdout, '1 auth'), /the bucket root: it cannot \(403 AccessDenied\)/);
  } finally {
    t.done();
  }
});

test('If-None-Match ignored, metadata dropped and an ETag of another form are recorded, not failed', async () => {
  const t = setup({ faults: ['ignore-if-none-match', 'drop-meta'] });
  try {
    const r = await run(t, ['--env', t.env]);
    assert.equal(verdictOf(r.stdout, '8 misc'), 'PASS');
    assert.match(lineOf(r.stdout, '8 misc'), /If-None-Match: \* not honoured: the PUT replaced the object/);
    assert.equal(verdictOf(r.stdout, '2 put'), 'PASS');
    assert.match(lineOf(r.stdout, '2 put'), /metadata not returned/);
  } finally {
    t.done();
  }
});

test('a 2-second link that still answers while the server clock is behind is unconfirmed, not failed', async () => {
  const t = setup({ faults: ['accept-expired'] });
  t.fake.skewMs = -3000;
  try {
    const r = await run(t, ['--env', t.env, '--only', 'presign']);
    assert.equal(verdictOf(r.stdout, '5 presign'), 'UNCONFIRMED', r.stdout);
    assert.match(lineOf(r.stdout, '5 presign'), /B2's clock is 3 s behind/);
  } finally {
    t.done();
  }
});

test('a provider that refuses 7-day links fails check 5 and records the longer lives', async () => {
  const t = setup();
  t.fake.maxExpires = 86400;
  try {
    const r = await run(t, ['--env', t.env, '--only', 'presign']);
    assert.equal(verdictOf(r.stdout, '5 presign'), 'FAIL');
    assert.match(lineOf(r.stdout, '5 presign'), /a 7-day link \(604800\) was refused 400 AuthorizationQueryParametersError/);
  } finally {
    t.done();
  }
});

test('a redirect is answered as it came and never followed', async () => {
  const t = setup({ faults: ['redirect'] });
  try {
    const r = await run(t, ['--env', t.env, '--only', 'auth']);
    assert.equal(verdictOf(r.stdout, '1 auth'), 'FAIL');
    assert.match(lineOf(r.stdout, '1 auth'), /answered 301/);
    assert.ok(t.fake.requests.every((q) => q.url.host === t.fake.host));
  } finally {
    t.done();
  }
});

test('a 2-second link that still answers while the server clock is ahead fails', async () => {
  const t = setup({ faults: ['accept-expired'] });
  t.fake.skewMs = 3000;
  try {
    const r = await run(t, ['--env', t.env, '--only', 'presign']);
    assert.equal(verdictOf(r.stdout, '5 presign'), 'FAIL');
  } finally {
    t.done();
  }
});

test('a refused ListObjectVersions leaves check 9 and the cleanup unconfirmed, and the ledger still empties the prefix', async () => {
  const t = setup({ faults: ['versions-501'] });
  try {
    const r = await run(t, ['--env', t.env]);
    const prefix = /prefix (check-[0-9a-f]{12}\/)/.exec(r.stdout)[1];
    assert.equal(verdictOf(r.stdout, '9 versions'), 'UNCONFIRMED');
    assert.equal(verdictOf(r.stdout, 'cleanup'), 'UNCONFIRMED', r.stdout);
    assert.match(lineOf(r.stdout, 'cleanup'), new RegExp(`ListObjectVersions answered 501 NotImplemented, so ${prefix} cannot be shown empty`));
    assert.equal(t.fake.remaining(prefix), 0);
    assert.equal(t.fake.names.size + t.fake.uploads.size, 0);
  } finally {
    t.done();
  }
});

test('a 503 SlowDown is tried once more after its Retry-After, and the line says so', async () => {
  const t = setup({ faults: ['slowdown-once'] });
  try {
    const start = t.fake.clock;
    const r = await run(t, ['--env', t.env, '--only', 'put']);
    assert.equal(verdictOf(r.stdout, '2 put'), 'PASS', r.stdout);
    assert.match(r.stdout, /PUT 3 KiB .*: 200 in \d+ ms \(after one retry\)/);
    assert.equal(t.fake.clock - start, 2000);
  } finally {
    t.done();
  }
});

test('the statuses of check 6 are records: a bad signature answered 401 does not fail it', async () => {
  const t = setup();
  try {
    const original = t.fake.transport;
    t.fake.transport = async (req) => {
      const res = await original(req);
      return res.status === 403 && req.headers.origin ? { ...res, status: 401 } : res;
    };
    const r = await run(t, ['--env', t.env, '--only', 'cors']);
    assert.equal(verdictOf(r.stdout, '6 cors'), 'PASS', r.stdout);
    assert.match(r.stdout, /presigned GET with a bad signature: 401/);
  } finally {
    t.done();
  }
});
