// How a file is shown or saved, as decisions (sealed-bucket/spec/WEB_SHARING.md section 5): the service worker streams when there is one; without it
// a photo, or a video or download of up to 200 MB, is decrypted into a Blob; a bigger one says it needs a browser that can.

/** The most that is decrypted into memory as a Blob. */
export const BLOB_LIMIT = 200 * 2 ** 20;

/**
 * How to show a file: `'blob'`, `'worker'`, `'download'` (a type the browser is not given to show) or `'too-big'` (no worker and over the
 * limit). A photo is always a Blob when it fits, so it shows whatever the worker does; a video streams through the worker.
 */
export function planView({ kind, size, worker }) {
  if (kind === 'other') return 'download';
  if (kind === 'image' && size <= BLOB_LIMIT) return 'blob';
  if (worker) return 'worker';
  return size <= BLOB_LIMIT ? 'blob' : 'too-big';
}

/** How to save a file: `'worker'` (streamed to disk), `'blob'` or `'too-big'`. */
export function planDownload({ size, worker }) {
  if (worker) return 'worker';
  return size <= BLOB_LIMIT ? 'blob' : 'too-big';
}

/** What to do when the worker's way failed (a hard reload bypasses the worker): the Blob way when the file fits, else `'too-big'`. */
export const planAfterFailure = ({ size }) => (size <= BLOB_LIMIT ? 'blob' : 'too-big');

/** Whether showing the file may need the worker at all: a photo that fits is always a Blob, so it never waits for one. */
export const needsWorker = ({ kind, size }) => kind === 'video' || (kind === 'image' && size > BLOB_LIMIT);
