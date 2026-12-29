// Reading an answer of the bucket: a body read to a cap (never trusting Content-Length), and a status turned into a ViewerError.

import { ViewerError } from './errors.js';

/** How much of an error body is read to find its `<Code>`; it is never logged or shown. */
const ERROR_BODY = 4096;

/** The body of `response`, at most `cap` bytes: more is a `too-large` error (or, with `cut`, the first `cap` bytes) and the rest is not read. */
export async function readCapped(response, cap, cut = false) {
  if (!response.body) return new Uint8Array(0);
  const reader = response.body.getReader();
  const parts = [];
  let total = 0;
  for (;;) {
    let step;
    try {
      step = await reader.read();
    } catch {
      throw new ViewerError('unreachable', 'The connection broke while the answer came.');
    }
    if (step.done) break;
    if (total + step.value.length > cap) {
      reader.cancel().catch(() => {});
      if (!cut) throw new ViewerError('too-large', 'The bucket sent more than was asked for.');
      parts.push(step.value.subarray(0, cap - total));
      total = cap;
      break;
    }
    total += step.value.length;
    parts.push(step.value);
  }
  const out = new Uint8Array(total);
  let at = 0;
  for (const p of parts) {
    out.set(p, at);
    at += p.length;
  }
  return out;
}

/** Lets go of a body that is not read (an answer that is refused unread). */
export function discard(response) {
  response.body?.cancel().catch(() => {});
}

/** The error a status that is not a success means: the S3 `<Code>` of its body, when it has one, goes in `detail`. */
export async function statusError(response) {
  let code;
  try {
    code = /<Code>([A-Za-z]{1,64})<\/Code>/.exec(new TextDecoder().decode(await readCapped(response, ERROR_BODY, true)))?.[1];
  } catch {
    // A body that broke off says nothing more: the status alone decides.
  }
  const s = response.status;
  if (s === 401 || s === 403) return new ViewerError('refused', 'The bucket refused the key, the endpoint or the time.', code);
  if (s === 404) return code === 'NoSuchBucket' ? new ViewerError('no-bucket', 'There is no such bucket.', code) : new ViewerError('missing', 'The object is not in the bucket.', code);
  if (s === 408 || s === 429 || s >= 500) return new ViewerError('unreachable', 'The bucket did not answer now.', code);
  return new ViewerError('bad-answer', 'The bucket gave an answer that cannot be used.', code);
}
