// The service worker (sealed-bucket/spec/WEB_SHARING.md section 5). It answers `/_m/<token>` and nothing else: a media element or a download asks for
// bytes of a file, and the worker asks the page that holds the file's keys, over a MessageChannel, for the plaintext of that range. It
// never sees a key, holds nothing between requests (a worker can be stopped at any moment), never answers from a cache, and never goes to the
// network for these requests. What it answers is built by `lib/stream.js`.

import { askTimeout, lockedHeaders, mediaResponse, MEDIA_PATH, tokenOf } from './lib/stream.js';

/** How long a page may take to say what a file is (it answers at once). */
const META_TIMEOUT_MS = 15_000;

const locked = (status) => new Response(null, { status, headers: lockedHeaders() });

/**
 * Asks every open page about `token` (a download navigation has no client id of the page that holds the keys, so the ask goes to all of
 * them): the first page that knows the token answers, the others say they do not. Gives that answer, or null when none knows it or the page
 * took longer than `timeoutMs`. If `signal` aborts (the browser dropped the request) every page is told to stop and the ask rejects.
 */
function ask(token, message, timeoutMs, signal) {
  return self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then(
    (pages) =>
      new Promise((resolve, reject) => {
        const ports = [];
        let waiting = pages.length;
        let timer;
        const stop = () => {
          clearTimeout(timer);
          signal?.removeEventListener('abort', cancel);
          for (const port of ports) port.close();
        };
        const tellPages = () => ports.forEach((port) => port.postMessage({ cancel: true }));
        const finish = (answer) => {
          stop();
          resolve(answer);
        };
        function cancel() {
          tellPages();
          stop();
          reject(signal.reason);
        }
        if (signal?.aborted) return reject(signal.reason);
        if (waiting === 0) return resolve(null);
        signal?.addEventListener('abort', cancel, { once: true });
        timer = setTimeout(() => {
          tellPages();
          finish(null);
        }, timeoutMs);
        const unknown = () => {
          if (--waiting === 0) finish(null);
        };
        for (const page of pages) {
          const { port1, port2 } = new MessageChannel();
          ports.push(port1);
          port1.onmessage = (event) => {
            if (event.data?.unknown === true) unknown();
            else finish(event.data ?? null);
          };
          try {
            page.postMessage({ gcb: 'ask', token, ...message }, [port2]);
          } catch {
            unknown();
          }
        }
      }),
  );
}

const validMeta = (m) => Number.isSafeInteger(m?.size) && m.size >= 0 && typeof m.mime === 'string' && typeof m.name === 'string';

async function answerMedia(request, token, url) {
  const told = await ask(token, { op: 'meta' }, META_TIMEOUT_MS).catch(() => null);
  if (told === null) return locked(404);
  if (told.ok !== true || !validMeta(told.meta)) return locked(502);
  const download = url.searchParams.get('dl') === '1';
  const read = async (from, to, signal) => {
    // The last read of a download tells the page it may forget the file.
    const got = await ask(token, { op: 'read', from, to, done: download && to === told.meta.size - 1 }, askTimeout(to - from + 1), signal);
    if (got?.ok !== true || !(got.bytes instanceof ArrayBuffer)) throw new Error('the page gave no bytes');
    return new Uint8Array(got.bytes);
  };
  return mediaResponse({ method: request.method, rangeHeader: request.headers.get('range'), meta: told.meta, download, read, signal: request.signal });
}

self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', (event) => event.waitUntil(self.clients.claim()));
// A page's keep-alive message (every 20 s while a stream is open) only has to arrive: an event is what keeps an idle worker alive. A page
// that a hard reload left uncontrolled while this worker is active asks to be claimed.
self.addEventListener('message', (event) => {
  if (event.data?.gcb === 'claim') event.waitUntil(self.clients.claim());
});
self.addEventListener('fetch', (event) => {
  const url = new URL(event.request.url);
  // Everything else goes to the network untouched; only this path is ever answered here.
  if (url.origin !== self.location.origin || !url.pathname.startsWith(MEDIA_PATH)) return;
  const token = tokenOf(url.pathname);
  event.respondWith(token === null ? locked(404) : answerMedia(event.request, token, url));
});
