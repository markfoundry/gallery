# Moved photos in Photos (the thin slice)

This page says what the code on `feat/cloud-grid-main` does: the photos Free up space moved to the bucket stay in the Photos grid as
cloud tiles and open in the Cloud viewer. It is the grid part of `feat/cloud-grid-thin`, put on `main` without Move to cloud (that
feature, its gate and its screens are not in this branch; what depends on it stays on `feat/cloud-grid-thin`). The design it follows is
`docs/MOVE_TO_CLOUD.md` on branch `docs/move-to-cloud-design`, sections 1.3, 2.1, 3.1, 4.1, 4.3 and 8.2.

## What it does

- **Only what this phone moved is a cloud tile.** A tile is a record of the free-up store (`freeup/FreeUpStore`) of the bucket and recovery
  code the backup uses now, in state `IN_TRASH` or `FREED` (`cloudgrid/MovedRecords`). A file that is merely not on this phone (a screenshot
  put in Trash, a duplicate Cleanup removed, an older version of an edited photo) is never a tile. No list of the bucket is read for the grid, and drawing a
  tile makes no request; the previews that are not on the phone yet are fetched on Wi-Fi by the keeper (below), and the viewer reads the
  bucket's list when a moved photo is opened.
- **A photo that changed and was then put in Trash is never a cloud tile** (`FreeUpWhy.CHANGED_THEN_TRASHED`, a `LEFT` record): the bucket
  holds the version from before the change, not the photo that is in Trash. Free up space's own pages say what happened to it.
- **One grid type.** `MediaItem.cloud: CloudPart?` (time left in Trash, the former library id, lost, the grid key). A cloud tile's id is the
  Cloud library's tile id for the same object (the first 63 bits of the object id, sign set). The object id is not carried by the item: it is
  looked up by tile id (`MovedTiles.objectOf`).
- **Rules of `MovedTiles.of`**, each with a test and a plant:
  - a record whose library id is live again under the same folder and name is the phone's file, not a tile (it was put back; an edit in
    place changes its size and it is still the phone's);
  - a record is no tile when the library has a file of its folder, name and size under another id, or the file the backup's ledger files
    under its object (it was restored from the bucket, wherever the restore put it). The modified time is not compared (a file a restore
    wrote has its own), so another photo of that folder, name and exact byte size hides the tile too;
  - a record whose days in Trash ran out counts as gone from the phone, whatever it still says: no "in Trash until" a day that passed, no
    "Put back on this phone" for a file Android deleted;
  - of two moves of one file (same folder, name and date) the later one is the photo, the older is never a tile (the lineage rule);
  - one object is one tile;
  - two objects that share a tile id: the lower full id keeps it, the other takes the next free one;
  - what the user removed from Photos (`files/cloud-hidden.json`, object ids only) is not a tile;
  - the grid key is the former library id while the file is in Trash (the tile does not jump when it is put back), else the tile id; no two
    items of the list share a key or an id (asserted over 2,000 random operations: the lazy grid stops the app on a repeated key).
