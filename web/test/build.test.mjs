// web/build.sh: the viewer as plain files. In the tree lib/ is a link to the package's js/lib; in the build it is real files.
// Every case that could remove a folder runs on a copy of the script in a scratch repository, never on the real web/viewer.
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { chmodSync, copyFileSync, existsSync, lstatSync, mkdirSync, mkdtempSync, readFileSync, readdirSync, readlinkSync, renameSync, rmSync, symlinkSync, writeFileSync } from 'node:fs';
import { join, relative } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

const web = fileURLToPath(new URL('..', import.meta.url));
const scratch = fileURLToPath(new URL('../../tmp/', import.meta.url)); // the repository's untracked tmp/, never /tmp
const MARKER = '.viewer-build';

/** Every entry under dir (not following links): regular files and links, as paths relative to dir. */
function walk(dir, skip = [], base = dir, found = { files: [], links: [] }) {
  for (const name of readdirSync(dir)) {
    const path = join(dir, name);
    const rel = relative(base, path);
    if (skip.includes(rel)) continue;
    const st = lstatSync(path);
    if (st.isSymbolicLink()) found.links.push(rel);
    else if (st.isDirectory()) walk(path, skip, base, found);
    else found.files.push(rel);
  }
  return found;
}

/** What viewer_files (the list deploy.sh uploads) says for a viewer folder, read from the given common.sh. */
function ships(common, viewer) {
  const run = spawnSync('/bin/bash', ['-c', '. "$1"; viewer_files "$2"', 'x', common, viewer], { encoding: 'utf8' });
  assert.equal(run.status, 0, run.stderr);
  return run.stdout.trim().split('\n');
}

/** A gallery-shaped repository with a copy of build.sh and the package's common.sh: a viewer with what ships and what must not. */
function rig() {
  mkdirSync(scratch, { recursive: true });
  const root = mkdtempSync(join(scratch, 'web-build-'));
  const repo = join(root, 'repo');
  const viewer = join(repo, 'web/viewer');
  const files = {
    'web/viewer/index.html': 'share page', 'web/viewer/library.html': 'library page', 'web/viewer/sw.js': 'worker',
    'web/viewer/viewer-config.json': '{"host":"","bucket":"","prefix":""}', 'web/viewer/README.md': 'notes', 'web/viewer/notes.txt': 'notes',
    'web/viewer/app/main.js': 'main', 'web/viewer/app/main.test.mjs': 'test', 'web/viewer/app/.hidden.js': 'hidden',
    'web/viewer/assets/viewer.css': 'css', 'web/viewer/dev/serve.mjs': 'dev server',
    'sealed-bucket/js/lib/stream.js': 'stream', 'sealed-bucket/js/lib/README.md': 'notes', 'sealed-bucket/js/lib/stream.test.mjs': 'test',
    'site/page.html': 'a tracked page', 'outside.json': '{"not":"the viewer"}',
  };
  for (const [path, text] of Object.entries(files)) {
    mkdirSync(join(repo, path, '..'), { recursive: true });
    writeFileSync(join(repo, path), text);
  }
  copyFileSync(join(web, 'build.sh'), join(repo, 'web/build.sh'));
  mkdirSync(join(repo, 'sealed-bucket/service'));
  copyFileSync(join(web, '../sealed-bucket/service/common.sh'), join(repo, 'sealed-bucket/service/common.sh'));
  symlinkSync('../../sealed-bucket/js/lib', join(viewer, 'lib'));
  writeFileSync(join(repo, '.gitignore'), 'dist/\n');
  // Tracked means in the index: no commit, so no identity and no hook.
  for (const args of [['init', '-q', repo], ['-C', repo, 'add', '.']]) assert.equal(spawnSync('git', args).status, 0, args.join(' '));
  const build = (...out) => spawnSync('/bin/bash', [join(repo, 'web/build.sh'), ...out], { encoding: 'utf8' });
  /** The repository's files and links with their contents, to show a refused build changed nothing. */
  const snapshot = () => {
    const { files: f, links } = walk(repo, ['.git']);
    return [...f.map((p) => `${p}=${readFileSync(join(repo, p), 'utf8')}`), ...links.map((p) => `${p}->${readlinkSync(join(repo, p))}`)].sort();
  };
  return { root, repo, viewer, build, snapshot, done: () => rmSync(root, { recursive: true, force: true }) };
}

