# Cloud backup: deleting (format 2)

Written 30 Dec 2026 (branch `feat/delete-spec`). This is the spec that deleting from a bucket backup is to be built to. **Nothing in it is built yet.**
It adds to the version 1 format of [CLOUD_BACKUP.md](CLOUD_BACKUP.md) and changes none of its bytes: a bucket nobody deletes from stays a version 1 bucket.
The owner's decisions D1 to D13 (section 17) are settled; the questions this spec could not answer are listed at the end of section 17.

Two features share it:

- **Delete from backup** (F2): the user removes items from the bucket's library on every device. A **tombstone line** in the index hides them at once; the objects are
  kept for a hold of 30 days ("Deleted from backup") and then **erased** by any updated device. Undo is a new ordinary entry that is later than the tombstone.
- **Free up space for the bucket** (F1): the drive's Free up space flow, with the bucket as the place a photo must be safely in before it leaves the phone.
  It writes nothing to the bucket; it reads the tombstones so that it never frees a photo the user deleted from the backup.

Plaintext vectors for the line and merge rules are in `vectors/lines2/` (section 15), checked by `tools/vectors/lines2.mjs`.

## 1. What version 1 does today

- Deleting a photo on the phone moves the file to the system Trash. **The bucket is never touched** (CLOUD_BACKUP.md section 9: "Version 1 never deletes from the bucket").
- The bucket is add-only: `S3Client.delete` has no caller, `BucketBackupTarget.delete` answers false, and nothing is ever removed from the index (CLOUD_BACKUP.md section 5).
- Free up space refuses a bucket as its destination (`FreeUpRefusal.CLOUD_DESTINATION`).
- So today "delete from the phone only" exists, and "delete from the backup" and "free up space for the bucket" do not.
- A version 1 reader **skips** a line whose `v` is above 1 (not damage) and **refuses the whole bucket** when `repo.json` says a `gcb` above 1, before it reads the
  index or writes anything. Format 2 is built on that refusal (section 4).

## 2. Terms

| Term | Meaning |
|---|---|
| entry | A version 1 index line: one file's metadata (CLOUD_BACKUP.md section 5) |
| tombstone | A format 2 index line that says an id was deleted from the backup, when, and when its objects may be erased (section 3.1) |
| the view | What a reader derives from every line of the index for each id at a given clock: live, held or due (section 3.4) |
| held | A tombstone decides the id and its purge time has not come: hidden everywhere, objects kept, can be put back |
| due | A tombstone decides the id and its purge time has come: the objects may be erased |
| erased | The id is due and its objects `o/<id>` and `t/<id>` are gone from the bucket. Not a state of the index: the listing tells it |
| removal | A user's request to delete items from the backup, kept in the phone's queue until it is applied |
| purge | The step that erases the objects of due ids. The only code that deletes from a bucket |
| put back | Undo of a removal: the entry is written again with a later time |

Times are milliseconds since 1970-01-01 UTC, as everywhere in the format. "Now" is the clock of the device doing the work (see section 17, Q1).

## 3. The index lines of format 2

### 3.1 The tombstone line

A tombstone is one line of an ordinary index segment `x/<name>`: the same sealing, the same first line `{"seg":1,"seq":N,"replaces":[...]}`, the same numbering,
the same strict JSON and strict UTF-8 rules (CLOUD_BACKUP.md section 5).

```
{"v":2,"k":"del","id":"<64 lower-case hex>","at":1767000000000,"pa":1769592000000}
```

| Field | Type | Meaning |
|---|---|---|
| `v` | JSON integer, exactly 2 | The line's format |
| `k` | JSON string | The kind. `del` is a tombstone; it is the only kind format 2 defines |
| `id` | JSON string, exactly 64 characters of `0-9a-f` | The object id deleted (`o/<id>` and `t/<id>`) |
| `at` | JSON integer, 0 to 9,223,372,036,854,775,807 | When the tombstone was written |
| `pa` | JSON integer, `at` to 9,223,372,036,854,775,807 | "Purge after": the objects may be erased once a purger's clock reaches it |

All five fields are required. Unknown fields are ignored, whatever their type. A tombstone carries no name, folder, size or hash.
A "JSON integer" is a number written with no fraction and no exponent (`5`, not `5.0`, `5e0` or `"5"`), as in version 1: types are checked, never coerced.

### 3.2 Reading a line: the order of the rules

A reader classifies each content line of a segment after its first line (blank lines are ignored as in version 1) as **entry**, **tombstone**, **newer** (skipped,
not damage) or **damage**. The rules apply in this order and the first that fits decides:

1. The line is not strict JSON (CLOUD_BACKUP.md section 5: RFC 8259 only, no key twice however it is escaped, nesting at most 16 levels, no byte order mark or
   anything else before the `{`), or it is not a JSON object: **damage**.
