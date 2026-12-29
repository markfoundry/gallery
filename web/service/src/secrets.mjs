const HASH_RE = /^[0-9a-f]{64}$/;

/**
 * Reads the four SSM parameters in one call and keeps them for `refreshMs` (so a rotated key is picked up).
 * If a re-read fails the old values keep serving and the next try waits `retryMs`.
 */
export function createSecrets({ send, prefix, now, refreshMs = 5 * 60 * 1000, retryMs = 30 * 1000 }) {
  const names = {
    keyId: `${prefix}/b2-key-id`,
    appKey: `${prefix}/b2-app-key`,
    ownerHash: `${prefix}/owner-token-sha256`,
    originSecret: `${prefix}/origin-secret`,
  };
  let cached = null; // { value, until }
  let inflight = null;

  async function read() {
    const out = await send('GetParameters', { Names: Object.values(names), WithDecryption: true });
    const byName = new Map((out.Parameters ?? []).map((p) => [p.Name, p.Value]));
    const value = {};
    for (const [field, name] of Object.entries(names)) {
      const v = byName.get(name);
      if (typeof v !== 'string' || v.length === 0) throw new Error('a parameter is missing');
      value[field] = v.trim();
    }
    // An empty or short origin secret would let a missing header pass: refuse to run.
    if (value.originSecret.length < 16) throw new Error('the origin secret is too short');
    // A bad owner hash is not fatal: nobody can log in as owner, public links keep working.
    if (!HASH_RE.test(value.ownerHash)) value.ownerHash = '';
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
    /** The current values: { keyId, appKey, ownerHash, originSecret }. */
    async get() {
      if (!cached || now() >= cached.until) {
        inflight ??= refresh();
        await inflight;
      }
      return cached.value;
    },
  };
}
