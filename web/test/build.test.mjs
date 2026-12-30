// web/build.sh: the viewer as plain files. In the tree lib/ is a link to the package's js/lib; in the build it is real files.
import assert from 'node:assert/strict';
import { spawnSync } from 'node:child_process';
import { lstatSync, mkdirSync, mkdtempSync, readFileSync, readlinkSync, rmSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

const web = fileURLToPath(new URL('..', import.meta.url));
const scratch = fileURLToPath(new URL('../../tmp/', import.meta.url)); // the repository's untracked tmp/, never /tmp

test('lib is a link to the package js/lib, and the build copies it as plain files', () => {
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
    assert.ok(lstatSync(join(out, 'index.html')).isFile());
    // A second build replaces the first; a folder that is not a build is never removed.
    assert.equal(spawnSync('/bin/bash', [join(web, 'build.sh'), out]).status, 0);
    const other = join(root, 'other');
    mkdirSync(other);
    writeFileSync(join(other, 'keep.txt'), 'x');
    assert.equal(spawnSync('/bin/bash', [join(web, 'build.sh'), other]).status, 1);
    assert.equal(readFileSync(join(other, 'keep.txt'), 'utf8'), 'x');
  } finally {
    rmSync(root, { recursive: true, force: true });
  }
});
