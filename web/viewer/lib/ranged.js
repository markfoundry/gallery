// A ranged GET as docs/CLOUD_BACKUP.md section 4 allows it: a 206 whose Content-Range is exactly the range asked and the total
// the authenticated metadata implies, and a body of exactly that many bytes. A 200 (a server that ignored Range) is never read,
// and Content-Length is never trusted for anything.

import { damaged, ViewerError } from './errors.js';
import { discard, readCapped, statusError } from './http.js';

// The spellings section 12 accepts: the unit in any case, one or more ASCII spaces after it, ASCII digits with no leading zero.
const RANGE = /^[Bb][Yy][Tt][Ee][Ss] +(0|[1-9][0-9]*)-(0|[1-9][0-9]*)\/(0|[1-9][0-9]*)$/;
// Any digits: only to tell an object of another length from a server that misreads ranges.
const ANY_TOTAL = /^[Bb][Yy][Tt][Ee][Ss] +[0-9]+-[0-9]+\/([0-9]+)$/;

// ASCII spaces only: a tab or a no-break space is not trimmed. (A browser's fetch strips tabs at the ends itself.)
const trimSpaces = (s) => s.replace(/^ +| +$/g, '');

/** Whether a Content-Range header says exactly bytes `from` to `to` of `total` (an unknown total, `*`, never does). */
export function contentRangeIs(header, from, to, total) {
  const m = typeof header === 'string' ? RANGE.exec(trimSpaces(header)) : null;
  return !!m && BigInt(m[1]) === BigInt(from) && BigInt(m[2]) === BigInt(to) && BigInt(m[3]) === BigInt(total);
}

function totalOf(header) {
  const m = typeof header === 'string' ? ANY_TOTAL.exec(trimSpaces(header)) : null;
  return m ? BigInt(m[1]) : null;
}

const badAnswer = (message) => new ViewerError('bad-answer', message);

/**
 * Bytes `from` to `to` (inclusive) of an object of `total` bytes. `send(headers)` makes the request with the extra headers given
 * (a signed or a pre-signed one) and resolves to its Response; `signal` (optional) is handed to it, to cancel the request.
 */
export async function rangedGet(send, from, to, total, signal) {
  const want = to - from + 1;
  const response = await send({ range: `bytes=${from}-${to}` }, signal);
  if (response.status === 416) {
    discard(response);
    throw damaged('The object is shorter than its list says.');
  }
  if (response.status === 200) {
    discard(response);
    throw badAnswer('The bucket ignored the range that was asked for.');
  }
  if (response.status !== 206) throw await statusError(response);
  const range = response.headers.get('content-range');
  if (!contentRangeIs(range, from, to, total)) {
    discard(response);
    const said = totalOf(range);
    if (said !== null && said !== BigInt(total)) throw damaged('The object is another length than its list says.');
    throw badAnswer('The bucket answered another range than was asked for.');
  }
  let bytes;
  try {
    bytes = await readCapped(response, want);
  } catch (e) {
    throw e.why === 'too-large' ? badAnswer('The bucket sent more bytes than were asked for.') : e;
  }
  if (bytes.length !== want) throw badAnswer('The range came back cut short.');
  return bytes;
}