test('the build holds exactly what deploy.sh uploads, lib as plain files and no link, plus the config placeholder and the marker', () => {
  const r = rig();
  try {
    const run = r.build();
    assert.equal(run.status, 0, run.stderr);
    const dist = join(r.repo, 'web/dist');
    const found = walk(dist);
    assert.deepEqual(found.links, [], 'no link: lib is a folder of real files');
    assert.deepEqual(found.files.sort(), [MARKER, 'app/main.js', 'assets/viewer.css', 'index.html', 'lib/stream.js', 'library.html', 'sw.js', 'viewer-config.json']);
    assert.deepEqual([...ships(join(r.repo, 'sealed-bucket/service/common.sh'), r.viewer), 'viewer-config.json', MARKER].sort(), found.files.sort());
    assert.equal(readFileSync(join(dist, 'lib/stream.js'), 'utf8'), 'stream');
  } finally { r.done(); }
});

test('an existing folder is replaced only when an earlier build made it (or it is empty); a file or a link is refused', () => {
  const r = rig();
  try {
    const outs = join(r.root, 'outs'); // outside the repository: only the marker decides
    mkdirSync(outs);
    const one = join(outs, 'one');
    assert.equal(r.build(one).status, 0);
    writeFileSync(join(one, 'app/stale.js'), 'from an older viewer');
    assert.equal(r.build(one).status, 0);
    assert.ok(!existsSync(join(one, 'app/stale.js')), 'the second build replaced the first');
    // An index.html is not a build (what the old check went by): the folder is left as it is.
    const site = join(outs, 'site');
    mkdirSync(site);
    writeFileSync(join(site, 'index.html'), 'mine');
    writeFileSync(join(site, 'keep.txt'), 'x');
    const refused = r.build(site);
    assert.equal(refused.status, 1);
    assert.match(refused.stderr, /not an earlier build of the viewer \(no \.viewer-build\)/);
    assert.deepEqual(readdirSync(site).sort(), ['index.html', 'keep.txt']);
    assert.equal(readFileSync(join(site, 'index.html'), 'utf8'), 'mine');
    const empty = join(outs, 'empty');
    mkdirSync(empty);
    assert.equal(r.build(empty).status, 0);
    assert.ok(existsSync(join(empty, MARKER)));
    const file = join(outs, 'file');
    writeFileSync(file, 'x');
    assert.equal(r.build(file).status, 1);
    assert.equal(readFileSync(file, 'utf8'), 'x');
    const link = join(outs, 'link');
    symlinkSync('one', link);
    const viaLink = r.build(link);
    assert.equal(viaLink.status, 1);
    assert.match(viaLink.stderr, /is a link/);
    assert.ok(existsSync(join(one, 'index.html')), 'the build behind the link is kept');
  } finally { r.done(); }
});

