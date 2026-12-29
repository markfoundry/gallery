// deploy.sh and teardown.sh, run for real under bash 3.2 on a pseudo terminal, with a fake `aws` first on the PATH.
// The real AWS CLI is never reachable: PATH holds only the fake, /usr/bin and /bin.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync, existsSync, chmodSync, copyFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { join } from 'node:path';

const here = fileURLToPath(new URL('..', import.meta.url));
const scratch = fileURLToPath(new URL('../../../tmp/', import.meta.url)); // the worktree's untracked tmp/
const PROFILE = 'test-profile';
const ACCOUNT = '111122223333';

function rig() {
  mkdirSync(scratch, { recursive: true });
  const root = mkdtempSync(join(scratch, 'scripts-'));
  const bin = join(root, 'bin');
  const fakeDir = join(root, 'fake');
  const viewer = join(root, 'viewer');
  mkdirSync(bin);
  mkdirSync(fakeDir);
  mkdirSync(join(viewer, 'lib'), { recursive: true });
  mkdirSync(join(viewer, 'assets'));
  copyFileSync(join(here, 'test/fake-aws.sh'), join(bin, 'aws'));
  chmodSync(join(bin, 'aws'), 0o755);
  for (const [f, body] of [['index.html', '<html></html>'], ['lib/app.mjs', 'export {};'], ['style.css', 'a{}'], ['assets/logo.png', 'x'], ['README.md', '# x']]) writeFileSync(join(viewer, f), body);
  const env = (extra = {}) => ({
    PATH: `${bin}:/usr/bin:/bin`, HOME: root, TMPDIR: `${root}/`, TERM: 'xterm', FAKE_AWS_DIR: fakeDir, GALLERY_VIEWER_DIR: viewer,
    GALLERY_AWS_PROFILE: PROFILE, ...extra,
  });
  const read = (f) => (existsSync(join(fakeDir, f)) ? readFileSync(join(fakeDir, f), 'utf8') : '');
  /** The logged calls, one array of arguments each. */
  const calls = () => read('calls.log').split('\n--\n').filter(Boolean).map((c) => c.split('\n'));
  return { root, bin, fakeDir, viewer, env, read, calls, done: () => rmSync(root, { recursive: true, force: true }) };
}

function onPty(script, r, steps, extraEnv = {}) {
  const config = { argv: ['/bin/bash', join(here, script)], env: r.env(extraEnv), cwd: r.root, steps: steps.map(([re, reply]) => [re.source, reply]), timeout: 40 };
  const res = spawnSync('python3', ['-I', join(here, 'test/pty_run.py'), JSON.stringify(config)], { encoding: 'utf8' });
  assert.equal(res.status, 0, res.stderr);
  return JSON.parse(res.stdout);
}

const deploySteps = (keyId, appKey) => [
  [/Type the account id/, ACCOUNT],
  [/B2 S3 endpoint host/, 's3.us-west-004.backblazeb2.com'],
  [/B2 region \[us-west-004\]/, ''],
  [/B2 bucket name/, 'my-bucket'],
  [/Folder prefix/, 'photos/'],
  [/Hosts the viewer may load photos from \[\*\.backblazeb2\.com\]/, ''],
  [/Email for a USD 5/, 'me@example.com'],
  [/B2 key id/, keyId],
  [/B2 application key/, appKey],
  [/Press Enter once you have copied it/, ''],
];

test('the scripts parse under bash and zsh', () => {
  for (const f of ['common.sh', 'deploy.sh', 'teardown.sh']) {
    assert.equal(spawnSync('/bin/bash', ['-n', join(here, f)]).status, 0, `bash -n ${f}`);
    if (existsSync('/bin/zsh')) assert.equal(spawnSync('/bin/zsh', ['-n', join(here, f)]).status, 0, `zsh -n ${f}`);
  }
});

test('sourcing common.sh runs nothing, and its helpers agree with node', () => {
  const r = rig();
  try {
    const token = crypto.randomBytes(32).toString('base64url');
    const run = (code) => spawnSync('/bin/bash', ['-c', `. "${join(here, 'common.sh')}"; ${code}`], { encoding: 'utf8', env: r.env() });
    assert.equal(run(':').stdout, '');
    assert.equal(run(`printf '%s' "${token}" | sha256_hex`).stdout.trim(), crypto.createHash('sha256').update(token).digest('hex'),
      'the hash deploy.sh stores is the hash the handler computes of the token text');
    const a = run('new_secret').stdout;
    assert.match(a, /^[A-Za-z0-9_-]{43}$/);
    assert.notEqual(a, run('new_secret').stdout);
    assert.equal(r.calls().length, 0, 'no aws call');
  } finally { r.done(); }
});

