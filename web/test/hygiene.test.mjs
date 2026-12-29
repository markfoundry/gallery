// What the viewer's code must never hold, read from its sources: it runs under node and in a service worker, so no DOM; no
// storage of any kind; no eval, dynamic import or innerHTML; no dependency; small files; documented public functions.

import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

const lib = fileURLToPath(new URL('../viewer/lib/', import.meta.url));
const files = readdirSync(lib).filter((f) => f.endsWith('.js'));
const code = (f) => readFileSync(lib + f, 'utf8');
const readme = readFileSync(fileURLToPath(new URL('../viewer/README.md', import.meta.url)), 'utf8');

test('no DOM, no storage, no cookie, no eval, no dynamic import, no innerHTML, no console', () => {
  const banned = /\b(window|document|localStorage|sessionStorage|indexedDB|caches|navigator|cookie|innerHTML|outerHTML|eval|Function\(|import\(|console|XMLHttpRequest|postMessage)\b/;
  for (const f of files) {
    const hits = code(f).split('\n').filter((l) => !/^\s*(\/\/|\*|\/\*\*)/.test(l) && banned.test(l));
    assert.deepEqual(hits, [], f);
  }
});

test('every import is another module of lib, and every module is small and ASCII', () => {
  for (const f of files) {
    const text = code(f);
    for (const [, from] of text.matchAll(/^import .* from '([^']+)';$/gm)) assert.match(from, /^\.\/[a-z0-9]+\.js$/, `${f} imports ${from}`);
    assert.ok(text.split('\n').length <= 250, `${f} is ${text.split('\n').length} lines`);
    assert.ok(/^[\n\x20-\x7e]*$/.test(text), `${f} holds a character outside ASCII (use an escape)`);
  }
});

test('every exported function has a doc comment, and the README names every module', () => {
  for (const f of files) {
    const lines = code(f).split('\n');
    lines.forEach((l, i) => {
      if (/^export (async )?function|^export const \w+ = (async )?\(/.test(l)) assert.match(lines[i - 1] ?? '', /\*\/\s*$/, `${f}: ${l.slice(0, 60)}`);
    });
    assert.ok(readme.includes(`\`${f}\``), `README names ${f}`);
  }
});
