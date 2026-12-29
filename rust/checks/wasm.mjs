// Loads the wasm build in node, opens the fixture k with the recovery code and the thumbnail with M, refuses a changed byte,
// then times opening a 64 MiB original in wasm against the viewer's WebCrypto reader (best of 3, in memory).
// Arguments: the wasm-bindgen nodejs output folder, the fixture folder, the repository root.
import { createRequire } from 'node:module';
import { createHash, randomBytes } from 'node:crypto';
import { readFileSync } from 'node:fs';

const [out, dir, repo] = process.argv.slice(2);
const { openObject } = createRequire(import.meta.url)(`${out}/gcb_wasm.js`);
const { parseCode } = await import(`${repo}/web/viewer/lib/code.js`);
const { openOriginal, contentReader } = await import(`${repo}/web/viewer/lib/container.js`);
const { importIkm } = await import(`${repo}/web/viewer/lib/hkdf.js`);
const { seal, metaPlain, entryJson } = await import(`${repo}/web/test/seal.mjs`);
const sha = (b) => createHash('sha256').update(b).digest('hex');
const e = JSON.parse(readFileSync(`${dir}/expected.json`, 'utf8'));

const code = await parseCode(e.code);
const k = openObject(code.secret, 4, new Uint8Array(32), readFileSync(`${dir}/bucket/k`));
if (k.length !== 33 || k[0] !== 1) throw new Error('k');
const m = k.slice(1);
const id = Buffer.from(e.thumbnail.id, 'hex');
const t = readFileSync(`${dir}/bucket/t/${e.thumbnail.id}`);
if (sha(openObject(m, 2, id, t)) !== e.thumbnail.sha256) throw new Error('thumbnail');
const o = readFileSync(`${dir}/bucket/o/${e.original.id}`);
if (sha(openObject(m, 1, Buffer.from(e.original.id, 'hex'), o)) !== e.original.sha256) throw new Error('original');
t[t.length - 1] ^= 1;
let refused = false;
try { openObject(m, 2, id, t); } catch (err) { refused = /tag/.test(err.message); }
if (!refused) throw new Error('a changed byte opened');
console.log('wasm in node: fixture k, thumbnail and original open, a changed byte is refused: ok');

const MIB = 64;
const rows = { wasm: [], webcrypto: [] };
for (let i = 0; i < 3; i++) {
  const plain = randomBytes(MIB << 20), mk = randomBytes(32), oid = randomBytes(32);
  const sealed = seal(mk, 1, oid, plain, { meta: metaPlain(entryJson(oid.toString('hex'), plain.length)) });
  let t0 = performance.now();
  const a = openObject(mk, 1, oid, sealed);
  rows.wasm.push(performance.now() - t0);
  t0 = performance.now();
  const reader = { size: sealed.length, readRange: async (at, len) => sealed.subarray(at, at + len) };
  const b = await contentReader(reader, await openOriginal(await importIkm(Buffer.from(mk)), new Uint8Array(oid), reader)).readAll();
  rows.webcrypto.push(performance.now() - t0);
  if (sha(a) !== sha(plain) || sha(b) !== sha(plain)) throw new Error('bench');
}
for (const [who, ms] of Object.entries(rows)) {
  const best = Math.min(...ms);
  console.log(`| open ${MIB} MiB, ${who} | ${best.toFixed(0)} ms | ${Math.round((MIB * 1.048576) / (best / 1000))} MB/s |`);
}
