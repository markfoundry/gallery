# The format in JavaScript (`lib/`)

A reader of a sealed bucket (`spec/FORMAT.md`, sections 1 to 5) and of share links (`spec/WEB_SHARING.md`), written as plain ES
modules with no dependency and no build step. It parses, decrypts and signs: the index, the share link and manifest, presigned
reads. No file here touches the DOM, so it runs in a page, in a service worker and under node. It reads format 2 too
(`spec/CLOUD_DELETE.md`, sections 3 and 4). It only reads: it never writes to a bucket, and it keeps no secret anywhere but in
memory. Keys are WebCrypto keys that cannot be read back; the raw bytes they came from are zeroed as soon as they are imported,
and `close()` drops the keys. The typed code and the application key are strings, which cannot be wiped.

A host's web viewer serves this folder as its `lib/` (the gallery app links `web/viewer/lib` to it).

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
origin (`spec/FORMAT.md`, the top of the file).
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
node --test 'js/test/*.test.mjs'
```

Node 24, nothing to install. The known answers are the package's `vectors/`, made by its own Kotlin code, which fails when they
drift; their README says how each file is used and how to make them again after a deliberate format change. `test/helpers/seal.mjs`
writes hostile objects with `node:crypto`, independently of `lib/`, and `test/helpers/fake-s3.mjs` is an in-process bucket that
checks the Signature V4 of every request on its own and can ignore `Range`, give a wrong total, answer another status or refuse.
