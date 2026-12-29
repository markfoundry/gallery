// deploy.sh and teardown.sh, run for real under bash 3.2 on a pseudo terminal, with a fake `aws` first on the PATH.
// The real AWS CLI is never reachable: PATH holds only the fake, /usr/bin and /bin.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync, existsSync, chmodSync, copyFileSync, readdirSync } from 'node:fs';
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
  const svc = join(root, 'service');
  mkdirSync(bin);
  mkdirSync(fakeDir);
  mkdirSync(svc);
  for (const f of ['common.sh', 'deploy.sh', 'teardown.sh', 'template.yaml']) {
    copyFileSync(join(here, f), join(svc, f));
    chmodSync(join(svc, f), 0o755);
  }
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
  const workDirs = () => readdirSync(svc).filter((f) => f.startsWith('.work.'));
  return { root, svc, bin, fakeDir, viewer, env, read, calls, workDirs, done: () => rmSync(root, { recursive: true, force: true }) };
}

function onPty(script, r, steps, extraEnv = {}) {
  const config = { argv: ['/bin/bash', join(r.svc, script)], env: r.env(extraEnv), cwd: r.root, steps: steps.map(([re, reply]) => [re.source, reply]), timeout: 40 };
  const res = spawnSync('python3', ['-I', join(here, 'test/pty_run.py'), JSON.stringify(config)], { encoding: 'utf8' });
  assert.equal(res.status, 0, res.stderr);
  return JSON.parse(res.stdout);
}

const deploySteps = (keyId, appKey, reserved = '') => [
  [/Type the account id/, ACCOUNT],
  [/B2 S3 endpoint host/, 's3.us-west-004.backblazeb2.com'],
  [/B2 region \[us-west-004\]/, ''],
  [/B2 bucket name/, 'my-bucket'],
  [/Folder prefix/, 'photos/'],
  [/Hosts the viewer may load photos from \[\*\.backblazeb2\.com\]/, ''],
  [/Email for a USD 5/, 'me@example.com'],
  [/Reserved concurrency/, reserved],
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
      const res = spawnSync('/bin/bash', [join(r.svc, script)], { encoding: 'utf8', env: r.env(extra), input: '' });
      assert.notEqual(res.status, 0, `${script} ${JSON.stringify(extra)}`);
      assert.match(res.stderr, /GALLERY_AWS_PROFILE is not set|'default' is refused/);
    }
    const noTty = spawnSync('/bin/bash', [join(r.svc, 'deploy.sh')], { encoding: 'utf8', env: r.env(), input: '' });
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

/** The parameter files the fake CLI was given for CloudFormation, one per deploy, as { key: value }. */
const deployedParams = (r) => r.read('params.log').split('\n').filter(Boolean).map((l) => Object.fromEntries(JSON.parse(l).map((p) => [p.ParameterKey, p.ParameterValue])));

