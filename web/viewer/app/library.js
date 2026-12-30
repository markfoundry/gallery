// Library mode (`library.html`): sign in with the bucket's details and the recovery code, then the library newest first. Everything typed stays in
// this page's memory only: nothing is written to storage, a cookie or the address. There is no <form>: the keys are password fields on a plain
// page that never submits anything, and they are emptied the moment the button is pressed (put back only if the sign-in fails), so there
// is nothing for a browser to offer to save. Lock forgets it all.

import { loadConfig } from '../lib/config.js';
import { openLibrary } from '../lib/library.js';
import { endpointHost } from '../lib/names.js';
import { fill, h } from './dom.js';
import { itemsOf } from './items.js';
import { openLightbox } from './lightbox.js';
import { buildLibraryList } from './libview.js';
import { libraryFetch } from './local.js';
import * as media from './media.js';
import { makeThumbs } from './thumbs.js';
import { countWords, say } from './words.js';

const FIELDS = [
  ['endpoint', 'Address of the storage', 'text', 'The bucket host this page was set up for.'],
  ['region', 'Region', 'text', 'Shown in the app next to the address.'],
  ['bucket', 'Bucket', 'text', ''],
  ['prefix', 'Folder (leave empty for the top)', 'text', 'As in the app, for example phone/.'],
  ['keyId', 'Key ID', 'text', ''],
  ['secret', 'Application key', 'password', 'Use a read-only key that only reaches this bucket.'],
  ['code', 'Recovery code', 'password', 'The 32 characters from the app.'],
];
/** What leaves its field when the button is pressed (and comes back only if the sign-in fails). */
const CREDENTIALS = ['keyId', 'secret', 'code'];
/** The field a failure is about, so it can be marked and given the keyboard. */
const WHERE = { code: 'code', 'wrong-code': 'code', 'no-bucket': 'bucket', refused: 'keyId', folder: 'prefix', 'no-key-object': 'prefix', 'not-ours': 'prefix' };
const ENDPOINT_PART = { host: 'endpoint', bucket: 'bucket', region: 'region' };
const fieldOf = (e) => (e?.why === 'endpoint' ? ENDPOINT_PART[e.detail] ?? 'endpoint' : WHERE[e?.why]);

/**
 * What a damaged list says in words, or nothing when it is whole. A damaged deletion is not a missing file, and a damaged `repo.json` is
 * one line of its own: the bucket still opens (sealed-bucket/spec/CLOUD_DELETE.md sections 4 and 13.1).
 */
export function damageNote(damage) {
  const deletions = damage.damagedTombstones;
  const lost = damage.unreadable + damage.gaps + damage.badLines - deletions;
  const parts = [];
  if (damage.cut) parts.push('The list was cut short, so some files may be missing here.');
  if (lost > 0) parts.push(`${countWords(lost)} worth of the list could not be read, so some files are missing here.`);
  if (deletions > 0) {
    parts.push(`${deletions} ${deletions === 1 ? 'deletion' : 'deletions'} in the list could not be read, so some items deleted from the backup may still show here.`);
  }
  if (damage.marker === 'damaged') parts.push("This backup's version file is damaged. The app repairs it the next time it backs up.");
  return parts.join(' ');
}

