const need = (value, test) => {
  if (typeof value !== 'string' || !test(value)) throw new Error('bad configuration'); // never echoes the value
  return value;
};

const prefixOk = (p) => p === '' || (p.endsWith('/') && p.length <= 101 && !p.startsWith('/') && !p.includes('//') && !p.includes('\\'));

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
    endpoint: need(env.B2_ENDPOINT, (v) => /^[A-Za-z0-9.-]+(:\d{1,5})?$/.test(v)),
    region: need(env.B2_REGION, (v) => /^[a-z0-9-]+$/.test(v)),
    bucket: need(env.B2_BUCKET, (v) => /^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$/.test(v)),
    prefix: need(env.KEY_PREFIX ?? '', prefixOk),
  };
}

/** The owner function's environment: the table and the origin secret (it never signs a URL, so no bucket). */
export const parseOwnerConfig = common;
