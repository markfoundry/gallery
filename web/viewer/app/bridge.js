// The page's side of the service worker's asks (the worker holds no key: it asks the page for the plaintext of a range over a
// MessageChannel). A registry maps an unguessable token to one open file: its type, name, size and a function that reads a range.

import { encode } from '../lib/b64.js';
import { MAX_RANGE } from '../lib/container.js';

/** A registry of open files by token. `add({ size, mime, name }, read)` gives the token; `drop(token)` forgets it. */
export function makeRegistry() {
  const open = new Map();
  return {
    add(meta, read) {
      const token = encode(globalThis.crypto.getRandomValues(new Uint8Array(16)));
      open.set(token, { meta, read });
      return token;
    },
    drop: (token) => open.delete(token),
    get: (token) => open.get(token),
    get size() {
      return open.size;
    },
  };
}

/**
 * Answers one ask of the worker on `port`: `{ unknown: true }` for a token this page does not hold, `{ ok: true, meta }` for the file's
 * type, name and size, `{ ok: true, bytes }` for a range (a copy, handed over) and `{ ok: false }` for anything that
 * fails, with no reason (a reason could hold a name). A message that is not exactly an ask is ignored.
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
  file.read(from, to).then(
    (bytes) => {
      // Handed over, so it is a copy: detaching a buffer the page still holds would break the page.
      const own = new Uint8Array(bytes);
      reply({ ok: true, bytes: own.buffer }, [own.buffer]);
    },
    () => reply({ ok: false }),
  );
}
