// The only code that opens a connection: https to port 443 of a host that passes HOST_RULE, no redirect followed (a 3xx is
// handed back as it came), a time limit per request, a body read to at most 16 MiB. Errors carry a code, never the address.

import https from 'node:https';

import { HOST_RULE } from './env.mjs';
import { GuardError, Stopped } from './errors.mjs';

const MAX_BODY = 16 * 1024 * 1024;

/** Refuses an address that is not https, port 443, a HOST_RULE host and no user name; returns the parsed URL. */
export function allowedUrl(url) {
  let u;
  try {
    u = new URL(url);
  } catch {
    throw new GuardError('refused: not an address');
  }
  if (u.protocol !== 'https:') throw new GuardError('refused: https only');
  if (u.port !== '' && u.port !== '443') throw new GuardError('refused: port 443 only');
  if (u.username || u.password || !HOST_RULE.test(u.hostname)) throw new GuardError('refused: not an s3.<region>.backblazeb2.com host');
  return u;
}

/**
 * The real transport: `({ method, url, headers, body, signal }) => { status, headers, body }` with lower-case header names
 * and the body as a Buffer. `close()` ends its kept-alive connections.
 */
export function httpsTransport({ timeoutMs = 60_000 } = {}) {
  const agent = new https.Agent({ keepAlive: true, maxSockets: 2 });
  const send = ({ method, url, headers, body, signal }) =>
    new Promise((resolve, reject) => {
      const u = allowedUrl(url);
      if (signal?.aborted) return reject(new Stopped('stopped'));
      const req = https.request({ hostname: u.hostname, port: 443, servername: u.hostname, path: u.pathname + u.search, method, headers, agent, signal, timeout: timeoutMs }, (res) => {
        const chunks = [];
        let size = 0;
        res.on('data', (c) => {
          size += c.length;
          if (size > MAX_BODY) req.destroy(new Error('a body over 16 MiB'));
          else chunks.push(c);
        });
        res.on('end', () => resolve({ status: res.statusCode, headers: { ...res.headers }, body: Buffer.concat(chunks) }));
        res.on('error', (e) => reject(signal?.aborted ? new Stopped('stopped') : new Error(`the answer broke off (${e.code ?? 'error'})`)));
      });
      req.on('timeout', () => req.destroy(Object.assign(new Error('timed out'), { code: 'ETIMEDOUT' })));
      req.on('error', (e) => reject(signal?.aborted ? new Stopped('stopped') : new Error(`the request failed (${e.code ?? 'network error'})`)));
      req.end(body ?? undefined);
    });
  send.close = () => agent.destroy();
  return send;
}
