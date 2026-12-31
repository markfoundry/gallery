// The interop matrix (run by tools/vectors/check.sh, which builds the drivers): every port seals the same 8 objects with its own fresh
// salts, and every port opens every port's objects; one flipped byte is refused by all; then every signer signs vectors/sigv4. Keys
// are made here at runtime and go to the drivers on stdin, never in argv or a file; only ciphertext and test plaintext are written,
// under VECTORS_WORK. Nothing printed comes from a request: cells are ok or FAIL, reasons a fixed word or an error's type name.
//
// Driver protocol (Kotlin, Swift: one JSON request a line on stdin, one answer a line on stdout; Rust: one request per process):
//   {"op":"seal","kind":1-6,"ikm":<base64url>,"id":<64 hex>,"in":<plain file>,"out":<sealed file>,"meta":<kind 1 block JSON>}
//     -> {"ok":true,"length":n}
//   {"op":"open","kind":..,"ikm":..,"id":..,"in":<sealed file>} -> {"ok":true,"size":n,"sha256":hex,"segment":{"seq","entries","damaged"}}
//   {"op":"sign","case":{keyId, secret, region, date, method, path, query, headers, payload} or {..., host, path, expires}}
//     -> {"ok":true,"signature":hex} (and "url" when presigned); Rust takes {"op":"sign","cases":[..]} and answers a list.
//   A refusal is {"ok":false,"error":<type name>}.

import { spawnSync } from 'node:child_process';
import { createHash, randomBytes } from 'node:crypto';
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';

const repo = new URL('../../', import.meta.url).pathname;
const WORK = `${process.env.VECTORS_WORK}/`;
const viewer = (m) => import(`${repo}js/lib/${m}`);
const { KIND, openOriginal, openSmall, contentReader } = await viewer('container.js');
const { importIkm } = await viewer('hkdf.js');
const { openKeyObject } = await viewer('repo.js');
const { parseSegment } = await viewer('entry.js');
const { openManifest } = await viewer('manifest.js');
const viewerSig = await viewer('sigv4.js');
const jsSeal = await import(`${repo}js/test/helpers/seal.mjs`);
const b2sig = await import(`${repo}tools/b2-check/lib/sigv4.mjs`);
const service = await import(`${repo}service/src/presign.mjs`);

const sha = (b) => createHash('sha256').update(b).digest('hex');
const b64 = (b) => Buffer.from(b).toString('base64url');
const hex = (b) => Buffer.from(b).toString('hex');
/** An error's type name only (`AEADBadTagException`, `Damaged`), never its text. */
const typeName = (e) => (String(e ?? '').match(/^[A-Za-z]{1,40}/)?.[0] ?? 'error');
/** Why a driver gave no good answer, in words of this file only. */
const refusal = (a) => (a ? `refused (${typeName(a.error)})` : 'no answer');
/** Driver error output, with every long run of key-like characters hidden. */
const redact = (t) => String(t).split('\n')[0].slice(0, 160).replace(/[A-Za-z0-9+/_=-]{16,}/g, '[hidden]');

// ---- the material, made now ----
const M = randomBytes(32);
const CODE = randomBytes(16);
const S = randomBytes(32);
const fileId = randomBytes(32);
const segName = randomBytes(16);
const shareName = randomBytes(16);
const batchName = randomBytes(16);
const id32 = (name) => Buffer.concat([name, Buffer.alloc(16)]);
const entry = (n, size) => `{"v":1,"id":"${hex(randomBytes(32))}","n":"IMG_${n}.jpg","d":"DCIM/Camera/","m":"image/jpeg","s":${size},"mod":1735000000000,"t":0,"w":4000,"h":3000,"p":false,"h256":"${hex(randomBytes(32))}","th":true,"at":1735300000000}`;
const segmentText = ['{"seg":1,"seq":7,"replaces":[]}', entry(1, 10), entry(2, 20), 'not json', '{"v":3,"x":1}', entry(3, 30)].join('\n');
const original = randomBytes(2 * 2 ** 20 + 12_345);
const meta = `{"v":1,"id":"${hex(fileId)}","n":"VID_0001.mp4","d":"DCIM/Camera/","m":"video/mp4","s":${original.length},"mod":1735000000000,"t":0,"w":1920,"h":1080,"p":false,"th":true,"at":1735400000000}`;
const manifest = JSON.stringify({ sv: 1, c: 1798540200000, e: 0, title: 'x'.repeat(70_000), i: [{ id: hex(fileId), n: 'VID_0001.mp4', m: 'video/mp4', s: original.length, k: b64(randomBytes(32)) }] });

