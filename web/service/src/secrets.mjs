/**
 * Reads SSM parameters in one call and keeps them for `refreshMs` (so a rotated key is picked up).
 * `params` maps a field name to a parameter name under `prefix`, for example `{ keyId: 'b2-key-id' }`.
 * If a re-read fails the old values keep serving and the next try waits `retryMs`.
 */
export function createSecrets({ send, prefix, params, now, refreshMs = 5 * 60 * 1000, retryMs = 30 * 1000 }) {
  const names = Object.fromEntries(Object.entries(params).map(([field, name]) => [field, `${prefix}/${name}`]));
  let cached = null; // { value, until }
  let inflight = null;

  async function read() {
    const out = await send('GetParameters', { Names: Object.values(names), WithDecryption: true });
    const byName = new Map((out.Parameters ?? []).map((p) => [p.Name, p.Value]));
    const value = {};
    for (const [field, name] of Object.entries(names)) {
      const v = byName.get(name);
      if (typeof v !== 'string' || v.trim().length === 0) throw new Error('a parameter is missing');
      value[field] = v.trim();
    }
    return value;
  }

  async function refresh() {
    try {
      cached = { value: await read(), until: now() + refreshMs };
    } catch (err) {
      if (!cached) throw err;
      cached = { ...cached, until: now() + retryMs };
    } finally {
      inflight = null;
    }
  }

  return {
    /** The current values, by field name. */
    async get() {
      if (!cached || now() >= cached.until) {
        inflight ??= refresh();
        await inflight;
      }
      return cached.value;
    },
  };
}
