# Drives and Back up photos

Written 25 Dec 2026 (branch `feat/usbbackup`). Owner request: browse a USB drive or card, copy from it to the phone,
and copy new photos from the phone to a folder or drive. Everything goes through Android's folder picker (the storage
access framework), so it needs no new permission and uses no network.

**Status:** unit tests, a release smoke on the emulator and screenshots (section 9). Nothing has run against a real USB
drive or memory card, because no builder has one. Section 10 lists what only a phone with a drive can confirm. An Opus
review of the first version (nothing destroyed or overwrote a photo) found 24 things to fix; section 12 says what changed
and what was left alone, and the sections below describe the code as it is now.

## 1. Two screens, one grant model

| Screen | Route | Where it is | What it does |
|---|---|---|---|
| Drives and folders | `drives` | Utilities tab, Drives card | Lists the folders the user added, browses one, opens a photo in the viewer, copies a selection to the phone |
| Back up photos | `backup` | Utilities tab, Back up card, and Settings > Back up photos | Chooses the destination and the folders, shows what is not backed up, runs the backup |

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
  `DocumentsContract.getDocumentThumbnail` **first, for every tile size**, and its picture is used when its long side is at
  least three quarters of the size the tile is made at (`DriveThumbs.providedIsEnough`; a blurred tile is made at the blur's
  few pixels, so any picture does): the provider's picture is usually 160 x 120 with bars, soft and barred on a bigger tile,
  and decoding the file itself costs 3 to 10 MB read over USB per tile (round 3 found tiles of 256 to 320 px doing that).
  For a bigger tile, and when the provider answers nothing, the fetcher decodes the file itself with `ImageDecoder` (scaled while decoding) or
  `MediaMetadataRetriever` (a video frame at 1 s), three at a time, two on a phone that reports `isLowRamDevice` or has under
  6 GB of RAM (`DriveThumbs.lanes`), because a drive is slow and the system's thumbnail service does not know a drive.
  Memory cache 24 MB, disk cache off, so no picture of a drive's file is ever written to the phone by browsing.
  Sizes come in 64 px steps between 160 and 512 so a grid keeps hitting its cache.
- **Private folders (`feat/statsblur`, docs/PRIVATE-BLUR.md):** the rule is by path, as in the library. A file on a card or
  drive is in the folder `TreeIds.folderKeyOf(tree, docId)` (its relative path, "DCIM/Camera/"; the same key on the phone and
  on a card), and the grid asks `PrivateBlur.current` once in the composition. A blurred folder's tile is a blurred request
  (`DriveThumb.blurred`, its own cache key ending `~blur`): the fetcher decodes at most 96 px, blurs it with the library's own
  `blurred()` (`ThumbBlur`), and a failed blur gives the placeholder, never the sharp picture. The viewer follows
  "Blur also in the viewer until tapped": a covered page shows the blurred tile (`BlurredViewerPage`) and loads and plays
  nothing until tapped, and a page shown sharp keeps the screen out of the Recents card (`SecureViewerPage`). Only the
  external storage provider has paths in its ids; any other provider, and a file at the root of a drive, is never blurred.
  A copy the backup made inside "Photos backup" sits under the date or under the phone's folders, so its own path is not the
  key: `BackupCopies` (round 3) takes the folder a copy came from out of the backup's ledger (the copy's path inside
  "Photos backup" to its source key), reads a mirror copy the ledger does not know by its path, and treats any other unknown
  copy as blurred when a folder the backup takes is. `DriveBlurGuardTest` pins the call sites, `DriveThumbs.finished` is the
  tested rule that a blurred request never returns the sharp picture.
- **Viewer:** a tap opens the folder's photos and videos in the existing standalone viewer (`ExternalViewer` in
  `ui/open`, the one "Open with" uses), through the document Uri. Swipe, zoom, video, Share and Open with another app
  work as they do for a file another app handed over. Shared edits: `ExternalViewer` became `internal` and takes `startIndex`
  and an optional `ExternalVeil` (private folders, above); `Opened` carries the file's folder key.
