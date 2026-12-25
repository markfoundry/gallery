# Drives and Back up photos

Written 25 Dec 2026 (branch `feat/usbbackup`). Owner request: browse a USB drive or card, copy from it to the phone,
and copy new photos from the phone to a folder or drive. Everything goes through Android's folder picker (the storage
access framework), so there is no new permission and no network.

**Status:** unit tests, a release smoke on the emulator and screenshots (section 9). Nothing has run against a real USB
drive or memory card, because no builder has one. Section 10 lists what only a phone with a drive can confirm. An Opus
review of the first version (nothing destroyed or overwrote a photo) found 24 things to fix; section 12 says what changed
and what was left alone, and the sections below describe the code as it is now.

## 1. Two screens, one grant model

| Screen | Route | Where it is | What it does |
|---|---|---|---|
| Drives and folders | `drives` | Library tab, "Drives and folders" row | Lists the folders the user added, browses one, opens a photo in the viewer, copies a selection to the phone |
| Back up photos | `backup` | Library tab, "Back up photos" row, and Settings > Back up photos | Chooses the destination and the folders, shows what is not backed up, runs the backup |

Both start from `ACTION_OPEN_DOCUMENT_TREE`. The user picks a folder or the root of a drive; Android returns a tree
Uri and a grant limited to it. The app keeps the grant with `takePersistableUriPermission` (read for a drive added to
browse, read and write for a backup destination) and gives it back with `releasePersistableUriPermission` when the
folder is removed, unless another part of the app still needs it (`DriveGrants.canRelease`). The picker is Android's:
Photos never sees the rest of the drive, and Android 11 and newer refuses the top of internal storage and Download.

Files the app keeps (all in `PrivacyReport.stored`, checked by `StoredDataTest`):

| File | Holds |
|---|---|
| `files/drives.json` | The drives and folders added to browse: tree Uri, name, date |
| `files/backup.json` | The backup destination (tree Uri, name), the folders taken, the layout, "when I open the app" |
| `no_backup/backup-ledger.db` | Per destination: one row per file copied (key, size, modified time, destination path, time), one row for the last run, one per file the drive refused for its size, and one for how the last run ended (so the page still says it after the app was closed). No photo content |

`backup.json` is not part of `AppSettings`: a settings file restored on another phone must not carry the Uri of a drive
that is on this one.

## 2. Browsing a drive (`data/drive`, `ui/drives`)

- **Listing:** `DriveSource.children` queries `DocumentsContract.buildChildDocumentsUriUsingTree` for one folder. No
  MediaStore. `DocumentRows.read` turns the cursor into entries: folders first, then photos and videos, each in natural
  name order ("IMG_2" before "IMG_10"); other files are counted, not listed ("12 other files are not shown"); names that
start with a dot are left out. It takes any
  `Cursor`, so the unit test feeds it a fake.
- **Failure is a designed state, never a crash.** A provider that answers with no cursor (drive pulled, card out) is
  `NOT_CONNECTED`: "<name> is not connected" with Try again. A `SecurityException` anywhere in the cause chain
  (`DriveErrors.classify`) is `NO_ACCESS`: "Photos can no longer open this" with Add it again. A listing is re-read every
  time the app comes back to the front, and the last good listing stays on screen while the new one is read.
- **Thumbnails** (`DriveThumb`): Coil with its own loader, so nothing leaks into the app's main caches. A file whose
  provider says it makes thumbnails (`FLAG_SUPPORTS_THUMBNAIL`, read in the listing) is asked with
  `DocumentsContract.getDocumentThumbnail` first, a small read instead of the whole photo. Without one, or when it
  answers nothing, the fetcher decodes the file itself with `ImageDecoder` (scaled while decoding) or
  `MediaMetadataRetriever` (a video frame at 1 s), three at a time (two on a phone that reports `isLowRamDevice`),
  because a drive is slow and the system's thumbnail service does not know a drive. Memory cache 24 MB, disk cache off, so no picture of a drive's file is ever written to the phone by browsing.
  Sizes come in 64 px steps between 160 and 512 so a grid keeps hitting its cache.
- **Viewer:** a tap opens the folder's photos and videos in the existing standalone viewer (`ExternalViewer` in
  `ui/open`, the one "Open with" uses), through the document Uri. Swipe, zoom, video, Share and Open with another app
  work as they do for a file another app handed over. One shared edit: `ExternalViewer` became `internal` and takes
  `startIndex`.
