# Web viewer

A browser reader for a cloud backup's sealed bucket (`docs/CLOUD_BACKUP.md`, sections 1 to 5 and 13) and for share links
(`docs/WEB_SHARING.md`), written as plain ES modules with no dependency and no build step: the folder is served as it is. `lib/` is the
core (parsing, decryption, signing, the index, the share link and manifest, presigned reads); `app/`, `index.html` (share mode),
`library.html` (the owner's library), `sw.js` and `assets/viewer.css` are the screens and the service worker. No file in `lib/` touches
the DOM, so it runs in a page, in a service worker and under node.

It reads format 2 too (`docs/CLOUD_DELETE.md`, sections 3 and 4): the tombstone lines of items deleted from the backup, and a `repo.json`
that says `gcb` 2. A held or due item is not in the library and cannot be read through it; a marker above 2 is refused, and a damaged
one (`{"gcb":2.5}`) opens with one line in the library's note. A damaged tombstone deletes nothing, and the library's note says so in its own sentence. Share links
do not read the index: an item in a link works until its objects are erased, then says it is no longer in the storage (section 8).

It only reads. It never writes to the bucket, and it keeps no secret anywhere but in memory: no storage of any kind, no cookie,
nothing in the URL. Keys are WebCrypto keys that cannot be read back; the raw bytes they came from are zeroed as soon as they are
imported, and `close()` drops the keys. The typed code and the application key are strings, which cannot be wiped.

## Using it

```js
import { openLibrary } from './lib/library.js';

const lib = await openLibrary({ endpoint, region, bucket, prefix, keyId, secret, code });
lib.entries;                       // one row per live file (deleted ones left out), newest taken first, each with `older` copies
lib.damage;                        // what could not be read, counted: unreadable, gaps, badLines (damagedTombstones among them), newer, strays, cut, marker ...
const jpeg = await lib.thumbnail(lib.entries[0].id);
const file = await lib.original(lib.entries[0]);   // reads and checks the metadata block
const part = await file.readRange(offset, length); // one ranged GET of whole chunks
lib.close();
```

`secret` is the bucket's application key; `code` is the recovery code as typed (or what `parseCode` gave). Every failure is a
`ViewerError` whose `why` the screens turn into words (`errors.js` lists them). The bucket needs a CORS rule for the page's
origin (`docs/CLOUD_BACKUP.md`, the top of the file).

## Modules (`lib/`)

| Module | What it does |
|---|---|
| `errors.js` | `ViewerError` and its `why` words |
| `bytes.js` | UTF-8, concatenation, equality |
| `hex.js` | lower-case hex |
| `b64.js` | base64url without padding |
| `hkdf.js` | HKDF-SHA256 over WebCrypto (`importIkm` zeroes the bytes it is given) |
| `text.js` | strict UTF-8, lines that end at `\n` only |
| `json.js` | strict JSON: a key twice, nesting past 16 and lenient forms refused, whole numbers kept apart from `3.0` |
| `entry.js` | an index line as an entry, a tombstone, a newer line or damage (a damaged tombstone told apart; types never coerced), a metadata block as an entry, a segment and its first line |
| `merge.js` | the merge by id of version 1 and the view of format 2 at a clock (live, held and due, each deleted id with the entry it shows; a tie goes to the entry), replaced segments, the counts, whether a line raises the marker, the rows of live items with their older copies |
| `container.js` | headers, lengths, nonces, keys, chunks, the metadata block, small objects, ranged reads of originals |
| `code.js` | the recovery code: forgiving typing, its checksum, a Vault code told apart |
| `repo.js` | `repo.json` read as accepted (1 or 2), newer (above 2, in any spelling: refused) or damaged (a warning), the key object `k`, the informational check |
| `prefix.js` | the folder prefix rule (and `s`, reserved for sharing) |
| `http.js` | a body read to a cap, a status as a `ViewerError` |
| `ranged.js` | a ranged GET that must be a `206` with exactly the `Content-Range` asked |
| `uri.js` | how a path and a query are written in a signed address (the pin and the signed client both use it) |
| `sigv4.js` | AWS Signature V4, header form, the real payload hash |
| `xml.js` | a ListObjectsV2 page, read tolerantly and in linear time |
| `names.js` | a bucket's host, name and region as typed, read as the app reads them |
| `s3.js` | the signed bucket client: list, get to a cap, a Reader of one object |
| `segname.js` | the bytes a segment's or a share's name binds into its key |
| `index.js` | the listing of `x/` (bounded), the segments fetched and opened, the merge |
| `library.js` | `openLibrary`: the owner's read path |
| `link.js` | a share link's fragment (`#1.S.id.address`, `#2.S.id`), read exactly |
| `presigned.js` | a Reader over presigned addresses: ranged reads, renewal near the end of an address |
| `config.js` | `viewer-config.json` (`host`, `bucket`, `prefix`): the one bucket this viewer opens links for; fails closed |
| `pin.js` | the pin: an address is used only when it is the pinned bucket's own address of the right object |
| `types.js` | the type allow-list (imports nothing: the worker has it too) |
| `manifest.js` | a share manifest (kind 5): opened with `S`, strict (a field that is JSON null is damage, as on the phone; a title is read at any length, as the phone's reader does; a date that cannot be shown is "not known") |
| `service.js` | the share service's public calls (tier 2): the manifest's address and the items' addresses |
| `share.js` | `openShare`: a link to thumbnails and originals, with no key leaving the module |
| `dates.js` | a date as a page can show it: one a JavaScript date cannot hold (nanoseconds, before 1970) is "not known", never a failure |
| `signals.js` | a request's time limit and its cancellation (a cancelled read stops fetching and decrypting) |
| `stream.js` | what the service worker answers `/_m/` with: ranges, one-chunk reads (at most two ahead, cancelled when the request is dropped), the locked headers, a download that errors on failure |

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

## Seams for later

- **A Reader** is `{ size, readRange(offset, length) }`. `container.js` reads originals through it only: `s3.js` makes the signed
  one, and a pre-signed URL reader (share mode) only has to give the same two members; `size` must be the length the authenticated
  data implies, never a server's `Content-Length`.
- **`decryptRange(reader, { key, header, id32, size }, a, b)`** takes the object's key, header, id and authenticated content size as
  arguments. The library learns them from the metadata block (`openOriginal`, which needs the master key); share mode passes a
  manifest's `K_o` (through `importObjectKey`) and its size, and never reads the block. `contentReader` wraps the same arguments as a
  Reader of the content, with `readAll`. `openSmallWith(key, ...)` opens a thumbnail with a manifest's `K_t`.
- **Kind 5** (a share manifest) is one line in `container.js`'s kind table (`5: 16`).

## Tests

```
node --test 'web/test/*.test.mjs'
```

Node 24, nothing to install. The known answers are the repository's `vectors/`, made by the app's own Kotlin code, which
fails when they drift; its README says how each file is used and how to make them again after a deliberate format change. `seal.mjs` writes
hostile objects with `node:crypto`, independently of `lib/`, and `fake-s3.mjs` is an in-process bucket that checks the Signature V4
of every request on its own and can ignore `Range`, give a wrong total, answer another status or refuse.
