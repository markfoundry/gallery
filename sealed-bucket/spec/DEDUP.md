# Skipping duplicates by content hash (design, version 1)

Written 29 Dec 2026. Builds on `FORMAT.md` sections 3, 5 and 7, and section 13 of the app's `docs/CLOUD_BACKUP.md`. **Built** on top of the parallel uploads work: what was built, how it was
checked and what was not seen is the app's `docs/CLOUD_BACKUP.md` section 13.14. Where the build differs from this design, it is said below.

## 1. The problem

An object's id is `HMAC(idKey, folder + name, size, modified time)` (section 3 of `FORMAT.md`). The same photo on two phones, or copied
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
2. **Before a file is uploaded**, the engine hashes it (streamed, 1 MiB at a time, on the upload's own thread; how long it takes on a phone is not measured yet) and looks
   the hash up. **As built, a hash is kept for the run only** (a file that waits for its twin is not read again), never in the ledger: a hash kept between runs
   could answer for bytes written over in place with the same size and time, and the rules that make one safe (never for an upload cut short, never for a
   file queued again after its object was lost) leave no case where it would be read. A hash is trusted only while MediaStore gives the file the plan's size
   and time and the `GENERATION_MODIFIED` it had when it was read. It is of the bytes the upload sends: the file's own with Photo locations, the copy with the location blanked without it.
3. **A match**: nothing is uploaded; the ledger row names the object that holds the bytes (`o/<id>`), once that object is seen whole (the listing's length, else a `HEAD` of
   the exact length); the file shows as backed up; the run's closing words say how many files and how many GB were skipped. **No match**: it is uploaded as today, and the hash of
   the bytes it sent joins the in-memory map, so a second identical file in the same run (two uploads in flight) waits for the first, off the upload slots, and then becomes a
   duplicate of it.
4. **No format change.** No new object kind, no new field in the bucket. **As built, no new ledger state either**: a duplicate's row is the shape the restore already writes for a
   photo it found on the phone by its bytes, so every reader of the ledger takes it as backed up by that object. A lost ledger costs one pass of reading and hashing every file,
   and finds the same duplicates again.
5. **The first copy decides the name.** The library shows the entry of the file that was uploaded first (its name, folder and dates); the duplicate's own name is not stored.
   **A moved file** (another folder, the same bytes) has a new key and id, so it is skipped as a duplicate of its old object: nothing is uploaded and its new row names that
   object. The old row stays in the ledger (harmless: every reader goes by the files the library has). The bucket keeps the old folder, so the library shows the file there
   and **a restore puts it back in its old folder**.
6. **Matching a restored phone** (`LocalMatch`) already recognises a local file by `h256`, so a duplicate on the phone is shown as "already on this phone". Checked: it is so,
   from the ledger row alone (`DuplicateOnThisPhoneTest`).

## 4. Safety rules (each needs a test)

- **A `duplicate of` row counts as backed up only while its target is.** The weekly check that finds an object missing or the wrong length (section 5) also puts every row that points at it
  back in the queue, so the file is uploaded under its own id if it is still on the phone. A lost object is never taken as a copy, and a file whose own object is lost is uploaded
  under its own id even when another copy is there.
- **"Free up space" never deletes a local file on the strength of a duplicate row alone.** It must verify the target object (a `HEAD` with the exact length) as it does for an uploaded one, and refuse if it cannot. This is the destructive path of the app: Opus builds and reviews it.
  **As built:** Free up space has no cloud path. It refuses a bucket destination before it reads any ledger row, and reads only a drive's rows, so a duplicate row can never free a
  photo (a test fails if a bucket is let through). A duplicate row is written only after its object is seen whole, as an uploaded row is. A cloud Free up space, if one is built,
  must verify each row's object whatever made the row; that is for the owner to decide.
- **One object now backs many files.** A delete or hide of one object in the provider's console takes away the backup of every file on every phone recorded as held by it,
  and each phone learns it only at its own weekly check. It is the same rule as for an uploaded row, with a wider reach; no destructive path reads a bucket's rows. Very
  unlikely: an id written twice with other bytes, whose second entry was lost, leaves the old `h256` naming an object that now holds other bytes; the length check
  catches it only when the sizes differ.
- **An object the run writes is answered only by what it sent.** The list is read before the run, and a file written over in place keeps its id; a twin is never taken
  as held by such an object on the list's word.
- **A duplicate row is not checked against its object's content again** (a limit, for the owner). If the first phone's file is written over in place and that phone
  writes the object again with other bytes (after a loss, or a lost ledger), another phone's row still names it and its weekly check passes, since the length and the
  entry agree: that file shows as backed up by bytes it does not have. Keeping the matched `h256` in the row and queuing again a row whose object's entry now has
  another one would close it.
- A file that changes between hashing and upload (size or modified time differ, or MediaStore's generation moved on: written over in place) is hashed again, never trusted.
  The bytes the upload sends vouch for a twin, never the hash read before them.
- A hash is computed over the bytes the upload would send, never over another copy. **Decided by the owner:** without the Photo locations permission that is the copy
  with the location blanked (the upload sends that copy, and an index `h256` is always the hash of what was sent), so a match still means the bucket holds exactly what
  the upload would store. Copies on this phone and in one run are still skipped, and so is any photo with no place; a photo whose copy in the bucket keeps its place (stored while the permission
  was given, on any phone) is not matched, and the switch says so in one line.
- Hashing is cancellable (Stop, the system's time limit) and never holds a file open after Stop.

## 5. The settings and words

A line in the run's closing words: "N files were already in the bucket and were skipped (X GB)." ("1 file was already in the bucket and was skipped (X).") The destination page gains one switch, "Skip files already backed up", **on by default**, with one line saying only identical files are skipped: "Only identical files are skipped: one whose exact bytes are in the bucket already is not sent again." While it is on without the Photo locations permission, a second line: "Without Photo locations, photos are compared with their place left out, so a photo whose copy in the bucket keeps its place is uploaded again."
UK spelling, no em dashes.

## 6. Order and size

After `feat/parallel-up` is merged. One builder (Opus), the engine and the ledger, tests with `FakeS3Server`: duplicate in the same run, duplicate across runs, a lost ledger, a lost target, free-up-space refusal, a changed file, Stop during hashing. Documented as section 13.14 of the app's `docs/CLOUD_BACKUP.md`.

## 7. What it does for the owner's 40 GB

If the iOS media was copied as files, the second phone to be backed up (the iPhone, or the Samsung if the iPhone goes first) uploads **none** of the identical ones. Files the copy changed are uploaded and
cost about 24 rupees a month. The real first-run numbers (how many matched) are known only after a run on the real phones.

A separate, simpler setting for the iPhone app helps too: **"Only back up items added after <date>"**, so its old library is skipped outright (see `IOS_APP.md`).
