// One folder-prefix rule in three places (the viewer's, which pins itself to it): the Lambda config, the template's KeyPrefix
// pattern and deploy.sh's valid_prefix must accept and refuse exactly the same prefixes.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';
import { parsePublicConfig } from '../src/config.mjs';

const here = fileURLToPath(new URL('..', import.meta.url));
const tpl = JSON.parse(readFileSync(new URL('../template.yaml', import.meta.url), 'utf8'));
const pattern = new RegExp(tpl.Parameters.KeyPrefix.AllowedPattern);

const ENV = { STACK_NAME: 'stk', TABLE_NAME: 'tbl', ORIGIN_SECRET: 'o'.repeat(40), B2_ENDPOINT: 's3.test.example', B2_REGION: 'r-1', B2_BUCKET: 'bkt' };
const inConfig = (p) => { try { parsePublicConfig({ ...ENV, KEY_PREFIX: p }); return true; } catch { return false; } };
const inScript = (p) => !p.includes('\u0000') && spawnSync('/bin/bash', ['-c', `. "${here}/common.sh"; valid_prefix "$1"`, 'x', p]).status === 0;

const GOOD = ['', 'a/', 'photos/2026/', 'Mon Album!/été/', 'x1/', 'repo/', 'sa/', 'a b/c d/', 'a.b/', '...' + '/', `${'x'.repeat(100)}/`, 'a/ /', '0/1/2/3/4/'];
const BAD = [
  '/', '/a/', 'a', 'a/b', 'a//b/', '//', './', '../', 'a/./', 'a/../b/', 'o/', 't/', 'x/', 'k/', 's/', 'repo.json/', 'a/s/', 'a/repo.json/b/',
  'a\\b/', 'a"b/', ' a/', '\ta/', 'a\tb/', 'a\nb/', 'a\u0000b/', 'a\u007fb/', `${'x'.repeat(101)}/`, `${'x/'.repeat(51)}`,
];

test('good prefixes are accepted, bad ones refused, the same by the config, the template pattern and deploy.sh', () => {
  for (const p of GOOD) {
    assert.equal(inConfig(p), true, `config ${JSON.stringify(p)}`);
    assert.equal(pattern.test(p), true, `template ${JSON.stringify(p)}`);
    assert.equal(inScript(p), true, `script ${JSON.stringify(p)}`);
  }
  for (const p of BAD) {
    assert.equal(inConfig(p), false, `config ${JSON.stringify(p)}`);
    assert.equal(pattern.test(p), false, `template ${JSON.stringify(p)}`);
    assert.equal(inScript(p), false, `script ${JSON.stringify(p)}`);
  }
});

test('the endpoint is lower case in the template and the config (a browser sends the host in lower case, and it is signed)', () => {
  const ep = new RegExp(tpl.Parameters.B2Endpoint.AllowedPattern);
  assert.ok(ep.test('s3.us-west-004.backblazeb2.com'));
  assert.ok(!ep.test('S3.us-west-004.backblazeb2.com'));
  assert.ok(parsePublicConfig({ ...ENV, B2_ENDPOINT: 's3.us-west-004.backblazeb2.com' }));
  assert.throws(() => parsePublicConfig({ ...ENV, B2_ENDPOINT: 'S3.us-west-004.backblazeb2.com' }), /bad configuration/);
});
