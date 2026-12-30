// deploy.sh and teardown.sh, run for real under bash 3.2 on a pseudo terminal, with a fake `aws` first on the PATH.
// The real AWS CLI is never reachable: PATH holds only the fake, some logging shims, /usr/bin and /bin.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import crypto from 'node:crypto';
import { spawnSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync, existsSync, chmodSync, copyFileSync, readdirSync, renameSync, symlinkSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { join } from 'node:path';

const here = fileURLToPath(new URL('..', import.meta.url));
const scratch = fileURLToPath(new URL('../../tmp/', import.meta.url)); // the package's untracked tmp/, never /tmp
const PROFILE = 'test-profile';
const ACCOUNT = '111122223333';
const SHIMMED = ['openssl', 'grep', 'sed', 'awk', 'tr', 'find', 'sort', 'mktemp', 'chmod', 'rm', 'cat', 'dirname', 'paste', 'tee', 'mkdir', 'stat', 'cp'];

/** What a viewer folder looks like in a developer's tree: what ships, and what must never be uploaded. */
const VIEWER_FILES = {
  ships: ['index.html', 'library.html', 'sw.js', 'app/main.js', 'lib/a.mjs', 'lib/b.js', 'assets/viewer.css', 'assets/logo.png'],
  stays: ['viewer-config.json', 'dev/serve.mjs', 'dev/seed.mjs', 'test/viewer.test.mjs', 'lib/a.test.mjs', 'app/.hidden.js', 'app/.cache/leak.js', 'README.md', 'lib/README.md', 'notes.txt', 'style.css', 'new-tool.mjs'],
};
/** The pages and the worker name what they load, as the real ones do (and what deploy.sh must not skip): an address with a scheme,
 * a fragment or a query is fine, every other one must ship. */
const PAGES = {
  'index.html': '<link rel="icon" href="data:,"><link rel="stylesheet" href="assets/viewer.css"><link rel="modulepreload" href="lib/b.js"><script type="module" src="app/main.js"></script>',
  'library.html': '<link rel="stylesheet" href="./assets/viewer.css?v=1"><img src="assets/logo.png" alt=""><a href="#top">top</a><a href="https://example.com/">x</a><script type="module" src="app/main.js"></script>',
  'sw.js': "import { a } from './lib/a.mjs';\n",
};

/** A rig with `host: true` is laid out as the package inside a host app: the service in pkg/service, the app's viewer in web/viewer. */
function rig({ host = false } = {}) {
  mkdirSync(scratch, { recursive: true });
  const root = mkdtempSync(join(scratch, 'scripts-'));
  const bin = join(root, 'bin');
  const fakeDir = join(root, 'fake');
  const viewer = join(root, host ? 'web/viewer' : 'viewer');
  const svc = join(root, host ? 'pkg/service' : 'service');
  for (const d of [bin, fakeDir, svc, viewer]) mkdirSync(d, { recursive: true });
  for (const f of ['common.sh', 'deploy.sh', 'teardown.sh', 'template.yaml']) {
    copyFileSync(join(here, f), join(svc, f));
    chmodSync(join(svc, f), 0o755);
  }
  copyFileSync(join(here, 'test/fake-aws.sh'), join(bin, 'aws'));
  chmodSync(join(bin, 'aws'), 0o755);
  // A shim per tool the scripts use: it logs the arguments of every command, then runs the real one. A secret that reached
  // ANY command line, not only aws, would show in argv-all.log.
  for (const name of SHIMMED) {
    const real = ['/usr/bin', '/bin'].map((d) => join(d, name)).find((p) => existsSync(p));
    writeFileSync(join(bin, name), `#!/bin/sh\n{ printf '%s' "${name}"; for a in "$@"; do printf ' %s' "$a"; done; echo; } >> "$FAKE_AWS_DIR/argv-all.log"\nexec ${real} "$@"\n`);
    chmodSync(join(bin, name), 0o755);
  }
  for (const f of [...VIEWER_FILES.ships, ...VIEWER_FILES.stays]) {
    mkdirSync(join(viewer, f, '..'), { recursive: true });
    writeFileSync(join(viewer, f), f === 'viewer-config.json' ? '{"host":"","bucket":"","prefix":""}' : PAGES[f] ?? `content of ${f}`);
  }
  // In a host app lib is a link to the package's js/lib, beside the service (as web/viewer/lib is to sealed-bucket/js/lib).
  if (host) {
    mkdirSync(join(root, 'pkg/js'));
    renameSync(join(viewer, 'lib'), join(root, 'pkg/js/lib'));
    symlinkSync('../../pkg/js/lib', join(viewer, 'lib'));
  }
  /** The environment of a run; a key given as undefined is left out (GALLERY_VIEWER_DIR: undefined runs with it unset). */
  const env = (extra = {}) => {
    const all = {
      PATH: `${bin}:/usr/bin:/bin`, HOME: root, TMPDIR: `${root}/`, TERM: 'xterm', FAKE_AWS_DIR: fakeDir, GALLERY_VIEWER_DIR: viewer,
      GALLERY_AWS_PROFILE: PROFILE, ...extra,
    };
    for (const k of Object.keys(all)) if (all[k] === undefined) delete all[k];
    return all;
  };
  const read = (f) => (existsSync(join(fakeDir, f)) ? readFileSync(join(fakeDir, f), 'utf8') : '');
  /** The logged calls, one array of arguments each. */
  const calls = () => read('calls.log').split('\n--\n').filter(Boolean).map((c) => c.split('\n'));
  const names = () => calls().map((c) => `${c[4]} ${c[5]}`);
  const workDirs = () => readdirSync(svc).filter((f) => f.startsWith('.work.'));
  /** Makes the fake account hold a stack (as after a deploy), and optionally this stack's artifacts bucket. */
  const seedStack = ({ bucket } = {}) => {
    mkdirSync(join(fakeDir, 'state'), { recursive: true });
    writeFileSync(join(fakeDir, 'state/stack'), '');
    if (bucket) {
      writeFileSync(join(fakeDir, 'state/buckets'), `${bucket}\n`);
      writeFileSync(join(fakeDir, `state/tag_${bucket}`), 'gallery-share\n');
    }
  };
  return { root, svc, bin, fakeDir, viewer, env, read, calls, names, workDirs, seedStack, done: () => rmSync(root, { recursive: true, force: true }) };
}

function onPty(script, r, steps, extraEnv = {}) {
  const config = { argv: ['/bin/bash', join(r.svc, script)], env: r.env(extraEnv), cwd: r.root, steps: steps.map(([re, reply]) => [re.source, reply]), timeout: 40 };
  const res = spawnSync('python3', ['-I', join(here, 'test/pty_run.py'), JSON.stringify(config)], { encoding: 'utf8' });
  assert.equal(res.status, 0, res.stderr);
  return JSON.parse(res.stdout);
}

const SETTINGS = (reserved = '', ownerReserved = '') => [
  [/B2 S3 endpoint host/, 's3.us-west-004.backblazeb2.com'],
  [/B2 region \[us-west-004\]/, ''],
  [/B2 bucket name/, 'my-bucket'],
  [/Folder prefix/, 'photos/'],
  [/Hosts the viewer may load photos from \[\*\.backblazeb2\.com\]/, ''],
  [/Email for a USD 5/, 'me@example.com'],
  [/Reserved concurrency for the PUBLIC/, reserved],
  [/Reserved concurrency for the OWNER/, ownerReserved],
];
const deploySteps = (keyId, appKey, reserved = '', ownerReserved = '') => [
  [/Type the account id/, ACCOUNT], ...SETTINGS(reserved, ownerReserved),
  [/B2 key id/, keyId], [/B2 application key/, appKey], [/Press Enter once you have copied it/, ''],
];
/** The second and later deploys: every answer is the default (what the stack has), the stored key and token are kept. */
const redeploySteps = (reserved) => [
  [/Type the account id/, ACCOUNT],
  [/B2 S3 endpoint host.*\[s3\.us-west-004\.backblazeb2\.com\]/, ''], [/B2 region \[us-west-004\]/, ''], [/B2 bucket name \[my-bucket\]/, ''],
  [/Folder prefix.*\[photos\/\]/, ''], [/Hosts the viewer may load photos from \[\*\.backblazeb2\.com\]/, ''], [/Email for a USD 5.*\[me@example\.com\]/, ''],
  [/Reserved concurrency for the PUBLIC/, reserved ?? ''], [/Reserved concurrency for the OWNER/, ''],
  [/B2 key is already stored. Replace it\?/, 'n'], [/owner token already exists/, 'n'],
];

/** The parameter files the fake CLI was given for CloudFormation, one per deploy, as { key: value }. */
const deployedParams = (r) => r.read('params.log').split('\n').filter(Boolean).map((l) => Object.fromEntries(JSON.parse(l).map((p) => [p.ParameterKey, p.ParameterValue])));
/** The files copied to the viewer bucket, in order, as [key, content type, cache control]. */
const uploads = (r) => r.calls().filter((c) => c[4] === 's3' && c[5] === 'cp').map((c) => [c[7].replace('s3://physical-ViewerBucket/', ''), c[c.indexOf('--content-type') + 1], c[c.indexOf('--cache-control') + 1]]);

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

test('a viewer file of an unknown type inside a shipped folder stops the deploy before any AWS call; a stray one outside does not', () => {
  const r = rig();
  try {
    writeFileSync(join(r.viewer, 'lib/odd.xyz'), 'x');
    const out = onPty('deploy.sh', r, []);
    assert.notEqual(out.code, 0);
    assert.match(out.out, /unknown file type \.xyz/);
    assert.equal(r.calls().length, 0);
    assert.deepEqual(r.workDirs(), []);
  } finally { r.done(); }
});

test('the wrong account id stops the deploy after the identity check and before anything is written', () => {
  const r = rig();
  try {
    const out = onPty('deploy.sh', r, [[/Type the account id/, '999999999999']]);
    assert.notEqual(out.code, 0);
    assert.match(out.out, /that is not the account id/);
    assert.ok(r.names().length > 0 && r.names().every((n) => /^(sts get-caller-identity|iam list-account-aliases)$/.test(n)), r.names().join());
  } finally { r.done(); }
});

test('a first deploy: no secret on any command line, 600 files in a 700 folder that is gone after, the token once', () => {
  const r = rig();
  try {
    const keyId = crypto.randomBytes(12).toString('hex');
    const appKey = crypto.randomBytes(18).toString('base64url');
    const out = onPty('deploy.sh', r, deploySteps(keyId, appKey));
    assert.equal(out.code, 0, out.out);
    const calls = r.calls();
    assert.ok(calls.length > 15);
    for (const c of calls) assert.deepEqual([c[0], c[1], c[2], c[3]], ['--profile', PROFILE, '--region', 'ap-south-1'], c.join(' '));
    assert.ok(!r.read('calls.log').includes('BAD CALL'));
    assert.ok(r.names().indexOf('sts get-caller-identity') < r.names().indexOf('ssm put-parameter'), 'the identity is read before the first write');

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
      KeyPrefix: 'photos/', AlarmEmail: 'me@example.com', ReservedConcurrency: '', OwnerReservedConcurrency: '', OriginSecret: 'x',
    });

    // No secret on any command line: not aws's, and not any other tool's either (openssl, grep, sed, ... are logged by shims).
    const everyArgv = r.read('calls.log') + r.read('argv-all.log');
    assert.ok(r.read('argv-all.log').includes('openssl rand'), 'the shims see the tools');
    for (const secret of [keyId, appKey, tokens[0], params.OriginSecret, byName['/gallery-share/owner-token-sha256'].Value]) {
      assert.ok(!everyArgv.includes(secret), 'a secret was in an argument list');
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
    assert.equal(deploy[deploy.indexOf('--tags') + 1], 'gallery-share-service=true', 'the stack is marked as ours');
    assert.ok(!deploy.some((a) => a.includes('B2Bucket=') || a.includes('OriginSecret')));
    assert.ok(calls.some((c) => c[4] === 'cloudformation' && c[5] === 'package' && c.includes('--use-json')));
    assert.match(out.out, /Viewer URL: https:\/\/d111111abcdef8\.example\.net/);

    const inval = calls.find((c) => c[5] === 'create-invalidation');
    assert.deepEqual([inval[inval.indexOf('--distribution-id') + 1], inval[inval.indexOf('--paths') + 1]], ['physical-Distribution', '/*']);
  } finally { r.done(); }
});

