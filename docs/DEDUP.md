# Skipping duplicates by content hash (design, version 1)

Written 29 Dec 2026. Builds on `CLOUD_BACKUP.md` sections 3, 5, 7 and 13. Not built yet: it follows the parallel uploads work, because both change the
same part of the engine (what is decided before a file is uploaded).

## 1. The problem

An object's id is `HMAC(idKey, folder + name, size, modified time)` (section 3 of `CLOUD_BACKUP.md`). The same photo on two phones, or copied
to a new phone, has a different folder, name or time, so it gets another id and **is uploaded again**. The owner moved from an iPhone to a Samsung by
copying the media over, so about 40 GB are on both phones and would be stored twice. Storage is cheap (about 0.6 rupees a GB a month, so 40 GB of
duplicates is about 24 rupees a month); **the real cost is the upload time**, above all from an iPhone, where iOS gives background uploads little time.

## 2. The rule

**A file is a duplicate if the SHA-256 of its bytes equals the `h256` of an entry already in the index.** Exact bytes only: no "looks similar".

| Matches | Does not match |
|---|---|
| A file copied as a file (cable, Smart Switch in file mode, a card), AirDrop or Quick Share sent as a file | A copy recompressed by a messaging app |
| An original downloaded from iCloud or Google Photos in original quality | HEIC against its JPEG conversion, a re-encoded video |
| The same file in two folders of one phone | An edited copy, a copy whose metadata a tool rewrote |
| A Live Photo's two files, each one on its own | |

A near-match is simply uploaded: the worst case is today's behaviour. Similar-photo detection (perceptual hashes) is **not planned**: a false match would
drop a photo from the backup.

## 3. How it works

1. **Where the hashes are.** Every entry the app writes carries `h256` in the (encrypted) index. A run needs the merged index first: the library reader and its
   segment cache already fetch only the segments they have not seen (`ListObjectsV2` of `x/` plus the new ones). Entries with no `h256` (rebuilt, or found after a lost
   ledger) never match.
2. **Before a file is uploaded**, the engine hashes it (streamed, 1 MiB at a time, a few seconds for a 4 GB video) and looks the hash up. The hash is kept in the local ledger
   with the file's size and modified time, so a file is never read for hashing twice.
3. **A match**: nothing is uploaded; the ledger row becomes `duplicate of <id>`; the file shows as backed up; the run's closing words say how many files and how many GB were
   skipped. **No match**: it is uploaded as today, and its hash joins the in-memory map, so a second identical file in the same run (two uploads in flight) waits for the first and then
   becomes a duplicate of it.
4. **No format change.** No new object kind, no new field in the bucket. One new ledger state, local only. A lost ledger costs one pass of reading and hashing every file, and finds the same
   duplicates again.
5. **The first copy decides the name.** The library shows the entry of the file that was uploaded first (its name, folder and dates); the duplicate's own name is not stored.
6. **Matching a restored phone** (`LocalMatch`) already recognises a local file by `h256`, so a duplicate on the phone is shown as "already on this phone". The builder checks this and adds the test if it is not so.

## 4. Safety rules (each needs a test)

- **A `duplicate of` row counts as backed up only while its target is.** The weekly check that finds an object missing or the wrong length (section 5) also puts every row that points at it
  back in the queue, so the file is uploaded under its own id if it is still on the phone.
- **"Free up space" never deletes a local file on the strength of a duplicate row alone.** It must verify the target object (a `HEAD` with the exact length) as it does for an uploaded one, and refuse if it cannot. This is the destructive path of the app: Opus builds and reviews it.
- A file that changes between hashing and upload (size or modified time differ) is hashed again, never trusted.
- A hash is computed over the file as it is on disk, never over a converted copy.
- Hashing is cancellable (Stop, the system's time limit) and never holds a file open after Stop.

## 5. The settings and words

A line in the run's closing words: "N files were already in the bucket and were skipped (X GB)." The destination page gains one switch, "Skip files already backed up", **on by default**, with one line saying only identical files are skipped.
UK spelling, no em dashes.

## 6. Order and size

After `feat/parallel-up` is merged. One builder (Opus), the engine and the ledger, tests with `FakeS3Server`: duplicate in the same run, duplicate across runs, a lost ledger, a lost target, free-up-space refusal, a changed file, Stop during hashing. Documented as section 13.13 of `CLOUD_BACKUP.md`.

## 7. What it does for the owner's 40 GB

If the iOS media was copied as files, the second phone to be backed up (the iPhone, or the Samsung if the iPhone goes first) uploads **none** of the identical ones. Files the copy changed are uploaded and
cost about 24 rupees a month. The real first-run numbers (how many matched) are known only after a run on the real phones.

A separate, simpler setting for the iPhone app helps too: **"Only back up items added after <date>"**, so its old library is skipped outright (see `IOS_APP.md`).
