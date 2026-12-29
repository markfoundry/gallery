import { sameSecret } from './auth.mjs';

const HEADERS = { 'cache-control': 'no-store', 'referrer-policy': 'no-referrer', 'x-content-type-options': 'nosniff' };

/** A response. No body for `undefined`; fixed bodies only, so no input is ever echoed. */
export function reply(status, body) {
  if (body === undefined) return { status, headers: { ...HEADERS }, body: '' };
  return { status, headers: { ...HEADERS, 'content-type': 'application/json; charset=utf-8' }, body: JSON.stringify(body) };
}

export const gone = () => reply(404, { error: 'gone' });
export const invalid = () => reply(400, { error: 'invalid' });

/**
 * One Lambda's request loop. `routes` are `{ name, method, re, auth?, run }`; `prepare()` gives the secrets of this function;
 * `originSecret` is what CloudFront sends; `log(line)` is the only output: route, status and duration, nothing else.
 * A route not in `routes` does not exist here, so the public function answers 404 to owner paths and the other way round.
 */
export function createApp({ routes, originSecret, prepare, now, log }) {
  async function dispatch(req, ctx) {
    const headers = {};
    for (const [k, v] of Object.entries(req.headers ?? {})) headers[k.toLowerCase()] = v;
    // Without the origin secret nothing exists: the request did not come through CloudFront.
    if (!sameSecret(headers['x-origin-secret'], originSecret)) return reply(404, { error: 'not_found' });
    const path = typeof req.path === 'string' ? req.path : '';
    let pathMatched = false;
    for (const route of routes) {
      const m = route.re.exec(path);
      if (!m) continue;
      pathMatched = true;
      if (route.method !== req.method) continue;
      ctx.route = route.name;
      const secrets = await prepare();
      if (route.auth && !route.auth(headers, secrets)) return reply(401, { error: 'unauthorized' });
      return route.run({ id: m[1], body: req.body, nowMs: now(), secrets });
    }
    return pathMatched ? reply(405, { error: 'method' }) : reply(404, { error: 'not_found' });
  }

  return async function handle(req) {
    const started = now();
    const ctx = { route: 'unknown' };
    let res;
    try {
      res = await dispatch(req, ctx);
    } catch {
      res = reply(500, { error: 'server' }); // the error itself is dropped: its text could hold an id or a URL
    }
    try {
      log(JSON.stringify({ route: ctx.route, status: res.status, ms: Math.max(0, now() - started) }));
    } catch {
      // logging must never fail a request
    }
    return res;
  };
}
