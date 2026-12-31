# Moved photos in Photos (the thin slice)

This page says what the code on `feat/cloud-grid-main` does: the photos Free up space moved to the bucket stay in the Photos grid as
cloud tiles and open in the Cloud viewer. It is the grid part of `feat/cloud-grid-thin`, put on `main` without Move to cloud (that
feature, its gate and its screens are not in this branch; what depends on it stays on `feat/cloud-grid-thin`). The design it follows is
`docs/MOVE_TO_CLOUD.md` on branch `docs/move-to-cloud-design`, sections 1.3, 2.1, 3.1, 4.1, 4.3 and 8.2.

## What it does

- **Only what this phone moved is a cloud tile.** A tile is a record of the free-up store (`freeup/FreeUpStore`) of the bucket and recovery
  code the backup uses now, in state `IN_TRASH` or `FREED` (`cloudgrid/MovedRecords`). A file that is merely not on this phone (a screenshot
  put in Trash, a duplicate Cleanup removed, an older version of an edited photo) is never a tile. No list of the bucket is read for Photos
  and no request is made for the grid.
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
- **The tile**: the thumbnail kept in the sealed `ThumbStore` (`cache/cloud-thumbs`), opened by an offline visit Photos holds only while it
  shows moved photos (`ui/cloudgrid/CloudGridSession`; its link is always "none", so it can make no request, and it is given no phone
  library and no ledger, so opening it reads neither MediaStore nor the ledger). A cloud mark is drawn at the bottom left, and the lost mark
  when the look after the move found the copy gone. A tile with no kept thumbnail is the Cloud library's "not saved on this phone" picture
  with the mark. A moved video shows the video badge with no length (its record has none), and TalkBack says "Video" with no seconds.
- **The pictures are fetched by a keeper, best effort** (`cloudgrid/PreviewKeeper`, the passes in `cloudgrid/MovePreviews`). Free up
  space fetches no preview, so while Photos shows moved photos the keeper fetches the sealed thumbnail of each one that is not in
  `cache/cloud-thumbs` yet. Its rules:
  - **only when asked, never on a timer**: when Photos comes on, when the moved photos change while it is on (Free up space moved more),
    and when a tile on screen had no picture (one such ask a minute at most). What a pass did not get is tried at the next ask; an ask
    within 15 seconds of the last pass's end does nothing;
  - **on Wi-Fi only**: on mobile data or offline no session is opened (the fetch itself is refused on a metered link too);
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
| Settings > Privacy, settings and choices sentence | adds "the photos you removed from Photos" |
| Settings > Privacy and `PRIVACY.md`, `cloud-thumbs` | "Thumbnails seen in the cloud library and the previews of photos you moved to your bucket, still encrypted as they came from the bucket, ..." (the rest as before) |
| `PRIVACY.md`, browsing the cloud backup | "... a thumbnail only for a tile on screen (and, once, the preview of each photo Free up space moved off this phone, on Wi-Fi, so that the Photos tab can still show it), ..." |
| Privacy report and `PRIVACY.md`, `cloud-hidden.json` | "The photos in your bucket that you removed from Photos, by their ids in the bucket. No name and no picture. Emptied when you stop using that bucket" |

Privacy sentences that became false (design 8.2), changed here:

| Where | Change |
|---|---|
| `ui/backup/CloudText.kt` (`WHAT_READING_SHOWS`: the consent sheet, the Back up page, Settings > Privacy) | after the thumbnails of the tiles you scroll past: "and the previews of photos Free up space moved off this phone, fetched once so that the Photos tab can show them" |
| `docs/CLOUD_BACKUP.md`, the consent words | the same clause |
| `sealed-bucket/spec/FORMAT.md`, what the provider can see | the same clause |
| `docs/CLOUD_BACKUP.md` 13.6 | the session also lives, with no network, while Photos shows photos that are only in your bucket |
| `PRIVACY.md` and `settings/PrivacyReport.kt` (Settings > Privacy), the `cloud-thumbs` row; `docs/CLOUD_BACKUP.md`, both caches rows | "Thumbnails seen in the cloud library and the previews of photos you moved to your bucket, ..." |
| `PRIVACY.md`, "Browsing and restoring from the cloud backup" | after "a thumbnail only for a tile on screen": "(and, once, the preview of each photo Free up space moved off this phone, on Wi-Fi, so that the Photos tab can still show it)" |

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
release build can run this, and a debug build's frames are slower than a release build's. 20,000 photos from `tools/perf/make_library.py`;
2,005 moved photos seeded through the harness (a real-format bucket in the app's files, real free-up records, the real offline session
with its key unwrap); `tools/perf/measure.py` flows; 5 rounds, the two columns interleaved round by round (the free-up store moved aside
for "none moved"), one warm-up a column dropped; medians:

| | None moved | 2,005 moved |
|---|---|---|
| Cold start, displayed / fully drawn | 1,023 / 2,448 ms | 932 / 2,458 ms |
| First moved tiles after the process started | | 3,333 ms (runs 3,333, 3,346, 2,808, 3,456, 3,234) |
| `fling`: frames, janky, p50 / p90 / p99 | 365, 272, 73 / 101 / 125 ms | 384, 260, 61 / 89 / 117 ms |
| `slow`: frames, janky, p50 / p90 / p99 | 478, 321, 57 / 85 / 117 ms | 482, 312, 57 / 85 / 109 ms |
| PSS / Java heap after the three flows | 183.7 / 37.8 MB | 170.3 / 32.6 MB |

