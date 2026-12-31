# The user's own data in the bucket

Written 30 Dec 2026, revised twice on 31 Dec 2026: after the design review (its findings B1 to B7 are answered in section 15) and after
the review of slice 0 (the limits of 2.3, and the holes it found in sections 3 and 5 to 7), and after the owner
approved "Move to cloud" ([MOVE_TO_CLOUD.md](MOVE_TO_CLOUD.md), on a branch of its own). **Built so far: slice 0 only**, the format layer
of section 2: kind 6 in every port's table, the reader's limits, the health value of `u/`, sealed vectors and the proof that today's readers
do not see `u/`. **No record is written or read by the app, and there is no screen for it.** Sections 3 to 11 are still a proposal; section
14 is what the owner has to decide before slice 1.

It follows from [DATA_LOCATIONS.md](DATA_LOCATIONS.md) (what the app keeps only on the phone) and [REBUILD_DRILL.md](REBUILD_DRILL.md) (what
a cleared phone gets back today: the backup, and none of the user's own work). The bucket format is `sealed-bucket/spec/FORMAT.md`; format 2
(delete) is `sealed-bucket/spec/CLOUD_DELETE.md`.

## 1. What it is for

Tags, ratings, colour labels, dates set in the app, the user's albums, album choices and blurred folders live in the app's storage only.
Clear storage, an uninstall or a new phone loses them, two phones never agree, and an item moved to the cloud has no row on the phone to hang
them on. The goal: **a phone that has the recovery code gets them back from the bucket, two phones on one bucket converge, and an item keeps
them whether its file is on the phone or only in the bucket**, with nothing readable by the provider and no change to any byte a version 1
or format 2 reader reads.

**In the first version:** tags (name, colour, which files), star ratings, colour labels, dates set "In Photos only", the user's albums (name,
members, cover), blurred folders, album choices (pinned, hidden, renamed, the view of one album).