const objects = {
  original: { kind: 1, ikm: M, id: fileId, plain: original, meta },
  thumb: { kind: 2, ikm: M, id: fileId, plain: randomBytes(70_001) },
  'thumb-empty': { kind: 2, ikm: M, id: fileId, plain: Buffer.alloc(0) },
  'thumb-exact': { kind: 2, ikm: M, id: fileId, plain: randomBytes(65_536) },
  segment: { kind: 3, ikm: M, id: id32(segName), plain: Buffer.from(segmentText), segment: { seq: 7, entries: 3, damaged: 1 } },
  key: { kind: 4, ikm: CODE, id: Buffer.alloc(32), plain: Buffer.concat([Buffer.from([1]), M]) },
  manifest: { kind: 5, ikm: S, id: id32(shareName), plain: Buffer.from(manifest) },
  // A batch of user data, u/<32 hex> (kind 6): the container of a segment under the master key; what it holds is not read here.
  userdata: { kind: 6, ikm: M, id: id32(batchName), plain: randomBytes(70_001) },
};
const names = Object.keys(objects);

// ---- the drivers ----
let failures = 0;
function lines(who, cmd, args, input) {
  const r = spawnSync(cmd, args, { input, maxBuffer: 1 << 26 });
  if (r.status !== 0) throw new Error(`the ${who} driver stopped (exit ${r.status}): ${redact(r.stderr)}`);
  return r.stdout.toString().trim().split('\n').map((l) => JSON.parse(l));
}
const perLine = (reqs) => reqs.map((q) => JSON.stringify(q)).join('\n') + '\n';
const drivers = {
  kotlin: (reqs) => lines('kotlin', process.env.JAVA, ['-cp', process.env.KOTLIN_CP, 'KotlinDriver'], perLine(reqs)),
  swift: (reqs) => lines('swift', process.env.SWIFT_DRIVER, [], perLine(reqs)),
};
if (process.env.RUST_HOST) {
  drivers.rust = (reqs) => reqs.map((q) => lines('rust', process.env.RUST_HOST, [], JSON.stringify(q.op === 'open' ? { ...q, out: undefined } : q))[0]);
}
// The old JCA format code (:oracle) once the app's own classes call Rust: tools/vectors/oracle-column.sh sets ORACLE_CP.
if (process.env.ORACLE_CP) {
  drivers.oracle = (reqs) => lines('oracle', process.env.JAVA, ['-cp', process.env.ORACLE_CP, 'OracleDriver'], perLine(reqs));
}
const producers = [...(drivers.rust ? ['rust'] : []), 'js', 'kotlin', ...(drivers.oracle ? ['oracle'] : []), 'swift'];

for (const d of ['plain', ...producers]) mkdirSync(`${WORK}${d}`, { recursive: true });
for (const [name, o] of Object.entries(objects)) writeFileSync(`${WORK}plain/${name}`, o.plain);
const file = (who, name) => `${WORK}${who}/${name}`;
const request = (op, who, name, o) => ({
  op, kind: o.kind, ikm: b64(o.ikm), id: hex(o.id), in: op === 'seal' ? `${WORK}plain/${name}` : file(who, name), out: file(who, name), ...(op === 'seal' && o.meta ? { meta: o.meta } : {}),
});