test('the viewer upload is an allow-list: dev, tests, notes, a README and anything new never go up, every file is no-cache, pages come last', () => {
  const r = rig();
  try {
    const out = onPty('deploy.sh', r, deploySteps('k'.repeat(16), 'a'.repeat(24)), { FAKE_REMOTE_KEYS: ['dev/serve.mjs', 'old-page.html', 'index.html', 'viewer-config.json', 'lib/removed.js'].join('\t') });
    assert.equal(out.code, 0, out.out);
    const sent = uploads(r);
    // The config the deploy writes goes first, then folders (sorted), then sw.js and the pages, index.html last.
    assert.deepEqual(sent.map((u) => u[0]), ['viewer-config.json', 'assets/logo.png', 'assets/viewer.css', 'lib/a.mjs', 'lib/b.js', 'app/main.js', 'sw.js', 'library.html', 'index.html']);
    for (const [key, type, cache] of sent) {
      assert.equal(cache, 'no-cache', `${key}: every viewer file is no-cache, assets/ too`);
      const ext = key.split('.').pop();
      assert.equal(type, { mjs: 'text/javascript; charset=utf-8', js: 'text/javascript; charset=utf-8', css: 'text/css; charset=utf-8', png: 'image/png', html: 'text/html; charset=utf-8', json: 'application/json; charset=utf-8' }[ext], key);
    }
    // No file outside the list is the source of a copy (the pre-existing remote strays are only ever removed).
    const copies = r.calls().filter((c) => c[5] === 'cp').map((c) => c.join(' ')).join('\n');
    for (const f of VIEWER_FILES.stays.filter((x) => x !== 'viewer-config.json')) assert.ok(!copies.includes(`${r.viewer}/${f}`), `${f} was copied`);
    assert.equal(copies.split('\n').length, sent.length);
    assert.ok(!/max-age|immutable/.test(r.read('calls.log')), 'no long cache anywhere');
    assert.match(out.out, /Not uploaded[\s\S]*app\/\.cache\/leak\.js[\s\S]*dev\/serve\.mjs[\s\S]*notes\.txt/, 'a file in a hidden folder stays too');
    // What the generated config says, not the committed placeholder.
    assert.equal(r.read('viewer-config.uploaded'), '{"host":"s3.us-west-004.backblazeb2.com","bucket":"my-bucket","prefix":"photos/"}\n');
    // The bucket holds the list and nothing else: the strays that were already there are removed, the pages and the config stay.
    const removed = r.calls().filter((c) => c[4] === 's3' && c[5] === 'rm').map((c) => c[6]);
    assert.deepEqual(removed.sort(), ['s3://physical-ViewerBucket/dev/serve.mjs', 's3://physical-ViewerBucket/lib/removed.js', 's3://physical-ViewerBucket/old-page.html']);
  } finally { r.done(); }
});

