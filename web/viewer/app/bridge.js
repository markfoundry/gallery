// The page's side of the service worker's asks (the worker holds no key: it asks the page for the plaintext of a range over a
// MessageChannel). A registry maps an unguessable token to one open file: its type, name, size and a function that reads a range.

import { encode } from '../lib/b64.js';
import { MAX_RANGE } from '../lib/container.js';
import { ViewerError } from '../lib/errors.js';

/**
 * A registry of open files by token. `add({ size, mime, name }, read, onDrop)` gives the token (`read(from, to, signal)` gives the bytes
 * `from` to `to`, and `onDrop` runs once when the token is forgotten); `drop(token)` forgets it; `reset()` forgets every token and stops
 * the reads still going, so what an old token asked for is refused at once, not left waiting.
 */
export function makeRegistry() {
  const open = new Map();
  const reading = new Set();
  return {
    add(meta, read, onDrop) {
      const token = encode(globalThis.crypto.getRandomValues(new Uint8Array(16)));
      open.set(token, { meta, read, onDrop });
      return token;
    },
    drop(token) {
      const file = open.get(token);
      if (open.delete(token)) file.onDrop?.();
    },
    reset() {
      for (const token of [...open.keys()]) this.drop(token);
      for (const control of reading) control.abort(new ViewerError('closed', 'The library was locked.'));
      reading.clear();
    },
    /** Notes a read that is going; gives the function that says it ended. */
    reads(control) {
      reading.add(control);
      return () => reading.delete(control);
    },
    get: (token) => open.get(token),
    get size() {
      return open.size;
    },
  };
}

/**
 * Answers one ask of the worker on `port`: `{ unknown: true }` for a token this page does not hold, `{ ok: true, meta }` for the file's
 * type, name and size, `{ ok: true, bytes }` for a range (a copy, handed over) and `{ ok: false }` for anything that
 * fails, with no reason (a reason could hold a name). A message that is not exactly an ask is ignored. While a read is going the worker may
 * send `{ cancel: true }` on the port (the browser dropped the request): the read is aborted, so it stops fetching and decrypting. A read
 * asked as `done` is the last one of a download: its token is forgotten once it has been answered.
 */
export function answer(registry, message, port) {
  if (message?.gcb !== 'ask' || typeof message.token !== 'string') return;
  const file = registry.get(message.token);
  const reply = (body, transfer = []) => {
    port.postMessage(body, transfer);
    port.close();
  };
  if (!file) return reply({ unknown: true });
  if (message.op === 'meta') return reply({ ok: true, meta: file.meta });
  const { from, to } = message;
  if (message.op !== 'read' || !Number.isSafeInteger(from) || !Number.isSafeInteger(to) || from < 0 || to < from || to - from + 1 > MAX_RANGE || to >= file.meta.size) return reply({ ok: false });
  const control = new AbortController();
  const ended = registry.reads(control);
  port.onmessage = (event) => event.data?.cancel === true && control.abort();
  // A read that throws before it returns a promise is a failed read too, answered, not a reply that never comes.
  Promise.resolve().then(() => file.read(from, to, control.signal)).then(
    (bytes) => {
      ended();
      if (message.done === true) registry.drop(message.token);
      // Handed over, so it is a copy: detaching a buffer the page still holds would break the page.
      const own = new Uint8Array(bytes);
      reply({ ok: true, bytes: own.buffer }, [own.buffer]);
    },
    () => {
      ended();
      reply({ ok: false });
    },
  );
}
