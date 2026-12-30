const need = (value, test) => {
  if (typeof value !== 'string' || !test(value)) throw new Error('bad configuration'); // never echoes the value
  return value;
};

// The viewer's folder rule (lib/prefix.js), already normalised: empty, or parts that each end in one slash; at most 100 characters
// before the last slash, no control character, backslash or quote, no empty, `.` or `..` part, no part the repository or sharing reserves.
const RESERVED = ['o', 't', 'x', 'k', 's', 'repo.json'];
const prefixOk = (p) => p === '' || (
  p.length <= 101 && p.endsWith('/') && !/^\s/.test(p) && !/[\u0000-\u001f\u007f\\"]/.test(p)
  && p.slice(0, -1).split('/').every((part) => part !== '' && part !== '.' && part !== '..' && !RESERVED.includes(part))
);

function common(env) {
  const stack = need(env.STACK_NAME, (v) => /^[A-Za-z][A-Za-z0-9-]{0,127}$/.test(v));
  return {
    table: need(env.TABLE_NAME, (v) => /^[A-Za-z0-9_.-]{3,255}$/.test(v)),
    ssmPrefix: `/${stack}`,
    // What CloudFront sends in X-Origin-Secret. An empty one would let a missing header pass, so it must be long.
    originSecret: need(env.ORIGIN_SECRET, (v) => /^[A-Za-z0-9_-]{32,128}$/.test(v)),
  };
}

/** The public function's environment: the table, the origin secret and where the bucket is. */
export function parsePublicConfig(env) {
  return {
    ...common(env),
    endpoint: need(env.B2_ENDPOINT, (v) => /^[a-z0-9.-]+(:\d{1,5})?$/.test(v)), // lower case: browsers send the host in lower case, and it is signed
    region: need(env.B2_REGION, (v) => /^[a-z0-9-]+$/.test(v)),
    bucket: need(env.B2_BUCKET, (v) => /^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$/.test(v)),
    prefix: need(env.KEY_PREFIX ?? '', prefixOk),
  };
}

/** The owner function's environment: the table and the origin secret (it never signs a URL, so no bucket). */
export const parseOwnerConfig = common;
