# Cloud backup: the format (version 1)

Written 27 Dec 2026 (branch `feat/cloud-backup`). This is the spec the code is built to; section 12 says what was checked
and what only a real bucket can confirm. Phase 2 (a cloud library to scroll, open and restore from) builds on this format
and is **not** built here: the format is designed so a reader needs nothing but the bucket, the recovery code and the
endpoint.

Owner decisions (final): files are **encrypted on the phone before upload**; **thumbnails are encrypted too**; **any
S3-compatible endpoint** the user types (Backblaze B2 is the one that is tested and recommended; presets for B2,
Cloudflare R2, AWS S3 and Custom).

## 1. What is in the bucket

Everything is under an optional folder prefix the user typed (plain text: it is their own word, for example `phone/`).

| Object key | Kind | What it is |
|---|---|---|
| `repo.json` | plain JSON | `{"gcb":1,"check":"<base64url>"}`: the format version and a key check. Nothing else |
| `k` | sealed, kind 4 | The master key, wrapped by a key made from the recovery code |
| `o/<id>` | sealed, kind 1 | One photo or video: a header, an encrypted metadata block, then the file in encrypted chunks |
| `t/<id>` | sealed, kind 2 | Its thumbnail (about 320 px on the long side, JPEG), encrypted the same way |
| `x/<segment>` | sealed, kind 3 | One index segment: the metadata of many files, encrypted |

`<id>` is 64 lower-case hex characters, `<segment>` 32. Nothing in a key or in a header names a file, a folder, a date, a
person or a mime type. **Sizes are visible** (the length of an object is its file size plus a fixed overhead): accepted,
and said in the threat model (section 9). `Content-Type` is always `application/octet-stream`: the real mime type lives
in the encrypted metadata, because it says what the file is.

## 2. Keys

- The **recovery code** is the vault's `RecoveryCode` (128 random bits and a 32-bit checksum, 32 Crockford base32
  characters in groups of 4), reused as it is; its secret is `code`. The vault's labels (`pv1/...`) are not used: every
  label here starts `gcb1/`.
- The **master key** `M` is 256 random bits, made once at setup.
- `k` holds `M`: kind 4, key `HKDF-SHA256(ikm = code, salt = header salt, info = "gcb1/obj" || 0x04 || 32 zero bytes)`,
  one chunk whose plaintext is `0x01 || M` (33 bytes). A wrong code fails the tag.
- `repo.json`'s `check` is `HMAC-SHA256(HKDF(code, salt = "gcb1", info = "gcb1/check", 32), "gcb1 key check")`, base64url
  without padding. It lets a new phone say "that code is wrong" before it reads anything else. It proves the code, not `M`.
- Two keys come from `M` with `HKDF(M, salt = 32 zero bytes, info = ...)`: `idKey` (`"gcb1/id"`) and `macKey` (`"gcb1/mac"`).
- Each object has its **own key**: `HKDF-SHA256(ikm = M, salt = the object's random 16-byte header salt, info = "gcb1/obj"
  || kind || id)`, 32 bytes, with `kind` one byte and `id` the 32 raw bytes. So `o/<id>` and `t/<id>` (same id) never
  share a key, an edited file and its older copy never share one, and a counter nonce can never repeat under a key.
- The metadata block of an original has its own key: the same HKDF with info `"gcb1/meta" || kind || id`.
- Every key is wiped from memory after use where the JVM lets us; no key, code, secret or id is ever written to a log.

## 3. The object id

`id = HMAC-SHA256(idKey, "gcb1/id" || u16(len(key)) || key || u64(size) || u64(modifiedMs))`