**Out, decided by the review:** the order of the albums row, settings, favourites (MediaStore's own column), share links, the free-up record,
memories' choices, people's names (they belong to face vectors, which would be biometric data in the bucket), the Vault (a feature of its
own, never sealed with `M`), and the recovery code (it is never put under `u/`, in any form).

## 2. Where it goes: a new prefix `u/`, a new kind 6 (slice 0, built)

| Object key | Kind | What it is |
|---|---|---|
| `u/<name>` | sealed, kind 6 | One **batch** of user-data records, written once and never changed. `<name>` is 32 lower-case hex characters, random |

- **The container is the one of FORMAT.md section 4, unchanged**: the 24-byte header (`GCB`, version 1, kind byte 6, chunk exponent 16,
  two zero bytes, a fresh random 16-byte salt), then the plaintext in chunks of 64 KiB (the chunk size of kinds 2 to 5), AES-256-GCM with
  the counter nonce, the authenticated data `"gcb1" || header || id`.
- **The key is per object, as the spec makes every key**: `HKDF-SHA256(ikm = M, salt = the header salt, info = "gcb1/obj" || 0x06 || id)`,
  where `id` is the 16 bytes of the name followed by 16 zero bytes, exactly as a segment (kind 3) and a share manifest (kind 5) use their
  names. The same `id` is in the authenticated data, so a batch copied to another name, or two swapped, does not open.
- **Nothing is in plaintext and nothing is in a header** beyond what every object's header holds (the kind and the chunk size). No
  `x-amz-meta-*` header, `Content-Type: application/octet-stream`. No device id, count, date or kind of record is outside the sealed chunks.
- **`repo.json` does not change and `gcb` is not raised.** A bucket with `u/` objects is still a version 1 bucket (or a format 2 one, if it
  holds tombstones). Raising `gcb` would lock every older reader out of the photos for the sake of data they do not read.

**What slice 0 added to the code** (table rows only; no caller):

| Port | Where | What |
|---|---|---|
| Rust | `rust/core/src/format.rs` | `KIND_USER_DATA = 6`, exponent 16 |
| Kotlin | `CloudFormat.KIND_USER_DATA`, `userdata/UserDataSeal.kt` | the kind; `seal`, `open`, the name rule and the limits below; `UserDataHealth`; `UserDataLook.look` (the listing read in pages, with its stops), `plan` (a list in hand sorted into fetch and leave, no request) and `fetch` (one batch, read with a batch's limit) |
| The oracle (the frozen JCA copy) | its `CloudFormat` | the one row; `OracleCopyTest` undoes exactly that row before it compares the copy with the trunk blob, so nothing else can ride along |
| JS | `js/lib/container.js` | `KIND.USER_DATA`, exponent 16 |
| Swift | `Container.swift` | `kindUserData`, a name only: Swift has no table of kinds (any kind but 1 has exponent 16) |

Before this, Rust, Kotlin and JS answered "another kind of object" for kind 6 (class C6 of FORMAT.md section 5). Swift never did: it has no
table, gives every kind but 1 the exponent 16, and refuses an object only when the kind byte is not the one its caller expects. C6 now starts at kind 7; the parsers
differential pins both sides (a kind 6 header opens as kind 6 in all three readers, as any other kind in none).

### 2.1 What every existing reader does with it

The review confirmed this table for the Kotlin readers of main and of the release branches that exist (`rel/r18` to `rel/r21`), the Swift core, the JS viewer, the Rust core, `b2-check` and the purge.
Slice 0 turns it into a test (section 2.4).

| Reader | What it lists or opens | So `u/` is |
|---|---|---|
| Android (Kotlin core, Rust readers) | `ListObjectsV2` of `o/`, `t/`, `x/`; of the bare prefix with `max-keys` 1 or 3 (Test connection, the setup's look); `GET` of `repo.json`, `k`, named `o/`, `t/`, `x/` | never listed, never read. Not a stray: strays are counted under `x/`, `o/` and `t/` only |
| The setup's look at a folder | The first 3 keys of the folder | unchanged: `u/` sorts after `k`, `o/`, `repo.json`, `s/`, `t/`. A folder that holds only `u/` objects is "This folder already holds files", as for any leftover |
| The weekly check (reconcile) | `o/`, `t/`, `x/` | untouched. It never adopts or counts a `u/` object |
| iPhone core (Swift) | `o/`, `t/`, `x/` | never listed |
| The web viewer (JS) | `x/`, named objects, `s/<shareId>` | never listed |
| The share service | Makes no list request; signs addresses of named `o/` and `t/` objects | not involved |
| Format 2's purge | Builds names from a kind `o` or `t` and an id only | cannot be reached. A `u/` object is not an index line, so it is never a "newer line" and **never pauses the purge or Free up space** |

This is why the data is **not** put in the index (a line of a new kind is "newer" to format 2 and pauses its purge), **not** under `x/` (every
reader would count an object it cannot open as an unreadable segment and warn for ever), and **not** in an object's own metadata block
(written once with the photo, never updated).

### 2.2 The folder name

`CloudFormat.TOP_NAMES` (`o`, `t`, `x`, `k`, `s`, `repo.json`) may not be a part of the folder prefix, and a saved prefix that has one is
refused when it is loaded. `u` is **not** added there: that would refuse a backup whose folder already has a part named `u`. It is not needed
for safety (a repository in `phone/u/` puts `phone/u/o/...` under the `u/` of `phone/`, and a `u/` reader takes only names of exactly 32
lower-case hex characters, so they are strays to it). **Proposed for slice 1:** the setup form refuses `u` as a part for new setups only.

### 2.3 The reader's limits and the health of `u/`

All checked **before anything is fetched or opened** (`UserDataLook.look` for a paged listing, `plan` for a list in hand, `fetch`,
`UserDataSeal.open`). A reader of `u/` never uses `listAll`. The stops fail towards `cut`: a bucket with exactly 20,000 names whose
provider hands a token for an empty last page is called cut though nothing was left out. Nothing calls these yet; slice 3's reader inherits them.

| Limit | Value | Past it |
|---|---|---|
| A batch's plaintext | 1 MiB (16 chunks) | a writer starts another batch; an object listed as longer than the sealed length of 1 MiB is never fetched (`tooLong`) |
| A listed length the format cannot make | | never fetched (`unreadable`) |
| A name that is not 32 lower-case hex | | a stray: left alone, never fetched, not counted against the read |
| Batches taken from one listing | 10,000 | the rest are not looked at and the read says it was `cut` |
| Names of any sort taken from one listing, strays counted | 20,000 | the listing stops there, `cut`: a folder filled with names that are no batch's cannot make a reader list for ever |
| Listing requests of one read | 100, of 1,000 names each; only the 1,000 asked for are read from a page | `cut`; also at a token given before, one over 1,024 characters, or a page that says more follow and gives no token (`S3Client.Page.unfinished`) |
| Bytes read of one batch | the sealed length of 1 MiB, passed to the client as its limit (its own default is 64 MiB) | the fetch of **that batch** stops at the limit and it is counted `tooLong`, as one listed too long is; the other batches are read and merged. The listing's length is not trusted: a body longer than listed but under the limit is opened like any other, and counts `unreadable` if it does not open |

`UserDataHealth` (`unreadable`, `tooLong`, `strays`, `cut`) **is a value of its own: neither it nor `LibraryHealth` holds or extends the other**. Damage
under `u/` says nothing about the list of photos: it never marks the library incomplete, never pauses a purge, never blocks Free up space.
Tests hold that the two types stay apart and that no other file of the package names `u/` or kind 6 yet.

A cache of batches on the phone goes in a folder of its own (`no_backup/cloud-userdata/`), **never in the segment cache's folder**: that
cache removes every file whose name is not in the listing of `x/`.

### 2.4 Vectors and the proof: additive only

- `sealed-bucket/vectors/repo/`, `share/`, `sigv4/`, `code/`, `lines2/`: **not one byte changed.** The tree gained files, and its README one
  line (a test requires the README to name every folder).
- New: `sealed-bucket/vectors/userdata/`: three sealed batches (`bucket/u/<name>`: empty, small, two chunks) under the master key of
  `vectors/repo`, so `repo/bucket` and `userdata/bucket` laid over each other are one repository, and `expected.json` (names, salts, sizes,
  hashes). Made by `UserDataFixturesTest`, which fails when the committed bytes are not what the code makes. Their plaintext is filler: the
  record format of section 4 is not built, and no reader may take meaning from it yet.
- Rust, JS and Swift open the three batches and refuse them under any other kind or name; the live interop check (`tools/vectors/check.sh`)
  seals a batch in every port and opens it in every other. The JS viewer's own read of `vectors/repo` is held equal with `u/` present.
- **The proof** (`UserDataInvisibleTest`, Kotlin, against `FakeS3Server`): a repository made by a real backup run is read by today's readers
  (the setup's look, the library, the weekly check, a backup run, a restore), then read again with `u/` holding three batches, a stray, an
  object that is not a container and one past the size limit. Every answer is equal, the lists of requests are equal, and no request names `u/`. So that the
  test can fail: the same four objects put under `x/` instead do change the answers, and the test requires that they do.

## 3. Which item a record is about: the hash of its bytes

**A record about a file names it by the SHA-256 of the file's bytes, 64 lower-case hex characters.** It is the value an index entry already
carries as `h256` and the ledger keeps for every uploaded file. Nothing else is part of the identity: not a MediaStore id (it means nothing on
another phone and is gone when the file is moved to the cloud), not a path or name (a moved or renamed file is the same item), not the
bucket's object id (it changes when a file's modified time does).

- **Two records are about the same item when their hashes are equal.** One value, compared whole: the relation is transitive, which the first
  draft's two-part locator was not (B1).
- **Moved, renamed, restored, moved to the cloud, restored from it:** the bytes are the same, so the item is the same and nothing has to
  be done to the records.
- **Changed bytes are another item.** When the app itself makes the new bytes (its editor saving over a file, a conversion, a date written
  into the file), the save is the user's action: it writes ordinary records for the new hash with the values the old one has at that moment
  (what `TagStore.remap` does on the phone today). When another app changes a file, nothing is written: the phone keeps showing its own
  values on its own row, and the bucket's records stay on the old bytes. Owner decision 3.
- **A file that has never been hashed** (not backed up, or an entry "found again" with no hash) is hashed when its first record is uploaded,
  not when the user taps: one read of the file, during the run. A record whose file is gone before it could be hashed is not uploaded; it is
  counted and said. A record line may carry `z`, the file's length, as a hint: a reading phone hashes only its unhashed files of that length
  to look for the item. `z` is never compared as identity.
- **Move to cloud needs the hash first.** An item may be moved only when its entry has an `h256` that was checked against the phone's bytes
  in that run; an entry without one is hashed and re-entered first. That is a requirement on MOVE_TO_CLOUD.md, not a choice here.

- **Two files with the same bytes are one item, on every phone.** A tag on one copy shows on the other, and removing it from one removes it
  from both. Today's stores keep them apart (two MediaStore rows). This follows from the identity and is not a choice inside it; decision 3.
- **A cloud-only item whose entry was rebuilt has no hash.** An entry rebuilt from an object's own metadata block carries no `h256`
  (FORMAT.md section 5, `rb`), so nothing can be said about that item until its entry has one. The library-integrity work (branch
  `feat/library-integrity`) rewrites rebuilt entries with their `h256` at the next backup run; until that run, such an item shows no records
  and takes none.

Folders (blurred folders, a folder album's choices) are named by their relative path, as today. They are not files and nothing above applies.

## 4. The records

A batch's plaintext is strict UTF-8 and strict JSON, one object a line, lines ended by `\n` (the index's rules, FORMAT.md section 5: a key
twice is damage, types are never coerced; the Rust strict reader is reused). Blank lines are skipped.

**First line:** `{"ud":1,"dev":"<16 hex>","seq":<N>}`

- `ud`: the record format, 1. A batch whose `ud` is above 1 is **newer**: not read, counted, never damage.
- `dev`: the writer's device id, 64 random bits made when the switch is first turned on in an install. Not made from any hardware value.
  Every record of the batch is that device's.
- `seq`: 1, 2, 3 ... per `dev`. A number a device's batches skip is a **gap**, and is said.

**A record line:** `{"k":"<kind>","s":"<subject>","f":"<field>","v":<value or null>,"at":<ms>}`, and `"z":<bytes>` on a `file` line.
A line in a batch written by tidying (section 7) also carries `"dev"` and `"q"`, the device and `seq` of the batch it came from, so ties
break as they did; a line without them takes its batch's. Such a batch's first line carries `"had":{"<dev>":[[<from>,<to>],...],...}`: for each device, the runs of `seq` of the batches it
replaces, exactly those it read. A number inside a run is not a gap; **a number in no run and on no batch is still a gap and is still
said**, so tidying never hides a batch that was already missing (a single highest number would).

| `k` | Subject `s` | Fields `f` and their values |
|---|---|---|
| `file` | The item's hash (section 3) | `stars` 0 to 5; `label` 0 to 6; `date` ms, `date.est` bool; `tag:<tag uid>` bool; `in:<album uid>` ms added, or null |
| `tag` | Tag uid (16 hex, random, made with the tag) | `name` string, `colour` int, `gone` true, `to` a tag uid (section 5.3) |
| `album` | Album uid (`VirtualAlbum.id`) | `name`, `created` ms, `cover` (an item's hash or null), `gone` true |
| `albumpref` | A folder's relative path, or an album uid | `pinned` bool, `hidden` bool, `rename` string or null, `view` string |
| `folder` | A folder's relative path | `blur` bool |

`v` null is a **tombstone** for that field and is kept. Unknown `k`, unknown `f` and unknown members of a line are **kept as they are and
merged by the same rule**, so an older build never drops what a newer one wrote. A line that is not strict JSON, lacks `k`, `s`, `f` or `at`,
has a member of the wrong type, or has an `at` outside section 5.2 is damage: counted, skipped, the rest of the batch read.

## 5. How two phones converge

### 5.1 The rule

- **Every (`k`, `s`, `f`) is one last-writer-wins register**, except the two set-once fields of 5.3. The record with the greatest effective
  `at` wins; equal, the greater `dev`; equal again (one device, one millisecond), the greater `seq`, then the later line.
- A set (a file's tags, an album's members) is one register per member: adding on one phone and removing on another are two writes of one
  register; two phones adding different tags both keep theirs.
- **The merge is a pure function of the set of batches and of the `LastModified` the bucket lists for each** (5.2): any order, any number
  of times, the same result. A batch uploaded twice changes nothing. It is **not** a function of the batches' bytes alone: see 5.2 on a
  bucket moved to another provider.
- **A read that is not whole is not applied** (section 7): a phone's own state only ever takes the merge of every batch the bucket
  lists. The one merge of a part is tidying's (section 7): it is written back to the bucket as batches and **never applied to the
  phone's state**.

### 5.2 `at` is bounded (B6)

- A writer stamps an edit with `max(its best time, the largest effective at it has read or written + 1)`, its best time being its own clock
  plus the last offset it learned from the bucket's `Date`.
- **A reader caps it:** the effective `at` of a record is `min(at, the batch object's LastModified + 1 day)`. `LastModified` is the
  provider's clock, from the listing, and is kept with the cached batch. So a phone whose clock is a year ahead wins conflicts for at most a
  day after its upload, not for a year, and the `+ 1` step of every other phone starts from the capped value, so one bad clock cannot drag
  the rest forward.
- **`at` must be an integer from 0 to 2^53 - 3.** A line with `at` of 2^53 - 2 or more, or below 0, is damage. The step can therefore never
  reach a value a JSON reader cannot hold.
- `at` 0 is kept for seeded records (section 6.2). No edit is stamped 0.
- What this trusts: the provider's `LastModified`. The provider can already withhold or delete any object; it gains the power to order two
  conflicting edits made within a day of each other, and nothing else.
- **A bucket moved to another provider.** Every object gets a new, later `LastModified`, so every cap loosens and a record that was capped
  (written by a clock more than a day ahead) gets its written `at` back. Where such a record was one side of a conflict, the winner can
  change after the move. Only capped records are affected. So that all phones still agree, **the cap always uses the `LastModified` of the
  listing just read, never one kept in the cache**: after the move every phone computes the same new result at its next read. Not fixed
  here: the result before and after the move can differ. Slice 1 names it as a case.

### 5.3 Tags and albums: `gone` and `to` are set once (B7)

- **`gone`.** Deleting a tag or an album writes `gone` true. It is not a register: **once any batch holds it, it holds for ever**, whatever
  the `at` of anything else. A gone tag's links and a gone album's members are ignored and its other fields are no longer applied. The uid is
  never used again; making "Beach" again makes a new tag. So a late write from an offline phone cannot bring a deleted tag back half alive,
  and a delete cannot be undone by a rename that raced it.
- **`to`, an alias.** `tags.db` holds one tag per name (NFC, case folded). When a phone has read two live tags with one name that are not
  already one tag, it writes `{"k":"tag","s":"<greater uid>","f":"to","v":"<smaller uid>"}`. From then on the two uids are **one class**,
  whose root is its smallest uid. Names are compared only to decide whether to write an alias; **the merged state never depends on the
  current names**, so a later rename renames the one tag and cannot split it. Every phone that sees the pair writes the same line, so it
  is idempotent. A `to` that does not point at a smaller uid is damage, so a loop cannot form.
- **Which uid an edit is written to.** A phone's tag row carries one uid: the one it made the tag with, or for a tag it first got from
  the bucket, the class's root at that read. **Every link and every edit of the name or colour is written to that uid, before and after
  a join; a phone never re-points its row to the root.** Reading, the class has one `name`, one `colour` and, for each file, one link:
  each is the last write (5.1) among the same field on every uid of the class.
- **When `gone` meets `to`: `gone` wins, and it does not spread.** Phone A deletes tag X while phone B, which still saw X live, joins its
  own Y to it. Both lines are set once and neither can be taken back, so the rule must not depend on which was read first:
  **an alias with a gone uid at either end is void, and `gone` never travels along an alias.** A gone uid's own links and edits are
  ignored; the uid at the other end stays a live tag of its own. With `Y to X` and X gone: Y stays, with every link and edit B ever
  wrote, **those made after the join too, since B wrote them to Y**. What goes with X is what was written to X: A's own, which A
  deleted, and those of a phone whose row carried X because it first read the tag as X. A sees "Beach" again after the next read and
  can delete it again. **Deleting a joined tag is the user's action on all of it: the app writes `gone` for every uid of the class.**
- **The order the rules are applied in**, so that every phone works out the same classes from the same lines:
  1. the gone uids: every uid with a `gone`;
  2. the aliases that count: every `to` neither of whose ends is gone. **Void aliases are dropped here, before any target is chosen**;
  3. for a uid with more than one alias left, the smallest target stands;
  4. chains are followed to their end; that uid is the root.

  Example: X < Y < Z, with `Y to X` and `Z to X` written, then X deleted. Both aliases are void, so Y and Z are two live tags of one
  name, which `tags.db` cannot hold; a phone that reads that writes `Z to Y`. In step 3 Z's aliases are `Z to Y` only, since `Z to X`
  went in step 2, so Y and Z are one tag. Had the void alias still competed, its smaller target would have won and then been void, and
  Y and Z would have stayed apart for good.
- **Named cases for slice 1:** `gone-then-to` and `to-then-gone` in both uid orders (one state whatever the order read);
  `delete-of-a-joined-tag`; `edit-after-join-survives-the-root's-delete`; `void-alias-dropped-before-the-target-is-chosen` (the example).
- Albums may share a name today and are never joined.

## 6. What writes a record

### 6.1 Only what the user does (B3)

**A record is written by the code path of a user's action, at the call site, and by nothing else**: add or remove a tag, rate, label, set
or clear a date, make, rename or delete an album or a tag, add to or remove from an album, set a cover, pin, hide, rename or change the view
of an album, blur or unblur a folder, and the app's own save of changed bytes (section 3).

**No record is ever made by comparing a store with the bucket, and none by a store's own housekeeping.** `TagStore.reconcile` (which drops
what belonged to files gone from the phone and Trash for 30 days), the albums' and dates' pruning, `SameFile` re-attachment after a restore,
and Clear storage write nothing. So a phone that forgets something locally never turns that into a delete on every other phone; what it
forgot is still in the bucket and is attached again when the file returns.

**Two writers are not a tap on a photo, and the list names them as such:** the seed of 6.2 (written once, after the user confirmed the
preview) and the alias line of 5.3 (written by a reader that sees two live tags of one name; never a tombstone, never a `gone`). A source
test holds the rule: the outbox's append has a fixed list of callers, each user action, the seed and the alias among them by name, and no
store's reconcile or prune.

### 6.2 The first time on a phone that already has data (B2)

Turning the switch on does three things, in this order:

1. Read `u/` and merge it.
2. **Show a preview before anything is written or applied:** how many tags, albums, ratings, dates and choices the backup holds; how many
   this phone would add; and each place where both have a different value for one thing. For those, **the user chooses: keep the backup's
   or keep this phone's**, for all of them or kind by kind. Where the backup's value was edited on some phone, "keep the backup's" is
   the default. **Where the backup's value is only a seed (`at` 0, never edited anywhere), nothing is chosen for the user**: those are
   listed apart, marked "from another device's first sync", and Confirm stays off until one side is picked. Cancel leaves both sides untouched and the switch off.
3. On confirm: every local value **for which the bucket has no record at all** is written as a seed record with **`at` 0**. Sets are
   united (a member only this phone has is seeded; a member the bucket has removed stays removed). **A seed never writes a tombstone**:
   what this phone lacks is not a statement that it should be gone. Where the user chose "keep this phone's", the phone's value is written
   as an **ordinary edit stamped now**: it is the user's action, made on that screen, and it wins as any edit does.

Since any real edit has an `at` above 0, a seed loses to every edit ever made anywhere, including one uploaded later by a phone that was
offline. Two phones seeding at once and differing: the greater `dev` stands, the same on both.

**What this does and does not protect (the order matters).** A near-empty tablet that joins a bucket which **already has records** can add
what only it has and overwrites nothing unless its user picks "keep this phone's". But the first phone to turn the switch on makes the
backup: if the tablet is first, its seeds are the backup's values, and when the phone with years of choices joins, every register both have
shows in its preview as a difference. The choice in step 2 is what keeps that from being a silent loss: those values are bare seeds, so
the preview has no default for them, says how many there are and that the backup's side was never edited, and waits for the user. Without that choice the
rule would hold only when the rich phone goes first. Registers only the rich phone has are seeded either way.

## 7. Writing: when, how much

- **An edit is written at once to a local outbox**, `no_backup/cloud-userdata.journal`, each record sealed as the index journal seals an
  entry. The app's own stores stay the source of what the screens show; the outbox is only what has not reached the bucket. An outbox line
  names its file by the phone's own row and, when known, the hash; the hash is filled in at upload (section 3).
- **A backup run uploads the whole outbox (B4).** As many batches as it takes, each up to 1 MiB of plaintext (about 7,000 records), one
  `PUT` and one `HEAD` each, in `seq` order, after the index segment. There is no "one batch a run" rule: a seed of 60,000 records is nine
  batches in one run. A run with nothing to copy and an empty outbox still makes **no request**.
- **Without a run for a day** and with the outbox not empty, the same work is queued under the backup's own network and charger rules.
- **An outbox entry is cleared only after its batch's `PUT` and a `HEAD` of the right length.** A kill in between sends the same records
  again under a new name and a new `seq`: harmless.
- **There are no bases (B5).** Every batch is a plain list of records and every reader reads every batch once (cached, still sealed, in
  `no_backup/cloud-userdata/`). Nothing claims to stand for other batches, so there is nothing a reader has to take on trust. A record is
  110 to 170 bytes; a new phone fetches every batch once (one list request per 1,000, one `GET` each).
- **How soon the limit of 10,000 batches comes.** Every run that has an edit waiting writes at least one batch, so the count grows with
  runs, not with days: at one such run a day, 27 years for one phone and 9 for three; at ten a day (a run after each new photo, with an
  edit in between), under 3 years for one phone and under one for three. The first draft's "27 years" was the best case only.
- **A cut read is not merged.** Past the limit a listing is cut, and merging part of the batches would drop edits and tombstones. So
  **a read whose health says `cut` applies nothing**: the phone keeps the state of its last whole read, keeps its own edits in the outbox
  and on screen, and uploads none of its outbox until a read is whole again. **The only thing it may write under `u/` meanwhile is
  tidying's own batches** (below), which carry no edit of this phone. The same holds for a listing that fails part way. An
  unreadable or too long batch does not stop the merge: it is one writer's batch, the same for every phone, counted and said (section 12).
- **Names in time order.** A writer names a batch with the upload time in the first 6 bytes (seconds by the bucket's clock, big-endian)
  and 10 random bytes. The provider already sees that time as `LastModified`, so the name tells it nothing new, and the listing is then in
  upload order: a cut at the limit on batches leaves out the newest, the same on every phone, and what it lists is the oldest. **That
  is not promised for every cut**: a page holding more than was asked for is read only in part, and a listing that ends without a token
  ends early, so what was listed can have holes. Tidying does not need it to be otherwise (below). The vectors' names are not made this way and need not be: a reader takes any 32 hex characters.
- **Tidying, and why a cut is never a dead end.** Tidying replaces the **oldest listed batches** with fewer batches that say the same.
  It needs no whole read, only the oldest part of the listing, which a cut read has. It works because the merge does not care how the
  batches are grouped: the last write of a register among the old batches, kept with its effective `at`, its `dev` and its `seq`, wins
  or loses against any newer batch exactly as before, and `gone` and `to` are set once. The order, each step safe to be killed after:
  1. Read the oldest batches of the listing, up to the limit. **Left out, never erased, and still counted afterwards:** a batch that
     does not open or is too long; a batch whose `ud` is above 1 (a newer build's: this one cannot say what it holds, so it may not
     replace it); and a batch with any damaged line (rewriting it would wipe the count of its damage, and the line itself).
  2. Merge those alone, and write the result as ordinary batches: for every register the winning line, with its effective `at` and the
     `dev` and `seq` it had; every `gone`; every `to`. **A line of a kind or a field this build does not know is merged by the same
     rule and written with every member it had, known or not** (section 4's promise holds through a tidy). They are **named with the
     time of the newest batch they replace**, so they sort where it did.
  3. `HEAD` each new batch, then list again and find each one at its length.
  4. Only then erase, by name, exactly the batches read in step 1. Nothing else under `u/` is erased by this, ever: not a stray, not a
     batch that was not read, not one uploaded meanwhile.

  Any set of batches can be replaced by its own merge, so holes in what was listed do not make a tidy wrong; they only mean the next
  listing may still be cut and another tidy follows. Killed after 2 or 3: old and new both there, and the merge is the same (idempotent); the next tidy does it again. Two phones tidying
  at once: two equal sets of new batches, the old ones erased once. A phone that had the erased batches cached merges the new ones to
  the same state. After a tidy of a cut bucket the next listing is whole, and reading, merging and uploading go on.
- **When it runs.** By itself, in a backup run on the charger and an unmetered network, **once the listing holds 5,000 batches**, and at
  once when a read is cut **by the limit on batches**. A cut that lists fewer than 5,000 batches (strays, or a listing that did not
  end as one does) starts no tidy: there is nothing for it to shrink, and it would run again at every backup for nothing. Such a read
  is tried again once a day. With the doc's own heavy case (three phones, ten runs with an edit a day) that is about every six months. So
  tidying has to ship **with the first version that writes** (slice 3), not after it: a writer without it reaches a limit it cannot get
  back from. It is the first `DELETE` under `u/`, and format 2 allows exactly one caller of the erase request: that is decision 13, and
  the owner's yes to it is a condition of slice 3.
- **A folder flooded with names that are not batches.** Strays count toward the 20,000 names, so enough of them cut every read, and
  tidying cannot help (it erases batches only). **The app erases nothing there.** A name that is not 32 lower-case hex characters is
  not this version's, but it may be a later version's: this build cannot tell a stranger's file from a newer build's, so the only
  names it ever erases under `u/` are batches by its own rule that it has read and rewritten. The Backup page says so in words of its
  own, with the count: "The backup's folder for tags and albums holds 20,000 files this version does not know. Sync is paused.", says
  to update the app first, and failing that to remove them with the provider's own tools. No erase is offered.

## 8. Reading, and what a new phone restores

One `ListObjectsV2` of `u/` and a `GET` of each batch not yet cached, with the index read of a backup run and of the cloud library.

**A new phone, after the recovery code and the switch, in this order:**

1. `folder` records (blurred folders) **before any thumbnail is shown**, local or from the cloud library.
2. `tag`, `album`, `albumpref`: they need no file.
3. `file` records are kept in a table keyed by hash and shown wherever that hash is: on a local row (section 9), and **on a cloud-only item,
   whose entry carries its `h256`**. No file has to be on the phone for its tags, rating or albums to show in the cloud library.

## 9. The phone's own tables: keyed by the item, not the row

Today `tags.db` (`media_prints`), `date_overrides.json` and the members and covers of `virtual_albums.json` name a file by its MediaStore id
and a print (folder, name, size). That stays the way a **local** file is found. What changes:

- **Each per-file row gains the item's hash**, empty until it is known (after an upload, a restore, or the hashing of section 3).
- **When an item becomes cloud-only** (Move to cloud has checked the upload and is about to remove the local file): in one write, before the
  file is removed, every row of that MediaStore id is re-keyed to the hash: the id is cleared, the hash is required (Move to cloud refuses an
  item whose rows cannot be given one). The row is then found by hash from the cloud library's entry. If the move stops before the file is
  removed, the row still has both and nothing is lost.
- **When an item comes back** (restore, or the same bytes copied onto the phone): the row with that hash is given the new MediaStore id.
- **Housekeeping skips cloud-only rows.** `TagStore.reconcile` and the other prunes drop rows whose file left the phone; a row with a hash and
  no MediaStore id is not "a file that left" and is never pruned by them. It goes only by the user's action, or when the item is erased from
  the backup (decision 12).
- Covers and album members are re-keyed the same way; an album may then hold items that are only in the cloud.

This table change is needed by Move to cloud **even with the switch off**: without it, moving a tagged item orphans its tags on the one phone
that has them.

## 10. Deleting

- Removing a tag from a photo, a photo from an album, a rename, a cleared date: a tombstone (`v` null), ordered like any write.
- Deleting a tag or an album: `gone` (section 5.3).
- A photo deleted from the phone: its records stay. It may come back from Trash or from the bucket, and finds them by its bytes.
- **"Delete from backup" (format 2) and the purge do not touch `u/`.** After an item is erased from the bucket its records remain: its hash
  and what was said about it, sealed. Decision 12.

## 11. Privacy

- The provider sees: that `u/` exists, how many objects it has, each one's size and time. From that: roughly how much organising happens and
  on which days. It cannot see a tag, an album's name, a folder, a date, or which files are tagged. Padding a batch's plaintext to a multiple
  of 4 KiB with blank lines is cheap and is proposed.
- Tag and album names can be as private as the photos. They are only inside sealed chunks, in the sealed outbox and cache, and in the app's
  own stores where they are today. Never in a log, a notification or an object key.
- Blurred-folder names leave the phone for the first time (sealed).
- A file's hash is already in its index entry. A record adds it for files that were **tagged but never backed up**: the bucket then holds,
  sealed, the hash of a file it does not hold.
- **The sync is a switch of its own, off until the user turns it on**, with its own line on the consent sheet. PRIVACY.md, the README and
  both policies say the same.

## 12. Failure modes

| What goes wrong | What happens |
|---|---|
| A batch does not open, is too long, or is not strict text | Counted in the health of `u/` and said on the Backup page; its records are missing. Every other batch is read. The library, the purge and Free up space are not affected |
| A device's `seq` has a gap | Said. Nothing else can stand in for the missing batch |
| A kill between the `PUT` and clearing the outbox | The records are sent again. Merging is idempotent |
| The outbox is lost (`pm clear`) | Edits made since the last upload are lost. Everything uploaded comes back |
| Two phones edit one thing offline | The later effective `at` wins; the other value is gone |
| A phone with a clock far ahead | Wins conflicts made within a day of its upload, no longer (5.2) |
| A near-empty phone joins a backup that has records | It can add; it overwrites only what its user chooses in the preview; it cannot delete (6.2) |
| A near-empty phone turns the switch on first | Its seeds are the backup's values; the next phone's preview shows each difference and offers to keep its own (6.2) |
| A tag is deleted on one phone and joined to on another | `gone` wins and does not spread (5.3) |
| The bucket is moved to another provider | Caps loosen; a conflict one side of which was capped can change its winner, the same on every phone (5.2) |
| A phone prunes rows for files it no longer has | Nothing is written. The bucket still has them (6.1) |
| A reader of a newer record format | Skips batches with `ud` above 1, keeps unknown kinds and fields, says that part is newer |
| An old phone on the same bucket | Reads and writes photos as before; nothing it does touches `u/` (2.4) |
| The recovery code is lost | Nothing here helps: the user data is sealed with `M` like everything else |
| A file changed by another app | Its records stay on the old bytes; the phone that had them keeps showing its own (section 3) |
| More than 10,000 batches | The read is `cut` and **applies nothing**; the phone tidies the oldest batches (section 7), reads again, and goes on. Until then it keeps its last whole state and its outbox |
| 20,000 names under `u/` that are not batches | Every read is `cut`; no tidy is started; the Backup page says so; the app erases none of them (section 7) |
| A batch's body is longer than the listing said and than a batch can be | That batch is counted too long; the others are merged (2.3) |
| A page of the listing says more follow and gives no token | The read is `cut` (2.3) |

## 13. Slices and tests

| Slice | What | Its tests |
|---|---|---|
| 0 (built) | Section 2 | Kind 6 seals and opens in Kotlin, the oracle, Rust, JS, Swift; refusals; the limits; the vectors; the health types apart; the parsers differential; the proof of 2.4 |
| 1 | Records and merge, no app: line verdicts, the merge, the `at` cap, `gone`, `to`, plaintext vectors in every port | The merge as a property test (any order, any duplication, one state); each of B2, B3, B6, B7 as a named case; `gone` meeting `to` in both uid orders and both read orders, an edit after a join surviving the root's delete, a void alias dropped before the target is chosen; tidying the oldest batches gives the state of the whole (a property test), killed at each step; a cut read applies nothing; a moved bucket (later `LastModified` on every batch) |
| 2 | The phone's tables keyed by item (section 9), with the switch still absent | Each store through a move to the cloud and back; the prunes skip cloud-only rows |
| 3 | The outbox, the writer, the reader, the cache | `PUT`, `HEAD`, clear, a kill at each step; the whole outbox in one run; no request when nothing waits; the fixed list of callers (6.1); tidying from 5,000 batches and on a cut read, its one erase caller held by a source scan; a newer build's batch and a damaged one are never erased; unknown lines survive a tidy whole; no tidy on a cut by strays |
| 4 | The switch, the preview, the Backup page's line | The drill of REBUILD_DRILL.md extended: `pm clear`, the code, and the stores hold what they held; a second install as a second phone |

## 14. For the owner to decide

Each with the recommended default. Slice 1 needs 3, 6, 7, 8, 9, 10 and the limit rules of 13; slice 2 needs 4, 5; slice 3 needs the yes to 13's erase; the rest can wait for slice 3 or 4.

| # | Decision | Recommended |
|---|---|---|
| 1 | The name and kind: `u/`, kind 6, no `gcb` change; `u` refused as a folder part for new setups only | `u/`, kind 6 and no `gcb` change are built. The folder-part refusal is only proposed (slice 1): yes |
| 2 | Scope of the first version: the list of section 1, with the out list as the review set it | Confirm |
| 3 | A file whose bytes change: the app's own edits and conversions carry the tags, rating, label, date and albums to the new bytes; a change by another app does not. Two files with the same bytes are one item everywhere | Yes. The alternative (follow the MediaStore row) cannot work for a cloud-only item |
| 4 | A tagged file that was never backed up is hashed (read once) at the next run so its record can be written | Yes |
| 5 | Move to cloud re-keys the phone's rows to the item's hash and refuses an item that has no checked hash; done even with the switch off | Yes |
| 6 | First use on a phone with data: a preview, then what the backup lacks is added at `at` 0 with no deletes; where both differ the user chooses. Default: the backup's value where it was ever edited; no default, and no Confirm until chosen, where it is only another device's seed | Yes: without the choice the first phone to sync wins every difference |
| 7 | Conflicts: the later edit wins silently, for every field | Yes for the first version; no conflict screen |
| 8 | The clock cap: an edit counts as made no later than a day after the bucket received it | 1 day |
| 9 | Deleting a tag or an album is for ever and everywhere; making it again makes a new one | Yes |
| 10 | Two phones that each made a tag with one name: joined automatically and for good | Yes: the phone's store cannot hold two tags of one name |
| 11 | What a phone cleans up by itself (rows of files gone 30 days) is never sent as a delete; the backup keeps them | Yes |
| 12 | After "Delete from backup" erases an item: keep its records (small, sealed), or write tombstones | Keep in the first version |
| 13 | History: a limit of 10,000 batches; a cut read applies nothing; names in time order; **tidying of the oldest batches (rewrite, check, then erase exactly what was read), by itself from 5,000 batches**, which is the first `DELETE` under `u/`. Names under `u/` that are not batches are never erased by the app | Yes to tidying, shipped with the first version that writes: without it the limit is a dead end |
| 14 | The switch is off by default with its own consent line; batches padded to 4 KiB | Off; pad |
| 15 | Where trouble under `u/` is shown: a line of its own on the Backup page, never the library's "incomplete" warning, never a pause of the purge or Free up space | Yes |

## 15. The review's findings and where they are answered

| Finding | Answer |
|---|---|
| The bucket side is safe; needs the table rows, C6, a health value of its own, the cache out of the segments' folder, additive vectors, a proof that can fail | Section 2, built |
| B1 File identity is not transitive and does not survive move, convert, edit | Section 3: one value, the hash of the bytes; the app's own saves copy the values to the new bytes |
| B2 First use lets a near-empty phone overwrite years of choices | 6.2: preview, seeds at `at` 0, only where the bucket has nothing, no tombstones; a choice to keep this phone's values, because the order phones join in is not controlled |
| B3 A store's own reconcile would become deletes everywhere | 6.1: records only at the call sites of user actions, plus the seed and the alias line, each named; a source test on the outbox's callers |
| B4 The write budget contradicts itself | Section 7: the whole outbox in one run, as many batches as needed |
| B5 A base of several batches cannot be checked and grows | Section 7: no bases; a cut read applies nothing; names in time order; tidying of the oldest batches (rewrite, check, erase) needs no whole read, so a cut is never a dead end |
| B6 `at` is unbounded | 5.2: capped by the listing's `LastModified` + 1 day; 2^53 - 2 and above refused; what a move of the bucket does is stated |
| B7 Tag merge and delete are unstable | 5.3: `gone` and `to` are set once and do not depend on current names; edits go to the phone's own uid; `gone` wins over `to` and does not spread; void aliases are dropped before a target is chosen |

## 16. What has not been checked

- Sections 3 to 11 are a design. No record, merge, outbox or table change is built; every size and request count there is arithmetic.
- The proof of 2.4 runs the Kotlin readers of this tree. The Swift and JS readers were read in the source (they list `o/`, `t/`, `x/` and
  named objects) and open the kind 6 vectors, but were not run against a bucket holding `u/`. Released builds (R18 to R21) were not run; the
  review read their sources.
- Whether the provider's `LastModified` is as steady on every S3-compatible service as on B2 (5.2 leans on it).
- The time to hash a large video at upload (decision 4) was not measured.
- How the iPhone app resolves an item: by hash only, which is what section 3 asks for; not tried.

## 17. Open follow-ups outside this design

- **Other listings do not read `S3Client.Page.unfinished`** (on main, not changed here): the library's listing of `x/`, its check of
  `o/` and `S3Client.listAll` take a page that says more follow and gives no token as the last page. With such a provider
  `checkObjects` can answer `CHECKED` on a part of `o/`, and the cloud library screen can say "Nothing in the bucket yet" for a bucket
  that is not empty. Only the read of `u/` treats it as a cut. To be fixed in those readers, with a test for each.
- `sealed-bucket/vectors/README.md` still says the live check seals 7 objects in one older line; the line added with `userdata/` says 8.
