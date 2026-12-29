// The look, held to numbers: contrast of every colour pair in light and dark, the accent, touch targets, focus rings, reduced motion.

import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';
import { test } from 'node:test';

const css = readFileSync(fileURLToPath(new URL('../viewer/assets/viewer.css', import.meta.url)), 'utf8');

const lum = (hex) => {
  const [r, g, b] = [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16) / 255).map((v) => (v <= 0.03928 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4));
  return 0.2126 * r + 0.7152 * g + 0.0722 * b;
};
const ratio = (a, b) => {
  const [hi, lo] = [lum(a), lum(b)].sort((x, y) => y - x);
  return (hi + 0.05) / (lo + 0.05);
};
const vars = (block) => Object.fromEntries([...block.matchAll(/--([a-z-]+):\s*(#[0-9A-Fa-f]{6})/g)].map((m) => [m[1], m[2]]));
const light = vars(css.slice(css.indexOf(':root {'), css.indexOf('@media (prefers-color-scheme: dark)')));
const darkBlock = css.slice(css.indexOf('@media (prefers-color-scheme: dark)'), css.indexOf('* { box-sizing'));
const dark = { ...light, ...vars(darkBlock) };

test('the accent is Persimmon #CC4A1E, as the fill of buttons with white text, in both schemes', () => {
  assert.equal(light.accent.toUpperCase(), '#CC4A1E');
  assert.equal(dark.accent.toUpperCase(), '#CC4A1E');
  for (const [name, p] of [['light', light], ['dark', dark]]) assert.ok(ratio(p['on-accent'], p.accent) >= 4.5, `${name}: ${ratio(p['on-accent'], p.accent)}`);
});

test('every text and ring colour keeps its contrast on its ground, light and dark', () => {
  for (const [name, p] of [['light', light], ['dark', dark]]) {
    for (const ground of [p.bg, p.surface]) {
      for (const text of ['ink', 'muted', 'accent-ink']) assert.ok(ratio(p[text], ground) >= 4.5, `${name}: ${text} on ${ground} is ${ratio(p[text], ground).toFixed(2)}`);
    }
    assert.ok(ratio(p['accent-ink'], p.bg) >= 3, `${name}: the focus ring`);
    assert.ok(ratio(p.line, p.bg) >= 1.05 && ratio(p.line, p.bg) < 3, `${name}: a quiet line`);
  }
  // The lightbox is dark in both schemes.
  for (const text of ['#F2ECE5', '#CFC6BC', '#F08A66']) assert.ok(ratio(text, '#2A2724') >= 4.5, text);
  for (const colour of ['#F2ECE5', '#CFC6BC', '#F08A66']) assert.ok(css.toUpperCase().includes(colour.toUpperCase()), `${colour} is used`);
});

test('the page follows the visitor: light and dark by scheme, reduced motion honoured, system fonts only, a focus ring everywhere', () => {
  assert.match(css, /color-scheme: light dark/);
  assert.match(css, /@media \(prefers-color-scheme: dark\)/);
  assert.match(css, /@media \(prefers-reduced-motion: reduce\)[^}]*animation: none !important[^}]*transition: none !important/);
  assert.match(css, /:focus-visible \{ outline: 3px solid var\(--accent-ink\)/);
  assert.doesNotMatch(css, /@font-face|@import|url\(\s*['"]?https?:|fonts\.|googleapis/i);
  assert.match(css, /--sans: system-ui/);
  assert.doesNotMatch(css, /outline:\s*(none|0)/, 'a focus ring is never taken away');
});

test('touch targets are at least 44 px, form fields do not make a phone zoom, and the grid reserves room before pictures arrive', () => {
  assert.match(css, /\.btn, \.btn-quiet, \.lb-btn \{[^}]*min-height: 44px; min-width: 44px/);
  assert.match(css, /\.field \{[^}]*font-size: 1rem; min-height: 44px/);
  assert.match(css, /\.lb-btn \{[^}]*width: 48px; height: 48px/);
  assert.match(css, /\.sq \{[^}]*aspect-ratio: 1/);
  assert.match(css, /\.skeleton \{[^}]*animation: shimmer/);
});

test('a tile\'s caption never squeezes its Download, its row is made by the stylesheet (smaller on a phone), and the lightbox frame has the shape of the file', () => {
  assert.match(css, /\.tile-line \.btn-quiet \{ flex-shrink: 0; \}/, 'the button keeps its size');
  assert.match(css, /\.tile-name \{[^}]*flex: 1; min-width: 0;[^}]*text-overflow: ellipsis/, 'the name is what gives way, with an ellipsis');
  assert.match(css, /\.tile \{[^}]*min-width: 128px;[^}]*flex-grow: calc\(var\(--r[^)]*\) \* 100\); flex-basis: calc\(var\(--r[^)]*\) \* var\(--row\)\)/);
  assert.match(css, /--row: 160px/);
  assert.match(css, /@media \(max-width: 560px\) \{ :root \{ --row: 100px; \}/, 'two or three tiles a row on a phone');
  assert.match(css, /@container \(max-width: 170px\) \{[^}]*\.word \{ display: none;/, 'a narrow tile shows an arrow instead of the word');
  assert.match(css, /\.lb-frame \{[^}]*aspect-ratio: var\(--ar\); width: min\(100cqw, calc\(100cqh \* var\(--ar\)\), calc\(var\(--w\) \* 1px\)\)/);
  assert.match(css, /\.lb-img, \.lb-video \{[^}]*width: 100%; height: 100%; object-fit: contain/, 'what is shown fills the frame');
  const shade = Number(/--shade: rgba\(\d+, \d+, \d+, ([0-9.]+)\)/.exec(css)[1]);
  assert.ok(shade >= 0.98, 'the backdrop hides the page behind it');
  assert.ok(Number(/prefers-color-scheme: dark\)[^}]*--shade: rgba\(\d+, \d+, \d+, ([0-9.]+)\)/.exec(css)[1]) >= 0.98);
  assert.doesNotMatch(css, /\.lb-skeleton \{[^}]*opacity/, 'the loading box is dark, not a faded light one');
  assert.match(css, /\.lb-detail \{(?![^}]*white-space: pre)/, 'the caption is not set in pre');
});

test('the library form: an error is its own line with no top margin that is gone when empty, a field it is about is marked, the bar stays at the top', () => {
  assert.match(css, /\.form-error \{[^}]*margin: 0; text-align: left;/);
  assert.match(css, /\.form-error:empty, \.form-note:empty \{ display: none; \}/);
  assert.doesNotMatch(css, /\.form-error \{[^}]*22vh/, 'not the full-page sentence, whose margin pushed the button off screen');
  assert.match(css, /\.field\[aria-invalid="true"\] \{[^}]*border-color: var\(--accent-ink\)/);
  assert.match(css, /\.pw \{ display: flex;/);
  assert.match(css, /\.bar \{ position: sticky; top: 0;[^}]*background: var\(--bg\)/);
  assert.match(css, /\.form \{ display: grid; gap: (1[8-9]|2\d)px/, 'room between the fields');
  assert.match(css, /\.sq-video \.sq::after/, 'a video tile has the play mark');
});
