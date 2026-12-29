// The pin of docs/WEB_SHARING.md section 3: anyone can seal a manifest in their own bucket and send a link to this viewer, so an
// address is used only when it is exactly this viewer's own bucket and folder, for the object it should be, with the one query a
// presigned address has. The checked address is what is fetched (`href`), never the text it came from.

import { ViewerError } from './errors.js';
import { isLoopback } from './config.js';
import { amzDateMs } from './presigned.js';
import { encodePath } from './sigv4.js';

const QUERY = ['X-Amz-Algorithm', 'X-Amz-Credential', 'X-Amz-Date', 'X-Amz-Expires', 'X-Amz-SignedHeaders', 'X-Amz-Signature'];
const refuse = () => new ViewerError('pin', 'This link is not for this viewer.');

/** Whether the raw query is exactly the six fields of a presigned `GET` (each once, signing only `host`), so no other option reaches the bucket. */
function onlyPresignedQuery(search) {
  const pairs = search.slice(1).split('&').map((p) => [p.slice(0, p.indexOf('=') < 0 ? p.length : p.indexOf('=')), p.includes('=') ? p.slice(p.indexOf('=') + 1) : null]);
  const v = Object.fromEntries(pairs);
  return (
    pairs.length === QUERY.length &&
    QUERY.every((n) => typeof v[n] === 'string' && v[n] !== '') &&
    v['X-Amz-Algorithm'] === 'AWS4-HMAC-SHA256' &&
    v['X-Amz-SignedHeaders'] === 'host' &&
    amzDateMs(v['X-Amz-Date']) !== null &&
    /^[1-9][0-9]{0,6}$/.test(v['X-Amz-Expires']) &&
    Number(v['X-Amz-Expires']) <= 604_800 &&
    /^[0-9a-f]{64}$/.test(v['X-Amz-Signature'])
  );
}

/**
 * A function `(url, key) => href` that gives the address when `url` is the presigned address of `key` (relative to the folder, such as
 * `o/<id>`) in the pinned bucket, and throws a `pin` error otherwise: https (or `http` to `127.0.0.1` or `localhost` when the page is
 * itself served from there, for local tests), no user name, no fragment, the config's host, the path exactly `/<bucket>/<prefix><key>`.
 */
export function makePinner(config, pageHostname = '') {
  const want = encodePath(`/${config.bucket}/${config.prefix}`);
  return (url, key) => {
    let u;
    try {
      u = new URL(url);
    } catch {
      throw refuse();
    }
    const loose = u.protocol === 'http:' && isLoopback(pageHostname) && isLoopback(u.hostname);
    if ((u.protocol !== 'https:' && !loose) || u.username !== '' || u.password !== '' || url.includes('#') || u.host !== config.host) throw refuse();
    if (u.pathname !== want + encodePath(key) || !/^\?/.test(u.search) || !onlyPresignedQuery(u.search)) throw refuse();
    return u.href;
  };
}