- **A restore ends the move record.** The ledger a restore writes with (`cloudgrid/RestoreLedger`, wired in `RestoreWiring.ledger`) makes the
  photo's record `RESTORED` in the same step as the file's ledger row, one synced append to the free-up store, for the records of that
  destination only. The row is written first: a
  kill between the two leaves the row, which the grid reads too. A photo already on the phone by content (the restore's "already here")
  ends its record the same way when the restore writes a row for it. **A restored photo can still show twice in rare cases**: an
  "already here" the restore found by content, with another size or date in the library, writes no row; a Free up settle running at the
  same moment can write `FREED` over `RESTORED`; and the ledger's rows are read again only after a restore wrote one, 30 seconds apart at
  most, and only when something asks for a read. The tile goes when the user removes it from Photos or the records are next settled.
- **With nothing moved the grid is as it was**: `MovedTiles.merged` hands back the very list of the library, the screen is told the feed is
  not active, and no chip, row or key changes. With one moved photo or more the list is a new one (the library's and the tiles together).
- **The list is made off the main thread and published as one value** (`cloudgrid/GridTimelineSource`): the library, the records, the bucket
  in use, the removed set and the filter. During a move, which writes a record a file, the records are read at most twice a second, and a
  read that says what the last one said publishes nothing (a check that writes a record a photo changes no tile, so the grid is not
  sorted or laid out again for it). The backup's ledger is read once a destination, and after a restore at most once every 30 seconds.
- **When Photos comes on** the records are read again, every time (a recovery code that changed is seen here too). With moved photos
  shown, Free up space's own look first settles what Android did meanwhile (a photo put back by hand, or deleted after its days in Trash;
  no request, no dialog; at most once a minute).
- **A read that fails is no moved photo, never a crash**: the journal, the destination's key or the ledger throwing leaves the library as
  it is and one log line with the class of what was thrown. The value is marked as not read, so an open photo is not closed on it. The
  next start of Photos, the next change of the records or of the bucket reads again; nothing retries on a timer.
- **Filter chips** above the grid, only while a moved photo exists: "All", "On this phone", "Cloud only". A filter that shows nothing keeps
  its chips and says why in one line.
- **A photo still in this phone's Trash is drawn from its own file** (right after a move that is every moved photo): the tile is the
  file's own thumbnail by the library id it had, as the Trash screen draws it, with the cloud mark over it. No network, no kept preview,
  no floor of free space. If that thumbnail does not load (Trash was emptied before the record heard of it), the tile falls back to the
  kept preview and asks the keeper for it. The keeper fetches no preview for a photo that is still in Trash unless its tile asked.
  **Only while that id is still this photo**: Trash must hold a file under the id with the record's size and date (the grid is given
  what Trash holds). After the system rebuilt its media list an id can be another file's: such a tile draws the kept preview, never
  that other file. "Put back on this phone" still goes by the id alone.
- **When the bucket cannot be read on this phone** (its key is not here, the consent is off, the backup goes elsewhere) the moved photos
  cannot be shown; the grid then has one line above it, "N photos in your bucket cannot be shown now. Tap to open Back up.", with the
  count of the records of any recovery code, instead of looking as if nothing had been moved.
- **The tile**: the thumbnail kept in the sealed `ThumbStore` (`cache/cloud-thumbs`), opened by an offline visit Photos holds only while it
  shows moved photos (`ui/cloudgrid/CloudGridSession`; its link is always "none", so it can make no request, and it is given no phone
  library and no ledger, so opening it reads neither MediaStore nor the ledger). A cloud mark is drawn at the bottom left, and the lost mark
  when the look after the move found the copy gone. A tile with no kept thumbnail is the Cloud library's "not saved on this phone" picture
  with the mark. A moved video shows the video badge with no length (its record has none), and TalkBack says "Video" with no seconds.
