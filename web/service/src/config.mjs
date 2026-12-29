const need = (value, test) => {
  if (typeof value !== 'string' || !test(value)) throw new Error('bad configuration'); // never echoes the value
  return value;
};

const prefixOk = (p) => p === '' || (p.endsWith('/') && p.length <= 101 && !p.startsWith('/') && !p.includes('//') && !p.includes('\\'));

/** The Lambda environment, checked once at the first request. */
export function parseConfig(env) {
  const stack = need(env.STACK_NAME, (v) => /^[A-Za-z][A-Za-z0-9-]{0,127}$/.test(v));
  return {
    table: need(env.TABLE_NAME, (v) => /^[A-Za-z0-9_.-]{3,255}$/.test(v)),
    ssmPrefix: `/${stack}`,
    endpoint: need(env.B2_ENDPOINT, (v) => /^[A-Za-z0-9.-]+(:\d{1,5})?$/.test(v)),
    region: need(env.B2_REGION, (v) => /^[a-z0-9-]+$/.test(v)),
    bucket: need(env.B2_BUCKET, (v) => /^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$/.test(v)),
    prefix: need(env.KEY_PREFIX ?? '', prefixOk),
  };
}
