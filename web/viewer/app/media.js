// Getting a file to the screen or to disk (docs/WEB_SHARING.md section 5): through the service worker when there is one, so a long video
// or a 3 GB download never sits in memory, and into a Blob otherwise (a photo, or up to 200 MB). The page keeps the keys; the worker is
// only ever given the bytes of a range when it asks (`bridge.js`).

import { ViewerError } from '../lib/errors.js';
import { answer, makeRegistry } from './bridge.js';
import { planAfterFailure, planDownload, planView } from './plan.js';

const registry = makeRegistry();
let starting = null;
let beating = null;
let streams = 0;

async function start() {
  if (!('serviceWorker' in navigator)) return false;
  try {
    navigator.serviceWorker.addEventListener('message', (event) => {
      if (event.ports?.[0]) answer(registry, event.data, event.ports[0]);
    });
    const taken = new Promise((resolve) => navigator.serviceWorker.addEventListener('controllerchange', resolve, { once: true }));
    // A module worker: if this browser cannot run one, the page uses the Blob way for everything.
    await navigator.serviceWorker.register('sw.js', { type: 'module', updateViaCache: 'none' });
    // A first visit is not controlled until the worker has claimed it, and a media `src` set before that goes to the host and fails.
    if (!navigator.serviceWorker.controller) {
      let timer;
      await Promise.race([taken, new Promise((resolve) => (timer = setTimeout(resolve, 4000)))]);
      clearTimeout(timer);
    }
    return Boolean(navigator.serviceWorker.controller);
  } catch {
    return false;
  }
}

/** Starts the worker once and says whether it now controls this page (false: use the Blob way). */
export function workerReady() {
  starting ??= start();
  return starting;
}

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

const tokenFor = (item, content) => registry.add({ size: item.size, mime: item.mime, name: item.name }, (from, to) => content.readRange(from, to - from + 1));

async function blobUrl(item, content) {
  return URL.createObjectURL(new Blob([await content.readAll()], { type: item.mime }));
}

function click(link) {
  document.body.append(link);
  link.click();
  link.remove();
}

/**
 * How to show `item` (with `content`, its Reader): `{ how, url, release }` for `how` `'blob'` or `'worker'`, `{ how: 'download' }` for a type not shown
 * here, or throws `too-large` (a file over 200 MB and no worker). `release()` lets go of the URL or the token.
 */
export async function show(item, content, worker) {
  const how = planView({ kind: item.kind, size: item.size, worker });
  if (how === 'download') return { how };
  if (how === 'too-big') throw new ViewerError('too-large', 'This file needs a browser that can stream it.');
  if (how === 'blob') {
    const url = await blobUrl(item, content);
    return { how, url, release: () => URL.revokeObjectURL(url) };
  }
  const token = tokenFor(item, content);
  const stop = holdAlive();
  return { how, url: `/_m/${token}`, release: () => (registry.drop(token), stop()) };
}

/** After the worker's way failed (a hard reload bypasses it): the Blob way when the file fits, else `too-large`. */
export async function showAgain(item, content) {
  if (planAfterFailure(item) !== 'blob') throw new ViewerError('too-large', 'This file needs a browser that can stream it.');
  const url = await blobUrl(item, content);
  return { how: 'blob', url, release: () => URL.revokeObjectURL(url) };
}

/** Saves `item` under its own name: streamed to disk through the worker, or from a Blob, or `too-large` when neither can. */
export async function save(item, content, worker) {
  const how = planDownload({ size: item.size, worker });
  if (how === 'too-big') throw new ViewerError('too-large', 'This file needs a browser that can stream it.');
  const link = document.createElement('a');
  link.download = item.name;
  if (how === 'worker') {
    const stop = holdAlive();
    link.href = `/_m/${tokenFor(item, content)}?dl=1`;
    click(link);
    // The stream may run for minutes; the keep-alive ends with the page, or after the longest a download is allowed to hold it.
    setTimeout(stop, 6 * 3600_000);
    return;
  }
  link.href = await blobUrl(item, content);
  click(link);
  setTimeout(() => URL.revokeObjectURL(link.href), 60_000);
}