- `key` is the ledger's source key (the folder and name on the phone, with `#<library id>` when two files share one).
- `size` and `modifiedMs` are what the backup planner already compares to say a file is unchanged. **Including them is
  how a changed file is kept next to its older copy** (the drive backup's rule: never over the old copy). S3, R2 and B2
  keep no versions by default, so a stable id would overwrite the old file silently.
- The id is the same on every phone that has `M`, so **a lost ledger never makes duplicates**: before a file is
  uploaded the target asks whether `o/<id>` is there (section 7).

## 4. The container

All integers are big-endian.

```
header (24 bytes)
  0   3  "GCB"
  3   1  version (1)
  4   1  kind (1 original, 2 thumbnail, 3 index segment, 4 key)
  5   1  chunk size as a power of two (20 = 1 MiB for originals; 16 = 64 KiB for the rest)
  6   2  reserved, zero
  8  16  random salt
[kind 1 only] metadata block (2064 bytes) = AES-256-GCM(2048-byte plaintext), tag 16
  plaintext = u16 length || JSON || zero padding; nonce = 12 zero bytes (the key is used once)
chunks: n = max(1, ceil(P / C)) chunks of AES-256-GCM, every one C plaintext bytes except the last (0..C)
  nonce  = 11-byte counter (0, 1, 2 ...) || flag byte (0 = more follow, 1 = the last chunk)
  aad    = "gcb1" || header (24 bytes) || id (32 bytes; zeros for kind 4)
  output = ciphertext || 16-byte tag
```

- **Length is a function of the plaintext length `P`:** `24 [+ 2064 for kind 1] + P + 16 * n`. A target can say what a
  complete object must weigh before it is uploaded, and `HEAD` can check it.
- **Ranged reads:** chunk `i` of a kind 1 object starts at `24 + 2064 + i * (C + 16)`. To read bytes `[a, b]` of a video,
  fetch whole chunks `a / C` to `b / C` (with `Range`), decrypt each with its own counter, drop the excess. The
  last-chunk flag is only known by the reader once it knows the length: it asks `HEAD` for it.
- **Truncation is detected:** a chunk is only valid with the flag the reader expects; a stream cut at a chunk boundary
  fails the tag of its final chunk (it was sealed with flag 0), and a stream cut inside a chunk fails that chunk.
- **Reorder, swap or move is detected:** the counter is in the nonce, the header and the id are in the AAD, and the key
  is per object.
- An empty file is one empty last chunk (16 bytes).
- AES-GCM from the JCA (`AES/GCM/NoPadding`), HMAC from the JCA (`HmacSHA256`), HKDF written by hand (RFC 5869, as the
  vault does). No new dependency; Tink (already in the app for the vault) is not used.

## 5. The metadata and the index

The metadata of one file is a JSON object (one line):

```
{"v":1,"id":"<64 hex>","n":"IMG_1.jpg","d":"DCIM/Camera/","m":"image/jpeg","s":1234567,"mod":1700000000000,
 "t":1699999999000,"w":4000,"h":3000,"p":false,"h256":"<64 hex or absent>","th":true,"at":1735300000000}
```

`n` name, `d` folder on the phone, `m` mime type, `s` size, `mod` modified time, `t` date taken (0: none), `w`/`h`
dimensions (0: unknown), `p` the file's folder was a private one when it was backed up (the blur-in-private-folders
setting), `h256` the SHA-256 of the plaintext (absent for a file found by `HEAD` after a lost ledger, which is not read
again), `th` a thumbnail exists at `t/<id>`, `at` the upload time.

It is written **twice**: in the object itself (the metadata block, padded to 2048 bytes; `d`, then `n`, are cut to fit
if a very long path needs it) and in an **index segment**, so that listing a library does not cost one request per photo.

- A segment `x/<32 hex random>` is kind 3: its plaintext is the entries, one JSON line each, in chunks of 64 KiB. A segment
  holds up to 256 entries (about 80 KB). **A library of 20,000 photos is about 80 segments: one `ListObjectsV2` of `x/` and
  about 80 small `GET`s**, not 20,000.
- **Segments are written during a run, not only at its end.** Each finished file adds its entry to a local journal
  (`no_backup/cloud-index.journal`, every entry sealed with a key of its own made from `M`, so the file holds nothing
  readable) **before** the object is completed. A segment is uploaded every 200 files and at the end of a run, and the
  journal is emptied only after the upload. A run that is killed leaves its journal; the next run's preflight uploads it
  first. An entry for an object whose completion never happened is **dangling** (the index names an object that is not
  there): a reader skips an id it cannot `HEAD`, and the same file uploaded later under the same id makes it right.
