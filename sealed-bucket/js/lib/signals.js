// Time limits and cancellation for requests: a signal that fires after `ms`, joined with the caller's own when it has one.

/** A signal that aborts after `ms` milliseconds (with a `TimeoutError`), or when `signal` does, whichever comes first. */
export function limited(ms, signal) {
  const timer = AbortSignal.timeout(ms);
  return signal && AbortSignal.any ? AbortSignal.any([signal, timer]) : (signal ?? timer);
}

/** Whether `signal` was aborted by its caller (a cancellation), not by a time limit. */
export const cancelled = (signal) => signal?.aborted === true && signal.reason?.name !== 'TimeoutError';
