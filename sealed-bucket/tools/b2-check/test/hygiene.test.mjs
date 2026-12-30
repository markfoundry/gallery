// What the check's own files must hold, read from their sources: ASCII only (so no long dashes), small files, no brand word, no dependency,
// no import of the app's or the viewer's code from the script (it tests B2, not them), and a doc comment on every export.

import './no-network.mjs';
import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

const root = fileURLToPath(new URL('../', import.meta.url));
const files = readdirSync(root, { recursive: true }).filter((f) => /\.(mjs|md)$/.test(f)).map((f) => ({ f, text: readFileSync(join(root, f), 'utf8') }));
const code = files.filter(({ f }) => f.endsWith('.mjs'));

test('every file is ASCII, small, and never writes the brand word', () => {
  assert.ok(files.length > 20);
  for (const { f, text } of files) {
    assert.ok(/^[\n\x20-\x7e]*$/.test(text), `${f} holds a character outside ASCII`);
    assert.doesNotMatch(text, /\bNothing\b/, `${f} writes the brand word`);
    assert.ok(text.split('\n').length <= 250, `${f} is ${text.split('\n').length} lines`);
  }
});

test('the script imports only node built-ins and its own modules; only tests reach the shared fake', () => {
  for (const { f, text } of code) {
    for (const [, from] of text.matchAll(/^import (?:.* from )?'([^']+)';$/gm)) {
      if (from.startsWith('node:')) continue;
      if (f.startsWith('test/') && from === '../../../js/test/helpers/fake-s3.mjs') continue;
      assert.match(from, /^\.\.?\/[a-z0-9/.-]+\.mjs$/, `${f} imports ${from}`);
      assert.ok(!from.includes('../../'), `${f} reaches outside the tool: ${from}`);
    }
  }
});

test('the script never writes to the console directly, and every export of lib has a doc comment', () => {
  for (const { f, text } of code.filter(({ f }) => f.startsWith('lib/'))) {
    assert.doesNotMatch(text, f === 'lib/main.mjs' ? /console\./ : /console\.|process\.std(out|err)/, f);
    const lines = text.split('\n');
    lines.forEach((l, i) => {
      if (/^export (async )?function|^export const \w+ = |^export class/.test(l)) assert.match(lines[i - 1] ?? '', /\*\/\s*$/, `${f}: ${l.slice(0, 60)}`);
    });
  }
});
