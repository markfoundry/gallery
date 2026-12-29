# Web viewer and share links (design, version 1)

Written 29 Dec 2026 (branch `feat/share`). This is the spec the work is built to. It extends the cloud backup of `CLOUD_BACKUP.md`
(read its sections 1 to 5 and 13 first); **the on-bucket format of version 1 does not change**, except that one new object kind and one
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
  link; `/library/` is the owner's library (sign-in with endpoint, bucket, a read-only key and the recovery code). It can be hosted anywhere
  that serves static files over https; the owner's choice is the CloudFront site below.
- **The share service** (`web/service/`, optional): one Lambda, one DynamoDB table, behind the same CloudFront domain at `/api/*`. It gives
  a link a server-side expiry (any length), revocation, and short-lived presigned URLs. Without it, links still work (tier 1).
- **The phone** makes every link. Only the phone holds the master key `M`, so only it can make a key for one item.

**Two tiers of a link**

| | Tier 1: no service | Tier 2: with the service |
|---|---|---|
| Expiry | 1 minute to 7 days, enforced by the bucket provider (the signature expires) | any time up to 10 years, or never, enforced by the service to the second |
| Cancel early | **no** (a presigned URL cannot be cancelled; rotating the application key kills every link and stops the backup, so the app does not offer it) | **yes**, at once for every new request |
| What the host learns | nothing at all (the viewer host only serves files) | the share id, the object ids of the share, request times and IP addresses |
| Link length | about 700 characters | about 90 characters |
| Needs | a viewer address (any static host) | the deployed stack and its owner token |

## 3. What a share reveals, and the one format addition

Every object has **its own key** (`CLOUD_BACKUP.md` section 2): `K = HKDF-SHA256(ikm = M, salt = the object's header salt, info = "gcb1/obj" || kind || id)`.
HKDF is one way, so **giving someone `K` of one object lets them open that object and nothing else** (not `M`, not another object, not the index).
A share therefore reveals exactly the keys of the items chosen, with no re-encryption and no upload of a second copy of a photo.

- The phone reads the 24-byte header of `o/<id>` (and of `t/<id>`) with a ranged read to get the salt, then derives `K_o` (kind 1) and `K_t` (kind 2).
  The viewer does not need the metadata block's key: the manifest (below) already carries the name, type and size, authenticated by the phone,
  and the viewer skips the block (2064 bytes) and checks that the object's length is `24 + 2064 + s + 16 * n`.
- **The share manifest** is a new object, **kind 5**, at `s/<shareId>` (`shareId` = 16 random bytes, 32 lower-case hex characters). Same container
  as a segment: chunk exponent 16 (64 KiB), `id32` = the 16 bytes of the name then 16 zero bytes, AAD `"gcb1" || header || id32`. **Its key is not made from `M`**:
  `K_s = HKDF-SHA256(ikm = S, salt = the header salt, info = "gcb1/obj" || 0x05 || id32)` where **`S` is 32 fresh random bytes that live only in the link**
  (its fragment) and in the phone's sealed list of links. A reader accepts kind 5 only with exponent 16 and only for a name `s/<32 hex>`.
- **The manifest's plaintext** is one strict JSON object (the strict rules of section 5 of `CLOUD_BACKUP.md` apply: no duplicate keys, nesting at most 16, strict UTF-8,
  no BOM), at most 8 MiB:

```
{"sv":1,"c":<created ms>,"e":<expiry ms, 0 for none>,"t":"<optional title>",
 "i":[{"id":"<64 hex>","n":"IMG_1.jpg","m":"image/jpeg","s":1234567,"w":4000,"h":3000,"d":<date taken ms, 0 none>,
       "k":"<base64url K_o>","tk":"<base64url K_t, absent when there is no thumbnail>",
       "u":{"o":"<presigned url of o/id>","t":"<presigned url of t/id>"}}]}
```

  `u` is present in tier 1 only (tier 2 asks the service for URLs). `n` is the file name as the phone knows it: **a link shows names to whoever opens it**
  (the sheet says so). `sv` above 1 is refused with "this link was made by a newer version". At most **500 items** a link.
