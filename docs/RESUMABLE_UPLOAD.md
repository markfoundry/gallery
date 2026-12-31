# Resumable uploads of big files: design, not built

Status: **design only** (31 Dec 2026, branch `feat/backup-unattended`). None of this is in the code. This page says why it was
stopped at the design, what a safe build needs, and the tests that must exist before it ships.

Every claim is marked VERIFIED (the file and lines were read on this branch) or INFERRED.

## 1. The problem

An automatic backup starts with the app off screen. Unless battery use is Unrestricted, Android gives it no foreground service, so it
runs as plain work: about ten minutes, then it is stopped and goes on 30 seconds later (docs/BACKUP_UNATTENDED.md sections 1 and 3).
A file is one multipart upload that lives inside one run:

- the upload id is saved before the first part, so that the next run can **abort** it (`BucketBackupTarget.kt` `sendPart`,
  `abortStale`; `CloudState.add`). The parts are never used again. VERIFIED;
- so a video that needs more than one slice starts from zero in every slice, for ever. At 20 Mbit/s one slice moves about 1.5 GB
  across three uploads. INFERRED arithmetic from the two facts above.

A press of "Back up now" is not affected on Android 14 and newer (it runs as a transfer job with no ten-minute limit). The gap is the
unattended run, which is the one that matters when nobody is looking.

## 2. Why this stops at the design

**1. The key of an object is made from a salt that only the Rust format layer may draw.**
`sealed-bucket/spec/FORMAT.md` (section 2): "The salt is drawn fresh every time an object is written, even for the same id ... header
and key are made together, inside the Rust format layer, when a sealer is made ... a fixed salt exists for tests only ... This is what
keeps a key and a counter from ever being used twice: AES-GCM does not refuse a repeated key and nonce, so the cipher is no safety net
here." VERIFIED in the spec and in `sealed-bucket/rust/core/src/container.rs`: `Sealer::fresh` draws the salt, and
`with_fixed_salt` exists only behind the `fixed-salt` feature, which the shipped library is built without. The Kotlin side
(`SealingOutputStream.fresh`, `CloudFormat.kt`) has no way to hand a salt in.

A resumed upload must go on under the **same** object key (the head with its salt is in part 1, which is already in the bucket). That
means a second sealer for a salt that was used before. That is exactly what the format layer forbids today, and for the reason Ente's
postmortem of September 2025 gives from the other side: they resumed with a **different** key and made a file nobody could open; resuming
with the **same** key and a **different** plaintext is the opposite mistake and it is worse, because it is silent: the object opens, and
two different plaintexts were sealed under one key and one counter, which lets whoever saw both ciphertexts (the provider did, in the part
that was abandoned) learn the XOR of the two and forge that chunk.

So the rule that makes a resume safe is not "check the size, the time and the first and last megabyte". It is: **a (key, counter) pair
is used with one plaintext and no other, ever**, and a check of the first and last chunk cannot prove that for the chunks in between
(an app that rewrites the middle of a file in place and restores its modified time is rare, and one is enough).

**2. It changes four things that are frozen or shared.** A new entry point in the Rust core (`Sealer` for a known salt, outside tests),
its FFI and the Kotlin bridge, new native libraries for Android and the host (their hashes are printed and pinned by the build), and a
sentence of FORMAT.md section 2. The bytes of format v1 do not change and the vectors do not change, but the rule about who may make a
key does, and that is a review of its own.

**3. Two engines are in flight.** `feat/rust-wire` (waves 2 to 4) moves the upload path itself into Rust. The comparison's roadmap
(P0-11) leaves "build in Kotlin or wait for Rust" as an owner decision (H3). A Kotlin-side resume built tonight would be written twice.

**4. It cannot be proven here.** The proof is the differential test of section 5 run against the real sealer, plus a night on a real
phone with a real bucket. The first needs the Rust change; the second needs the owner.

The brief's own rule applies: if it cannot be made provably safe within this branch, stop at the design.

## 3. The design

### 3.1 What is kept between slices

