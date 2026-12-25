# Tags, ratings and colour labels

Written 25 Dec 2026 (branch `feat/tags`). A tag is a word you put on a photo ("beach", "receipt"). Each photo can
also carry 0 to 5 stars and one of six colour labels. Search can filter by all three.

**Tags, stars and labels live only in the app's database (`databases/tags.db`).** They are not written into the photo
files and they are not in the "Back up settings" file. Uninstalling Photos, clearing its data or moving to a new
phone loses them. Other apps never see them. The Privacy page and `PRIVACY.md` list the file. Whether to also write
tags into the files (XMP) is an open choice for the owner, see section 9.

## 1. What you can do

- **Info sheet (swipe up on a photo):** tag chips (tap a chip to remove it), "Add tag" with autocomplete and
  "Create "x"" inline, five stars (tap the same star again to clear), six colour dots plus "none".
- **Suggested tags:** up to three one-tap chips under the tags, only when Smart search is ready (section 6).
- **Selection:** More > "Tag...". One sheet for many photos: each tag shows All, Some (mixed) or None; tap cycles
  it. Stars and label apply to all chosen photos. Each tap is saved at once; Done closes the sheet and ends the
  selection. Every edit in the sheet can be undone with "Undo" beside "Done" (one step per tap, newest first), also
  a star or label change on all chosen photos.