- **Copy to phone:** touch and hold selects; the toolbar's "Copy to phone" writes each selected file into the library
  through `LibraryCopies.insertFrom` (the same hidden-until-complete publish path every write uses): `Pictures/<folder
  name>/`, a video in `Pictures/` or, where the system refuses that, `Movies/`. Both the "already there" check and the
  insert name the phone's own volume (`VOLUME_EXTERNAL_PRIMARY`): a folder of the same name on a memory card is not a copy
  on the phone. A file with the same name and size already in that folder is skipped (`DriveCopy.plan`); a clash with a
  different file gets MediaStore's own " (1)". One file at a time with progress and Cancel (the stream itself stops, so a
  big video does not run on). The copy is a job of the app (`DriveCopyJob`), not of the screen: leaving the folder does
  not cancel it, and the card and the one-line result are there when the user comes back. It still ends if Android
  closes the app (a file being written is hidden until complete, so none is half there). Read-only on the drive: there
  is no delete and no move on a drive in this version.

## 3. The backup, step by step

`BackupWorker` (a `CoroutineWorker`, foreground, unique work `photo-backup-now`) checks the grant, the photo
permission and the Vault (below), lists the library (`MediaSource.read`), takes the sources (`BackupPreflight.sources`,
which is `BackupSelection.sources` unless a Vault import is open) and runs `BackupEngine` against a `SafBackupTarget`.
The run, the page's count and the automatic start all call `BackupPreflight`, so they cannot disagree.

**What is taken (`BackupSelection`):** the files whose folder is ticked (the Camera folder `DCIM/Camera/` until the user
picks others; folder keys compare without case or the last slash). Never taken: anything in the Trash, anything that is
not in the library (an id below zero), and the backup's own folder when it is on the phone. The Vault's files are not in
the library at all, so they never get here; the sheet says "The Vault and Trash are never backed up." A file MediaStore
left untyped is read through the Files table (`BackupSource.untyped`), not Images or Video.

**While a Vault import is unfinished nothing is copied (`VaultImportHold`).** Adding photos to the Vault copies and
encrypts them, then asks Android to move the originals to Trash. A cancelled Trash dialog leaves the originals in the
library, in the clear, with the import journal (`vault/import.journal`) still on disk. A backup would copy them to the
drive unencrypted. So a run, the count and the automatic start all wait while that journal file exists. The check is the
file's existence alone (no key), so it works with the Vault locked and from a worker. A run that is going also watches the
file (once a second, `BackupControl.hold`) and stops at the next chunk if an import starts under it. The page says "Finish
adding to the Vault first", the Library card shows the same line, and "Back up now" is off until the import is finished
or left alone in the Vault. (No list of the pending photos' ids is passed to the selection: the hold covers all of them,
and the Vault's journal is encrypted, so ids would need the Vault open.) `BackupPreflightTest` makes the journal with the
real Vault (a refused Trash request), checks the hold with the Vault open and locked, and that finishing or leaving the
import frees the backup.

**What is new (`BackupPlanner`):** a source is done when the ledger has its key (folder plus name) with the same size and
modified time **and the copy is still on the drive**: the engine lists each folder that holds a recorded copy once (one
listing per month folder) and a copy that is gone or has another size is copied again. A drive that does not give sizes
is believed. A file changed since is pending again and goes next to the old copy, never over it. A file in the "skipped"
list (below) with the same size and time is left out. Pending files go newest first.

**Where it goes (`BackupLayout`, `SafBackupTarget`):** inside a folder of its own, `Photos backup`, under the folder or drive
the user picked. That folder holds an empty `.nomedia` file (made with `createDocument`, once): without it a memory card
or the phone's own storage indexes every copy and the library shows each photo twice (and People, Memories and Smart search
would scan them). If the drive refuses to make `.nomedia` on the external storage provider the backup does not start (a
cloud provider has no scanner to keep out, so it is let through). Choosing DCIM, or the whole phone, as the destination is
therefore safe: `BackupConfig.folderOnThisPhone` is `<picked>/Photos backup`, so `DCIM/Camera` is still backed up. `By
date` is `Photos backup/2026/12/IMG_1.jpg` by the date taken (taken, else modified, else added; no date at all goes in
`Undated`); `Like on this phone` mirrors the folders. Folder and file names have `\ / : * ? " < > |`, control characters and
DEL replaced with `_`, no trailing dot or space, and are cut by **UTF-8 bytes** (200 for a file name, 120 for a folder, so
" (1)" and the `.photos-part` suffix still fit in 255), never in the middle of a character. Folder names are compared
without case, in the engine's cache too. A folder name that a *file* already holds becomes "name (1)" once and the same
folder is found again next run.

