// Everything the local dev server serves, made at start-up from nothing but this machine: a library of synthetic pictures (a small
// pure-node PNG writer, numbered so the order and the virtual list can be seen), a few files that exercise the type list, a short real
// video when `ffmpeg` is installed, optional files of your own (`--media`), the sealed repository around them (made with the tests' own
// independent writer), and the two kinds of share link. No byte leaves this machine, and every key is made at run time.

import { createHash, randomBytes } from 'node:crypto';
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { basename, dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { crc32, deflateSync } from 'node:zlib';

import { checkOf } from '../lib/repo.js';
import { importIkm } from '../lib/hkdf.js';
import { derive, entryJson, metaPlain, seal } from '../../../sealed-bucket/js/test/helpers/seal.mjs';
import { presign } from '../../../sealed-bucket/js/test/helpers/share-kit.mjs';

const FONT = { 0: '111101101101111', 1: '010110010010111', 2: '111001111100111', 3: '111001111001111', 4: '101101111001001', 5: '111100111001111', 6: '111100111101111', 7: '111001001010010', 8: '111101111101111', 9: '111101111001111' };
const ALPHABET = '0123456789ABCDEFGHJKMNPQRSTVWXYZ';

/** A PNG of `w` by `h`: a diagonal blend of two colours around `hue`, with the number `n` stamped large in the middle. */
export function picture(w, h, hue, n) {
  const rgb = (t, shift) => {
    const k = (hue + shift) / 60;
    const c = [Math.abs(((k % 6) - 3)) - 1, 2 - Math.abs(((k % 6) - 2)), 2 - Math.abs(((k % 6) - 4))].map((v) => Math.max(0, Math.min(1, v)));
    return c.map((v) => Math.round(255 * (0.25 + 0.6 * v * (0.6 + 0.4 * t))));
  };
  const digits = String(n).split('');
  const scale = Math.max(2, Math.floor(h / 9));
  const textW = digits.length * 4 * scale;
  const x0 = Math.floor((w - textW) / 2);
  const y0 = Math.floor((h - 5 * scale) / 2);
  const rows = [];
  for (let y = 0; y < h; y++) {
    const row = Buffer.alloc(1 + w * 3);
    for (let x = 0; x < w; x++) {
      const t = (x / w + y / h) / 2;
      let px = rgb(t, 0);
      const gx = Math.floor((x - x0) / scale);
      const gy = Math.floor((y - y0) / scale);
      if (gy >= 0 && gy < 5 && gx >= 0 && gx < textW / scale && gx % 4 !== 3 && FONT[digits[Math.floor(gx / 4)]][gy * 3 + (gx % 4)] === '1') px = [255, 255, 255];
      row.set(px, 1 + x * 3);
    }
    rows.push(row);
  }
  const chunk = (type, data) => {
    const body = Buffer.concat([Buffer.from(type), data]);
    const out = Buffer.alloc(8 + data.length + 4);
    out.writeUInt32BE(data.length, 0);
    body.copy(out, 4);
    out.writeUInt32BE(crc32(body), 8 + data.length);
    return out;
  };
  const head = Buffer.alloc(13);
  head.writeUInt32BE(w, 0);
  head.writeUInt32BE(h, 4);
  head.set([8, 2, 0, 0, 0], 8);
  return Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]), chunk('IHDR', head), chunk('IDAT', deflateSync(Buffer.concat(rows))), chunk('IEND', Buffer.alloc(0))]);
}

/** A 16 second test video (a real MP4 that seeks) when ffmpeg is installed, else null. */
function video(dir) {
  try {
    const out = join(dir, 'clip.mp4');
    execFileSync('ffmpeg', ['-loglevel', 'error', '-f', 'lavfi', '-i', 'testsrc=duration=16:size=640x360:rate=24', '-f', 'lavfi', '-i', 'sine=frequency=440:duration=16', '-c:v', 'libx264', '-g', '24', '-pix_fmt', 'yuv420p', '-c:a', 'aac', '-movflags', '+faststart', out], { stdio: 'ignore', timeout: 60_000 });
    return readFileSync(out);
  } catch {
    return null;
  }
}