- **The reserved name.** `s` joins `o`, `t`, `x`, `k`, `repo.json` as a name a folder prefix may not contain at any depth (a repository in `phone/s/` would put
  its shares where the one of `phone/` lists them). `CLOUD_BACKUP.md` section 1 and the prefix rule are updated with the code; a saved folder that has one is
  refused when loaded, as for the others (no real bucket exists yet, so no saved name is hit). `s/` objects are never listed by a reader of version 1 and
  are not strays of `o/`, `t/` or `x/`.
- **Manifests are never deleted by the app** (version 1 never deletes from a bucket, and B2 keeps versions anyway). Each is a few kilobytes. The README of the
  service says how to set a bucket lifecycle rule on `s/` if the owner wants them gone.

**The link.** `S` and the ids are in the **fragment**, which a browser never sends to any server and never puts in a `Referer`:

- tier 1: `https://<viewer>/#1.<base64url S>.<shareId>.<base64url of the presigned URL of s/<shareId>>`
- tier 2: `https://<viewer>/#2.<base64url S>.<shareId>`

The viewer checks that a tier 1 URL's path ends with `s/<shareId>` and that its scheme is https. **Anyone with the whole link can open the shared items** (and forward it): the
sheet and the links page say so. A link in a browser's history or sync carries its keys, as with every system of this kind; a viewer page sets `Referrer-Policy: no-referrer`.

## 4. Presigned URLs, expiry and the bucket's limits

- **Query signing** (AWS Signature V4 for S3, "presigned URL"): the query fields `X-Amz-Algorithm` (`AWS4-HMAC-SHA256`), `X-Amz-Credential` (the key id, the date, the region, `s3`, `aws4_request`), `X-Amz-Date`,
  `X-Amz-Expires` (seconds), `X-Amz-SignedHeaders` (`host`) and `X-Amz-Signature`; payload `UNSIGNED-PAYLOAD`; path style like every request of the app. `Range` is **not** a signed header, so
  a presigned URL answers ranged reads. The phone signs locally: **making a tier 1 link makes no request to anyone except the bucket** (header reads, the manifest `PUT`).
  Known-answer tests: the AWS documentation's presigned example and a path-style B2-shaped vector computed independently.
