// Work done a few at a time (thumbnails: six at a time, as they scroll), where work that has not started can be taken back when its
// tile is scrolled past. Work that has started is finished (a thumbnail is small) and its result is simply not used.

/** The marker a cancelled task's promise resolves to. */
export const CANCELLED = Symbol('cancelled');

/**
 * A queue that runs at most `limit` tasks at once, oldest first. `enqueue(task)` gives `{ done, cancel }`: `done` resolves to the task's
 * result, rejects with its error, or resolves to `CANCELLED` when `cancel()` came before it started or after it ended (a task that
 * is running is not stopped, but `done` still resolves to `CANCELLED` so the caller never uses a result it no longer wants).
 */
export function makeLoader(limit = 6) {
  const queue = [];
  let running = 0;
  function next() {
    while (running < limit && queue.length > 0) {
      const job = queue.shift();
      running++;
      job.task().then(job.resolve, job.reject).finally(() => {
        running--;
        next();
      });
    }
  }
  return {
    enqueue(task) {
      const job = { task, cancelled: false };
      const done = new Promise((resolve, reject) => {
        job.resolve = (v) => resolve(job.cancelled ? CANCELLED : v);
        job.reject = (e) => (job.cancelled ? resolve(CANCELLED) : reject(e));
        job.drop = () => resolve(CANCELLED);
      });
      queue.push(job);
      next();
      return {
        done,
        cancel() {
          if (job.cancelled) return;
          job.cancelled = true;
          if (queue.includes(job)) {
            queue.splice(queue.indexOf(job), 1);
            job.drop();
          }
        },
      };
    },
    /** Takes back everything that has not started; what is running finishes and its result is dropped (`done` says `CANCELLED`). */
    clear() {
      for (const job of queue.splice(0)) {
        job.cancelled = true;
        job.drop();
      }
    },
    /** How many are waiting and how many are running (for tests and for a wait to end). */
    get state() {
      return { waiting: queue.length, running };
    },
  };
}
