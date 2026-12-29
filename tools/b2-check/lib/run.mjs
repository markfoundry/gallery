// A check run: one fresh prefix, the chosen checks in order, and the cleanup in a finally, so it runs after a check that
// threw, after a guard that stopped the run, and after Ctrl-C (a second Ctrl-C stops the cleanup and says how to finish it).

import { cleanup } from './checks/cleanup.mjs';
import { finding } from './checks/common.mjs';
import { label, pick } from './checks/index.mjs';
import { MAX_UPLOAD, makeClient } from './client.mjs';
import { GuardError, Stopped } from './errors.mjs';

/** A fresh `check-<12 hex>/` prefix from `random`. */
export const freshPrefix = (random) => `check-${random(6).toString('hex')}/`;

/** The run's cleanup: its verdict, or a FAIL that says how to finish it when it could not end. */
export async function finish(client, io) {
  let r;
  try {
    r = await cleanup(client);
  } catch (e) {
    r = { verdict: 'FAIL', line: `the cleanup stopped (${e.message}): run --cleanup ${client.prefix}`, details: [] };
  }
  io.verdict('cleanup', r);
  return r;
}

/** Runs the checks of `o` against `env`; answers the exit code (0 all passed or unconfirmed, 1 a FAIL, 130 Ctrl-C). */
export async function runChecks({ env, o, transport, now, sleep, signals, random, io }) {
  const selected = pick(o.only);
  const prefix = freshPrefix(random);
  const bytes = selected.reduce((s, c) => s + c.uploads, 0);
  io.say(`b2-check: prefix ${prefix} (if this run is cut short: --cleanup ${prefix})`);
  io.say(`checks: ${selected.map(label).join(', ')}; at most ${bytes} bytes uploaded (the limit is ${MAX_UPLOAD}); CORS origin ${o.origin}`);
  if (o.dryRun) {
    io.say('dry run: no connection was made; a real run uses another fresh prefix, writes only under it and removes every version under it at the end');
    return 0;
  }
  const stop = new AbortController();
  const stopCleanup = new AbortController();
  const onInt = () => {
    if (stop.signal.aborted) {
      stopCleanup.abort();
      io.warn(`Ctrl-C again: the cleanup stops; finish it with --cleanup ${prefix}`);
    } else {
      stop.abort();
      io.warn('Ctrl-C: the checks stop, then the cleanup runs (Ctrl-C again stops it)');
    }
  };
  signals.on('SIGINT', onInt);
  const ctx = { client: makeClient({ env, prefix, transport, now, signal: stop.signal }), prefix, origin: o.origin, rand: random, sleep: (ms) => sleep(ms, stop.signal) };
  try {
    for (const c of selected) {
      const f = finding();
      let line = '';
      if (stop.signal.aborted) {
        f.unsure('not run: stopped by Ctrl-C');
      } else {
        try {
          line = await c.run(ctx, f);
        } catch (e) {
          if (e instanceof GuardError) {
            io.verdict(label(c), { verdict: 'FAIL', line: `the run stopped: ${e.message}`, details: [] });
            throw e;
          }
          f.unsure(e instanceof Stopped ? 'stopped by Ctrl-C' : `the check stopped: ${e.message}`);
        }
      }
      io.verdict(label(c), f.result(line));
    }
  } finally {
    await finish(makeClient({ env, prefix, transport, now, signal: stopCleanup.signal }), io);
    signals.off('SIGINT', onInt);
  }
  if (stop.signal.aborted) return 130;
  return io.results.some((r) => r.verdict === 'FAIL') ? 1 : 0;
}

/** Waits `ms`, or rejects with Stopped when `signal` aborts first. */
export function realSleep(ms, signal) {
  return new Promise((resolve, reject) => {
    const t = setTimeout(resolve, ms);
    signal?.addEventListener('abort', () => {
      clearTimeout(t);
      reject(new Stopped('stopped'));
    }, { once: true });
  });
}
