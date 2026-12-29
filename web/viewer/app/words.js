// The plain words of every screen: an error's `why` (and `detail`) as a sentence, and dates and sizes as people read them. UK spelling,
// no technical terms, and nothing that repeats a name, a key or an address. A gone link says one sentence and nothing more.

import { knownDate } from '../lib/dates.js';

/** The one sentence of a link that ended, was cancelled or was never there. */
export const GONE = 'This link has ended or was cancelled.';

const SAY = {
  gone: GONE,
  link: 'This link is not complete. Open it again from the message it came in, copying all of it.',
  'no-link': 'This page forgets your link as soon as it is open, so it cannot be read again. Open your link again from the message it came in.',
  config: 'This viewer has not been set up to open links yet.',
  pin: 'This link is not for this viewer.',
  'newer-link': 'This link was made by a newer version. Reload this page, or try again later.',
  damaged: 'This did not check out, so it was not opened. The link may be incomplete or the file may have changed.',
  unreachable: 'The storage could not be reached. Check your connection and try again.',
  refused: 'The storage did not accept those details, or the time on this device is far from the real time.',
  missing: 'This file is no longer in the storage.',
  'no-bucket': 'There is no bucket with that name at that address.',
  'bad-answer': 'The storage gave an answer this page cannot use.',
  'too-large': 'This is too large for this page to open.',
  'needs-stream': 'This file is too big for this browser to hold. Try another browser, one that can stream large files.',
  endpoint: 'The address, bucket or region cannot be used. Check what you typed.',
  folder: 'The folder name cannot be used. Leave it empty if the backup is at the top of the bucket.',
  'newer-format': 'This backup was made by a newer version of the app than this page understands.',
  'wrong-code': 'That is not the recovery code of this backup.',
  'not-ours': 'This folder holds something that is not a backup made by the app.',
  'no-key-object': 'This folder has no backup in it. Check the folder name.',
  unusable: 'This backup cannot be opened.',
  closed: 'The library is locked. Sign in again to open it.',
};

const CODE = {
  character: 'The recovery code has a character it cannot have. Check it and try again.',
  length: 'The recovery code is too short or too long. Check it and try again.',
  checksum: 'The recovery code has a typing mistake in it. Check it and try again.',
  vault: 'That is a code for another part of the app. Use the recovery code of the cloud backup.',
};

/** The words for an error from the reader (a ViewerError) or anything else that was thrown (then a general sentence). */
export function say(error) {
  if (error?.why === 'code') return CODE[error.detail] ?? CODE.checksum;
  return SAY[error?.why] ?? 'Something went wrong. Try again.';
}

/** Every `why` that has words, for the test that the reader never throws one without. */
export const KNOWN = Object.freeze(['code', ...Object.keys(SAY)]);

/** A size as people read it: `640 B`, `12.4 KB`, `3 MB`, `1.2 GB`. */
export function formatSize(bytes) {
  const units = ['B', 'KB', 'MB', 'GB', 'TB'];
  let n = bytes;
  let i = 0;
  while (n >= 1000 && i < units.length - 1) {
    n /= 1000;
    i++;
  }
  const text = i === 0 || n >= 100 ? String(Math.round(n)) : n.toFixed(1).replace(/\.0$/, '');
  return `${text} ${units[i]}`;
}

/** When a link ends, in the visitor's own time zone (`zone` only for tests): a sentence, or one saying it does not end or that it is not known. */
export function describeEnd(endMs, locale, zone) {
  if (endMs === 0) return 'This link does not end.';
  if (!knownDate(endMs)) return 'It is not known when this link ends.';
  const when = new Intl.DateTimeFormat(locale, { weekday: 'short', day: 'numeric', month: 'short', year: 'numeric', hour: 'numeric', minute: '2-digit', timeZone: zone }).format(endMs);
  return `Works until ${when}.`;
}

const months = new Map();

/** The header of a month for a date taken (`takenMs`), or `No date` when there is none or it is one that cannot be shown. (A formatter is made once per locale and zone.) */
export function monthLabel(takenMs, locale, zone) {
  if (!knownDate(takenMs)) return 'No date';
  const key = `${locale}|${zone}`;
  if (!months.has(key)) months.set(key, new Intl.DateTimeFormat(locale, { month: 'long', year: 'numeric', timeZone: zone }));
  return months.get(key).format(takenMs);
}

/** `1 file`, `3 files`. */
export const countWords = (n) => `${n} ${n === 1 ? 'file' : 'files'}`;