test('a first deploy: no secret on any command line, 600 files in a 700 folder that is gone after, the token once, the right uploads', () => {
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
    assert.deepEqual(Object.keys(byName).sort(), ['/gallery-share/b2-app-key', '/gallery-share/b2-key-id', '/gallery-share/owner-token-sha256']);
    assert.equal(byName['/gallery-share/b2-key-id'].Value, keyId);
    assert.equal(byName['/gallery-share/b2-app-key'].Value, appKey);
    assert.ok(Object.values(byName).every((p) => p.Type === 'SecureString'));

    const tokens = out.out.match(/[A-Za-z0-9_-]{43}/g) ?? [];
    assert.equal(tokens.length, 1, 'the owner token is printed once');
    assert.equal(byName['/gallery-share/owner-token-sha256'].Value, crypto.createHash('sha256').update(tokens[0]).digest('hex'));

    const [params] = deployedParams(r);
    assert.match(params.OriginSecret, /^[A-Za-z0-9_-]{43}$/, 'a new stack gets a new origin secret');
    assert.deepEqual({ ...params, OriginSecret: 'x' }, {
      BucketHost: '*.backblazeb2.com', B2Endpoint: 's3.us-west-004.backblazeb2.com', B2Region: 'us-west-004', B2Bucket: 'my-bucket',
      KeyPrefix: 'photos/', AlarmEmail: 'me@example.com', ReservedConcurrency: '', OriginSecret: 'x',
    });

    const argv = r.read('calls.log');
    for (const secret of [keyId, appKey, tokens[0], params.OriginSecret, byName['/gallery-share/owner-token-sha256'].Value]) {
      assert.ok(!argv.includes(secret), 'a secret was in an argument list');
    }
    assert.ok(!out.out.includes(keyId) && !out.out.includes(appKey) && !out.out.includes(params.OriginSecret), 'a secret was printed or echoed');

    // Every file the CLI read from the work folder was private, in a private folder under the service folder.
    const files = r.read('files.log').trim().split('\n').map((l) => l.split(' '));
    assert.equal(files.length, 4, 'three puts and one parameter file');
    for (const [fileMode, dirMode, path] of files) {
      assert.equal(fileMode, '600');
      assert.equal(dirMode, '700');
      assert.ok(path.startsWith(`${r.svc}/.work.`), path);
    }
    assert.deepEqual(r.workDirs(), [], 'the work folder is gone');

    const deploy = calls.find((c) => c[5] === 'deploy');
    assert.ok(deploy.includes('CAPABILITY_IAM'));
    assert.ok(deploy[deploy.indexOf('--parameter-overrides') + 1].startsWith('file://'), 'the parameters come from a file, not the command line');
    assert.ok(!deploy.some((a) => a.includes('B2Bucket=') || a.includes('OriginSecret')));
    assert.ok(calls.some((c) => c[4] === 'cloudformation' && c[5] === 'package' && c.includes('--use-json')));

    const syncs = calls.filter((c) => c[5] === 'sync');
    const find = (src, ext) => syncs.find((c) => c[6] === src && c.includes(`*.${ext}`));
    const mjs = find(r.viewer, 'mjs');
    assert.equal(mjs[mjs.indexOf('--content-type') + 1], 'text/javascript; charset=utf-8');
    assert.equal(mjs[mjs.indexOf('--cache-control') + 1], 'no-cache');
    assert.ok(mjs.includes('s3://physical-ViewerBucket/'));
    assert.ok(mjs.indexOf('assets/*') > mjs.indexOf('*.mjs'), 'assets are excluded after the include');
    assert.ok(mjs.includes('viewer-config.json'), 'the deploy writes that file, a sync must not delete it');
    const png = find(join(r.viewer, 'assets'), 'png');
    assert.equal(png[png.indexOf('--cache-control') + 1], 'public, max-age=31536000, immutable');
    assert.ok(png.includes('s3://physical-ViewerBucket/assets/'));
    const html = find(r.viewer, 'html');
    assert.equal(html[html.indexOf('--content-type') + 1], 'text/html; charset=utf-8');
    assert.equal(html[html.indexOf('--cache-control') + 1], 'no-cache');

    assert.equal(r.read('viewer-config.uploaded'), '{"host":"s3.us-west-004.backblazeb2.com","bucket":"my-bucket","prefix":"photos/"}\n');
    const cp = calls.find((c) => c[4] === 's3' && c[5] === 'cp');
    assert.equal(cp[7], 's3://physical-ViewerBucket/viewer-config.json');
    assert.equal(cp[cp.indexOf('--cache-control') + 1], 'no-cache');
    assert.equal(cp[cp.indexOf('--content-type') + 1], 'application/json; charset=utf-8');

    const inval = calls.find((c) => c[5] === 'create-invalidation');
    assert.deepEqual([inval[inval.indexOf('--distribution-id') + 1], inval[inval.indexOf('--paths') + 1]], ['physical-Distribution', '/*']);
    assert.match(out.out, /Viewer URL: https:\/\/d111111abcdef8\.example\.net/);
  } finally { r.done(); }
});

test('a failed deploy still removes the work folder', () => {
  const r = rig();
  try {
    const out = onPty('deploy.sh', r, deploySteps('k'.repeat(16), 'a'.repeat(24)), { FAKE_AWS_FAIL: 'deploy' });
    assert.notEqual(out.code, 0);
    assert.deepEqual(r.workDirs(), []);
  } finally { r.done(); }
});

test('Ctrl-C at a secret prompt ends the deploy and removes the work folder', () => {
  const r = rig();
  try {
    const out = onPty('deploy.sh', r, [...deploySteps('k'.repeat(16), 'a'.repeat(24)).slice(0, 8), [/B2 key id/, '\u0003']]);
    assert.notEqual(out.code, 0);
    assert.deepEqual(r.workDirs(), []);
    assert.equal(r.read('puts.log'), '', 'nothing was stored');
  } finally { r.done(); }
});