- **Tier 1 expiry** is `X-Amz-Expires` = the chosen time, from 60 seconds to 604,800 (7 days, the S3 maximum; B2's limit is **not confirmed**, section 11). The manifest URL and every
  item URL carry the same moment, so a link stops at once as a whole. The app uses the phone's clock exactly as the backup does (a clock an hour off is already refused).
- **Tier 2 expiry** is the service's: `exp` is checked against the service's clock on every request, and the URLs it hands out live **10 minutes at most** (less when the share ends sooner).
  A revoked share gives nothing new; a URL handed out a moment ago works until its ten minutes end.
- **What a presigned URL reveals** to the recipient: the bucket host and name, the folder prefix, the object name (random hex) and **the key id** in `X-Amz-Credential`. Not the application key.
  The sheet of the first link says so. A key that is deleted or expired at the provider ends every link signed by it.
- **Provider egress.** Reads come from the bucket to the recipient directly. B2 allows free downloads up to 3 times what is stored in a month (a soft cost: $0.01 a GB above it).

## 5. The viewer

**Files** (`web/viewer/`): `index.html` (share), `library/index.html`, `sw.js`, `app/` (screens), `lib/` (the reader, no DOM, runs in Node tests and in the page), `assets/` (one stylesheet,
icons, the Persimmon `#CC4A1E` accent, light and dark by `prefers-color-scheme`). No third-party script, font, stylesheet or image, no analytics, no `eval`, no `innerHTML`.

**Share mode** (`/`): read the fragment; tier 1: fetch the manifest URL; tier 2: `GET /api/shares/<id>` then the manifest URL it returns. Open kind 5 with `S`. Show a grid of the thumbnails
(`t/<id>` opened with `tk`), the file names, a count, and when the link ends (from `e`); a gone link says one calm sentence ("This link has ended or was cancelled") and nothing more.
Tap an item: photos open the original (the thumbnail first, then the original replaces it; a format the browser cannot show, such as a HEIC original outside Safari, stays on the thumbnail and offers
the download); videos play with seeking; every item has a Download button that keeps the original name. A tier 2 viewer asks `POST /api/shares/<id>/urls` for the URLs of the items it is about to
show (at most 60 keys a call, thumbnails a page at a time) and again when a URL ends.

**Library mode** (`/library/`): a form for endpoint, region, bucket, folder prefix, key id, application key (the page recommends a **read-only key restricted to the bucket**, and says how to make one),
and the recovery code. It signs requests itself (SigV4 header form over WebCrypto), lists `x/`, reads the segments, merges as the app does, and shows the library newest first with month headers, a
virtual list, thumbnails loaded as they scroll (six at a time), the viewer of share mode, and the private flag honoured (items from private folders are blurred until tapped for that visit).
**Secrets stay in memory of the page**: nothing is written to `localStorage`, `sessionStorage`, IndexedDB, a cookie or the URL; closing the tab forgets them; a "Lock" button wipes them (best effort: `fill(0)`).

**Streaming and download without holding a file in memory**: an original is read in whole chunks (1 MiB each, one ranged `GET` for a run of them). A `<video>` is given a same-origin URL `/_m/<token>`;
`sw.js` answers its range requests by asking the page, over a `MessageChannel`, for the plaintext bytes of that range, and replies `206` with `Content-Range`, `Accept-Ranges` and the type from the manifest.
**The service worker never sees a key**: the page fetches, decrypts and hands over bytes (a worker can be stopped at any time and must hold nothing). A download is the same path with
`Content-Disposition: attachment`, so a 3 GB video never sits in memory. Where a service worker is not available, a photo or a video of up to 200 MB is decrypted into a `Blob`, and a bigger one says
it needs a browser that can do it.

**Integrity rules the reader keeps** (the same as the app's, `CLOUD_BACKUP.md` section 4): only the headers a kind may have; the chunk size never taken from an object; a ranged read must be a `206` whose
`Content-Range` is exactly what was asked, with exactly that many bytes (a `200` is an error); the content size comes from authenticated data (the metadata block in the library, the manifest in a share),
never from `Content-Length`; a truncated, reordered or swapped chunk fails its tag; nothing unauthenticated is ever displayed.

**Page security** (set as response headers by the CloudFront policy, and repeated as a `<meta>` where a header cannot be): `Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self';
img-src 'self' blob: data:; media-src 'self' blob:; connect-src 'self' https://<bucket host>; worker-src 'self'; base-uri 'none'; form-action 'none'; frame-ancestors 'none'`, `Referrer-Policy: no-referrer`,
`X-Content-Type-Options: nosniff`, `X-Frame-Options: DENY`, `Permissions-Policy` with camera, microphone and geolocation off, `Strict-Transport-Security`, `X-Robots-Tag: noindex`,
`Cross-Origin-Opener-Policy: same-origin`. `connect-src` names the owner's bucket host (a parameter of the stack), so even injected script could send data nowhere else.

**Bucket CORS (once, by the owner).** A browser may read the bucket only if the bucket allows it: `GET` and `HEAD` from the viewer's origin, request headers `authorization`, `x-amz-date`,
`x-amz-content-sha256`, `range`, exposed headers `Content-Range`, `Content-Length`, `ETag`; on B2 the rule must allow the S3 operations (`s3_get`, `s3_head`). The service README has the command.
If B2's CORS cannot be made to work for presigned reads, the fallback is **a CloudFront behaviour that forwards the same path and query to the B2 host** (same origin, no CORS, the presigned
signature still verifies because the origin request carries the B2 host); this is **not built** and is the first thing to try if a real bucket refuses CORS (section 11).

## 6. The share service (tier 2)

An optional stack in the owner's **own, personal AWS account** (never an employer's: the deploy script refuses to run without an explicit profile and makes the owner type the account id back).
One CloudFormation template (`web/service/template.yaml`, region `ap-south-1`): a private S3 bucket for the viewer files (origin access control), one CloudFront distribution on its own
`*.cloudfront.net` name (a custom domain is a later step), `/api/*` to a Lambda function URL guarded by a secret origin header, a response-headers policy (section 5), one Lambda (Node 22, 128 MB, 10 s,
reserved concurrency 5 as a cost and abuse guard), one on-demand DynamoDB table with a TTL attribute, SSM SecureString parameters for the three secrets (a **read-only** B2 key id and key, and the
SHA-256 of the owner token), and an optional budget alarm. **No Redis, no VPC, no containers**: a table with TTL does what a cache would, at no cost.

