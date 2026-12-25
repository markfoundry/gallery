> Status 12-25: every finding below was fixed on main (fix5, fix6). Kept as the record of what was checked and what still needs a device.

# Review 1225b: albums3, index3, dates4, dot, polish4 (main 1894319, since 39834d0)

Read-only. No gradle, no device, no edits outside this file. Every finding was traced in the code at 1894319; a
trigger that needs a device to confirm is marked UNVERIFIED.

Paths: `…/` = `app/src/main/kotlin/com/markfoundry/gallery/`.

**Headline:** no P0.
- Move and Copy write one item at a time, so nothing needs rolling back.
- A copy is a new pending row.
- A move is one `RELATIVE_PATH` update per item. How MediaProvider handles a file with the same name already in the target folder is UNVERIFIED (see the end).
- Rotate writes 2 verified bytes, or saves a copy.
- No cached or first-window list reaches anything that forgets.
- The index diff is sound for deletions, generation resets and volume changes.

There is one P1 (People and removable storage, not new code). The rest are races, gaps in hardening, and dates that leak into new files.

## P1

**1. Ejecting a microSD card makes People forget its photos, and any named person who lives only there.**
- Where: `…/ml/ScanPlanner.kt:53-63,119-133`, `…/ml/Clusterer.kt:282-291,652-657`. The library read is `VOLUME_EXTERNAL`, which only lists attached volumes (`…/data/MediaStoreProvider.kt:18`, `…/data/MediaSource.kt:50`; the worker reads it too, `…/ml/AndroidPhotos.kt:30-37`).
- Sequence, with full access and People on:
  1. The card is unmounted (ejected, reseated, or slow to mount at boot).
  2. A pass runs: the People screen through `confirmedItems`, or `ScanWorker`.
  3. The card's photos are in neither the library nor the Trash, so they count as vanished. `ForgetGuard.hold` holds only above 100 photos *and* above half of all stored photos.
  4. A card holding 30% of the photos is forgotten at once. `settle` deletes every person left with no faces, and their names go with them.
  5. Remounting brings the same ids back, but only as unnamed faces to scan again.
- The guard's own comment lists "a volume not mounted" as a case it covers (`ScanPlanner.kt:46`). It covers it only when the card holds most of the library.
- Not caused by index3, and latent: People is not reachable in a release build until the models are bundled. It applies to any phone with a microSD card or other removable storage.
- Fix: pass the attached volume set with the view (the index already reads it, `VolumeStamp`). Hold every vanished photo when a volume from the last pass is missing, or give such photos the partial-access grace. Add `VOLUME_NAME` to the projection if you want this per photo.

## P2

**2. Photos trashed during a failed Trash read are taken as deleted, and People forgets their faces.**
- Where: `…/data/LibraryViewModel.kt:235-242` withholds confirmation when the Trash read fails. But `publish` (`:270-283`) confirms any snapshot the index marks confirmed, and three other callers publish with that default:
  - the EXIF loop, `:314,326`;
  - date edits, `:147`;
  - the debug verify loop, `:347`.
- Sequence:
  1. Photo X is trashed in another app.
  2. A load syncs fine, but its Trash read fails. `_trashed` keeps the old list, which lacks X.
  3. The EXIF loop (running during the backlog after a first build), or a date edit, publishes the next version. `_confirmed` now lacks X.
  4. People sees X in neither list and forgets its faces. Restoring X brings it back unnamed.
- The trigger is rare: both queries go to the same provider at the same moment.
- Fix: keep the "trash read ok" result in a flag that `load` sets. Confirm in `publish` only while that flag is true, or only from `load`.

**3. Album changes can be lost on disk when two threads update the store at once.**
- Where: `…/data/OrganizeStores.kt:34-43`. The new value is made inside the lock; the write is queued after the lock is released. Two threads write this store: reconcile on Default (`…/ui/albums/AlbumHub.kt:204,244`), and Add, Remove and Delete on Main.
- Sequence:
  1. Reconcile computes vA and leaves the lock.
  2. Main runs Add to album, computes vB from vA, and queues write(vB).
  3. Reconcile then queues write(vA).
  4. The file holds vA without the add. If the process dies before the next change, the add is gone after restart.
- The window is tiny. The dates fork found the same pattern independently; date edits are safe because they all run on Main.
- Fix: call `writer.execute` inside the `synchronized` block, or have the write task encode `state.value` when it runs.

