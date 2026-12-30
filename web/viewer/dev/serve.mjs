// A local server to look at the viewer in a real browser, with nothing installed and nothing sent anywhere:
//   node web/viewer/dev/serve.mjs [--port 8787] [--count 1200] [--hours 24] [--ttl 600] [--no-video] [--media photo.jpg clip.mp4 ...]
// It serves the viewer on 127.0.0.1:<port>, a fake bucket on the next port (another origin, so CORS and ranged reads are really
// exercised), and a fake share service at /api/shares on the viewer's origin. Then it prints a tier 1 link, a tier 2 link and a library
// sign-in made of fake credentials built now. Only for this machine: it binds to 127.0.0.1 and `dev/` is never part of a deploy.

import { randomBytes } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { createServer } from 'node:http';
import { dirname, extname, join, normalize, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

import { FakeS3 } from '../../../sealed-bucket/js/test/helpers/fake-s3.mjs';
import { expected, loadBucket } from '../../../sealed-bucket/js/test/helpers/helpers.mjs';
import { presign, seed, shareOf } from './seed.mjs';

const root = join(dirname(fileURLToPath(import.meta.url)), '..');
const REGION = 'us-west-004';
const FAKE_HOST = 's3.dev.fake.invalid';
const BUCKET = 'photos';
const FOLDER = 'phone/';
const TYPES = { '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.css': 'text/css; charset=utf-8', '.json': 'application/json; charset=utf-8' };

const send = (res, status, headers, data) => (res.writeHead(status, headers), res.end(data));
const json = (res, status, data) => send(res, status, { 'content-type': 'application/json', 'cache-control': 'no-store' }, JSON.stringify(data));
const text = (res, status, data) => send(res, status, { 'content-type': 'text/plain' }, data);
const bodyOf = (req) => new Promise((resolve) => { const parts = []; req.on('data', (c) => parts.push(c)); req.on('end', () => resolve(Buffer.concat(parts).toString())); });
const listen = (server, port) => new Promise((resolve) => server.listen(port, '127.0.0.1', () => resolve(server.address().port)));

/**
 * Starts the viewer server and the fake bucket (`port` 0 picks free ones) and seeds them. Gives `{ viewer, bucketHost, links, library, close() }`
 * where `links` are the two share links and `library` the sign-in (all fake, made now).
 */
export async function startDev({ port = 8787, bucketPort = port === 0 ? 0 : port + 1, count = 1200, hours = 24, ttl = 600, media = [], useVideo = true } = {}) {
  let ready = null;
  const viewerServer = createServer((req, res) => serveViewer(req, res).catch(() => text(res, 500, 'Error\n')));
  const bucketServer = createServer((req, res) => serveBucket(req, res).catch(() => text(res, 500, 'Error\n')));
  const [viewerPort, bucketAt] = [await listen(viewerServer, port), await listen(bucketServer, bucketPort)];
  const viewer = `http://127.0.0.1:${viewerPort}`;
  const bucketHost = `127.0.0.1:${bucketAt}`;
  const keyId = `dev${randomBytes(6).toString('hex')}`;
  const secret = randomBytes(20).toString('base64url');

  const world = await seed({ count, media, useVideo });
  const s3 = new FakeS3({ host: FAKE_HOST, region: REGION, bucket: BUCKET, keyId, secret }).load(world.objects, FOLDER).load(loadBucket(), 'fixture/');
  const presignKey = (key, life) => presign({ host: bucketHost, path: `/${BUCKET}/${FOLDER}${key}`, region: REGION, keyId, secret, at: Date.now(), expires: life, scheme: 'http' });
  const endMs = Date.now() + hours * 3_600_000;
  const one = shareOf(world.shared, { tier: 1, viewer, sign: (key) => presignKey(key, Math.round(hours * 3600)), endMs, title: 'Tier 1 link' });
  const two = shareOf(world.shared, { tier: 2, viewer, sign: null, endMs, title: 'Tier 2 link' });
  s3.objects.set(`${FOLDER}s/${one.id}`, one.sealed);
  s3.objects.set(`${FOLDER}s/${two.id}`, two.sealed);
  const service = { live: true };
  ready = true;

  // The page's policy as a header, naming the fake bucket as the deploy's header names the real host.
  const policy = `default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' blob: data:; media-src 'self' blob:; connect-src 'self' http://${bucketHost}; worker-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'`;
  const pageHeaders = (type) => ({ 'content-type': type, 'cache-control': 'no-store', 'content-security-policy': policy, 'referrer-policy': 'no-referrer', 'x-content-type-options': 'nosniff', 'x-frame-options': 'DENY', 'permissions-policy': 'camera=(), microphone=(), geolocation=()', 'x-robots-tag': 'noindex', 'cross-origin-opener-policy': 'same-origin' });

  async function serveViewer(req, res) {
    if (!ready) return text(res, 503, 'Starting\n');
    const url = new URL(req.url, viewer);
    const share = /^\/api\/shares\/([0-9a-f]{32})(\/urls)?$/.exec(url.pathname);
    if (url.pathname === '/dev/cancel' || url.pathname === '/dev/restore') {
      service.live = url.pathname === '/dev/restore';
      return text(res, 200, service.live ? 'The tier 2 share is live again.\n' : 'The tier 2 share is cancelled. Reload its link.\n');
    }
    if (share) {
      if (share[1] !== two.id || !service.live) return json(res, 404, { error: 'gone' });
      if (!share[2] && req.method === 'GET') return json(res, 200, { exp: endMs, manifest: presignKey(`s/${two.id}`, ttl) });
      if (share[2] && req.method === 'POST') {
        const keys = JSON.parse((await bodyOf(req)) || '{}').keys;
        if (!Array.isArray(keys) || keys.length > 60 || !keys.every((k) => two.keys.has(k))) return json(res, 404, { error: 'gone' });
        return json(res, 200, { urls: Object.fromEntries(keys.map((k) => [k, presignKey(k, ttl)])), ttl });
      }
    }
    const name = url.pathname === '/' ? '/index.html' : url.pathname;
    const file = normalize(join(root, name));
    if (!file.startsWith(root + sep) || file.startsWith(join(root, 'dev') + sep) || !TYPES[extname(file)]) return text(res, 404, 'Not found\n');
    let data;
    try {
      data = name === '/viewer-config.json' ? JSON.stringify({ host: bucketHost, bucket: BUCKET, prefix: FOLDER }) : await readFile(file, 'utf8');
    } catch {
      return text(res, 404, 'Not found\n');
    }
    // The meta policy of a page cannot name the deploy's host; here it names the fake bucket.
    return send(res, 200, pageHeaders(TYPES[extname(file)]), data.replace("connect-src 'self' https:", `connect-src 'self' http://${bucketHost}`));
  }

  const cors = { 'access-control-allow-origin': viewer, 'access-control-expose-headers': 'Content-Range, Content-Length, ETag, Accept-Ranges', vary: 'Origin' };
  async function serveBucket(req, res) {
    if (req.method === 'OPTIONS') return send(res, 204, { ...cors, 'access-control-allow-methods': 'GET, HEAD', 'access-control-allow-headers': 'authorization, x-amz-date, x-amz-content-sha256, range', 'access-control-max-age': '600' });
    if (!ready) return text(res, 503, 'Starting\n');
    // A presigned address was signed for this host; a signed request was signed for the fake name the library page typed.
    const target = req.url.includes('X-Amz-Signature=') ? `http://${bucketHost}${req.url}` : `https://${FAKE_HOST}${req.url}`;
    const answer = await s3.fetch(target, { method: req.method, headers: req.headers, redirect: 'error', credentials: 'omit', referrerPolicy: 'no-referrer' });
    const data = Buffer.from(await answer.arrayBuffer());
    const headers = { ...cors, 'content-type': answer.headers.get('content-type') ?? 'application/octet-stream', 'content-length': data.length };
    if (answer.headers.get('content-range')) headers['content-range'] = answer.headers.get('content-range');
    return send(res, answer.status, headers, req.method === 'HEAD' ? undefined : data);
  }

  return {
    viewer, bucketHost, real: world.real,
    links: { one: one.link, two: two.link },
    library: { endpoint: FAKE_HOST, region: REGION, bucket: BUCKET, prefix: FOLDER, keyId, secret, code: world.code, fixtureCode: expected.code },
    close: () => Promise.all([viewerServer, bucketServer].map((s) => new Promise((resolve) => (s.close(resolve), s.closeAllConnections())))),
  };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const args = process.argv.slice(2);
  const flag = (name, fallback) => (args.includes(`--${name}`) ? args[args.indexOf(`--${name}`) + 1] : fallback);
  const at = args.indexOf('--media');
  const dev = await startDev({ port: Number(flag('port', 8787)), count: Number(flag('count', 1200)), hours: Number(flag('hours', 24)), ttl: Math.max(1, Number(flag('ttl', 600))), useVideo: !args.includes('--no-video'), media: at < 0 ? [] : args.slice(at + 1).filter((a) => !a.startsWith('--')) });
  const l = dev.library;
  console.log(`\nViewer ${dev.viewer}   fake bucket http://${dev.bucketHost}   (${dev.real ? 'with a real 16 s test video' : 'the video is not a real one: no ffmpeg, or --no-video'}; add your own files with --media)\n`);
  console.log(`Tier 1 link (cannot be cancelled early):\n${dev.links.one}\n`);
  console.log(`Tier 2 link (${dev.viewer}/dev/cancel ends it, /dev/restore brings it back):\n${dev.links.two}\n`);
  console.log(`Library: ${dev.viewer}/library.html\n  Address  ${l.endpoint}\n  Region   ${l.region}\n  Bucket   ${l.bucket}\n  Folder   ${l.prefix}   (or fixture/ with the app's own fixtures, code ${l.fixtureCode})\n  Key ID   ${l.keyId}\n  App key  ${l.secret}\n  Code     ${l.code}\n`);
  console.log('Press Ctrl-C to stop. Everything above is fake and was made just now.\n');
}