- **The pictures are fetched by a keeper, best effort** (`cloudgrid/PreviewKeeper`, the passes in `cloudgrid/MovePreviews`). Free up
  space fetches no preview, so while Photos shows moved photos the keeper fetches the sealed thumbnail of each one that is not in
  `cache/cloud-thumbs` yet. Its rules:
  - **only when asked, never on a timer**: when Photos comes on, when the moved photos change while it is on (Free up space moved more),
    and when a tile on screen had no picture (a pass a minute at most is started that way; an ask that could start none uses up
    nothing). Tiles that came on screen while a pass ran get one more pass straight after it, for them alone. What a pass did not get is
    tried at the next ask; an ask within 15 seconds of the last pass's end does nothing;
  - **on Wi-Fi only**: on mobile data or offline no session is opened, the link is asked again before each fetch, and the fetch itself
    is refused on a metered link too;
  - one pass at a time, four fetches at once, three minutes a pass at most; at the limit the session is closed first, which ends a
    request a thread is blocked in; no new fetch starts once three photos could not be asked for (the up to three already out may fail
    too);
  - **what a pass asks for**: first the photos whose tile was on screen with no picture (the latest first, 200 at most), then the newest
    by date taken, 2,000 a pass at most, until the folder holds 200 MB. The thumbnail store's cap is 256 MB, about 8,000 thumbnails: with
    more moved photos than that, the older ones keep the "not saved on this phone" tile until they are scrolled to, and then take the
    place of the ones not seen for longest;
  - a photo the bucket has no thumbnail of (a RAW the backup made none of) is remembered for the process and not asked for again; a
    photo whose copy was found missing is never asked for;
  - **under 1 GB free nothing is kept and nothing is fetched** (the thumbnail store's own floor, asked again before each fetch). Photos
    in this phone's Trash still take their room, so right after a big move with the phone nearly full the tiles are empty until Trash
    is emptied or the 30 days pass;
  - **Stop using, or setting up another bucket, ends every pass first** (`PreviewPasses.stop` in `CloudStores.clearLocal` and
    `keepNewDestination`, before the caches go): the session is closed and the pass waited for (ten seconds at most), so no request goes
    to the bucket that was left and no preview is written back into a folder that was just removed;
  - only sealed bytes are written (the store's own files); nothing decrypted is kept; the log has counts only;
  - while a pass runs, an online session with the bucket's keys unwrapped is held, also if the app goes to the background meanwhile;
  - its visit has the live link and no phone library, so opening it reads neither MediaStore nor the ledger.
- **Tiles ask again when previews were kept**: a tile is on screen before its preview is there and draws "not saved on this phone";
  every 24 previews and at the end of a pass the grid's tiles are told to ask again (`CloudGridSession.previewsKept`).
- **The fetcher** is registered in the app's image loader with its own keyer; the loader has no disk cache and each cloud request turns the
  disk cache off as well (a test reads both), so nothing decrypted is written by Coil.
- **A tap** on a cloud tile opens the Cloud viewer over the moved photos of the list, in the grid's order (route `cloud-grid-viewer`, its
  visit kept by the Photos entry). A tap on a phone file opens the main viewer over the phone files only. Two viewers until the mixed pager.
  The Cloud viewer has Restore, Info and Share link as in the Cloud library, and first in its bar:
  - **"Put back on this phone"** while the file is in this phone's Trash: Android's own Restore dialog, no download, nothing asked of the
    bucket. After Android's answer Free up space's look settles the record (it becomes "put back"), so a later edit of the photo brings
    no tile back. The viewer closes when a read that worked says the photo is no tile any more; a dialog that was declined, or a read
    that failed, leaves it open.
  - Send is the viewer's own; see "Depends on".
  - A photo whose copy the look after the move found missing is shown as lost: "This file is not in the bucket any more." (the Cloud
    viewer's own words), no Restore, Send or link, and only "Put back on this phone" while Trash has it.
- **Selection**: when a chosen item is a moved photo the bar is "Remove from Photos" (on when every chosen item is one), and Share and Add to
  album answer with one sentence. "Move to Trash" is not shown when every chosen item is a moved photo; with phone files among them it is
  shown and answers with the sentence. "Remove from Photos" writes the object ids to `cloud-hidden.json` and offers Undo; the
  photo stays in the bucket and in the Cloud library, where the chip "Hidden from Photos" (shown only while something was removed) lists
  them and "Show in the Photos tab" brings the chosen ones back.
- **TalkBack** says a cloud tile is "only in your bucket" ("no longer in your bucket" for a lost one), and until when it is in Trash, the
  month in the device's language.
- **Stop using** a destination empties the removed set (`CloudStores.clearLocal`): its ids name that destination's objects only.
- **Sort.** A tile has the date its photo was taken. Under "Date added" and "Date modified" it is placed by that date too (its record keeps
  no other).
- **Privacy**: `cloud-hidden.json` is in the privacy report, in `PRIVACY.md` and in the settings-and-choices sentence; the three sentences
  of the design's 8.2 are changed (below).

## Backup marks

"From the grid itself, how can I confirm if a photo or video is backed up?" (owner, 31 December). Until now only a photo that is only
in the cloud had a badge. Branch `feat/backup-marks`.

- **A mark on every phone tile that is backed up as it is now**: a small white cloud with a tick (`Icons.Filled.CloudDone`) over its
  own shadow, at the top end of the tile, 13 dp, at 85%. The bottom corners are the favourite's and the video's, the top start is the
  selection ring's. It is drawn in the tile's own draw pass (`drawBackedUpMark`): no node, no layout, nothing moves.
- **The rule is Free up space's** (`BackupMarks.of`, as `FreeUpRules.offer`): the file's key as a backup keys it
  (`BackupSelection.sources`, so two files of one folder and name are `key#id`), a ledger row under that key with the file's size and
  modified time now, and a copy path in the row. So an edited or replaced file, a renamed or moved one, and a twin that was not copied
  have no mark until the next backup. A file in Trash and a photo that is only in the cloud are never marked (the second has its own
  badge). Every folder is asked, not only the ones the backup takes now: a file backed up before its folder was taken off the list
  still has its copy, and its mark. **A copy the bucket's last check found missing is no backup** (`CloudState.lostIds`, the list the
  Back up page counts by): the file has no mark, is in "Not backed up" and its Info line says "Not backed up yet"; the list's own
  counter (`CloudState.lossChanges`) makes the marks again, since such a check writes no ledger row. While the rows or the list cannot
  be read the chip says (0), its filter lists nothing and Info has no line.
- **Only with a cloud destination set up** (`BackupConfig.cloudTarget`): with none, or with a drive as the destination, there is no
  mark, no chip, no line in Info, and the ledger is not opened for this.
- **A chip "Not backed up (1,204)"** beside the cloud chips: the phone's files a backup could take that have no mark. "All" and this
  chip show for everyone with a cloud destination; "On this phone" and "Cloud only" still only while a moved photo is in the grid. A
  filter that shows nothing says "Everything here is backed up."
- **The viewer's Info** has one line: "Backed up to your cloud on 31 December 2026" or "Not backed up yet" (none for a file in Trash).
- **Settings > Grid > "Show backup marks"**, on unless turned off ("A small cloud with a tick on photos and videos that are backed up
  to your cloud"). Off takes the marks away; the chip and the Info line stay.
- **TalkBack** says ", backed up" after a marked tile's usual words.
- No network, no new permission, nothing logged but the class of an error.

**How it stays cheap**

- One immutable `BackupMarks` (library id to the time it was copied), made off the main thread by `BackupMarksSource`: the
  destination's ledger rows are read on IO when the destination changes and when the ledger writes
  (`SqliteBackupLedger.changes`, a counter), **at most once every 2 seconds**, so a run that writes a row a file is a handful of
  reads. The marks are made again from the rows held when the library changes, without reading the ledger. Marks equal to the last
  ones publish nothing. Nothing runs unless Photos or the viewer's Info is on screen.
- **A tile does one map lookup while drawing** and reads the marks nowhere else, so a change draws tiles again and composes none. The
  Photos tab hands the `State` on without reading it (it reads only "are there marks at all", through a derived state); the chip's
  label reads the count, so a backup that runs composes that label and nothing else.
- The grid's list is made again for the marks only while the "Not backed up" filter is on.
- `BackupMarksTest`: 20,000 files against 10,000 rows are made in well under the 400 ms bound on the build machine (off the main
  thread), a million lookups under a second; 500 ledger writes are at most 3 reads; a read that changes nothing publishes nothing.
  `theMarksAreReadWhereTheyAreDrawnAndNowhereElse` reads the source for where the marks are read (text only).

**Not verified:** nothing of this was looked at on the emulator or a phone: the glyph's size and contrast on real photos, the chips
row for a phone with no moved photo, the Info line, the frame times with marks on. The recomposition claim rests on where the state is
read (the text test above), not on a recomposition count on a device.

## Words for owner sign-off

| Where | Words |
|---|---|
| Filter chips | "All", "On this phone", "Cloud only" |
| Filter shows nothing | "No photo you moved to your bucket is shown here." / "No photo here is on this phone." |
| Selection bar | "Remove from Photos" |
| Cloud library, chip and its action | "Hidden from Photos", "Show in the Photos tab" (the design says "Show in Photos": the name guard reads "in Photos" as the app's name, and this is the tab) |
| After removing | "1 removed from Photos. It stays in your bucket." / "3 removed from Photos. They stay in your bucket.", with "Undo". With one among them whose copy was found missing: "3 removed from Photos." |
| Remove with phone files chosen too | "Choose only photos that are in your bucket to remove them from Photos." |
| Share or Add to album, every chosen item a moved photo | "Restore these to the phone first." |
| Share, Add to album or Move to Trash, phone files chosen too | "Some of these are only in your bucket. Restore them to the phone first." |
| Cloud viewer, first action while in Trash | "Put back on this phone" |
| TalkBack, after the tile's usual words | "only in your bucket" / "only in your bucket, in Trash on this phone until 30 January" |
| TalkBack, a photo whose copy was found missing | "no longer in your bucket" / "no longer in your bucket, in Trash on this phone until 30 January" |
| Cloud viewer, a photo whose copy was found missing | "This file is not in the bucket any more." (the viewer's existing words; the design says "This photo is no longer in your bucket") |
| Cloud viewer, a freed photo the bucket could not be asked about | "Your bucket could not be checked for this file now. Try again on Wi-Fi." with "Try again" / "Your cloud cannot be read on this phone now. Open Back up to see why." with "Open Back up" |
| Photos, moved photos of a bucket this phone cannot read | "1 photo in your bucket cannot be shown now. Tap to open Back up." / "14,800 photos in your bucket cannot be shown now. Tap to open Back up." |
| Backup marks: chip, empty filter | "Not backed up (1,204)" / "Everything here is backed up." |
| Backup marks: the viewer's Info | "Backed up to your cloud on 31 December 2026" / "Not backed up yet" |
| Backup marks: Settings > Grid | "Show backup marks", "A small cloud with a tick on photos and videos that are backed up to your cloud" |
| Backup marks: TalkBack, after the tile's usual words | "backed up" |
| Cloud viewer opened from Photos, second action | "Remove from Photos" |
| Its question | "Remove from Photos?" / "It stays in your bucket and in the Cloud library, where you can show it in the Photos tab again. No file is deleted." / for a lost copy: "Its copy is no longer in your bucket. This only takes it out of the Photos tab." / buttons "Remove", "Cancel" |
| Info, first line | "The original is in your cloud backup, not on this phone." / "The original is in your cloud backup. This phone still has it in Trash." / "The original is no longer in your cloud backup." |
| Settings > Privacy, settings and choices sentence | adds "the photos you removed from Photos" |
| Settings > Privacy and `PRIVACY.md`, `cloud-thumbs` | "Thumbnails seen in the cloud library and the previews of photos you moved to your bucket, still encrypted as they came from the bucket, ..." (the rest as before) |
| `PRIVACY.md`, browsing the cloud backup | "... a thumbnail only for a tile on screen (and, on Wi-Fi, the preview of each photo Free up space moved off this phone, so that the Photos tab can still show it), ..." |
| Privacy report and `PRIVACY.md`, `cloud-hidden.json` | "The photos in your bucket that you removed from Photos, by their ids in the bucket. No name and no picture. Emptied when you stop using that bucket" |

Privacy sentences that became false (design 8.2), changed here:

| Where | Change |
|---|---|
| `ui/backup/CloudText.kt` (`WHAT_READING_SHOWS`: the consent sheet, the Back up page, Settings > Privacy) | after the thumbnails of the tiles you scroll past: "and the previews of photos Free up space moved off this phone, fetched on Wi-Fi so that the Photos tab can show them" |
| `docs/CLOUD_BACKUP.md`, the consent words | the same clause |
| `sealed-bucket/spec/FORMAT.md`, what the provider can see | the same clause |
| `docs/CLOUD_BACKUP.md` 13.6 | the session also lives, with no network, while Photos shows photos that are only in your bucket |
| `PRIVACY.md` and `settings/PrivacyReport.kt` (Settings > Privacy), the `cloud-thumbs` row; `docs/CLOUD_BACKUP.md`, both caches rows | "Thumbnails seen in the cloud library and the previews of photos you moved to your bucket, ..." |
| `PRIVACY.md`, "Browsing and restoring from the cloud backup" | after "a thumbnail only for a tile on screen": "(and, on Wi-Fi, the preview of each photo Free up space moved off this phone, so that the Photos tab can still show it)" |

Not changed here, for the owner to place: `README`, the two policies (`docs/play/PRIVACY-POLICY.md`, `site/privacy.html`) and the model
consent sheet, wherever they say what the cloud library fetches: none names the previews fetched after a move yet. Also
`CLOUD_DELETE.md:512` and Free up space's word "verified" (B's).

## Speed

**Per publish of the list, on the JVM** (`ThinGridCostTest`, 20,000 phone files and 2,000 moved, best of 7, a busy build machine). All of it
runs off the main thread (`GridTimelineSource` on `Dispatchers.Default`, the rows in `TimelineMemo` / `GridRowsMemo` as before):

| Step | Cost |
|---|---|
| `MovedTiles.of` (the rules, 2,000 records against 20,000 files) | 4.4 ms |
| `MovedTiles.merged` | under 0.1 ms |
| The timeline's sort, 22,000 items | 0.5 ms |
| `GridRows.rows` by day, 22,000 items | 3.8 ms (2.9 ms for the 20,000 with none moved) |
| The list's `equals`, 22,000 items | 0.4 ms |
| The set of grid keys, 22,000 | 0.9 ms |

**On the emulator** (`stax_test`, software renderer). A **debug** build, speed-compiled: the fake bucket lives in the debug harness, so no
release build can run this, and a debug build's frames are slower than a release build's. 12,000 photos from `tools/perf/make_library.py`
(20,000 leave this emulator under 1 GB free, where no preview is kept); 2,005 moved photos seeded through the harness with **no preview**:
the keeper fetched all of them from the harness bucket at the first start of Photos (2,000 sealed thumbnails, the fake
bucket being on the phone). `tools/perf/measure.py` flows; 5 rounds, the two columns interleaved round by round (the free-up store moved
aside for "none moved"), one warm-up a column dropped; medians. Second run, on the build after the review round (the first run's numbers are in the
history of this file). The host's load was 8 to 12; no Gradle ran during the rounds:

| | None moved | 2,005 moved, pictures kept |
|---|---|---|
| Cold start, first frame (displayed) | 897 ms (790 to 1,511) | 845 ms (744 to 911) |
| Cold start, fully drawn | 2,359 ms (2,170 to 4,149) | 2,433 ms (2,343 to 2,898) |
| First moved tiles after the process started | | 4,277 ms (4,039 to 5,626) |
| `fling`: frames, janky, p50 / p90 / p99 | 365, 256, 69 / 97 / 125 ms | 403, 270, 65 / 89 / 113 ms |
| `slow`: frames, janky, p50 / p90 / p99 | 506, 297, 53 / 73 / 97 ms | 532, 271, 48 / 69 / 101 ms |
| PSS / Java heap after the three flows | 182.4 / 28.6 MB | 176.1 / 36.8 MB |

What it says:

- **With none moved** the grid is the library's own list and no session, chip or keeper pass exists: that column is the app as it was.
- **Scrolling with 2,005 cloud tiles and their pictures is no slower** than without, in either flow. (The absolute frame times are a
  debug build on a software renderer: both columns are far from a phone's.)
- **The first frame is within the spread** (the ranges overlap).
- **"Fully drawn" is within the spread in this run** (medians 2,359 and 2,433 ms; in 3 of 5 rounds the moved column was 160 to 540 ms
  later, in 2 it was earlier). The first run had it about 0.5 s later in every round, under a Gradle test; the cause of that was not
  found. On a phone, with a release build, it was not measured.
- **The chips and the cloud tiles arrive about 1.8 s after "fully drawn"** (the records are read off the main thread after the library is
  there), so the grid moves down by the chips' row then.
- Java heap about 8 MB more for 2,005 moved photos in this run (4 MB in the first).
- **No tile of a photo still in Trash was in this run**: the harness seeds only records of photos already off the phone. That tile
  (its own Trash file through `MediaThumb`, the same request the Trash screen makes) is in unit tests only.

**Against the design's budgets** (first grid at most 10 ms later than today; frames within 10%): the frames hold; the first frame is not
shown either way at this spread, and neither is "fully drawn" (0.1 s later at the median in the second run, 0.5 s in the first). **Not measured:** a release build, a real
phone, 20,000 photos with pictures, 8,000 and more moved photos.

The harness: the debug activity's probe `moved` (`adb shell am start -n <package>/.CloudIntegHarnessActivity --es probe moved --ei photos N
--el first <ms> --el last <ms> --ez previews false`) seeds the fake bucket and writes one `FREED` record a photo for it
(`app/src/debug/.../cloudgrid/CloudGridPerf.kt`); probe `clean` removes all of it.

## Duplicates

One photo is one tile. The cases, each with a test in `DuplicateTilesTest` or `MovedTilesTest` and a plant:

- **Two files of the phone that are one object of the bucket.** The backup keeps identical content once, and Free up space moves one of
  the files and leaves the others. While the phone has any file the backup's ledger files under that object (same path and size as the
  ledger's row), the photo is the phone's and there is no cloud tile; when the last one leaves the phone, or is edited (its size is no
  longer the row's), the tile appears. The ledger's rows are read off the main thread and kept between reads (`MovedCopies`): read when
  a photo was moved that the last read did not ask about, after a restore, and when they are ten minutes old at a read of the records.
  No file is hashed and MediaStore is not scanned for it.
- **A freed photo that is on the phone again.** Restored by the app: its record ends in the same step (`RestoreLedger`). Put back from
  Trash: the phone's id is live again. Back by another way (copied over a cable, saved from a chat, in Download): it is the phone's when it has the
  record's folder, name and size; or the record's size and the same camera date taken, to the millisecond, under any name and folder; or
  once a backup has filed it under the object. A copy whose camera date was lost on the way (a chat app that strips it) in a folder the
  backup does not cover (it covers `DCIM/Camera/` unless more was chosen) **shows twice and stays so**, as the file and as the tile,
  until the user removes the tile from Photos. Telling would need the file hashed. Both cheap rules err the same way: another photo with
  that folder, name and size, or with that exact size taken in that very millisecond, hides the tile.
- **Two moves of one object** are one tile, the later record's.
- **The Cloud viewer** pages over the tiles of the list, so one page an object.
- **Counts.** The chips have no counts; a day's header counts the list, which has each photo once.

## The original is in the cloud

A cloud tile means the original is only in the bucket. Opened from Photos, the Cloud viewer (the Cloud library's own, unchanged in how
it loads) shows the kept preview at once and loads the original on demand: by itself on Wi-Fi, after asking on mobile data unless the
user's mobile-data rule allows it, with its own states for loading, offline and a file that is no longer in the bucket. Its actions:

- "Put back on this phone", only while the file is in this phone's Trash (no download);
- **The bucket's list is asked for at every start of the viewer opened from Photos** and at "Try again" (never on mobile data without
  the user's word), whatever the visit's state says: an offline answer, a list read earlier and a read the screen's stop ended are
  all asked again; the read itself skips a list checked in the last minute. The list saved on the phone is only as new as the last
  visit of the Cloud library, so a photo backed up since then and freed is not in it. Such a page is:
  - loading (its kept preview, blurred, under a ring) while the list is read **and while the bucket's objects are still compared with
    it** (a file of a backup cut short is named only by that look);
  - "Your bucket could not be checked for this file now. Try again on Wi-Fi." with "Try again" when that could not be done or
    finished (offline, mobile data, a look cut short or one that left files out);
  - "Your cloud cannot be read on this phone now. Open Back up to see why." with "Open Back up" when the bucket refuses this phone
    (its key, the consent, another backup);
  - "This file is not in the bucket any more." only when a list read now, with every object compared, does not name it.
  A list read **before the photo was moved** is no verdict on it either (Photos tells the viewer when each was moved): a photo backed up
  and freed since the last read says "could not be checked", not gone; the read skips a list checked in the last minute, so its "Try
  again" asks the bucket only once that minute is over. A video among them is bound to the player when its facts come with the list
  (by the settled page, so a drag let go back on the same video does not start it again), and "Try again" over one that could not be
  checked reads the list again, as on a photo's page. A start of the viewer while a read is still running starts the read again (after
  a rotation the old one was ended by the screen's stop anyway; the package does not say whether a read is alive);
- "Remove from Photos": asks first ("Remove from Photos?", "It stays in your bucket and in the Cloud library, where you can show it in
  the Photos tab again. No file is deleted."), then hides the tile and closes the viewer. No Undo there; the Cloud library's "Hidden from
  Photos" chip brings it back;
- Restore (the viewer's): the file is written to the phone, its record ends in the same step and the tile becomes the phone's item;
- Info: first line "The original is in your cloud backup, not on this phone." (or "... This phone still has it in Trash.", or "The
  original is no longer in your cloud backup."), then the viewer's rows (name, folder, date, size);
- Share link and Send (the viewer's);
- no Edit, Rotate, Delete or Move to Vault: the viewer has none, and the grid's selection bar answers Share and Add to album with one
  sentence and hides "Move to Trash" for cloud tiles.

**Left out:** sharing cloud tiles from the grid's selection (it would have to download each original first; Send in the viewer does it
for one photo), and Restore from the selection bar.

## Depends on

- `main` only. One line of Free up space's own code is touched: `FreeUpStore.version`, a counter the store bumps when it writes, so the
  grid hears a move. Nothing else of `freeup/` is changed; the keeper needs no hook in it.
- The records carry no shown date, pixel size or duration: a tile uses the record's taken date, and a video tile shows no length.
- Send is the Cloud viewer's own action on `main`.

## Not done

- Cloud tiles in device albums, search, People, the map and memories: Photos only.
- The cloud mark is drawn at the bottom left of the picture also in a right-to-left layout (as the Cloud library's marks are).
- Restore and Send from the selection bar (they are in the Cloud viewer).
- The chips and the tiles arrive after the first frame of a cold start (the records are read off the main thread; about 1.8 s after
  "fully drawn" on the emulator), so the grid moves down by the chips' row then. "Fully drawn" is reported before they arrive; the speed
  run times the tiles apart.
- Info's line "On this phone: no / in Trash until ..." (the Cloud viewer's Info is unchanged).
- Favourite, rating, tags, albums and dates on a cloud tile; the one mixed viewer; the full list for a second phone or after a wipe.
- The debug check on `MediaItem.uri` for a cloud item.

## Tests that only read text

These hold a rule by reading source or a list of words, not by running the thing: `aCloudTileNeverReachesADiskCacheAndPhotosNeverAsksTheBucketForOne`
(reads `GalleryApp.kt` and `MediaTile.kt` for the disk cache being off; the part over a real host runs), `theWordsAreTheOnesSignedOff`, the second half of `keptPreviewsWakeTheTilesOnScreen` (reads `MovePreviews.kt` and `CloudStores.kt` for the wake being wired and for Stop
using and a new destination ending the passes before the caches go), `theThumbnailFolderIsSaidToHoldThePreviewsOfMovedPhotosToo`
(reads `PRIVACY.md`), the word lists edited in `CloudTextTest`, `PrivacyStoredTextTest` and `CloudLibraryPageTest`, the route lists in `RouteTest`, and the allow-list
in `DateConsumersTest`.

## Not verified

- **Nothing here ran against a real bucket or a real phone.** A real Free up space move, its tiles, the keeper against a real network
  (and a metered one), the Cloud viewer loading a real original, Restore ending the record on a device: unit tests and the emulator's
  fake bucket only.
- Seen on the emulator (debug build, fake bucket): 2,005 moved photos whose pictures the keeper fetched at the first start of Photos,
  drawn on the tiles with the cloud mark; the chips. In the earlier rounds on `feat/cloud-grid-thin`: "Cloud only", the selection bar
  with "Remove from Photos", the snackbar with Undo, the empty tile when the disk had no room.
- **Not looked at on the emulator, the review rounds' changes:** a tile of a photo still in Trash drawing its own file and falling back
  when Trash is emptied or the id is another file's; that a Trash file's size and date equal the record's on a real phone (if they do
  not, the tile is the kept preview); the loading page's preview; a freed video playing when the list arrives; "Try again"; the line "N photos in your bucket cannot be shown now"; the viewer's loading ring and "could not be checked"
  notice for a freed photo the saved list does not name. Unit tests hold their rules and words; the composables are not tested.
- `RestoreLedger` still reads all its rows once for each object row asked (the review's note): not batched.
- **Not looked at on the emulator:** the viewer's "Remove from Photos" question, Info's first line, a tile of a twin appearing when the
  last file leaves the phone. They are in unit tests (the rules and the words), the composables themselves are not tested.
- Rules in composables with no test: Photos asking for a read and for the previews at every start (`PhotosTab.kt`), the viewer's use of `CloudGridRules.closes`
  (the rule itself is tested) and its closing after Remove (`CloudGridUi.kt`), a tile on screen with no picture asking the keeper
  (`CloudGridSession.fetcher`).
- "Put back on this phone" with Android's dialog: the rule and the item are tested; not run on a device.
- That closing the real session ends a request in flight is the package's rule (`CloudReader.close` cancels its clients): read, not run
  against a dead network.
- `MovePreviews.MIN_FREE_BYTES` (1 GB) and `PreviewKeeper.FILL_BYTES` (200 MB under the store's 256 MB) repeat the package's numbers (a
  host app cannot name `ThumbStore`): nothing ties them.
- TalkBack on a cloud tile: the words are tested, not listened to.
- Speed on a release build and on a phone (see "Speed").
