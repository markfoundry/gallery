// The names a person types for a bucket: its host, its name and its signing region, each read as the app reads it. Nothing here touches
// the network or a key, so the share page can use it without loading the signed client.

/**
 * The host of an endpoint typed as `name` or `https://name/`: a DNS name with a dot, no port, path, user, address or `localhost`
 * (the app's BucketEndpoint.host). Null when it cannot be one.
 */
export function endpointHost(text) {
  let t = String(text).trim().toLowerCase();
  if (t.startsWith('https://')) t = t.slice(8);
  else if (t.includes('://')) return null;
  t = t.replace(/\/$/, '');
  if (!t || t.length > 253 || !/^[a-z0-9.-]+$/.test(t)) return null;
  const labels = t.split('.');
  if (labels.length < 2 || labels.some((l) => !l || l.length > 63 || l.startsWith('-') || l.endsWith('-'))) return null;
  if (/^[0-9]+$/.test(labels.at(-1)) || t.endsWith('.localhost')) return null;
  return t;
}

/** A bucket name as S3, R2 and B2 accept it (3 to 63 of `a-z 0-9 . -`, a letter or digit at both ends, no `..`, not an address), or null. */
export function bucketName(text) {
  const t = String(text).trim();
  if (!/^[a-z0-9][a-z0-9.-]{1,61}[a-z0-9]$/.test(t) || t.includes('..') || /^\d+\.\d+\.\d+\.\d+$/.test(t)) return null;
  return t;
}

/** A signing region (`us-west-004`, `auto`, `eu-central-1`), or null. */
export const regionName = (text) => (/^[a-z0-9-]{2,40}$/.test(String(text).trim()) ? String(text).trim() : null);