**4. The date the grid shows, set or only estimated, is written into every new file made from a photo.**
- Writers that take `item.takenMs` (already resolved: SET, file name, EXIF, or the MODIFIED/ADDED fallback):
  - Copy to folder and the rotated copies: `…/actions/MediaActions.kt:148,381,397`, then `DATE_TAKEN` in `…/actions/LibraryFiles.kt:60`.
  - The Vault: `…/vault/ImportJob.kt:34-37`, then `…/vault/android/MediaStoreImport.kt:173` on Move out.
  - Editor save: `edit/Saver.kt:83,90-91`, which writes EXIF `DateTimeOriginal` when the original has none (dates fork).
- Sequence (Vault):
  1. Set a date on a screenshot in `Download/`.
  2. Move it to the Vault, then Move out. It lands in `Pictures/Restored/`, so the override no longer matches by folder.
  3. MediaStore now holds the set date as `DATE_TAKEN`, which outranks the file name. Reset to original does nothing.
- Sequence (copy): copying a photo whose date is only the file's modified time turns that guess into a capture date, both in other apps and here (the copy reads as TAKEN).
- This conflicts with owner decision 7 for derived files. Originals are untouched.
- Fix: keep the file's own date on `MediaItem` (resolved with `setMs = null`, and none for a fallback) and pass that. Or the owner rules that carrying the date is intended, and the docs say so.
- UNVERIFIED: whether MediaStore keeps an inserted `DATE_TAKEN` after the rescan of a file without an EXIF date.

**5. Shifting dates freezes estimated dates, so the real EXIF date is never read.**
- `…/domain/DateEdits.kt:62-67` skips only UNKNOWN, so MODIFIED and ADDED items get shifted. `…/data/LibraryIndex.kt:417-419` (`needsExif`) leaves out SET items.
- Sequence: right after a first build, select a trip still on copy-time dates and Shift +2 h. Those photos are pinned at copy time + 2 h, and `DateTimeOriginal` is never read.
- Fix: skip MODIFIED and ADDED in a shift (count them as left alone), or read EXIF for those items first.

**6. The id match is wrong both ways: after MediaStore renumbers its rows it can attach a date or an album slot to another file, and a move that gets renamed loses the date.**
- Dates: `…/data/DateOverrides.kt:56` accepts an id match when the name matches, whatever the folder and size.
  - Renumbering: Media Storage "Clear storage" (Android 13 or older) renumbers the rows. Old id 500 now names `Pictures/Telegram/image.jpg`, but the re-dated file A was `Download/image.jpg`. That Telegram file (B) shows A's date, and editing B replaces A's entry.
  - Move with a rename: if MediaProvider makes the name unique on a same-name collision (`X (1).jpg`, UNVERIFIED), the id matches but the name does not. The size lookup also needs the old name and folder, so the date set in Photos is lost on that move. Album membership survives, because it accepts a size match.
- Albums: `…/domain/VirtualAlbums.kt:15` accepts name *or* size, and `seenAs` (`:18`, used at `:223`) then rewrites the member to the new file's name and size. After renumbering, the album keeps the wrong photo for good. This needs a generic name (`image.jpg`, `IMG_0001.JPG`) on the new holder of the id, so it is rare.
- Fix: one rule for both stores. Accept an id match when the size matches, or the name and folder both match:
  - a move, a rename and the 2-byte rotate keep the size;
  - an in-place edit keeps the name and folder;
  - renumbering rarely gives either.
  - Albums then need to store the folder.
- Related, a design choice, not a bug: the fingerprint remap (`VirtualAlbums.kt:221-228`) runs before the `deleted` check and during the grace. If the original is deleted, or its card is out, the slot moves to the one same-name, same-size copy elsewhere.

**7. Moving or copying a very large selection can end silently, with nothing moved and no message.**
- Where: `…/actions/MediaActions.kt:177` reduces `askWrite`'s null ("could not ask": `createWriteRequest` threw, for example a request too big for one binder call) to false. `…/actions/FolderTransfer.kt:65-67` counts that as declined. `…/ui/albums/AlbumTargets.kt:80` says nothing for "declined, none failed".
- This applies with and without media management: other apps' files always go through the request.
- `ActionEngine` already says "could not ask" (d371adc); this path does not.
- The size limit is UNVERIFIED; expect several thousand items.
- Fix: return a separate "could not ask" from `allowWrites`, say so, and chunk requests above a few hundred.

