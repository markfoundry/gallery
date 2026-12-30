// Getting a file to the screen or to disk (sealed-bucket/spec/WEB_SHARING.md section 5): through the service worker when there is one, so a long video
// or a 3 GB download never sits in memory, and into a Blob otherwise (a photo, or up to 200 MB). The page keeps the keys; the worker is
// only ever given the bytes of a range when it asks (`bridge.js`).

import { ViewerError } from '../lib/errors.js';
import { typeClass } from '../lib/types.js';
import { answer, makeRegistry } from './bridge.js';
import { planAfterFailure, planDownload, planView } from './plan.js';

/** How long a first visit waits for the worker to take control, and a page a worker is already active for (a hard reload bypassed it). */
const FIRST_VISIT_WAIT_MS = 4000;
const CLAIM_WAIT_MS = 500;
/** The longest a saved file's address is kept for, if the download never ends. */
const DOWNLOAD_LIFE_MS = 6 * 3600_000;

const registry = makeRegistry();
let starting = null;
let beating = null;
let streams = 0;

/** Waits for `promise` for at most `ms`. */
async function within(promise, ms) {
  let timer;
  await Promise.race([promise, new Promise((resolve) => (timer = setTimeout(resolve, ms)))]);
  clearTimeout(timer);
}

async function start() {
  if (!('serviceWorker' in navigator)) return false;
  try {
    navigator.serviceWorker.addEventListener('message', (event) => {
      if (event.ports?.[0]) answer(registry, event.data, event.ports[0]);
    });
    const taken = new Promise((resolve) => navigator.serviceWorker.addEventListener('controllerchange', resolve, { once: true }));
    // A module worker: if this browser cannot run one, the page uses the Blob way for everything.
    const registration = await navigator.serviceWorker.register('sw.js', { type: 'module', updateViaCache: 'none' });
    // A first visit is not controlled until the worker has claimed it, and a media `src` set before that goes to the host and fails. A
    // worker that is already active will not claim a page by itself (a hard reload loaded this one without it): it is asked to, and if it
    // does not within a moment the Blob way is used, instead of waiting for a change that is not coming.
    if (!navigator.serviceWorker.controller) {
      if (registration.active) registration.active.postMessage({ gcb: 'claim' });
      await within(taken, registration.active ? CLAIM_WAIT_MS : FIRST_VISIT_WAIT_MS);
    }
    return Boolean(navigator.serviceWorker.controller);
  } catch {
    return false;
  }
}

/** Starts the worker once and says whether it controls this page (false: use the Blob way). A claim that came after the short wait still counts later. */
export function workerReady() {
  starting ??= start();
  return starting.then((ready) => ready || controlled());
}

/**
 * Forgets every file the worker could ask for and stops the keep-alive: Lock and leaving the page call it. A request for an old address
 * is then answered as not known, at once, and a read that was going stops.
 */
export function reset() {
  registry.reset();
}

/** Whether this page is controlled by the worker right now (a video address that goes to the worker is answered). */
export const controlled = () => Boolean(globalThis.navigator?.serviceWorker?.controller);

/** A keep-alive every 20 seconds while a stream is open (an idle worker is stopped by the browser); gives the function that ends it. */
function holdAlive() {
  streams++;
  beating ??= setInterval(() => navigator.serviceWorker.controller?.postMessage({ gcb: 'ping' }), 20_000);
  return () => {
    if (--streams === 0) {
      clearInterval(beating);
      beating = null;
    }
  };
}

const tokenFor = (item, content, onDrop) => registry.add({ size: item.size, mime: item.mime, name: item.name }, (from, to, signal) => content.readRange(from, to - from + 1, signal), onDrop);

/** The bytes as a Blob of the file's type, but a type that is not shown here is an opaque one, so a Blob address is never a page of this origin. */
async function blobUrl(item, content) {
  const type = typeClass(item.mime) === 'other' ? 'application/octet-stream' : item.mime;
  return URL.createObjectURL(new Blob([await content.readAll()], { type }));
}

function click(link) {
  document.body.append(link);
  link.click();
  link.remove();
}

/**
 * How to show `item` (with `content`, its Reader): `{ how, url, release }` for `how` `'blob'` or `'worker'`, `{ how: 'download' }` for a type not shown
 * here, or throws `needs-stream` (a file over 200 MB and no worker). `release()` lets go of the URL or the token.
 */
export async function show(item, content, worker) {
  const how = planView({ kind: item.kind, size: item.size, worker });
  if (how === 'download') return { how };
  if (how === 'too-big') throw new ViewerError('needs-stream', 'This file needs a browser that can stream it.');
  if (how === 'blob') {
    const url = await blobUrl(item, content);
    return { how, url, release: () => URL.revokeObjectURL(url) };
  }
  const token = tokenFor(item, content, holdAlive());
  return { how, url: `/_m/${token}`, release: () => registry.drop(token) };
}

/** After the worker's way failed (a hard reload bypasses it): the Blob way when the file fits, else `needs-stream`. */
export async function showAgain(item, content) {
  if (planAfterFailure(item) !== 'blob') throw new ViewerError('needs-stream', 'This file needs a browser that can stream it.');
  const url = await blobUrl(item, content);
  return { how: 'blob', url, release: () => URL.revokeObjectURL(url) };
}

/** Saves `item` under its own name: streamed to disk through the worker, or from a Blob, or `needs-stream` when neither can. */
export async function save(item, content, worker) {
  const how = planDownload({ size: item.size, worker });
  if (how === 'too-big') throw new ViewerError('needs-stream', 'This file needs a browser that can stream it.');
  const link = document.createElement('a');
  link.download = item.name;
  if (how === 'worker') {
    // The stream may run for minutes. Its address and the keep-alive end with its last read, with Lock or the page, or after the longest a
    // download is allowed to hold them.
    const end = holdAlive();
    let timer;
    const token = tokenFor(item, content, () => (clearTimeout(timer), end()));
    timer = setTimeout(() => registry.drop(token), DOWNLOAD_LIFE_MS);
    link.href = `/_m/${token}?dl=1`;
    click(link);
    return;
  }
  link.href = await blobUrl(item, content);
  click(link);
  setTimeout(() => URL.revokeObjectURL(link.href), 60_000);
}