What this run includes: the session's key unwrap, the records and ledger read, the rules, the sort and the rows for 22,005 items, and one
image request a cloud tile. What it leaves out, plainly:

- **The pictures.** The emulator's disk had 0.8 GB free with 20,000 photos on it, and the thumbnail store keeps nothing under 1 GB free, so
  in this run every moved photo was the "not saved on this phone" tile (the seed's line "2005 previews kept" counted fetches, not files;
  `MovePreviews` now fetches nothing when there is no room). A second run with room (5,000 photos, 305 moved, 2.4 MB of sealed
  thumbnails in `cache/cloud-thumbs`) showed the kept thumbnails drawn on the tiles with the cloud mark, through the offline session, with
  no crash. Its timings are not given: the host's load was 16 to 18 while it ran. So the cost of unsealing and decoding 2,000 thumbnails in
  a fling at 20,000 photos is **not measured**.
- The first moved tiles arrive about 0.9 s after "fully drawn" on this emulator: the chips' row and the tiles come in after the first grid.
  How much of the 3.3 s is the start itself and how much the read was not split.
- Memory is lower with moved photos in this run, which is noise between rounds, not a saving.

**Against the design's budgets for the thin slice** (first grid at most 10 ms later than today; main-thread work per frame within 10% in
`fling` and `scroller`): the medians above do not show a cost (fully drawn 2,448 against 2,458 ms; frames no slower), but the run is a
debug build on a software renderer with empty tiles, and the spread between rounds is larger than 10 ms. **Not shown either way** on a
release build, a real device or with real thumbnails. `docs/EFFICIENCY.md` has no budget for the grid.

The harness: the debug activity's probe `moved` (`adb shell am start -n <package>/.CloudIntegHarnessActivity --es probe moved --ei photos N
--el first <ms> --el last <ms> --ez previews true`) seeds the fake bucket, writes one `FREED` record a photo for it and keeps the previews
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
  Trash: the phone's id is live again. Back by another way (copied over a cable, saved from a chat): it is the phone's once it has the
  record's folder, name and size, or once a backup has filed it under the object (the next backup run does); **until that run it shows
  twice**, as the file and as the tile. Telling sooner would need the file hashed.
- **Two moves of one object** are one tile, the later record's.
- **The Cloud viewer** pages over the tiles of the list, so one page an object.
- **Counts.** The chips have no counts; a day's header counts the list, which has each photo once.

## The original is in the cloud

A cloud tile means the original is only in the bucket. Opened from Photos, the Cloud viewer (the Cloud library's own, unchanged in how
it loads) shows the kept preview at once and loads the original on demand: by itself on Wi-Fi, after asking on mobile data unless the
user's mobile-data rule allows it, with its own states for loading, offline and a file that is no longer in the bucket. Its actions:

- "Put back on this phone", only while the file is in this phone's Trash (no download);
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
- The chips and the tiles arrive after the first frame of a cold start (the records are read off the main thread; about 0.9 s after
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

- The Cloud viewer on a real moved photo: no bucket was used. On the emulator a made-up tile opened the viewer, which said "This file is
  not in the bucket any more." as it should for an id no bucket has. Whether a photo moved a minute ago, which the library's saved list does
  not name yet, opens from its entry was read in the code (`ViewerFacts.of(entry)`) and not run.
- "Put back on this phone" with Android's dialog, and the viewer closing after it: unit tests for the rule and the item only; not run on a
  device (it needs a real move, which needs a bucket).
- A kept thumbnail drawn on a tile was seen on the emulator through the harness bucket (305 moved photos), and the empty tile with the
  mark when the disk had no room. A preview kept by a real move against a real bucket was not run.
- A restore taking its tile away: the whole flow is a unit test over the real store and a ledger; not run on a device.
- Two rules of this round have no test, they are in composables: Photos asking for a read at every start (`PhotosTab.kt`), and the
  viewer staying open on a read that failed (`CloudGridUi.kt`; the flag it reads, `GridTimeline.read`, is tested).
- The preview pass against a bucket that really stalls: tested with a fake whose fetch blocks a thread until the session is closed.
  That closing the real session ends a request in flight is the package's rule (`CloudReader.close` cancels its clients), read and not
  run here against a dead network.
- Stop using in the middle of a real pass on a device, and a tile gaining its picture when a pass ends: unit tests only.
- `MovePreviews.MIN_FREE_BYTES` repeats the package's floor (a host app cannot name `ThumbStore`): nothing ties the two numbers.
- TalkBack on a cloud tile: the words are tested, not listened to.
- Seen on the emulator in the first round (debug build, 40 made-up moved photos): the chips under the memory strip, cloud tiles sorted in by day with the mark,
  "Cloud only", the selection bar with "Remove from Photos", the snackbar with Undo, the tile gone after it. The emulator was set to a
  right-to-left layout by another run, so the screens were seen mirrored.
- The speed budgets, and the cost of real thumbnails in a fling (see "Speed").
- The words changed in the review round (the lost snackbar, "Restore them to the phone first", "Move to Trash" hidden) are tested as
  text and rule, not looked at on the emulator.
