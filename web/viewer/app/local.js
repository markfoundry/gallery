// The one test-only switch (sealed-bucket/spec/WEB_SHARING.md section 9): on a page served from 127.0.0.1 or localhost, a request to a name under the reserved
// `.invalid` (which can never be a real host) is sent to the local fake bucket named in `viewer-config.json`. On any other page it does nothing.

import { isLoopback } from '../lib/config.js';

/** The address a request is really sent to on a local test page: the same path and query at `bucketHost`, for a `.invalid` host; else the address as it is. */
export function localUrl(url, { hostname, bucketHost }) {
  if (!isLoopback(hostname) || !isLoopback(bucketHost.split(':')[0])) return url;
  const u = new URL(url);
  return u.protocol === 'https:' && u.hostname.endsWith('.invalid') ? `http://${bucketHost}${u.pathname}${u.search}` : url;
}

/** A `fetch` for the library: the platform's, with `localUrl` applied. */
export function libraryFetch(here) {
  return (url, init) => globalThis.fetch(localUrl(String(url), here), init);
}