// ---- 1. every port seals every object ----
const sealed = {};
for (const who of producers) {
  if (who === 'js') {
    for (const n of names) {
      const o = objects[n];
      writeFileSync(file('js', n), jsSeal.seal(o.ikm, o.kind, o.id, o.plain, o.meta ? { meta: jsSeal.metaPlain(o.meta) } : {}));
    }
    sealed.js = names.map(() => true);
    continue;
  }
  let answers;
  try {
    answers = drivers[who](names.map((n) => request('seal', who, n, objects[n])));
  } catch (e) {
    console.log(e.message);
    answers = [];
  }
  sealed[who] = names.map((n, i) => {
    if (answers[i]?.ok) return true;
    failures++;
    console.log(`FAIL ${who} could not seal ${n}: ${refusal(answers[i])}`);
    return false;
  });
}

// ---- 2. every port opens every port's objects ----
async function viewerOpen(n, bytes) {
  const o = objects[n];
  if (o.kind === KIND.ORIGINAL) {
    const reader = { size: bytes.length, readRange: async (at, len) => bytes.subarray(at, at + len) };
    const head = await openOriginal(await importIkm(Buffer.from(M)), new Uint8Array(o.id), reader);
    return { sha256: sha(await contentReader(reader, head).readAll()) };
  }
  if (o.kind === KIND.KEY) return { sha256: sha(Buffer.concat([Buffer.from([1]), await openKeyObject(await importIkm(Buffer.from(CODE)), bytes)])) };
  if (o.kind === KIND.SHARE) return { sha256: sha(await openManifest(new Uint8Array(S), hex(shareName), bytes)) };
  const plain = await openSmall(await importIkm(Buffer.from(o.ikm)), o.kind, new Uint8Array(o.id), bytes);
  const s = o.kind === KIND.INDEX ? parseSegment(plain) : null;
  return { sha256: sha(plain), ...(s ? { segment: { seq: s.seq, entries: s.entries.length, damaged: s.malformed } } : {}) };
}
const js = (who) => Promise.all(names.map((n) => viewerOpen(n, new Uint8Array(readFileSync(file(who, n)))).catch((e) => ({ ok: false, error: e.name }))));
const readers = [...(drivers.rust ? ['rust'] : []), 'js', 'kotlin', ...(drivers.oracle ? ['oracle'] : []), 'swift'];

function verdict(a, o) {
  if (!a || a.ok === false) return refusal(a);
  if (a.sha256 !== sha(o.plain)) return 'wrong plaintext';
  if (o.meta && a.metaSize !== undefined && a.metaSize !== o.plain.length) return 'wrong size in the block';
  if (o.segment && !['seq', 'entries', 'damaged'].every((k) => a.segment?.[k] === o.segment[k])) return 'wrong segment counts';
  return null;
}

const rows = [];
for (const reader of readers) {
  for (const who of producers) {
    let answers;
    try {
      answers = reader === 'js' ? await js(who) : drivers[reader](names.map((n) => request('open', who, n, objects[n])));
    } catch (e) {
      console.log(e.message);
      answers = [];
    }
    const cells = names.map((n, i) => {
      const why = sealed[who][i] ? verdict(answers[i], objects[n]) : 'not sealed';
      if (why) {
        failures++;
        console.log(`FAIL ${who} -> ${reader} ${n}: ${why}`);
      }
      return why ? 'FAIL' : 'ok';
    });
    rows.push(`| ${who} | ${reader} | ${cells.join(' | ')} |`);
  }
}
console.log(`| sealed by | opened by | ${names.join(' | ')} |`);
console.log(`|---|---|${names.map(() => '---').join('|')}|`);
for (const r of rows) console.log(r);
if (!drivers.rust) console.log('rust: no rust/ in this tree, the column is skipped');