const KINDS = { '.jpg': 'image/jpeg', '.jpeg': 'image/jpeg', '.png': 'image/png', '.webp': 'image/webp', '.gif': 'image/gif', '.heic': 'image/heic', '.mp4': 'video/mp4', '.mov': 'video/quicktime', '.webm': 'video/webm' };

/** The recovery code that opens a repository made from `secret` (16 bytes): 32 characters, written as the app writes it. */
export function codeOf(secret) {
  const bits = [...Buffer.concat([secret, createHash('sha256').update(Buffer.concat([Buffer.from('gcb1/recovery-check'), secret])).digest().subarray(0, 4)])].map((b) => b.toString(2).padStart(8, '0')).join('');
  return bits.match(/.{5}/g).map((g) => ALPHABET[parseInt(g, 2)]).join('').match(/.{4}/g).join('-');
}

/**
 * The seeded repository: `{ objects (Map of key under the folder to bytes), code, entries, shareItems, host... }`. `count` library entries; `media` the
 * paths of files of your own to share and add, `useVideo` false skips ffmpeg. Everything is sealed under one master key made now.
 */
export async function seed({ count = 1200, media = [], useVideo = true }) {
  // Scratch space for ffmpeg: the repository's own untracked tmp/, never the system's.
  const scratch = join(dirname(fileURLToPath(import.meta.url)), '..', '..', '..', 'tmp');
  mkdirSync(scratch, { recursive: true });
  const dir = mkdtempSync(join(scratch, 'dev-'));
  try {
    const master = randomBytes(32);
    const secret = randomBytes(16);
    const objects = new Map();
    const made = new Map();
    const shapes = [[1600, 1200], [1200, 1600], [1600, 900], [1200, 1200], [1800, 1200], [900, 1600]];
    const hues = [8, 30, 48, 140, 190, 215, 265, 330];
    let serial = 0;
    function put({ name, mime, bytes, thumb, w, h, takenMs, privateFolder = false, folder = 'DCIM/Camera/' }) {
      const id = randomBytes(32).toString('hex');
      const idb = Buffer.from(id, 'hex');
      objects.set(`o/${id}`, seal(master, 1, idb, bytes, { meta: metaPlain(entryJson(id, bytes.length)) }));
      if (thumb) objects.set(`t/${id}`, seal(master, 2, idb, thumb));
      const entry = { id, name, mime, size: bytes.length, w, h, takenMs, privateFolder, folder, thumb: Boolean(thumb) };
      made.set(id, entry);
      return entry;
    }
    const now = Date.now();
    const base = shapes.flatMap(([w, h], s) => hues.map((hue, k) => ({ w, h, hue, k: s * 8 + k })));
    const sized = (w, h, hue, n) => ({ big: picture(Math.round(w / 2.5), Math.round(h / 2.5), hue, n), small: picture(Math.round(w / 8), Math.round(h / 8), hue, n) });
    const cache = new Map();
    const pics = (n) => {
      const b = base[n % base.length];
      if (!cache.has(b.k)) cache.set(b.k, sized(b.w, b.h, b.hue, b.k + 1));
      return { ...cache.get(b.k), w: b.w, h: b.h };
    };
    const span = 28 * 30 * 86_400_000;
    for (let n = 0; n < count; n++) {
      const p = pics(n);
      put({ name: `IMG_${String(n + 1).padStart(4, '0')}.png`, mime: 'image/png', bytes: p.big, thumb: p.small, w: p.w, h: p.h, takenMs: now - Math.floor((n / count) * span), privateFolder: n % 17 === 5, folder: n % 17 === 5 ? 'Private/' : 'DCIM/Camera/' });
    }
    const shared = [];
    for (let n = 0; n < 12; n++) {
      const p = pics(n * 5);
      shared.push(put({ name: `Holiday ${n + 1}.png`, mime: 'image/png', bytes: p.big, thumb: p.small, w: p.w, h: p.h, takenMs: now - n * 3_600_000 }));
    }
    const real = useVideo ? video(dir) : null;
    const clip = real ?? randomBytes(6 * 2 ** 20);
    shared.push(put({ name: real ? 'Clip (a real 16 s video).mp4' : 'Clip (not a real video).mp4', mime: 'video/mp4', bytes: clip, thumb: pics(3).small, w: 640, h: 360, takenMs: now - 40_000 }));
    shared.push(put({ name: 'drawing.svg', mime: 'image/svg+xml', bytes: Buffer.from('<svg xmlns="http://www.w3.org/2000/svg" width="10" height="10"/>'), thumb: null, w: 10, h: 10, takenMs: now - 50_000 }));
    shared.push(put({ name: 'notes.pdf', mime: 'application/pdf', bytes: Buffer.from('%PDF-1.4 not a real document\n'), thumb: null, w: 0, h: 0, takenMs: 0 }));
    for (const path of media) {
      const bytes = readFileSync(path);
      const mime = KINDS[path.slice(path.lastIndexOf('.')).toLowerCase()] ?? 'application/octet-stream';
      shared.push(put({ name: basename(path), mime, bytes, thumb: mime.startsWith('image/') && bytes.length < 200_000 ? bytes : null, w: 0, h: 0, takenMs: now }));
    }
    // The index: segments of 200 lines, newest write last.
    const lines = [...made.values()].map((e) => JSON.stringify({ v: 1, id: e.id, n: e.name, d: e.folder, m: e.mime, s: e.size, t: e.takenMs, mod: e.takenMs, w: e.w, h: e.h, th: e.thumb, p: e.privateFolder, at: now }));
    for (let i = 0, seq = 1; i < lines.length; i += 200, seq++) {
      const name = randomBytes(16);
      objects.set(`x/${name.toString('hex')}`, seal(master, 3, Buffer.concat([name, Buffer.alloc(16)]), Buffer.from([JSON.stringify({ seg: 1, seq, replaces: [] }), ...lines.slice(i, i + 200)].join('\n') + '\n')));
    }
    objects.set('k', seal(secret, 4, Buffer.alloc(32), Buffer.concat([Buffer.from([1]), master])));
    objects.set('repo.json', Buffer.from(JSON.stringify({ gcb: 1, check: await checkOf(await importIkm(Buffer.from(secret))) })));
    const keyOf = (kind, id) => derive(master, objects.get(`${kind === 1 ? 'o' : 't'}/${id}`).subarray(8, 24), 'gcb1/obj', kind, Buffer.from(id, 'hex'));
    return { objects, code: codeOf(secret), shared: shared.map((e) => ({ ...e, k: keyOf(1, e.id), tk: e.thumb ? keyOf(2, e.id) : null })), real: Boolean(real) };
  } finally {
    rmSync(dir, { recursive: true, force: true });
  }
}

