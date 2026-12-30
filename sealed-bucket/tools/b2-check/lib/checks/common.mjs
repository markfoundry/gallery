// What every check shares: a finding (assertions set the verdict, records are only reported), how an answer is described in
// a line (status, error code, time; never a body), and the upload of a check's own test object.

import { createHash } from 'node:crypto';

import { errorCode } from '../xml.mjs';

/** The content type every test object is uploaded with. */
export const OCTETS = 'application/octet-stream';

/**
 * A check's findings. `expect(ok, text)` is an assertion (a false one fails the check), `unsure(text)` says the check could not
 * tell, `note(text)` is a record. `result(line)` gives `{ verdict, line, details }`: FAIL over UNCONFIRMED over PASS, the
 * line of the first failure or doubt, or `line` when there is none.
 */
export function finding() {
  const fails = [];
  const doubts = [];
  const notes = [];
  return {
    note: (text) => notes.push(text),
    expect(ok, text) {
      if (!ok) fails.push(text);
      return Boolean(ok);
    },
    unsure: (text) => doubts.push(text),
    result(line) {
      const items = [...fails.map((t) => ['FAIL', t]), ...doubts.map((t) => ['UNCONFIRMED', t])];
      return { verdict: items[0]?.[0] ?? 'PASS', line: items[0]?.[1] ?? line, details: [...notes, ...items.slice(1).map(([v, t]) => `${v}: ${t}`)] };
    },
  };
}

/** `status [code] in N ms` of an answer; the code is read from an error body only, and only when it is a plain word. */
export function desc(r) {
  const code = r.status >= 300 ? errorCode(r.body?.toString('utf8') ?? '') : null;
  return `${r.status}${code ? ` ${code}` : ''} in ${r.ms} ms${r.retried ? ' (after one retry)' : ''}`;
}

/** The error code of an answer, or `no code`. */
export const codeOf = (r) => errorCode(r.body?.toString('utf8') ?? '') ?? 'no code';

/** Seconds the server's Date is ahead of this machine (negative: behind), or null with no Date. Date counts whole seconds, so its middle is used. */
export const skewSeconds = (r) => (r.headers.date && !Number.isNaN(Date.parse(r.headers.date)) ? Math.round((Date.parse(r.headers.date) + 500 - r.date) / 1000) : null);

/** `n word` or `n words`. */
export const count = (n, word) => `${n} ${word}${n === 1 ? '' : 's'}`;

/** Lower-case hex MD5 of a Buffer. */
export const md5hex = (b) => createHash('md5').update(b).digest('hex');

/** The form of an ETag: `md5` (the MD5 of `body`), `md5 of the parts, -N` style, `other`, or `none`. */
export function etagForm(etag, body) {
  if (!etag) return 'none';
  const e = etag.replace(/^"|"$/g, '');
  if (body && e.toLowerCase() === md5hex(body)) return 'md5';
  const m = /^[0-9a-f]{32}-(\d+)$/i.exec(e);
  return m ? `-${m[1]} suffix` : 'other';
}

/** PUTs `body` as `name` under the prefix (signed with its real hash, typed as octets) and answers the call. */
export const putObject = (ctx, name, body, headers = {}) => ctx.client.request({ method: 'PUT', key: ctx.prefix + name, headers: { 'content-type': OCTETS, ...headers }, body });

/** The four access-control headers of an answer, as `name=value` words, or `no CORS headers`. */
export function corsWords(r) {
  const names = ['allow-origin', 'allow-methods', 'allow-headers', 'expose-headers', 'max-age'];
  const got = names.filter((n) => r.headers[`access-control-${n}`] !== undefined).map((n) => `${n}=${r.headers[`access-control-${n}`]}`);
  return got.length ? got.join(', ') : 'no CORS headers';
}

/** True when an answer to `origin` lets a page's script read it: the allowed origin is `*` or the origin itself. */
export const allowsOrigin = (r, origin) => [origin, '*'].includes(r.headers['access-control-allow-origin']);

/** The comma list of a header as lower-case words. */
export const words = (v) => String(v ?? '').split(',').map((s) => s.trim().toLowerCase()).filter(Boolean);