**Collisions:** names are compared without case. A name taken by a different file becomes `name (1).ext`. A file already
there with the same name and size counts as already backed up **only when the ledger has no record of that key** (a lost
ledger, or a kill before its write): it is recorded and not copied twice. A file the ledger does know, edited since (a
rotation or an EXIF date fix keeps the size, and the drive keeps no modified time), is copied again next to the old one.

**One file at a time, verified:** the file is written as `name.photos-part`, a CRC32 is computed from the bytes as they
go out, the bytes are synced (`fsync`; a sync that fails fails the file, except EINVAL from a stream that cannot be
synced at all), the size is read back from the drive and compared with the bytes read and the size the library gave, and
the whole file is **read back from the drive** and its CRC32 must equal the one written. A mismatch deletes the partial
file and tries once more; a second failure counts the file as failed (it stays in "Not backed up yet") and the run goes
on. A drive that cannot give the file back leaves it unchecked, which fails it. Only then is the file renamed to its real
name and written into the ledger. The read-back may be served from the phone's cache rather than the medium, so it
catches a truncated or corrupted write, not every fault of the stick. If a provider says it cannot rename
(`FLAG_SUPPORTS_RENAME` off), the bytes are copied under the real name and that second copy is checked (name, size, CRC)
before the partial file goes; a second copy that does not check out is deleted. A provider that says it can rename but
fails has failed that file and gets no second copy. The one case left: a kill in the middle of a second copy leaves a short
file under a photo's name on such a provider; the next run does not take it for the original (the size differs) and never
writes over it.

**Never deletes from the phone:** `SourceReader` only opens streams. The only deletion anywhere in the backup is of a
leftover `.photos-part` file the backup itself made (`BackupLayout.isTemp`).

**A file the drive refuses for its size** (more than 4 GiB on FAT32, `EFBIG`) is not retried: it is remembered in the
ledger until its size or modified time changes, the run goes on (once one size fails, every bigger file in the run is
left alone without copying it), and the page says "N files are too big for this drive" with the FAT32 and exFAT hint. It
is not in the "Not backed up yet" count.

**Resume:** the ledger is written per file. A run that dies (a kill, the drive pulled, the battery) loses at most the
file it was on; the next run starts from the ledger. `BackupEngineTest` simulates a kill in the middle of a file, and a kill
after the file was moved into place but before the ledger write; both resume with no second copy and no partial file left.

**Free space first:** the bytes still to be copied are counted (files already there are not), and a destination with
less room than that plus a 32 MB reserve refuses the run before it starts ("Not enough room on <name>: needs 12 GB, has
8 GB free"). The room is read from the volume itself: `StorageManager` names the volume the tree is on (`TreeIds.isVolume`
matches the tree's volume id with the primary volume or a volume's serial) and `StatFs` on its folder says what is free.
The provider's roots table (`COLUMN_AVAILABLE_BYTES`) is not usable: Android shows it to the system's own picker only,
and an app that asks gets a `SecurityException` (seen on the emulator). A volume that cannot be found lets the run go on,
and a full drive stops it file by file (`DriveFull`). The phone needs room too: the ledger is a database. A run does not
start with under 16 MB free on the phone, and a ledger write that fails (`SQLiteException`, wrapped as `LedgerFull`) ends
the run with "Not enough room on this phone" instead of crashing it; the file just copied is found there next time.

**A backup folder on the phone itself:** with `.nomedia` its copies are not in the library, and anything of that folder
that is (an older copy, a scan that ran first) is skipped (`BackupSelection.isInside`, now the `Photos backup` folder
alone). The page says that such a copy does not protect the photos if the phone is lost. A memory card is another
volume: its copies carry `.nomedia` too. The source key (folder plus name) has no volume in it because `MediaItem` does not
carry one (see section 12).