- **A reader reads all segments** and merges by id (the entry with the latest `at` wins; a repeated id is one photo). It
  may reconcile with `ListObjectsV2` of `o/` (every key there should have an entry; one without can be rebuilt from the
  object's own metadata block with one ranged `GET` of its first 2088 bytes).
- Nothing is ever removed from an index in version 1 (section 11).

## 6. Setup, and what a new phone does

1. The user fills in provider, endpoint, bucket, key id, application key and an optional prefix. **The consent sheet
   comes first**: it names the exact host and bucket and says what is sent. No request is made before it is accepted.
2. **Test connection** = `HEAD` bucket, `ListObjectsV2` with `max-keys=1`, `GET repo.json`. Nothing is written.
3. `repo.json` absent and `k` absent: a **new repository**. The app makes `code` and `M`, shows the code once, and asks
   for its last four characters. Only then is anything written: **`k` first, `repo.json` last** (its presence means the
   repository is complete). A write is never made over an existing `repo.json` or `k`: both are read first. A `k`
   without a `repo.json` is ours only if the pending code opens it (a setup that was cut short); otherwise the
   prefix is refused ("This folder holds something else. Choose another prefix").
4. `repo.json` present: **an existing repository**. The app asks for the recovery code, checks it against `check`,
   opens `k` to get `M`, and carries on without writing either file. The consent, the keys and the folder choice are as for
   a new one.
5. A setup that is left before the last four characters are typed leaves **nothing** in the bucket and nothing on the phone
   (the pending code and key are held in memory only).
6. "Show the code again" is answered from the phone: the code is kept sealed by an Android Keystore key in
   `no_backup/` (section 8) and shown only after the phone's screen-lock check.

## 7. Uploading

The target sits behind `BackupTarget` ([`BucketBackupTarget`](../app/src/main/kotlin/com/markfoundry/gallery/backup/cloud/BucketBackupTarget.kt)).

- **One file at a time, as the drive backup does.** The engine hands the target the source (a small `KeyedTarget` seam),
  streams the plaintext into it, and the target encrypts it chunk by chunk and uploads it.
- **Part size** = `max(8 MiB, ceil(objectLength / 9000))`; a part is buffered in memory (one at a time) and uploaded
  with its real SHA-256 in `x-amz-content-sha256` (never `UNSIGNED-PAYLOAD`), which the server checks. An object that fits
  one part is one `PUT`; a bigger one is `CreateMultipartUpload`, `UploadPart` ..., `CompleteMultipartUpload`. A file whose
  parts would pass 64 MiB each (over about 500 GB) is refused for its size.
- `commit()` is, in this order: upload the thumbnail (`t/<id>`), write the journal entry, `CompleteMultipartUpload` (or the
  single `PUT`). `discard()` is `AbortMultipartUpload`. S3's multipart is atomic: the object does not exist until Complete.
- **Verified, honestly:** every part is checked by the server against the signed SHA-256, Complete must succeed (a `200`
  that carries an `<Error>` is an error), and a `HEAD` of the finished object must give exactly the expected length.
  There is **no full read-back** of a cloud copy (it would double the traffic); the drive backup's read-back stays for drives.
- **Resume:** the ledger is per file, as for a drive. A half-done big file restarts from zero after a kill (a limit of
  version 1). An upload id of ours that a kill left is aborted by the next run's preflight (the ids are kept in
  `no_backup/cloud-uploads.json`); an unfinished upload of **anyone else's** is aborted only when it is more than 24 hours
  old (billed as storage by the provider, and the run of another phone on the same prefix is not ours to kill).
- **Lost ledger:** before a file with no ledger row is uploaded the target asks `HEAD o/<id>`: found, with the length the
  file implies and, when the provider kept it, the `x-amz-meta-gcb-m` keyed tag, it is **recorded and not uploaded again**.
  When the ledger has no rows at all, one listing of `o/` (about one request per 1,000 objects) answers instead of one `HEAD`
  per file. A plaintext hash is **never** put in a header; the tag is `HMAC(macKey, id || size || modified time)`.
- **Request headers:** `Authorization`, `x-amz-date`, `x-amz-content-sha256`, `x-amz-meta-gcb-m`, `Content-Type`
  (`application/octet-stream`), `Range` and a fixed `User-Agent`. No cookie, referer or identifier. Any `3xx` is an error,
  never followed (the `Authorization` header must not reach another host).
- **Errors:** `401`, or `403` with `InvalidAccessKeyId`, `SignatureDoesNotMatch` or `AccessDenied`: wrong key (the run
  ends, `TargetUnavailable`); `403`/`507` that says a cap or quota: bucket full or over its limit (`TargetFull`); `404`
  `NoSuchBucket` on a bucket call: no such bucket (a `404` on an object is "not there", never "no bucket"); `429` and `503`
  `SlowDown`: wait (`Retry-After` when given, else 1, 2, 4 ... up to 64 seconds, in slices that look for Stop) and retry; other
  `5xx` and dropped connections: the same back-off, five tries, then this file fails and the run goes on. An error body is
  read to a cap of 4 KiB, to find the `<Code>`, and is never logged.

## 8. On the phone

| File | Holds |
|---|---|
| `files/cloud.json` | Provider, endpoint host, region, bucket, prefix, path style, the consent (host and bucket it was given for), "charging only" |
| `no_backup/cloud-secrets.bin` | Key id, application key and the recovery code, sealed by an Android Keystore AES-256-GCM key (no authentication needed, so a background run can open it) |
| `no_backup/cloud-index.journal` | Index entries not yet uploaded, each sealed |
| `no_backup/cloud-uploads.json` | Multipart upload ids this phone started and has not finished |
| `no_backup/backup-ledger.db` | As for a drive: one row per file (target id from endpoint, bucket and prefix) |