One record per unfinished upload, in `no_backup/` beside `cloud-state.json`, written with the same temp file, fsync and rename, and
**sealed with the device key** like `cloud-secrets.bin` (it holds a salt, which is not secret by itself, but it sits next to hashes of
the user's content):

| Field | Why |
|---|---|
| object name `o/<id>` and the upload id | to go on, or to abort |
| the 16-byte header salt | the object key is `HKDF(M, salt, "gcb1/obj" || kind || id)`: with `M` on the phone the salt is all that is needed. **The key itself is never stored** |
| the metadata block exactly as it was sealed (the JSON bytes) | part 1 holds it. It carries a time (`atMs`), so it cannot be made again |
| the source as it was planned: ledger key, size, modified time, the generation MediaStore gave | the cheap check that it is the same file |
| part size, and for every part the bucket acknowledged: its number, its length, its ETag, the SHA-256 of its ciphertext | to complete the upload, and to check a part made again against the one that was sent |
| for **every chunk that was ever handed to the sealer**: the SHA-256 of its plaintext | the rule of section 2: written **before** the chunk is sealed |
| when the upload began | to abort it after N days |

A file of 4 GiB is 4,096 chunks: 131 KB of chunk hashes and about 512 part rows. The record is rewritten after each acknowledged part
(8 MiB or more of upload per write).

### 3.2 Resume is replay, checked chunk by chunk

There is no saving of a cipher's inner state. A resumed upload **seals the file again from its first byte** with the stored salt and
the stored metadata block, and the Rust sealer is given the list of chunk hashes:

1. for chunk `i`, the sealer hashes the plaintext it is handed. If the record has a hash for `i` and it differs, the sealer **refuses
   and destroys itself**. No other bytes were sealed under that counter;
2. if it matches, sealing it gives the bytes it gave the first time (same key, same counter, same plaintext, same authenticated data):
   no new ciphertext exists;
3. if the record has no hash for `i`, the chunk is new: its hash is written to the record first, then it is sealed.

The Kotlin side cuts the ciphertext into the same parts as before (the part size is in the record). For a part the bucket already
acknowledged it compares the SHA-256 of the part it has just made with the stored one and **does not send it**; a difference aborts
(it cannot happen if 1 held, and it is the test that 1 held). The first part that was not acknowledged is sent, and the upload goes on
as it does today. `Complete` gets the stored ETags and the new ones.

Local cost: the prefix is read and sealed again without being sent. AES-GCM on the S24 does several hundred MB a second, so a 4 GiB
prefix costs tens of seconds per slice. INFERRED (not measured). If that proves too slow for 50 GB files, a later step can skip the
sealing of acknowledged chunks whose plaintext hash matches (hash only, then set the counter): the rule of section 2 still holds,
because no chunk is sealed without its hash check. It needs one more sealer entry point and is not part of the first build.

### 3.3 When a resume is refused, and what happens then

Any of these: the record cannot be opened or is from another destination; the size, the modified time or MediaStore's generation
changed; a chunk hash differs; a made-again part differs from its stored hash; the bucket no longer knows the upload id (`NoSuchUpload`)
or lists other parts than the record's (one `ListParts` before going on); the record is older than N days.

Then, in this order: the multipart upload is **aborted**, the record is deleted, and the file starts again as a new upload with a
**fresh salt**. The order matters: the old salt must be unusable before a new sealer exists. A kill between the two leaves a record
whose upload id is gone: refused at the next start, deleted, fresh start.

A refused resume never fails the file and never ends the run. It costs the bytes already sent.

### 3.4 One owner per upload

`BackupRunning.tryEnter` already lets one run into its work per process, and a transfer job, a worker and a restore all take it. The
record adds a second guard for two processes or two phones: it is bound to this phone (the device key opens it) and to one upload id,
and nothing in the bucket is read to find an upload to resume: only the record. Another phone's unfinished upload of the same object
stays what it is today, a foreign upload aborted after a day.

### 3.5 Stale uploads

Today every upload id the phone kept is aborted at the next run's preflight, and anyone's upload older than 24 hours with it
(`abortStale`, `FOREIGN_UPLOAD_AGE_MS`). With resume the phone's **own** uploads live on, so both rules change:

- own uploads: kept while their record is valid, aborted when the record is refused (3.3) or older than **7 days** (a constant; the
  provider bills unfinished parts as storage);
- foreign uploads: the 24 hours must become longer than the longest resume of another phone, so **8 days**, or they would abort each
  other's resumable uploads. Two phones on one folder is supported today (`docs/CLOUD_BACKUP.md`).

### 3.6 What changes where

| Where | Change |
|---|---|
| `sealed-bucket/rust/core/src/container.rs` | `Sealer::resume(ikm, kind, id, salt, meta_json, expected, chunk_hashes)` outside the test feature; the sealer hashes each plaintext chunk and refuses on a difference; a callback or a returned hash for a new chunk |
| `sealed-bucket/rust/ffi`, `kotlin/rust-bridge`, `kotlin/core` `RustFormat.Sealer`, `SealingOutputStream` | the new entry point, and `salt()` / the metadata block of a fresh sealer so they can be recorded |
| native libraries | rebuilt for Android arm64 and the host; pinned hashes updated |
| `BucketBackupTarget.Upload` | writes the record, replays, skips acknowledged parts, new abort rules |
| new `UploadRecords` store | section 3.1 |
| `sealed-bucket/spec/FORMAT.md` section 2 | the one new way a salt is used again, with the rule of section 2 above |
| `sealed-bucket/PACKAGE_API.md` | regenerated with its `--write` tool if anything public moved |

Format v1 and the vectors tree do not change: an object made by a resume is the object a single run would have made with that salt.

### 3.7 The metadata block must be the same bytes, and a changed time must refuse

Two rules the review of this design added, both of which a build must test before anything else:

- **The metadata block of a resumed object is the stored bytes, never JSON made again.** It is sealed as a chunk of its own with a nonce
  of zero under the object's key, and every chunk's nonce carries the last-chunk flag. JSON written again from the same fields can differ
  in one byte (key order, a number's form, an escape, a field a newer version adds): that is a second plaintext under one key and one
  nonce. So the record keeps the block's bytes as they were sealed (3.1), the sealer is handed those bytes, and it compares their hash
  with the one in the record before it seals them. A resume by a version that would write the block differently still writes the old bytes.
- **The last-chunk flag is part of the nonce**, so the chunk that was last in a plan of N chunks and the chunk at the same place in a
  longer file do not share a nonce, but a file that changed its length changes which chunk carries the flag: the size check of 3.3 must
  run before the sealer exists, not after.
- **A changed modified time refuses the resume without reading the file** (3.3, test 4), also when the size is the same. The test must
  cover a file touched with the same bytes (refused: it costs the upload, never safety) and a file whose time went back.

## 4. What it must never do

1. Seal a chunk under a stored salt without its plaintext hash matching the record (a different plaintext under one key and counter).
2. Send a part without the record already holding the hashes of every chunk in it.
3. Complete an upload whose parts are not exactly the record's.
4. Start a fresh upload of a file while its old record and salt can still be used.
5. Resume from what the bucket says alone (a `ListParts` answer is checked against the record, never trusted in its place).

## 5. Tests to write first

All against the real sealer and the fake S3 server of the test fixtures, no network.

| # | Test | Passes when |
|---|---|---|
| 1 | **Differential, every part boundary.** For a file of K parts: for each `b` in `1..K-1`, run until part `b` is acknowledged, kill (drop every object in memory, keep the folder), resume, complete. Also a kill in the middle of part `b` (sent, not acknowledged) and after the last part before Complete | every resumed object is **byte-identical** to the object of one run with the same salt and metadata block, and decrypts to the source with the four readers (Kotlin, Rust, Swift, JavaScript) |
| 2 | The same with part sizes that do not divide the chunk size, a file of exactly one part plus one byte, an empty last chunk boundary (`P` a multiple of 1 MiB) | as 1 |
| 3 | **A changed source.** Between kill and resume change one byte: in the first chunk, in the last, in the middle of an acknowledged part, in a chunk that was sealed and not acknowledged; with the size and the modified time left as they were | the resume is refused, the old upload is aborted **before** anything is sealed again, the file is uploaded with another salt, and no chunk was ever sealed twice under one salt with different bytes (a counting sealer in the test proves it) |
| 4 | Size or modified time changed | refused without reading the file |
| 5 | The record is damaged, from another destination, or older than 7 days; the upload id is unknown to the bucket; the bucket lists a part the record does not have | refused, aborted where there is something to abort, fresh start |
| 6 | Two resumes at once of one record (two threads) | one goes on, the other does nothing |
| 7 | A kill between the hash write and the seal, between a part's acknowledgement and the record's write, between the abort and the delete of a refused record | the next start resumes or restarts clean; never rule 4.1 |
| 8 | Stale cleanup: an own record 7 days old, a foreign upload 8 days old, a foreign one 2 days old | aborted, aborted, left |
| 9 | Mutants of 3.2 step 1 (skip the hash check), of 3.3 (new salt before the abort) and of the part compare | each turns a test red |
| 10 | On the S24, one night: a 6 GB video, battery use not Unrestricted, charger and Wi-Fi | the log shows the same upload id across slices and one Complete; the file restores and its hash matches |

## 6. Decisions the owner must make

1. Build this in the Kotlin target now, or in the Rust engine after `feat/rust-wire` lands (H3). The record and the tests are the same
   either way; the code is not.
2. A second way to use a salt in FORMAT.md section 2: accept the rule of section 2 above as the only exception.
3. The two ages: 7 days for an own unfinished upload, 8 days for a foreign one (today both are "the next run" and 24 hours).
4. Until it is built, the app no longer sends a large file again in every background slice: docs/BACKUP_UNATTENDED.md section 3a
   leaves such files to a run with the foreground and says so on the Back up page. Resumable uploads stay queued as separate work;
   that rule is what they would replace.
