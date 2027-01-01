# Cloud backup: deleting (format 2)

Written 30 Dec 2026 (branch `feat/delete-spec`), revised the same night after a review. This is the spec that deleting from a bucket backup is built to.
The format 2 readers (the viewer, the iPhone core, Rust) are being built on their own branches; none is on the trunk yet, and nothing that writes a tombstone is built.
Free up space for the bucket (F1, section 11) is built on branch `feat/free-up-bucket`, in Kotlin through the cloud package's facade (`CopyCheck`), against today's version 1
index: it writes nothing to the bucket, reads no tombstone and pauses on any line of a newer format (a tombstone line is one), so "Deleted from backup" is not reached yet.
A review round (30 Dec) made the look after a move never silent, looked again right before each dialog, and kept every surface from vouching for a copy gone since.
A third round made a read of the list that fails part way spoil the session instead of being skipped, and gave the photos no look can vouch for a way out of Trash.
It adds to the version 1 format of [FORMAT.md](FORMAT.md) and changes none of its bytes: a bucket nobody deletes from stays a version 1 bucket.
The owner's decisions D1 to D13 (section 17) are settled; section 17 also keeps the questions this spec raised, each with where it is now answered.

Two features share it:

- **Delete from backup** (F2): the user removes items from the bucket's library on every device. A **tombstone line** in the index hides them at once; the objects are
  kept for a hold of 30 days ("Deleted from backup") and then **erased** by an updated Android device (the iPhone core gets the reader and writer rules now and the
  purge with its delete screens later, D7). Undo is a new ordinary entry that is later than the tombstone.
- **Free up space for the bucket** (F1): the drive's Free up space flow, with the bucket as the place a photo must be safely in before it leaves the phone.
  It writes nothing to the bucket; it reads the tombstones so that it never frees a photo the user deleted from the backup.

Plaintext vectors for the line, view, writer and marker rules are in `vectors/lines2/` (section 14), checked by `tools/vectors/lines2.mjs`.

## 1. What version 1 does today

- Deleting a photo on the phone moves the file to the system Trash. **The bucket is never touched** (FORMAT.md section 9: "Version 1 never deletes from the bucket").
- The bucket is add-only: `S3Client.delete` has no caller, `BucketBackupTarget.delete` answers false, and nothing is ever removed from the index (FORMAT.md section 5).
- Free up space refused a bucket as its destination (`FreeUpRefusal.CLOUD_DESTINATION`) until F1 (section 11, branch `feat/free-up-bucket`); that value now means a
  bucket whose saved settings or key cannot be used now.
- So "delete from the phone only" exists, "free up space for the bucket" exists on that branch, and "delete from the backup" does not.
- A version 1 reader **skips** a line whose `v` is above 1 (not damage). The Kotlin core, the iPhone core and the viewer **refuse the whole bucket** when `repo.json`
  says a `gcb` above 1, before they read the index or write anything; Rust has no marker reader at all before format 2. Format 2 is built on that refusal (section 4).

## 2. Terms

| Term | Meaning |
|---|---|
| entry | A version 1 index line: one file's metadata (FORMAT.md section 5) |
| tombstone | A format 2 index line that says an id was deleted from the backup, when, and when its objects may be erased (section 3.1) |
| the view | What a reader derives from every line of the index for each id at a given clock: live, held or due (section 3.4) |
| held | A tombstone decides the id and its purge time has not come: hidden everywhere, objects kept, can be put back |
| due | A tombstone decides the id and its purge time has come: hidden everywhere; the objects are erased a day later (section 6.1) |
| erased | The id is due and its objects `o/<id>` and `t/<id>` are gone from the bucket. Not a state of the index: the listing tells it |
| removal | A user's request to delete items from the backup, kept in the phone's queue until it is applied |
| purge | The step that erases the objects of due ids. The only code that deletes from a bucket |
| put back | Undo of a removal: the thumbnail and then the entry are written again, later than the tombstone |

Times are milliseconds since 1970-01-01 UTC, as everywhere in the format.

### 2.1 The clock

A phone's clock can be days wrong and still reach the bucket: after `RequestTimeTooSkewed`, and after a `403` whose `Date` is more than five minutes off, the client signs
its next try with the bucket's own `Date` (FORMAT.md section 7). So no rule here trusts the phone's clock alone.

- **The bucket clock** is the `Date` header of the latest response **from this bucket** in this process, plus the time since that response on a monotonic clock that keeps
  counting while the device sleeps (`SystemClock.elapsedRealtime` on Android, `mach_continuous_time` on Apple systems; not `System.nanoTime`, `mach_absolute_time` or
  `ProcessInfo.systemUptime`, which stop in sleep). A valid `Date` is an HTTP-date of RFC 9110 (section 5.6.7: the IMF-fixdate form, and the obsolete RFC 850 and asctime forms); a response without one leaves the
  clock as it was. A step that needs it and has none yet makes its first request before it decides anything. **With no valid `Date` at all, only the steps that need the
  clock wait**: a tombstone, a put back, an entry for an id with a tombstone, a marker's `r` and the purge. A first backup goes on (an entry for an id with no tombstone
  takes the phone's time, and a new marker is `gcb` 1). A repair over tombstones writes `{"gcb":2,"check":...}` without `r` (section 4 treats it as "just raised").
  A removal waiting for this shows the queued card "Waiting for your bucket to give its time".
- **The writer clock is the bucket clock.** Every `at` and `pa` and the marker's raise time `r` are written by it. The phone's own clock is not needed for order: `G + 1`
  and a tombstone's `at + 1` already put each write after what its writer saw. (An upload of an id with no tombstone keeps version 1's phone time.)