The app already excludes every domain from cloud backup and device transfer (`allowBackup="false"`,
`data_extraction_rules.xml`, `backup_rules.xml`); a test pins it, and that `no_backup/` is not a backed-up domain. The
secret is a password field with a show toggle, never in a log (`LogHygieneTest`) and never in a notification.

## 9. Threat model

- **The provider, or anyone with a copy of the bucket, cannot read** a photo, a thumbnail, a name, a folder, a date, a
  mime type, a dimension or a private flag: all encrypted. They **can see**: how many objects there are, each one's size
  (so a video is told from a photo, and a size can be matched against a known file), when each was written, the prefix
  you typed, and the request pattern.
- **Anyone with the application key** (not the recovery code) can read the bucket's contents as ciphertext, delete or
  overwrite objects (a restricted key can be given no delete right; the app does not need one), and fill it. They cannot
  decrypt. They can make a backup unreadable by deleting it: that is why the bucket's own versioning or lifecycle is the
  user's safety net.
- **Anyone with the recovery code and the bucket** can read everything. The code is 128 bits; guessing it is not a risk.
- **Anyone with the unlocked phone** can read the key id, the application key and the code from the app (the code is
  shown only after the screen-lock check, but the files open without it: the Keystore key needs no user authentication so
  a background run can work).
- **Lose the phone and the recovery code: the backup cannot be read, by anyone, ever.** The app cannot help.
- **Version 1 never deletes from the bucket.** A photo deleted on the phone stays in the bucket (and in the index).
- No password, key or code is sent anywhere but as a signature (SigV4 sends no secret). The recovery code never leaves
  the phone.

## 10. Where the network code is

Only `net/` opens a connection (`NetworkOnlyInNetTest`). `HostPolicy` (the model downloads) is untouched, and so is
`ModelGateway`. The bucket has its own `BucketGateway`: https only, port 443 only, no user name, the host must be a
DNS name with at least one dot (no IP address, no `localhost`), and it connects **only to the exact host saved with the
destination**, after the user's consent for that host and that bucket. A changed host or bucket asks again; withdrawing
the consent stops the very next request. It signs with AWS Signature Version 4 (`SigV4`), path style
(`host/bucket/key`, which works with dotted bucket names), with the real payload hash.

## 11. Limits of version 1

- No delete from the bucket, no restore, no browser (phase 2).
- A first backup is many hours of work: the foreground job is cut by Android 15's `dataSync` time limit and by the
  system's 10-minute limit for background work. **A big file restarts from zero after every cut**: a file that cannot
  finish inside one slice may never finish (a video that takes longer than a slice to upload). Plug the phone in and
  keep it on Wi-Fi.
- One phone per prefix is assumed (two phones on one prefix both work and share ids, but see the upload-id rule above).
- Wi-Fi only (an unmetered network); "charging only" is on by default and can be turned off.
- A progress notification is counts only.

## 12. What was checked, and what was not

Filled in at the end of the work (section 12 of this file is rewritten when the build is done).

**Provider documentation read on 27 Dec 2026** (public pages, no API call was made):

- Backblaze B2 S3-compatible API: path-style (`host/bucket/key`) and virtual-host both supported; endpoint
  `s3.<region>.backblazeb2.com`; https only; Signature Version 4 only; supported: HeadBucket, ListObjectsV2, HeadObject,
  GetObject, PutObject, DeleteObject, CreateMultipartUpload, UploadPart, CompleteMultipartUpload, AbortMultipartUpload,
  ListMultipartUploads, ListParts. Parts 5 MB to 5 GB (all but the last at least 5 MB), 1 to 10,000 parts, at least two
  parts for a multipart upload, objects up to 10 TB. `503 SlowDown` may carry `Retry-After`. `x-amz-tagging` is rejected.
  ETag is returned (not stated to be MD5: the app does not rely on it).
- **Not found on the pages (so unverified until a real bucket answers):** `Range` on `GetObject` (the page is old and
  lists no `Range`), `x-amz-meta-*` kept and returned, the S3 error code for a cap exceeded (the native docs say
  `403 cap_exceeded`), the exact 401/403 code for a wrong key, whether the signing region must match the endpoint's.
- AWS Signature Version 4 for S3: the four worked examples (GET with `Range`, PUT, GET `?lifecycle`, GET list with
  `prefix` and `max-keys`) were reproduced with an independent implementation before they were used as known-answer
  tests.