- **Copy to phone:** touch and hold selects; the toolbar's "Copy to phone" writes each selected file into the library
  through `LibraryCopies.insertFrom` (the same hidden-until-complete publish path every write uses): `Pictures/<folder
  name>/`, a video in `Pictures/` or, where the system refuses that, `Movies/`. Both the "already there" check and the
  insert name the phone's own volume (`VOLUME_EXTERNAL_PRIMARY`): a folder of the same name on a memory card is not a copy
  on the phone. A file with the same name and size already in that folder is skipped (`DriveCopy.plan`); a clash with a
  different file gets MediaStore's own " (1)". One file at a time with progress and Cancel (the stream itself stops, so a
  big video does not run on). The copy is **foreground work** (`DriveCopyWorker`, unique work `drive-copy`, on the same
  `dataSync` foreground service the backup uses) with its own notification (channel `drive_copy`, id 4122, counts only, a
  Stop action), because Android 14 and later freeze an app a little after it is left, which would pause a long copy of
  videos. The list to copy is kept in a small file in the no-backup folder (`DriveCopyRequest`, names and ids only) so the
  system can start it again if the app was closed under it. `DriveCopyJob` is what the screens watch: leaving the folder
  does not cancel it, and the card and the one-line result are there when the user comes back. A copy cancelled from the
  notification still says what it did ("Stopped. Copied 12 files ..."). A file being written when it ends is hidden until
  complete, so none is half there. If Android refuses the foreground start, or the day's `dataSync` time is used up, the copy
  goes on as plain background work. Read-only on the drive: there is no delete and no move on a drive in this version.

## 3. The backup, step by step