test('a viewer whose lib is a link (as in the app, to the package js/lib) uploads the files behind it and keeps them in the bucket', () => {
  const r = rig();
  try {
    renameSync(join(r.viewer, 'lib'), join(r.root, 'js-lib'));
    symlinkSync('../js-lib', join(r.viewer, 'lib'));
    const out = onPty('deploy.sh', r, deploySteps('k'.repeat(16), 'a'.repeat(24)), { FAKE_REMOTE_KEYS: ['lib/a.mjs', 'lib/removed.js'].join('\t') });
    assert.equal(out.code, 0, out.out);
    assert.deepEqual(uploads(r).map((u) => u[0]).filter((k) => k.startsWith('lib/')), ['lib/a.mjs', 'lib/b.js']);
    assert.match(out.out, /Not uploaded[\s\S]*lib\/README\.md/);
    const removed = r.calls().filter((c) => c[4] === 's3' && c[5] === 'rm').map((c) => c[6]);
    assert.deepEqual(removed, ['s3://physical-ViewerBucket/lib/removed.js']);
  } finally { r.done(); }
});

test('a lib that is missing, a link that does not resolve (a plain cp -R copy, an uninitialised submodule) or holds nothing that ships stops the deploy before any AWS call', () => {
  // Without this the deploy would upload no lib/ file and then remove every lib/ file from the live viewer's bucket.
  const cases = [
    ['missing', (r) => rmSync(join(r.viewer, 'lib'), { recursive: true }), /no lib folder in .*viewer/],
    ['a link to nothing', (r) => { rmSync(join(r.viewer, 'lib'), { recursive: true }); symlinkSync('../sealed-bucket/js/lib', join(r.viewer, 'lib')); }, /lib is a link that does not resolve \(\.\.\/sealed-bucket\/js\/lib\)[\s\S]*git submodule update --init/],
    ['nothing that ships', (r) => { for (const f of ['lib/a.mjs', 'lib/b.js']) rmSync(join(r.viewer, f)); }, /lib in .*viewer holds no file that ships/],
  ];
  for (const [name, breakIt, said] of cases) {
    const r = rig();
    try {
      breakIt(r);
      const out = onPty('deploy.sh', r, [[/Type the account id/, '999999999999']]);
      assert.notEqual(out.code, 0, name);
      assert.match(out.out, said, name);
      assert.equal(r.calls().length, 0, `${name}: no AWS call`);
      assert.deepEqual(r.workDirs(), [], name);
    } finally { r.done(); }
  }
  // cp -R keeps a link as a link: the copy's relative lib points at a folder that is not beside the copy.
  const r = rig();
  try {
    renameSync(join(r.viewer, 'lib'), join(r.root, 'js-lib'));
    symlinkSync('../js-lib', join(r.viewer, 'lib'));
    const copy = join(r.root, 'copies/viewer');
    mkdirSync(join(copy, '..'));
    assert.equal(spawnSync('/bin/cp', ['-R', r.viewer, copy]).status, 0);
    const out = onPty('deploy.sh', r, [[/Type the account id/, '999999999999']], { GALLERY_VIEWER_DIR: copy });
    assert.notEqual(out.code, 0);
    assert.match(out.out, /lib is a link that does not resolve \(\.\.\/js-lib\)/);
    assert.equal(r.calls().length, 0, 'no AWS call');
  } finally { r.done(); }
});