/** Starts the page in `root`; `here` is `{ hostname, origin }`, `config` the viewer's pinned bucket or null, `win` the window (its scrolling and size). */
export function start(root, here, config, win) {
  const inputs = {};
  const resets = [];
  const message = h('p', { class: 'form-error', id: 'library-error', role: 'alert', 'data-testid': 'library-message' });
  const notice = h('p', { class: 'form-note', role: 'status', 'data-testid': 'library-notice' });
  const open = h('button', { type: 'button', class: 'btn btn-primary', 'data-testid': 'library-open-btn', onclick: () => signIn() }, 'Open library');
  const heading = h('h1', { class: 'title', tabindex: '-1' }, 'Open your backup');

  function field([name, label, type, help]) {
    const input = h('input', { id: `f-${name}`, type, class: 'field', autocomplete: type === 'password' ? 'new-password' : 'off', autocapitalize: 'off', spellcheck: 'false', 'data-testid': `library-${name}-input` });
    inputs[name] = input;
    input.addEventListener('input', () => input.removeAttribute('aria-invalid'));
    input.addEventListener('keydown', (event) => event.key === 'Enter' && signIn());
    return h('div', { class: 'row' }, h('label', { for: `f-${name}` }, label), type === 'password' ? h('div', { class: 'pw' }, input, toggle(name, label, input)) : input, help ? h('p', { class: 'help' }, help) : null);
  }

  // A key can be looked at while it is typed; it is hidden again whenever the fields are emptied.
  function toggle(name, label, input) {
    const button = h('button', { type: 'button', class: 'btn-quiet', 'aria-pressed': 'false', 'data-testid': `library-${name}-show-btn` });
    const set = (shown) => {
      input.setAttribute('type', shown ? 'text' : 'password');
      button.setAttribute('aria-pressed', String(shown));
      button.setAttribute('aria-label', `${shown ? 'Hide' : 'Show'} ${label.toLowerCase()}`);
      button.textContent = shown ? 'Hide' : 'Show';
    };
    button.addEventListener('click', () => set(input.getAttribute('type') === 'password'));
    set(false);
    resets.push(() => set(false));
    return button;
  }

  const form = h('div', { class: 'form', role: 'group', 'aria-label': 'Sign in', 'data-testid': 'library-form' }, FIELDS.map(field), message, notice, open);
  const hints = h('div', { class: 'hints' },
    h('p', {}, 'Make a key that can only read, and use that here, not your main key:'),
    h('ol', {}, h('li', {}, 'In your storage account, add a new application key.'), h('li', {}, 'Limit it to this one bucket and give it read only.'), h('li', {}, 'Copy the key ID and the key it shows (it shows the key once).')),
    h('p', {}, config ? `This page can only talk to ${config.host}. The address must be that host, or the browser will block it.` : 'This page can only talk to the bucket host it was set up for. The address must be that host, or the browser will block it.'),
    h('p', {}, 'Do not use this on a computer you do not trust.'));
  const intro = h('header', { class: 'top' }, h('p', { class: 'eyebrow' }, 'Your library'), heading, h('p', { class: 'meta' }, 'What you type is not saved anywhere. It stays in this tab until you close it or press Lock.'));
  const showForm = () => fill(root, intro, form, hints);

  // What is not secret comes from the set-up: the address, the folder and the bucket, and the region the address names.
  function prefill() {
    const host = config ? endpointHost(config.host) : null;
    if (!host) return;
    inputs.endpoint.value = config.host;
    inputs.bucket.value = config.bucket;
    inputs.prefix.value = config.prefix;
    inputs.region.value = /^s3\.([a-z0-9-]{2,40})\./.exec(host)?.[1] ?? '';
  }
  function forget() {
    for (const el of Object.values(inputs)) el.value = '';
    for (const reset of resets) reset();
    prefill();
  }
  function fail(e) {
    message.textContent = say(e);
    const el = inputs[fieldOf(e)];
    if (!el) return;
    el.setAttribute('aria-invalid', 'true');
    el.setAttribute('aria-describedby', 'library-error');
    el.focus();
  }

  let busy = false;
  async function signIn() {
    if (busy) return;
    busy = true;
    message.textContent = '';
    notice.textContent = '';
    for (const el of Object.values(inputs)) el.removeAttribute('aria-invalid');
    const values = Object.fromEntries(Object.entries(inputs).map(([k, el]) => [k, el.value]));
    // The keys leave their fields now, not when the page is replaced: a field that is empty has nothing for a browser to offer to save.
    for (const name of CREDENTIALS) inputs[name].value = '';
    open.disabled = true;
    open.textContent = 'Opening your library';
    let lib;
    try {
      lib = await openLibrary({ ...values, fetch: libraryFetch({ hostname: here.hostname, bucketHost: config?.host ?? '' }) });
      browse(root, lib, lock, win);
    } catch (e) {
      lib?.close();
      showForm();
      for (const name of CREDENTIALS) inputs[name].value = values[name];
      fail(e);
      return;
    } finally {
      busy = false;
      open.disabled = false;
      open.textContent = 'Open library';
    }
    forget();
  }

  function lock() {
    showForm();
    notice.textContent = 'Locked. The details you typed were forgotten.';
    heading.focus();
  }

  prefill();
  showForm();
}

function browse(root, lib, onLock, win) {
  const items = itemsOf(lib.entries);
  const revealed = new Set();
  const thumbs = makeThumbs((id) => lib.thumbnail(id));
  const source = { original: (id) => lib.original(lib.entries.find((e) => e.id === id)) };
  const month = h('span', { class: 'bar-month', 'data-testid': 'library-month' });
  const list = buildLibraryList({
    items, thumbs, revealed, win, onMonth: (label) => (month.textContent = label),
    open: (index) => openLightbox({ items, index, source, thumbs, media, behind: root, shown: (item) => !item.private || revealed.has(item.id), reveal: (item) => list.reveal(item.id) }),
  });
  const lock = () => {
    list.stop();
    thumbs.clear();
    lib.close();
    revealed.clear();
    media.reset();
    onLock();
  };
  const damage = damageNote(lib.damage);
  fill(root,
    h('header', { class: 'top' }, h('p', { class: 'eyebrow' }, 'Your library'), h('h1', { class: 'title' }, countWords(items.length))),
    h('div', { class: 'bar' }, month, h('button', { type: 'button', class: 'btn', 'data-testid': 'library-lock-btn', onclick: lock }, 'Lock')),
    damage ? h('p', { class: 'note', role: 'status', 'data-testid': 'library-damage' }, damage) : null,
    items.length === 0 ? h('p', { class: 'sentence' }, 'There is nothing in this backup yet.') : list.element);
  list.relayout();
}

/** Loads the pinned bucket for the page's hint (and the local test switch); null when there is none. */
export const configFor = (here) => loadConfig(fetch, 'viewer-config.json', here.hostname).catch(() => null);