`BackupWorker` (a `CoroutineWorker`, foreground, unique work `photo-backup-now` or `photo-backup-auto`) checks the grant, the photo
permission and the Vault (below), lists the library (`MediaSource.read`), takes the sources (`BackupPreflight.sources`,
which is `BackupSelection.sources` unless a Vault import is open) and runs the engine (`DriveBackup`) against a `SafBackupTarget`.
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
adding to the Vault first", the Utilities card shows the same line, and "Back up now" is off until the import is finished
or left alone in the Vault. (No list of the pending photos' ids is passed to the selection: the hold covers all of them,
and the Vault's journal is encrypted, so ids would need the Vault open.) `BackupPreflightTest` makes the journal with the
real Vault (a refused Trash request), checks the hold with the Vault open and locked, and that finishing or leaving the
import frees the backup.

**What is new (`BackupPlanner`):** a source is done when the ledger has its key (folder plus name) with the same size and
modified time **and the copy is still on the drive**: the engine lists each folder that holds a recorded copy once (one
listing per month folder) and a copy that is gone or has another size is copied again. A drive that does not give sizes
is believed. A file changed since is pending again and goes next to the old copy, never over it. A file in the "skipped"
list (below) with the same size and time is left out. Pending files go newest first.

**One name on two volumes.** The library merges the phone and its cards, so `DCIM/Camera/IMG_1.jpg` can be two files. A
ledger key is the folder plus the name, and one row per key would describe whichever was copied last, so every run copied
the other again. A key that two files share becomes `key#<library id>` for both (`BackupSelection.sources`); a key that is
alone stays as it was, so rows written before keep their meaning. When the same photo is on both, the second is found
already there (below) and the destination holds one copy; two different photos with one name and size each get a file
(`IMG_1.jpg`, `IMG_1 (1).jpg`), once. A card taken out leaves a key plain again: its row is not there, the file is
compared, found already there, and nothing is copied.

**The page's count looks at the drive too (`DrivePresence`).** The backup page, when the drive answers, counts a copy deleted
on the drive as not backed up (one listing per folder, as a run does), so it does not say "Everything is backed up" over a
gap. The Utilities card counts by the ledger alone, so it never wakes a drive.

**Where it goes (`BackupLayout`, `SafBackupTarget`):** inside a folder of its own, `Photos backup`, under the folder or drive
the user picked. That folder holds an empty `.nomedia` file (made with `createDocument`, once): without it a memory card
or the phone's own storage indexes every copy and the library shows each photo twice (and People, Memories and Smart search
would scan them). If the drive refuses to make `.nomedia` on the external storage provider the backup does not start (a
cloud provider has no scanner to keep out, so it is let through). Choosing DCIM, or the whole phone, as the destination is
therefore safe: `BackupConfig.folderOnThisPhone` is `<picked>/Photos backup`, so `DCIM/Camera` is still backed up. `By
date` is `Photos backup/2026/12/IMG_1.jpg` by the date taken (taken, else modified, else added; no date at all goes in
`Undated`, with the year and the month in Latin digits whatever the phone's language); `Like on this phone` mirrors the folders. Folder and file names have `\ / : * ? " < > |`, control characters and
DEL replaced with `_`, no trailing dot or space, and are cut by **UTF-8 bytes** (200 for a file name, 120 for a folder, so
" (1)" and the `.photos-part` suffix still fit in 255), never in the middle of a character. Folder names are compared
without case, in the engine's cache too. A folder name that a *file* already holds becomes "name (1)" once and the same
folder is found again next run.

**Collisions:** names are compared without case. A name taken by a different file becomes `name (1).ext`. A file already
there with the same name and size counts as already backed up **only when the ledger has no record of that key** (a lost
ledger, or a kill before its write) **and the bytes agree**: the phone's file and the drive's file are both read and their
CRC32 and length compared (`BackupEngine.compare`, `BackupTarget.open`). Equal: it is recorded and not copied twice.
Anything else (different bytes, unreadable, gone): the phone's file is copied under a free name and the file that was there
is never touched. A stop or a Vault hold during the comparison ends the run with nothing recorded. A file the ledger does
know, edited since (a rotation or an EXIF date fix keeps the size, and the drive keeps no modified time), is copied again
next to the old one without a comparison.

**One file at a time, verified:** the file is written as `name.photos-part`, a CRC32 is computed from the bytes as they
go out, the bytes are synced (`fsync`; a sync that fails fails the file, except EINVAL from a stream that cannot be
synced at all), the size is read back from the drive and compared with the bytes read and the size the library gave, and
the whole file is **read back from the drive** and its CRC32 must equal the one written. A mismatch deletes the partial
file and tries once more; a second failure counts the file as failed (it stays in "Not backed up yet") and the run goes
on. A try that a Stop or a Vault import cut short is not made again, and its file is not counted as failed. A drive that cannot give the file back leaves it unchecked, which fails it. Only then is the file renamed to its real
name and written into the ledger. The read-back may be served from the phone's cache rather than the medium, so it
catches a truncated or corrupted write, not every fault of the stick. If a provider says it cannot rename
(`FLAG_SUPPORTS_RENAME` off), the bytes are copied under the real name and that second copy is checked (name, size, CRC)
before the partial file goes; a second copy that does not check out is deleted. The new file must be empty and carry
exactly the photo's name before anything is written to it ("wt" empties a file): a provider that hands back a document
that was there already, or names it otherwise, is not written to. Its calls go through the same guard as the others, so an
odd failure there fails that file instead of ending the run. A folder, or the `.nomedia` marker, the provider names
differently is removed and fails the file, not used (a `.nomedia.txt` keeps nothing out of the library); `.nomedia` is
found whatever its case. A provider that says it can rename but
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
carry one: a shared key gets the library id instead (above).

**How a run ends** (`BackupEnd`, words in `BackupMessages`): Complete, Stopped, Refused, DriveFull, Unavailable (the drive
went away; "Plug it back in and back up again to go on. Nothing was lost."), NoAccess (the grant was taken back), ReadOnly
(a write-protected card: "<name> is write-protected", not "disconnected"; the storage provider does not mark its folders as
taking new files, which `SafBackupTarget.preflight` reads once before a run with files to write, and the errno inside the
`IllegalStateException` it throws for a failed touch is read from the whole chain of messages), Held (the Vault hold), PhoneFull, NoLibraryAccess (the
photo permission is off: said once, no retry; a library that does not answer is tried three times, then said).
`TargetUnavailable`, `TargetFull` and `TargetReadOnly` end the run at once instead of failing every remaining file. A
provider that throws something odd (`IllegalStateException`, `UnsupportedOperationException`, `NullPointerException`) while it
still answers has failed that one file; only one that stops answering is "disconnected". The ending is saved in the ledger
(`BackupFinish`), so the page shows it after the app was closed, and it is not shown again once dismissed or a new run
starts. A run the **system** stopped (battery, time limit) says nothing: WorkManager runs it again, and the page shows it
as waiting. "Stopped" is only for a run the user stopped (the work's state is CANCELLED).

**Foreground and notifications:** the worker calls `setForeground` with type `dataSync` (the manifest already declares
`SystemForegroundService` with that type for People and Smart search). The notification (channel `photo_backup`, id 4120,
low importance, silent, counts only, "Stop" action, tap opens the app) is a convenience: "Back up now" asks for
`POST_NOTIFICATIONS` once on Android 13 and newer and starts the run whatever the answer is. The channel and both
intents are made once per run, and the notification and the page's progress are updated once a second (`BackupThrottle`),
not at every chunk. `NotificationIdsTest` reads every id of the 41xx range declared in the source (whatever its name) and
every number handed to `ForegroundInfo(` or `notify(`, and fails if two notices share an id or a channel: People 4107,
Smart search 4108, the HEIC run's end notice 4109, Back up 4120, model downloads 4121, "Copy to phone" 4122, the HEIC
run's progress notice 4123 (it was 4108, the same as Smart search, which the old test could not see; moved in round 3).
Backup moved from 4109 because the HEIC run's end notice already uses it.
If Android refuses the foreground start the run goes on as plain background work.

**Changing or forgetting the destination** stops the run first (`BackupScheduler.stopAndWait`: it cancels the work and then
waits, up to 30 s, for the run to have left its last chunk, `BackupRunning`; WorkManager calls the job cancelled at once,
which is not the same as the run being over), and a run also stops by itself if the destination in the settings is no
longer the one it started with. A grant is given back only when no browsed
drive and no destination uses it (`DriveGrants.canRelease`), so "Stop using" on a folder that is also a drive keeps its
access.

**"Back up when the drive is there"** (the switch on Back up photos; its subtitle says it starts a backup of new photos when the app opens): off by default. It can be turned on once a drive is chosen, and **turned off at any time**: "Stop using" keeps the choice for the next drive (`BackupConfig.withoutDestination`), so with no drive chosen the row is greyed out when it is off and still tappable when it is on (`BackupPageText.autoEnabled`). `BackupAuto.onAppOpened` runs off the main thread each
time the app comes to the front, looks at most every 15 minutes (`BackupAutoRule`), takes the library from the list the
screen already has (`vm.items`, waited for up to 30 s; a look that finds it unread tries again at the next opening), a
ledger that cannot be read is no look instead of a crash (`BackupAutoLook`, tested with a fake phone), and starts a run only when the drive
answers, the grant still allows writing, something is new that can succeed (files the drive refused are not counted),
nothing runs, no Vault import is open, and the last ending is not a reason to wait: a **run the user stopped** is not
started again by opening the app; a drive that was **full or too small** waits until it has more room than when that run
ended (and, after a refusal, enough for what it had to copy), and one that does not say how much room it has is tried
again a day later; a run that copied nothing and only failed waits for something new; a full phone waits for the user, and
a write-protected drive until its root takes new files again (after such an ending the look asks the drive's root, which is
a card whose lock was switched off or that was put back). A grant or photo permission that was missing does not wait: the
look checks both live. It asks for "battery not low". The library list is the confirmed one (`BackupLibrary.of(vm)`).
"Back up now" and an automatic start are two pieces of work under two unique names (`BackupScheduler.uniqueFor`), both
KEEP, so neither ever cancels the other and there is no check-then-replace step to go wrong; the worker lets one run be
inside its work (`BackupRunning.tryEnterHost`) and a second piece of work that finds one going ends at once. Stop, the page
and the look follow the one tag.

**Pausing for the phone (`BackupPass`, `BackupControl.between`, docs/EFFICIENCY.md):** a backup is input and output bound and
can last for hours, so it is paced and **not** behind the app's one-heavy-scan-at-a-time gate (it would block, or be blocked
by, a Smart search pass for that long). The job is called "Backup": automatic for a start from opening the app, manual for
"Back up now" (more of the CPU budget, 0.8 core against 0.4). **Both are unattended (decided, was an open question):** a run
that the phone says to leave alone never waits in the process, so a foreground service never idles for hours (it would spend
the day's dataSync time on Android 15, hold a wake lock and show a frozen notification). After every file except the last (a
copy, and a file found already on the drive) the engine asks the pacer, which sleeps to keep the CPU under budget, and says stop
when the phone is to be left alone: a hot phone, low memory, battery saver or an unplugged battery under 20%. These battery
rules now apply to "Back up now" as well. A stop ends the run at that file boundary as Stopped, never as a failed file: every
file so far is in the ledger, nothing half-written is left, and nothing is shown as an ending (a stop the system asked for is
not the user's). Whoever called it, the worker answers `Result.retry()` and WorkManager runs it again after 2 minutes (linear:
2, 4, 6 ...; this request needs no idle phone, so the back-off is allowed, and WorkManager's own cap of 5 hours holds); it goes
on from the ledger. The card says why until then (`BackupPageText.pausedLine`): heat and low memory pass by themselves ("Paused:
phone is warm. It will continue on its own."), but battery saver and a low battery do not, and a retry that finds them still
there waits longer each time, so those two say what to change ("Paused: battery saver is on. Turn off battery saver to back up
now." / "Paused: battery is low. Charge the phone to back up now."). Turning battery saver off does not start the run at once: the
queued retry runs when its back-off ends (Stop, then Back up now, starts one now). The line lives in memory; so that a card opened
after the app's process died does not show "Getting ready" and Stop with no reason, the card asks the phone's state as it is now
(`Perf.pauseNow`, the same rules a run follows) and shows that pause when no line exists (`ScanStatusHub.showIfAbsent`; the pause
file is not used: it is one file for every scan and holds only the last one's pause). A run asks before it reads the library,
lists the drive or shows its notification (`BackupPass.deferred`), so on a phone that is to be left alone it ends at once and
costs nothing. No code of the worker sleeps: the only waiting is the pacer's CPU-budget sleep between two files (1 s slices
that look for Stop, a Vault import and the destination changing).

**The Vault hold wins over the pacer.** The pacer's stop test is the run's own plus the Vault-import journal, so an import that
starts while the run sleeps between two files ends it as "Finish adding to the Vault first" (`BackupEnd.Held`), not
as a plain pause that WorkManager would run again into the same hold.

**A retry from the background.** A deferred run (or any retry) that WorkManager starts while the app is not on screen cannot
become a foreground service (Android refuses it); it then runs as plain background work, which the system limits to about
10 minutes per run. A long backup is cut into such slices; the end of a slice is reported as Stopped (a system stop), not as a
failure, shows nothing, and the retry goes on from the ledger. A retry also counts toward the three tries the worker gives an
unreadable library (`runAttemptCount`): after three deferrals one unreadable library read gives up at once and is reported.
This is accepted. The pacer is not asked after the last file, so a run that finishes does not end in a pause.

**"Back up when I open the app" off.** Turning it off cancels an automatic run that is waiting for its retry
(`BackupScheduler.cancelWaitingAutomatic`: only a queued or blocked one, never a running copy except in the instant between the
look and the cancel, when a start that has just begun stops at its next chunk like any cancelled run: data safe, the ledger holds
every file so far). The "Paused" line is shared by both pieces of work, so it goes with the cancelled start only when no "Back
up now" is queued or running; the worker also reads the switch at its start, so a retry that was already running ends at once. What the user sees in a pause:
the line under "Back up photos" ("Paused: phone is warm", "low memory", "battery saver is on", "battery is low", or "Slowed:
...") and "Getting ready" in the progress text while a deferred start waits for its retry. The notification, its channel and id
4120 are as they were. VERIFIED only by unit tests (the real engine and pacer against a plain folder and fake device states,
and a source guard on each line of the worker's order). UNVERIFIED: a real battery-saver or thermal pause and a real drive
backup on the phone; the Backup pause was not run on the emulator.

**Photo locations:** with the Photo locations permission the reader asks MediaStore for the original bytes
(`setRequireOriginal`), so copies keep the GPS tag. Without it Android blanks the place inside every photo it hands
over, so the page says so and names the permission.

## 4. Privacy

A backup to a drive or folder sends nothing off the phone: nothing leaves it except into the folder the user chose, and the drive and
folder code has no network code. (The app holds `INTERNET` for model downloads the user allows and for the cloud backup the user sets up
and allows; neither is used by the drive and folder target.) **The cloud destination is the one exception**, and it is its own
target ([`CLOUD_BACKUP.md`](CLOUD_BACKUP.md)): every file is encrypted on the phone and goes, over Wi-Fi, to the bucket the user allowed
by host and name, through `net/BucketGateway`; it shares this page's engine, ledger and notification, and adds `cloud.json` and, in
`no_backup/`, `cloud-secrets.bin`, `cloud-index.journal` and `cloud-state.json`. The ledger holds names, sizes and dates, never content. Notifications show counts, never a name. The Library
card and the Settings row read only the ledger and the library index; they do not touch the drive. README, PRIVACY.md
and Settings > Privacy name `drives.json`, `backup.json`, `backup-ledger.db`, the notification and the foreground use.

## 5. Code map

| Area | Files |
|---|---|
| Rules (pure Kotlin) | `domain/BackupLayout.kt`, `BackupPlan.kt`, `BackupConfig.kt` |
| Engine and contracts | `backup/BackupTarget.kt` (the `BackupTarget` interface, `BackupLedger`, `SourceReader`, the failure types), `BackupEngine.kt`, `BackupOutcome.kt` (how a run ended, saved) |
| Android implementations | `backup/SafBackupTarget.kt` (on `DocumentOps`, the seam a fake provider stands behind), `DocumentOps.kt` (the real DocumentsContract calls), `SqliteBackupLedger.kt`, `MediaStoreReader.kt`, `BackupStores.kt` |
| Work | `backup/BackupWorker.kt` (worker, notifier, scheduler, outcomes), `BackupAutoLook.kt` (the open-time look), `BackupRunning.kt`, `DrivePresence.kt`, `BackupPreflight.kt`, `VaultImportHold.kt`, `BackupThrottle.kt`, `BackupNotices.kt`, `BackupAutoRule.kt`, `BackupStatus.kt` |
| Drives data | `data/drive/DriveModels.kt`, `DocumentRows.kt`, `TreeIds.kt`, `DriveGrants.kt`, `DriveCopy.kt`, `DriveCopyRequest.kt`, `DriveSource.kt` |
| Screens | `ui/drives/*` (list, browser, thumbnails, `DriveCopier`, `DriveCopyJob`, `DriveCopyWorker`, Library card, `StoreState` for reading store files off the main thread), `ui/backup/*` (page, folders sheet, words) |

`BackupLayout.kt`, `BackupPlan.kt`, the engine and its contracts, `BackupRunning.kt` and `DrivePresence.kt` are built in the cloud package's core module
(`sealed-bucket/kotlin/core/src/main/kotlin/com/markfoundry/sealedbucket/`, the same paths under the package's namespace `com.markfoundry.sealedbucket`); the rest of the table, `BackupConfig.kt` too, is in `app/`.

The engine takes a `BackupTarget`. Tests use `FileBackupTarget` (plain `java.io.File`, in `BackupFixtures.kt` of the core's test fixtures, with the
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
| `DriveCopierTest`, `DriveCopyJobTest` | The copy loop over a fake phone library (skips, failures, stop between and during files, a cancel through the tally); the job runs the real `DriveCopier`: state file by file, the result, Cancel, a cancelled work that still says what it did, a failure frees the job |
| `BackupPassTest` | The pacer around a run through the real runner, pacer and engine with fake device states: both jobs unattended, a hot, low-battery or battery-saver phone defers before anything is read (Back up now included), a mid-run pause ends as Stopped at a file boundary and shows nothing, a Vault journal that appears during a pacer sleep ends as `BackupEnd.Held`, no pacer call after the last file, and source guards on the worker's order (probe, library, foreground, run), the retry answer, the `autoOnOpen` check, the status line clearing and the short linear back-off |
| `BackupAutoLookTest`, `BackupSchedulerTest`, `BackupRunningTest`, `DrivePresenceTest` | The open-time look through its real code with a fake phone (no second library read, a bad ledger, an unread library, the gap), KEEP or REPLACE, waiting for a run to leave, the presence listing |
| `DriveBlurGuardTest` | Every drive picture request says whether it is blurred; the grid asks the folders in the composition; the fetcher blurs before it returns; the viewer covers a blurred folder's page |
| `DriveListingTest` | The `DocumentsContract` parsing seam with a fake cursor (columns, natural order, other files, hidden names, missing columns, bad rows); error classes |
| `TreeIdsTest`, `DriveGrantsTest`, `DriveCopyTest`, `DriveLocationTest`, `DriveTextTest`, `DriveThumbTest`, `BackupPageTextTest` | Tree Uri reading, the grant list and release rule, copy-to-phone planning and wording, saved browser position, thumbnail sizes |
| `RouteTest`, `StoredDataTest`, `PrivacyReportTest`, `DotKitGuardTest`, `DpLiteralLintTest`, `TouchTargetLintTest`, `IconButtonLabelLintTest`, `TopBarInsetsLintTest` | The two routes, the three stored files and the new permission wording, and the screen rules |

## 7. Shared files touched (small and additive)

`ui/AppRoot.kt` (two routes, two screens, one line in the resume effect), `ui/albums/AlbumsTab.kt` (the Library card),
`ui/settings/SettingsScreen.kt` (one home row; its one line is read off the main thread), `ui/open/OpenWithScreen.kt` (`ExternalViewer` internal, `startIndex`, an optional `ExternalVeil`; `Opened.folder`),
`ui/privacy/BlurredViewerPage.kt` (a `picture` slot, default unchanged, and `VEIL_PX` public), `ui/thumbs/MediaThumb.kt` (`blurred()` internal, was private), `MediaThumbBlurTest` (`DriveThumb.kt` on its list of hand-decoding screens),
`actions/LibraryFiles.kt` (`LibraryCopies.insertFrom`, a stream-based copy of `insert`), `settings/PrivacyReport.kt` (three
stored files, "scan or backup" wording), `AndroidManifest.xml` (a comment), `RouteTest`, `PrivacyReportTest`, README,
PRIVACY.md. After `main` (statsblur, worldmap, cutout, tags) was merged in, Drives and Back up became two tool cards beside
Tags and Stats in the Library's tool rows (Classic and Dot) instead of a card of their own. No new permission, no new dependency, no new setting in `AppSettings`.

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
| 4 | Thumbnail speed over USB: three decodes at a time (two under 6 GB of RAM) and a 24 MB cache are enough for a 1,000-photo folder without a stall. The provider's own (often 160 x 120, barred) picture is used only for tiles of 160 px or less; a normal grid decodes the file | Open a 500+ photo folder on a USB 2 stick and scroll fast; watch for frozen tiles |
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
| 17 | A blurred folder's pictures are blurred in the Drives browser and its viewer, for a card and a USB drive too, by the path in the document id ("DCIM/Camera/") | Blur `DCIM/Camera/`, open the same folder on a card: blurred tiles, blurred page until tapped |
| 18 | A write-protected card's root has no `FLAG_DIR_SUPPORTS_CREATE`, so the run ends read-only before it writes; a provider that does set it ends at the first file from the errno in the failure | Back up to a card with its lock switch on |
| 19 | `Service.onTimeout` for `dataSync` on Android 15 (WorkManager 2.11 handles it for both workers): a "Copy to phone" of more than six hours of foreground time is stopped, and says so | Copy more than the day's `dataSync` time from a card |
| 20 | A phone and a card holding the same photo under one name back up once; a card taken out and put back copies nothing again | Back up with a card holding `DCIM/Camera/IMG_x.jpg` that the phone also has |

## 11. For the owner

- The final name decides the notification channel's wording ("Back up photos") and the Library card title.
- Folder copy ("copy this whole folder to the phone") and deleting or moving on a drive are not built, on purpose.
- Nothing here needs an account, a server or a new permission. A real drive is the one thing to test before a release.

## 12. Review fixes (25 Dec 2026) and what was left alone

An Opus review of the first version found that nothing destroyed or overwrote a photo, and listed what to fix. Each item,
with where it is now:

| Item | Fixed in | Note |
|---|---|---|
| Backup used Smart search's notification id | `BackupNotices` (now 4120), `NotificationIdsTest` | |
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
- **`MediaItem` still has no volume.** Two files with one folder and name get a key with their library id (section 3). The
  proper key would carry `VOLUME_NAME`, which needs a field in the shared model and the index schema.
- **Ledger rows of commit 394b296.** That build stored destination paths relative to the picked folder; later builds store
  them relative to `Photos backup/`. The first build was never released (it lived on this branch only), so there is no
  migration: a device that ran it copies everything once more into `Photos backup/`, and its first copies stay where they
  were, without a `.nomedia`. Delete them by hand.

## 13. Second review (25 Dec 2026)

`main` (statsblur, worldmap, cutout, tags) was merged first; then each finding:

| Item | Fixed in | Note |
|---|---|---|
| One name on the phone and a card copied again every run | `BackupSelection.withOwnKeys`, `BackupEngine.compare` | Section 3 |
| Write-protected card ended "N could not be copied" | `SafBackupTarget.classify`, `preflight`, fake provider with the real shapes | |
| Copy to phone frozen by Android 14 after the app is left | `DriveCopyWorker`, `DriveCopyNotices` (4122), `NotificationIdsTest` | Section 2 |
| Same-size edit with no ledger row taken for the old copy | `BackupEngine.compare` (CRC of both) | |
| `.nomedia` and folders: case, and the name the provider gave | `SafBackupTarget.makeNoMedia`, `makeDir` | |
| NoAccess and NoLibraryAccess waited for | `BackupAutoRule` | |
| Full drive that hides its room never resumed | `BackupAutoRule.RETRY_UNKNOWN_ROOM_MS` | |
| `stopAndWait` returned before the run left | `BackupRunning` | |
| Second copy could write into a file that was there | `SafBackupTarget.copyUnder` | |
| Ledger readers outside the run crashed on a bad ledger | `BackupAutoLook`, `BackupStatus.readFrom`, `lastRunFrom` | |
| Drive thumbnails letterboxed; lanes by RAM | `DriveThumbs.providedIsEnough`, `lanes` | |
| `consumed()` could hide a newer ending | `BackupLedger.markFinishShown` | |
| A second full library read on app open; a buffer per file | `BackupAutoLook` takes `vm.items`; one buffer per engine and target | |
| The page said "Everything is backed up" over deleted copies | `DrivePresence` in `BackupStatus.read(checkDrive = true)` | |
| Blurred folders on a card | `DriveThumb.blurred`, `ExternalVeil`, `DriveBlurGuardTest` | Section 2 |
| "Back up now" dropped while an auto run waited for the battery | `BackupScheduler.policy` | |

## 14. Third review (25 Dec 2026)

`main` was merged first (it already held this branch). No data-loss path was found; the findings:

| Item | Fixed in | Note |
|---|---|---|
| A lost ledger listed the whole folder once per file | `TargetEntry.ref`, `BackupTarget.open(dir, entry)`, `SafBackupTarget.open` | 40 files list the tree about 5 times, tested |
| Backup copies showed sharp in the Drives browser | `BackupCopies`, `DrivesEntry`, `DriveBrowser` | By-date and mirror fixtures from a real engine run |
| The HEIC run's progress notice shared id 4108 with Smart search | `ConvertNotifications.PROGRESS_ID` (4123), `NotificationIdsTest` reads every id of the 41xx range and every number handed to `ForegroundInfo(` or `notify(` | |
| Tiles of 256 to 320 px read 3 to 10 MB per tile | `DriveThumbs.providedIsEnough` | Provider picture first, used at three quarters of the size |
| A key that changed (card out, new library ids) copied the file again | `BackupEngine.checkCandidates` (same-size "name (n).ext" neighbours, up to 5) | The bytes decide |
| A check that turned out different ignored the room | `BackupEngine.run` (late check, ends as drive full) | |
| `BackupStatus` caught a gone drive but not a full one | `readFrom` | |
| The copy request stayed after Stop on the notification | `DriveCopyRequests.finish`, `DriveCopyWorker` | The system's own stop keeps it, to run again |
| A system stop of the copy said "Stopped" | `DriveCopyJob.execute(willRetry)` | |
| A second press hid a running copy | `DriveCopyJob.handOver` leaves the card, progress re-asserts it | |
| A write-protected card never resumed | `BackupAutoRule(takesNewFiles)`, `AutoEnv.takesNewFiles` | A lying card is tried at most every 15 minutes and fails at the first file |
| `stopAndWait` gaps | stop checked before listing and after; `TargetFile.interruptWhen`, `CommitInterrupted` in the second copy | |
| "Back up now" race | two unique names, KEEP, `BackupRunning.tryEnter` | |
| The open-time look used a possibly stale list | `BackupLibrary.of(vm)` (confirmed list) | The type replaced a source-text test |
| `TreeIds` allowed all of `java.net.` | a plain percent decoder | |
| `setDataSource` without a local check ahead of it | `DriveThumb.frame`, `DriveLocalOnlyTest` | |

Tests replaced: `DriveBlurGuardTest`'s fetch-order text check became `DriveThumbs.finished` behaviour tests;
`BackupSchedulerTest` no longer restates a policy; the chained-cause cases of the failure-words test (which cannot cross
binder) are gone. Not reproduced: the Library "Drives / Back up" row once seen at zero height; it is the same plain
`Row(height(IntrinsicSize.Min))` of two `ToolCard`s as Tags and Stats.