2. `v` is read. Missing, it is 1. Present and not a JSON integer (a string, `2.0`, `2e0`, `null`, a boolean), or outside the range of a signed 64-bit integer: **damage**.
3. `v` is above 2: **newer**, whatever else the line holds (a later format's line, never guessed at).
4. `v` is 1 or less: the **version 1 entry rules** decide, unchanged (CLOUD_BACKUP.md section 5): **entry** or **damage**. `k` and every other field version 1
   does not know are ignored. So **a line without `v`, or with `v` 1, is never a tombstone**: `{"k":"del","id":...,"at":...,"pa":...}` has no `n` and no `s` and is damage,
   and a `v` 1 line with `k` `"del"`, `n` and `s` is an ordinary entry.
5. `v` is 2 and `k` is missing or is not a JSON string (a number, `null`, a boolean, an array, an object): **damage**.
6. `v` is 2 and `k` is a string other than exactly `del`: **newer** (a kind this reader does not know), whatever else the line holds. The comparison is of the string
   after JSON unescaping (`"del"` is `del`) and is exact: `"DEL"`, `"del "` and `""` are newer kinds.
7. `v` is 2 and `k` is `del`: a **tombstone** when `id` is a JSON string of exactly 64 characters of `0-9a-f`, `at` is a JSON integer of 0 or more within the 64-bit range,
   and `pa` is a JSON integer not below `at` within the 64-bit range. Anything else (a field missing, of the wrong type, an upper-case or short id, a negative `at`,
   a `pa` below `at`, a number past the 64-bit range) makes the line **damage**.

A damaged tombstone is damage like any damaged line (section 3.5). **It deletes nothing.**

### 3.3 The view: merging entries and tombstones

The segments that are read are those of version 1: every segment that opens and has a valid first line, except a segment whose number another segment lists in
`replaces` (CLOUD_BACKUP.md section 5). Its lines are taken in listing order: the segments in the order the provider lists them (ascending by key, as UTF-8 bytes),
the lines of a segment in their order. For each id, over its entry lines and its tombstone lines:

1. **No tombstone:** the id is **live** and the version 1 merge decides its entry, unchanged: an entry without `rb` beats one with `rb` whatever the times, then the
   greater `at` wins, and a tie goes to the entry listed first. The winner keeps its own `h256`; a winner without one takes the `h256` of the entry with the greatest `at`
   that has one (a tie going to the one listed first).
2. **The winning tombstone** of the id is the one with the greatest `at`; on a tie, the one with the larger `pa` (the later purge). Two tombstones equal in both are the same for every purpose.
3. **No entry:** the winning tombstone decides the id (section 3.4).
4. **Both:** compare the winning tombstone's `at` with **the greatest `at` of all the entries of the id, rebuilt ones included**. When the tombstone's `at` is greater,
   the tombstone decides the id. **When it is equal or less, the id is live** (a tie between an entry and a tombstone goes to the entry), and its entry is chosen
   among the entries alone as in step 1.

What follows from these rules:

- The `rb` rule applies among entries only. **A tombstone beats a rebuilt entry by `at` alone**, and a rebuilt entry later than the tombstone keeps the item live
  even when an older full entry is the one shown (a rebuilt entry carries its object's own upload time, so it says the object was written after the delete).
- A tombstone carries no hash and takes no part in the hash rule of step 1: a put back entry without `h256` still takes the hash of an earlier entry of the id.
- Whether an id is live, held or due **does not depend on the listing order**; only the version 1 tie between two entries with one `at` does.
- A tombstone for an id no entry names is kept and decides that id (its entry may be in a segment not read yet, or lost). It is harmless: nothing shows it.
- A tombstone in a segment that another segment replaces is not read.

### 3.4 Live, held and due

At a clock `now`, for an id that a tombstone decides:

- **held** when `pa` > `now`;
- **due** when `pa` <= `now` (a `pa` equal to `now` is due).

Every other id named by an entry is **live**. The hold is the user's choice of 7, 30 or 90 days (D1; 30 by default): `pa = at + days * 86,400,000`. "Erase now" and
"Erase those today" write `pa = at`, so the id is due as soon as it is written.

### 3.5 Damage

Damage is counted as in version 1, with tombstones inside the same units:

- A segment that does not open, has no valid first line or is not valid UTF-8 counts once as **unreadable**; a number no segment carries is a **gap**.
- **Each damaged line** of a segment that is read counts **one bad line**, a damaged tombstone included. The good lines of that segment are kept.
- A segment that another replaces is not read, so its lines are not counted.
- A **newer** line (a `v` above 2, or a `v` 2 line of a kind this reader does not know) is neither counted nor read.
- Two segments with one `seq` and strays stay warnings, not damage.

A damaged tombstone deletes nothing: the id stays whatever its other lines make it. **Any damage at all stops a purge and stops Free up space for the bucket**
(sections 6 and 11), because a tombstone or an entry may be in the part that cannot be read.

### 3.6 What a held or due id is not

A held or due id is, for every rule of version 1 and of this spec:

- not a row of the Cloud library (it is in "Deleted from backup" while held or due, as long as an entry of it is known: section 13.1);
- not a holder in `ContentIds` (DEDUP.md section 3): its hash is never offered as the copy of a duplicate;
- not "missing" in the weekly check: an object of a held or due id that is gone is no loss;
- never adopted: its `o/<id>` is never rebuilt into an entry by the reconcile, and never counted as a stray;
- not a copy of a file: `alreadyHas` answers false for it;
- not uploaded again from a phone: a file whose ledger row names `o/<id>`, or whose own id is the id (D5), is left out of every plan (section 5.4).

### 3.7 What a writer writes

- **A tombstone:** `{"v":2,"k":"del","id":<id>,"at":<at>,"pa":<pa>}` and no other field, with
  `at = max(now, G + 1)`, where `G` is the greatest `at` of any entry of the id in the view the writer read (rebuilt entries included; see section 17, Q2),
  and `pa = at + hold`, or `pa = at` for "Erase now" and "Erase those today".
- **"Erase now"** for a held id: a second tombstone with `at = max(now, the winning tombstone's at + 1)` and `pa = at`.
- **Put back:** the entry the view shows for the id (the version 1 winner among its entries), written again as a plain version 1 line, every field as it was except
  `at = max(now, the winning tombstone's at + 1)`.
- **Any other entry** a writer writes for an id that is held or due in its view (an upload after "Back up again") takes the same `at` rule as a put back (section 17, Q15).
- These rules keep the order when two devices' clocks are a little apart: a tombstone is always later than every entry its writer saw, an undo later than the tombstone.
- Tombstones go through the index journal (`CloudIndex`: the sealed journal, then a segment, the same numbering) and **a removal uploads its segment at once**, not at
  the next 200 files.
- **A writer never writes a `v` 2 line under a `gcb` 1 marker** (section 4).
- Nothing is ever removed from the index: entry and tombstone lines stay (D8).

## 4. The marker `repo.json`

A bucket that holds a tombstone has its marker raised to `"gcb":2`, so that **every reader and writer of version 1 refuses the bucket** ("made by a newer version")
instead of showing ghosts or uploading a deleted photo again. No other bucket changes (D2).

Why a bump: a version 1 reader skips a `v` 2 line (not damage), keeps showing the old entry, and at its weekly check counts the erased object as a loss and **uploads the
file again** if it is still on that phone. The only rule every version 1 reader already honours is the marker: a `gcb` above 1 is refused before the index is read or
anything is written (Kotlin `verifyRepository`, `CloudReader`, `CloudSetup`; Swift `CloudRepo.isNewer`; the viewer's `library.js`; Rust `Error::Newer`), and such a marker
is never written over.

- **New repositories are still made with `"gcb":1`.**
- **The first removal raises it.** Before the first tombstone is written, the writer reads `repo.json`; when it says 1 it writes `{"gcb":2,"check":<check>}` (the same
  `check` as version 1, CLOUD_BACKUP.md section 2) and reads it back. **Unlike version 1, this read-back is a gate: it must parse as strict JSON and say `gcb` 2, or the
  removal stops** and no tombstone is written (nothing else guards against an old writer). Then the tombstone segment is uploaded. A kill in between leaves a `gcb` 2 bucket
  with no tombstone: harmless.
- **A reader of format 2 accepts `gcb` 1 and 2 and refuses 3 and above.** The version 1 rule for a marker that says a newer version in any spelling (CLOUD_BACKUP.md
  section 6, step 7) now reads "a `gcb` above 2": such a marker is refused and never written over.
- **A marker is never lowered.** A repair (a missing or damaged marker, once `k` opens) writes the highest version this device has seen for the repository: its own saved
  `format` in `cloud-state.json`, the version the marker's text says when it says one, and 2 when the index holds a `v` 2 line. A reader that finds a `v` 2 line under a
  `gcb` 1 marker (an old app repaired a lost marker) writes 2 again at its next run (section 17, Q6 and Q17). Writing 2 over 2 is a no-op.
- **What does not change:** the key object (its plaintext is still `0x01 || M`: its first byte stays 1 under `gcb` 2, so CLOUD_BACKUP.md's "equal to `gcb`'s" no longer
  holds), the container header (version byte 1), every HKDF label (`gcb1/...`), the ids, the AAD, the share manifest and SigV4. In the code `CloudFormat.VERSION` stays 1;
  new constants `MARKER_MAX = 2` and `LINE_MAX = 2`. A check that compares a marker's version with 1 to say "this is our repository" (the setup's "already this
  repository") must accept 2.
- **What a version 1 reader does** (Kotlin, Swift, the viewer, Rust): refuses the whole bucket with its "newer version" words and writes nothing; it shows no library until
  it is updated. That is the price (D2), and the release order (section 14) updates every reader before any device can write a tombstone. Share links are not affected: the
  share viewer reads `s/<shareId>`, never `repo.json`.
- **Alternatives that were rejected:** a `v` 1 tombstone with unknown fields (old readers show a photo with no name); compaction with `replaces` to drop the entry (another
  phone cannot tell "deleted on purpose" from "never uploaded" and uploads it again, and no compaction exists yet); `v` 2 lines under `gcb` 1 (ghosts and re-uploads).

## 5. Applying a removal

### 5.1 The queue on the phone

A removal is first a row in a local queue file, `cloud-removals.json` in `Host.keep`, sealed and stamped like the index journal (a queue of another destination or key is
forgotten). Rows carry the ids, the hold and a state:

- `QUEUED`: saved; the items leave the Cloud library's grid at once, before the bucket is reached. `cancel` removes rows in this state.
- `MARKED`: the tombstone segment is uploaded.
- gone: the ledger, the caches and the restore queue are settled.

Put back rows go through the same queue. The two durable facts that drive everything are this file and the index.

### 5.2 The steps, in order

A removal is applied by one function, run by a worker on an unmetered network (D12), chained after each backup run and at app start:

1. Enter `BackupRunning.global` with `tryEnter`. When a backup or a restore is inside, wait: the request runs when that run ends (the worker chains it) or at the next app
   start. A backup started while a removal runs gets "A removal is finishing" and its normal retry.
2. Read `repo.json` and check that `k` opens to this phone's key, as a run does (CLOUD_BACKUP.md section 6, step 7). A newer format, a different backup or no consent
   ends it with the existing words, and nothing is queued or written.
3. Raise the marker to 2 if it says 1, with the mandatory read-back (section 4).
4. Read the index whole, fresh from the bucket, and make the view.
5. For each `QUEUED` row: write its tombstones (or, for a put back, its entries) by the rules of section 3.7, upload the segment at once, mark the row `MARKED`.
6. For each `MARKED` row: settle the ledger (`markRemoved` for every row whose `dest` is `o/<id>`; `unremove` for a put back), end the restore queue's rows of the ids
   (section 9), drop the caches of ids that are due, then drop the row.
7. Purge what is due (section 6).

Each step is safe to repeat. A kill after the segment upload and before the row is `MARKED` writes the tombstone again at the next run with a later `at`; the second one is
merged away (it only moves the purge time later).

### 5.3 Other devices, and the mandatory read

- Another phone learns of a tombstone at its next read of the index.
- **For a `gcb` 2 repository, a run that has something to upload must read the index whole first** (in version 1 the read is optional and only for duplicates). If it
  cannot, the run ends as "could not reach the bucket" and uploads nothing: uploading blind could put a deleted photo back (section 17, Q7).
- Ledger rows on that phone whose object is held or due move to `removed` (section 5.4).
- Links made on another device are not known here (the list of links is local): the sheet's link warning covers this phone's links only.

### 5.4 The ledger's `removed` table and the planner

- A new table, never a new state in `copied`: `removed(target, key, size, modified, dest, at, PRIMARY KEY(target, key))`. Every reader of `copied` (photo marks,
  `LocalMatch`, Free up space) therefore cannot take a deleted row for a backed-up one.
- Migration: database version + 1, `CREATE TABLE IF NOT EXISTS removed` in both `onCreate` and `onUpgrade`; no data is rewritten; a downgrade leaves the table unused.
  `clear(target)` empties it too.
- Port methods of `BackupLedger` (no default implementations for the writes): `removed(target): Map<String, BackupRemoved>`; `markRemoved(target, dest, atMs): Int`, one
  transaction that moves every `copied` row with that `dest` into `removed`; `unremove(target, dest): Int`.
- The planner: **a source with a `removed` row of its own size and modified time is left out** and counted (`BackupPlan.removed`). A `copied` row whose object the target
  says is removed (another phone's tombstone, `KeyedTarget.removed(record)`) is left out too, and the engine settles it with `markRemoved`. **An edited file** (a new size
  or time) has a new id and is a new file: it is backed up.
- "Back up again" (a local photo's info sheet) is `unremove`, after which the file is planned as usual.
- The run's closing words gain "N items you deleted from the backup were left out."

### 5.5 Concurrency and idempotency

- Applying the queue and purging both run inside `BackupRunning.global`; never beside a backup or a restore.
- A second tombstone for an id is merged away; a put back twice writes two equal entries; a marker of 2 over 2 is a no-op; erasing a version that is gone is a `404`
  taken as done. Two devices purging at once is harmless.

## 6. The purge

### 6.1 When it may run, and what it may name

The purge is a function of a fresh index and a fresh listing. It keeps no state. It may erase a name only when **all** of these hold:

1. The marker is one this reader accepts and `k` opens to this phone's key, checked in this run.
2. The index was read whole in this run, from the bucket (not the saved list), and its view has **no unreadable segment, no gap and no bad line**.
3. The id is **due** in that view, by this phone's clock (section 17, Q1).
4. The name is in a listing read in this run, and **its listed last-modified time is not after the winning tombstone's `at`** (an object written again after
   "Back up again" is left alone; section 17, Q3).
5. The name is the prefix followed by `t/<id>` or `o/<id>`, with `<id>` 64 lower-case hex characters. `k`, `repo.json`, `x/` and `s/` cannot be reached by this code.

Per id, `t/<id>` is erased first, then `o/<id>`. One function builds the name from a kind and an id (`Purge.erase(kind, id)`, kind `o` or `t`) and it is the only caller
of the bucket's erase request; `S3Client.delete(name)` is removed. A source scan fails if any other file names `erase(` or sends a `DELETE` other than the multipart abort.

### 6.2 Erasing for good: versions

- **B2** keeps every version: a delete by name only **hides** the file (it needs `writeFiles`) and the old version is still stored and billed. To erase for good the purge
  lists the versions of the exact name (`ListObjectVersions` with the name as prefix, keeping only versions and delete markers whose key equals the name exactly) and sends
  a `DELETE` with each `versionId`, delete markers included. That needs `deleteFiles`.
- **A key that cannot erase:** a `403` on a versioned delete falls back to the delete by name (a hide), records "this key cannot erase" in `cloud-state.json`, and the held
  list shows the banner of section 13.1. The library never shows the items again either way. The words never say "erased" on this path.
- **S3 without versioning, and R2:** the version list shows one version or is not implemented; the delete by name is final.
- **S3 with versioning:** the same path as B2.
- A B2 lifecycle rule "keep only the last version" erases hidden files after a day, and is the advice for keys without `deleteFiles`.
- The request shapes for B2 are taken from its documentation as CLOUD_BACKUP.md records it; `tools/b2-check` must confirm them on a real bucket before release (stage 8).

### 6.3 Resuming and two purgers

A purge killed half way simply erases the rest next time: it reads the index and the listing again and names what is still there. Two devices purging at once both
succeed: a delete is idempotent and a `404` is taken as done.

## 7. Shared content (duplicates)

- One index entry per object. Sharing exists only in ledger rows (on any phone) that name another file's object (DEDUP.md section 3). No reference count is kept in the bucket.
- **Deleting an item deletes that content for every file recorded as held by it**: on this phone every row whose `dest` is `o/<id>` moves to `removed`; other phones do the
  same when they read the tombstone.
- **A twin file with no row yet is uploaded as an item of its own** (D5: no suppression by hash). A held or due id is never a holder, so its hash is never matched.
- Chunks live inside one object and are never shared between objects, so erasing an object never touches another's bytes.

## 8. Share links

- **Tier 1** links (presigned addresses, CLOUD_BACKUP.md 13.12, WEB_SHARING.md section 4) cannot be cancelled: while an item is held its links work; once it is erased its
  addresses answer `404` and the viewer shows that item as unavailable; the rest of the link works.
- **Tier 2:** the service hands out addresses of objects; the same holds. Cancelling a whole link stays a separate action in Share links.
- The sheet finds the affected live links **made on this phone** by opening each live link's manifest with its saved `S` (one `GET` per live link) and offers "Erase those
  today" (`pa = at` for those ids), which ends access to exactly those items in both tiers. A link is never cancelled automatically: it may hold other photos (D10).

## 9. Restore queue, saved copies and thumbnails

- A removal is not applied while a restore runs (`BackupRunning.global`). When it is applied, the restore queue's rows that name its ids end as a new
  `RestoreWhy.DELETED_FROM_BACKUP` ("Deleted from the backup") and are never retried. A held item is restored by putting it back first.
- Thumbnails, saved copies and cached chunks (`ThumbStore`, `SealedStore`, `ChunkCache`) are kept while an id is held (the held list shows thumbnails). When an id is due or
  erased they are dropped; every library read sweeps ids that are neither live nor held. Another phone keeps its cached copy until its next read (section 16).

## 10. Key capabilities, consent and logging

- A key needs `listFiles`, `readFiles` and `writeFiles` as today; `deleteFiles` only to erase for good on B2. The setup's help text gains one sentence saying so.
- Network only through `net/` and the consent the bucket already has. The consent sheet's list of what is sent gains "requests to delete items you chose".
- Android needs no new permission; the phone side of a delete uses the existing system Trash request.
- Logs carry counts and states only, under the tags `Removals` and `Purge`: "run: marked=12 putBack=0 erased=40 cannotErase=false". Never an id, a name, a folder, a link id
  or exception text.

## 11. Free up space for the bucket (F1)

F1 reuses the drive's Free up space engine (store, states, Trash, Put them back, Freed up) with a second `CopyReader` for a bucket. It never writes to the bucket.

- **Where:** Utilities tab > Free up space, the same screens as for a drive. With a bucket as destination the refusal page is replaced by the flow.
- **Verified**, per item (all must hold; the full list is section 12.1): a ledger row for the current bucket with the file's size and time; the file not changed today; the
  phone's original bytes hashed now; a **live** index entry of the row's object with that hash and size, from an index read from the bucket in this check (not the saved list);
  the object's first 2,088 bytes read now, with the exact total length and a metadata block that opens with this phone's key and names this id.
- `BucketCopyReader.read` answers `CopyRead.Read(Fingerprint(size, h256))` only for a whole copy, so the existing checker's comparison with the phone's original decides; every
  other answer is `Missing`, `OtherSize` or `NotChecked` and keeps the photo. `FreeUpFactsReader` reads only `copied` rows of the cloud target. The volume rules are skipped
  for a bucket. `FreeUpDestination` is the cloud target id and the repository's stamp.
- **A check is valid for 24 hours.** Before each batch is moved, every object is looked at again (`HEAD`, exact length) and the new index segments are read: a tombstone
  written meanwhile keeps the photo.
- **Removal is the system Trash**, in batches of 200 that the user confirms in the system's own dialog. "Put them back" and Trash's 30 days remain. No path empties Trash.
- Entries with no checksum (found again after a lost ledger) are kept, with the reason shown, until "Check by downloading" exists (D11, stage 9). The verification level is the
  hash against the index entry plus a head read of the object; a full download is an optional later check (D4).

## 12. The guards

### 12.1 F1 removes a local file only when all of these hold

1. The destination is the current bucket, and the check was made for this target and stamp at most 24 hours ago.
2. A row in `copied` (never `removed`) with the same size and time as the file now; the file's MediaStore generation is the one read before and after hashing.
3. The SHA-256 of the phone's original bytes equals the `h256` of the **live** entry of the row's object; that entry is not rebuilt, has a hash, and has the file's size.
4. The index was read whole from the bucket in this check, with no unreadable segment, gap or bad line, under a marker this app accepts and a key object that opens to this
   phone's key.
5. The object's first 2,088 bytes were read now: a `206`, a total of exactly `objectLength(size)`, a block that opens with this key and names this id.
6. The id is not held, not due and not in the lost list. Before the move, a `HEAD` of the exact length again and the new segments read again.
7. The removal is the system Trash, in batches the user confirms.

What this does not prove: that every byte of the object is still intact at the provider (the provider checked each part's hash at upload; the object is not downloaded again).
"Check by downloading" (stage 9) closes that for those who want it.

### 12.2 F2 erases an object only when all of these hold

1. A tombstone exists only because `Removals.request` was called from the confirmed sheet (a source scan allows one caller of the tombstone writer besides tests).
2. The marker read back as 2 before the first tombstone, so no old app can upload or adopt around it.
3. The purge sees the tombstone as the winner in a fresh, whole, undamaged index, and `pa` has passed by this phone's clock (section 17, Q1).
4. The object's listed last-modified time is not after the tombstone's `at`.
5. Only `t/<id>` and `o/<id>` can be named.
6. A tie, damage or doubt keeps the photo. The hold is 30 days by default; "Erase now" needs the typed count when no copy is on this phone (D6).
7. Deleting on the phone never reaches the bucket unless the tick box was ticked for that one action (D3).

## 13. The words (UK English)

### 13.1 Delete from backup

**Where it is:**
- Cloud library, selection bar: beside Restore and Share link, a "Delete" action (bin icon). Opens the sheet below.
- Cloud viewer, overflow menu: "Delete from backup...", the same sheet for one item.
- Phone gallery delete (grid and viewer), phone-only by default (D3): the existing "Move to Trash" confirm gains one tick box, shown only when a bucket is the destination
  and at least one chosen item is backed up there: "Also delete from the backup" (off every time, never remembered).
- Cloud library overflow menu, and a row at the top of the Trash screen: "Deleted from backup (N)" opens the held list.

**The sheet:**
```
Delete 12 items                                   [heading]
( ) From the backup only
    They leave your bucket's library on every device. Copies on this phone stay.
( ) From the backup and this phone                [shown when at least 1 is on this phone]
    Also moves the 9 that are on this phone to Trash.
12 items, 1.4 GB. Kept in "Deleted from backup" for 30 days, then erased from the bucket.
! 3 of these are not on this phone. After 30 days they cannot be got back.     [only when true]
! 2 of these are in links you shared. People with the link can open them until they are erased.
  [ ] Erase those 2 today instead (no undo)                                     [only when true]
[Cancel]                                   [Delete 12 from backup]
```
- No choice is preselected when any item is not on this phone; otherwise "From the backup only" is. "From the phone only" is not in this sheet: it is the gallery's own delete.
- Extra lines, each only when true: "This is a large part of your backup (N of M)." (more than 500 items, or more than a quarter of the library); "4 are favourites"
  (favourites are not skipped); on the first delete in a bucket (the marker is 1): "After this, older versions of the app on your other devices must be updated to open this backup."
- After Delete: a snackbar "12 items deleted from the backup" with "Undo" (a cancel while the row is queued, a put back after). The same undo is always in "Deleted from backup".

**The held list ("Deleted from backup"):** a grid like the Trash screen. Each tile: thumbnail, "Erased in 12 days". Top line: "Items here are erased from your bucket after
30 days." Selection actions: "Put back in backup", "Erase now". Overflow: "Erase all now". The erase confirm: "Erase 12 items from the bucket? This cannot be undone. 3 of
them are not on this phone." Buttons Cancel / Erase. **Type to confirm, in one place only** (D6): "Erase now" or "Erase all now", when any chosen item has no copy on this
phone, asks the user to type the number of items. Empty: "Nothing is waiting to be erased."

**States:**
- A backup or restore running: the request is saved; a card in the Cloud library: "12 items will be deleted from the backup when the backup has finished." with "Cancel".
- Offline, metered or the bucket unreachable: the same card, "...when your bucket can be reached."
- A key that cannot erase (found at the first purge): a banner in the held list: "This key cannot erase files. The items are hidden in your bucket but still stored. Use a
  key that can delete files, or add a lifecycle rule in Backblaze that keeps only the last version."
- A bucket of a newer format, a different backup, no consent: the existing `CloudWhy` words; nothing is queued.
- A local photo deleted from the backup: the "not backed up" mark, and in its info sheet "Deleted from the backup on 30 Dec. Not backed up again." with "Back up again".
- A restore queue row of a deleted id: "Deleted from the backup".
- TalkBack: the sheet's title is a heading; the two choices are radio buttons whose description includes their second line; warnings are read before the buttons; the
  confirm button's label carries the count; held tiles read "IMG name, photo, erased in 12 days"; "Put back in backup" and "Erase now" are also custom actions on each tile.
  The snackbar is announced.

### 13.2 Free up space for the bucket

1. **Choose.** Title "Free up space". Line: "Removes photos and videos from this phone that are safely in your bucket. They stay in your backup." Options as for a drive:
   Older than [30 days] (7, 30, 90, 365; never under 7), Photos and videos / Photos / Videos, folders, "Include favourites" (off), "Include private folders" (off). Numbers:
   "1,240 items, 18.2 GB can be checked". Button "Check with your bucket". Under it: "Uses an unmetered network. Nothing is removed in this step."
2. **Check.** "Checking 212 of 1,240 with your bucket" with a bar and a "Stop" button. It runs in `FreeUpWorker`, so it survives leaving the screen.
3. **Result.** "1,198 items (17.6 GB) are verified in your bucket." "42 kept" with reasons, each a row that opens the list. Line: "To see them on a new phone you need
   your recovery code." Button "Move 1,198 to Trash".
4. **Done.** The existing Freed up screen: "Moved to Trash. Android empties Trash after 30 days. To get the space now, delete them in Trash." "Put them back" stays.

**Kept, with the words shown:** "Not backed up yet"; "Changed since it was backed up"; "Newer than 30 days"; "Favourite"; "In a private folder"; "In an album, tagged or
dated in Photos"; "The copy in the bucket is not the same file"; "Could not be checked with the bucket"; "Its backup entry has no checksum yet"; "Deleted from backup".

**Refusals before anything starts**, in this order, each a plain page with one action: no consent for the bucket; Photo locations permission off (without it the phone cannot
read the original bytes); a backup, a restore or a removal running ("A backup is running. Try again when it has finished."); offline or metered ("Connect to Wi-Fi to check
with your bucket"); the bucket refuses the key, is of a newer format or holds a different backup (the existing `CloudWhy` words); the index has unreadable segments or gaps
("Your backup's list has a problem. Back up once to repair it, then try again").

**Empty:** "Nothing to free up. Every item on this phone is newer than 30 days, not backed up yet, or kept by your choices." **TalkBack:** the drive screens' semantics
(progress announced every tenth, not each item); the result's two numbers are one sentence; each kept reason is a button with its count.

## 14. Readers and release order

| Reader | What changes |
|---|---|
| Kotlin (`:cloudcore`) | `CloudEntry.parseLine` gains a tombstone line; the merge becomes a view of live, held and due ids at a clock; `CloudIndex` journals and flushes tombstones; the marker 1 or 2, never lowered; the reconcile, `alreadyHas`, `ContentIds` and the planner leave held and due ids out; `S3Client.versions(name)` and `S3Client.erase(name, versionId?)`; `Purge`, `Removals`, `CopyCheck`; the restore ending; cache sweeps |
| Swift (`ios/GalleryCore`) | Line kinds, the view, the marker, the weekly check and the engine (not missing, not adopted, not uploaded, the mandatory read), the ledger's `removed`. The delete screens come later (D7) |
| The viewer (`web/viewer/lib`) | Line kinds, the view, marker 2 accepted and 3 refused; the library page hides held and due ids. Read-only: no delete |
| Rust (`rust/core`) | Line kinds, the view, marker 2. Read-only |

**Release order:** every reader (the four above, and the reading half of the Kotlin core) ships to every device and to the web viewer **before** any build that can write
a tombstone.

**Vectors:** `vectors/lines2/lines.json` (line verdicts) and `vectors/lines2/merge.json` (views at a clock) are plaintext and written by hand; `tools/vectors/lines2.mjs` is a
reference of sections 3.2 to 3.5 that checks every case. Each reader runs both files. A sealed `vectors/repo2/` (a `gcb` 2 bucket with live, held and due items) is to be
made by Kotlin once the core is built; `vectors/repo/` stays byte for byte as it is.

## 15. What the tests must hold

Each line here fails if the behaviour is removed, and each layer is mutated once to prove its tests bite.

| Layer | Tests | Mutate once |
|---|---|---|
| Lines and view | every case of `vectors/lines2/`; a tie goes to the entry; a damaged tombstone deletes nothing | flip the tie; treat damage as a tombstone |
| Marker | 2 accepted, 3 refused, never lowered, the read-back must say 2 before the first tombstone, a repair writes the highest seen | let a failed read-back pass |
| Removals | a kill after each request (marker, segment, ledger) and a run again give the same end state; cancel; put back; a queue of another stamp is forgotten; busy under a backup or restore | skip the marker step |
| Purge | erases exactly the due ids' `t/` then `o/`; never a held or live id; never with an unreadable segment, a gap or a bad line; never an object modified after the tombstone's `at`; the versions path, the hide fallback, the R2 path; killed mid-way then finished; two purgers | drop each condition of section 6.1 in turn |
| Name guard | the erase function can only make `o/<64 hex>` and `t/<64 hex>` under the prefix; one caller | add a second caller |
| Engine | a removed file is not planned, an edited one is; another phone's tombstone settles the row and uploads nothing; a `gcb` 2 run with an unreadable list uploads nothing; a held id is not adopted, not lost, not a holder | make `alreadyHas` true for a held id |
| Ledger | an upgrade from the shipped schema keeps every row; `markRemoved` is atomic; marks and counts ignore `removed` | leave the row in `copied` |
| F1 | each guard of section 12.1 frees nothing when it fails | remove each guard in turn |
| Screens | the sheet's numbers, the warnings, the typed count, the queued card, the banner, the empty states, the TalkBack labels | preselect a choice when an item is not on the phone |
| Readers | Swift, the viewer and Rust run `lines2/` (and `repo2/` once it exists); an old parser refuses `repo2/` | flip the tie |

## 16. Limits

- **The name and date of an erased photo stay in the encrypted list** until a compaction is built (D8, stage 10): entry and tombstone lines are never removed.
- Another phone keeps its saved copy and thumbnail of a deleted item until its next read of the index.
- F1 does not prove that every byte of an object is intact at the provider (section 12.1).
- A B2 key without `deleteFiles` can only hide: the hidden versions stay stored and billed until a lifecycle rule or a key that can delete removes them.
- Tier 1 links cannot be cancelled; links made on another device are not known to this phone.
- A device that is not updated loses access to the whole backup after the first delete (D2).

## 17. Decisions, and open questions

**Decided by the owner** (the recommended answers): D1 a hold of 30 days, choices 7, 30 and 90, never under 7. D2 the marker is raised to `gcb` 2 at the first delete. D3 the
gallery's delete stays phone-only, with a tick box "Also delete from the backup", off every time. D4 F1 checks the hash against the index entry and reads the object's head;
a full download is a later option. D5 a deleted item suppresses only files recorded as held by its object and files with its id; an identical file with no record is backed up as
a new item. D6 type to confirm only for "Erase now" when an item has no copy on this phone. D7 the iPhone gets the reader and writer rules now, the delete screens later. D8
compaction later. D9 no album lock. D10 items in a shared link keep the hold, with a warning and a tick box to erase them today. D11 entries with no checksum are kept in F1.
D12 unmetered only. D13 this new file now; CLOUD_BACKUP.md gets short pointers after the package split.

**Open questions** (found while writing this spec; not answered here):

- **Q1. Which clock decides "due".** The design's guard says a clock more than 15 minutes wrong cannot sign a request at all, so `pa` judged by the phone's clock is safe.
  CLOUD_BACKUP.md section 7 says otherwise: after `RequestTimeTooSkewed` or `RequestExpired`, and after any `403` whose `Date` is more than five minutes from the signing time,
  the client signs the next try with **the bucket's own `Date`**. So a phone whose clock is days ahead can still list and delete, and would judge held ids due early. The
  same holds for the `at` a writer stamps. What clock must a purger and a writer use?
- **Q2. The tombstone's `at`.** The design says `max(now, the winning entry's at + 1)`. Under the merge rule (the greatest `at` of every entry decides, rebuilt ones included)
  a rebuilt entry later than the shown full entry would beat such a tombstone, and the delete would not take. This spec writes `G + 1` with `G` the greatest `at` of any
  entry of the id (section 3.7). To be confirmed.
- **Q3. The last-modified guard.** On a versioned bucket, is it the current version's time, or must no version be later than the tombstone? And it compares the provider's
  clock (the listing) with the writer's (`at`): with clocks apart the guard can let a just-written object through (the view's own rule still keeps that id live once its
  entry is written).
- **Q4. After a hide.** Once a key without `deleteFiles` has hidden an object, a plain listing no longer shows it, so a later purge with a key that can erase would not find
  it unless it lists versions. Is "this key cannot erase" per bucket or per id, and does a later purge list the versions of every due id?
- **Q5. The read-back gate and caching proxies.** Version 1 made the marker's read-back informational because a caching proxy can answer the old text for a while. Here it
  is a gate. When it says 1, does the row stay `QUEUED` for the next run, and with what words?
- **Q6. The repair window.** A phone with no saved `format` (a new phone, a cleared state) repairs a missing marker as 1 before it reads the index, and the design has it
  write 2 "at its next run". Until then an old app can open the bucket. Should a repair read the index first, or the run that finds the `v` 2 line raise the marker in the
  same run and behave as `gcb` 2 from there?
- **Q7. "Read the index whole" with damage.** Does an upload run of a `gcb` 2 repository stop on an unreadable segment, a gap or a bad line (one may hold a tombstone), or
  only when it cannot fetch the index? Related: the weekly check calls a live entry whose object is gone a loss and uploads the file again, which is the deleted photo coming
  back when its tombstone is in a part that cannot be read.
- **Q8. A file with no ledger row whose id is held or due** (a new phone, a lost ledger). D5 says it is not uploaded, and `alreadyHas` answers false; how is it recorded so
  that the planner leaves it out (a `removed` row made from the view)?
- **Q9. Put back of a due item.** The held list shows an item until it is erased, so a due item can be put back. A purge on another device that read the index before the
  put back erases the objects anyway: the entry is live with no object, a loss at the next weekly check, uploaded again only if a phone still has the file. Is put back of a
  due item allowed, and should it check the objects afterwards?
- **Q10. Unknown kinds and the purge.** By the rules a `v` 2 line of an unknown kind, or a `v` 3 line, is not damage, so a purge goes on beside it (the vectors encode this
  plain reading). A later kind that changes what is deleted would be invisible to an older purger under the same `gcb` 2. Should a purge refuse when any newer line is
  present, or must every kind that affects deletion raise the marker?
- **Q11. A tombstone with no entry** is held or due by every rule, but the held list (an entry and its purge time) has nothing to show. Is it counted in
  "Deleted from backup (N)"?
- **Q12. `-0`.** The JS strict reader reads `-0` as the integer 0; the JVM `org.json` the Kotlin tests use stores it as the decimal `-0.0` (checked), so Kotlin calls it
  damage; Android's own `org.json` is believed to store an `Int` 0. This already splits version 1 readers for every integer field and applies to `at` and `pa`. Which
  verdict? No vector encodes it.
- **Q13. Exact kinds.** `"DEL"`, `"del "` and `""` are newer kinds by the rule and are skipped without a word. Intended?
- **Q14. The link warning's words.** The sheet in the design says "in links you shared"; the design's multi-device rule says the sheet says "links made on this phone".
  Which words?
- **Q15. "Back up again".** The design gives the `at` rule for a put back only. This spec applies it to every entry written for an id that is held or due in the writer's view
  (section 3.7), so an upload after "Back up again" from a phone whose clock is behind still beats the tombstone. To be confirmed.
- **Q16. `vectors/repo2/`.** The design describes three originals, "one live, one held, one due and already erased", and a purge list of "exactly two names". If the due
  item is already erased a purge has nothing to name; for two names the due item's `o/` and `t/` must still be in the bucket. Which is meant?
- **Q17. Which `v` 2 line raises a `gcb` 1 marker.** This spec reads the design's "a `v` 2 line" as any line whose `v` is the integer 2: a tombstone, an unknown kind or a
  damaged one. To be confirmed.
- **Q18. A lost put back.** A put back writes only an index line, so the object keeps its old last-modified time. If the segment that holds the put back is
  lost and it was the highest-numbered one, no gap shows (CLOUD_BACKUP.md section 5, "What a gap cannot say"), the reconcile rebuilds nothing (older entries still
  name the object, and a held or due id is never adopted), and the id reads as due again: every condition of section 6.1 holds, and the purge erases an item the
  user put back. The phone that put it back then moves its ledger row to `removed` again without a word. What guards against this?