- **The purge clock** is the earlier of the phone's clock and the bucket clock. "Due for a day" and the marker's day (section 6.1) are judged by it.
- **The screens** ("Erased in 12 days", whether "Put back in backup" is offered, a tile's held or due state) use the bucket clock last seen in this process, or the
  phone's when none has been seen. Every put back looks at the objects before it writes anything (section 5.2), so a screen that is wrong cannot put back an erased item.
- A phone ahead of the bucket writes the bucket's times and erases by the bucket's; a phone behind it writes the bucket's times and erases by its own, later. Either way an
  item is held at least as long as the user chose.

## 3. The index lines of format 2

### 3.1 The tombstone line

A tombstone is one line of an ordinary index segment `x/<name>`: the same sealing, the same first line `{"seg":1,"seq":N,"replaces":[...]}`, the same numbering,
the same strict JSON and strict UTF-8 rules (FORMAT.md section 5).

```
{"v":2,"k":"del","id":"<64 lower-case hex>","at":1767000000000,"pa":1769592000000}
```

| Field | Type | Meaning |
|---|---|---|
| `v` | JSON integer, exactly 2 | The line's format |
| `k` | JSON string | The kind. `del` is a tombstone; it is the only kind format 2 defines |
| `id` | JSON string, exactly 64 characters of `0-9a-f` | The object id deleted (`o/<id>` and `t/<id>`) |
| `at` | JSON integer, 0 to 9,223,372,036,854,775,807 | When the tombstone was written, by the writer clock |
| `pa` | JSON integer, `at` to 9,223,372,036,854,775,807 | "Purge after": the id is due once the purge clock reaches it |

All five fields are required. Unknown fields are ignored, whatever their type. A tombstone carries no name, folder, size or hash.
A "JSON integer" is a number written with no fraction and no exponent (`5`, not `5.0`, `5e0` or `"5"`), as in version 1: types are checked, never coerced.
**`-0` is the integer 0** (it has neither), in every field of every line; a reader whose JSON library stores it as a decimal looks at the token itself.

### 3.2 Reading a line: the order of the rules

A reader classifies each content line of a segment after its first line (blank lines are ignored as in version 1) as **entry**, **tombstone**, **newer** (skipped,
not damage) or **damage**. The rules apply in this order and the first that fits decides:

1. The line is not strict JSON (FORMAT.md section 5: RFC 8259 only, no key twice however it is escaped, nesting at most 16 levels, nothing but JSON white space
   around the value, so a byte order mark or a no-break space before the `{` is damage), or it is not a JSON object: **damage**.
2. `v` is read. Missing, it is 1. Present and not a JSON integer (a string, `2.0`, `2e0`, `null`, a boolean), or outside the range of a signed 64-bit integer: **damage**.
3. `v` is above 2: **newer**, whatever else the line holds (a later format's line, never guessed at).
4. `v` is 1 or less (0 and negative numbers included): the **version 1 entry rules** decide, unchanged (FORMAT.md section 5): **entry** or **damage**. `k` and
   every other field version 1 does not know are ignored. So **a line without `v`, or with `v` 1, is never a tombstone**: `{"k":"del","id":...,"at":...,"pa":...}` has no
   `n` and no `s` and is damage, and a `v` 1 line with `k` `"del"`, `n` and `s` is an ordinary entry.
5. `v` is 2 and `k` is missing or is not a JSON string (a number, `null`, a boolean, an array, an object): **damage**.
6. `v` is 2 and `k` is a string other than exactly `del`: **newer** (a kind this reader does not know), whatever else the line holds. The comparison is of the string
   after JSON unescaping (`"del"` is `del`) and is exact: `"DEL"`, `"del "` and `""` are newer kinds.
7. `v` is 2 and `k` is `del`: a **tombstone** when `id` is a JSON string of exactly 64 characters of `0-9a-f` (after unescaping), `at` is a JSON integer of 0 or more
   within the 64-bit range, and `pa` is a JSON integer not below `at` within the 64-bit range. Anything else (a field missing, of the wrong type, an upper-case or short
   id, a negative `at`, a `pa` below `at`, a number past the 64-bit range) makes the line a **damaged tombstone**: damage, counted also on its own (section 3.5).

A damaged tombstone is damage like any damaged line. **It deletes nothing.** The line and view rules do not depend on the marker: a format 2 reader reads a tombstone under
a `gcb` 1 marker too.

### 3.3 The view: merging entries and tombstones

The segments that are read are those of version 1: every segment that opens and has a valid first line, except a segment whose number another segment lists in
`replaces` (FORMAT.md section 5), whether or not that other segment is itself replaced (with 3 replacing 2 and 4 replacing 3, only 4 of the three is read). Its
lines are taken in listing order: the segments in the order the provider lists them (ascending by key, as UTF-8 bytes), the lines of a segment in their order.
For each id, over its entry lines and its tombstone lines:

1. **No tombstone:** the id is **live** and the version 1 merge decides its entry, unchanged: an entry without `rb` beats one with `rb` whatever the times, then the
   greater `at` wins, and a tie goes to the entry listed first. The winner keeps its own `h256`; a winner without one takes the `h256` of the entry with the greatest `at`
   that has one (a tie going to the one listed first). This is **the entry shown**.
2. **The winning tombstone** of the id is the one with the greatest `at`; on a tie, the one with the larger `pa` (the later purge). Two tombstones equal in both are the same for every purpose.
3. **No entry:** the winning tombstone decides the id (section 3.4).
4. **Both:** compare the winning tombstone's `at` with **`G`, the greatest `at` of all the entries of the id, rebuilt ones included**. When the tombstone's `at` is greater,
   the tombstone decides the id. **When it is equal or less, the id is live** (a tie between an entry and a tombstone goes to the entry), and its entry is chosen
   among the entries alone as in step 1.

What follows from these rules:

- The `rb` rule applies among entries only. **A tombstone beats a rebuilt entry by `at` alone**, and a rebuilt entry later than the tombstone keeps the item live
  even when an older full entry is the one shown (a rebuilt entry carries its object's own upload time, so it says the object was written after the delete).
- A tombstone carries no hash and takes no part in the hash rule of step 1: a put back entry without `h256` still takes the hash of an earlier entry of the id.
- A held or due id still has an entry shown when any entry names it: that is what "Deleted from backup" shows and what a put back writes again.
- Whether an id is live, held or due **does not depend on the listing order**; only the version 1 tie between two entries with one `at` does.
- A tombstone for an id no entry names decides that id (its entry may be in a segment not read yet, or lost). It is purged like any other (section 13.1 counts it).
- A tombstone in a segment that another segment replaces is not read.

### 3.4 Live, held and due

At a clock `now` (section 2.1: the purge clock for the purge, the bucket clock for the screens and the writers), for an id that a tombstone decides:

- **held** when `pa` > `now`;
- **due** when `pa` <= `now` (a `pa` equal to `now` is due).

Every other id named by an entry is **live**. The hold is the user's choice of 7, 30 or 90 days (D1; 30 by default): `pa = at + days * 86,400,000`, stopping at the
largest 64-bit integer. "Erase now" and "Erase those within a day" write `pa = at`, so the id is due as soon as it is written; its objects go a day later (section 6.1).

### 3.5 Damage, and newer lines

Damage is counted as in version 1, with tombstones inside the same units:

- A segment that does not open, has no valid first line or is not valid UTF-8 counts once as **unreadable**; a number no segment carries is a **gap**.
- **Each damaged line** of a segment that is read counts **one bad line**. A damaged tombstone (rule 7) is a bad line and is also counted as a **damaged tombstone**.
- A segment that another replaces is not read, so its lines are not counted.
- A **newer** line (a `v` above 2, or a `v` 2 line of a kind this reader does not know) is not damage and is not read, but it is **counted**: this reader cannot say what it does.
- Two segments with one `seq` and strays stay warnings.

A damaged tombstone deletes nothing: the id stays whatever its other lines make it. **Any damage, and any newer line, pauses the purge and Free up space for the bucket**
(sections 6.1 and 11), because a tombstone or an entry may be in the part that cannot be read. The words say so ("Erasing is paused: part of your backup's list cannot be
read"); some damage never repairs itself, so the way out is open (section 17, Q19). **Damage does not stop uploads** (section 5.3).

### 3.6 What a held or due id is not

A held or due id is, for every rule of version 1 and of this spec:

- not a row of the Cloud library (it is in "Deleted from backup" until it is erased);
- not a holder in `ContentIds` (DEDUP.md section 3): its hash is never offered as the copy of a duplicate;
- not "missing" in the weekly check: an object of a held or due id that is gone is no loss;
- never adopted: its `o/<id>` is never rebuilt into an entry by the reconcile;
- **not uploaded again from any phone.** Where the engine asks the target whether a file's object is there (`alreadyHas`), the target answers a third state,
  **`Removed`**, for a file whose own id is held or due. The engine then writes a `removed` row for the file (`dest` `o/<id>`, `at` the winning tombstone's `at`), uploads
  nothing and counts it. A file whose ledger row names `o/<id>` is settled the same way (section 5.4). So a phone that lost its ledger, a phone set up again, and a new
  phone with the same file never undo a delete. Swift's engine does the same. "Back up again" is the one way past it (section 5.4).

### 3.7 What a writer writes

Every time below is by the writer clock `W`, the bucket clock (section 2.1). Sums stop at the largest 64-bit integer, `MAX`. **A tombstone whose `at` would be `MAX - 1`
or more is refused, and so is an entry whose `at` would be `MAX`**: a put back must always fit after a tombstone, and a line at `MAX` could never be beaten, so it could
never be undone. `vectors/lines2/writes.json` holds these rules.

- **A delete:** `{"v":2,"k":"del","id":<id>,"at":<at>,"pa":<pa>}` and no other field, with `at = max(W, G + 1)` (`G` as in section 3.3, rebuilt entries included; `W`
  alone when no entry names the id) and `pa = at + hold`, or `pa = at` for "Erase those within a day". An id that is already held or due in the fresh view gets nothing.
- **"Erase now"**, for a **held** id, or a due id that this phone's purge **kept** (below): a second tombstone with `at = max(W, the winning tombstone's at + 1)` and `pa = at`, written **only when the fresh view's winning
  tombstone is the one the user saw** (the queue row records it). When the id is live again it was put back on another device and nothing is written ("N items were put back
  on another device and were not erased"); when another tombstone wins, or the id is due and was not kept (a new tombstone would only move its erase later), nothing is written either. For a kept id the
  new tombstone's segment is later than the object that kept it, so the next purge can erase it (section 6.1, condition 4).
- **Put back**, of a held id; of a due id **while the bucket clock is less than a day past its `pa`** (the day the purge waits, section 6.1 condition 3: the purge
  clock is never later than the bucket clock, so no purge can have started on it); or of a due id that this phone's purge **kept** (section 6.1; it records those ids
  in `cloud-state.json` with the tombstone they were kept under, and a later tombstone of the id makes the record void): written **only when the fresh view's
  winning tombstone is the one the user saw** (the row records it). When another tombstone wins (an "Erase now" on another device), nothing is written and the words say
  "N items were erased on another device and were not put back". A due id past that day and not kept is not put back: nothing is written and the words say "N items could no longer be put back".
  **The phone's writer stops an hour short of that day** (it begins no put back in the last hour): a purge on another device may start when the day ends, and a thumbnail
  that lands between that purge's last listing and its erase of the original does not save it. **A put back asked for in time that then waited in this phone's queue**
  (no network) counts as kept by this phone: from the request on this phone's purge leaves the id alone, and the put back is written however late it reaches the
  bucket, when the look at its two objects finds them (otherwise "N items were erased before they could be put back"). Before anything is written the objects are looked at
  (section 5.2, step 4). Then **`t/<id>` is written again**: a `GET` of it and a `PUT` of the same bytes, or a sealed empty thumbnail (kind 2) when the entry's `th` is false,
  or when `t/<id>` is gone while `o/<id>` is there (a purge cut short: the entry is then written with `th` false). So the purge sees an object newer than the tombstone's
  segment even if the index line is lost (section 6.1, condition 4). Then **the entry shown** (section 3.3, with its merged `h256`) is written again as a plain version 1 line,
  every field as it was except `at = max(W, the winning tombstone's at + 1)` (and `th` false in the case above). Readers follow `th`, so an empty thumbnail is never read. An id with no entry cannot be put back; an id already live gets nothing.
- **Any other entry** a writer writes for an id that has any tombstone (an upload after "Back up again"; any other upload whose id has gained a tombstone is
  dropped, section 5.3) takes `at = max(W, the greatest tombstone at + 1)`, and its segment is
  uploaded at once, as a removal's is. An entry for an id with no tombstone keeps the version 1 rule (the phone's upload time).
- **A queue row records what it writes before it writes it** (the tombstone's `at` and `pa`). A row applied again after a kill writes nothing when that tombstone is in the
  index and still wins or has been beaten by a later tombstone; when an entry has beaten it, the item was put back on another device and the row is dropped with the words
  above; when it is not in the index, the row writes a fresh tombstone by the rules above.
- These rules keep the order when clocks differ: a tombstone is always later than every entry its writer saw, an undo later than the tombstone.
- Tombstones go through the index journal (`CloudIndex`: the sealed journal, then a segment, the same numbering) and **a removal uploads its segment at once**, not at
  the next 200 files.
- **A writer never writes a `v` 2 line under a `gcb` 1 marker** (section 4).
- Nothing is ever removed from the index: entry and tombstone lines stay (D8).

## 4. The marker `repo.json`

A bucket that holds a tombstone has its marker raised to `"gcb":2`, so that **every reader and writer of version 1 refuses the bucket** ("made by a newer version")
instead of showing ghosts or uploading a deleted photo again. No other bucket changes (D2).

Why a bump: a version 1 reader skips a `v` 2 line (not damage), keeps showing the old entry, and at its weekly check counts the erased object as a loss and **uploads the
file again** if it is still on that phone. The one rule the version 1 readers already honour is the marker: a `gcb` above 1 is refused before the index is read or anything
is written (Kotlin `verifyRepository`, `CloudReader`, `ShareCreator`, `CloudSetup`; Swift `SetupFlow.beforeRun` and its probe; the viewer's `library.js`), and such a marker is
never written over. Rust reads no marker before format 2: its marker reader is new code.

**The marker of format 2:** `{"gcb":2,"check":<check>,"r":<ms>}`. `check` is version 1's (FORMAT.md section 2). **`r` is when the marker was raised**, by the writer
clock. A version 1 reader refuses this marker whatever else it holds. **It must stay under 4 KiB**: version 1 reads a larger `repo.json` as empty (`REPO_FILE_LIMIT`
in Kotlin, and the same limit in Swift and the viewer), takes it as damaged and writes `{"gcb":1}` over it.

**Reading it** (a format 2 reader; `vectors/lines2/markers.json`):

1. When the text is strict UTF-8 and strict JSON, an object, and its `gcb` is a JSON integer: above 2 is **newer** (refused, never written over); 1 or 2 is **accepted**;
   0 or less is **damaged**. For an accepted 2, `r` is a JSON integer of 0 or more, or else it is taken as "just raised": a removal or purge run that finds it writes the marker once with `r` by the writer clock, behind the same read-back gate, and the purge waits a day from then.
2. Otherwise (it is not strict, or `gcb` is missing or not an integer) the reader looks for what the text **says**, as version 1's `CloudRepo.markerVersion` does: the
   digits after the first `"gcb"` or `'gcb'` and a `:`, `=` or `=>`, a quote or a `+` allowed before them. Saying 3 or more is **newer**, in any spelling (`{"gcb":"3"}`, a byte
   order mark before `{"gcb":3}`, `{"gcb":3.5}`). Anything else is **damaged**, and what it says (1 or 2) counts for the repair: `{"gcb":"2"}`, `{"gcb":2.5}`, a byte order mark before
   `{"gcb":2}` and a key given twice all say 2.
3. A damaged marker is, as in version 1, a warning to a reader, never a refusal: the viewer and Rust open the bucket and show it as damaged. The viewer says so in one line
   of the library's note: "This backup's version file is damaged. The app repairs it the next time it backs up."

**Writing it:**

- **New repositories are still made with `"gcb":1`.**
- **The first removal raises it.** Before the first tombstone is written, the writer reads `repo.json`; when it says 1 it writes `{"gcb":2,"check":...,"r":W}` and reads it
  back. **Unlike version 1, this read-back is a gate: it must be accepted and say 2, or the removal stops**, no tombstone is written and the row stays queued (the card says
  "Waiting for your bucket to confirm a change"). Then the tombstone segment is uploaded. A kill in between leaves a `gcb` 2 bucket with no tombstone: harmless.
  **Only this raise, and the write of a missing `r` (above), have the gate.** A backup run's repair of a missing or damaged marker keeps version 1's read-back: it is
  logged and the run goes on. A `gcb` 1 marker is raised only by a removal run with a delete row queued, or by a repair that finds a `v` 2 or later line (below).
- **A format 2 run repairs a marker that is missing, damaged, or accepted at a lower version than a repair would write** (below). So a valid `{"gcb":1}` that a version 1
  app wrote over tombstones (section 16) is raised to 2 by the next format 2 run that reads the index, with the informational read-back.
- **Nothing is erased until the marker has been 2 for a day** (section 6.1): a version 1 writer checks the marker once a run, and a first backup can run for hours, so a
  version 1 phone already in a run could otherwise upload an item again after it was erased, with an entry later than the tombstone. This assumes a version 1 run lasts
  less than a day: true on Android 15 and later (the `dataSync` limit of 6 hours a day, target SDK 36), not for a foreground run on Android 14 and earlier or for the
  iPhone's continued processing. Past it a version 1 run can only bring an item back, never lose one (section 16). The words say "within a day" for "Erase now" and
  "Erase those within a day" every time (section 13.1).
- **A marker is never lowered.** A repair writes the highest version this device has seen for the repository: the `format` saved in its `cloud-state.json`, what the
  marker's text says, and 2 when the index holds **any line whose `v` is an integer of 2 or more** (a tombstone, a damaged one, an unknown kind, a `v` 3 line). Because of
  that last part, **a format 2 repair waits for the index read in the same run** (a setup's partial path lists `x/` and reads the segments first) and writes the marker in that
  run before any other write. A repair that writes 2 writes `r` by the writer clock (none when the bucket has given no valid `Date` yet, section 2.1). Writing 2 over 2 is a no-op, unless the marker's `r` is missing or not valid (above). In a backup run
  neither write is gated; in a removal run the write of a missing `r` is.
- **The code that writes it.** Version 1 writes the marker with `CloudFormat.VERSION` and compares it with that value in `isFor`: Kotlin `CloudRepo.repoJson` and
  `CloudRepo.Repo.isFor` (`CloudEntry.kt`), Swift `CloudRepo.swift`, and `CloudRepo.isNewer` in both, which must refuse above 2 only; they are called by the run's repair (`BucketBackupTarget`, Swift `SetupFlow` `beforeRun`), by the setup's
  partial path (`CloudSetup`, Swift `SetupFlow`) and by the setup's "already this repository" check. **`CloudFormat.VERSION` stays 1**, so each of these takes the version as an
  argument (`repoJson(code, version)`, `isFor(code)` true for 1 and 2), or a format 2 build would write `{"gcb":1}` over a 2 marker at every run. New constants
  `MARKER_MAX = 2` and `LINE_MAX = 2`.
- **What does not change:** the key object (its plaintext is still `0x01 || M`: its first byte stays 1 under `gcb` 2), the container header (version byte 1), every HKDF
  label (`gcb1/...`), the ids, the AAD, the share manifest and SigV4.
- **What a version 1 reader does** (Kotlin, Swift, the viewer): refuses the whole bucket with its "newer version" words and writes nothing; it shows no library until it is
  updated. That is the price (D2), and the release order (section 14) updates every reader before any device can write a tombstone. Share links are not affected: the share
  viewer reads `s/<shareId>`, never `repo.json`. What the marker cannot close is a version 1 app's own repair of a **missing or damaged** marker as 1 (section 16).
- **Alternatives that were rejected:** a `v` 1 tombstone with unknown fields (old readers show a photo with no name); compaction with `replaces` to drop the entry (another
  phone cannot tell "deleted on purpose" from "never uploaded" and uploads it again, and no compaction exists yet); `v` 2 lines under `gcb` 1 (ghosts and re-uploads).

### 4.1 What format 2 overrides in FORMAT.md

FORMAT.md is the version 1 spec and is not edited by this branch (D13: short pointers after the package split). For a format 2 reader these sentences no longer hold:

- Section 2, the key object: "the key object's own version, equal to `gcb`'s": the first byte stays 1 under `gcb` 2.
- Section 2: "Only a `gcb` above 1 stops a run ... (`{"gcb":2}` alone is refused)": only above 2 stops it; `{"gcb":2}` is accepted (section 4).
- Section 5: "(a `v` above 1 is a newer format's line, not damage)" and "A line whose `v` is more than 1 is skipped": a `v` 2 line is read by section 3.2; only above 2 is skipped.
- Section 6, steps 5 and 7: "A version above 1 is refused", "a `gcb` above 1 in any spelling": above 2. The read-back stays informational for a run's repair; only a
  removal's raise (and its write of a missing `r`) is gated (section 4).
- Section 9: "Version 1 never deletes from the bucket" and section 11: "No delete from the bucket": the purge of section 6 does.
- `vectors/repo/expected.json` counts 3 bad lines; by format 2 rules the same bucket has 4 (`vectors/lines2/repo-format2.json`, section 14).

## 5. Applying a removal

### 5.1 The queue on the phone

A removal is first a row in a local queue file in `Host.keep`, **one file for each place** (`cloud-removals-<place>.json`, `<place>` made from the target id; the
purge's records are kept the same way), sealed and stamped like the index journal (a queue of another key does not open). What waits for one place is never written over
while another is in use; a Forget of a place takes that place's two files, so the same place set up again with the same key applies no old request. A row carries its action (delete, Erase now, put back), the ids, the hold, for each id **the winning tombstone the user saw** (Erase now, put back) and **the
tombstone it writes** (a delete, recorded before the upload), and a state:

- `QUEUED`: saved; the items of a delete leave the Cloud library's grid at once, before the bucket is reached. **The items of a put back are shown as waiting to be
  put back, not as back**: until a run has written the put back, another device may still erase them when their time comes. `cancel` removes the ids of a row in this
  state **that no run has taken** (a run takes an id, in one step with "it is still queued", before it writes anything of it: the tombstone it is about to write is
  recorded, or that its put back has begun) and says how many it removed; for the others the undo is a put back, or a new delete.
- `MARKED`: the segment is uploaded.
- gone: the ledger, the caches and the restore queue are settled.

The two durable facts that drive everything are this file and the index. **The file is the queue**: a screen and a worker both hold it, so nothing of it is kept in
memory between two calls and every change is made in one step under a lock of the file; a run changes an id only by naming it, so what a screen cancelled is never
written back and what it asked for during a run is not lost. A request that names an id an earlier request still waits for is refused whole (two requests for one id
in one run would be judged against the same reading of the list): the earlier one is cancelled, or applied, first.

### 5.2 The steps, in order

A removal is applied by one function, run by a worker on an unmetered network (D12), chained after each backup run and at app start:

1. Enter `BackupRunning.global` with `tryEnter`. When a backup or a restore is inside, wait: the request runs when that run ends (the worker chains it) or at the next app
   start. A backup started while a removal runs gets "A removal is finishing" and its normal retry.
2. Read `repo.json` and check that `k` opens to this phone's key, as a run does (FORMAT.md section 6, step 7). A newer format, a different backup or no consent
   ends it with the existing words, and nothing is written. This also starts the bucket clock (section 2.1).
3. Read the index whole, fresh from the bucket, and make the view. Repair the marker if it needs it (section 4: a marker that says 1 over a `v` 2 or later line needs
   it); when a delete row is queued and the marker still says 1, raise it to 2, with the gate.
4. For each `QUEUED` row, by the rules of section 3.7 against that view: a delete writes its tombstone (or nothing); an Erase now writes only over the tombstone the user saw, and only for a held id or one this phone's purge kept;
   a **put back** writes only over the tombstone the user saw. **Every put back first sends a `HEAD` of `o/<id>` and `t/<id>`**, whatever the screen said: when both are
   there it goes on; when `t/<id>` is gone and `o/<id>` is there (a purge cut short) it goes on with an empty thumbnail (section 3.7); when `o/<id>` is gone but the bucket
   keeps versions, its latest data version is copied back to the current one (`CopyObject` with that `versionId`) and it goes on; otherwise nothing is written and the words
   say "N items were erased before they could be put back". A `404` on the `GET` of `t/<id>` takes the same paths. Any other answer (a `5xx`, a timeout) leaves the
   row queued for the next run. **A `404` on a `HEAD` decides nothing by itself**: the name is listed, and only when the listing does not show it either is the object
   taken as gone (a listing that still shows it is "any other answer"). The id is put on record **before** the put back's entry is stored; after it is, a `HEAD` of both
   objects again, and the next run sends the same two `HEAD`s once more before it drops the record. **Only a `404` on
   `o/<id>` hides the item**: a data version left is copied back, otherwise a tombstone with `pa = at` hides it again and the same words are shown. With `o/<id>` there and
   `t/<id>` gone (a purge's erase of `t/` that it then left), the empty thumbnail is written again and the original is not hidden. Any other answer (a `5xx`, a timeout)
   decides nothing: the record stays for the next run. `vectors/lines2/putback.json` holds both checks.
   The segment is uploaded at once and the row is `MARKED`.
5. For each `MARKED` row: settle the ledger for the ids that are **held or due in the view read again after step 4** (read again whenever step 4 stored a line,
   also in a run that skips step 6: against the view of step 3 a delete of this run would read as put back elsewhere) (`markRemoved` for every row whose `dest` is `o/<id>`;
   `unremove` for a put back), end the restore queue's rows of those ids (section 9), drop the caches of ids that are due, then drop the row.
   "Due" here is judged by the later of the bucket clock and the clock step 4 wrote by: `Date` has whole seconds, so the answer to the read can set the
   bucket clock back by up to a second, and an "Erase now" written a moment into that second would read as still held.
6. Read the new segments again and purge what is due (section 6).

Each step is safe to repeat (section 3.7: a row knows what it wrote).

### 5.3 Other devices, and the mandatory read

- Another phone learns of a tombstone at its next read of the index.
- **A format 2 run that has something to upload reads the index first, under any marker** (a `gcb` 1 marker may have been repaired over tombstones by a version 1 app,
  section 16; in version 1 the read is optional and only for duplicates), and reads the new segments again before each segment it uploads. **An entry whose id has a new tombstone in them is dropped** (unless its `removed` row is marked
  `again`), **at that read or at any later one of the run**: an upload that ends after the read that found its id's tombstone is dropped by the next, which does not
  read that segment again; the `o/` it already uploaded then keeps the id from the purge (section 6.1, condition 4), and "Erase now" of a kept id (section 3.7) finishes the delete. **Only an index that
  cannot be fetched** (the bucket unreachable, a segment that cannot be downloaded) ends the run, as "could not reach the bucket", with nothing uploaded. **Damage does not
  stop uploads** (an unreadable segment may never repair): a loss repair may then bring back an item whose tombstone is in the part that cannot be read, which keeps the photo
  (section 16).
- Ledger rows on that phone whose object is held or due move to `removed`, and rows in `removed` whose object is live again with an entry later than the row's `at` (put back
  on another device) move back to `copied` (section 5.4).
- Links made on another device are not known here (the list is local): the sheet's link warning covers this phone's links only.

### 5.4 The ledger's `removed` table and the planner

- A new table, never a new state in `copied`: `removed(target, key, size, modified, dest, at, again, PRIMARY KEY(target, key))` (`again` an integer, 0 or 1). Every reader of `copied` (photo marks,
  `LocalMatch`, Free up space) therefore cannot take a deleted row for a backed-up one.
- Migration: database version + 1, `CREATE TABLE IF NOT EXISTS removed` in both `onCreate` and `onUpgrade`; no data is rewritten; a downgrade leaves the table unused.
  `clear(target)` empties it too (the `Removed` answer of section 3.6 makes the rows again).
- Port methods of `BackupLedger` (no default implementations for the writes): `removed(target): Map<String, BackupRemoved>`; `markRemoved(target, dest, atMs): Int`, one
  transaction that moves every `copied` row with that `dest` into `removed`; `unremove(target, dest): Int`.
- The planner: **a source with a `removed` row of its own size and modified time is left out** and counted (`BackupPlan.removed`). A `copied` row whose object the target
  says is held or due (another phone's tombstone, `KeyedTarget.removed(record)`) is left out too, and the engine settles it with `markRemoved`. A file with no row whose own id
  is held or due is answered `Removed` (section 3.6). **An edited file** (a new size or time) has a new id and is a new file: it is backed up.
- A `removed` row whose `dest` is live again with an entry later than its `at` goes back to `copied` at this phone's next read of the index.
- **"Back up again"** (a local photo's info sheet): on an item that can still be put back it is a put back of its id (section 3.7). On any other due or erased item the `removed`
  row is marked `again` (a column of the row, so a kill does not lose it) and the planner lets that one file past `Removed`: it is uploaded as a new copy: **`t/<id>` first, as a put back does**, then `o/<id>`, then an entry later
  than the tombstone (section 3.7). The new versions keep a due item from the purge (section 6.1, condition 4), and its checks of `t/<id>` see the new thumbnail. The mark
  goes once the entry is written.
- When a `removed` row goes back to `copied` while an edited file at the same path already has a `copied` row (one key), the row that matches the file's current size and
  time is kept.
- The run's closing words gain "N items you deleted from the backup were left out."

### 5.5 Concurrency and idempotency

- Applying the queue and purging both run inside `BackupRunning.global`; never beside a backup or a restore. A writer reads its journal, its state and its records
  again at the start of each run, inside it. A request and a cancel need not wait for a run: they change the queue file in one locked step (section 5.1).
- A second tombstone for an id is merged away; a put back twice writes two equal entries; a marker of 2 over 2 is a no-op; erasing a version that is gone is a `404`
  taken as done. Two devices purging at once is harmless.

## 6. The purge

### 6.1 When it may run, and what it may name

The purge is a function of a fresh index and a fresh listing, run by the purge clock (section 2.1). It keeps no state but two records in `cloud-state.json`: the ids it
**kept** (condition 4, or the listings below), each with the tombstone it was kept under, and the ids it **erased**. It may erase the objects of an id only when **all** of these hold:

1. The marker is accepted, says 2 with a raise time `r`, and **the purge clock is at least a day after `r`** (section 4); `k` opens to this phone's key. Checked in this run.
2. The index was read whole in this run, from the bucket (not the saved list), and its view has **no unreadable segment, no gap, no bad line and no newer line**.
3. The id is **due** in that view and **has been due for a whole day**: `now >= pa` and `now - pa >= 86,400,000` by the purge clock (computed this way round, so that it
   never passes the largest 64-bit integer). The day lets a put back that was made while the item was held still arrive: a put back is written during it (section 3.7).
4. **Every data version of `o/<id>` and of `t/<id>` was written strictly before the segment that holds the winning tombstone**: each one's listed last-modified time is earlier
   than the listed last-modified time of that `x/` object (the earliest one, when the same line is in two). Both times are the provider's, compared in **whole seconds**, equal kept (a `HEAD`'s `Last-Modified` has no milliseconds). **A delete marker is not a write of
   the object and is not compared** (a hide makes markers later than the segment). When any data version is as late or later (a put back rewrote `t/<id>`, an upload after
   "Back up again" rewrote `o/<id>`), **the id is kept**: it stays in "Deleted from backup", where it can be put back again (section 13.1). This keeps a put back whose index
   line was lost: losing a segment leaves no gap when it was the highest-numbered one, or when another phone wrote a segment of the same number. A name that a plain listing
   shows but the version listing has nothing for keeps the id too.
5. The names are the prefix followed by `t/<id>` or `o/<id>`, with `<id>` 64 lower-case hex characters. `k`, `repo.json`, `x/` and `s/` cannot be reached by this code.

**Per id, in this order**, because one listing taken before a loop of thousands of erases is minutes old by the end of it:

1. **Check `t/<id>` again just before its erase**: list its versions (the name as prefix), or `HEAD` it on a bucket without versions, and apply condition 4 to that answer.
   A data version as late as the segment keeps the id and nothing of it is erased. (On a bucket without versions the erase is by name and would take a thumbnail that a put
   back wrote after the first listing, so a check after the erase alone would find nothing.)
2. Erase every version that answer shows (data versions and delete markers).
3. **List `t/<id>` again**: any **data** version that was not in that answer (on a bucket without versions, `t/<id>` there again) means a put back is writing, so
   `o/<id>` is kept and the id is recorded as kept. A delete marker does not count: on a key that cannot erase, step 2's own hide makes one (section 6.2).
   A version id `"null"` (S3 and MinIO give it to what was written while the bucket kept no versions) **is kept as listed and sent with the erase**
   (`versionId=null`): on a bucket whose versioning was turned on after the first backups, a delete of the name alone only puts a delete marker over that
   version, so the bytes would stay (and a `t/<id>` left that way would be found again by every later purge). Listed again, that id is the same text whether
   the version is the old one or a new write, so in this step a data version with the id `"null"`, like one with no id, always counts as "there again".
4. Otherwise erase every listed version of `o/<id>` and record the id as erased.

That leaves a put back only the two or three requests between step 3 and the erase of `o/`, and the put back closes that from its own side (section 5.2, step 4).

One function builds the names from a kind and an id (`Purge.erase(kind, id)`, kind `o` or `t`) and it is the only caller of the bucket's erase request;
`S3Client.delete(name)` is removed. A source scan fails if any other file names `erase(` or sends a `DELETE` other than the multipart abort.
`vectors/lines2/purge.json` holds conditions 1 to 4, the whole seconds, the `"null"` id (erased by that id, and never taken for the version that was there before), a key that cannot erase (section 6.2) and this order (`recheck` is step 1, `relist` step 3); `merge.json`'s `purgeable` holds conditions 2 and 3.

A compaction (stage 10) that copied a tombstone into a new segment would move its time later and void condition 4 for a put back whose line was lost: stage 10 must keep it.

### 6.2 Listing and erasing: versions

- **The listing is of versions, and only when something is purgeable.** A purge whose view has no purgeable id lists nothing. On a bucket that implements versions it lists
  them per id (`ListObjectVersions` with `o/<id>` and `t/<id>` as prefixes, keeping only keys equal to the name) when at most 50 ids are purgeable, and otherwise under the
  prefixes `o/` and `t/`, page by page (about one request per 1,000 versions). The `x/` times come from the listing of `x/`. Only where the provider answers that versions
  are not implemented (R2) does it use `ListObjectsV2`, where each name has one version.
- **B2** keeps every version: a delete by name only **hides** the file (it needs `writeFiles`) and the old version is still stored and billed. To erase for good the purge
  sends a `DELETE` with each `versionId`, delete markers included. That needs `deleteFiles`.
- **A key that cannot erase:** a `403` on a versioned delete falls back to the delete by name (a hide), records "this key cannot erase" in `cloud-state.json` **for this
  bucket and this key id** (cleared when the key changes), and the held list shows the banner of section 13.1. While the record stands, a name whose latest version is a
  delete marker is left alone; once the key changes, the next purge finds the hidden versions in the version listing and erases them (their delete markers do not keep the
  id, condition 4). A hide that is also refused keeps the id as it is and shows the banner. The library never shows the items again either way. The words never say
  "erased" on this path.
- **S3 without versioning, and R2:** one version, or versions not implemented; the delete by name is final (S3 lists that one version with the id `"null"`, and the
  erase names it: `versionId=null`). **S3 with versioning:** the same path as B2. **S3 whose versioning was turned on later:** what was written before is the version
  `"null"` of its name, erased by that id like any other version; a key allowed to delete objects but not versions is then "a key that cannot erase", as above.
- A B2 lifecycle rule "keep only the last version" erases hidden files after a day, and is the advice for keys without `deleteFiles`.
- The request shapes for B2 (`ListObjectVersions`, a `DELETE` with `versionId`, `CopyObject` from a `versionId`) are taken from its documentation; `tools/b2-check` must
  confirm them on a real bucket before release (stage 8).

### 6.3 Resuming and two purgers

A purge killed half way simply erases the rest next time: it reads the index and the listing again and names what is still there. Two devices purging at once both
succeed: a delete is idempotent and a `404` is taken as done.

## 7. Shared content (duplicates)

- One index entry per object. Sharing exists only in ledger rows (on any phone) that name another file's object (DEDUP.md section 3). No reference count is kept in the bucket.
- **Deleting an item deletes that content for every file recorded as held by it**: on this phone every row whose `dest` is `o/<id>` moves to `removed`; other phones do the
  same when they read the tombstone. The sheet and the gallery's tick box say so when this phone has such files ("2 other files on this phone share this copy and will not
  be backed up either").
- **A twin file with no row yet is uploaded as an item of its own** (D5: no suppression by hash), and so is a moved, copied or edited copy of a deleted item (a new key, size
  or time is a new id); the info sheet says "If you move or edit it, it is backed up again." A held or due id is never a holder, so its hash is never matched.
- Chunks live inside one object and are never shared between objects, so erasing an object never touches another's bytes.

## 8. Share links

- **Tier 1** links (presigned addresses, the app's docs/CLOUD_BACKUP.md 13.12, WEB_SHARING.md section 4) cannot be cancelled: while an item is held its links work; once it is erased its
  addresses answer `404` and the viewer shows that item as unavailable; the rest of the link works.
- **Tier 2:** the service hands out addresses of objects; the same holds. Cancelling a whole link stays a separate action in Share links.
- The sheet finds the affected live links **made on this phone** by opening each live link's manifest with its saved `S` (one `GET` per live link) and offers "Erase those
  within a day" (`pa = at` for those ids), which ends access to exactly those items within a day, in both tiers. A link is never cancelled automatically: it may hold other photos (D10).
- A link's manifest keeps the names and dates of its items readable to whoever holds the link until the link ends, deleted items included (section 16).

## 9. Restore queue, saved copies and thumbnails

- A removal is not applied while a restore runs (`BackupRunning.global`). When it is applied, the restore queue's rows that name its ids end as a new
  `RestoreWhy.DELETED_FROM_BACKUP` ("Deleted from the backup") and are never retried. On every phone, a restore also ends a row this way when its id is held or due in the
  view at restore time (the removing phone's queue is not the only one). A held item is restored by putting it back first.
- Thumbnails, saved copies and cached chunks (`ThumbStore`, `SealedStore`, `ChunkCache`) are kept while an id is held (the held list shows thumbnails). When an id is due or
  erased they are dropped; every library read sweeps ids that are neither live nor held. Another phone keeps its cached copy until its next read (section 16).

## 10. Key capabilities, consent and logging

- A key needs `listFiles`, `readFiles` and `writeFiles` as today (copying a version back for a put back needs only these); `deleteFiles` only to erase for good on B2. The
  setup's help text gains one sentence saying so.
- Network only through `net/` and the consent the bucket already has. The consent sheet's list of what is sent gains "requests to delete items you chose".
- Android needs no new permission; the phone side of a delete uses the existing system Trash request.
- Logs carry counts and states only, under the tags `Removals` and `Purge`: "run: marked=12 putBack=0 erased=40 kept=1 cannotErase=false". Never an id, a name, a folder, a
  link id or exception text.

## 11. Free up space for the bucket (F1)

F1 reuses the drive's Free up space engine (store, states, Trash, Put them back, Freed up) with a second `CopyReader` for a bucket. It never writes to the bucket.

- **Where:** Utilities tab > Free up space, the same screens as for a drive. With a bucket as destination the refusal page is replaced by the flow.
- **Verified**, per item (all must hold; the full list is section 12.1): a ledger row for the current bucket with the file's size and time; the file not changed today; the
  phone's original bytes hashed now; a **live** index entry of the row's object with that hash and size, from an index read from the bucket in this check (not the saved list);
  the object's first 2,088 bytes read now, with the exact total length and a metadata block that opens with this phone's key and names this id;
  then the object's content read back now (guard 5): whole up to 32 MiB with its plain bytes' SHA-256 equal to the entry's and the file's, a bigger
  one (by content size: a video, mostly, or a big RAW or panorama) by its first and last chunk, whose plain bytes must equal the phone file's at
  the same offsets, unless "Check videos in full". The record keeps how far its copy was read (whole or spot); a spot-checked one is not a check
  once "Check videos in full" is on, and one that does not say (kept by an older build) is never a check.
- `BucketCopyReader.read` answers `CopyRead.Read(Fingerprint(size, h256))` only for a whole copy, so the existing checker's comparison with the phone's original decides; every
  other answer is `Missing`, `OtherSize` or `NotChecked` and keeps the photo. `FreeUpFactsReader` reads only `copied` rows of the cloud target. The volume rules are skipped
  for a bucket. `FreeUpDestination` is the cloud target id and the repository's stamp.
- **A check is valid for 24 hours.** Before each batch is moved, every object is looked at again (`HEAD`, exact length) and the new index segments are read: a tombstone
  written meanwhile keeps the photo. **After each batch is moved**, the objects are looked at again; when one is gone (an "Erase now" on another device in between), the screen
  offers "Put them back" for those items.
- **Removal is the system Trash**, in batches of 200 that the user confirms in the system's own dialog. "Put them back" and Trash's 30 days remain. No path empties Trash.
- F1 is paused while the index has any damage or newer line (section 3.5).
- Entries with no checksum (found again after a lost ledger) are kept, with the reason shown, until "Check by downloading" exists (D11, stage 9). The verification level is the
  hash against the index entry, a head read of the object, and the read-back of its content (whole up to 32 MiB; a bigger one's first and last
  chunk, compared with the phone's bytes there, or all of it with "Check videos in full").

**As built** (branch `feat/free-up-bucket`; the app's side is in docs/FREE_UP_SPACE.md section 14):
- The package's half is `backup/cloud/library/CopyCheck.kt`: `CopyCheck.of` opens a read-only session over `Repository.checkReader` (the same session as the screens'
  reader with no share writer: nothing in it can send a `PUT`), with the gate on an unmetered network, the marker, `k`, then every segment fetched now, no cache.
  `verify` per object (guards 3 to 6); `look` before a batch and right before Android is asked; `lookAfter` after it; `CopyCheck.refusalOf` asks only the marker and `k`.
  The app names the cloud code (the package, and its own restore scheduler) in one file, `freeup/BucketCopies.kt`, behind `BucketSession`; `BucketCopyReader` is the
  second `CopyReader`.
- A missing or damaged `repo.json` or `k` pauses F1 too ("your backup's own files in the bucket are missing or damaged"), not only one of a newer format.
- The drive's rule that a copy must be a day old (`COPY_JUST_WRITTEN`) is not applied to a bucket: its copy is never read back from the phone's memory. "Back up again" is not
  offered: an unchanged file's object has the same name.
- A file whose ledger row is of another size or time is kept as "Changed since it was backed up"; one with no row as "Not backed up yet".
- The 24 hours of a check are checked again for each batch, right before Android is asked (a photo whose check is older by then is not sent; the others still go);
  the copies are looked at there once more, after the photos' second read. A read of the new segments that fails part way keeps nothing of it, and a request for
  the list that failed spoils the session, so no later batch moves against a list it may not have read whole.
- The look after a batch is never silent: a `HEAD` of every object goes whatever the list says (a `HEAD` alone proves a copy gone or of another length; only the list
  read whole proves it there). It covers every photo of the bucket in Trash with no look since it got there: the batch's own, a late Allow's, one a kill left (the
  record's `lookedAfter`). One gone or changed is filed under its own move's `<move>/gone` batch; the journal counts them, so "Put them back" for exactly those is
  offered on every page until they are back, after a restart and after a switch of the backup too. One that could not be looked at (no unmetered network) is said on
  the Done page, the other pages and the card, with no invitation to delete, and a "Look again" button that looks over a session of its own and says why when it
  cannot, and a "Put them back" for exactly those (the next check, or a move with something to move, looks again too).
- The Trash screen's permanent delete note does not look at the bucket (the drive's does): it says when each copy was verified, which could not be looked at after
  the move, and, for a photo whose copy was not found after its move, that its copy is not in the bucket and the delete is permanent. Freed up lists those apart
  ("Not in your bucket"), never as in the bucket.

## 12. The guards

### 12.1 F1 removes a local file only when all of these hold

1. The destination is the current bucket, and the check was made for this target and stamp at most 24 hours ago.
2. A row in `copied` (never `removed`) with the same size and time as the file now; the file's MediaStore generation is the one read before and after hashing.
3. The SHA-256 of the phone's original bytes equals the `h256` of the **live** entry of the row's object; that entry is not rebuilt, has a hash, and has the file's size.
4. The index was read whole from the bucket in this check, with no unreadable segment, gap, bad line or newer line, under a marker this app accepts and a key object that
   opens to this phone's key.
5. The object's first 2,088 bytes were read now: a `206`, a total of exactly `objectLength(size)`, a block that opens with this key and names this id.
   Then its content was read back now (`CopyCheck`'s read-back, `CopyReadBack`), every ranged answer a `206` of exactly the range: an object of up
   to 32 MiB of content whole, every chunk opened with its own counter and tag, and the SHA-256 of the plain bytes equal to the entry's (and so,
   in the app, to the file's own, hashed fresh on the phone); a bigger one (by content size: a video, mostly, or a big RAW or panorama) by its
   first and last chunk, both opened (the last carries counter `n - 1` and the last flag: the object is whole, of one write, under this key)
   and their plain bytes equal to the phone file's at the same offsets (for the rest, the checksum the backup recorded, against the file's
   own), unless "Check videos in full" is on, which reads it whole too. The record keeps how far (whole, spot); with the switch on, a
   spot-checked record is checked again, never moved, and a record with no level is never a check. A tag that does not pass, other bytes, a short or other answer, or leaving the unmetered network keeps the photo.
6. The id is not held, not due and not in the lost list. Before the move, a `HEAD` of the exact length again and the new segments read again; after it, a `HEAD` again.
   Each `HEAD` also compares the provider's `ETag` with the one every answer of the read-back gave (kept on the record, `copyTag`, across the check's and the
   move's sessions): another one is another write of the object (other bytes of the same length, maybe) and keeps the photo; a read-back whose answers
   gave two is not checked. When the read-back gave none (a provider that sends no `ETag` on reads, or a record from before tags were kept), the length and
   the list alone decide, as before; when one was kept and the `HEAD` gives none, the copy is not checked. Assumption, not verified on B2: a provider gives
   the same `ETag` on a ranged `GET` and a `HEAD` of the same object; one that does not fails closed: every copy reads as changed since its check, every
   photo stays, and the words say its copy is "gone or changed since it was checked" (true of a rewrite too, which is the case the compare is for).
7. The removal is the system Trash, in batches the user confirms.
8. **No delete or erase of the id waits on this device, and the device's own list does not hold its copy as deleted.** A request is saved first and
   sent later (section 5.1), so until a run has written its line the index read in guard 4 still calls the item live. The host asks the queue of
   this key and place (`Repository.waiting`, read only: it writes nothing and opens no door) and its ledger's `removed` table at every read and
   every look, the last one before the move and the one after it included. An id found there is "not backed up" (missing), and a queue that
   cannot be read vouches for nothing.

What this does not prove: for an item over 32 MiB that is spot-checked, that its middle chunks are intact at the provider. Each part was sent with
its signed SHA-256 at upload, but no provider is confirmed to check it (B2 is not, spec/FORMAT.md, "Verified, honestly"), so nothing here leans on
that: what vouches is the read-back above. "Check videos in full" closes the gap for those who want it, at the cost of downloading each video.

### 12.2 F2 erases an object only when all of these hold

1. A tombstone exists only because `Removals.request` was called from the confirmed sheet (a source scan allows one caller of the tombstone writer besides tests).
2. The marker read back as 2 before the first tombstone, and has been 2 for a day by the purge clock.
3. The purge sees the tombstone as the winner in a fresh, whole index with no damage and no newer line, and the id has been due for a day by the purge clock (the earlier of
   the phone's and the bucket's).
4. Every data version of the object was written before the segment that holds the tombstone, by the provider's own times, checked again for `t/<id>` just before
   its erase and after it (section 6.1).
5. Only `t/<id>` and `o/<id>` can be named.
6. A tie, damage, a line this reader cannot read, or doubt keeps the photo. The hold is 30 days by default; "Erase now" needs the typed count when no copy is on this phone (D6).
7. Deleting on the phone never reaches the bucket unless the tick box was ticked for that one action (D3).

## 13. The words (UK English)

### 13.1 Delete from backup

**Where it is:**
- Cloud library, selection bar: beside Restore and Share link, a "Delete" action (bin icon). Opens the sheet below.
- Cloud viewer, overflow menu: "Delete from backup...", the same sheet for one item.
- Phone gallery delete (grid and viewer), phone-only by default (D3): the existing "Move to Trash" confirm gains one tick box, shown only when a bucket is the destination
  and at least one chosen item is backed up there: "Also delete from the backup" (off every time, never remembered).
- Cloud library overflow menu, and a row at the top of the Trash screen: "Deleted from backup (N)" opens the held list. N counts every held or due id that is not erased,
  those whose details are not in the list included. An id is erased when this phone's purge recorded it so, or when a `HEAD` finds its `o/<id>` gone as the list is opened
  (at most 200 a visit, recorded); erased ids leave the list and N.
- Restoring from Trash a photo that was deleted with the tick box offers to put it back in the backup while it can be (section 3.7; the words are stage 6's).

**The sheet:**
```
Delete 12 items                                   [heading]
( ) From the backup only
    They leave your bucket's library on every device. Copies on this phone stay.
( ) From the backup and this phone                [shown when at least 1 is on this phone]
    Also moves the 9 that are on this phone to Trash.
12 items, 1.4 GB. Kept in "Deleted from backup" for 30 days, then erased from the bucket.
! 3 of these are not on this phone. After 30 days they cannot be got back.     [only when true]
! 2 of these are in links made on this phone. People with the link can open them until they are erased.
  [ ] Erase those 2 within a day instead (no undo)                              [only when true]
[Cancel]                                   [Delete 12 from backup]
```
- No choice is preselected when any item is not on this phone; otherwise "From the backup only" is. "From the phone only" is not in this sheet: it is the gallery's own delete.
- Extra lines, each only when true: "This is a large part of your backup (N of M)." (more than 500 items, or more than a quarter of the library); "4 are favourites"
  (favourites are not skipped); "2 other files on this phone share this copy and will not be backed up either"; on the first delete in a bucket (the marker is 1): "After this,
  older versions of the app on your other devices must be updated to open this backup."
- After Delete: a snackbar "12 items deleted from the backup" with "Undo" (a cancel while the row is queued, a put back after). The same undo is in "Deleted from backup"
  while the items are held.

**The held list ("Deleted from backup"):** a grid like the Trash screen. A held tile: thumbnail, "Erased in 12 days". A due tile: thumbnail, "Being erased", with put back during its first day (section 3.7) and without it after; a due item this phone's purge kept (section 6.1,
condition 4): "Kept: put it back to restore it", with put back and Erase now.
An id whose details are not in the list is one tile, "1 item whose details are not in the list". Top line: "Items here are erased from your bucket after 30 days." (the hold set now: 7, 30 or 90 days; each tile shows its own) Selection
actions: "Put back in backup" (held items, items due for less than a day, and due items the purge kept), "Erase now" (held items, and due items the purge kept). Overflow: "Erase all now" (every held item). The erase confirm: "Erase 12 items from the bucket? This cannot be undone. They are erased within a day. 3 of them
are not on this phone." Buttons Cancel / Erase; with a key known to be unable to erase it says instead "Hide 12 items in your bucket? They will still be stored." **Type to
confirm, in one place only** (D6): "Erase now" or "Erase all now", when any chosen item has no copy on this phone, asks the user to type the number of items. Empty: "Nothing
is waiting to be erased."

**States:**
- A backup or restore running: the request is saved; a card in the Cloud library: "12 items will be deleted from the backup when the backup has finished." with "Cancel".
- Offline, metered or the bucket unreachable: the same card, "...when your bucket can be reached."
- The marker's read-back not yet confirmed: the same card, "Waiting for your bucket to confirm a change".
- No valid `Date` from the bucket yet (section 2.1): the same card, "Waiting for your bucket to give its time".
- A key that cannot erase (found at the first purge): a banner in the held list: "This key cannot erase files. The items are hidden in your bucket but still stored. Use a
  key that can delete files, or add a lifecycle rule in Backblaze that keeps only the last version."
- Damage or a newer line in the list: a banner in the held list: "Erasing is paused: part of your backup's list cannot be read."
- After a run: "N items were put back on another device and were not erased"; "N items were erased on another device and were not put back"; "N items were erased
  before they could be put back"; "N items could no longer be put back" (a put back that reached the bucket more than a day after the item's erase time).
- A damaged marker, in the viewer's library note: "This backup's version file is damaged. The app repairs it the next time it backs up."
- A bucket of a newer format, a different backup, no consent: the existing `CloudWhy` words; nothing is queued.
- A local photo deleted from the backup: the "not backed up" mark, and in its info sheet "Deleted from the backup on 30 Dec. Not backed up again." with "Back up again", and
  "If you move or edit it, it is backed up again."
- A restore queue row of a deleted id: "Deleted from the backup".
- The library's note for damage: damaged tombstones are not "missing files". When the bad lines include damaged tombstones, the note says for them "N deletions in the list
  could not be read, so some items deleted from the backup may still show here." and counts only the other damage in the version 1 sentence about missing files.
- TalkBack: the sheet's title is a heading; the two choices are radio buttons whose description includes their second line; warnings are read before the buttons; the
  confirm button's label carries the count; held tiles read "IMG name, photo, erased in 12 days"; "Put back in backup" and "Erase now" are also custom actions on each tile.
  The snackbar is announced.

### 13.2 Free up space for the bucket

1. **Choose.** Title "Free up space". Line: "Removes photos and videos from this phone that are safely in your bucket. They stay in your backup." Options as for a drive:
   Older than [30 days] (7, 30, 90, 365; never under 7), Photos and videos / Photos / Videos, folders, "Include favourites" (off), "Include private folders" (off). Numbers:
   "1,240 items, 18.2 GB can be checked". Button "Check with your bucket". Under it: "Uses Wi-Fi only, never mobile data. If Wi-Fi drops while a copy is read back, the check stops and that copy is not counted as checked. Nothing is removed in this step."
2. **Check.** "Checking 212 of 1,240 with your bucket" with a bar and a "Stop" button. It runs in `FreeUpWorker`, so it survives leaving the screen. The bar
   moves per item: a long read of one item (a video read in full) shows no movement until it ends. Wi-Fi only: there is no mobile data ask, and a drop
   during a read-back stops the check with that item not counted as checked.
3. **Result.** "1,198 items (17.6 GB) are verified in your bucket." "42 kept" with reasons, each a row that opens the list. Line: "To see them on a new phone you need
   your recovery code." Button "Move 1,198 to Trash".
4. **Done.** The existing Freed up screen: "Moved to Trash. Android empties Trash after 30 days. To get the space now, delete them in Trash." "Put them back" stays.

**Kept, with the words shown:** "Not backed up yet"; "Changed since it was backed up"; "Newer than 30 days"; "Favourite"; "In a private folder"; "In an album, tagged or
dated in Photos"; "The copy in the bucket is not the same file"; "Could not be checked with the bucket"; "Its backup entry has no checksum yet"; "Deleted from backup".

**Refusals before anything starts**, in this order, each a plain page with one action: no consent for the bucket; Photo locations permission off (without it the phone cannot
read the original bytes); a backup, a restore or a removal running ("A backup is running. Try again when it has finished."); offline or metered ("Connect to Wi-Fi to check
with your bucket"); the bucket refuses the key, is of a newer format or holds a different backup (the existing `CloudWhy` words); the index has damage or a newer line ("Free
up space is paused: part of your backup's list cannot be read.").

**Empty:** "Nothing to free up. Every item on this phone is newer than 30 days, not backed up yet, or kept by your choices." **TalkBack:** the drive screens' semantics
(progress announced every tenth, not each item); the result's two numbers are one sentence; each kept reason is a button with its count.

## 14. Readers and release order

| Reader | What changes |
|---|---|
| Kotlin (`:core`) | `CloudEntry.parseLine` gains a tombstone line (and reads `-0` as 0 by its token); the merge becomes a view of live, held and due ids at a clock; `CloudIndex` journals and flushes tombstones; the marker 1 or 2 with `r`, never lowered, repaired after the index read, `repoJson` and `isFor` taking a version, `isNewer` above 2; the reconcile, the `Removed` answer, `ContentIds` and the planner leave held and due ids out; `S3Client.versions`, `erase(name, versionId?)` and a copy from a version; the clocks; `Purge`, `Removals`, `CopyCheck`; the restore ending; cache sweeps |
| Swift (`swift/`) | Line kinds, the view, the marker (with the same version argument, `isNewer` above 2; a run's repair keeps the informational read-back, only a removal's raise (and its write of a missing `r`) is gated, section 4), the weekly check and the engine (not missing, not adopted, the `Removed` answer, the mandatory read), the ledger's `removed`. The purge and the delete screens come later (D7) |
| The viewer (`js/lib`) | Line kinds, the view, marker 2 accepted and 3 refused (a damaged marker is a warning, in the words of section 4); the library page hides held and due ids. Read-only: no delete |
| Rust (`rust/core`) | Line kinds, the view, and a marker reader, which is new there. Read-only |

**Release order:** every reader (the four above, and the reading half of the Kotlin core) ships to every device and to the web viewer **before** any build that can write
a tombstone.

**Vectors** (plaintext, written by hand; `tools/vectors/lines2.mjs` is a reference of sections 3, 3.7, 4, 5.2 and 6.1 that checks every case):
- `vectors/lines2/lines.json`: 81 line verdicts. `merge.json`: 50 views at a clock. `writes.json`: 40 writes. `markers.json`: 26 marker texts and 7 repairs.
  `purge.json`: 36 purges (the purge clock, the marker day, the index's damage, condition 4 with delete markers, whole seconds and the earliest segment, and the per-id
  order). `putback.json`: 15 answers to a put back's checks before and after it writes.
- `vectors/lines2/repo-format2.json`: `vectors/repo` read by format 2 rules. That bucket stays byte for byte as version 1 made it; one of its lines,
  `{"v":2,"id":"later","n":"FUTURE.jpg","s":"any"}`, is newer to version 1 and damage to format 2 (no `k`), so a format 2 reader takes `stats.badLines` 4 from this file and every
  other value from `vectors/repo/expected.json`. The checker opens the bucket with its recovery code and counts them.
- Not made yet: a sealed `vectors/repo2/` (a `gcb` 2 bucket), made by Kotlin once the core is built. It holds four originals: one live, one held, one due whose `o/` and
  `t/` are still in the bucket (a purge at its `now` names exactly those two), and one due and already erased (its missing objects are no loss). `vectors/repo/` stays as it is.

## 15. What the tests must hold

Each line here fails if the behaviour is removed, and each layer is mutated once to prove its tests bite.

| Layer | Tests | Mutate once |
|---|---|---|
| Lines and view | every case of `vectors/lines2/`; a tie goes to the entry; a damaged tombstone deletes nothing | flip the tie; treat damage as a tombstone |
| Writes | every case of `writes.json`; Erase now over a changed winner, or a due id this phone's purge did not keep, writes nothing; a put back over a changed winner writes nothing; a put back in the day of grace writes; a put back writes `t/<id>` before its entry; every case of `putback.json` | take `G` from the shown entry; drop the saturation; ignore the seen tombstone |
| Clock | a fake bucket `Date` far from the phone's clock, both ways: writes take the bucket's, the purge the earlier, the screens the bucket's; a sleep between responses still counts; no valid `Date` writes and erases nothing | use the phone's clock |
| Marker | every case of `markers.json`; 2 accepted, 3 refused; a run over a `gcb` 2 marker never writes `repo.json` (Kotlin and Swift); the read-back must say 2 before the first tombstone; a run's repair whose read-back fails goes on; a repair after the index read writes the highest seen | `isFor` compares with 1; let a failed read-back pass |
| Removals | a kill after each request (marker, `t/`, segment, ledger) and a run again give the same end state; cancel; put back; every put back sends its `HEAD`s first; a put back of an item whose `o/` is gone writes nothing; `t/` gone with `o/` there puts it back with an empty thumbnail; a queue of another stamp is forgotten; busy under a backup or restore | skip the marker step |
| Purge | every case of `purge.json`; erases exactly the ids due for a day, `t/` then `o/`; a fake bucket that takes a put back's `PUT` of `t/` between the listing and the erase, and between the two erases, on both kinds of bucket, keeps the original; never a held or live id; never with damage or a newer line; never within a day of the marker's raise; never when any data version is as late as the tombstone's segment (drop the put back's segment: nothing is erased); delete markers after it do not keep the id; the versions path, the hide fallback and its record per key, the R2 path; killed mid-way then finished; two purgers | drop each condition of section 6.1 in turn |
| Name guard | the erase function can only make `o/<64 hex>` and `t/<64 hex>` under the prefix; one caller | add a second caller |
| Engine | a phone with no rows uploads none of the held or due files (`Removed`); a removed file is not planned, an edited one is; another phone's tombstone settles the row and uploads nothing; another phone's put back brings the row back to `copied`; an index that cannot be fetched uploads nothing, a damaged one does not stop the run; a held id is not adopted, not lost, not a holder | read `Removed` as "not there" |
| Ledger | an upgrade from the shipped schema keeps every row; `markRemoved` is atomic; marks and counts ignore `removed` | leave the row in `copied` |
| F1 | each guard of section 12.1 frees nothing when it fails (`CopyCheckTest`, `BucketCopyReaderTest`, `BucketRulesTest`, `BucketMoverTest`, `BucketEndToEndTest`; nothing in Free up space can write to the bucket: `BucketReadOnlyTest`) | remove each guard in turn (15 plants, then the review rounds' tables, round 3's P1 rows among them: docs/FREE_UP_SPACE.md section 14) |
| Screens | the sheet's numbers, the warnings, the typed count, the queued cards, the banners, due tiles without put back, the empty states, the TalkBack labels | preselect a choice when an item is not on the phone |
| Readers | the files below (and `repo2/` once it exists); an old parser refuses `repo2/` | flip the tie |

**Which vector files each kind of code runs:**
- **The viewer and Rust** (read-only): `lines.json`, `merge.json`, the 26 marker texts of `markers.json`, and `repo-format2.json`.
- **The Kotlin and Swift writers**: those, and `writes.json`, `putback.json` and the 7 repairs of `markers.json`.
- **A purge** (Kotlin now, Swift when its purge is built, D7): also `purge.json`.

## 16. Limits

- **The name and date of an erased photo stay in the encrypted list** until a compaction is built (D8, stage 10): entry and tombstone lines are never removed.
- **A version 1 app repairs a missing or damaged marker as 1** (any marker that is not for it and does not say above 1: its own rule, FORMAT.md section 6, step 7), and then reads a format 2 bucket by version 1 rules: it shows deleted
  items, calls erased objects losses, and uploads a deleted photo still on that phone with an entry later than the tombstone. The marker cannot prevent this: only updating
  every app (section 14) does. A format 2 phone reads the index on every run with uploads (section 5.3), so it keeps those items out, and its repair raises the marker again.
- A loss repair beside damage may bring back an item whose tombstone is in the part that cannot be read (section 5.3): the photo is kept, not lost.
- A run reads `ContentIds` once: a twin recorded as held by an id that is deleted during the run is moved to `removed` when the run settles.
- Another phone keeps its saved copy and thumbnail of a deleted item until its next read of the index.
- A share link's manifest keeps the names and dates of its items, deleted ones included, readable to whoever holds the link until the link ends.
- F1 does not prove that every byte of an object is intact at the provider (section 12.1).
- A B2 key without `deleteFiles` can only hide: the hidden versions stay stored and billed until a lifecycle rule or a key that can delete removes them.
- Tier 1 links cannot be cancelled; links made on another device are not known to this phone.
- A device that is not updated loses access to the whole backup after the first delete (D2).
- A purge with more than 50 ids to erase lists every version under `o/` and `t/` (about one request per 1,000 versions).
- **The marker's day assumes a version 1 run lasts less than a day** (section 4). A longer one, and a format 2 run whose view went stale while an item was erased, can upload
  an erased item again: it comes back, nothing is lost. A format 2 run reads the new segments again before each segment it uploads and drops an entry whose id has gained a tombstone (section 5.3), so its case
  is left only within one segment's upload.
- **The kept record is per phone** (section 6.1): an iPhone (no purge yet, D7), or an Android phone whose own purge did not keep an id, shows that id as "Being erased"
  with no put back after its first day, though another phone's purge keeps it. Working "kept" out from a listing when the held list opens is not done.
- **A bucket `Date` that is behind real time** (a stale cache or a proxy) shortens the hold on every device by as much. Measuring the hold from the tombstone segment's
  last-modified time would close this; it is not done.
- An entry for an id with no tombstone keeps version 1's phone time (section 3.7), so a phone whose clock is far ahead gives that id a far-future `at`; a later delete of it
  is then later still, and that id alone is erased late. That direction keeps photos.

## 17. Decisions, and the questions

**Decided by the owner** (the recommended answers): D1 a hold of 30 days, choices 7, 30 and 90, never under 7. D2 the marker is raised to `gcb` 2 at the first delete. D3 the
gallery's delete stays phone-only, with a tick box "Also delete from the backup", off every time. D4 F1 checks the hash against the index entry and reads the object's head;
a full download is a later option. D5 a deleted item suppresses only files recorded as held by its object and files with its id; an identical file with no record is backed up as
a new item. D6 type to confirm only for "Erase now" when an item has no copy on this phone. D7 the iPhone gets the reader and writer rules now, the delete screens later. D8
compaction later. D9 no album lock. D10 items in a shared link keep the hold, with a warning and a tick box to erase them today. D11 entries with no checksum are kept in F1.
D12 unmetered only. D13 this new file now; CLOUD_BACKUP.md gets short pointers after the package split.

**The questions raised by the first draft, and where each is answered now** (the numbers stay as they were):

- Q1 which clock decides "due": section 2.1 (writes and screens take the bucket clock, the purge the earlier of the two). The design's claim that a clock more than 15 minutes wrong
  cannot sign a request was wrong and is gone.
- Q2 the tombstone's `at`: `G` over every entry, rebuilt ones included, with saturation (section 3.7).
- Q3 the last-modified guard: every data version (delete markers are not compared), provider time against provider time, checked again per id (section 6.1).
- Q4 after a hide: the record per bucket and key id, the version listing, the copy back (sections 6.2 and 5.2).
- Q5 the read-back gate: the row stays queued with its card (section 4).
- Q6 the repair window: a repair waits for the index read in the same run (section 4).
- Q7 "read the index" with damage: only an index that cannot be fetched stops uploads (section 5.3).
- Q8 a file with no row whose id is held or due: the `Removed` answer (section 3.6).
- Q9 put back of a due item: put back while held, during the first day due (the purge's day), or later when kept by this phone's purge; a day's grace for the purge; a `HEAD` of both objects before every put back
  and after it (sections 3.7, 5.2 and 6.1).
- Q10 unknown kinds and the purge: a newer line pauses the purge and F1, and any later kind that changes what is deleted must also raise `gcb` (sections 3.5 and 6.1).
- Q11 a tombstone with no entry: purged, and counted as "1 item whose details are not in the list" (section 13.1).
- Q12 `-0`: the integer 0 (section 3.1).
- Q13 exact kinds: as intended; with Q10 a mistyped kind pauses the purge where it can be seen.
- Q14 the link warning's words: "links made on this phone" (section 13.1).
- Q15 "Back up again": any entry written for an id with any tombstone is later than it, and its segment goes at once (section 3.7).
- Q16 `vectors/repo2/`: four originals, the due one still in the bucket and a fourth already erased (section 14).
- Q17 which lines raise a `gcb` 1 marker: any line whose `v` is an integer of 2 or more (section 4).
- Q18 a lost put back: the put back rewrites `t/<id>`, and the purge compares every data version with the tombstone's segment (sections 3.7 and 6.1).
- Q20 a day's grace for "Erase now": the words say "within a day" every time (sections 4 and 13.1). An erase also needs an updated Android device to run its purge.

**Open:**

- **Q19. The way out of lasting damage.** Damage pauses the purge and F1. Per-phone numbering makes duplicate segments (a warning), never gaps: a new phone starts at the
  highest number plus one and spends a number only once its segment is stored (`CloudIndex.flush`). So lasting damage needs a delete from outside the app or a corrupt
  object. The way out is a compaction (stage 10, optional today) or a way for the user to acknowledge the damage. Which, and in which stage? Shipping with the banner
  and this still open is safe.
