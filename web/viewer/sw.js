// The service worker (docs/WEB_SHARING.md section 5). It answers `/_m/<token>` and nothing else: a media element or a download asks for
// bytes of a file, and the worker asks the page that holds the file's keys, over a MessageChannel, for the plaintext of that range. It
// never sees a key, holds nothing between requests (a worker can be stopped at any moment), never answers from a cache, and never goes to the
// network for these requests. What it answers is built by `lib/stream.js`.

import { mediaResponse, MEDIA_PATH, tokenOf } from './lib/stream.js';

/** How long a page may take to answer one ask (a read is a ranged download and a decrypt). */
const ASK_TIMEOUT_MS = 120_000;
const MAX_NAME = 1024;

const locked = (status) => new Response(null, { status, headers: { 'content-security-policy': "default-src 'none'; sandbox", 'x-content-type-options': 'nosniff', 'cache-control': 'no-store' } });

/**
 * Asks every open page about `token` (a download navigation has no client id of the page that holds the keys, so the ask goes to all of
 * them): the first page that knows the token answers, the others say they do not. Gives that answer, or null when none knows it.
 */
function ask(token, message) {
  return self.clients.matchAll({ type: 'window', includeUncontrolled: true }).then(
    (pages) =>
      new Promise((resolve) => {
        let waiting = pages.length;
        if (waiting === 0) resolve(null);
        const unknown = () => {
          if (--waiting === 0) resolve(null);
        };
        for (const page of pages) {
          const { port1, port2 } = new MessageChannel();
          const timer = setTimeout(() => {
            port1.close();
            unknown();
          }, ASK_TIMEOUT_MS);
          port1.onmessage = (event) => {
            clearTimeout(timer);
            port1.close();
            if (event.data?.unknown === true) unknown();
            else resolve(event.data ?? null);
          };
          try {
            page.postMessage({ gcb: 'ask', token, ...message }, [port2]);
          } catch {
            clearTimeout(timer);
            port1.close();
            unknown();
          }
        }
      }),
  );
}

const validMeta = (m) => Number.isSafeInteger(m?.size) && m.size >= 0 && typeof m.mime === 'string' && typeof m.name === 'string' && m.name.length <= MAX_NAME;

async function answerMedia(request, token, url) {
  const told = await ask(token, { op: 'meta' });
  if (told === null) return locked(404);
  if (told.ok !== true || !validMeta(told.meta)) return locked(502);
  const read = async (from, to) => {
    const got = await ask(token, { op: 'read', from, to });
    if (got?.ok !== true || !(got.bytes instanceof ArrayBuffer)) throw new Error('the page gave no bytes');
    return new Uint8Array(got.bytes);
  };
  return mediaResponse({ method: request.method, rangeHeader: request.headers.get('range'), meta: told.meta, download: url.searchParams.get('dl') === '1', read });
}

self.addEventListener('install', () => self.skipWaiting());
self.addEventListener('activate', (event) => event.waitUntil(self.clients.claim()));
// A page's keep-alive message (every 20 s while a stream is open) only has to arrive: an event is what keeps an idle worker alive.
self.addEventListener('message', () => {});
self.addEventListener('fetch', (event) => {
  const url = new URL(event.request.url);
  // Everything else goes to the network untouched; only this path is ever answered here.
  if (url.origin !== self.location.origin || !url.pathname.startsWith(MEDIA_PATH)) return;
  const token = tokenOf(url.pathname);
  event.respondWith(token === null ? locked(404) : answerMedia(event.request, token, url));
});