/** The manifest object of a share of `items`: `tier` 1 carries presigned addresses made by `sign(key)`. Gives `{ id, s, sealed, link, keys }`. */
export function shareOf(items, { tier, viewer, sign, endMs, title }) {
  const id = randomBytes(16).toString('hex');
  const s = randomBytes(32);
  const b64 = (bytes) => Buffer.from(bytes).toString('base64url');
  const manifest = {
    sv: 1, c: Date.now(), e: endMs, title,
    i: items.map((m) => ({ id: m.id, n: m.name, m: m.mime, s: m.size, w: m.w, h: m.h, dt: m.takenMs, k: b64(m.k), ...(m.tk ? { tk: b64(m.tk) } : {}), ...(tier === 1 ? { u: { o: sign(`o/${m.id}`), ...(m.tk ? { th: sign(`t/${m.id}`) } : {}) } } : {}) })),
  };
  const sealed = seal(s, 5, Buffer.concat([Buffer.from(id, 'hex'), Buffer.alloc(16)]), Buffer.from(JSON.stringify(manifest)));
  const link = tier === 1 ? `${viewer}/#1.${b64(s)}.${id}.${b64(Buffer.from(sign(`s/${id}`)))}` : `${viewer}/#2.${b64(s)}.${id}`;
  return { id, sealed, link, keys: new Set(items.flatMap((m) => [`o/${m.id}`, ...(m.tk ? [`t/${m.id}`] : [])])) };
}

export { presign };
