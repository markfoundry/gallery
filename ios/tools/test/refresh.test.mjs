// ios/tools/refresh.sh, run for real on a scratch repository with a fake xcodebuild and xcrun first on the PATH (they only log), so
// --run is tested too and no device or Xcode is reached. Each layout of the Swift core is a commit made with git plumbing (no hook,
// no identity of anyone's): sealed-bucket/ as a folder or as a submodule, ios/GalleryCore/ from before the package moved, or none.
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { chmodSync, copyFileSync, existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

const tools = fileURLToPath(new URL('..', import.meta.url));
const scratch = fileURLToPath(new URL('../../../tmp/', import.meta.url)); // the repository's untracked tmp/, never /tmp
const UDID = '00008110-TESTDEVICE';
const WHO = { GIT_AUTHOR_NAME: 'Layout', GIT_AUTHOR_EMAIL: 'layout@example.invalid', GIT_COMMITTER_NAME: 'Layout', GIT_COMMITTER_EMAIL: 'layout@example.invalid' };
const APP = { 'ios/App/Gallery.xcodeproj/project.pbxproj': 'the project' };

function rig() {
  mkdirSync(scratch, { recursive: true });
  const root = mkdtempSync(join(scratch, 'refresh-'));
  const repo = join(root, 'repo');
  const sub = join(repo, 'sealed-bucket');
  const bin = join(root, 'bin');
  const derived = join(root, 'derived');
  const log = join(root, 'tools.log');
  let n = 0;
  const git = (cwd, args, { env = {}, input } = {}) => {
    const res = spawnSync('git', args, { cwd, encoding: 'utf8', input, env: { ...process.env, ...WHO, ...env } });
    assert.equal(res.status, 0, `git ${args.join(' ')}: ${res.stderr}`);
    return res.stdout.trim();
  };
  /** A commit of exactly these files (and gitlinks), made from blobs and a private index: the work tree is never touched. */
  const commit = (cwd, files, links = {}) => {
    const env = { GIT_INDEX_FILE: join(root, `index-${n++}`) };
    for (const [path, text] of Object.entries(files)) {
      git(cwd, ['update-index', '--add', '--cacheinfo', `100644,${git(cwd, ['hash-object', '-w', '--stdin'], { input: text })},${path}`], { env });
    }
    for (const [path, sha] of Object.entries(links)) git(cwd, ['update-index', '--add', '--cacheinfo', `160000,${sha},${path}`], { env });
    return git(cwd, ['commit-tree', git(cwd, ['write-tree'], { env }), '-m', 'a layout']);
  };
  for (const d of [repo, sub, bin, join(repo, 'ios/tools')]) mkdirSync(d, { recursive: true });
  git(root, ['init', '-q', repo]);
  git(root, ['init', '-q', sub]);
  copyFileSync(join(tools, 'refresh.sh'), join(repo, 'ios/tools/refresh.sh'));
  // The script and the submodule's checkout are not part of the commits: excluded, so the checkout counts as clean.
  writeFileSync(join(repo, '.git/info/exclude'), 'ios/tools/refresh.sh\nsealed-bucket/\n');
  for (const name of ['xcodebuild', 'xcrun']) {
    writeFileSync(join(bin, name), `#!/bin/sh\nprintf '%s\\n' "${name} $*" >> "${log}"\n`);
    chmodSync(join(bin, name), 0o755);
  }
  const devices = join(root, 'devices.json');
  writeFileSync(devices, JSON.stringify({ result: { devices: [{ hardwareProperties: { udid: UDID }, connectionProperties: { transportType: 'wired' } }] } }));
  const run = (mode, ref) => {
    rmSync(derived, { recursive: true, force: true });
    rmSync(log, { force: true });
    const res = spawnSync('/bin/bash', [join(repo, 'ios/tools/refresh.sh'), mode, '--ref', ref, '--device', UDID, '--devices-json', devices], {
      encoding: 'utf8', env: { ...process.env, PATH: `${bin}:${process.env.PATH}`, GALLERY_DERIVED: derived },
    });
    return { ...res, tools: existsSync(log) ? readFileSync(log, 'utf8') : '' };
  };
  const layouts = {
    old: commit(repo, { ...APP, 'ios/GalleryCore/Package.swift': 'before the move' }),
    folder: commit(repo, { ...APP, 'sealed-bucket/Package.swift': 'the package as a folder' }),
    none: commit(repo, APP),
  };
  const pinned = commit(sub, { 'Package.swift': 'the package as a submodule' });
  layouts.submodule = commit(repo, APP, { 'sealed-bucket': pinned });
  layouts.notFetched = commit(repo, APP, { 'sealed-bucket': '1'.repeat(40) });
  layouts.noManifest = commit(repo, APP, { 'sealed-bucket': commit(sub, { 'README.md': 'no Package.swift' }) });
  return { root, derived, layouts, run, done: () => rmSync(root, { recursive: true, force: true }) };
}

test('a commit from before the move builds from ios/GalleryCore, in --dry-run and in --run', () => {
  const r = rig();
  try {
    const dry = r.run('--dry-run', r.layouts.old);
    assert.equal(dry.status, 0, dry.stderr);
    assert.match(dry.stdout, /the Swift core is ios\/GalleryCore\/Package\.swift/);
    assert.match(dry.stdout, /^\+ xcodebuild /m);
    assert.equal(dry.tools, '', '--dry-run runs nothing');
    assert.ok(!existsSync(r.derived), '--dry-run makes no folder');
    const real = r.run('--run', r.layouts.old);
    assert.equal(real.status, 0, real.stderr);
    assert.equal(readFileSync(join(r.derived, 'src/ios/GalleryCore/Package.swift'), 'utf8'), 'before the move');
    assert.match(real.tools, new RegExp(`^xcodebuild -quiet -project ${r.derived}/src/ios/App/Gallery\\.xcodeproj `, 'm'));
    assert.match(real.tools, /^xcrun devicectl device install app --device 00008110-TESTDEVICE /m);
  } finally { r.done(); }
});

test('the package as a folder or as a submodule builds, in --dry-run and in --run', () => {
  const r = rig();
  try {
    for (const [layout, made] of [['folder', 'the package as a folder'], ['submodule', 'the package as a submodule']]) {
      const dry = r.run('--dry-run', r.layouts[layout]);
      assert.equal(dry.status, 0, `${layout}: ${dry.stderr}`);
      assert.match(dry.stdout, /the Swift core is sealed-bucket\/Package\.swift/);
      if (layout === 'submodule') assert.match(dry.stdout, /^\+ git -C \S*sealed-bucket archive [0-9a-f]{40} \| tar /m);
      const real = r.run('--run', r.layouts[layout]);
      assert.equal(real.status, 0, `${layout}: ${real.stderr}`);
      assert.equal(readFileSync(join(r.derived, 'src/sealed-bucket/Package.swift'), 'utf8'), made);
      assert.match(real.tools, /^xcodebuild /m);
    }
  } finally { r.done(); }
});

test('a commit without the Swift core stops before anything is built, and --dry-run stops with the same words as --run', () => {
  const r = rig();
  try {
    for (const [layout, said] of [
      ['none', /has no Swift core \(no sealed-bucket\/Package\.swift and no ios\/GalleryCore\/Package\.swift\)\. Nothing was built\./],
      ['notFetched', /the package's commit 1{40} is not in \S+: run git submodule update --init\. Nothing was built\./],
      ['noManifest', /the package's commit [0-9a-f]{40} has no Package\.swift\. Nothing was built\./],
    ]) {
      const dry = r.run('--dry-run', r.layouts[layout]);
      const real = r.run('--run', r.layouts[layout]);
      for (const res of [dry, real]) {
        assert.equal(res.status, 1, layout);
        assert.match(res.stderr, said, layout);
        assert.doesNotMatch(res.stdout, /xcodebuild/, `${layout}: no build step is printed`);
        assert.equal(res.tools, '', `${layout}: nothing is run`);
      }
      assert.equal(dry.stderr, real.stderr, `${layout}: the same failure in both modes`);
      assert.ok(!existsSync(join(r.derived, 'src')), `${layout}: nothing was archived`);
    }
  } finally { r.done(); }
});
