// HKDF-SHA256 (RFC 5869) over WebCrypto, exactly as docs/CLOUD_BACKUP.md section 2 uses it: salt and info are bytes.

const subtle = globalThis.crypto.subtle;

/**
 * Input key material as a WebCrypto key that cannot be read back. **The bytes given are zeroed** once imported (WebCrypto
 * keeps its own copy), so a master key or a recovery code's secret lives on only inside the key object.
 */
export async function importIkm(bytes) {
  try {
    return await subtle.importKey('raw', bytes, 'HKDF', false, ['deriveBits']);
  } finally {
    bytes.fill(0);
  }
}

/** HKDF-SHA256 of the key from `importIkm` with `salt` and `info` (both bytes): `length` bytes. */
export async function hkdf(ikm, salt, info, length = 32) {
  return new Uint8Array(await subtle.deriveBits({ name: 'HKDF', hash: 'SHA-256', salt, info }, ikm, length * 8));
}