- **Library > Tags:** every tag with its photo count, then a grid of that tag's photos (the normal `MediaGrid`).
  The "Options" button on a row (and on the grid's top bar): rename, colour, merge into another tag, delete. Deleting a tag only removes the tag
  from photos. It never touches a photo. Delete and merge show Undo, also when the tag that was open is the one that
  was deleted or merged (the Undo belongs to the Tags entry, not to the screen that closes).
- **Search:** `#beach` (or `#"new year"`) is a tag filter and combines with every other filter. The start page lists
  your tags as chips. The filter sheet has "Rating" (Any, Rated 3+, 4+, 5) and "Tags" (Has tag, and your tags).
  Typing text suggests matching tags (at most two among other suggestions; up to six after a leading `#`).

Names are 1 to 40 characters, trimmed, inner spaces folded and written in Unicode NFC (a name typed with a combined
or a decomposed accent is the same name). Two names are the same when they differ only by case (`Beach` and
`beach`); the first spelling you typed is kept. Creating a duplicate picks the existing tag.

## 2. Where it is stored and why not `library-index.db`

The task asked for tables in the app database. `library-index.db` is a disposable cache of MediaStore: it is dropped
and rebuilt on a schema change, a damaged read or when photo access is withdrawn. Tags are user work and cannot be
rebuilt, so they got a durable file of their own, `databases/tags.db` (`data/TagsSql.kt`, `data/TagStore.kt`).
`databases/` is excluded from backup and device transfer like the app's other databases.

| Table | Columns | Notes |
|---|---|---|
| `tags` | `id`, `name` (NOCASE, UNIQUE), `colour` | colour 0 = none, 1 to 6 |
| `media_prints` | `file_id` (PK), `media_id` (indexed, not unique), `path`, `name`, `size`, `missing_ms` | one row per photo that has anything set. `file_id` is the entry's own number; `media_id` is only the last MediaStore id seen |
| `media_tags` | `file_id`, `tag_id` | both foreign keys `ON DELETE CASCADE`, index on `tag_id` |
| `ratings` | `file_id` (PK), `stars`, `colour_label` | cascades from `media_prints` |
| `meta` | `key` (PK), `value` | `next_tag_id` and `next_file_id` (only ever raised) and `volumes` (the storage volumes that held tagged photos) |

- **Ids are never reused.** A tag id and a file id come from a counter kept in `meta`, so the id of a deleted tag is
  never given to another one. That is what makes Undo safe: it can never land on something made later.
- **Writes never delete another row.** A photo is written as an upsert of its own print row, its own links and its
  own rating (`PutFile`). Nothing in the database is replaced as a whole except by the explicit "rewrite" below.
- **Migration:** `TagsSql.VERSION = 2`. Version 1 is the layout the first builds wrote (a photo is its MediaStore id,
  `media_id`; no `meta`); builds from `84d960e` to `1bf9d1d` made such files, so step 2 upgrades them: every row is
  copied to the new tables (the old `media_id` becomes both `file_id` and `media_id`), the counters start past every id
  that was ever used, and nothing is lost. It runs with foreign keys ON, so the children are copied out and dropped
  before `media_prints` (dropping a parent would cascade-delete every link and rating). Links to a missing photo or tag
  are left behind instead of aborting. Tag names that are the same under Unicode NFC (or only differ in non-ASCII case,
  which SQLite's NOCASE does not fold) are merged afterwards by `TagsSql.collapseNames` (the lowest id stays, it takes
  the others' photos and a colour if it had none); a merge that cannot run is logged and skipped, never a reason to fail
  the upgrade. `TagsSqlTest` builds a real file in the old layout with several tags, links, ratings and two names that
  collapse, upgrades it with the app's own statements and checks nothing is lost. A fresh file runs both steps.
  `STEPS[v - 1]` takes a file from v - 1 to v and never loses what is stored. `TagsSql.openVerdict` decides: create,
  upgrade, open as is, or refuse a file from a newer app. `onDowngrade` throws, so a newer file is not opened, the helper never lowers its version (a later upgrade
  would run `CREATE TABLE` again and fail) and the store says "could not read" and writes nothing.
- **Damaged file:** moved aside under the first free name `tags.db.bak`, `.bak2`, `.bak3` (with its `-journal`, `-wal`,
  `-shm`; `data/TagFiles.kt`, run on real files in `TagFilesTest`), never deleted and never overwritten; if all three
  names are taken, or the rename fails, the file is left in place, the tags are unreadable and nothing is written. When
  it is moved, the retry opens a new empty file and the store says so: a one-time notice "Tags could not be read" with
  OK (Tags list and Info sheet). It is saved in the new file (`meta.kept_copy`), so a restart before it was seen still
  shows it, and OK removes it for good. `TagStoreTest` runs this on a real garbage file (the helper's own error handler
  is Android code and is not run on the JVM; the test calls the same keep-aside code).
- **A database that cannot be read is never written to.** `load()` is tried 3 times (300 ms apart). If it still
  fails, `TagStore.unreadable` is true, every change is refused, nothing at all reaches the file (`TagStoreTest`
  compares the file byte for byte before and after), and the Info row, the Tag sheet and the Tags list show "Tags
  could not be read" with "Try again" (`retryLoad`). Only a successful read lets writing begin.
- **Writes:** `TagStore.update` changes the in-memory `TagLibrary` at once (a StateFlow the screens read) and queues
  the SQL on one single-thread writer, so order is kept. A failed write triggers a full rewrite from memory. Screens
  call `suspend TagStore.edit(change)`, which runs in `NonCancellable` on a background dispatcher, so a closing screen
  cannot cancel half an edit and the main thread never copies the library. `remap` waits for its write.

## 3. Which file a tag belongs to

A tag belongs to a file, not to a MediaStore id: ids change when a file is converted, re-indexed or the whole
MediaStore is rebuilt (after which one photo can carry the id another tagged photo used to have). Each entry has its
own `fileId` and a key (last id, folder, name, size). A lookup finds the entry whose folder, name and size are the
photo's first (the one that also has its id when several do), and only then the entry last seen under that id by the
`data/SameFile` rule. An edit on a photo therefore never lands on another photo's entry, and two photos that swapped
ids each keep their own tags.

`TagStore.reconcile` runs when the library loads (`rememberTagReconcile`): it refreshes keys, marks photos that are
gone as missing and drops them only after 30 days. A read with no library at all (Trash only) is treated as a failed
read and changes nothing. Nothing is dropped, however long it was missing, when any of these holds:

- a storage volume that held tagged photos is not mounted (an SD card taken out; the volumes are kept in `meta`);
- more than half of all entries would be dropped (the whole pass is held);
- the read was empty or had no library.

When none of those holds, at most 50 entries (`PRUNE_PER_PASS`) are dropped in one pass, the ones missing longest
first, so a backlog of more than 50 drains over a few passes. The volumes seen mounted are also noted by reads made
while nothing is tagged yet, so photos tagged on a card after such a read are still protected if the card is pulled
before the next one. A photo this app deleted for good is dropped at once only when its entry's name, folder and size
are those of the deleted file (the prints come from the read before the deletion); a MediaStore id alone is no proof.

Photos in Trash keep their tags. Photos this app deleted for good are dropped at once.

## 4. Keeping tags when a file is replaced: `remap`

When the app replaces a file by an equivalent one (a JPG converted to HEIC, an edit that replaces the original, and
Undo of either), call once, after the new file exists:

```kotlin
TagStore.get(context).remap(listOf(TagIdChange(oldId, newId, FilePrint(oldName, oldPath, oldSize), FilePrint(newName, newPath, newSize))))
```

The entry keeps its own `fileId` and takes the new id and print (one row updated in place). It returns a
`RemapResult`:

- `Moved(count)`: the tags are on the new file and on disk (`count` 0: the old file had none). The original may go to Trash.
- `NotSaved(count)`: they moved on screen but could not be written (disk full). **Do not trash the original.**
- `Refused`: the saved tags could not be read, so nothing moved. **Do not trash the original**: its tags would be stranded.

`result.canTrashOriginal` is true only for `Moved`. A converter that gets anything else keeps the original and tells the
user. It is safe to call twice, `TagIdChange.reversed()` is the Undo, and a new file that already has an
entry gets both sets of tags and the two entries become one (its own rating and label win). `TagsTest`,
`TagsSqlTest` and `TagStoreTest` cover it.

The `heicconv` branch has a registry (`convert/MediaIdRemap.kt`, `IdChange(oldId, newId, old: FileId, new: FileId)`).
One line connects tags to it after both branches merge (the registry must refuse the replacement, i.e. keep the original, when
the result is not `canTrashOriginal`):

```kotlin
MediaIdRemap.register(store("tags") { ch -> TagStore.get(app).remap(ch.map {
    TagIdChange(it.oldId, it.newId, FilePrint(it.old.name, it.old.path, it.old.size), FilePrint(it.new.name, it.new.path, it.new.size)) }).canTrashOriginal })
```

This line is not in this branch because `MediaIdRemap` is not on main.

## 5. Search

`#word` and `#"two words"` become a tag term (a lone `#` stays plain text). A `#word` with no tag of that name is only
text, as before tags existed: it looks for `#word` in file and folder names, and typing a `#` still offers the
"File name" row after the tag rows. Terms are ANDed with the date, album,
type and Smart search terms. `SearchFilters` gained `tags`, `minRating` and `tagged`; old saved filter strings still
decode. `SearchIndex.build(items, zone, albums, tags)` adds a per-photo overlay (tag ids, stars) so a tag lookup is
an array scan, not a query. `#tag` does not work inside the search box of an album's own page (that index has no tag
overlay). The Rating group of the filter sheet shows when any photo has a rating, not only when a tag has photos.

## 6. Suggested tags

- Only when Smart search is on and ready, and only for a photo that already has a stored vector. **No image is run
  through a model for this.**
- `TagVocabulary.LABELS`: 60 everyday words (beach, sunset, food, receipt, pet...), each with a phrase for CLIP
  ("a photo of a beach"). The text model embeds them once, in an app-scoped job (`data/SharedBuild.kt`) and not in the
  Info sheet: closing the sheet only stops that sheet waiting, the job finishes and the result is kept in memory and in
  `no_backup/tag-labels.bin` (CRC and vocabulary version checked, rebuilt if either is wrong or the model changed).
  The text model is used 4 phrases at a time, the lock is let go between them, so a search typed meanwhile is not
  held for seconds.
- `TagSuggestions.rank`: cosine of the photo's stored vector against each label, drop labels the photo already has,
  keep those at or above `SuggestTuning.FLOOR`, top `SuggestTuning.MAX` (3). Chips are never applied by themselves.
- Code: `domain/TagSuggest.kt` (pure), `data/TagSuggester.kt` (Android adapter), `SmartRuntime.vectorOf` and
  `embedTexts` (the only ONNX touch).

## 7. Colours

The six colour labels (red, orange, yellow, green, blue, purple) are fixed hues in `ui/tags/TagParts.kt`, not scheme
colours: a "red" label must stay red under every accent colour, light and dark. Everything else on the new screens
uses `MaterialTheme.colorScheme`. Every label also has a name read by TalkBack, so colour is not the only signal.

## 8. UNVERIFIED (nothing here could be tuned on real photos)

| What | Value | Check on the phone |
|---|---|---|
| `SuggestTuning.FLOOR` | 0.25 (Smart search's own floor) | Open 20 photos with Smart search ready. Chips that are plainly wrong mean raise it (try 0.27 to 0.30); photos with no chip that clearly show a label mean lower it |
| Label phrases in `TagVocabulary` | "a photo of x" style | Same check. A label that never fires or always fires gets a better phrase, and `TagVocabulary.VERSION` goes up so the cache is rebuilt |
| `SuggestTuning.MAX` | 3 | Taste |
| `PRUNE_GRACE_MS` (30 days), `PRUNE_PER_PASS` (50) | as Virtual albums | Pull an SD card with tagged photos on it, put it back within a month: tags must be there |
| Dot and other Looks on a real display | screenshots on the emulator only | Look at the Tag sheet, Info row and Tags list in Dot at font scale 1.5 |

## 9. For the owner

- Decide whether tags and ratings should also be written into the photo files (XMP) so other apps and a new phone
  keep them. This build does not, on purpose: it would change files and need write access per photo.
- Add the `MediaIdRemap` line in section 4 when `heicconv` and `tags` are merged.
- No "Export tags" file exists yet. It would be the only way to carry tags to another phone.

## 10. Tests

`TagsTest` (model: CRUD, case-insensitive and NFC uniqueness, bulk edits with mixed state, merge, ids never reused,
Undo of delete / merge / tag edits / bulk stars after another change and after the photo got a new entry, swapped ids,
two photos never sharing an entry in one bulk edit, volumes (also before anything is tagged), 50 per pass and the
backlog draining, more than half held, the deleted-photo print check, Trash without library, remap, the kept-copy
flag, 50k timing with stated limits), `TagsSqlTest` (every statement
against the real `sqlite3`: schema, cascade, upgrade, one photo's write never deleting another's rows, counters only
going up, backup names). It needs `/usr/bin/sqlite3` and **fails** if it is missing; set `TAGS_SKIP_SQLITE=1` to skip
those tests on purpose (they then show as skipped, never as passed). `TagStoreTest` (ordering, healing, restore, a
failed read then a write leaves the file byte for byte as it was), `SharedBuildTest` (the app-scoped build outlives
the screen that asked), `TagSearchTest` (parser, filters, suggestions, the `#1` file-name fallback, 50k index overlay),
`TagSuggestTest` (ranking with synthetic vectors, cache file), `TagTextTest` (copy), plus the existing lint tests
(`DotKitGuardTest`, `DpLiteralLintTest`, `StoredDataTest`, `RouteTest`, `SmartPurityTest`).

## 11. How it was checked (25 Dec, emulator stax_test, arm64)

- **Release build, real Smart search model files:** installed the R8-shrunk release APK, installed the CLIP files with
  the folder picker, let the scan index part of the library, opened a photo's Info sheet. The vocabulary was embedded
  by the text model, the stored vector was read, and three chips appeared ("sunset" first for a drawn sunset). Then
  Add tag, create two tags, rename dialog, colour dot, options sheet, Library > Tags card, Tags list, a tag's grid.
  `adb logcat -b crash -d` held nothing for the app.
- **Seen in Classic, light, font scale 1.0 only.** Dot, other Looks, dark and font scale 1.5 were NOT seen: the
  emulator's System UI stopped responding while the Smart search scan ran next to it, and the session was ended. They
  are code-checked (kit wrappers, 48 dp targets, no raw dp, the lint tests) and listed as "Code" in `DOT-COVERAGE.md`.
- **Upgrade of a file from the first builds:** run on the JVM with the desktop `sqlite3` and the app's own statements on a
  file made in the old layout (`TagsSqlTest`); not run through Android's `SQLiteOpenHelper.onUpgrade` on a device (nothing
  was run on the emulator in this round). The emulator's old `tags.db` (made by the first builds) is the file to try it on:
  install this build over it and open Library > Tags; the two tags made then should still be there.
- **Not exercised on a device:** the selection "Tag..." sheet with a mixed state, `#tag` and the filter groups in
  Search (all unit-tested), merge and delete with Undo.
- **After the review of 25 Dec (data safety fixes): nothing was run on the emulator.** Covered by unit tests only. Not
  testable on the JVM: the hoisted coroutine scope that keeps the Undo snackbar alive when the open tag is deleted
  (a UI change), the `onDowngrade` throw (Android's SQLite helper), and the read-only notice's look. Please check those
  three on a device.