test('a second deploy that keeps the stored key and token stores and prints nothing secret', () => {
  const r = rig();
  try {
    const first = onPty('deploy.sh', r, deploySteps('k'.repeat(16), 'a'.repeat(24)));
    assert.equal(first.code, 0, first.out);
    const before = r.read('puts.log');
    const again = (extraEnv) => onPty('deploy.sh', r, [
      [/Type the account id/, ACCOUNT], [/B2 S3 endpoint host/, 's3.us-west-004.backblazeb2.com'], [/B2 region/, ''], [/B2 bucket name/, 'my-bucket'],
      [/Folder prefix/, ''], [/Hosts the viewer/, ''], [/Email for a USD 5/, ''], [/Reserved concurrency/, '3'],
      [/B2 key is already stored. Replace it\?/, 'n'], [/owner token already exists/, 'n'],
    ], extraEnv);
    const second = again();
    assert.equal(second.code, 0, second.out);
    assert.equal(r.read('puts.log'), before, 'nothing was written to SSM');
    assert.ok(!/[A-Za-z0-9_-]{43}/.test(second.out.replace(/https?:\/\/\S+/g, '')), 'no token on screen');
    const [one, two] = deployedParams(r);
    assert.equal('OriginSecret' in two, false, 'the stack keeps its own origin secret');
    assert.deepEqual([two.KeyPrefix, two.AlarmEmail, two.ReservedConcurrency], ['', '', '3'], 'empty answers are passed on as empty');
    assert.equal(r.read('viewer-config.uploaded'), '{"host":"s3.us-west-004.backblazeb2.com","bucket":"my-bucket","prefix":""}\n');
    const stuck = again({ FAKE_AWS_STATUS: 'REVIEW_IN_PROGRESS' });
    assert.equal(stuck.code, 0, stuck.out);
    assert.match(deployedParams(r)[2].OriginSecret, /^[A-Za-z0-9_-]{43}$/, 'a stack with only a failed first changeset has no secret to keep');
    const broken = again({ FAKE_AWS_STATUS: 'ROLLBACK_COMPLETE' });
    assert.notEqual(broken.code, 0);
    assert.match(broken.out, /run teardown\.sh/);
    assert.equal(deployedParams(r).length, 3, 'nothing was deployed');
    const third = again({ GALLERY_ROTATE_ORIGIN: '1' });
    assert.equal(third.code, 0, third.out);
    const rotated = deployedParams(r)[3].OriginSecret;
    assert.match(rotated, /^[A-Za-z0-9_-]{43}$/);
    assert.notEqual(rotated, one.OriginSecret, 'rotating makes a new secret');
    assert.deepEqual(r.workDirs(), []);
  } finally { r.done(); }
});

test('teardown asks for the stack name and deletes in order: files, stack, then (on yes) parameters and artifacts', () => {
  const r = rig();
  try {
    const no = onPty('teardown.sh', r, [[/Type the account id/, ACCOUNT], [/Type the stack name/, 'something-else']]);
    assert.notEqual(no.code, 0);
    assert.ok(!r.calls().some((c) => c[5] === 'delete-stack' || c[5] === 'rm'));
    const yes = onPty('teardown.sh', r, [
      [/Type the account id/, ACCOUNT], [/Type the stack name/, 'gallery-share'], [/Delete the stored B2 key and the owner token hash/, 'y'], [/Delete the artifacts bucket/, 'n'],
    ]);
    assert.equal(yes.code, 0, yes.out);
    const names = r.calls().map((c) => `${c[4]} ${c[5]}`);
    const at = (n) => names.indexOf(n);
    assert.ok(at('s3 rm') > -1 && at('s3 rm') < at('cloudformation delete-stack'));
    assert.ok(at('cloudformation delete-stack') < at('cloudformation wait') && at('cloudformation wait') < at('ssm delete-parameters'));
    assert.ok(!names.includes('s3api delete-bucket'), 'the artifacts bucket stays when the answer is no');
    const del = r.calls().find((c) => c[5] === 'delete-parameters');
    assert.deepEqual(del.slice(del.indexOf('--names') + 1), ['/gallery-share/b2-key-id', '/gallery-share/b2-app-key', '/gallery-share/owner-token-sha256']);
  } finally { r.done(); }
});
