// What the pages and the worker must never hold, read from their sources: no markup built from strings, no eval, no storage of any kind, no
// third-party address or script, no inline script or style, no event attribute, a locked policy in each page, small ASCII files, and a
// test id on every button and input.

import assert from 'node:assert/strict';
import { readdirSync, readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

const root = fileURLToPath(new URL('../viewer/', import.meta.url));
const read = (p) => readFileSync(root + p, 'utf8');
const appFiles = readdirSync(`${root}app`).filter((f) => f.endsWith('.js')).map((f) => `app/${f}`);
const scripts = [...appFiles, 'sw.js'];
const code = (p) => read(p).split('\n').filter((l) => !/^\s*(\/\/|\*|\/\*\*)/.test(l)).join('\n');
const readme = read('README.md');

/** The files `entry` loads, itself included, by following its relative imports. */
function closure(entry, seen = new Set()) {
  if (seen.has(entry)) return seen;
  seen.add(entry);
  for (const [, from] of read(entry).matchAll(/^(?:import|export) .* from '([^']+)';$/gm)) {
    const target = new URL(from, `file:///${entry}`).pathname.slice(1);
    closure(target, seen);
  }
  return seen;
}

test('the screens and the worker build nothing from strings, run no string as code, and use no storage, cookie, beacon or socket', () => {
  const banned = /\b(innerHTML|outerHTML|insertAdjacentHTML|document\.write|eval|localStorage|sessionStorage|indexedDB|openDatabase|cookie|sendBeacon|WebSocket|EventSource|XMLHttpRequest|importScripts|console)\b|new Function|\bimport\(|setTimeout\(\s*['"`]/;
  for (const f of scripts) assert.deepEqual(code(f).split('\n').filter((l) => banned.test(l)), [], f);
});

test('no address of any host is written in the scripts, the pages or the stylesheet: everything is the page\'s own or the one bucket', () => {
  // The one address a script builds: the local test bucket on this machine, from the set-up file (app/local.js, on a page served from here only).
  const own = (f) => code(f).replace('`http://${bucketHost}${u.pathname}${u.search}`', '');
  for (const f of [...scripts, 'index.html', 'library.html', 'assets/viewer.css']) assert.doesNotMatch(own(f), /(?:https?|wss?|ftp):\/\/|\/\/[a-z0-9-]+\.[a-z]/i, f);
  for (const f of ['index.html', 'library.html']) assert.doesNotMatch(read(f), /(src|href)="(?!app\/|lib\/|assets\/|data:,)/, `${f} loads only its own files`);
});

test('the address bar is only ever touched once, to take the fragment out, and no script puts a secret in it', () => {
  for (const f of scripts) {
    const text = code(f);
    assert.doesNotMatch(text, /history\.pushState|location\.(hash|search|href|pathname)\s*=|location\.assign|location\.replace|window\.open/, f);
  }
  assert.match(code('app/boot-share.js'), /history\.replaceState\(null, '', url\)/);
  assert.equal(appFiles.filter((f) => /replaceState/.test(code(f))).join(), 'app/boot-share.js');
});

test('every script imports only files of this viewer, and every file is small and plain ASCII', () => {
  for (const f of scripts) {
    const text = read(f);
    for (const [, from] of text.matchAll(/^(?:import|export) .* from '([^']+)';$/gm)) assert.match(from, /^\.{1,2}\/(?:(?:lib|app)\/)?[a-z0-9]+\.js$/, `${f} imports ${from}`);
    assert.ok(text.split('\n').length <= 250, `${f} is ${text.split('\n').length} lines`);
    assert.ok(/^[\n\x20-\x7e]*$/.test(text), `${f} holds a character outside ASCII`);
  }
});

test('each page: UK English, a locked policy, no referrer, no index, one module script, no inline script, no inline style, no event attribute', () => {
  for (const f of ['index.html', 'library.html']) {
    const text = read(f);
    assert.match(text, /<html lang="en-GB">/);
    assert.match(text, /<meta name="referrer" content="no-referrer">/);
    assert.match(text, /<meta name="robots" content="noindex">/);
    const policy = /http-equiv="Content-Security-Policy" content="([^"]+)"/.exec(text)[1].split('; ');
    for (const must of ["default-src 'none'", "script-src 'self'", "style-src 'self'", "img-src 'self' blob: data:", "media-src 'self' blob:", "worker-src 'self'", "base-uri 'none'", "form-action 'none'"]) assert.ok(policy.includes(must), `${f}: ${must}`);
    assert.equal(policy.some((d) => /unsafe|\*/.test(d)), false, f);
    assert.deepEqual([...text.matchAll(/<script\b[^>]*>/g)].map((m) => m[0]), [`<script type="module" src="app/boot-${f === 'index.html' ? 'share' : 'library'}.js">`]);
    assert.doesNotMatch(text, /<script[^>]*>\s*[^<\s]/);
    assert.doesNotMatch(text, /\sstyle=|\son[a-z]+=|<style|<iframe|<object|<embed|<link[^>]+(?:prefetch|preconnect|rel="preload")/i);
    assert.match(text, /<noscript>/);
  }
});

test('each page preloads exactly the modules its script loads (one round trip, not a chain), and the share page and the worker load no more than they need', () => {
  for (const [page, boot] of [['index.html', 'app/boot-share.js'], ['library.html', 'app/boot-library.js']]) {
    const preloaded = [...read(page).matchAll(/<link rel="modulepreload" href="([^"]+)">/g)].map((m) => m[1]).sort();
    assert.deepEqual(preloaded, [...closure(boot)].filter((f) => f !== boot).sort(), `${page} preloads what ${boot} imports`);
  }
  const share = closure('app/boot-share.js');
  for (const heavy of ['lib/s3.js', 'lib/sigv4.js', 'lib/xml.js', 'lib/merge.js', 'lib/index.js', 'lib/library.js', 'lib/repo.js', 'lib/code.js', 'app/library.js', 'app/libview.js', 'app/vlist.js']) {
    assert.equal(share.has(heavy), false, `the share page does not load ${heavy}`);
  }
  assert.deepEqual([...closure('sw.js')].sort(), ['lib/stream.js', 'lib/types.js', 'sw.js'], 'the worker loads its response builder and the type list, and nothing that decrypts');
});

test('the share page reads a new link by reloading: the page listens for the fragment to change and reloads itself', () => {
  assert.match(code('app/boot-share.js'), /reload: \(\) => here\.reload\(\),/);
  assert.match(code('app/boot-share.js'), /onNewLink: \(fn\) => addEventListener\('hashchange', fn\),/);
  assert.match(code('app/share.js'), /page\.onNewLink\(page\.reload\);/);
});

test('both pages forget the files the worker could ask for when they are left', () => {
  for (const f of ['app/boot-share.js', 'app/boot-library.js']) {
    assert.match(code(f), /import \{ reset \} from '\.\/media\.js';/, f);
    assert.match(code(f), /addEventListener\('pagehide', reset\);/, f);
  }
});

test('the committed viewer-config.json is empty on purpose, so a viewer nobody set up opens no link', () => {
  assert.deepEqual(JSON.parse(read('viewer-config.json')), { host: '', bucket: '', prefix: '' });
});

test('every button and input the screens make carries a data-testid in the context-element-action form', () => {
  for (const f of appFiles) {
    const text = code(f);
    for (const m of text.matchAll(/h\('(button|input)'/g)) {
      const near = text.slice(m.index, m.index + 420);
      assert.match(near, /'data-testid': ['`][a-z$\{\}-]+-(btn|input)['`]/, `${f}: ${near.slice(0, 80)}`);
    }
  }
});

test('the README names every file the viewer has, and no text anywhere uses a dash that stands in for a comma or a colon', () => {
  for (const f of [...appFiles, 'sw.js', 'index.html', 'library.html', 'viewer-config.json', 'assets/viewer.css']) assert.ok(readme.includes(f.replace(/^app\//, '').replace(/^assets\//, '')) || readme.includes(f), `README names ${f}`);
  for (const f of [...scripts, 'index.html', 'library.html', 'assets/viewer.css', 'README.md']) assert.doesNotMatch(read(f), /[–—]/, f);
});
