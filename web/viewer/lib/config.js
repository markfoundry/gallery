// `viewer-config.json`, which the deploy writes next to the page: the one bucket this viewer opens links for. It holds exactly the
// three keys the deploy writes, `host` (the S3 endpoint, no scheme or path), `bucket` and `prefix` (the folder: empty, or ending in
// one `/`). A missing, empty or malformed file fails closed: no link opens. The committed copy is empty on purpose.

import { ViewerError } from './errors.js';
import { parseStrict } from './json.js';
import { folderPrefix } from './prefix.js';
import { bucketName, endpointHost } from './names.js';
import { readCapped } from './http.js';
import { limited } from './signals.js';
import { strictUtf8 } from './text.js';

const LOOPBACK = ['127.0.0.1', 'localhost'];
const MAX_CONFIG = 4096;

/** Whether a page served from `hostname` is a local test page: the one place an `http` bucket on the same machine is accepted. */
export const isLoopback = (hostname) => LOOPBACK.includes(hostname);

const notSet = () => new ViewerError('config', 'This viewer has not been set up.');

/**
 * The pinned bucket in the text of the file: `{ host, bucket, prefix }` (host lower case; a loopback host with a port only when
 * `pageHostname` is `127.0.0.1` or `localhost`). Any other shape is a `config` error, so a broken file opens nothing.
 */
export function parseConfig(text, pageHostname = '') {
  const parsed = typeof text === 'string' ? parseStrict(text) : null;
  if (!parsed || !(parsed.value instanceof Map)) throw notSet();
  const { host, bucket, prefix } = Object.fromEntries(['host', 'bucket', 'prefix'].map((k) => [k, parsed.value.get(k)]));
  if (typeof host !== 'string' || typeof bucket !== 'string' || typeof prefix !== 'string') throw notSet();
  const local = isLoopback(pageHostname) && /^(127\.0\.0\.1|localhost):[0-9]{1,5}$/.test(host.toLowerCase());
  const name = local ? host.toLowerCase() : host === host.trim() && !host.includes('://') ? endpointHost(host) : null;
  const folder = folderPrefix(prefix);
  if (!name || !bucketName(bucket) || folder.why || folder.prefix !== prefix) throw notSet();
  return { host: name, bucket, prefix };
}

/** Reads `viewer-config.json` from `url` (the same origin as the page) with `fetch` (10 seconds at most), and parses it for a page on `pageHostname`. */
export async function loadConfig(fetch, url, pageHostname, timeoutMs = 10_000) {
  let response;
  try {
    response = await fetch(url, { cache: 'no-store', credentials: 'omit', referrerPolicy: 'no-referrer', redirect: 'error', signal: limited(timeoutMs) });
  } catch {
    throw notSet();
  }
  if (response.status !== 200) throw notSet();
  const text = strictUtf8(await readCapped(response, MAX_CONFIG, false).catch(() => new Uint8Array(0)));
  return parseConfig(text, pageHostname);
}
