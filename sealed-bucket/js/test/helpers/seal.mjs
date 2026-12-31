// A writer of the format for the tests, on node:crypto and independent of the viewer's modules, so it can also make what no real
// writer makes: a wrong flag, a chunk out of place, an empty last chunk, a block whose padding is not zero.

import { createCipheriv, hkdfSync, randomBytes } from 'node:crypto';

const LOG2 = { 1: 20, 2: 16, 3: 16, 4: 16, 5: 16, 6: 16 };
export const chunkOf = (kind) => 2 ** LOG2[kind];

/** A 24-byte header; `over` changes any of its fields (version, kind, log2, reserved). */
export function header(kind, salt, over = {}) {
  const h = Buffer.alloc(24);
  h.write('GCB', 0, 'latin1');
  h[3] = over.version ?? 1;
  h[4] = over.kind ?? kind;
  h[5] = over.log2 ?? LOG2[kind];
  h[6] = over.reserved ?? 0;
  salt.copy(h, 8);
  return h;
}

export const derive = (ikm, salt, label, kind, id) => Buffer.from(hkdfSync('sha256', ikm, salt, Buffer.concat([Buffer.from(label), Buffer.from([kind]), id]), 32));

export function nonce(i, last) {
  const n = Buffer.alloc(12);
  n.writeBigUInt64BE(BigInt(i), 3);
  n[11] = last ? 1 : 0;
  return n;
}

export function gcm(key, iv, aad, plain) {
  const c = createCipheriv('aes-256-gcm', key, iv);
  c.setAAD(aad);
  return Buffer.concat([c.update(plain), c.final(), c.getAuthTag()]);
}

const aad = (h, id) => Buffer.concat([Buffer.from('gcb1'), h, id]);

/** The chunks of `plain` as a writer makes them: full chunks, then a last one of 1 byte or more (one empty chunk for no content). */
export function split(plain, chunk) {
  const out = [];
  for (let at = 0; at < plain.length || out.length === 0; at += chunk) out.push(plain.subarray(at, at + chunk));
  return out.map((p, i, all) => ({ plain: p, counter: i, last: i === all.length - 1 }));
}

/**
 * A sealed object of `kind` (`id` the 32 id bytes). `chunks` (as `split` gives them) may be any list of `{ plain, counter, last }`;
 * `meta` (kind 1) is the block's plaintext of 2048 bytes; `over` changes the header.
 */
export function seal(ikm, kind, id, plain, { salt = randomBytes(16), chunks, meta, over } = {}) {
  const h = header(kind, salt, over);
  const key = derive(ikm, salt, 'gcb1/obj', kind, id);
  const parts = [h];
  if (meta) parts.push(gcm(derive(ikm, salt, 'gcb1/meta', kind, id), Buffer.alloc(12), Buffer.concat([Buffer.from('gcb1/meta'), aad(h, id)]), meta));
  for (const c of chunks ?? split(plain, chunkOf(kind))) parts.push(gcm(key, nonce(c.counter, c.last), aad(h, id), c.plain));
  return new Uint8Array(Buffer.concat(parts));
}

/** A metadata block's 2048-byte plaintext: `u16 length || json || padding` (zero unless `pad` says another byte). */
export function metaPlain(json, { length, pad = 0 } = {}) {
  const text = Buffer.from(json);
  const out = Buffer.alloc(2048, pad);
  out.writeUInt16BE(length ?? text.length, 0);
  text.copy(out, 2);
  return out;
}

/** An entry line for an original of `size` bytes and the id `idHex`. */
export const entryJson = (idHex, size, extra = '') => `{"v":1,"id":"${idHex}","n":"V.mp4","d":"DCIM/","m":"video/mp4","s":${size}${extra}}`;
