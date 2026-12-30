# The user's own data in the bucket (design only)

Written 30 Dec 2026 on `feat/rebuild-drill`. **Nothing here is built, and no format code exists for it.** It is a proposal for a design
review to judge before anyone writes a writer or a reader. It follows from two documents of the same branch:
[DATA_LOCATIONS.md](DATA_LOCATIONS.md) (what the app keeps only on the phone) and [REBUILD_DRILL.md](REBUILD_DRILL.md) (what a cleared phone
gets back today: the backup, and none of the user's own work).

## 1. What it is for

Tags, ratings, colour labels, dates set in the app, the user's albums, album choices, blurred folders and a few more choices live in the app's
storage only. Clear storage, an uninstall or a new phone loses them, and two phones never agree. The goal: **a phone that has the recovery code
gets them back from the bucket, and two phones on one bucket converge**, with nothing readable by the provider and no change to any byte a
version 1 or format 2 reader reads.

Out of scope, each for the owner to decide separately (section 12): the Vault, people's names and faces, a way out for users with no bucket.

## 2. Where it goes: a new prefix `u/`, a new kind 6

| Object key | Kind | What it is |
|---|---|---|
| `u/<name>` | sealed, kind 6 | One **batch** of user-data records, written once and never changed. `<name>` is 32 lower-case hex characters, random |

- **The container is the one of CLOUD_BACKUP.md section 4, unchanged**: the 24-byte header (`GCB`, version 1, kind byte 6, chunk exponent 16,
  two zero bytes, a fresh random 16-byte salt), then the plaintext in chunks of 64 KiB (the chunk size of kinds 2 to 5), AES-256-GCM with
  the counter nonce, the authenticated data `"gcb1" || header || id`.
- **The key is per object, as the spec makes every key**: `HKDF-SHA256(ikm = M, salt = the header salt, info = "gcb1/obj" || 0x06 || id)`,
  where `id` is the 16 bytes of the name followed by 16 zero bytes, exactly as a segment (kind 3) and a share manifest (kind 5) use their
  names. The same `id` is in the authenticated data, so a batch copied to another name, or two swapped, does not open.
- **Nothing is in plaintext and nothing is in a header** beyond what every object's header holds (the kind and the chunk size). The key
  says `u/` and 32 random hex characters. No `x-amz-meta-*` header (only `o/`
  objects carry one), `Content-Type: application/octet-stream`. No device id, count, date or kind of record is outside the sealed chunks.
- **`repo.json` does not change and `gcb` is not raised.** A bucket with `u/` objects is still a version 1 bucket (or a format 2 one, if it
  holds tombstones). Raising `gcb` would lock every older reader out of the photos for the sake of data they do not read.

### 2.1 What every existing reader does with it (read in the source at `9ba97219`)

| Reader | What it lists or opens | So `u/` is |
|---|---|---|
| Android R20b, R21, R22 (Kotlin core, Rust readers) | `ListObjectsV2` of `o/`, `t/`, `x/`; of the bare prefix with `max-keys` 1 or 3 (Test connection, the setup's look); `GET` of `repo.json`, `k`, named `o/`, `t/`, `x/` (`BucketBackupTarget`, `CloudIndex`, `LibraryIndex`, `CloudSetup`) | never listed, never read. Not a stray: strays are counted under `x/`, `o/` and `t/` only |
| The setup's look at a folder | The first 3 keys of the folder | unchanged: `u/` sorts after `k`, `o/`, `repo.json`, `s/`, `t/`, so it never pushes one of them out of those 3. A folder that holds only `u/` objects (its `repo.json` and `k` gone) is "This folder already holds files", as for any leftover |
| The weekly check (reconcile) | `o/`, `t/`, `x/` | untouched. It never adopts or counts a `u/` object |
| iPhone core (Swift) | `bucket.list("o/")`, `("t/")`, `("x/")` (`Engine`, `WeeklyCheck`, `Journal`) | never listed |
| The web viewer (JS) | `x/` (`web/viewer/lib/index.js`), named objects, `s/<shareId>` | never listed |
| The share service (`web/service`) | Makes no list request (none in its source); signs addresses of named `o/` and `t/` objects | not involved |
| Rust core | Opens what it is handed; asked for a kind it does not have, it answers "another kind of object" (class C6 of CLOUD_BACKUP.md section 5) | never handed one by an old caller |
| Format 2's purge (CLOUD_DELETE.md 6.1) | Builds names from a kind `o` or `t` and an id only; "`k`, `repo.json`, `x/` and `s/` cannot be reached by this code" | cannot be reached either. A `u/` object is not an index line, so it is never a "newer line" and **never pauses the purge or Free up space** |
| Format 2's tombstones and marker | Index lines and `repo.json` | not involved |

This is why the data is **not** put in the index (a line of a new kind is "newer" to format 2 and pauses its purge, and is skipped but
counted by version 1), **not** under `x/` (every reader would count an object it cannot open as an unreadable segment and warn for ever), and
**not** in an object's own metadata block (written once with the photo, never updated).

### 2.2 The one rule that touches old data: the folder name

`CloudFormat.TOP_NAMES` (`o`, `t`, `x`, `k`, `s`, `repo.json`) may not be a part of the folder prefix, and a saved prefix that has one is
refused when it is loaded. Adding `u` there would refuse a backup whose folder already has a part named `u`. It is not needed for safety: a
repository in `phone/u/` puts `phone/u/o/...` and `phone/u/k` under the `u/` of `phone/`, and a `u/` reader takes only names of exactly 32
lower-case hex characters, so they are strays to it and are left alone; and the repository of `phone/u/` lists only its own `o/`, `t/`, `x/`.
**Proposed:** the setup form refuses `u` as a part for **new** setups only; a saved prefix is never refused for it.

### 2.3 Vectors: additive only

- `vectors/repo/`, `vectors/share/`, `vectors/sigv4/`, `vectors/code/`, `vectors/lines2/`: **not one byte changes.**
- New, plaintext, written by hand like `lines2/`: `vectors/userdata/records.json` (line verdicts), `merge.json` (states from sets of batches),
  `locators.json` (file locators from folder, name and size).
- New, sealed, made by the Kotlin tests once a writer exists: `vectors/repo-ud/`, the bytes of `vectors/repo/bucket` plus three `u/` objects.
- A test in every port: **`vectors/repo-ud/` read by today's reader code gives exactly `vectors/repo/expected.json`**. That is the proof that
  the addition is invisible to version 1, and it must be written before the writer.

## 3. The records

A batch's plaintext is strict UTF-8 and strict JSON, one object a line, lines ended by `\n` (the index's rules, CLOUD_BACKUP.md section 5: no
lenient spelling, a key twice is damage, types are never coerced; the Rust strict reader is reused).

**First line:** `{"ud":1,"dev":"<16 hex>","seq":<N>,"base":{...}}`

- `ud`: the record format, 1. A batch whose `ud` is above 1 is **newer**: not read, counted, never damage.
- `dev`: the writer's device id, 64 random bits made when the feature is first used on an install. Not made from any hardware value. It
  breaks ties and lets a reader see that one of a device's batches is missing.
- `seq`: 1, 2, 3 ... per `dev`. A number a device's batches skip is a **gap** and is said ("some changes from another phone cannot be read").
- `base` (optional): `{"<dev>":<seq>, ...}`. This batch, together with the others that carry the same `base` and the same `dev` and
  consecutive `seq`, holds the **whole merged state** up to those numbers. A reader that finds a base need not fetch the batches it covers.

**A record line:** `{"k":"<kind>","s":"<subject>","f":"<field>","v":<value or null>,"at":<ms>,"dev":"<16 hex>"}`

| `k` | Subject `s` | Fields `f` and their values |
|---|---|---|
| `file` | A file locator (section 4) | `stars` 0 to 5; `label` 0 to 6; `date` ms, `date.est` bool (a date set in the app); `fav` bool; `tag:<tag uid>` bool; `in:<album uid>` ms added, or null |
| `tag` | Tag uid (16 hex, made when the tag is created) | `name` string, `colour` int. `name` null: the tag is deleted |
| `album` | The album's own id (`VirtualAlbum.id`) | `name`, `created` ms, `cover` (a file locator or null). `name` null: deleted |
| `albumpref` | An album key (a folder's relative path, or an album uid) | `pinned` bool, `hidden` bool, `rename` string or null, `view` string |
| `list` | `pinned`, `row` or `sort` | `order`: a JSON array of album keys (the whole order as one value); for `sort`, the albums' sort as a string |
| `folder` | A folder's relative path | `blur` bool (blurred folders) |
| `memory` | A memory's id | `hidden` bool, `cover` (a file locator or null) |
| `setting` | A setting's key (`SettingsBackup.backedUp`) | `v`: the setting's JSON value |
| `link` | A share id | `text` (the whole link), `made`, `ends`, `photos`, `videos`, `cancelled` (owner decision, section 12) |

`v` null is a **tombstone** for that field and is kept, never dropped, so a phone that was offline cannot bring the value back. Unknown `k`,
unknown `f` and unknown fields of a line are **kept as they are and merged by the same rule**, so an older build never drops what a newer one
wrote; a line that is not strict JSON, or lacks `k`, `s`, `f`, `at` or `dev`, or has a field of the wrong type, is damage: counted, skipped.

## 4. Which file a record is about

Today the stores find a file by its MediaStore id and its print: folder, name and size (`SameFile`). An id means nothing on another phone, and
the bucket's object id moves when a file's modified time does. A record names a file by a **locator** with two parts, both keyed hashes:

- `p` = the first 16 bytes of `HMAC-SHA256(udKey, "gcb1/ud-print" || u16(len(folder)) || folder || u16(len(name)) || name || u64(size))`, in hex,
  with `udKey = HKDF(M, salt = 32 zero bytes, info = "gcb1/ud", 32)`. Always present. It is what `SameFile.byPrint` compares, as one value.
- `h` = the file's `h256` (the SHA-256 of its bytes, as in an index entry), when the writer knows it: after the file was uploaded or restored
  in that process, or found by its bytes. Optional.

The subject is the string `p` or `p.h`. **Two records are about the same file when their `h` are equal, or, when either has none, when
their `p` are equal.** A phone resolves a locator to its own files by `p` first (no file is read: folder, name and size come from MediaStore),
and by `h` for files whose size matches a waiting record (only those are hashed). So a restore that puts a file back in its folder under its
name finds its tags with no hashing, and a file that was renamed or moved finds them by its bytes. No file name is stored, sealed or not.

**Limit, said plainly:** a file that was renamed or moved **and** was never hashed on the phone that tagged it (not backed up, or backed up as
a file "found again", whose entry has no hash) is not found on another phone. The drill measured how common entries without a hash become
after a lost segment (REBUILD_DRILL.md section 5); the proposal there (hash on rebuild) helps here too.

## 5. How two phones converge

- **Every (`k`, `s`, `f`) is one last-writer-wins register.** The record with the greatest `at` wins; equal `at`, the greater `dev`. A set
  (a file's tags, an album's members) is one register per member, so adding on one phone and removing on another are two writes of one
  register and the later one wins; two phones adding different tags both keep theirs.
- **The merge is a pure function of the set of records**: any order, any number of times, the same result (commutative, associative,
  idempotent). A batch uploaded twice after a kill changes nothing.
- **Two tags with one name are one tag.** Names are compared as `tags.db` compares them (Unicode NFC, case folded). When two uids carry the same
  name, the smaller uid stands for both, and a link to either counts. The same rule merges two phones that each made "Beach" before they met.
- **Two files that turn out to be one** (the same `h`, different `p`): their registers are merged field by field by the same rule.
- **`at`, the clock.** A hybrid of two things the format already has: the **bucket clock** of CLOUD_DELETE.md section 2.1 (the bucket's
  `Date` plus elapsed time), and a logical step. A phone stamps an edit with `max(its best time, the largest at it has ever read or
  written + 1)`, its best time being its own clock plus the last offset it learned from the bucket (kept on the phone; zero before the first
  answer). So an edit made offline is ordered after everything that phone had seen, a phone whose clock is days wrong is corrected at its
  first request, and no rule trusts a phone's clock alone.
- **What a wrong clock can still do:** a phone that edits offline with a clock far ahead, before it has ever heard the bucket, wins its
  conflicts until the others have read its batch (they then step past it). It loses nothing; one side of a real conflict is overwritten, as
  with any last-writer rule. For the owner: whether a date-ordered "which phone changed it last" is good enough, or whether conflicts on
  ratings and dates should be shown.

## 6. Writing: when, how much

- **An edit is written at once to a local outbox**, `no_backup/cloud-userdata.journal`, each record sealed as the index journal seals an
  entry (a key from `M` with its own label, the stamp of the destination in the authenticated data). The app's own stores stay the source of
  what the screens show; the outbox is only what has not reached the bucket.
- **A batch is uploaded with a backup run**, after the index segment, and at most once a run: one `PUT u/<name>`. A run that has nothing to
  copy and an empty outbox still makes **no request** (today's rule). With only user-data changes waiting, a run is one `PUT` after the usual
  two reads of `repo.json` and `k`. Uploading with the run, not at each edit, also keeps the time of an edit from showing in the bucket.
- **Without a run for a day** and with the outbox not empty, the same work is queued under the backup's own network and charger rules.
- **Size.** A record is 110 to 170 bytes. One tagging session is a few KB. A library of 20,000 files with a rating and two tags each is about
  60,000 records, 8 MB as a base. A batch holds at most 2,000 records (about 300 KB, five chunks).
- **Bases.** When a device has written more than 50 batches since the last base it read, its next upload is a base. Old batches are **not
  deleted** (version 1 deletes nothing, and the purge cannot reach `u/`); they are simply no longer fetched. After two years of daily use a
  bucket holds on the order of a thousand small `u/` objects per phone, a few MB.
- **The outbox is cleared only after the `PUT` and a `HEAD` of the right length**, the order of a segment. A kill in between sends the same
  records again under a new name: harmless.

## 7. Reading, and what a new phone restores

Reading is one `ListObjectsV2` of `u/` (a request per 1,000 objects) and a `GET` of each batch not yet seen; the batches are cached still
sealed beside the index's (`no_backup/cloud-library`), so a visit fetches only new ones. It happens with the index read of a backup run and
of the cloud library.

**A new phone, after the recovery code, in this order:**

1. `folder` records (blurred folders) **before any thumbnail is shown**, local or from the cloud library: a folder the user blurred must not
   flash unblurred on the new phone.
2. `setting` records, if the owner wants settings to follow (section 12).
3. `tag`, `album`, `albumpref`, `list`, `memory`: they need no file.
4. `file` records wait in a table of their own, keyed by locator, and are attached as files appear: at once for files already on the phone
   (copied by a transfer), and as each file is restored from the bucket. The cloud library can show a tag or a rating on an item that is not on
   the phone, since an entry's folder, name and size give its `p`.
5. `fav` needs MediaStore's own consent dialog for files the app does not own (`createFavoriteRequest`); it is offered once, as a batch.

**The first time on a phone that already has data** (the owner's phone today): everything local is written as records stamped with the time
of that first use, after the bucket's records were read. Where both have a value for one register, **the bucket's stands** (an older phone's
unsynced state does not overwrite what is already shared); sets are united. For the owner to confirm.

## 8. Deleting

- Removing a tag from a photo, a photo from an album, a rename, a cleared date: a tombstone (`v` null), ordered like any write.
- Deleting a tag or an album: its `name` becomes null; readers drop its links and members. The uid is never used again.
- A photo deleted from the phone: its records stay. It may come back from Trash or from the bucket, and should find its tags.
- **"Delete from backup" (format 2) and the purge do not touch `u/`.** So after an item is erased from the bucket its records remain: a keyed
  hash of its folder, name and size, its hash, and its tags. They name no file in clear and open only with `M`. Whether an erase should also
  write tombstones for that file's records is for the owner (section 12).
- **Erasing history** (the batches a base covers) would be the first code that sends a `DELETE` under `u/`. Format 2 allows exactly one
  caller of the erase request and a source scan holds that. This design does **not** ask for it.

## 9. Privacy

- The provider sees: that `u/` exists, how many objects it has, each one's size and time. From that: roughly how much organising happens and
  on which days a backup carried some. It cannot see a tag, an album's name, a folder, a date, which files are tagged, or how many devices
  write. **Sizes are exact** in version 1; for these small objects padding the plaintext to a multiple of 4 KiB with blank lines (which a
  reader ignores) is cheap and is proposed.
- Tag and album names can be as private as the photos. They are only ever inside sealed chunks, in the sealed outbox, and in the app's own
  stores where they are today. They are never in a log (`LogHygieneTest` gains the new record types), a notification or an object key.
- Blurred-folder names leave the phone for the first time (sealed). The per-file flag `p` already does, in each entry.
- The consent sheet for a bucket says what is sent. It gains one line, and **the sync is a switch of its own, off until the user turns it
  on**: "Also keep my tags, albums and choices in the backup". PRIVACY.md, the README and both policies say the same.
- Share links (`link`) carry each link's secret. A holder of `M` can already open every object, so nothing new is exposed to them; it is
  still a list of live links in one more place. Owner decision.
- **The Vault is not part of this.** Its promise is that it never leaves the phone, and its keys are its own. See section 12.

## 10. Failure modes

| What goes wrong | What happens |
|---|---|
| A batch does not open, or is not strict text | Counted as damage and said; its records are missing until the writer's next base. Every other batch is read |
| A device's `seq` has a gap | Said; a base from that device, or from any device that had read the missing batch, closes it |
| The base is lost | The batches it covered are still in the bucket (nothing is deleted); a reader that finds a gap below the oldest base it has reads them |
| A kill between the `PUT` and clearing the outbox | The records are sent again in another batch. Merging is idempotent |
| The outbox is lost (`pm clear`) | Edits made since the last upload are lost. Everything uploaded comes back |
| Two phones edit one thing offline | The later `at` wins; the other value is gone (section 5) |
| A phone with a clock far ahead | Wins conflicts until read; corrected at its first request |
| A reader of a newer record format | Skips batches with `ud` above 1, keeps unknown kinds and fields, says that part is newer |
| An old phone (R20b to R22) on the same bucket | Reads and writes photos as before; its own tags stay on it; nothing it does harms `u/` |
| The recovery code is lost | Nothing here helps: the user data is sealed with `M` like everything else |
| The hash of a file is unknown and it was renamed | Its records wait unattached (section 4). Shown as a count in the page, not silently dropped |
| `u/` objects in a bucket whose backup is stopped and set up again as new | A new repository needs an empty folder, so they cannot be mixed with another key's |

## 11. Test plan

1. **The compatibility proof first** (section 2.3): every existing reader, unchanged, on `vectors/repo-ud/`, equals `vectors/repo/expected.json`;
   the setup's look, the weekly check's stray counts and `vectors/lines2/purge.json` give the same answers with `u/` objects present.
2. **Records and merge** (plaintext vectors, every port): line verdicts; the merge as a property test (any order, any duplication, the same
   state); ties on `at`; tombstones against late writes; two tags with one name; two locators that are one file; unknown kinds kept.
3. **Locators**: `p` from folder, name and size in every port; the `SameFile` cases (case of a folder, a blank recorded folder) decided and pinned.
4. **Writer**: the order `PUT`, `HEAD`, clear; a kill at each step; a base after 50 batches; the cap of 2,000 records; no request when
   nothing waits; nothing but sealed bytes in the outbox and the object (a scan of both for a known tag name).
5. **Stores**: each store (`tags.db`, dates, albums, album choices, blurred folders, memories, settings) round-trips through records and
   back, including what a store cannot hold yet (a record for a file not on the phone).
6. **The drill, extended** (REBUILD_DRILL.md's rig, which already seeds a tag, a date, an album, a hidden album and a blurred folder):
   back up, `pm clear`, set up with the code, and require the five stores to hold what they held, with the requests counted; then the same
   with a second install as the second phone (edit on both while apart, bring them together, require one state on both); a lost batch; a lost
   base; a kill during the upload; a blurred folder restored before the first thumbnail.
7. **A real bucket**, once: the object count, sizes and request counts against the numbers of section 6.

## 12. For the owner to decide

1. **The name and kind**: `u/` and kind 6, and the folder-name rule of section 2.2 (new setups only).
2. **What is in scope for the first version.** Proposed: tags, ratings, labels, dates, albums, album choices, blurred folders. Open:
   settings (a phone and a tablet may want different ones), memories' choices, favourites (needs a consent dialog on restore), share links
   (their secrets), the free-up record (where a freed file's only copy is).
3. **The Vault.** Not in this design. If it should survive a lost phone without a manual export, the safe shape is a separate feature: the
   Vault's own export file (already encrypted with the Vault's recovery code or a passphrase, never with `M`) stored as an opaque object, so
   the bucket's code alone never opens it. It changes what the Vault promises and its size is the Vault's size. A decision of its own.
4. **People's names.** A name belongs to a cluster of face vectors that only exists on one phone. Syncing names means syncing vectors, which
   is biometric data in the bucket. Not proposed.
5. **Conflicts**: last writer wins everywhere, or show a conflict for ratings and dates.
6. **The first use on a phone that already has data**: the bucket's value stands where both have one (proposed), or the phone's.
7. **After an erase (format 2)**: keep the file's records (proposed, they are small and sealed), or tombstone them.
8. **History**: keep every batch for ever (proposed), or add a guarded erase under `u/` later.
9. **Padding** of batches to 4 KiB, and whether the switch is off by default (proposed) or on.
10. **Users without a bucket**: the same batches could be written to a drive backup's folder or to an export file. Not designed here.
11. **The recovery code.** This design does not remove the single point of failure the drill showed: the phone's only copy of the code is in
    the file that is lost with the phone's storage. A reminder to confirm the code is written down is a separate, small change.

## 13. What this design has not checked

- No reader or writer was built, so every size and request count here is arithmetic, not a measurement.
- The table of section 2.1 was read from the Kotlin, Swift and JS sources at `9ba97219` and from CLOUD_DELETE.md; the format 2 readers are
  on branches of their own and were read only as their spec. The compatibility proof of section 11 is what would settle it.
- Whether `p` should fold the folder's case as `SameFile` does (Android's shared storage does not tell `DCIM/camera/` from `DCIM/Camera/`).
- How a tablet or the iPhone app, whose folders and names differ, should resolve a locator: by `h` only, in practice.