test('without a named profile, or with the default one, or without a terminal, nothing is called', () => {
  const r = rig();
  try {
    for (const [script, extra] of [['deploy.sh', { GALLERY_AWS_PROFILE: '' }], ['deploy.sh', { GALLERY_AWS_PROFILE: 'default' }], ['teardown.sh', { GALLERY_AWS_PROFILE: '' }], ['teardown.sh', { GALLERY_AWS_PROFILE: 'default' }]]) {
      const res = spawnSync('/bin/bash', [join(here, script)], { encoding: 'utf8', env: r.env(extra), input: '' });
      assert.notEqual(res.status, 0, `${script} ${JSON.stringify(extra)}`);
      assert.match(res.stderr, /GALLERY_AWS_PROFILE is not set|'default' is refused/);
    }
    const noTty = spawnSync('/bin/bash', [join(here, 'deploy.sh')], { encoding: 'utf8', env: r.env(), input: '' });
    assert.notEqual(noTty.status, 0);
    assert.match(noTty.stderr, /terminal/);
    assert.equal(r.calls().length, 0);
    // The only direct `aws` uses: the wrapper that names profile and region, and the check that the CLI exists.
    const text = ['common.sh', 'deploy.sh', 'teardown.sh'].map((f) => readFileSync(join(here, f), 'utf8')).join('\n');
    const direct = text.split('\n').filter((l) => /(^|[^A-Za-z_-])aws /.test(l) && !l.trim().startsWith('#'));
    assert.equal(direct.length, 2, direct.join('\n'));
    assert.ok(direct.some((l) => l.includes('awsx() { aws --profile "$GALLERY_AWS_PROFILE" --region "$REGION" "$@"; }')));
    assert.ok(!/--profile default/.test(text));
  } finally { r.done(); }
});

test('a viewer file of an unknown type stops the deploy before any AWS call', () => {
  const r = rig();
  try {
    writeFileSync(join(r.viewer, 'lib/odd.xyz'), 'x');
    const out = onPty('deploy.sh', r, []);
    assert.notEqual(out.code, 0);
    assert.match(out.out, /unknown file type \.xyz/);
    assert.equal(r.calls().length, 0);
  } finally { r.done(); }
});

test('the wrong account id stops the deploy after the identity check and before anything is written', () => {
  const r = rig();
  try {
    const out = onPty('deploy.sh', r, [[/Type the account id/, '999999999999']]);
    assert.notEqual(out.code, 0);
    assert.match(out.out, /that is not the account id/);
    const names = r.calls().map((c) => `${c[4]} ${c[5]}`);
    assert.ok(names.length > 0 && names.every((n) => /^(sts get-caller-identity|iam list-account-aliases)$/.test(n)), names.join());
  } finally { r.done(); }
});

test('a first deploy: secrets by pipe only, the token once, a profile and region on every call, the right uploads', () => {
  const r = rig();
  try {
    const keyId = crypto.randomBytes(12).toString('hex');
    const appKey = crypto.randomBytes(18).toString('base64url');
    const out = onPty('deploy.sh', r, deploySteps(keyId, appKey));
    assert.equal(out.code, 0, out.out);
    const calls = r.calls();
    assert.ok(calls.length > 15);
    for (const c of calls) {
      assert.deepEqual([c[0], c[1], c[2], c[3]], ['--profile', PROFILE, '--region', 'ap-south-1'], c.join(' '));
    }
    assert.ok(!r.read('calls.log').includes('BAD CALL'));
    // The identity is read before the first write.
    const order = calls.map((c) => `${c[4]} ${c[5]}`);
    assert.ok(order.indexOf('sts get-caller-identity') < order.indexOf('ssm put-parameter'));

    const puts = r.read('puts.log').trim().split('\n').map((l) => JSON.parse(l));
    const byName = Object.fromEntries(puts.map((p) => [p.Name, p]));
    assert.deepEqual(Object.keys(byName).sort(), ['/gallery-share/b2-app-key', '/gallery-share/b2-key-id', '/gallery-share/origin-secret', '/gallery-share/owner-token-sha256']);
    assert.equal(byName['/gallery-share/b2-key-id'].Value, keyId);
    assert.equal(byName['/gallery-share/b2-app-key'].Value, appKey);
    assert.equal(byName['/gallery-share/b2-app-key'].Type, 'SecureString');
    assert.equal(byName['/gallery-share/origin-secret'].Type, 'String', 'CloudFront cannot read a SecureString');
    assert.match(byName['/gallery-share/origin-secret'].Value, /^[A-Za-z0-9_-]{43}$/);

    const tokens = out.out.match(/[A-Za-z0-9_-]{43}/g) ?? [];
    assert.equal(tokens.length, 1, 'the owner token is printed once');
    assert.equal(byName['/gallery-share/owner-token-sha256'].Value, crypto.createHash('sha256').update(tokens[0]).digest('hex'));

    const argv = r.read('calls.log');
    for (const secret of [keyId, appKey, tokens[0], byName['/gallery-share/origin-secret'].Value, byName['/gallery-share/owner-token-sha256'].Value]) {
      assert.ok(!argv.includes(secret), 'a secret was in an argument list');
    }
    assert.ok(!out.out.includes(keyId) && !out.out.includes(appKey), 'typing was echoed');

    const deploy = calls.find((c) => c[5] === 'deploy');
    assert.ok(deploy.includes('CAPABILITY_IAM'));
    for (const p of ['BucketHost=*.backblazeb2.com', 'B2Endpoint=s3.us-west-004.backblazeb2.com', 'B2Region=us-west-004', 'B2Bucket=my-bucket', 'KeyPrefix=photos/', 'AlarmEmail=me@example.com', 'OriginSecretVersion=1']) {
      assert.ok(deploy.includes(p), p);
    }
    assert.ok(calls.some((c) => c[4] === 'cloudformation' && c[5] === 'package' && c.includes('--use-json')));

    const syncs = calls.filter((c) => c[5] === 'sync');
    const find = (src, ext) => syncs.find((c) => c[6] === src && c.includes(`*.${ext}`));
    const mjs = find(r.viewer, 'mjs');
    assert.equal(mjs[mjs.indexOf('--content-type') + 1], 'text/javascript; charset=utf-8');
    assert.equal(mjs[mjs.indexOf('--cache-control') + 1], 'no-cache');
    assert.ok(mjs.includes('s3://physical-ViewerBucket/'));
    assert.ok(mjs.indexOf('assets/*') > mjs.indexOf('*.mjs'), 'assets are excluded after the include');
    const png = find(join(r.viewer, 'assets'), 'png');
    assert.equal(png[png.indexOf('--cache-control') + 1], 'public, max-age=31536000, immutable');
    assert.ok(png.includes('s3://physical-ViewerBucket/assets/'));
    assert.equal(find(r.viewer, 'html')[find(r.viewer, 'html').indexOf('--content-type') + 1], 'text/html; charset=utf-8');
    const inval = calls.find((c) => c[5] === 'create-invalidation');
    assert.deepEqual([inval[inval.indexOf('--distribution-id') + 1], inval[inval.indexOf('--paths') + 1]], ['physical-Distribution', '/*']);
    assert.match(out.out, /Viewer URL: https:\/\/d111111abcdef8\.example\.net/);
    assert.ok(!existsSync(join(r.root, 'viewer', 'gallery-share')) && !/gallery-share\.[A-Za-z0-9]{6}/.test(readdirNames(r.root)), 'the work folder is removed');
  } finally { r.done(); }
});