// ---- 3. one flipped byte in each port's thumbnail is refused by every reader ----
let opened = 0;
for (const who of producers) {
  const bytes = readFileSync(file(who, 'thumb'));
  bytes[bytes.length - 20] ^= 1;
  writeFileSync(file(who, 'thumb.bad'), bytes);
  const req = { ...request('open', who, 'thumb', objects.thumb), in: file(who, 'thumb.bad') };
  for (const reader of readers) {
    let a;
    try {
      a = reader === 'js' ? await viewerOpen('thumb', new Uint8Array(bytes)).then(() => ({ ok: true }), () => ({ ok: false })) : drivers[reader]([req])[0];
    } catch {
      a = { ok: false };
    }
    if (a.ok !== false) {
      opened++;
      console.log(`FAIL ${reader} opened ${who}'s thumbnail with a changed byte`);
    }
  }
}
failures += opened;
console.log(`a changed byte in every port's thumbnail is refused by every reader: ${opened === 0 ? 'yes' : 'NO'}`);

// ---- 4. every signer on vectors/sigv4 ----
const v = JSON.parse(readFileSync(`${repo}vectors/sigv4/sigv4.json`, 'utf8'));
const cases = [...v.header, ...v.presigned].map((c) => {
  const s = v.signers[c.signer];
  return { ...c, keyId: s.id.join(''), secret: s.value.join('') };
});
const forDrivers = cases.map(({ keyId, secret, region, date, method, path, query, headers, payload, host, expires }) =>
  ({ keyId, secret, region, date, method, path, query, headers, payload, host, expires }));
const answer = (f) => {
  try {
    return f();
  } catch (e) {
    console.log(e.message);
    return [];
  }
};
const got = {
  ...(drivers.rust ? { rust: answer(() => lines('rust', process.env.RUST_HOST, [], JSON.stringify({ op: 'sign', cases: forDrivers }))[0]) } : {}),
  kotlin: answer(() => drivers.kotlin(forDrivers.map((c) => ({ op: 'sign', case: c })))),
  ...(drivers.oracle ? { oracle: answer(() => drivers.oracle(forDrivers.map((c) => ({ op: 'sign', case: c })))) } : {}),
  swift: answer(() => drivers.swift(forDrivers.map((c) => ({ op: 'sign', case: c })))),
  'b2-check': cases.map((c) => (c.expires
    ? b2sig.presign({ keyId: c.keyId, secret: c.secret, region: c.region, host: c.host, path: c.path, expires: c.expires, date: c.date })
    : b2sig.signHeaders({ keyId: c.keyId, secret: c.secret, region: c.region, method: c.method, path: c.path, query: c.query, headers: Object.fromEntries(c.headers), payloadHash: c.payload, date: c.date }))),
  viewer: await Promise.all(cases.map((c) => (c.expires ? null
    : viewerSig.sign({ keyId: c.keyId, secret: c.secret, region: c.region, method: c.method, path: c.path, query: c.query, headers: Object.fromEntries(c.headers), payloadSha256: c.payload, amzDate: c.date })))),
  service: cases.map((c) => {
    if (!c.expires) return null;
    const d = c.date;
    const nowMs = Date.UTC(+d.slice(0, 4), +d.slice(4, 6) - 1, +d.slice(6, 8), +d.slice(9, 11), +d.slice(11, 13), +d.slice(13, 15));
    const url = service.presignGet({ host: c.host, path: c.path, region: c.region, keyId: c.keyId, secret: c.secret, nowMs, expires: c.expires });
    return { url, signature: url.split('X-Amz-Signature=')[1] };
  }),
};
const signers = Object.keys(got);
console.log(`| request | ${signers.join(' | ')} |`);
console.log(`|---|${signers.map(() => '---').join('|')}|`);
cases.forEach((c, i) => {
  const url = c.expires && Buffer.from(c.url, 'base64url').toString('utf8');
  const cell = (a) => {
    if (a === null) return 'n/a';
    const same = a?.signature === c.signature && (!c.expires || a.url === url);
    if (!same) failures++;
    return same ? 'same' : 'DIFF';
  };
  console.log(`| ${c.name} | ${signers.map((s) => cell(got[s][i])).join(' | ')} |`);
});
console.log(failures ? `${failures} red cells` : 'every cell is green');
process.exitCode = failures ? 1 : 0;
