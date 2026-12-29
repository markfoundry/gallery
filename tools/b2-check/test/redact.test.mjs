// The redactor on hostile lines, and every output path (stdout, stderr, the report) when a request throws an error whose text
// holds the key id, the key, a signature and a presigned address.

import './no-network.mjs';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { test } from 'node:test';

import { redactor } from '../lib/redact.mjs';
import { presign } from '../lib/sigv4.mjs';
import { assertClean, fakeKey, HOST, lineOf, run, setup, verdictOf } from './harness.mjs';

const hostile = (k) => {
  const p = presign({ keyId: k.id, secret: k.secret, region: 'us-west-004', host: HOST, path: '/b/k', expires: 60, date: '20261229T100000Z' });
  return {
    sig: p.signature,
    lines: [
      `key ${k.id} secret ${k.secret} encoded ${encodeURIComponent(k.secret)}`,
      `the link was ${p.url} and more`,
      `X-Amz-Signature=${p.signature}&X-Amz-Credential=${k.id}%2F20261229`,
      `a cut signature X-Amz-Signature=${p.signature.slice(0, 20)}`,
      `Authorization: AWS4-HMAC-SHA256 Credential=${k.id}/20261229/us-west-004/s3/aws4_request, SignedHeaders=host, Signature=${p.signature}`,
      `authorization=${k.id}`,
      `account ${k.id.slice(3, 15)} inside an error`,
      `a bare signature ${p.signature} and a control\u001b[2J sequence\nnext line`,
    ],
  };
};

test('a hostile line loses the key id, the key (raw and encoded), the account id, signatures, credentials and addresses', () => {
  const k = fakeKey();
  const { sig, lines } = hostile(k);
  const clean = redactor({ secrets: [k.secret], keyIds: [k.id] });
  for (const line of lines) {
    const s = clean(line);
    assertClean(s, [k], { signatures: [sig] });
    assert.doesNotMatch(s, /[\x00-\x1f]/);
  }
  assert.equal(clean('GET Range bytes=10-99: 206 in 12 ms, Content-Range bytes 10-99/3072'), 'GET Range bytes=10-99: 206 in 12 ms, Content-Range bytes 10-99/3072');
});

test('with no secrets known yet, signatures, credentials and addresses are still removed', () => {
  const k = fakeKey();
  const { sig, lines } = hostile(k);
  const clean = redactor();
  for (const line of lines.slice(1, 5)) {
    const s = clean(line);
    assert.ok(!s.includes(sig.slice(0, 20)));
    assert.ok(!s.includes(k.id), s);
    assert.doesNotMatch(s, /https?:\/\/\S*\?/);
  }
});

test('an error that echoes every secret reaches no output: stdout, stderr and the report stay clean', async () => {
  const t = setup();
  try {
    const { lines } = hostile(t.key);
    t.fake.throwWhen = (q) => (q.headers.get('range') === 'bytes=10-99' && q.url.searchParams.size === 0 ? lines.join(' | ') : null);
    const report = join(t.dir, 'r.md');
    const r = await run(t, ['--env', t.env, '--report', report]);
    assert.equal(verdictOf(r.stdout, '4 range'), 'UNCONFIRMED');
    assert.match(lineOf(r.stdout, '4 range'), /the check stopped: key \*\*\* secret \*\*\*/);
    assertClean(r.stdout + r.stderr + readFileSync(report, 'utf8'), [t.key], t.fake);
  } finally {
    t.done();
  }
});

test('an error code holding the key id is masked, and one that is not a plain word is not printed at all', async () => {
  for (const [code, shown] of [[(k) => `X${k.id}`, /403 X\*\*\*/], [(k) => k.id, /403 unreadable/]]) {
    const t = setup();
    try {
      const original = t.fake.transport;
      t.fake.transport = async (req) => {
        const res = await original(req);
        return res.status === 200 && req.method === 'PUT' ? { status: 403, headers: {}, body: Buffer.from(`<Error><Code>${code(t.key)}</Code></Error>`) } : res;
      };
      const r = await run(t, ['--env', t.env, '--only', 'put']);
      assert.match(lineOf(r.stdout, '2 put'), shown);
      assertClean(r.stdout + r.stderr, [t.key], t.fake);
    } finally {
      t.done();
    }
  }
});
