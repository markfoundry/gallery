# Drives and Back up photos

Written 25 Dec 2026 (branch `feat/usbbackup`). Owner request: browse a USB drive or card, copy from it to the phone,
and copy new photos from the phone to a folder or drive. Everything goes through Android's folder picker (the storage
access framework), so there is no new permission and no network.

**Status:** unit tests, a release smoke on the emulator and screenshots (section 9). Nothing has run against a real USB
drive or memory card, because no builder has one. Section 10 lists what only a phone with a drive can confirm.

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
| `no_backup/backup-ledger.db` | One row per file copied (key, size, modified time, destination path, time) and one row per destination for the last run. No photo content |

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
- **Thumbnails** (`DriveThumb`): Coil with its own loader, so nothing leaks into the app's main caches. The fetcher
  decodes the file itself with `ImageDecoder` (scaled while decoding) or `MediaMetadataRetriever` (a video frame at
  1 s), three at a time (`Semaphore(3)`), because a drive is slow and the system's thumbnail service does not know a
  drive. Memory cache 24 MB, disk cache off, so no picture of a drive's file is ever written to the phone by browsing.
  Sizes come in 64 px steps between 160 and 512 so a grid keeps hitting its cache.
- **Viewer:** a tap opens the folder's photos and videos in the existing standalone viewer (`ExternalViewer` in
  `ui/open`, the one "Open with" uses), through the document Uri. Swipe, zoom, video, Share and Open with another app
  work as they do for a file another app handed over. One shared edit: `ExternalViewer` became `internal` and takes
  `startIndex`.
- **Copy to phone:** touch and hold selects; the toolbar's "Copy to phone" writes each selected file into the library
  through `LibraryCopies.insertFrom` (the same hidden-until-complete publish path every write uses): `Pictures/<folder
  name>/`, a video in `Pictures/` or, where the system refuses that, `Movies/`. A file with the same name and size already
  in that folder is skipped (`DriveCopy.plan`); a clash with a different file gets MediaStore's own " (1)". One file at a
  time with progress and Cancel (the stream itself stops, so a big video does not run on). Read-only on the drive:
  there is no delete and no move on a drive in this version.

## 3. The backup, step by step

`BackupWorker` (a `CoroutineWorker`, foreground, unique work `photo-backup-now`) reads the config, lists the library
(`MediaSource.read`), takes the sources (`BackupSelection.sources`) and runs `BackupEngine` against a `SafBackupTarget`.

**What is taken (`BackupSelection`):** the files whose folder is ticked (the Camera folder `DCIM/Camera/` until the user
picks others; folder keys compare without case or the last slash). Never taken: anything in the Trash, any id on the
exclusion list, and anything that is not in the library (an id below zero). The Vault's files are not in the library
at all, so they never get here; the sheet says "The Vault and Trash are never backed up."

**What is new (`BackupPlanner`):** a source is done when the ledger has its key (folder plus name) with the same size
and modified time. A file changed since is pending again and goes next to the old copy, never over it. Pending files go
newest first, so the photos taken last are the first to be safe.

**Where it goes (`BackupLayout`):** `By date` is `2026/12/IMG_1.jpg` by the date taken (taken, else modified, else
added; no date at all goes in `Undated`); `Like on this phone` mirrors the folders (`DCIM/Camera/IMG_1.jpg`). Folder and
file names have `\ / : * ? " < > |` and control characters replaced with `_`, no trailing dot or space, at most 200
characters with the extension kept (FAT and exFAT limits).

