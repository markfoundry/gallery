# Web viewer and share links (design, version 1)

Written 29 Dec 2026 (branch `feat/share`). This is the spec the work is built to. It extends the cloud backup of `FORMAT.md`
(read its sections 1 to 5, and section 13 of the app's `docs/CLOUD_BACKUP.md`, first); **the on-bucket format of version 1 does not change**, except that one new object kind and one
new reserved folder name are added (section 3). Nothing here has run against a real bucket, a real browser on a real phone, or a real AWS
account; section 11 says what only those can confirm.

Owner decisions (final): links can expire after **1 hour, 8 hours, 1 day, 7 days or a custom time**, and with the optional service also
after longer times, never, or be revoked at once; the owner will host **one CloudFront site and a very small AWS backend** if needed, at
the lowest cost; no Redis; everything stays **end to end encrypted** (the host and the service never get a key).

## 1. Goals and non-goals

Goals
1. **See the library from any browser** (an iPhone, a laptop, a friend's computer) by typing the recovery code, with nothing installed.
2. **Share a link to chosen items** (photos and videos, one or many) that opens in any browser with no account, with the owner choosing
   how long it works.
3. Keep the promise of the format: **the provider, the host and the service cannot read a photo, a name or a date.** Only a person who holds
   the link (for a share) or the recovery code (for the library) can.
4. Cost close to zero for one person's use.

Non-goals (version 1): a native iOS or desktop app (the browser covers them), accounts or several owners, albums stored in the bucket (a
share is a selection; "a folder" is a way to select), uploading, deleting or any other write from the browser, search in the browser,
stopping a recipient from saving what they can see (no copy protection exists for a viewer), creating links from the browser (the phone does it).

## 2. The pieces

```
 phone (the app)                      owner's AWS (optional, small)              recipient's browser
 ---------------                      -----------------------------              -------------------
 reads headers, derives keys
 writes s/<id> (sealed manifest) ---> B2 bucket (S3 API, private)
 makes the link                                  ^   ^
 [service] PUT /api/shares/<id> ---> CloudFront -+   |                          opens  https://viewer/#...
                                       |  /api/* -> Lambda + DynamoDB            fragment stays in the browser
                                       |  /*     -> S3 (the static viewer) ---->  viewer JS (no dependencies)
                                       '-- never sees a key or a photo           fetches ciphertext from B2
                                                                                 decrypts in the page
```

- **The viewer** (`web/viewer/`): static files, plain ES modules, no dependencies, no build step. Two entry points: `/` opens a share
  link; `/library.html` is the owner's library (one file at the top, so no folder rewrite is needed) (sign-in with endpoint, bucket, a read-only key and the recovery code). It can be hosted anywhere
  that serves static files over https; the owner's choice is the CloudFront site below.
- **The share service** (`service/`, optional): one Lambda, one DynamoDB table, behind the same CloudFront domain at `/api/*`. It gives
  a link a server-side expiry (any length), revocation, and short-lived presigned URLs. Without it, links still work (tier 1).
- **The phone** makes every link. Only the phone holds the master key `M`, so only it can make a key for one item.

**Two tiers of a link**

| | Tier 1: no service | Tier 2: with the service |
|---|---|---|
| Expiry | 1 minute to 7 days, enforced by the bucket provider (the signature expires) | any time up to 10 years, or never, enforced by the service to the second |
| Cancel early | **no** (a presigned URL cannot be cancelled; rotating the application key kills every link and stops the backup, so the app does not offer it) | **yes**, at once for every new request |
| What the host learns | page loads, times and IP addresses only (it serves files) | the same, plus the share id, the object ids of the share and when they are fetched |
| Link length | about 700 characters | about 112 characters |
| Needs | a viewer address (any static host) | the deployed stack and its owner token |

## 3. What a share reveals, and the one format addition

Every object has **its own key** (`FORMAT.md` section 2): `K = HKDF-SHA256(ikm = M, salt = the object's header salt, info = "gcb1/obj" || kind || id)`.
HKDF is one way, so **giving someone `K` of one object lets them open that object and nothing else** (not `M`, not another object, not the index).
A share therefore reveals exactly the keys of the items chosen, with no re-encryption and no upload of a second copy of a photo.

- The phone reads the 24-byte header of `o/<id>` (and of `t/<id>`) with a ranged read to get the salt, then derives `K_o` (kind 1) and `K_t` (kind 2).
  The viewer does not need the metadata block's key: the manifest (below) already carries the name, type and size, authenticated by the phone,
  and the viewer skips the block (2064 bytes) and checks that the object's length is `24 + 2064 + s + 16 * n`.
- **The share manifest** is a new object, **kind 5**, at `s/<shareId>` (`shareId` = 16 random bytes, 32 lower-case hex characters). Same container
  as a segment: chunk exponent 16 (64 KiB), `id32` = the 16 bytes of the name then 16 zero bytes, AAD `"gcb1" || header || id32`. **Its key is not made from `M`**:
  `K_s = HKDF-SHA256(ikm = S, salt = the header salt, info = "gcb1/obj" || 0x05 || id32)` where **`S` is 32 fresh random bytes that live only in the link**
  (its fragment) and in the phone's sealed list of links. A reader accepts kind 5 only with exponent 16 and only for a name `s/<32 hex>`.
- **The manifest's plaintext** is one strict JSON object (the strict rules of section 5 of `FORMAT.md` apply: no duplicate keys, nesting at most 16, strict UTF-8,
  no BOM), at most 8 MiB:

```
{"sv":1,"c":<created ms>,"e":<expiry ms, 0 for none>,"title":"<optional title>",
 "i":[{"id":"<64 hex>","n":"IMG_1.jpg","m":"image/jpeg","s":1234567,"w":4000,"h":3000,"dt":<date taken ms, 0 none>,
       "k":"<base64url K_o>","tk":"<base64url K_t, absent when there is no thumbnail>",
       "u":{"o":"<presigned url of o/id>","th":"<presigned url of t/id>"}}]}
```

  `u` is present in tier 1 only (tier 2 asks the service for URLs). **The letters are not the index's** (`d` is a folder there, `t` a date): the manifest holds exactly these keys, never a folder, never `p`, and a test says so. `n` is the file name as the phone knows it: **a link gives whoever opens it the original files, with their names, dates and, for a photo or a video that holds one, the place it was taken**
  (the sheet says so). `sv` above 1 is refused with "this link was made by a newer version". At most **500 items** a link. Required: `sv`, `c`, `e`, `i` and, per item, `id`, `n`, `s`, `k`;
  the rest may be left out. **A field that is `null` is not a field left out: it is damage**, whichever field it is (`"title":null`, `"tk":null`, `"u":null`, `"th":null`),
  in the phone's reader and in the viewer's, so the two never read one text two ways. The writer never writes a `null`.
- **The reserved name.** `s` joins `o`, `t`, `x`, `k`, `repo.json` as a name a folder prefix may not contain at any depth (a repository in `phone/s/` would put
  its shares where the one of `phone/` lists them). `FORMAT.md` section 1 and the prefix rule are updated with the code; a saved folder that has one is
  refused when loaded, as for the others ("Set up this bucket again"). The phone of release 16 has a cloud library on a real bucket, so **its saved folder must be checked for a part named exactly `s` before release 17** (for example `phone/s/`); none is known. `s/` objects are never listed by a reader of version 1 and
  are not strays of `o/`, `t/` or `x/`.
- **Manifests are never deleted by the app** (version 1 never deletes from a bucket, and B2 keeps versions anyway). Each is a few kilobytes. The README of the
  service says how to set a bucket lifecycle rule on `s/` if the owner wants them gone.

**The link.** `S` and the ids are in the **fragment**, which a browser never sends to any server and never puts in a `Referer`:

- tier 1: `https://<viewer>/#1.<base64url S>.<shareId>.<base64url of the presigned URL of s/<shareId>>`
- tier 2: `https://<viewer>/#2.<base64url S>.<shareId>`

The viewer checks that a tier 1 URL is https, that its **host, bucket and folder prefix are the ones in the viewer's own `viewer-config.json`** (the keys `host`, `bucket` and `prefix`) (written by the deploy; a link for any other bucket is refused, because anyone can seal a manifest in their own bucket and send a link to this viewer), that its path ends with `s/<shareId>`, and that every item URL is `<prefix>o/<id>` or `<prefix>t/<id>` of that item's own id. Item types (`m`) are limited to the image and video types the app writes (JPEG, PNG, WebP, HEIC, HEIF, AVIF, GIF, MP4, QuickTime, WebM, Matroska, 3GPP); anything else is offered as a download only. **Anyone with the whole link can open the shared items** (and forward it): the
sheet and the links page say so. A link in a browser's history or sync carries its keys, as with every system of this kind; a viewer page sets `Referrer-Policy: no-referrer`.

## 4. Presigned URLs, expiry and the bucket's limits

- **Query signing** (AWS Signature V4 for S3, "presigned URL"): the query fields `X-Amz-Algorithm` (`AWS4-HMAC-SHA256`), `X-Amz-Credential` (the key id, the date, the region, `s3`, `aws4_request`), `X-Amz-Date`,
  `X-Amz-Expires` (seconds), `X-Amz-SignedHeaders` (`host`) and `X-Amz-Signature`; payload `UNSIGNED-PAYLOAD`; path style like every request of the app. `Range` is **not** a signed header, so
  a presigned URL answers ranged reads. The phone signs locally: **making a tier 1 link makes no request to anyone except the bucket** (header reads, the manifest `PUT`).
  Known-answer tests: the AWS documentation's presigned example (virtual-host form, so reproduced through the lower-level `SigV4.presignPath`) and a path-style B2-shaped vector computed independently with Python's `hmac` (the app's `docs/CLOUD_BACKUP.md` section 13.12).
- **Tier 1 expiry** is `X-Amz-Expires` = the chosen time, from 60 seconds to 604,800 (7 days, the S3 maximum; B2's limit is **not confirmed**, section 11). The manifest URL and every
  item URL carry the same moment, so a link stops at once as a whole. The app uses the phone's clock exactly as the backup does (a clock an hour off is already refused).
- **Tier 2 expiry** is the service's: `exp` is checked against the service's clock on every request, and the URLs it hands out live **10 minutes at most** (less when the share ends sooner).
  A revoked share gives nothing new; a URL handed out a moment ago works until its ten minutes end.
- **What a presigned URL reveals** to the recipient: the bucket host and name, the folder prefix, the object name (random hex) and **the key id** in `X-Amz-Credential`. Not the application key.
  The sheet of the first link says so. A key that is deleted or expired at the provider ends every link signed by it.
- **A URL ending mid-use.** A download that started before its URL ended may finish (S3 documents this). The viewer renews a URL from its own `X-Amz-Date` and `X-Amz-Expires` before the end, and treats a network error near that time as an expiry, because B2 may send no CORS headers on an error answer (unconfirmed).
- **Provider egress.** Reads come from the bucket to the recipient directly. B2 allows free downloads up to 3 times what is stored in a month (a soft cost: $0.01 a GB above it).

## 5. The viewer

**Files** (`web/viewer/`): `index.html` (share), `library.html`, `viewer-config.json` (`host`, `bucket` and `prefix` of the owner's bucket, written by the deploy), `sw.js`, `app/` (screens), `lib/` (the reader, no DOM, runs in Node tests and in the page), `assets/` (one stylesheet,
icons, the Persimmon `#CC4A1E` accent, light and dark by `prefers-color-scheme`). No third-party script, font, stylesheet or image, no analytics, no `eval`, no `innerHTML`.

**Share mode** (`/`): read the fragment; tier 1: fetch the manifest URL; tier 2: `GET /api/shares/<id>` then the manifest URL it returns. Open kind 5 with `S`. Show a grid of the thumbnails
(`t/<id>` opened with `tk`), the file names, a count, and when the link ends (from `e`); a gone link says one calm sentence ("This link has ended or was cancelled") and nothing more.
Tap an item: photos open the original (the thumbnail first, then the original replaces it; a format the browser cannot show, such as a HEIC original outside Safari, stays on the thumbnail and offers
the download); videos play with seeking; every item has a Download button that keeps the original name. A tier 2 viewer asks `POST /api/shares/<id>/urls` for the URLs of the items it is about to
show (at most 60 keys a call, thumbnails a page at a time) and again when a URL ends.

**Library mode** (`/library.html`): a form for endpoint, region, bucket, folder prefix, key id, application key (the page recommends a **read-only key restricted to the bucket**, and says how to make one),
and the recovery code. It signs requests itself (SigV4 header form over WebCrypto), lists `x/`, reads the segments, merges as the app does, and shows the library newest first with month headers, a
virtual list, thumbnails loaded as they scroll (six at a time), the viewer of share mode, and the private flag honoured (items from private folders are blurred until tapped for that visit).
**Secrets stay in memory of the page**: nothing is written to `localStorage`, `sessionStorage`, IndexedDB, a cookie or the URL; closing the tab forgets them; a "Lock" button wipes them (best effort: `fill(0)`).

**Streaming and download without holding a file in memory**: an original is read in whole chunks (1 MiB each, one ranged `GET` for a run of them). A `<video>` is given a same-origin URL `/_m/<token>`;
`sw.js` answers its range requests by asking the page, over a `MessageChannel`, for the plaintext bytes of that range, and replies `206` with `Content-Range`, `Accept-Ranges` and the type from the manifest.
**The service worker never sees a key**: the page fetches, decrypts and hands over bytes (a worker can be stopped at any time and must hold nothing). A download is the same path with
`Content-Disposition: attachment`, so a 3 GB video never sits in memory. Where a service worker is not available, a photo or a video of up to 200 MB is decrypted into a `Blob`, and a bigger one says
it needs a browser that can do it.

**What the worker must do to work in real browsers.** `skipWaiting()` and `clients.claim()`, and the page waits for a controller before it sets a `src` (a first visit, which every recipient has, is otherwise not controlled and the request goes to CloudFront and fails); when `/_m/` fails anyway (a hard reload bypasses the worker) the page falls back to the `Blob` path. A keep-alive message every 20 seconds while a stream is open (browsers stop idle workers, about 30 seconds in Firefox and 5 minutes in Chrome, per a third-party library's notes). Requests are routed by token across `clients.matchAll()` (a download navigation has no client id of the page that holds the keys). A video answers a bounded window with `Content-Range` and a `Content-Length` of that window (Safari probes `bytes=0-1`, Chrome asks `bytes=0-`). A download that fails after it started calls `controller.error()`, never `close()`, and sets `Content-Length`, so a cut file shows as failed, not as complete. **Every `/_m/` response** carries `Content-Security-Policy: default-src 'none'; sandbox`, `X-Content-Type-Options: nosniff` and a type from the allow-list only (anything else is `attachment`); the worker never answers from Cache Storage; file names go into `Content-Disposition` as RFC 6266 `filename*`, with CR and LF refused. A tab in the background on an iPhone stops feeding the worker, so playback and downloads pause there (unconfirmed). Chat apps' in-app browsers may lack workers: the page then uses the `Blob` path, and a video that cannot play offers Download. After the fragment is read, `history.replaceState` removes it from the address bar (whether history already kept it is unconfirmed).

**Integrity rules the reader keeps** (the same as the app's, `FORMAT.md` section 4): only the headers a kind may have; the chunk size never taken from an object; a ranged read must be a `206` whose
`Content-Range` is exactly what was asked, with exactly that many bytes (a `200` is an error); the content size comes from authenticated data (the metadata block in the library, the manifest in a share),
never from `Content-Length`; a truncated, reordered or swapped chunk fails its tag; nothing unauthenticated is ever displayed.

**Page security** (set as response headers by the CloudFront policy, and repeated as a `<meta>` where a header cannot be): `Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self';
img-src 'self' blob: data:; media-src 'self' blob:; connect-src 'self' https://<bucket host>; worker-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'`, `Referrer-Policy: no-referrer`,
`X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Permissions-Policy` with camera, microphone and geolocation off, `Strict-Transport-Security`, `X-Robots-Tag: noindex`,
`Cross-Origin-Opener-Policy: same-origin`. `connect-src` names the owner's bucket host (a parameter of the stack). On a provider host shared by every customer it limits the host, not the bucket, so what protects the page is the pinned bucket, the type allow-list and the locked `/_m/` response above, not the CSP alone.

**Bucket CORS (once, by the owner).** A browser may read the bucket only if the bucket allows it: `GET` and `HEAD` from the viewer's origin, request headers `authorization`, `x-amz-date`,
`x-amz-content-sha256`, `range`, exposed headers `Content-Range`, `Content-Length`, `ETag`; on B2 the rule is made through the S3 `PutBucketCors` call, which Backblaze documents (the native rule names `s3_get` and `s3_head` and whether the rule also covers `ListObjectsV2` are unconfirmed, section 11). The service README has the XML.
If B2's CORS cannot be made to work for presigned reads, the fallback is **a CloudFront behaviour that forwards the same path and query to the B2 host** (same origin, no CORS, the presigned
signature still verifies because the origin request carries the B2 host); this is **not built** and is the first thing to try if a real bucket refuses CORS (section 11).

## 6. The share service (tier 2)

An optional stack in the owner's **own, personal AWS account** (never an employer's: the deploy script refuses to run without an explicit profile and makes the owner type the account id back).
One CloudFormation template (`service/template.yaml`, region `ap-south-1`):

- a private S3 bucket for the viewer files (origin access control) and one CloudFront distribution on its own `*.cloudfront.net` name, with `DefaultRootObject: index.html` (a custom domain is a later step);
- **two Lambda functions** (Node 24, 128 MB, 10 s), each behind its own function URL and guarded by a secret origin header: a **public** one (`/api/shares/*`: reads the table, mints URLs) and an **owner** one
  (`/api/owner/*`: ping, create, cancel, cancel all). They are separate so that the public function **cannot write** the table and so that the owner function can have capacity of its own: **reserving concurrency for the owner function** (a template parameter, empty by default, like the public one's) is what keeps Cancel working in a flood, where the account's quota allows it (AWS leaves 100 unreserved); without a reservation both share the account pool;
- reserved concurrency on the public function is a **template parameter, empty by default** (AWS leaves 100 unreserved, and a new account's quota can be too small for any reservation);
- one on-demand DynamoDB table with a TTL attribute; SSM SecureString parameters for a **read-only B2 key** (restricted to the bucket and to the folder prefix) and for the SHA-256 of the owner token;
- the origin secret is a `NoEcho` stack parameter that the deploy script generates; it is put in the distribution's origin header and in both functions' environment (anyone who can read either configuration can read it; it
  guards little, since a caller who goes around CloudFront gains nothing that going through it does not give);
- an optional budget alarm (it sends an email and stops nothing).

**No Redis, no VPC, no containers**: a table with TTL does what a cache would, at no cost. **Static files** are all served `no-cache` (revalidated with an ETag, cheap for files this small): there is no build step and so
no hashed names, and a deploy must never mix old modules with new pages or leave a returning visitor on an old stylesheet. Only an allow-list of files is uploaded (never `dev/`, tests or notes).

**API** (final, version 2 after the review; the service and the app are built to it). Base `/api`, JSON, every answer `Cache-Control: no-store`. Owner calls carry **`X-Gallery-Owner: <token>`** (256 random bits, only its SHA-256
is stored, compared in constant time); the `Authorization` header is not used, because CloudFront may strip it on a `GET`.

| Call | Who | Result |
|---|---|---|
| `GET /api/owner/ping` | owner | `200 {"ok":true,"v":2}`; the app's "Test connection" |
| `PUT /api/owner/shares/{id}` body `{"exp":ms or 0,"keys":[...]}` | owner | `201`; `409` if the id exists; `503 {"error":"retry"}` when the owner function's clock is at or behind the last cancel-all (the app retries with a **new** id and `S`); `400` otherwise. `keys`: 1 to 1001 of `s/<32 hex>`, `o/<64 hex>`, `t/<64 hex>` (relative to the folder prefix), including `s/<id>`; `exp` 0 or at least now + 60 s and at most now + 10 years |
| `DELETE /api/owner/shares/{id}` | owner | `204`, idempotent, revokes at once |
| `DELETE /api/owner/shares` | owner | `204`: cancels **every** share made before now (the table keeps one `revokedBefore` time, no scan); the way out after a lost phone or a reset |
| `GET /api/shares/{id}` | public | `200 {"exp":ms,"manifest":"<presigned url of s/id>"}` while live; otherwise `404 {"error":"gone"}`: **the same answer for unknown, revoked and expired** |
| `POST /api/shares/{id}/urls` body `{"keys":[...]}` | public | up to 60 keys, all of them registered by that share, else `404`; `200 {"urls":{key:url},"ttl":s}` |

Rules: ids and keys are matched by exact patterns; errors never echo input; **nothing identifying is logged** (a route name, a status and a duration only); a share is gone the moment `exp` passes or `revokedBefore` passes its
creation (DynamoDB's TTL, which can lag by days, only cleans up); a body over 256 KB is refused. IAM per function: the public one reads that table and the two B2 parameters; the owner one reads and writes that table and reads the token hash.
**What the service holds:** share ids, the object ids a share lists, expiry, revoked flag, creation time, and a read-only B2 key (which can read **every object under the prefix**, `k` and `x/` included, as ciphertext). **What it never holds:**
`S`, a decryption key, a photo, a name, a date, the recovery code. **What it learns:** when a share is made and opened, the IP addresses of viewers (CloudFront and Lambda see them), and which object ids are fetched.

**Cost** (numbers from memory or from AWS pages read on 29 Dec; check them on the day): the stack uses pay-as-you-go CloudFront with its always-free allowance (about 1 TB out and 10 million requests a month); the flat-rate Free plan is not
used because it cannot set the response headers of section 5. A viewer is under 200 KB a visit and **photos and videos come from the bucket, not through CloudFront**, so use stays inside the allowance. Lambda, DynamoDB on demand, S3 and SSM are
pennies or free at one person's use. **About nothing a month without abuse. A flood is billed per request, the budget email is the only signal, and `teardown.sh` is the stop.** The README also recommends a **daily download cap** on the B2 account
(a leaked link's egress is otherwise bounded only by the provider; a cap that is hit also stops the owner's own cloud library).

## 7. On the phone

- **Where.** Cloud library: select items (the existing selection) and choose "Share link", or the same in an item's menu. Only items in the bucket have one. Items from private folders ask first, **with a count** ("3 of these items are from a private folder. Share them?").
- **The sheet.** Title "Share link". "Link works for": a single choice of **1 hour, 8 hours, 1 day (the default), 7 days, Custom**. Custom is a number and a unit (hours or days), at most 7 days in tier 1. With the service set up and consented,
  the sheet adds **30 days, 90 days, 1 year, No expiry**, and Custom goes to 365 days. Under the choice, one line says the exact moment it stops, in the phone's time zone ("Stops working on Thu 31 Dec at 10:30"). A second line says: **"Whoever has the link
  gets the original files, with their names and dates and, if a photo or a video holds one, the place it was taken, and can keep them."** An optional title field. Button "Create link".
- **Creating** reads the headers (six at a time; 500 items are 1,000 reads, so it shows progress), derives keys, signs, writes `s/<shareId>`, (tier 2) registers the share, and then shows the link with **Copy** (marked as sensitive on the clipboard) and **Share**
  (Android's own share sheet: the OS passes text, the app makes no connection). An item whose index entry says it has a thumbnail but whose `t/<id>` is missing is shared without a thumbnail, not refused. Failure words are plain: "The bucket could not be reached."
  A tier 2 registration that fails offers a tier 1 link of up to 7 days **and says it cannot be cancelled early**; it never falls back silently, uses a **new** share id and `S` (the failed one is wiped and a best-effort cancel is sent, since a lost answer may have registered it).
- **Your links** (Back up photos > Share links): a row per link with its kind of items ("3 photos, 1 video"), created, ends or "No expiry", state (live, ended, cancelled), **Copy link**, **Cancel link** (tier 2 only; tier 1 shows "Cannot be cancelled early, ends on ..."),
  **Remove from list** (on a tier 1 link it says the link keeps working until its end), and **Cancel all links** (tier 2). The list is a local file sealed with a key made from `M` (`HKDF(M, zero salt, "gcb1/shares")`, as the journal's key is), **stamped per destination**, and holds per link:
  the **whole link text** (so Copy gives back exactly the link that was made, whatever the viewer address is now), the service host for tier 2, the id, `S`, the tier, the times and the counts; never a file name. "Stop using this bucket" first says how many links still work.
- **Share site** (Back up photos > Share links > Share site): the viewer address (an https URL, a DNS name, no path) and, optionally, the owner token. The token is sealed like the bucket key (`CloudSecrets` style). **Consent comes first**: a new destination sheet names the exact host and says what is sent
  ("the link's id, the ids of its items and when it ends, never a file name, a decryption key or a photo"); a changed host asks again; withdrawing stops the next request; the connection goes through a new gateway in `net/` with the rules of `BucketGateway` (https, port 443, no user name, a DNS name with a dot, exact host),
  and `NetworkOnlyInNetTest` keeps passing. Then "Test connection" calls `GET /api/owner/ping` and says what it found. A tier 1 link needs the viewer address only and makes **no** request to that host.
- **Words.** UK spelling, no em dashes, the app name from `AppInfo.NAME`, nothing that says anyone is recognised. The privacy statements (Settings > Privacy, `PRIVACY.md`, README, both policies, `site/privacy.html`, `DATA-SAFETY.md`) gain one honest paragraph: what a link
  reveals and to whom (the original files, location included), what the service learns, and that a link cannot be cancelled in tier 1.
- **Later, optional:** a separate **read-only signing key** for tier 1 links, so that deleting it at the provider ends every tier 1 link without stopping the backup (and recipients see that key's id, not the backup key's). Whether B2 ends links when their key is deleted is unconfirmed.

## 8. Threat model (what a share or the viewer changes)

| Who | Can | Cannot |
|---|---|---|
| Holder of a whole link | open and save exactly the shared items, forward the link | open anything else, learn `M`, the recovery code or the key |
| Any service that carries the link (mail, chat, a keyboard that syncs its clipboard) | everything a holder can | |
| Someone who saw the link's host part only (a log, a `Referer`) | nothing: the fragment is never sent | |
| The provider (B2) | see which shared objects are read and when, and from which address | read content |
| The viewer's host (CloudFront, S3) | serve different files | read the fragment unless it serves **malicious script**. This is the one trust root of any browser viewer: the owner hosts it in their own account, the bucket is private, and the files are plain and small enough to read |
| **A stranger who seals their own manifest in their own bucket and sends a link to the owner's viewer** | try to make the viewer run their files | succeed: the viewer pins the host, bucket and folder in its own config, limits item types to images and video, and serves every `/_m/` response sandboxed with `nosniff` |
| The share service (breached) | list share ids and object ids, mint 10-minute URLs for objects of live shares with its read-only key (which reads every object under the prefix as ciphertext), refuse or cancel shares | read content, learn `S`, learn any key |
| A stolen owner token | make or cancel shares | read anything (a share is useless without `S`, and `S` never reaches the service) |
| A stolen application key | what it could already do (`FORMAT.md` section 9) | |
| A recipient who saved a file or a key | keep it for ever; **if they ever also obtain a write key, forge that one item** (keep its header, seal new chunks of the same length): the owner's library would show it as genuine, and restore catches it only where `h256` is recorded | be stopped: cancelling a link cannot unsee a photo |
| Whoever types the recovery code into the library page | read the library | be safe on a computer they do not trust: the page says so, and keeps nothing |

Abuse and cost: a leaked link can be fetched many times (egress from the provider, a soft cost with a free allowance of 3 times what is stored); AWS requests are billed per request with no cap (section 6).

## 9. Work packages

| # | What | Branch | Needs | Model |
|---|---|---|---|---|
| P0 | this document, the briefs, the review (done: `tmp/review-share-design.md`, amendments applied) | `feat/share` | | me, Opus review |
| P1 | **Share core (Kotlin)**: kind 5 in `CloudFormat`, key export for one object, `SigV4.presign`, manifest build and parse, link build and parse, the sealed local list, the reserved name `s`; test vectors for the viewer | `feat/share-core` | | Opus (running; amendments sent) |
| P2 | **Viewer core**: container, HKDF, SigV4, code, index, library read path, fake S3, fixtures made by the real Kotlin | `feat/share-viewer` | | Opus (running) |
| P3 | **Viewer screens**: share mode with every refusal below tested in JS, library mode, service worker streaming and download, the look | `feat/share-web` | P2, P1's vectors | Sonnet, designer pass by Fable |
| P4 | **Service and hosting**: two Lambdas, template, deploy and teardown scripts, README (amendments sent) | `feat/share-service` | | Sonnet (running) |
| P5 | **Share on the phone**: sheet, links page, share site settings, gateway and consent, privacy words | `feat/share-app` | P1, P4's contract | Sonnet, Opus for the gateway |
| P6 | **Parallel uploads** (#1612) | `feat/parallel-up` | | Opus (running) |
| P7 | Integration: merge, a cross-implementation rehearsal (Kotlin makes a share against its fake bucket, the node viewer opens it), Opus reviews, emulator check, release 17 | | all | |
| P8 | Duplicates by content hash (`DEDUP.md`) | `feat/dedup` | P6 merged | Opus |
| P9 | The iPhone app (`IOS_APP.md`) | `feat/ios` | | Opus (running) |

**P3 owns the viewer's JS tests** (a refusal without a test is a missing refusal): kind 5 (every header and name refusal), the manifest (exact key set with no `d` string and no `p`, caps, `sv`), the link forms, **the tier 1 host, bucket and folder pin and the item URL check**,
**the type allow-list**, the `/_m/` response headers, `decryptRange` in share mode (it takes the key, header, id and the authenticated size as arguments, not the metadata block), and the fallbacks of section 5.

**Done means:** a tier 1 and a tier 2 link made by the app (in tests, against the fake bucket and fake service) opens in the node viewer with the exact bytes; every refusal in sections 3 to 6 has a test that fails without it; the viewer runs in a real browser against a local fake S3
(**a test-only switch lets the viewer accept `http://127.0.0.1` and `localhost` only when the page itself is served from there**); the service passes its tests without any AWS call; the privacy words are updated and tested; and sections 11 and 12 say what is left for a real bucket and a real AWS account.

## 10. Numbers

Items per link 500 (tier 1 and 2; at most 1001 keys a share). Header reads six at a time. Thumbnails in the viewer six at a time. Tier 2 URL life 10 minutes, at most 60 keys a call. Manifest at most 8 MiB. Default expiry 1 day.
Tier 1 range 1 minute to 7 days; tier 2 range 2 minutes to 10 years or none (the sheet offers up to 1 year and No expiry; 1 minute would end before the service's "now + 60 s", since the end counts from the second the link is made). The tier 2 link is about 112 characters, the tier 1 link about 700.

## 11. What only a real bucket, browser and AWS account can confirm (not done here)

Items 1 and 2 (except a real browser and the native rule names) are what `tools/b2-check` checks against the owner's bucket, with `--save-link` and `--probe-link` for the deleted key; its README says how to run it.

1. **B2 presigned `GET`**: that B2 accepts `X-Amz-Expires` up to 7 days (no Backblaze page states a maximum; 7 days is S3's), answers a ranged presigned read with `206` and an exact `Content-Range`, and accepts the unsigned `Range` header; and that **deleting the signing key ends its links** (S3 documents it; B2 unconfirmed).
2. **B2 CORS for browsers**: made through the S3 `PutBucketCors` call (Backblaze documents that route). Unconfirmed: the native names `s3_get` and `s3_head`, whether a rule for `GET` also covers `ListObjectsV2` (the library page lists `x/`), whether B2 sends CORS headers on **error** answers (the viewer renews from the URL's own time and treats a network error near its end as an expiry), and `Content-Range` readable by script. The fallback is in section 5.
3. **A video seeking in Chrome, Safari (iPhone) and Firefox** through the service worker (the `bytes=0-1` probe, first visit control, the idle limit of workers, a tab in the background, **a multi-gigabyte download on current iOS Safari**, in-app browsers of chat apps, HEVC in Firefox), and **how a browser applies the CSP of a page the worker builds**.
4. **The CloudFormation stack itself**: OAC for the bucket, the root object, the two function URLs behind CloudFront with the origin header, the response headers, the Lambda concurrency quota of a new account, the IAM actions each function needs, the budget, and its real cost.
5. **`Authorization`-free owner calls**: that `X-Gallery-Owner` reaches the owner function on every method (the reason `Authorization` is not used).
6. **The service's clock and DynamoDB's TTL lag** (the exact check is the design; the cleanup is only housekeeping and can lag by days).

## 12. Open items for the owner

- A personal AWS account to deploy into (not the employer's), a B2 read-only application key restricted to the bucket and prefix, a bucket CORS rule (the README has the XML), a daily download cap on the B2 account.
- A share cannot strip the location of a photo or a video without re-encrypting it, so it hands over the original and the sheet says so. A "strip location" option would need a second, re-encoded copy: not planned.
- A separate read-only signing key for tier 1 links (section 7, later).
- Whether to use a custom domain later (the default `*.cloudfront.net` name is used until then).
- Accounts for other people are not planned; say so if that changes (accounts need a different service).