**How a run ends** (`BackupEnd`, words in `BackupMessages`): Complete, Stopped, Refused, DriveFull, Unavailable (the drive
went away; "Plug it back in and back up again to go on. Nothing was lost."), NoAccess (the grant was taken back), ReadOnly
(a write-protected card: "<name> is write-protected", not "disconnected"), VaultImportOpen, PhoneFull, NoLibraryAccess (the
photo permission is off: said once, no retry; a library that does not answer is tried three times, then said).
`TargetUnavailable`, `TargetFull` and `TargetReadOnly` end the run at once instead of failing every remaining file. A
provider that throws something odd (`IllegalStateException`, `UnsupportedOperationException`, `NullPointerException`) while it
still answers has failed that one file; only one that stops answering is "disconnected". The ending is saved in the ledger
(`BackupFinish`), so the page shows it after the app was closed, and it is not shown again once dismissed or a new run
starts. A run the **system** stopped (battery, time limit) says nothing: WorkManager runs it again, and the page shows it
as waiting. "Stopped" is only for a run the user stopped (the work's state is CANCELLED).

**Foreground and notifications:** the worker calls `setForeground` with type `dataSync` (the manifest already declares
`SystemForegroundService` with that type for People and Smart search). The notification (channel `photo_backup`, id 4109,
low importance, silent, counts only, "Stop" action, tap opens the app) is a convenience: "Back up now" asks for
`POST_NOTIFICATIONS` once on Android 13 and newer and starts the run whatever the answer is. The channel and both
intents are made once per run, and the notification and the page's progress are updated once a second (`BackupThrottle`),
not at every chunk. `NotificationIdsTest` fails if two notices share an id or a channel (Smart search is 4108, People 4107).
If Android refuses the foreground start the run goes on as plain background work.

**Changing or forgetting the destination** stops the run first (`BackupScheduler.stopAndWait`), and a run also stops by
itself if the destination in the settings is no longer the one it started with. A grant is given back only when no browsed
drive and no destination uses it (`DriveGrants.canRelease`), so "Stop using" on a folder that is also a drive keeps its
access.

**"When I open the app and the drive is there":** off by default. `BackupAuto.onAppOpened` runs off the main thread each
time the app comes to the front, looks at most every 15 minutes (`BackupAutoRule`), and starts a run only when the drive
answers, the grant still allows writing, something is new that can succeed (files the drive refused are not counted),
nothing runs, no Vault import is open, and the last ending is not a reason to wait: a **run the user stopped** is not
started again by opening the app; a drive that was **full or too small** waits until it has more room than when that run
ended (and, after a refusal, enough for what it had to copy); a run that copied nothing and only failed waits for
something new; a full phone, a write-protected drive and a missing photo permission wait for the user. It asks for "battery
not low".

**Photo locations:** with the Photo locations permission the reader asks MediaStore for the original bytes
(`setRequireOriginal`), so copies keep the GPS tag. Without it Android blanks the place inside every photo it hands
over, so the page says so and names the permission.

## 4. Privacy

Nothing leaves the phone except into the folder the user chose. There is no network code (and no `INTERNET`
permission). The ledger holds names, sizes and dates, never content. Notifications show counts, never a name. The Library
card and the Settings row read only the ledger and the library index; they do not touch the drive. README, PRIVACY.md
and Settings > Privacy name `drives.json`, `backup.json`, `backup-ledger.db`, the notification and the foreground use.

## 5. Code map

| Area | Files |
|---|---|
| Rules (pure Kotlin) | `domain/BackupLayout.kt`, `BackupPlan.kt`, `BackupConfig.kt` |
| Engine and contracts | `backup/BackupTarget.kt` (the `BackupTarget` interface, `BackupLedger`, `SourceReader`, the failure types), `BackupEngine.kt`, `BackupOutcome.kt` (how a run ended, saved) |
| Android implementations | `backup/SafBackupTarget.kt` (on `DocumentOps`, the seam a fake provider stands behind), `DocumentOps.kt` (the real DocumentsContract calls), `SqliteBackupLedger.kt`, `MediaStoreReader.kt`, `BackupStores.kt` |
| Work | `backup/BackupWorker.kt` (worker, notifier, scheduler, outcomes, auto start), `BackupPreflight.kt`, `VaultImportHold.kt`, `BackupThrottle.kt`, `BackupNotices.kt`, `BackupAutoRule.kt`, `BackupStatus.kt` |
| Drives data | `data/drive/DriveModels.kt`, `DocumentRows.kt`, `TreeIds.kt`, `DriveGrants.kt`, `DriveCopy.kt`, `DriveSource.kt` |
| Screens | `ui/drives/*` (list, browser, thumbnails, copy and `DriveCopyJob`, Library card, `StoreState` for reading store files off the main thread), `ui/backup/*` (page, folders sheet, words) |

The engine takes a `BackupTarget`. Tests use `FileBackupTarget` (plain `java.io.File`, in `BackupFixtures.kt`, with the
rules of production: no modified time kept); the app uses `SafBackupTarget`, which is tested against `FakeDocumentProvider`
(an in-memory provider with auto-renaming, no-rename, no-sync, EFBIG, ENOSPC, EROFS and odd exceptions). A fault-injecting
wrapper (`FaultyTarget`) and an in-memory ledger drive the failure tests.

## 6. Tests

| Test | What it pins |
|---|---|
| `BackupLayoutTest`, `BackupPlanTest`, `BackupConfigTest` | YYYY/MM and mirror paths, name cleaning, " (1)" collisions, the file selection (Trash, Vault ids, shared items), the ledger plan, the free-space rule, config round trip |
| `BackupEngineTest` | Copies and records; skips what the ledger has; a changed file, even of the same size, goes next to the old one under the rules of production; a copy deleted or cut short on the drive is copied again, with one listing per folder; CRC read-back, failed sync, no read-back; a file too big for the drive is tried once and remembered; a full phone and a full ledger; a write-protected drive; folders that differ by case; the Vault hold before and during a run; two photos with one name; resume after a simulated kill; a file that changed while it was copied; the drive gone or full mid-run; refusal for lack of room; only its own partial files are ever deleted; stop; the phone's files are unchanged (real read-only files, compared before and after) through every kind of run |
| `SafBackupTargetTest` | Against the fake provider: the `Photos backup` folder and its single `.nomedia`, rename and the second copy (checked, and deleted when it does not match), a provider that can rename but fails, EFBIG, ENOSPC, EROFS, odd exceptions told from an unplugged drive, a folder name held by a file, read back, sync failures |
| `BackupPreflightTest` | A real Vault import left open by a refused Trash request: held with the Vault open and locked, freed by finishing or leaving it; the status and the auto start use the same answer; the hold's once-a-second look |
| `BackupStatusTest`, `BackupMessagesTest`, `BackupNoticesTest`, `BackupAutoRuleTest`, `BackupOutcomeTest`, `BackupThrottleTest` | The card and settings lines, every way a run can end and its saved form, notification text, the open-the-app rule (stopped, full drive, nothing but failures, Vault), the one-a-second throttle |
| `NotificationIdsTest`, `BackupLogsTest`, `StoresOffMainTest` | No two notices share an id or channel; no log line carries an exception or a document id; no screen reads a store file on the main thread |
| `DriveCopyJobTest` | The copy has no screen: one at a time, Cancel, a result left for the next screen, a failure frees the job |
| `DriveListingTest` | The `DocumentsContract` parsing seam with a fake cursor (columns, natural order, other files, hidden names, missing columns, bad rows); error classes |
| `TreeIdsTest`, `DriveGrantsTest`, `DriveCopyTest`, `DriveLocationTest`, `DriveTextTest`, `DriveThumbTest`, `BackupPageTextTest` | Tree Uri reading, the grant list and release rule, copy-to-phone planning and wording, saved browser position, thumbnail sizes |
| `RouteTest`, `StoredDataTest`, `PrivacyReportTest`, `DotKitGuardTest`, `DpLiteralLintTest`, `TouchTargetLintTest`, `IconButtonLabelLintTest`, `TopBarInsetsLintTest` | The two routes, the three stored files and the new permission wording, and the screen rules |

## 7. Shared files touched (small and additive)

`ui/AppRoot.kt` (two routes, two screens, one line in the resume effect), `ui/albums/AlbumsTab.kt` (the Library card),
`ui/settings/SettingsScreen.kt` (one home row; its one line is read off the main thread), `ui/open/OpenWithScreen.kt` (`ExternalViewer` internal, `startIndex`),
`actions/LibraryFiles.kt` (`LibraryCopies.insertFrom`, a stream-based copy of `insert`), `settings/PrivacyReport.kt` (three
stored files, "scan or backup" wording), `AndroidManifest.xml` (a comment), `RouteTest`, `PrivacyReportTest`, README,
PRIVACY.md. No new permission, no new dependency, no new setting in `AppSettings`.

## 8. Public API added

`BackupTarget`, `BackupLedger`, `SourceReader`, `BackupEngine`, `BackupScheduler` (`start`, `stop`, `state`),
`BackupAuto.onAppOpened`, `BackupStatus`, `DriveSource`, `SafGrants`, `DriveGrants`, `DriveCopy`,
`LibraryCopies.insertFrom`, the `DrivesEntry` and `BackupEntry` composables, the Library tool cards and
`rememberDrivesSummary`.

## 9. How it was checked

**Unit tests:** see section 6. The whole `:app:testDebugUnitTest` run passes (the two timing tests, `SortingTest` and
`SearchTest` on 50,000 items, fail only while other builds load the machine and pass alone).

**Emulator** (stax_test, Android 15, one builder at a time, lock held for each session, restored after each):

- A release build (R8) and then a debug build of the final code. Photo access granted, app data cleared before each.
- The Library card shows "Drives and folders" and "Back up photos" under Audio. The Back up page shows the invitation,
  the system picker opens (it refuses the storage root: "Can't use this folder"), and `BackupTest` is picked and allowed.
- **Back up now with notifications denied** (asked twice, "Don't allow" both times): 11 files copied in about two
  seconds into `2023/12`, `2024/01` and `2026/12`, the page said "Last backup: 25 Dec 2026, 11 files, 328 KB". Two more photos
  were added: "Not backed up yet: 2", and the next run copied only those two. A run with notifications allowed copied
  13 of 13. No `.photos-part` file was left, and `logcat -b crash` showed nothing for the app.
- **Drives:** the folder listed as rows, then tiles with real thumbnails ("9 photos"), the viewer opened ("JPEG · 1 of 9")
  and Back closed it, touch and hold selected ("2 selected", ring and check, "Copy to phone" in the bottom bar), and the
  copy wrote into `Pictures/<folder>/`. A drive pulled mid-browse (the folder renamed) showed "BackupTest is not
  connected" with Try again, which recovered when the folder came back; the Back up page said "Not connected. Plug it in
  to back up." with Back up now off.
- Looked at: the Library card, Back up page, folders sheet, Drives list, folder grid, selection and the not-connected state
  in Classic (light); the Back up page, folders sheet, Drives list and selection in Dot (light); the Back up page in Dot dark
  at font scale 1.5. Nothing clipped, long rows wrapped, and Dot used its outlines, dotted dividers, round checks and
  capsule buttons. Not looked at: the copy progress card, the progress bar and the confirm dialogs (code only).
- **Found there and fixed:** (1) the roots table is closed to apps, so free space showed nothing; now read from the volume
  ("Connected, 2.7 GB free" on the second pass); (2) "Copy to phone" copied only the first photo selected, because the
  shell-composed toolbar kept the first version of the function; it now reads the selection when pressed (3 selected,
  "Copied 2 files, 1 was already there"); (3) a backup folder on the phone appeared in the library as albums, so the page
  offered to back it up into itself; it is now skipped and hidden from the folder list (ticking the backup's own folders
  left "Everything is backed up").
- **Not seen:** the progress notification itself (a run of a dozen small files ends in a second), "Stop", a kill in the
  middle of a run (unit tests only), the "access removed" state, and anything on a real card or USB drive.
- The emulator was restored each time: pushed files and the test folders removed, their MediaStore rows deleted, app
  data cleared, font scale and night mode as found. Screenshots were deleted after viewing.

**Emulator, after the review fixes** (stax_test, Android 15, lock held, restored after): a release (R8) build, app data
cleared, Photos permissions granted, the destination `/sdcard/BackupTest` picked in the system picker.

- **Back up now copied 10 of 10** into `BackupTest/Photos backup/<year>/<month>/`, and the provider made `.nomedia` under
  the exact name `.nomedia` (the one thing a unit test cannot show). Each copy went through the real provider's create,
  write, sync, read-back and rename. `MediaStore` holds the folders and the files as untyped rows (`media_type` 0) but no
  image rows, and the library shows no album called `12`, `2026` or `Photos backup`: the Camera album went from 10 to 12
  only when two new photos were scanned in. `logcat -b crash` showed nothing for the app.
- **A copy deleted on the drive** (`rm` of one file) and **a source edited in place with the size unchanged** (`touch` and a
  rescan: "Not backed up yet: 3" with the two new photos): the next run copied 4 files, the deleted one back under its
  name and the edit as `IMG_..._101500 (1).jpg` next to the old copy. Nothing was written over.
- **The Vault hold:** a debug build with a file named `import.journal` made in the Vault folder (`run-as`): the page said
  "Finish adding to the Vault first" in the card and in a banner, "Back up now" was off, and the Library card said the same.
  Removing the file cleared it. (The debug APK was built just before two last edits: the page's intro wording and the removed
  unused `excluded` parameter. The release build has both.)
- **Drives:** a folder of the backup (`Photos backup/2026/12`) added as a drive showed all nine thumbnails; two selected
  photos copied to `Pictures/12/` on the phone's own storage with the back button pressed right after.
- **Not seen on the device:** the progress notification (with its own id), "Stop" and the saved "Stopped", a system stop and
  the quiet resume, a drive that is full or read-only, a file over 4 GiB, a write-protected card, the "access removed" state,
  Copy to phone left running with the screen closed (unit-tested only), and anything on a real card or USB drive.

## 10. Unverified: needs a real phone with a real drive

| # | Assumption | Check |
|---|---|---|
| 1 | `renameDocument` after a `.photos-part` create keeps the new name on every provider (ExternalStorageProvider does; a USB mass-storage provider is the same code path), and `FLAG_SUPPORTS_RENAME` is set when it can. The second-copy path is only for a provider that says it cannot | Back up three photos to a USB stick and a card; look for stray `.photos-part` files and `.bin` names |
| 2 | `StorageManager.getStorageVolumes()` lists a USB drive or card with its FAT/exFAT serial as `uuid`, a non-null `directory`, and `StatFs` on that folder works without storage permission. Only the primary volume was checked (on the emulator). When it is not, the run starts and a full drive stops it per file | Open Back up photos with a drive in: "Connected, N GB free" shows. Fill a small stick and run |
| 3 | exFAT and FAT keep modified time to 2 s and drop sub-second parts; the "already there" match uses size and, only where the target says it keeps times, time within 2 s. The SAF target says it does not, so the match is name and size | Copy, then wipe `drives`'s ledger (clear app data) and back up again: nothing is copied twice |
| 4 | Thumbnail speed over USB: three decodes at a time and a 24 MB cache are enough for a 1,000-photo folder without a stall. EXIF thumbnails are not used | Open a 500+ photo folder on a USB 2 stick and scroll fast; watch for frozen tiles |
| 5 | A card or USB drive pulled mid-browse and mid-backup answers with a null cursor or an `IOException` (both mapped) rather than blocking for a long time | Pull the drive during a listing and during a copy |
| 6 | `dataSync` foreground time on Android 15 (about 6 hours a day). A full first backup of a large library may need more than one run; each run goes on from the ledger | Back up 30,000 photos on Android 15 and watch the log for the timeout |
| 7 | MediaStore accepts `Pictures/<folder>/` for a video on every phone; where it does not, `Movies/<folder>/` is used | Copy a video from a drive on a Samsung and on a Pixel |
| 8 | The Photo locations permission is granted on the phone, so `setRequireOriginal` returns the unredacted file. The page warns when it is not | Back up a geotagged photo and compare its GPS tag with the original |
| 9 | Android 14's partial photo access ("selected photos") means the library only holds those photos, so only they back up. The "Not backed up yet" count is of what the app can see | Allow only some photos, run a backup |
| 10 | Sharing a drive file from the viewer (Share, Open with) hands the receiving app a read grant for a document Uri that sits under a tree the app holds | Share a drive photo to another app |
| 11 | A drive formatted NTFS or ext4 appears through the same provider and behaves the same | Try one |
| 12 | `.nomedia` is honoured by a memory card's scanner the way it was on the phone's own storage (the library did not list the copies there). A card is another volume | Back up to a card, then look for the copies in the timeline, Memories and People |
| 13 | A USB provider that makes its own thumbnails (`FLAG_SUPPORTS_THUMBNAIL`) answers `getDocumentThumbnail` quickly; one that says it does and does not falls back to decoding | Open a folder on a stick and a card; compare the time to the first tile |
| 14 | Reading every copy back adds a pass over the drive (about as long as the write); a stick that is slow to read makes a big first backup slower | Time 1 GB to a slow stick with and without |
| 15 | A provider that sets `FLAG_SUPPORTS_RENAME` renames a `.photos-part` file as the emulator's does; one that does not gets the second copy | Back up to a cloud-backed document provider, if one is installed |
| 16 | A kill of the app mid-run resumes without a duplicate, with the new rule that a file the ledger knows is never taken for "already there" (a changed file killed between the move and the ledger write is copied once more as "(2)") | Kill the app during a run with an edited file in it |
| 17 | After `feat/statsblur` merges: a blurred folder's copies come back unblurred in the Drives browser | See section 12 |

## 11. For the owner

- The final name decides the notification channel's wording ("Back up photos") and the Library card title.
- Folder copy ("copy this whole folder to the phone") and deleting or moving on a drive are not built, on purpose.
- Nothing here needs an account, a server or a new permission. A real drive is the one thing to test before a release.

## 12. Review fixes (25 Dec 2026) and what was left alone

An Opus review of the first version found that nothing destroyed or overwrote a photo, and listed what to fix. Each item,
with where it is now:

| Item | Fixed in | Note |
|---|---|---|
| Backup used Smart search's notification id | `BackupNotices` (4109), `NotificationIdsTest` | |
| Unfinished Vault import could be backed up in the clear | `VaultImportHold`, `BackupPreflight`, engine hold | Section 3 |
| Copies re-entered the library on a card or the phone | `Photos backup` folder with `.nomedia`, `folderOnThisPhone` | DCIM or the whole phone as the destination no longer hides `DCIM/Camera` |
| Same-size edits never reached the backup | `BackupEngine.resolve`, production-rules fixture | |
| Ledger never checked against the drive | `BackupPlanner` with a presence check, one listing per folder | |
| "Checks every copy" was a size check; fsync errors swallowed | CRC32 read-back, `DocWriter.sync` | The page says "reads every copy back to check it" |
| EFBIG and other fixed errors retried | `TargetFileTooBig`, the skipped list | |
| `SQLiteFullException` escaped `run()` | `LedgerFull`, room check, "Not enough room on this phone" | |
| Auto start loop | `BackupAutoRule` with the last ending | Section 3 |
| Progress updates at every chunk; channel and intents rebuilt | `BackupThrottle`, `BackupNotifier` | |
| Drive thumbnails | `getDocumentThumbnail` first, two lanes on low-RAM phones | |
| Copy to phone matched any volume | Primary volume named for the lookup and the insert | |
| Rename fallback could leave a short file under the real name | `FLAG_SUPPORTS_RENAME` decides; second copy verified and deleted if wrong | |
| Names by UTF-8 bytes, DEL; folder "(1)" every run | `BackupLayout`, `SafBackupTarget.folderIn` | |
| Folder cache keys | lowercase in `BackupEngine.resolve` | |
| Untyped rows read from the wrong table | `BackupSource.untyped` | |
| `guarded()` too eager, write-protected card called disconnected | `SafBackupTarget.guarded`, `TargetReadOnly` | |
| Logs carried exceptions and document ids | class names only, `BackupLogsTest` | |
| Store reads and `SafGrants.release` on the main thread | `rememberOpenedStore`, `Dispatchers.IO`, `StoresOffMainTest` | |
| The whole ledger re-planned at every library change | 400 ms settle, `Dispatchers.IO` | |
| Copy to phone died with the screen | `DriveCopyJob` | A process the system closes still ends it |
| Last outcome lost; a system stop shown as "Stopped" | `BackupFinish` in the ledger, `BackupEndings.toShow` | |
| No photo permission retried for ever; target made outside the try | `NoLibraryAccess`, three tries, target built inside the try | |
| Changing or forgetting the destination during a run | `BackupScheduler.stopAndWait`, the run stops when the setting changes | `canRelease` already kept a browsed drive's grant |

**Left alone, on purpose:**

- **FAT32 folder size (review item 18).** FAT32 holds about 65,000 entries in one folder. `By date` splits by month, so a
  month with more than that many photos would hit it, and `Like on this phone` puts a whole folder in one. Not handled:
  the write would fail with an error that is not told apart from any other and the file would count as failed. exFAT
  (what most cards and drives over 32 GB use) has no such limit.
- **The source volume in the ledger key.** `MediaItem` does not carry `VOLUME_NAME` (the library index rows do not either),
  so a card that also holds `DCIM/Camera/IMG_1.jpg` shares a key with the phone's file of that name. Adding it means a new
  field in the shared model and the index schema. The cause the review named (a backup copy on an indexed volume
  flipping the ledger) is removed by `.nomedia`; the shared-name case is not.
- **Hiding a blurred folder.** When `feat/statsblur` merges (it adds `PrivateBlur`), a backup copy of a blurred folder
  would come back unblurred in the Drives browser, which shows card folders as they are. With the `.nomedia` folder the
  copies are not in the library, so the library side does not apply. For the Drives browser the same by-path rule would
  have to be applied in `DriveThumb`; `PrivateBlur` is not on main yet, so it is not done. See "Unverified" in the
  report for the merge.

