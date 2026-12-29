// Library mode (`library.html`): sign in with the bucket's details and the recovery code, then the library newest first. Everything typed stays in
// this page's memory only: nothing is written to storage, a cookie or the address, the secret fields are emptied once used, and Lock forgets it all.

import { loadConfig } from '../lib/config.js';
import { typeClass } from '../lib/manifest.js';
import { openLibrary } from '../lib/library.js';
import { endpointHost } from '../lib/s3.js';
import { fill, h } from './dom.js';
import { openLightbox } from './lightbox.js';
import { libraryFetch } from './local.js';
import * as media from './media.js';
import { makeThumbs } from './thumbs.js';
import { buildLibraryList } from './libview.js';
import { countWords, say } from './words.js';

const FIELDS = [
  ['endpoint', 'Address of the storage', 'text', 's3.us-west-004.backblazeb2.com', 'The bucket host this page was set up for.'],
  ['region', 'Region', 'text', 'us-west-004', 'Shown in the app next to the address.'],
  ['bucket', 'Bucket', 'text', '', ''],
  ['prefix', 'Folder (leave empty for the top)', 'text', '', 'As in the app, for example phone/.'],
  ['keyId', 'Key ID', 'text', '', ''],
  ['secret', 'Application key', 'password', '', 'Use a read-only key that only reaches this bucket.'],
  ['code', 'Recovery code', 'text', '', 'The 32 characters from the app.'],
];

/** What a damaged list says in words, or nothing when it is whole. */
export function damageNote(damage) {
  const lost = damage.unreadable + damage.gaps + damage.badLines;
  const parts = [];
  if (damage.cut) parts.push('The list was cut short, so some files may be missing here.');
  if (lost > 0) parts.push(`${countWords(lost)} worth of the list could not be read, so some files are missing here.`);
  return parts.join(' ');
}

/** Starts the page in `root`; `here` is `{ hostname, origin }`, `config` the viewer's pinned bucket or null, `win` the window (its scrolling and size). */
export function start(root, here, config, win) {
  const inputs = {};
  const message = h('p', { class: 'sentence', role: 'alert', 'data-testid': 'library-message' });
  const form = h('form', { class: 'form', autocomplete: 'off', novalidate: true, 'data-testid': 'library-form' },
    FIELDS.map(([name, label, type, hint, help]) => {
      inputs[name] = h('input', { id: `f-${name}`, type, class: 'field', autocomplete: type === 'password' ? 'new-password' : 'off', autocapitalize: 'off', spellcheck: 'false', placeholder: hint, 'data-testid': `library-${name}-input` });
      return h('div', { class: 'row' }, h('label', { for: `f-${name}` }, label), inputs[name], help ? h('p', { class: 'help' }, help) : null);
    }),
    message, h('button', { type: 'submit', class: 'btn btn-primary', 'data-testid': 'library-open-btn' }, 'Open library'));
  const hints = h('div', { class: 'hints' },
    h('p', {}, 'Make a read-only application key that is limited to this one bucket, and use that here, not your main key.'),
    h('p', {}, config ? `This page can only talk to ${config.host}. The address must be that host, or the browser will block it.` : 'This page can only talk to the bucket host it was set up for. The address must be that host, or the browser will block it.'),
    h('p', {}, 'What you type is not saved anywhere. It stays in this tab until you close it or press Lock. Do not use this on a computer you do not trust.'));
  const intro = h('header', { class: 'top' }, h('p', { class: 'eyebrow' }, 'Your library'), h('h1', { class: 'title' }, 'Open your backup'));
  const showForm = () => fill(root, intro, form, hints);
  if (config && endpointHost(config.host)) {
    inputs.endpoint.value = config.host;
    inputs.bucket.value = config.bucket;
    inputs.prefix.value = config.prefix;
  }
  showForm();

  form.addEventListener('submit', async (event) => {
    event.preventDefault();
    message.textContent = '';
    const values = Object.fromEntries(Object.entries(inputs).map(([k, el]) => [k, el.value]));
    fill(root, h('div', { class: 'skeleton hero-skeleton', role: 'status', 'aria-label': 'Opening the library' }));
    try {
      const lib = await openLibrary({ ...values, fetch: libraryFetch({ hostname: here.hostname, bucketHost: config?.host ?? '' }) });
      // What was typed is no longer needed in the fields.
      for (const el of Object.values(inputs)) el.value = '';
      browse(root, lib, showForm, win);
    } catch (e) {
      message.textContent = say(e);
      showForm();
    }
  });
}

function browse(root, lib, back, win) {
  const items = lib.entries.map((e) => ({ id: e.id, name: e.name, mime: e.mime, kind: typeClass(e.mime), size: e.size, width: e.width, height: e.height, takenMs: e.takenMs, hasThumb: e.thumbnail, private: e.privateFolder }));
  const revealed = new Set();
  const thumbs = makeThumbs((id) => lib.thumbnail(id));
  const source = { original: (id) => lib.original(lib.entries.find((e) => e.id === id)) };
  const list = buildLibraryList({
    items, thumbs, revealed, win,
    open: (index) => openLightbox({ items, index, source, thumbs, media, behind: root, shown: (item) => !item.private || revealed.has(item.id) }),
  });
  const lock = () => {
    list.stop();
    thumbs.clear();
    lib.close();
    revealed.clear();
    back();
  };
  const damage = damageNote(lib.damage);
  fill(root,
    h('header', { class: 'top top-row' }, h('div', {}, h('p', { class: 'eyebrow' }, 'Your library'), h('h1', { class: 'title' }, countWords(items.length))),
      h('button', { type: 'button', class: 'btn', 'data-testid': 'library-lock-btn', onclick: lock }, 'Lock')),
    damage ? h('p', { class: 'note', role: 'status', 'data-testid': 'library-damage' }, damage) : null,
    items.length === 0 ? h('p', { class: 'sentence' }, 'There is nothing in this backup yet.') : list.element);
  list.relayout();
}

/** Loads the pinned bucket for the page's hint (and the local test switch); null when there is none. */
export const configFor = (here) => loadConfig(fetch, 'viewer-config.json', here.hostname).catch(() => null);