**8. The EXIF step: a passing read error is stored as "no date" for good, and a thrown `Error` crashes the app.**
- `…/data/ExifDates.kt:65-72` maps any `Exception`, including an `IOException` from a FUSE hiccup or a file still being written, to `NONE`. `applyExif` saves it (`…/data/LibraryIndex.kt:175-187`), and it is never retried while size and modified time stay the same.
- An `Error` (`OutOfMemoryError`, `StackOverflowError` on a bad file) escapes `read`. The job runs in `viewModelScope` with no handler (`…/data/LibraryViewModel.kt:293-306`), so the app crashes.
  - Nothing was saved, and the same newest photo comes first again. Every start after the sync then crashes: a crash loop.
  - Whether ExifInterface throws an Error on some file is UNVERIFIED.
- Fix: map `IOException` to null (try again next start). Catch `Throwable` in `read` and mark the photo `NONE`. Give the job a `CoroutineExceptionHandler`.

**9. Leftovers in plain text after Move to Vault.**
- `date_overrides.json` is never pruned (`…/data/DateOverrides.kt:36-37`).
- `virtual_albums.json` keeps a vaulted photo's name and size about 60 days: seen in Trash for 30 days (`…/domain/VirtualAlbums.kt:199`), then the 30-day grace (`:279`).
- `LibraryLeftovers.purge` touches neither (`…/vault/android/LibraryLeftovers.kt:47-57`).
- Fix: in `purge`, drop the confirmed-trashed ids from both stores. The Vault keeps the date itself.

**10. Dot: restoring an old v3 backup while Dot is on gives "Custom" with Dot still applied.**
- `…/settings/SettingsBackup.kt:133-152` keeps the current `uiStyle` because a v3 file has none. `…/settings/LookPresets.kt:53,134-137` then matches no look.
- The preview reads "Look: Dot -> Custom": the Dot palette with Classic headers, and the restored accent greyed out.
- `DotSettingsTest.kt:77-85` restores only onto default settings, so it misses this.
- Fix: when the file's version is below 4, read a missing `uiStyle` as STANDARD.

**11. Dot: after a predictive back gesture, the shutter plays over a screen that has already changed.**
- `…/ui/AppRoot.kt:373-376,386-387`. The gesture uses the normal pop animation; once the route changes, the `LaunchedEffect` plays the blades for 150 ms.
- Visual only: the blades draw and take no input (`…/ui/components/dot/DotShutter.kt:64-72`).
- Fix: use the shutter transitions for the predictive pop too, or skip `play` after a gesture pop.

**12. Dot text that falls back to mono stays mono when there is room again.**
- `…/ui/components/dot/DotText.kt:79,151-153` remembers "too wide" per string, never per width.
- The activity handles rotation itself (manifest `configChanges`), so a title that fell back in portrait at 150% stays mono in landscape, after a fold or unfold, and after a window resize.
- Fix: key the flag on the max width, or clear it in `measure` when the text fits.