test('with GALLERY_VIEWER_DIR unset the deploy uploads the host app\'s web/viewer, and stops before any AWS call when there is none', () => {
  const r = rig({ host: true });
  try {
    const out = onPty('deploy.sh', r, deploySteps('k'.repeat(16), 'a'.repeat(24)), { GALLERY_VIEWER_DIR: undefined });
    assert.equal(out.code, 0, out.out);
    assert.match(out.out, new RegExp(`Viewer: ${r.root}/web/viewer \\(lib: ${r.root}/pkg/js/lib\\)\\r?\\n`), 'the folder it found and where its lib is, as plain paths');
    assert.deepEqual(uploads(r).map((u) => u[0]), ['viewer-config.json', 'assets/logo.png', 'assets/viewer.css', 'lib/a.mjs', 'lib/b.js', 'app/main.js', 'sw.js', 'library.html', 'index.html']);
    assert.ok(r.calls().filter((c) => c[5] === 'cp').every((c) => c[6].startsWith(`${r.root}/web/viewer/`) || c[6].includes('/.work.')), 'every file came from web/viewer');
  } finally { r.done(); }
  // The variable wins over the host's viewer.
  const both = rig({ host: true });
  try {
    const other = join(both.root, 'other');
    assert.equal(spawnSync('/bin/cp', ['-RL', both.viewer, other]).status, 0);
    const out = onPty('deploy.sh', both, deploySteps('k'.repeat(16), 'a'.repeat(24)), { GALLERY_VIEWER_DIR: other });
    assert.equal(out.code, 0, out.out);
    assert.match(out.out, new RegExp(`Viewer: ${other} \\(lib: ${other}/lib\\)\\r?\\n`));
    assert.ok(both.calls().filter((c) => c[5] === 'cp').every((c) => !c[6].startsWith(`${both.root}/web/`)), 'nothing came from web/viewer');
  } finally { both.done(); }
  // The package on its own (no host viewer beside it) needs the variable.
  {
    const none = rig({ host: true });
    try {
      rmSync(join(none.root, 'web'), { recursive: true });
      const out = onPty('deploy.sh', none, [[/Type the account id/, '999999999999']], { GALLERY_VIEWER_DIR: undefined });
      assert.notEqual(out.code, 0);
      assert.match(out.out, /GALLERY_VIEWER_DIR is not set and there is no host app's viewer at .*web\/viewer: set GALLERY_VIEWER_DIR/);
      assert.equal(none.calls().length, 0, 'no AWS call');
      assert.deepEqual(none.workDirs(), []);
    } finally { none.done(); }
  }
});

test('a viewer that would not work stops the deploy before any AWS call, and the bucket keeps what it holds', () => {
  // Step 5 removes every key that is not on the list, so a viewer missing a folder, a page or a file a page needs would break the live one.
  const remote = { FAKE_REMOTE_KEYS: ['index.html', 'library.html', 'sw.js', 'app/main.js', 'lib/a.mjs', 'lib/b.js', 'assets/viewer.css'].join('\t') };
  const gone = (f) => (r) => rmSync(join(r.viewer, f), { recursive: true });
  const cases = [
    ['app missing', gone('app'), /no app folder in .*viewer/],
    ['app a link to nothing', (r) => { gone('app')(r); symlinkSync('../nowhere', join(r.viewer, 'app')); }, /app is a link that does not resolve \(\.\.\/nowhere\)/],
    ['app with only notes', gone('app/main.js'), /app in .*viewer holds no file that ships/],
    ['assets missing', gone('assets'), /no assets folder in .*viewer/],
    ['library.html missing', gone('library.html'), /has no library\.html/],
    ['sw.js missing', gone('sw.js'), /has no sw\.js/],
    ['lib without a file sw.js imports', gone('lib/a.mjs'), /the pages or sw\.js name files that do not ship: lib\/a\.mjs/],
    ['a page naming a file that is not there', (r) => writeFileSync(join(r.viewer, 'index.html'), `${PAGES['index.html']}<script src="app/gone.js"></script>`), /name files that do not ship: app\/gone\.js/],
    ['lib/b.js a link', (r) => { gone('lib/b.js')(r); writeFileSync(join(r.root, 'b.js'), 'outside'); symlinkSync('../../b.js', join(r.viewer, 'lib/b.js')); }, /links below .*viewer\/lib are never published[\s\S]*lib\/b\.js/],
  ];
  for (const [name, breakIt, said] of cases) {
    const r = rig();
    try {
      breakIt(r);
      const out = onPty('deploy.sh', r, [[/Type the account id/, ACCOUNT]], remote);
      assert.notEqual(out.code, 0, name);
      assert.match(out.out, said, name);
      assert.equal(r.calls().length, 0, `${name}: no AWS call, so nothing in the bucket is copied over or removed`);
      assert.deepEqual(r.workDirs(), [], name);
    } finally { r.done(); }
  }
});

test('the host app\'s viewer must take its lib from this package: one that resolves into another checkout stops the deploy', () => {
  const r = rig({ host: true });
  try {
    mkdirSync(join(r.root, 'other/js'), { recursive: true });
    spawnSync('/bin/cp', ['-R', join(r.root, 'pkg/js/lib'), join(r.root, 'other/js/lib')]);
    rmSync(join(r.viewer, 'lib'));
    symlinkSync('../../other/js/lib', join(r.viewer, 'lib'));
    const out = onPty('deploy.sh', r, [[/Type the account id/, ACCOUNT]], { GALLERY_VIEWER_DIR: undefined });
    assert.notEqual(out.code, 0);
    assert.match(out.out, new RegExp(`takes lib from ${r.root}/other/js/lib, not from this package's js/lib \\(${r.root}/pkg/js/lib\\)`));
    assert.equal(r.calls().length, 0, 'no AWS call');
  } finally { r.done(); }
});

test('the artifacts bucket has an unguessable name, a tag, and the account as its expected owner on every call', () => {
  const r = rig();
  try {
    assert.equal(onPty('deploy.sh', r, deploySteps('k'.repeat(16), 'a'.repeat(24))).code, 0);
    const calls = r.calls();
    const created = calls.find((c) => c[5] === 'create-bucket');
    const name = created[created.indexOf('--bucket') + 1];
    assert.match(name, /^gallery-share-artifacts-111122223333-ap-south-1-[0-9a-f]{12}$/);
    const tagging = calls.find((c) => c[5] === 'put-bucket-tagging');
    assert.equal(tagging[tagging.indexOf('--tagging') + 1], 'TagSet=[{Key=gallery-share-service,Value=gallery-share}]');
    const pkg = calls.find((c) => c[5] === 'package');
    assert.equal(pkg[pkg.indexOf('--s3-bucket') + 1], name);
    // Every s3api call that can name its owner does (the fake notes any that does not).
    assert.ok(!r.read('calls.log').includes('NO OWNER'), r.read('calls.log').split('\n').filter((l) => l.startsWith('NO OWNER')).join());
    for (const c of calls.filter((x) => x[4] === 's3api' && x[5] !== 'create-bucket' && x[5] !== 'list-buckets')) {
      assert.equal(c[c.indexOf('--expected-bucket-owner') + 1], ACCOUNT, c.join(' '));
    }
    // The next deploy finds the same bucket again, and checks it before it uses it.
    const again = onPty('deploy.sh', r, redeploySteps());
    assert.equal(again.code, 0, again.out);
    assert.equal(r.calls().filter((c) => c[5] === 'create-bucket').length, 1, 'no second bucket');
    const second = r.calls().filter((c) => c[5] === 'package').pop();
    assert.equal(second[second.indexOf('--s3-bucket') + 1], name);
    assert.ok(r.names().includes('s3api head-bucket'));
    assert.ok(!r.read('calls.log').includes('NO OWNER'), 'the check of an existing bucket names the owner too');
  } finally { r.done(); }
});

test('a bucket with the same name prefix but another stack tag is not used', () => {
  const r = rig();
  try {
    const other = 'gallery-share-artifacts-111122223333-ap-south-1-aaaaaaaaaaaa';
    mkdirSync(join(r.fakeDir, 'state'), { recursive: true });
    writeFileSync(join(r.fakeDir, 'state/buckets'), `${other}\n`);
    writeFileSync(join(r.fakeDir, `state/tag_${other}`), 'some-other-stack\n');
    assert.equal(onPty('deploy.sh', r, deploySteps('k'.repeat(16), 'a'.repeat(24))).code, 0);
    const pkg = r.calls().find((c) => c[5] === 'package');
    assert.notEqual(pkg[pkg.indexOf('--s3-bucket') + 1], other);
    assert.equal(r.calls().filter((c) => c[5] === 'create-bucket').length, 1);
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
    const out = onPty('deploy.sh', r, [...deploySteps('k'.repeat(16), 'a'.repeat(24)).slice(0, 9), [/B2 key id/, '\u0003']]);
    assert.notEqual(out.code, 0);
    assert.deepEqual(r.workDirs(), []);
    assert.equal(r.read('puts.log'), '', 'nothing was stored');
  } finally { r.done(); }
});

test('later deploys offer what the stack has, keep its origin secret, and make one only for a new stack or a rotation', () => {
  const r = rig();
  try {
    assert.equal(onPty('deploy.sh', r, deploySteps('k'.repeat(16), 'a'.repeat(24))).code, 0);
    const before = r.read('puts.log');
    const second = onPty('deploy.sh', r, redeploySteps('3'));
    assert.equal(second.code, 0, second.out);
    assert.equal(r.read('puts.log'), before, 'nothing was written to SSM');
    assert.ok(!/[A-Za-z0-9_-]{43}/.test(second.out.replace(/https?:\/\/\S+/g, '')), 'no token on screen');
    const [one, two] = deployedParams(r);
    assert.equal('OriginSecret' in two, false, 'the stack keeps its own origin secret');
    const { OriginSecret: _kept, ...first } = one;
    assert.deepEqual({ ...two, ReservedConcurrency: '' }, first, 'every other answer was the default, so nothing changed');
    assert.equal(two.ReservedConcurrency, '3');
    assert.equal(r.read('viewer-config.uploaded'), '{"host":"s3.us-west-004.backblazeb2.com","bucket":"my-bucket","prefix":"photos/"}\n');

    // A stack with only a failed first changeset has no secret to keep.
    const stuck = onPty('deploy.sh', r, deploySteps('k'.repeat(16), 'a'.repeat(24)).slice(0, 9).concat([[/B2 key is already stored. Replace it\?/, 'n'], [/owner token already exists/, 'n']]).filter(([re]) => !/B2 key id|application key/.test(re.source)), { FAKE_AWS_STATUS: 'REVIEW_IN_PROGRESS' });
    assert.equal(stuck.code, 0, stuck.out);
    assert.match(deployedParams(r)[2].OriginSecret, /^[A-Za-z0-9_-]{43}$/);
    // A failed or rolled-back stack cannot be updated: the script says to run teardown.sh and deploys nothing.
    const broken = onPty('deploy.sh', r, [[/Type the account id/, ACCOUNT]], { FAKE_AWS_STATUS: 'ROLLBACK_COMPLETE' });
    assert.notEqual(broken.code, 0);
    assert.match(broken.out, /run teardown\.sh/);
    assert.equal(deployedParams(r).length, 3, 'nothing was deployed');
    // Rotation makes a new one.
    const rotated = onPty('deploy.sh', r, redeploySteps(), { GALLERY_ROTATE_ORIGIN: '1' });
    assert.equal(rotated.code, 0, rotated.out);
    const secret = deployedParams(r)[3].OriginSecret;
    assert.match(secret, /^[A-Za-z0-9_-]{43}$/);
    assert.notEqual(secret, one.OriginSecret, 'rotating makes a new secret');
    assert.deepEqual(r.workDirs(), []);
  } finally { r.done(); }
});

test('an error that is not "no such stack" never passes for a new stack (no new origin secret from a throttled call)', () => {
  const r = rig();
  try {
    assert.equal(onPty('deploy.sh', r, deploySteps('k'.repeat(16), 'a'.repeat(24))).code, 0);
    const out = onPty('deploy.sh', r, [[/Type the account id/, ACCOUNT]], { FAKE_AWS_DESCRIBE_ERROR: '1' });
    assert.notEqual(out.code, 0);
    assert.match(out.out, /could not read stack gallery-share/);
    assert.equal(deployedParams(r).length, 1, 'no second deploy, so no new origin secret');
  } finally { r.done(); }
});

const confirmSteps = (stack = 'gallery-share') => [[/Type the account id/, ACCOUNT], [/Type the stack name/, stack]];

test('teardown asks for the stack name and deletes in order: files, stack, then (on yes) parameters and the code bucket', () => {
  const r = rig();
  try {
    const bucket = 'gallery-share-artifacts-111122223333-ap-south-1-0123456789ab';
    r.seedStack({ bucket });
    const no = onPty('teardown.sh', r, confirmSteps('something-else'));
    assert.notEqual(no.code, 0);
    assert.ok(!r.calls().some((c) => c[5] === 'delete-stack' || c[5] === 'rm'));
    const yes = onPty('teardown.sh', r, [...confirmSteps(), [/Delete the stored B2 key and the owner token hash/, 'y'], [/Delete this stack's Lambda code/, 'y']], { FAKE_ARTIFACT_KEYS: 'gallery-share/abc\tgallery-share/def' });
    assert.equal(yes.code, 0, yes.out);
    const at = (n) => r.names().indexOf(n);
    assert.ok(at('s3 rm') > -1 && at('s3 rm') < at('cloudformation delete-stack'));
    assert.ok(at('cloudformation delete-stack') < at('cloudformation wait') && at('cloudformation wait') < at('ssm delete-parameters'));
    const del = r.calls().find((c) => c[5] === 'delete-parameters');
    assert.deepEqual(del.slice(del.indexOf('--names') + 1), ['/gallery-share/b2-key-id', '/gallery-share/b2-app-key', '/gallery-share/owner-token-sha256']);
    // Only this stack's code is removed, object by object, then the empty bucket.
    const deleted = r.calls().filter((c) => c[5] === 'delete-object').map((c) => c[c.indexOf('--key') + 1]);
    assert.deepEqual(deleted, ['gallery-share/abc', 'gallery-share/def']);
    const listing = r.calls().find((c) => c[5] === 'list-objects-v2' && c.includes('--prefix'));
    assert.equal(listing[listing.indexOf('--prefix') + 1], 'gallery-share/', 'another stack\'s code in the same bucket is not listed, so not deleted');
    assert.ok(r.names().includes('s3api delete-bucket'));
    assert.ok(!r.read('calls.log').includes('NO OWNER'));
  } finally { r.done(); }
});

test('teardown keeps the code bucket when something else is in it, and when the answer is no', () => {
  for (const [answer, other] of [['y', '1'], ['n', '']]) {
    const r = rig();
    try {
      const bucket = 'gallery-share-artifacts-111122223333-ap-south-1-0123456789ab';
      r.seedStack({ bucket });
      const out = onPty('teardown.sh', r, [...confirmSteps(), [/Delete the stored B2 key/, 'n'], [/Delete this stack's Lambda code/, answer]], { FAKE_ARTIFACT_KEYS: 'gallery-share/abc', FAKE_ARTIFACT_OTHER: other });
      assert.equal(out.code, 0, out.out);
      assert.ok(!r.names().includes('s3api delete-bucket'), `answer ${answer}`);
      assert.ok(!r.names().includes('ssm delete-parameters'));
    } finally { r.done(); }
  }
});

test('a first deploy that failed and was rolled back can be torn down, with or without a viewer bucket', () => {
  for (const extra of [
    { FAKE_AWS_STATUS: 'ROLLBACK_COMPLETE', FAKE_AWS_NO_BUCKET: '1' },
    { FAKE_AWS_STATUS: 'ROLLBACK_COMPLETE', FAKE_AWS_BUCKET_GONE: '1' },
    { FAKE_AWS_STATUS: 'CREATE_FAILED', FAKE_AWS_BUCKET_GONE: '1' },
    { FAKE_AWS_STATUS: 'REVIEW_IN_PROGRESS', FAKE_AWS_NO_BUCKET: '1' },
  ]) {
    const r = rig();
    try {
      r.seedStack();
      const out = onPty('teardown.sh', r, [...confirmSteps(), [/Delete the stored B2 key/, 'n']], extra);
      assert.equal(out.code, 0, `${JSON.stringify(extra)}: ${out.out}`);
      assert.ok(r.names().includes('cloudformation delete-stack'), JSON.stringify(extra));
      assert.ok(!r.names().includes('s3 rm'), 'there was no bucket to empty');
    } finally { r.done(); }
  }
});

test('teardown leaves a stack alone that deploy.sh did not make, or that is not there', () => {
  const foreign = rig();
  try {
    foreign.seedStack();
    const out = onPty('teardown.sh', foreign, confirmSteps(), { FAKE_AWS_TAG: 'none' });
    assert.notEqual(out.code, 0);
    assert.match(out.out, /was not made by deploy\.sh/);
    assert.ok(!foreign.names().some((n) => ['cloudformation delete-stack', 's3 rm', 'ssm delete-parameters'].includes(n)), foreign.names().join());
    const wrongTag = onPty('teardown.sh', foreign, confirmSteps(), { FAKE_AWS_TAG: 'false' });
    assert.notEqual(wrongTag.code, 0);
    assert.ok(!foreign.names().includes('cloudformation delete-stack'));
  } finally { foreign.done(); }
  const none = rig();
  try {
    const out = onPty('teardown.sh', none, confirmSteps());
    assert.notEqual(out.code, 0);
    assert.match(out.out, /there is no stack gallery-share/);
    assert.ok(!none.names().includes('cloudformation delete-stack'));
  } finally { none.done(); }
});