test('web/viewer, a folder inside it or inside lib\'s target, and in the repository any folder git does not ignore or tracks a file in are refused, and nothing changes', () => {
  const r = rig();
  try {
    const before = r.snapshot();
    for (const [out, said] of [
      [r.viewer, /is the viewer or inside it, or inside lib's target/],
      [join(r.viewer, 'app'), /is the viewer or inside it, or inside lib's target/],
      [join(r.repo, 'sealed-bucket/js/lib/out'), /is the viewer or inside it, or inside lib's target/],
      [join(r.repo, 'site'), /git does not ignore/],
      [join(r.repo, 'web/new'), /git does not ignore/], // new, inside a tracked folder
      [join(r.repo, 'web'), /is or holds the viewer/],
      [r.repo, /is or holds the repository/],
    ]) {
      const run = r.build(out);
      assert.equal(run.status, 1, out);
      assert.match(run.stderr, said, out);
    }
    assert.deepEqual(r.snapshot(), before);
    // A folder git ignores but tracks a file in is refused too, even with the marker in it.
    writeFileSync(join(r.repo, '.gitignore'), 'dist/\nsite/\n');
    writeFileSync(join(r.repo, 'site', MARKER), '');
    const tracked = r.build(join(r.repo, 'site'));
    assert.equal(tracked.status, 1);
    assert.match(tracked.stderr, /git tracks files in/);
    assert.equal(readFileSync(join(r.repo, 'site/page.html'), 'utf8'), 'a tracked page');
  } finally { r.done(); }
});

test('a folder that is or holds the repository, the viewer or lib\'s target is refused even with a marker in it', () => {
  const r = rig();
  try {
    // A stray marker in a folder above the clone (or in the home folder) must never let the build remove the clone.
    writeFileSync(join(r.root, MARKER), '');
    const above = r.build(r.root);
    assert.equal(above.status, 1);
    assert.match(above.stderr, /is or holds the repository/);
    assert.ok(existsSync(join(r.repo, '.git')) && existsSync(join(r.viewer, 'index.html')), 'the clone is all there');
    // lib's target outside the repository: the folder that holds it is refused too.
    const elsewhere = join(r.root, 'elsewhere');
    mkdirSync(elsewhere);
    renameSync(join(r.repo, 'sealed-bucket/js'), join(elsewhere, 'js'));
    rmSync(join(r.viewer, 'lib'));
    symlinkSync('../../../elsewhere/js/lib', join(r.viewer, 'lib'));
    writeFileSync(join(elsewhere, MARKER), '');
    const holdsLib = r.build(elsewhere);
    assert.equal(holdsLib.status, 1);
    assert.match(holdsLib.stderr, /is or holds lib's target/);
    assert.ok(existsSync(join(elsewhere, 'js/lib/stream.js')));
  } finally { r.done(); }
});

test('in another git checkout (a Pages site) the build refuses its root and any folder its git does not ignore', () => {
  const r = rig();
  try {
    const pages = join(r.root, 'pages');
    mkdirSync(pages);
    writeFileSync(join(pages, 'index.html'), 'the site');
    writeFileSync(join(pages, '.gitignore'), 'dist/\n');
    for (const args of [['init', '-q', pages], ['-C', pages, 'add', '.']]) assert.equal(spawnSync('git', args).status, 0, args.join(' '));
    writeFileSync(join(pages, MARKER), '');
    const root = r.build(pages);
    assert.equal(root.status, 1);
    assert.match(root.stderr, /is the root of the git checkout/);
    const notIgnored = r.build(join(pages, 'viewer'));
    assert.equal(notIgnored.status, 1);
    assert.match(notIgnored.stderr, /git does not ignore \(in .*pages\)/);
    assert.ok(!existsSync(join(pages, 'viewer')));
    assert.equal(r.build(join(pages, 'dist')).status, 0, 'a folder the site ignores is fine');
    assert.equal(readFileSync(join(pages, 'index.html'), 'utf8'), 'the site');
  } finally { r.done(); }
});

test('a marker that travelled with a copy does not make a folder a build: anything a build does not write, or a .git anywhere, is refused', () => {
  const r = rig();
  try {
    const outs = join(r.root, 'outs');
    mkdirSync(outs);
    const one = join(outs, 'one');
    assert.equal(r.build(one).status, 0);
    // The build copied into a site of its own (cp -R web/dist/. site/): the marker came along with it.
    const site = join(outs, 'site');
    mkdirSync(site);
    assert.equal(spawnSync('/bin/cp', ['-R', `${one}/.`, site]).status, 0);
    writeFileSync(join(site, 'CNAME'), 'photos.example.org');
    writeFileSync(join(site, 'notes.txt'), 'mine');
    // Names that are part of allowed ones (index of index.html, js of sw.js) are still foreign: the match is by whole name.
    writeFileSync(join(site, 'index'), 'mine');
    mkdirSync(join(site, 'js'));
    const extra = r.build(site);
    assert.equal(extra.status, 1);
    assert.match(extra.stderr, /holds what a build does not write: CNAME index js notes\.txt/);
    assert.equal(readFileSync(join(site, 'CNAME'), 'utf8'), 'photos.example.org');
    const nested = join(outs, 'nested');
    mkdirSync(nested);
    assert.equal(spawnSync('/bin/cp', ['-R', `${one}/.`, nested]).status, 0);
    mkdirSync(join(nested, 'app/.git'));
    const withGit = r.build(nested);
    assert.equal(withGit.status, 1);
    assert.match(withGit.stderr, /holds a git repository/);
    assert.ok(existsSync(join(nested, 'app/.git')));
  } finally { r.done(); }
});

test('a link named with a trailing slash is still a link, and refused', () => {
  const r = rig();
  try {
    const outs = join(r.root, 'outs');
    mkdirSync(outs);
    const one = join(outs, 'one');
    assert.equal(r.build(one).status, 0);
    symlinkSync('one', join(outs, 'link'));
    for (const name of ['link/', 'link//']) {
      const run = r.build(join(outs, name));
      assert.equal(run.status, 1, name);
      assert.match(run.stderr, /is a link/, name);
    }
    assert.ok(existsSync(join(one, 'index.html')), 'the build behind the link is kept');
  } finally { r.done(); }
});

test('an out whose last part is . or .., the root folder, or a top-level folder is refused for what it is', () => {
  const r = rig();
  try {
    const outs = join(r.root, 'outs');
    mkdirSync(outs);
    const one = join(outs, 'one');
    assert.equal(r.build(one).status, 0);
    for (const name of [`${one}/.`, `${one}/./`, `${one}/..`, '/']) {
      const run = r.build(name);
      assert.equal(run.status, 1, name);
      assert.match(run.stderr, /ends in \. or \.\. or is \/: name the folder itself/, name);
    }
    assert.ok(existsSync(join(one, 'index.html')), 'the build is kept');
    // A folder at the top (here the one that holds the rig) is read as /name, not //name, so it is seen to hold the repository.
    const top = `/${r.root.split('/')[1]}`;
    const run = r.build(top);
    assert.equal(run.status, 1);
    assert.match(run.stderr, new RegExp(`^build\\.sh: ${top} is or holds the repository \\(`));
  } finally { r.done(); }
});

/** The shells build.sh is run with: macOS's bash 3.2, and a bash 5 where one is installed (cd reads - as OLDPWD in bash 5). */
const SHELLS = ['/bin/bash', '/opt/homebrew/bin/bash', '/usr/local/bin/bash'].filter((s) => existsSync(s));

test('an out that starts with a dash, or a folder named -, is a name under every bash, and CDPATH plays no part', () => {
  for (const shell of SHELLS) {
    const r = rig();
    try {
      const outs = join(r.root, 'outs');
      for (const d of ['-d', '-', 'sub']) mkdirSync(join(outs, d), { recursive: true });
      // Where cd would go if it read - as OLDPWD or looked the name up in CDPATH: nothing may land there.
      const elsewhere = join(r.root, 'elsewhere');
      mkdirSync(join(elsewhere, 'sub'), { recursive: true });
      const env = { ...process.env, OLDPWD: elsewhere, CDPATH: elsewhere };
      for (const name of ['-h', '-d/-h', '-/x', 'sub/x']) {
        const run = spawnSync(shell, [join(r.repo, 'web/build.sh'), name], { encoding: 'utf8', cwd: outs, env });
        assert.equal(run.status, 0, `${shell} ${name}: ${run.stderr}`);
        assert.ok(existsSync(join(outs, name, MARKER)) && existsSync(join(outs, name, 'index.html')), `${shell} ${name} lands in outs/${name}`);
      }
      assert.deepEqual(readdirSync(elsewhere), ['sub'], shell);
      assert.deepEqual(readdirSync(join(elsewhere, 'sub')), [], shell);
    } finally { r.done(); }
  }
  assert.ok(SHELLS.length >= 1);
});

test('an unreadable folder is not taken for an empty one, and a stray marker never sets off a search below the folder\'s top', () => {
  const r = rig();
  const locked = join(r.root, 'locked');
  try {
    mkdirSync(locked);
    writeFileSync(join(locked, 'keep.txt'), 'x');
    chmodSync(locked, 0o000);
    const run = r.build(locked);
    chmodSync(locked, 0o755);
    assert.equal(run.status, 1);
    assert.match(run.stderr, /could not read .*locked: not removing it/);
    assert.equal(readFileSync(join(locked, 'keep.txt'), 'utf8'), 'x');
    // A marker at the top of a big folder (a home folder) that holds other things is refused from its top alone: no walk below it.
    const stray = join(r.root, 'stray');
    mkdirSync(join(stray, 'deep/deeper'), { recursive: true });
    writeFileSync(join(stray, MARKER), '');
    writeFileSync(join(stray, 'notes.txt'), 'mine');
    const bin = join(r.root, 'bin');
    const log = join(r.root, 'find.log');
    mkdirSync(bin);
    writeFileSync(join(bin, 'find'), `#!/bin/sh\nprintf '%s\\n' "$*" >> "${log}"\nexec /usr/bin/find "$@"\n`);
    chmodSync(join(bin, 'find'), 0o755);
    const walk = spawnSync('/bin/bash', [join(r.repo, 'web/build.sh'), stray], { encoding: 'utf8', env: { ...process.env, PATH: `${bin}:${process.env.PATH}` } });
    assert.equal(walk.status, 1);
    assert.match(walk.stderr, /holds what a build does not write: deep notes\.txt/);
    const finds = readFileSync(log, 'utf8');
    assert.match(finds, /-type f/, 'the shim saw the searches of viewer_files');
    assert.ok(!finds.includes(stray), `no search of the folder itself:\n${finds}`);
  } finally {
    if (existsSync(locked)) chmodSync(locked, 0o755);
    r.done();
  }
});

test('the top-level names a rebuild accepts are the ones this build writes: a name the viewer no longer ships is refused', () => {
  const r = rig();
  try {
    writeFileSync(join(r.viewer, 'favicon.svg'), '<svg/>');
    const outs = join(r.root, 'outs');
    mkdirSync(outs);
    const one = join(outs, 'one');
    assert.equal(r.build(one).status, 0);
    assert.ok(existsSync(join(one, 'favicon.svg')));
    assert.equal(r.build(one).status, 0, 'a name the build writes is accepted');
    writeFileSync(join(one, 'favicon.png'), 'from an older viewer'); // the viewer has no favicon.png
    const run = r.build(one);
    assert.equal(run.status, 1);
    assert.match(run.stderr, /holds what a build does not write: favicon\.png/);
    assert.equal(readFileSync(join(one, 'favicon.png'), 'utf8'), 'from an older viewer');
  } finally { r.done(); }
});

test('a marker that is a link does not make a folder a build', () => {
  const r = rig();
  try {
    const outs = join(r.root, 'outs');
    mkdirSync(outs);
    const one = join(outs, 'one');
    assert.equal(r.build(one).status, 0);
    rmSync(join(one, MARKER));
    writeFileSync(join(outs, 'a-marker'), '');
    symlinkSync('../a-marker', join(one, MARKER));
    const run = r.build(one);
    assert.equal(run.status, 1);
    assert.match(run.stderr, /not an earlier build of the viewer \(no \.viewer-build\)/);
    assert.ok(existsSync(join(one, 'index.html')));
  } finally { r.done(); }
});

test('the cut trailing slash holds on its own: a file named with a slash', () => {
  const r = rig();
  try {
    const outs = join(r.root, 'outs');
    mkdirSync(outs);
    // Only the cut slash sees this one: test -e is false for "file/", so the file would pass for a missing folder and be removed.
    const file = join(outs, 'file');
    writeFileSync(file, 'keep');
    const slashed = r.build(`${file}/`);
    assert.equal(slashed.status, 1);
    assert.match(slashed.stderr, /is not a folder/);
    assert.equal(readFileSync(file, 'utf8'), 'keep');
  } finally { r.done(); }
});

test('the link check on the path the build works on holds on its own: a link reached through ..', () => {
  const r = rig();
  try {
    const outs = join(r.root, 'outs');
    mkdirSync(outs);
    // Only the check of the path the build works on sees this one: the shell reads sym/../link as outs/link (the link), the kernel
    // as outs/deep/link, where there is nothing.
    const one = join(outs, 'one');
    assert.equal(r.build(one).status, 0);
    mkdirSync(join(outs, 'deep/inner'), { recursive: true });
    symlinkSync('deep/inner', join(outs, 'sym'));
    symlinkSync('one', join(outs, 'link'));
    const through = r.build(`${outs}/sym/../link`);
    assert.equal(through.status, 1);
    assert.match(through.stderr, /is a link: name the folder itself/);
    assert.ok(lstatSync(join(outs, 'link')).isSymbolicLink(), 'the link is still a link');
    assert.ok(existsSync(join(one, 'index.html')));
  } finally { r.done(); }
});

test('a leading // (which pwd -P keeps) on the script or on out does not get past the viewer check', () => {
  const r = rig();
  try {
    const script = join(r.repo, 'web/build.sh');
    for (const [argv, label] of [[[`/${script}`, r.viewer], 'the script named with //'], [[script, `/${r.viewer}`], 'out named with //']]) {
      const run = spawnSync('/bin/bash', argv, { encoding: 'utf8' });
      assert.equal(run.status, 1, label);
      assert.match(run.stderr, /is the viewer or inside it/, `${label}: ${run.stderr}`);
    }
    assert.ok(existsSync(join(r.viewer, 'index.html')));
  } finally { r.done(); }
});

test('a file reached through .. is not a folder either: it is kept', () => {
  const r = rig();
  try {
    const outs = join(r.root, 'outs');
    mkdirSync(join(outs, 'deep/inner'), { recursive: true });
    symlinkSync('deep/inner', join(outs, 'sym'));
    writeFileSync(join(outs, 'precious.txt'), 'keep');
    // The kernel reads sym/../precious.txt as outs/deep/precious.txt (nothing there), the shell as outs/precious.txt.
    const run = r.build(`${outs}/sym/../precious.txt`);
    assert.equal(run.status, 1);
    assert.match(run.stderr, /is not a folder/);
    assert.equal(readFileSync(join(outs, 'precious.txt'), 'utf8'), 'keep');
  } finally { r.done(); }
});

test('a folder below the build that the search for a .git cannot read stops the build', () => {
  const r = rig();
  const locked = join(r.root, 'outs/one/app/locked');
  try {
    const one = join(r.root, 'outs/one');
    mkdirSync(join(r.root, 'outs'));
    assert.equal(r.build(one).status, 0);
    mkdirSync(join(locked, '.git'), { recursive: true });
    chmodSync(locked, 0o333); // write and search, no read: find cannot list it, so cannot tell whether a .git is there
    const run = r.build(one);
    chmodSync(locked, 0o755);
    assert.equal(run.status, 1);
    assert.match(run.stderr, /could not read all of .*one: not removing it/);
    assert.ok(existsSync(join(one, 'index.html')) && existsSync(join(locked, '.git')), 'nothing was removed');
  } finally {
    if (existsSync(locked)) chmodSync(locked, 0o755);
    r.done();
  }
});

test('a lib that does not resolve, or a package that is not there, stops the build before an earlier build is removed', () => {
  const r = rig();
  try {
    const one = join(r.root, 'one');
    assert.equal(r.build(one).status, 0);
    renameSync(join(r.repo, 'sealed-bucket/js'), join(r.root, 'js'));
    const dangling = r.build(one);
    assert.equal(dangling.status, 1);
    assert.match(dangling.stderr, /lib is a link that does not resolve/);
    assert.ok(existsSync(join(one, 'lib/stream.js')), 'the earlier build is kept');
    renameSync(join(r.root, 'js'), join(r.repo, 'sealed-bucket/js'));
    // A link below a folder that ships would not be in the build (viewer_files, as for a deploy).
    symlinkSync('../../../outside.json', join(r.viewer, 'app/x.json'));
    const inner = r.build(one);
    assert.equal(inner.status, 1);
    assert.match(inner.stderr, /links below .*viewer\/app are never published[\s\S]*app\/x\.json/);
    assert.ok(existsSync(join(one, 'lib/stream.js')));
    rmSync(join(r.repo, 'sealed-bucket'), { recursive: true });
    mkdirSync(join(r.repo, 'sealed-bucket')); // a submodule that was never initialised
    const absent = r.build(one);
    assert.equal(absent.status, 1);
    assert.match(absent.stderr, /the package is not there \(git submodule update --init\)/);
    assert.ok(existsSync(join(one, 'lib/stream.js')));
  } finally { r.done(); }
});

test('the real viewer: lib is a link to the package js/lib, and the build copies what deploy.sh uploads as plain files', () => {
  assert.equal(readlinkSync(join(web, 'viewer/lib')), '../../sealed-bucket/js/lib');
  mkdirSync(scratch, { recursive: true });
  const root = mkdtempSync(join(scratch, 'web-build-'));
  try {
    const out = join(root, 'dist');
    const run = spawnSync('/bin/bash', [join(web, 'build.sh'), out], { encoding: 'utf8' });
    assert.equal(run.status, 0, run.stderr);
    assert.ok(lstatSync(join(out, 'lib')).isDirectory(), 'lib is a folder, not a link');
    assert.ok(lstatSync(join(out, 'lib/stream.js')).isFile(), 'lib/stream.js is a regular file, not a link');
    assert.equal(readFileSync(join(out, 'lib/stream.js'), 'utf8'), readFileSync(join(web, '../sealed-bucket/js/lib/stream.js'), 'utf8'));
    const found = walk(out);
    assert.deepEqual(found.links, []);
    assert.deepEqual(found.files.sort(), [...ships(join(web, '../sealed-bucket/service/common.sh'), join(web, 'viewer')), 'viewer-config.json', MARKER].sort());
    assert.ok(!found.files.some((f) => f.startsWith('dev/') || f.endsWith('.md')), 'no dev/ and no notes');
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});