**Collisions:** names are compared without case (a drive may be case-insensitive). A name taken by a different file
becomes `name (1).ext`, `name (2).ext`. A file already there with the same name and size (and, on a destination that
keeps modified times, a time within 2 s, FAT's resolution) counts as already backed up: it is recorded and not copied
twice. This is what makes a run that was killed just before its ledger write safe to repeat. A destination path is owned
by one source: two different photos never share a destination name.

**One file at a time, verified:** the file is written as `name.photos-part`, `fsync`ed, its size read back from the
drive, and compared with the bytes read and the size the library gave. A mismatch deletes the partial file and tries once
more; a second failure counts the file as failed (it stays in "Not backed up yet") and the run goes on. Only then is the
file renamed to its real name and written into the ledger. If a provider cannot rename, the bytes are copied under the
final name and the partial file removed.

**Never deletes from the phone:** `SourceReader` only opens streams. The only deletion anywhere in the backup is of a
leftover `.photos-part` file the backup itself made (`BackupLayout.isTemp`).

**Resume:** the ledger is written per file. A run that dies (a kill, the drive pulled, the battery) loses at most the
file it was on; the next run starts from the ledger. `BackupEngineTest` simulates a kill in the middle of a file, and a kill after the file was moved into place but before
the ledger write; both resume with no second copy and no partial file left.

**Free space first:** the bytes still to be copied are counted (files already there are not), and a destination with
less room than that plus a 32 MB reserve refuses the run before it starts ("Not enough room on <name>: needs 12 GB, has
8 GB free"). The room is read from the volume itself: `StorageManager` names the volume the tree is on (`TreeIds.isVolume`
matches the tree's volume id with the primary volume or a volume's serial) and `StatFs` on its folder says what is free.
The provider's roots table (`COLUMN_AVAILABLE_BYTES`) is not usable: Android shows it to the system's own picker only,
and an app that asks gets a `SecurityException` (seen on the emulator). A volume that cannot be found lets the run go on,
and a full drive stops it file by file (`DriveFull`).

**A backup folder on the phone itself:** its copies are in the library too (MediaStore indexes them), so the backup
skips everything inside its own destination folder (`BackupSelection.isInside`); otherwise ticking every folder would
back the backup up into itself. The page says that such a copy does not protect the photos if the phone is lost.

**How a run ends** (`BackupEnd`, words in `BackupMessages`): Complete, Stopped, Refused, DriveFull, Unavailable (the drive
went away; "Plug it back in and back up again to go on. Nothing was lost."), NoAccess (the grant was taken back).
`TargetUnavailable` and `TargetFull` end the run at once instead of failing every remaining file.

**Foreground and notifications:** the worker calls `setForeground` with type `dataSync` (the manifest already declares
`SystemForegroundService` with that type for People and Smart search). The notification (channel `photo_backup`, low
importance, silent, counts only, "Stop" action, tap opens the app) is a convenience: "Back up now" asks for
`POST_NOTIFICATIONS` once on Android 13 and newer and starts the run whatever the answer is. If Android refuses the
foreground start (`ForegroundServiceStartNotAllowedException`, or the day's dataSync time is used up) the run goes on as
plain background work and stops cleanly if the system stops it; `Result.retry()` continues from the ledger.

**"When I open the app and the drive is there":** off by default. `BackupAuto.onAppOpened` runs off the main thread each
time the app comes to the front, looks at most every 15 minutes (`BackupAutoRule`), and starts a run only when the drive
answers, the grant still allows writing, something is new and no run is going. It asks for "battery not low".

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
| Engine and contracts | `backup/BackupTarget.kt` (the `BackupTarget` interface, `BackupLedger`, `SourceReader`), `BackupEngine.kt` |
| Android implementations | `backup/SafBackupTarget.kt`, `SqliteBackupLedger.kt`, `MediaStoreReader.kt`, `BackupStores.kt` |
| Work | `backup/BackupWorker.kt` (worker, scheduler, outcome, auto start), `BackupNotices.kt`, `BackupAutoRule.kt`, `BackupStatus.kt` |
| Drives data | `data/drive/DriveModels.kt`, `DocumentRows.kt`, `TreeIds.kt`, `DriveGrants.kt`, `DriveCopy.kt`, `DriveSource.kt` |
| Screens | `ui/drives/*` (list, browser, thumbnails, copy, Library card), `ui/backup/*` (page, folders sheet, words) |

The engine takes a `BackupTarget`. Tests use `FileBackupTarget` (plain `java.io.File`, in `BackupFixtures.kt`);
the app uses `SafBackupTarget`. A fault-injecting wrapper (`FaultyTarget`) and an in-memory ledger drive the failure tests.

## 6. Tests

| Test | What it pins |
|---|---|
| `BackupLayoutTest`, `BackupPlanTest`, `BackupConfigTest` | YYYY/MM and mirror paths, name cleaning, " (1)" collisions, the file selection (Trash, Vault ids, shared items), the ledger plan, the free-space rule, config round trip |
| `BackupEngineTest` | Copies and records; skips what the ledger has; a changed file goes next to the old one; two photos with one name; resume after a simulated kill (mid-file, and between the move and the ledger); verify then retry once, and report a file wrong twice; a file that changed while it was copied; the drive gone or full mid-run; refusal for lack of room; only its own partial files are ever deleted; stop; the phone is only read |
| `BackupStatusTest`, `BackupMessagesTest`, `BackupNoticesTest`, `BackupAutoRuleTest` | The card and settings lines, every way a run can end, notification text, the open-the-app rule |
| `DriveListingTest` | The `DocumentsContract` parsing seam with a fake cursor (columns, natural order, other files, hidden names, missing columns, bad rows); error classes |
| `TreeIdsTest`, `DriveGrantsTest`, `DriveCopyTest`, `DriveLocationTest`, `DriveTextTest`, `DriveThumbTest`, `BackupPageTextTest` | Tree Uri reading, the grant list and release rule, copy-to-phone planning and wording, saved browser position, thumbnail sizes |
| `RouteTest`, `StoredDataTest`, `PrivacyReportTest`, `DotKitGuardTest`, `DpLiteralLintTest`, `TouchTargetLintTest`, `IconButtonLabelLintTest`, `TopBarInsetsLintTest` | The two routes, the three stored files and the new permission wording, and the screen rules |

## 7. Shared files touched (small and additive)

`ui/AppRoot.kt` (two routes, two screens, one line in the resume effect), `ui/albums/AlbumsTab.kt` (the Library card),
`ui/settings/SettingsScreen.kt` (one home row), `ui/open/OpenWithScreen.kt` (`ExternalViewer` internal, `startIndex`),
`actions/LibraryFiles.kt` (`LibraryCopies.insertFrom`, a stream-based copy of `insert`), `settings/PrivacyReport.kt` (three
stored files, "scan or backup" wording), `AndroidManifest.xml` (a comment), `RouteTest`, `PrivacyReportTest`, README,
PRIVACY.md. No new permission, no new dependency, no new setting in `AppSettings`.

## 8. Public API added

`BackupTarget`, `BackupLedger`, `SourceReader`, `BackupEngine`, `BackupScheduler` (`start`, `stop`, `state`),
`BackupAuto.onAppOpened`, `BackupStatus`, `DriveSource`, `SafGrants`, `DriveGrants`, `DriveCopy`,
`LibraryCopies.insertFrom`, the `DrivesEntry` and `BackupEntry` composables, `DrivesLibraryCard` and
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

## 10. Unverified: needs a real phone with a real drive

| # | Assumption | Check |
|---|---|---|
| 1 | `renameDocument` after a `.photos-part` create keeps the new name on every provider (ExternalStorageProvider does; a USB mass-storage provider is the same code path). The fallback (copy under the final name) covers a provider that fails or renames oddly | Back up three photos to a USB stick and a card; look for stray `.photos-part` files and `.bin` names |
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

## 11. For the owner

- The final name decides the notification channel's wording ("Back up photos") and the Library card title.
- Folder copy ("copy this whole folder to the phone") and deleting or moving on a drive are not built, on purpose.
- Nothing here needs an account, a server or a new permission. A real drive is the one thing to test before a release.
