# Web viewer

A browser reader for a cloud backup's sealed bucket (`sealed-bucket/spec/FORMAT.md`, sections 1 to 5, and `docs/CLOUD_BACKUP.md` section 13) and for share links
(`sealed-bucket/spec/WEB_SHARING.md`), written as plain ES modules with no dependency and no build step: the folder is served as it is. `lib/` is the
core (parsing, decryption, signing, the index, the share link and manifest, presigned reads); `app/`, `index.html` (share mode),
`library.html` (the owner's library), `sw.js` and `assets/viewer.css` are the screens and the service worker. No file in `lib/` touches
the DOM, so it runs in a page, in a service worker and under node.

It reads format 2 too (`sealed-bucket/spec/CLOUD_DELETE.md`, sections 3 and 4): the tombstone lines of items deleted from the backup, and a `repo.json`
that says `gcb` 2. A held or due item is not in the library and cannot be read through it; a marker above 2 is refused, and a damaged
one (`{"gcb":2.5}`) opens with one line in the library's note. A damaged tombstone deletes nothing, and the library's note says so in its own sentence. Share links
do not read the index: an item in a link works until its objects are erased, then says it is no longer in the storage (section 8).

It only reads. It never writes to the bucket, and it keeps no secret anywhere but in memory: no storage of any kind, no cookie,
nothing in the URL. Keys are WebCrypto keys that cannot be read back; the raw bytes they came from are zeroed as soon as they are
imported, and `close()` drops the keys. The typed code and the application key are strings, which cannot be wiped.

## The core (`lib/`)

`lib/` is a link to the package's `js/lib` (`sealed-bucket/js/lib`): how to use it, what each module does and its seams are in
`sealed-bucket/js/README.md`, and its tests are the package's (`sealed-bucket/js/test`).
A static host needs plain files: `web/build.sh` copies to `web/dist` exactly what the share service's `deploy.sh` uploads, `lib/` as
plain files, and this folder's `viewer-config.json` placeholder (fill it in with your bucket); its header says which folders it refuses.

## Pages, worker and look

| File | What it does |
|---|---|
| `index.html`, `app/boot-share.js`, `app/share.js` | share mode: reads the fragment once and takes it out of the address bar, opens the link, shows the grid |
| `library.html`, `app/boot-library.js`, `app/library.js` | library mode: the sign-in (no `<form>`; the keys are password fields that are emptied when the button is pressed), then the library with a bar that stays; Lock forgets everything |
| `app/shape.js` | the shape of a file's picture and the word for its kind, shared by the grid, the list and the lightbox |
| `app/grid.js` | share mode's grid: rows that fill the width, room kept from `w` and `h`, thumbnails as tiles come near |
| `app/items.js` | the library's list from its entries: dates that cannot be shown sit with the undated, at the end |
| `app/libview.js`, `app/vlist.js` | the library's virtual list and its arithmetic (thousands of items, month headers) |
| `app/lightbox.js` | the lightbox: photo (thumbnail, then the original), video, Download, arrows and Esc, focus kept inside |
| `app/media.js`, `app/bridge.js`, `app/plan.js` | getting a file to the screen or disk: the service worker when there is one (the page answers its asks, `reset` forgets every address), a Blob otherwise (up to 200 MB) |
| `app/thumbs.js`, `app/loader.js` | thumbnails as object URLs, six at a time, taken back when scrolled past |
| `app/words.js`, `app/dom.js`, `app/local.js` | the plain words and formats, element building without `innerHTML`, the local test switch |
| `sw.js` | answers `/_m/<token>` only: asks the page for bytes, never holds a key, never answers from a cache |
| `assets/viewer.css` | the one stylesheet: light and dark, Persimmon `#CC4A1E`, system fonts, reduced motion |
| `viewer-config.json` | `{"host","bucket","prefix"}`, written by the deploy; the committed copy is empty, so nothing opens |

The share page loads only what it uses (no signed client, no listing, no merge), and both pages list their modules as `modulepreload`, so a
visit is one round trip for all of them and not a chain of imports (a test keeps the list equal to what the script really imports). The
worker loads two files besides itself. The pages and the worker expect to be served from the root of their host: `/_m/` is an absolute
path, so under a sub-path the worker's scope would not cover it and every file would take the Blob way (up to 200 MB).

Where the screens differ from a plain reading of the spec: the stylesheet is `assets/viewer.css` and the service README caches `assets/` for a
year without a hashed name, so a changed stylesheet needs a new name (or `no-cache`); the config's third key is `prefix` (what the deploy
script writes), not `folder`; the page's own security policy is repeated as a `<meta>` with `connect-src 'self' https:`, which the
CloudFront header narrows to the bucket host (a `<meta>` cannot name a host the deploy chooses).

## Looking at it in a browser

```
node web/viewer/dev/serve.mjs            # then open the links it prints
node web/viewer/dev/serve.mjs --media ~/Pictures/a.jpg ~/Movies/b.mp4 --ttl 90 --hours 2 --count 3000
```

It serves this folder on `127.0.0.1:8787` and a fake bucket on `8788` (another origin, so CORS, the `range` preflight and ranged reads are really
exercised), plus a fake share service at `/api/shares`, and prints a tier 1 link, a tier 2 link and a library sign-in of fake credentials made
at that moment. `/dev/cancel` and `/dev/restore` end and bring back the tier 2 share; `--ttl 90` makes tier 2 addresses short enough to watch
them being renewed; `--media` adds files of your own to the links (a real `.mp4` is the way to try seeking). The pictures are generated
(numbered, so the order and the virtual list can be seen) and a 16 second test video is made with `ffmpeg` when it is installed. It binds to
`127.0.0.1` only and talks to nothing else. `dev/` is for this machine: a deploy must leave it out (it holds `.mjs` files).

## Tests

```
node --test 'web/test/*.test.mjs'
```

Node 24, nothing to install. These are the tests of the screens, the worker and the dev server; the core's are the package's
(`node --test 'sealed-bucket/js/test/*.test.mjs'`). They share the package's helpers in `sealed-bucket/js/test/helpers`: `seal.mjs`
writes hostile objects with `node:crypto`, independently of `lib/`, and `fake-s3.mjs` is an in-process bucket that checks the
Signature V4 of every request on its own. The known answers are the package's `sealed-bucket/vectors/`.