**13. The Privacy page is wrong about two kinds of files.**
- `…/settings/PrivacyReport.kt:115` puts `androidx.work.workdb` under `databases/`. With minSdk 30, WorkManager keeps it in `no_backup/`, so its size reads 0 (`…/ui/settings/PrivacyPage.kt:186-196`; location from WorkManager's source, not checked on a device).
- `DurableJson` keeps `<name>.bak` (a damaged file moved aside) and `<name>.tmp` (`…/settings/DurableJson.kt:45,58,65`), but the page never lists them. That covers `album_prefs.json`, `virtual_albums.json`, `date_overrides.json` and `settings.json`. The page claims to list every file.
- Fix: count `.bak` and `.tmp` next to each JSON row, the way `-wal` and `-shm` are counted.

**14. Small items.**
- Dates are not worked out again on resume: a time-zone or day change waits for the next MediaStore change, because `refreshIfChanged` skips the sync when the stamp is unchanged (`…/data/LibraryViewModel.kt:176-184`, `…/data/RefreshGate.kt:90-94`). File-name and offset-less EXIF dates stay in the old zone until then. The first new photo fixes it.
- The final publish of a new copy is unguarded and never checked: `resolver.update(IS_PENDING=0)` at `…/actions/LibraryFiles.kt:70`.
  - The batch Copy wraps it (`FolderTransfer.kt:83`).
  - The viewer's single copy does not (`…/ui/viewer/ViewerScreen.kt:786-787` to `MediaActions.kt:139-152`), and neither does the rotated copy (`saveCopy`, `MediaActions.kt:380-381`, from `ViewerScreen.kt:421-425`). Both run in a UI `scope.launch` with no handler, so a provider exception there crashes the app. The trigger is UNVERIFIED (for example the volume going away between insert and publish).
  - If the update returns 0, the screen says "Copied" but the row stays pending, and MediaStore removes pending rows once they expire.
  - Fix: `runCatching` the update, require `> 0`, and on failure delete the row and return null.
- A Cursor leaks when `count` throws: `query(...)?.also { it.count }` happens before `use` (`…/data/MediaStoreProvider.kt:69`, `…/data/MediaSource.kt:51`). Move the `count` inside `use`.
- A system write dialog's answer is lost if the activity is recreated or the process dies while the dialog is up. `rememberMediaActions` builds a new instance (`…/actions/MediaActions.kt:441-449`), whose `waiting` is null (`:195-198`). The user taps Allow and nothing moves, with no message. No data is lost.
- An Earlier shift that would go before 1970 says "would be in the future" (`…/ui/dates/DateEditDialog.kt:221`, `…/ui/dates/DateEditText.kt:61`).
- The comment at `…/domain/DateEdits.kt:36-43` says set-all keeps a burst in order. It keeps only the seconds within the minute, so a burst at 12:00:59 and 12:01:00 ends up reversed.

## Checked and found fine

**Folder transfer**
- Move is a `RELATIVE_PATH` update per item, so the id, album membership and People rows follow. The date override follows too, unless the file is renamed on a collision (P2 6).
- A failure mid-batch leaves every done item done, with an honest "Moved n of m". Cancel stops between items.
- No rollback is needed.
- The top of storage is never offered. A move never targets Download/ or Documents/ (`LibraryFiles.kt:43`).

**Rotate** (`RotateEngine.kt`, `JpegOrientation.kt`, read in full)
- Only a JPEG with one inline SHORT Orientation entry inside its EXIF block is changed in place.
- The 2 bytes are planned, applied to a temp copy and verified first: the copy differs only at those bytes, the image-data hash matches, and the platform reads the new value.
- They are then written only if the original still holds the old bytes, fsynced, read back, and reverted if the read-back fails.
- A JPEG with no tag, or without ACCESS_MEDIA_LOCATION, is saved as a lossless copy. Other formats are a re-encoded copy, out of memory included (`MediaActions.kt:398`). The whole original is never rewritten.

**Bulk Trash, Restore, Favorites and Delete** (`ActionEngine.kt`, read in full)
- One action at a time app-wide.
- A Cancel mid-chunk reports exactly the done items, and Undo covers exactly those. `changed()` runs once on every path.
- With MANAGE_MEDIA, a `SecurityException` on another app's file sends that item to the single system request; it is not counted as a failure.
- A request that cannot open says "could not ask".

**Copy**
- A pending insert. On a failed write the half-made row is deleted (`LibraryFiles.kt:52-74`), and the temp file is deleted in `finally`.

**Without MANAGE_MEDIA**
- One `createWriteRequest` for the whole move. With MANAGE_MEDIA, a `SecurityException` per file falls back to the same single request (`FolderTransfer.kt:48-74`).

**Album Move to Vault**
- Goes through `VaultInbox`. Originals reach Trash only after the verified import. Members in Trash stay in albums until the grace ends.

**Album reconcile**
- Uses `confirmedItems` and Trash, full access only.
- An empty read drops nothing. A drop of more than 50 members and more than half is held.
- 30-day grace, then immediate drop for this app's own permanent deletes.
- The fingerprint remap needs exactly one free match.

**`virtual_albums.json`**
- fsynced temp file and rename; a damaged file kept as `.bak`; a newer version's file never written over; `fromJson` never throws; duplicate ids skipped.
- Undo of add, create, remove and delete restores exactly what changed.

**Index**
- Deletions: found from the id pass, plus ids fetched and missing.
- Generation going backwards: caught per volume and per row; a full read follows.
- MediaStore version or volume set changing: full read. `cached()` drops the saved file when the version changed (`LibraryIndex.kt:105-119,132-146,263-285`).
- `cached()` and the first window never set `confirmedItems` (`LibraryViewModel.kt:282`).
- Cleanup, People, Memories places, album reconcile and Vault leftovers all read `confirmedItems` (`CleanupScreen.kt:59`, `PeopleEntry.kt:65`, `MemoriesHub.kt:166`, `AlbumHub.kt:241`, `AppRoot.kt:480`).
- Cleanup duplicates now drop members whose size or modified time changed (old review P1 13).
- Partial access always does a full read, and album reconcile skips it.
- A damaged or unreadable DB is deleted and rebuilt. A failed write sets `writeAll`, so the next sync saves everything.
- A schema change in either direction recreates the tables. A file-name rules change rebuilds.
- The DB is in `noBackupFilesDir`, so a backup or a new phone never brings an index with foreign ids.
- Every `!!` in the new code is guarded by the branch it sits in (`LibraryIndex.kt:146,319,333`, `OverviewScreen.kt:217,222`, `PeopleEngine.kt:96`).
- No index lock is taken on Main. `LibraryViewModel` init reads only the volatile `cachedNow`.
- 50k libraries: fetch by id in chunks of 500; above max(2,000, a quarter of the rows) it does one full read instead; the saved index is read in pages of 4,000.
- Rebuild keeps EXIF results in memory. A kill mid-rebuild leaves no index, so the next start is a first build.

**Restore from backup**
- The settings backup carries only registry settings (`SettingsBackup.kt:39-42`): no album prefs, no albums, no dates, no media ids. A restore on another phone cannot attach foreign ids.
- Every JSON store and the index DB are excluded from Android backup.

**Concurrency**
- One lock covers sync, EXIF, date refresh and verify.
- `publish` drops older versions.
- `RefreshGate` never runs two loads at once and runs once more when asked while busy.

**Access**
- Full access needs both READ_MEDIA_IMAGES and READ_MEDIA_VIDEO. Images only counts as partial, so reconcile never drops video members.

**Dates (dates fork)**
- Store writes are crash-safe. All date edits run on Main.
- No double apply: overrides are never stored in index rows, and both builders apply them the same way.
- Undo is exact. An in-place rotate keeps the date, and so does a move that keeps its name (P2 6).
- Daylight saving: a time in the spring gap moves forward, the autumn overlap takes the earlier offset. Day shifts follow the local calendar, hour shifts are exact.
- The 1970-to-tomorrow bounds hold.
- Above 10,000 ids the dialog saves nothing and closes. It never applies to only some of the selection (`SelectionBar.kt:326-329`).
- Dialog state survives rotation and process death.

**Dot (dot fork)**
- The blades only draw: no pointer or semantics modifier.
- A new `play` restarts them, and leaving the screen disposes them. With animations off they finish open.
- Reduced motion cross-fades instead. Viewer and tab switches are excluded.
- `AlbumHubSheets` draws nothing while idle.
- The removed stub routes are not navigated to anywhere.

**Settings v3 to v4**
- Every v3 key keeps its name. A missing `uiStyle` reads Standard; enum names are unchanged and new values appended; unknown keys and values fall back to defaults.
- A newer file is never written over; a damaged one is moved aside.
- The settings write is fsynced before the rename.

**Text-scale cap** (`Theme.kt:141-145`)
- A phone at 2.0 or above times 150% stays at the phone's scale. 1.3 x 1.5 gives 1.95. Below 100% always applies.

**Privacy and licences**
- `virtual_albums.json`, `date_overrides.json`, `library-index.db` with its `-wal`/`-shm`/`-journal`, and the cache temp prefixes all match the code.
- The four licence files are compile-time `R.raw` references, read off Main.

## In range but not reviewed
These merged after 39834d0 too, outside the five areas:
- fixactions: `SharePrep.kt`, `LocationStrip.kt` (640 lines), the editor save and OOM changes;
- fixvault: the vault engine and screens;
- fixpeople: People, beyond the forget path in P1 1;
- perf3: grid memo and thumbnails.

## Not verified without a device
- That detached-volume rows return with the same ids on remount (P1 1), and how often a card is unmounted at boot.
- The request size at which `createWriteRequest` fails (P2 7).
- Whether `ExifInterface` can throw an `Error` on a damaged file (P2 8).
- Whether MediaStore keeps an inserted `DATE_TAKEN` after the scan on publish (P2 4).
- Whether ids are renumbered after a MediaStore rebuild on Android 14+ (P2 6).
- Whether a `RELATIVE_PATH` update into a folder that already has the same name makes a unique name. I expect MediaProvider's `ensureUniqueFileColumns` to; I found no app-side guard. If it renames, the date is lost (P2 6). If it failed instead, the item would count as failed. Overwriting is not expected but was not proven.
- Whether a `"rw"` open of `item.uri` without `setRequireOriginal` (`MediaActions.kt:360`) works for a photo with location. The read-back verify catches a failure either way.
- Whether the app's own pending rows (editor save, copy) show in the default query while being written.
- The predictive-back flash in Dot, the WorkManager DB location, and the text scale inside dialogs and sheets.
- Large text and TalkBack in the new dialogs.