**API** (final; the service and the app are built to it). Base `/api`, JSON, every answer `Cache-Control: no-store`. Owner calls carry `Authorization: Bearer <token>` (256 random bits, only
its SHA-256 is stored, compared in constant time).

| Call | Who | Result |
|---|---|---|
| `GET /api/ping` | owner | `200 {"ok":true,"v":1}`; the app's "Test connection" |
| `PUT /api/shares/{id}` body `{"exp":ms or 0,"keys":[...]}` | owner | `201`; `409` if the id was ever used; `400` otherwise. `keys`: 1 to 2001 of `s/<32 hex>`, `o/<64 hex>`, `t/<64 hex>` (relative to the folder prefix), including `s/<id>`; `exp` 0 or at least now + 60 s and at most now + 10 years |
| `DELETE /api/shares/{id}` | owner | `204`, idempotent, revokes at once |
| `GET /api/shares/{id}` | public | `200 {"exp":ms,"manifest":"<presigned url of s/id>"}` while live; otherwise `404 {"error":"gone"}`: **the same answer for unknown, revoked and expired** |
| `POST /api/shares/{id}/urls` body `{"keys":[...]}` | public | up to 60 keys, all of them registered by that share, else `404`; `200 {"urls":{key:url},"ttl":s}` |

Rules: ids and keys are matched by exact patterns; errors never echo input; **nothing identifying is logged** (a route name, a status and a duration only); an item is gone the moment `exp` passes
(DynamoDB's TTL, which lags up to two days, only cleans up); a body over 256 KB is refused.
**What the service holds:** share ids, the object ids a share lists, expiry, revoked flag, creation time, and a read-only B2 key. **What it never holds:** `S`, a key, a photo, a name, a date, the recovery code.
**What it learns:** when a share is made and opened and the IP addresses of viewers (CloudFront and Lambda see them), and which object ids are fetched. It cannot open any of it.

**Cost** (all numbers from memory, to be checked on the day; the stack is sized for one person): CloudFront's always-free allowance (about 1 TB out and 10 million requests a month) is far above a viewer
of under 200 KB per visit, because **photos and videos come from the bucket, not through CloudFront**; Lambda's free 1 million requests a month; DynamoDB on demand (pennies) and 25 GB free storage; S3 for
a few hundred kilobytes; SSM standard parameters are free. Expect **about nothing a month, under 50 rupees in a busy one**. A budget alarm of 5 dollars is created when an email is given.

## 7. On the phone

- **Where.** Cloud library: select items (the existing selection) and choose "Share link", or the same in an item's menu. Only items in the bucket have one. A **private-folder item asks first**
  ("This item is from a private folder. Share it?").
- **The sheet.** Title "Share link". "Link works for": a single choice of **1 hour, 8 hours, 1 day (the default), 7 days, Custom**. Custom is a number and a unit (hours or days), at most 7 days in tier 1.
  With the service set up and consented, the sheet adds **30 days, 90 days, 1 year, No expiry**, and Custom goes to 365 days. Under the choice, one line says the exact moment it stops, in the phone's
  time zone ("Stops working on Thu 31 Dec at 10:30"). A line says that the link shows file names and lets whoever has it save the files. Button "Create link".
- **Creating** reads the headers (six at a time), derives keys, signs, writes `s/<shareId>`, (tier 2) registers the share, and then shows the link with **Copy** and **Share** (Android's own share sheet:
  the OS passes text, the app makes no connection). Failure words are plain: "The bucket could not be reached." A tier 2 registration that fails offers a tier 1 link of up to 7 days **and says it cannot be cancelled early**; it never falls back silently.
- **Your links** (Settings > Cloud backup > Share links): a row per link with its kind of items ("3 photos, 1 video"), created, ends or "No expiry", state (live, ended, cancelled), **Copy link**, and
  **Cancel link** (tier 2 only; tier 1 shows "Cannot be cancelled early, ends on ..."), and **Remove from list**. The list is a local file sealed with a key made from `M`
  (`HKDF(M, zero salt, "gcb1/shares")`, as the journal's key is) and holds, per link, the id, `S`, the tier, the times and the counts, never a file name.
- **Share site** (Settings > Cloud backup > Share links > Set up): the viewer address (an https URL, a DNS name, no path) and, optionally, the owner token. The token is sealed like the bucket key (`CloudSecrets`
  style). "Test connection" calls `/api/ping` and says what it found. **Consent:** a new destination sheet names the exact host and says what is sent ("the ids of the items you share and when the link
  ends; never a name, a key or a photo"); a changed host asks again; withdrawing stops the next request; the connection goes through a new gateway in `net/` with the rules of `BucketGateway` (https, port 443, no
  user name, a DNS name with a dot, exact host), and `NetworkOnlyInNetTest` keeps passing. A tier 1 link needs the viewer address only and makes **no** request to that host.
- **Words.** UK spelling, no em dashes, the app name from `AppInfo.NAME`, nothing that says anyone is recognised. The privacy statements (Settings > Privacy, `PRIVACY.md`, README, both policies,
  `site/privacy.html`, `DATA-SAFETY.md`) gain one honest paragraph: what a link reveals and to whom, what the service learns, and that a link cannot be cancelled in tier 1.

## 8. Threat model (what a share or the viewer changes)

| Who | Can | Cannot |
|---|---|---|
| Holder of a whole link | open and save exactly the shared items, forward the link | open anything else, learn `M`, the recovery code or the key |
| Someone who saw the link's host part only (a log, a `Referer`) | nothing: the fragment is never sent | |
| The provider (B2) | see which shared objects are read and when, and from which address | read content |
| The viewer's host (CloudFront, S3) | serve different files | read the fragment unless it serves **malicious script**. This is the one trust root of any browser viewer: the owner hosts it in their own account, the bucket is private, the CSP limits where script can send data, and the files are plain and small enough to read |
| The share service (breached) | list share ids and object ids, mint 10-minute URLs for objects of live shares with its read-only key, refuse or cancel shares | read content, learn `S`, learn any key |
| A stolen owner token | make or cancel shares | read anything (a share is useless without `S`, and `S` never reaches the service) |
| A stolen application key | what it could already do (`CLOUD_BACKUP.md` section 9) | |
| A recipient who saved a file or a key | keep it for ever | be stopped: cancelling a link cannot unsee a photo |
| Whoever types the recovery code into the library page | read the library | be safe on a computer they do not trust: the page says so, and keeps nothing |

Abuse and cost: a leaked link can be fetched many times (egress from the provider, a soft cost with a free allowance of 3 times what is stored); the Lambda's reserved concurrency and the budget alarm bound the AWS side.

## 9. Work packages

| # | What | Branch | Needs | Model |
|---|---|---|---|---|
| P0 | this document, the briefs | `feat/share` | | me |
| P1 | **Share core (Kotlin)**: kind 5 in `CloudFormat`, key export for one object, `SigV4.presign`, manifest build and parse, link build and parse, the sealed local list, the reserved name `s`; test vectors for the viewer | `feat/share-core` | P0 reviewed | Opus |
| P2 | **Viewer core**: container, HKDF, SigV4, code, index, library read path, fake S3, fixtures made by the real Kotlin | `feat/share-viewer` | | Opus (running) |
| P3 | **Viewer screens**: share mode, library mode, service worker streaming and download, the look | `feat/share-web` | P2, P1's kind 5 vectors | Sonnet, designer pass by Fable |
| P4 | **Service and hosting**: Lambda, template, deploy and teardown scripts, README | `feat/share-service` | | Sonnet (running) |
| P5 | **Share on the phone**: sheet, links page, share site settings, gateway and consent, privacy words | `feat/share-app` | P1, P4's contract | Sonnet, Opus for the gateway |
| P6 | **Parallel uploads** (#1612) | `feat/parallel-up` | | Opus (running) |
| P7 | Integration: merge, a cross-implementation rehearsal (Kotlin makes a share against its fake bucket, the node viewer opens it), Opus reviews, emulator check, release 17 | | all | |

Order: P0 (reviewed) then P1; P2, P4, P6 run now; P3 after P2 and P1's vectors; P5 after P1. Gradle jobs are limited to two at a time on this machine.

**Done means:** a tier 1 and a tier 2 link made by the app (in tests, against the fake bucket and fake service) opens in the node viewer with the exact bytes; every refusal in sections 3 to 6 has a test that fails
without it; the viewer runs in a real browser against a local fake S3 on `127.0.0.1` (seen by me, not only by node); the service passes its tests without any AWS call; the privacy words are updated and tested; and sections 11 and 12 say what is left for a real bucket and a real AWS account.

## 10. Numbers

Items per link 500 (tier 1 and 2). Header reads six at a time. Thumbnails in the viewer six at a time. Tier 2 URL life 10 minutes, at most 60 keys a call. Manifest at most 8 MiB. Default expiry 1 day.
Tier 1 range 1 minute to 7 days; tier 2 range 1 minute to 10 years or none (the sheet offers up to 1 year and No expiry). Lambda concurrency 5.

## 11. What only a real bucket, browser and AWS account can confirm (not done here)

1. **B2 presigned `GET`**: that B2 accepts `X-Amz-Expires` up to 7 days, answers a ranged presigned read with `206` and an exact `Content-Range`, and ignores the unsigned `Range` header's absence from the signature.
2. **B2 CORS for browsers**: that a rule with `s3_get` and `s3_head` makes a cross-origin ranged read work with `Content-Range` readable by script. The fallback is in section 5.
3. **A video seeking in Chrome, Safari (iPhone) and Firefox** through the service worker, including Safari's habit of probing with `Range: bytes=0-1`.
4. **The CloudFormation stack itself** (OAC for the bucket, the Lambda function URL behind CloudFront with the origin header, the response headers, the budget), its deploy script, and its real cost.
5. **The service's clock and DynamoDB's TTL lag** (the exact check is the design; the cleanup is only housekeeping).

## 12. Open items for the owner

- A personal AWS account to deploy into (not the employer's), a B2 read-only application key restricted to the bucket, and a bucket CORS rule (the README has the command).
- Whether to use a custom domain later (the default `*.cloudfront.net` name is used until then).
- Native iOS or accounts for others are not planned; say so if that changes (accounts need a different service).
