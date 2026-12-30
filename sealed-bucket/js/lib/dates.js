// A date as a page can show it. The app writes any Long, a camera may write nanoseconds, and a JavaScript date holds 8.64e15 ms at most,
// so a date this page cannot show is "not known", never a reason to fail a screen or a link.

/** The most milliseconds after 1970 that a JavaScript date can hold. */
export const MAX_DATE_MS = 8.64e15;

/** Whether `ms` is a date a page can show: a whole number of milliseconds after 1970, within what a JavaScript date holds. */
export const knownDate = (ms) => Number.isSafeInteger(ms) && ms > 0 && ms <= MAX_DATE_MS;

/** `value` (a BigInt Long or a Number) as milliseconds when it is a date that can be shown, else null. */
export function dateOf(value) {
  const ms = typeof value === 'bigint' ? (value > 0n && value <= BigInt(MAX_DATE_MS) ? Number(value) : null) : value;
  return knownDate(ms) ? ms : null;
}
