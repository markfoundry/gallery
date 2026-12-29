// The env file and the saved link are secrets: read only when each is a regular file of this user that nobody else can read
// (mode 0600 or stricter), checked on the open descriptor itself, never through a symlink. Errors name a line, never its text.

import { closeSync, constants, fstatSync, openSync, readFileSync } from 'node:fs';

import { Refusal } from './errors.mjs';

/** The only hosts the check talks to: a B2 S3 endpoint. */
export const HOST_RULE = /^s3\.[a-z0-9-]+\.backblazeb2\.com$/;

/** The text of the secret file at `path` (`what` names it in errors), refused unless a regular file owned by `uid` with no group or other bits. */
export function readSecretFile(path, what, uid = process.getuid()) {
  let fd;
  try {
    fd = openSync(path, constants.O_RDONLY | constants.O_NOFOLLOW);
  } catch (e) {
    throw new Refusal(`${what}: cannot be opened (${e.code ?? 'error'}); a symlink is refused`);
  }
  try {
    const st = fstatSync(fd);
    if (!st.isFile()) throw new Refusal(`${what}: not a regular file`);
    if (st.uid !== uid) throw new Refusal(`${what}: not owned by you`);
    if ((st.mode & 0o077) !== 0) throw new Refusal(`${what}: mode ${(st.mode & 0o777).toString(8)} lets others read it; run chmod 600 on it`);
    return readFileSync(fd, 'utf8');
  } finally {
    closeSync(fd);
  }
}

/** The endpoint as a bare host: `host` or `https://host` (a trailing `/` allowed), refused unless it passes HOST_RULE. */
export function endpointHost(value) {
  const v = String(value ?? '').trim();
  const bare = v.startsWith('https://') ? v.slice(8).replace(/\/$/, '') : v;
  if (/^[a-z][a-z0-9+.-]*:/i.test(bare)) throw new Refusal('B2_ENDPOINT: https only, and no port');
  if (!HOST_RULE.test(bare)) throw new Refusal('B2_ENDPOINT: not an s3.<region>.backblazeb2.com host (https only, no port, no path)');
  return bare;
}

const RULES = {
  B2_REGION: /^[a-z0-9-]{1,40}$/,
  B2_BUCKET: /^[A-Za-z0-9][A-Za-z0-9._-]{1,61}[A-Za-z0-9]$/,
  B2_KEY_ID: /^[A-Za-z0-9]{8,64}$/,
  B2_APP_KEY: /^[A-Za-z0-9/+=_-]{8,128}$/,
};

/** NAME=VALUE lines (blank lines, `#` comments, an `export ` and quotes allowed) as an object; a line that is none of these is refused by number. */
export function parseEnv(text) {
  const out = {};
  text.split(/\r?\n/).forEach((raw, i) => {
    const line = raw.trim();
    if (line === '' || line.startsWith('#')) return;
    const m = /^(?:export\s+)?([A-Z0-9_]+)\s*=\s*(.*)$/.exec(line);
    if (!m) throw new Refusal(`env file line ${i + 1} is not NAME=VALUE`);
    const q = /^(['"])(.*)\1$/.exec(m[2]);
    out[m[1]] = q ? q[2] : m[2];
  });
  return out;
}

/**
 * The checked settings of an env file: `{ endpoint, region, bucket, keyId, secret }`. With `keysOnly` only the key pair is
 * needed (the second key of --save-link); the other names, when present, must then equal `base`'s.
 */
export function readEnv(path, { what = 'the --env file', uid, keysOnly = false, base = null } = {}) {
  const vars = parseEnv(readSecretFile(path, what, uid));
  const need = keysOnly ? ['B2_KEY_ID', 'B2_APP_KEY'] : ['B2_ENDPOINT', 'B2_REGION', 'B2_BUCKET', 'B2_KEY_ID', 'B2_APP_KEY'];
  for (const n of need) if (!vars[n]) throw new Refusal(`${what}: ${n} is missing`);
  for (const [n, rule] of Object.entries(RULES)) if (vars[n] !== undefined && !rule.test(vars[n])) throw new Refusal(`${what}: ${n} has characters or a length a B2 value never has`);
  const env = {
    endpoint: vars.B2_ENDPOINT !== undefined ? endpointHost(vars.B2_ENDPOINT) : base?.endpoint,
    region: vars.B2_REGION ?? base?.region,
    bucket: vars.B2_BUCKET ?? base?.bucket,
    keyId: vars.B2_KEY_ID,
    secret: vars.B2_APP_KEY,
  };
  if (base) for (const n of ['endpoint', 'region', 'bucket']) if (env[n] !== base[n]) throw new Refusal(`${what}: its ${n} is not the --env file's`);
  return env;
}