function readdirNames(dir) {
  return spawnSync('/bin/ls', [dir], { encoding: 'utf8' }).stdout;
}

test('a second deploy that keeps the stored key and token stores and prints nothing secret', () => {
  const r = rig();
  try {
    const first = onPty('deploy.sh', r, deploySteps('k'.repeat(16), 'a'.repeat(24)));
    assert.equal(first.code, 0, first.out);
    const before = r.read('puts.log');
    const second = onPty('deploy.sh', r, [
      [/Type the account id/, ACCOUNT], [/B2 S3 endpoint host/, 's3.us-west-004.backblazeb2.com'], [/B2 region/, ''], [/B2 bucket name/, 'my-bucket'],
      [/Folder prefix/, ''], [/Hosts the viewer/, ''], [/Email for a USD 5/, ''],
      [/B2 key is already stored. Replace it\?/, 'n'], [/owner token already exists/, 'n'],
    ]);
    assert.equal(second.code, 0, second.out);
    assert.equal(r.read('puts.log'), before, 'nothing was written to SSM');
    assert.ok(!/[A-Za-z0-9_-]{43}/.test(second.out.replace(/https?:\/\/\S+/g, '')), 'no token on screen');
    const overrides = r.calls().filter((c) => c[5] === 'deploy').pop();
    assert.ok(overrides.includes('KeyPrefix=') && overrides.includes('AlarmEmail='), 'empty answers are passed on as empty');
  } finally { r.done(); }
});

test('teardown asks for the stack name and deletes in order: files, stack, then (on yes) parameters and artifacts', () => {
  const r = rig();
  try {
    const no = onPty('teardown.sh', r, [[/Type the account id/, ACCOUNT], [/Type the stack name/, 'something-else']]);
    assert.notEqual(no.code, 0);
    assert.ok(!r.calls().some((c) => c[5] === 'delete-stack' || c[5] === 'rm'));
    const yes = onPty('teardown.sh', r, [
      [/Type the account id/, ACCOUNT], [/Type the stack name/, 'gallery-share'], [/Delete the stored B2 key/, 'y'], [/Delete the artifacts bucket/, 'n'],
    ]);
    assert.equal(yes.code, 0, yes.out);
    const names = r.calls().map((c) => `${c[4]} ${c[5]}`);
    const at = (n) => names.indexOf(n);
    assert.ok(at('s3 rm') > -1 && at('s3 rm') < at('cloudformation delete-stack'));
    assert.ok(at('cloudformation delete-stack') < at('cloudformation wait') && at('cloudformation wait') < at('ssm delete-parameters'));
    assert.ok(!names.includes('s3api delete-bucket'), 'the artifacts bucket stays when the answer is no');
    const del = r.calls().find((c) => c[5] === 'delete-parameters');
    assert.deepEqual(del.slice(del.indexOf('--names') + 1), ['/gallery-share/b2-key-id', '/gallery-share/b2-app-key', '/gallery-share/owner-token-sha256', '/gallery-share/origin-secret']);
  } finally { r.done(); }
});
