# Free up space (drive backup)

Written 27 Dec 2026, branch `feat/freeup` (off `main` 8d8d5957). Free up space removes the phone's copy of a photo or video
once a checked copy exists on the backup drive (a USB drive, a memory card or a folder the drive backup writes to). It is
built for the **drive backup only**: nothing here reads a bucket, and the cloud part waits for the cloud branch (design 5.2).
Paths are under `app/src/main/kotlin/com/markfoundry/gallery/` unless they start with `docs/` or `app/`.

**Status.** The engine and the phone's side are in `freeup/`, with JVM unit tests on fakes, guard tests and a mutation pass
(section 9). The screens are in `ui/freeup/` on branch `feat/freeup-ui` (section 12): the Free up space flow, Freed up, the
Cleanup card, the routes `freeup` and `freed` and the Settings search words. The Back up page row and the "Stop using"
warnings are not in this round. Three unknowns were measured on the emulator (section 10). None of it has run against a real
drive, a memory card or a Samsung phone (section 11). Round 2 (27 Dec, after the Opus review: 1 P1, 8 P2, 12 P3) is in
sections 2 to 9 and listed with its interface changes in section 8.1.

## 1. Owner decisions this is built to

- **Trash first, always.** Free up space moves items to Trash and stops there. It has no "Empty them from Trash now": the
  owner's rule of 24 Dec stands (permanent delete only from the Trash screen, with a confirm). The result tells the screen
  what was moved and when Android empties it; the screen says "Empty Trash to get the space now" and opens the Trash screen.
- One checked copy, at the current destination ("the only copy").
- Age: 30 days by default; choices 7, 30, 90, 365; never under 7.
- A check stays valid 24 hours.
- Favourites and private folders are kept unless the user includes them. Items with albums, tags, memory covers or dates
  set in Photos are always kept.
- Media management is allowed, not required. Batches of 200 from the screen; not raised.
- A memory card in this phone may be the destination (the screen shows its warning line); a photo on that same card stays.

## 2. The rule

An item leaves the phone only when the bytes the phone holds now, read as the original, equal the copy's bytes read back
in full from the drive, the two reads are tied together so a change in between is seen, and the copy is still listed with
its size a moment before the request. Ledger rows, listings and sizes choose what to check; they never prove anything. A
doubt of any kind (an error, a timeout, a missing size, an answer that is not known) keeps the photo.

### 2.1 Before anything starts (`FreeUpEngine.refusal`, `FreeUpRefusal`)

In this order: a destination exists (`NO_DESTINATION`); it is not on this phone's own storage (`ON_THIS_PHONE`:
`BackupConfig.folderOnThisPhone`, `TreeIds.isPhoneStorage`, or a tree root of `primary` or `home`, the phone's own storage and
its Documents root); it is a tree of Android's own storage provider with a root id, so its volume is known (`UNKNOWN_STORAGE`
otherwise: any other provider, a Downloads tree, a `raw:` or `msf:` id, a document Uri, a blank root); its root id is the uuid
of a storage volume Android lists (`StorageManager.storageVolumes`) that is **not primary** (`ON_THIS_PHONE` if it is primary)
and is mounted now, read-write or read-only (`NOT_CONNECTED` otherwise), in `FreeUpRules.volumeRefusal`; photo access
(`NO_PHOTO_ACCESS`); `ACCESS_MEDIA_LOCATION` (`LOCATION_ACCESS_OFF`: a hard gate, as `ReplaceEngine` has); the grant
(`NO_GRANT`, `SafGrants.canWrite`); no Vault import open and no photo waiting in the Vault's inbox (`VAULT_IMPORT_OPEN`); no
backup running (`BACKUP_RUNNING`); the drive's root answers (`NOT_CONNECTED`, asked once, never listed). `offer` uses the
same list without the last step and without `NOT_CONNECTED`, so the Choose numbers never wake the drive. The tree shapes
were read on the emulator (section 10, table 2). The backup's own `BackupConfig.folderOnThisPhone` does not know the `home`
root either; Free up space refuses it on its own, and the backup side is left as it is (not this branch's file).

### 2.2 The destination's identity (`FreeUpDestination`)

`target` is the backup's own target id (`saf:<tree Uri>`), `stamp` is `vol:<volume id>` from the tree (a card formatted
again gets a new serial and so a new stamp). Every check is stored with both; a check under another target or stamp is
dropped before any move (`MoveEnd.DESTINATION_CHANGED`).

### 2.3 What is offered (`FreeUpRules.offer`, `KeptReason`)

Offered when all hold, each failure counted under its first reason:
its kind and folder are chosen (`NOT_CHOSEN`); taken **and** added more than the age ago (`RECENT`; a date that is not known
is not old); not modified in the last 24 hours (`CHANGED_TODAY`); the ledger has a row for it at the current destination
with its current size and modified time, through `BackupSelection.sources` and its `key#id` rule (`NOT_BACKED_UP_AS_NOW`);
its copy written more than a day ago **and** before the phone last started or the drive was last seen unplugged
(`COPY_JUST_WRITTEN`, section 2.4); not a favourite unless included (`FAVOURITE`); not in a private folder unless included
(`PRIVATE_FOLDER`; a private-folder store that holds less than its file did counts every folder as private); no id-keyed data
(`ID_DATA`: a date set in Photos, a virtual album, a memory cover, a tag; a store that cannot be read, or that holds less than
its file did, keeps everything: section 3.1); not
in another write's way (`IN_USE`: a kept original for Undo, a pending turn, a JPG to HEIC run that has not ended); not a
recovery leftover (`RECOVERY_COPY`: `_original`, `_earlier`, `_unfinished`); not on the destination's volume (`SAME_VOLUME`;
a blank volume counts as the same); not in a step of its own (`IN_PROGRESS`). `VAULT` never fires in this version:
`vaultOffered` is not filled, because the Vault's inbox has no per-item view; the whole feature is held instead while the
inbox has photos or an import is open (`VAULT_IMPORT_OPEN`, 2.1).
Items that share one copy on the drive (the backup keeps identical files of one name and date folder once, adopting the copy
it finds): only one of them, the lowest id, is offered, and none when the copy already belongs to an item moved or freed;
the others stay (`SHARES_A_COPY`), so every freed item has a copy of its own. Paths are compared ignoring case (FAT, exFAT).
Groups go whole: a still and its clip, a RAW and its JPEG (folder and name before the extension) and a Pixel burst (its
token) are one group, and one member kept keeps the others (`PARTNER_KEPT`). Each candidate carries its group's size in the
library (`FreeUpCandidate.groupSize`), kept in its record.

### 2.4 The check, per item (`FreeUpChecker`, `DriveCopyReader`, `LocalOriginals`, `BracketedRead`)

1. The local original, in full, bracketed: the row (size, `DATE_MODIFIED`, `GENERATION_MODIFIED`, Trash flag) before and
   after the read must be equal and the bytes read must be the row's size, else the hash is thrown away and the read done
   again (3 tries, then "the photo changed"). Every open asks for the original (`MediaStore.setRequireOriginal`); without
   location access it throws `LocationAccessLost`, which ends the run, never a redacted read.
2. The photo's volume against the destination's (`SAME_VOLUME`), then the ledger row against the row just read
   (`NOT_BACKED_UP_AS_NOW`).
3. A **fresh** listing of the copy's folder through a new `SafBackupTarget` (never a stored document id): a failed listing
   is "not checked", a missing name or a folder in its place is "copy missing", another size is "copy different", a size
   the drive does not give is decided by the full read. A name is found whatever its case, only when it is the only one.
4. The whole copy is read through that listing's entry: SHA-256 and length. A drive that goes away (`TargetUnavailable`, or
   a failed open or read while the root no longer answers) ends the check (`CheckEnd.DESTINATION_GONE`) and the item is a
   candidate again.
5. Equal size and SHA-256, and the photo's row still the one read in step 1: `VERIFIED`, stamped with the destination and
   the time. Anything else: `NO_MATCH` with its reason (`FreeUpWhy`).

**The page cache.** `posix_fadvise` is not public API on Android, so the read in step 4 may come from the kernel's page cache
instead of the drive. The cache is the system's, not the process's: a process restart does **not** drop it (the review's
"or the process restarted" is wrong, so it is not used). It goes with an unmount (the drive unplugged) or a reboot. So a copy
counts only when its `BackupRecord.atMs` is over 24 hours old (`FreeUpLimits.COPY_SETTLE_MS`) **and** older than
`FreeUpFacts.copiesSettledBeforeMs`, the later of the phone's start (`now - SystemClock.elapsedRealtime()`) and the last time
the drive was seen unplugged (`away.json`, noted whenever a refusal or the mover finds its volume not mounted, at most once a
minute). Else `COPY_JUST_WRITTEN`; the screens say "Unplug the drive and plug it in again, or restart the phone, then check
again". An unplug while the app was not looking is not seen, so then only a restart counts. The 24 hours alone would not do:
a phone that stays on and a drive that stays plugged in can keep a file cached for days.

### 2.5 "Back up again"

For copies that are missing or different, `BackupLedger.forget(target, key)` drops exactly those ledger rows (abstract on
purpose: a no-op default would keep a bad copy trusted), and a backup run starts; it writes the new copy beside the old one,
never over it.

## 3. The store (`FreeUpStore`, `no_backup/freeup/`)

`journal.jsonl`, one whole record per line ("put" or "rm"), synced before the step that relies on it, and `items.json`, the
snapshot (`DurableJson`), written when a run ends, after which the journal starts again. A line cut by a kill is skipped and
the next append starts on a new line. A record this version cannot read is left out, never guessed. A failed write ends the
run (`FreeUpStoreFull`: "not enough room"). A phone that never used the feature gets no files. Not in `backup-ledger.db`:
`BackupLedger.clear` must never erase the record of what was freed. Declared in `PrivacyReport` after the ledger entry.

**Damage.** A snapshot that could not be read (put aside as `items.json.bak` by this load, or unreadable where it is), or a
record this version cannot read whole (a newer version wrote it), makes the store `damaged` for the process: `compact()`
returns false, so nothing it could not read is written over or dropped and the journal keeps every change. A `.bak` from an
earlier run is never written by the store, and the next run compacts again (its snapshot is the journal of the damaged run).
What the damaged snapshot held is not known to the app from then on: those records are gone from its view (their items stay
wherever they are; one in Trash has no note). A second damage would let `DurableJson` rename over the first `.bak` (shared
code, left as it is). Records keep `volume` (the photo's `VOLUME_NAME` at the check) and `groupSize`; records from before
have `""` and 0: a missing row of such a record is never taken as gone, and it never moves as part of a group (both keep).
Beside the store: `options.json` (the choices of the last check, which the move uses again; any field missing or unknown
reads as none, never as the defaults) and `away.json` (2.4).

### 3.1 Stores it reads to keep photos

`FreeUpFactsReader`: the date overrides, virtual albums and memory covers (`ID_DATA`), the tags, the private folders. A store
counts only when its loader read the file whole (`JsonFileState.healthy`: not put aside as damaged, not unreadable, not from a
newer version) and no `.bak` of it is newer than the file (a store loaded again after its file was put aside starts empty and
looks well). Else every photo it could name stays (`idDataUnknown`, `privateUnknown`). Once the user changes that store again
its file is newer than the `.bak` and it counts again: what the damaged file held is lost to the app as well, so nothing more
is lost by freeing.

## 4. States and kill points

| State | Meaning | Moved on by |
|---|---|---|
| `CHECKING` | its copy is being read | the worker; recovery drops it (candidate again) |
| `VERIFIED` | checked, valid 24 h at its target and stamp | the worker; it expires on its own |
| `NO_MATCH` | kept, with its reason; cleared by the next check | the worker |
| `MOVING` | a Trash request for its batch is about to be or was sent; written first | the screen, recovery |
| `IN_TRASH` | our request trashed it and the check after the move passed | the screen, recovery |
| `PUT_BACK` | taken out of Trash (Put them back, or a failed check after the move) | the screen, recovery |
| `EMPTYING` | reserved for a later "empty now"; no code writes it in this version | recovery only |
| `FREED` | its row went from MediaStore while it was `IN_TRASH` (the Trash screen, or Android after 30 days) | recovery |
| `LEFT` | something else trashed or deleted it, or its bytes in Trash were not the checked ones: never ours | the screen, recovery |
| `RESTORED` | put back on the phone from the copy (the screens' Freed up list, later) | the screens |

Recovery (`FreeUpRecovery`, at the shell's start in `rememberMediaActions` and when the screen opens) reads MediaStore and
the bytes; it never sends a Trash request. `MOVING` in Trash is checked there (below) and becomes `IN_TRASH`, or `LEFT` with
"changed while moved"; `MOVING` not in Trash waits two minutes (a dialog may still be answered), then is `VERIFIED` again
with its `sentAt` and `batch` kept; `MOVING` whose row is gone is `LEFT`; `IN_TRASH` gone is `FREED`, back in the library is
`PUT_BACK`; a MediaStore that does not answer changes nothing. A kill with the dialog up leaves the batch `MOVING` on disk
before the request is out (tested by reading the journal from the request itself).

- **A late Allow.** A `VERIFIED` record with `sentAt > 0` (`askedOnce`: a request went out once) that is found in Trash, here
  or at the gate (5), runs the check after the move: same bytes is `IN_TRASH`, changed is `LEFT` / `CHANGED_WHILE_MOVED` and
  is taken out of Trash. It is never taken as something else trashed it.
- **The two minutes** run on `SystemClock.elapsedRealtime`, never the wall clock (which can be set back or ahead), from the
  later of the process start and this process's own request (`SentTimes`, in memory: a request of a dead process is older
  than this process). `TrashWait` in the mover uses the same clock.
- **A row that is not there** is gone only when the port can tell: full photo access and the record's volume among
  `MediaStore.getExternalVolumeNames` (`LocalPort.absenceIsGone`). Else (partial access, a card taken out, a record without a
  volume) the record stays as it is and is counted (`RecoveryOutcome.notVisible`). The same holds in the mover's settle,
  restore and gate, and a wait ends when a row leaves the view.
- **A row without a size** is skipped (`LocalOriginals.rows`): that item is unknown and stays, the others are settled.
- **At start**, `FreeUpService.recoverAtStart` (from `rememberMediaActions`, once a process) also takes out of Trash any photo
  that changed while it was moved, with the screen's `TrashRequests`, whether or not the Free up screen is ever opened again
  (Android deletes Trash after 30 days). It needs no destination (`NoDrive`): it works with the drive forgotten. Once a
  process, so a declined Restore dialog is not asked again at every rotation; the Free up screen's `recover(requests)` asks
  again. A start while a check runs does not use the ask up (the next shell start in the process tries again). While that
  dialog is up the engine is held (`FreeUpRunning`, up to `TrashWait`), so a check or move started then ends `BUSY`.

## 5. The move to Trash (`FreeUpMover`, `FreeUpGate`), from the screen

First the rules run again (`choice`) with the choices of the last check (`options.json`; when it is missing or cannot be
read whole nothing moves, `NOTHING_TO_MOVE`: the defaults could offer more than the check chose, such as every folder or a
younger age, and an earlier check's records could then move): only what they offer now moves, so an item checked on Monday and put in an
album, tagged or given a date on Tuesday stays (`MoveResult.notOffered`). A group moves only with every member checked at the
size the group has in the library now (`groupSize`): a check that stopped between a still and its clip moves neither.
Batches of at most 200, groups whole, oldest first, each after the destination is asked again (`FreeUpService.current`:
`backup.json` and the mounted volumes; gone is `DESTINATION_GONE`, another one `DESTINATION_CHANGED`):
1. the quick look: each copy listed again with the checked size (`CopyReader.look`, strict as in 2.4);
2. `FreeUpGate`, under the photos' locks (`PhotoWriteLocks.tryWithLocks`, an item another write holds is "in use" and the gate
   never waits for it): each row read again (in the library, same size, `DATE_MODIFIED` and `GENERATION_MODIFIED`) and the
   whole file hashed again; it must be the checked bytes; a group with one member out stays whole on the phone; a record
   asked for once and found in Trash is checked there (4, "a late Allow"), counted `landedEarlier`, and not asked again;
3. `MOVING` written, the request sent through `MediaActions.trash` (its `Job`), waited for with `TrashWait` (two minutes, or
   three seconds after an answer); the locks go when the wait ends;
4. settled from MediaStore, never from the answer: in Trash and its bytes in Trash are the checked ones: `IN_TRASH`;
   changed: `LEFT` and taken out of Trash; still in the library after an answer: declined (`VERIFIED` again, its `sentAt` and
   `batch` kept so an Allow that still comes is checked in Trash); no answer: stays
   `MOVING` for recovery; a request Android could not show: `COULD_NOT_ASK` at once. A group with a member that did not
   land is put back whole.

The check after the move reads the trashed item's original bytes (`LocalPort.openOriginal` ignores its `trashed` flag on the
phone: an id opens the same in Trash, measurement 2). When they cannot be read it compares the row's size and
`DATE_MODIFIED` with those taken just before the request (not `GENERATION_MODIFIED`: trashing changes it, section 10). That
fallback is weaker: another app that edits the photo while the dialog is up, keeps its size and saves within the same second
would not be seen (this app's own writes are held off by the locks). Measurement 2 says Android 15 reads Trash, so the
fallback is for phones that do not; the Moving screen must say "Leave these photos as they are until this is done".
A batch that does not end `DONE` ends the move. `MoveResult` counts only what MediaStore holds afterwards: `moved`,
`movedBytes`, `trashEndsSec` (the earliest date Android empties them), what was not moved and why, and the move's `batch`
for Put them back. `freeup/` never calls a delete, never writes `IS_TRASHED` and never sends a delete request.

Every permanent delete of an item Free up space moved asks first, with one more line (`FreeUpTrashText.confirmLine`): the
Trash screen's Empty trash and Delete permanently, and the viewer's Delete permanently (`ViewerScreen`, even with the confirm
setting off). The line states a past check, never that a copy is there now: "9,790 of these were freed up. They were checked
against their copies on Stick between 20 Dec 2026 and 27 Dec 2026." and then what the drive says now. When the drive is
mounted (`FreeUpService.current`) its listing is read (`CopyReader.look`, nothing read in full): "Just now Stick listed every
copy with the same size.", or how many were missing or of another size, or could not be looked at. Else: "Stick is not
connected or could not be read, so the copies were not looked at now." (for another drive: "The copies were not looked at
now."). The dates come from the records' `verifiedAt` (a record with none dates nothing). This replaces the design's quick
look before emptying (1.6), which cannot exist here: Free up space has no Empty, and the Trash screen deletes without it, so
the confirm is the last look. Android's own empty after 30 days has none (design 7, accepted). Only `IN_TRASH` items count;
`LEFT` items never do.

## 6. The check worker (`FreeUpWorker`, `FreeUpScheduler`)

A `CoroutineWorker`, unique work `free-up-check` (KEEP), a `dataSync` foreground service with notification 4126 (channel
`free_up`, counts only, Stop) and 4127 when a check ends with something checked and **no screen of the app showing**
(`FreeUpNotices.doneWanted`, `Perf.appVisible`: any activity between start and stop, not only the Free up screen; someone in
the app sees the card or the screen instead) ("41 GB checked. Open <app> to finish", the name from `AppInfo.NAME`). Paced and paused as the backup
(`BackupPass`, `Perf.runner`: heat, low battery). It stops at the next item when a backup starts, the Vault holds, the
destination changes or Stop is pressed; a stop by Android (Android 15's `dataSync` time, Android 16's job quota) leaves what
was checked and retries after 2 minutes; `WorkInfo.getStopReason` is logged as a count. Moving needs the screen: a request
is an `IntentSender` started from an Activity.

## 7. Choices made while building

- **No delete path at all** (owner decision 1): the design's "empty only `IN_TRASH` rows" is kept as "count only `IN_TRASH`
  rows as ours" (the Trash screen's note, the counts); `EMPTYING` stays in the states for a later version and nothing writes
  it.
- **Other storage providers refused** (`UNKNOWN_STORAGE`): without Android's own provider the tree's volume is not known,
  so "same volume" could not be told.
- **No page-cache drop**: `Os.posix_fadvise` is not in the public SDK; a copy must be a day old and written before the last
  start or unplug instead (2.4).
- **Identical items share a copy**: one of them is offered, the rest stay (`SHARES_A_COPY`), rather than freeing both onto
  one file and leaving the screens to explain it.
- **The Vault's inbox holds the feature** while it has photos (it has no per-item view).
- **Groups are repaired by the mover only**: a group that landed half is put back whole in the same move; recovery settles
  each item on its own (it never sends a Trash request).
- **Partial photo access** (Android 14) and cards taken out: items the app cannot see look gone to MediaStore queries; a
  row that is not there is only taken as gone with full access and the item's volume mounted (4), else nothing changes.

## 8. For the screens (`FreeUpEngine`, `FreeUp.engine(context)`)

`refusal()`, `offer(options)` (the Choose numbers and the kept counts), `startCheck(options)`, `stopCheck()`, `checkState()`
(a Flow), `summary()` (Ready, Result and card numbers), `move(requests, stop, progress)` (`MediaActions.freeUpRequests()`
makes the `TrashRequests`), `putBack(requests, batch)`, `recover(requests)`, `noMatches()` (Show them), `backUpAgain()`,
`freed()` (the Freed up list), `trashNote(ids)`. Every suspend function moves off the main thread itself. Limits in
`FreeUpLimits`, choices in `FreeUpOptions`, words for notices in `FreeUpNotices`, the Trash line in `FreeUpTrashText`.

The start-up recovery is wired already (`rememberMediaActions` calls `FreeUpService.recoverAtStart` with the screen's
requests, once a process). The screens must **not** add a second start-up `recover(requests)` in `AppRoot`: it would raise a
second Restore dialog. `recover(requests)` when the Free up screen opens is right (once per opening).

Words the screens need (round 2): `COPY_JUST_WRITTEN` "Backed up in the last day, or since the phone last started: unplug
the drive and plug it in again, or restart the phone, then check again"; `SHARES_A_COPY` "Identical to another photo that
has the one copy on the drive"; `MoveResult.notOffered` "changed since the check (an album, a tag or a date), kept";
`MoveResult.landedEarlier` "moved by an earlier request" (they count with what is in Trash); the Moving screen's "Leave these
photos as they are until this is done" (5).

### 8.1 Interface changes in round 2 (off 950ca831)

No `FreeUpEngine` signature changed; `TrashRequests` and `MediaActions.freeUpRequests()` are as they were. Added or changed:

| Where | What |
|---|---|
| `KeptReason` | two new constants at the end, `COPY_JUST_WRITTEN` and `SHARES_A_COPY`: an exhaustive `when` needs both |
| `MoveResult` | `notOffered: Int = 0`, `landedEarlier: Int = 0` (at the end) |
| `FreeUpTrashNote` | `firstCheckedMs`, `lastCheckedMs: Long = 0`, `looked: Boolean = false`, `notFound`, `notListed: Int = 0` (at the end; equality of two notes now compares them) |
| `FreeUpTrashText.confirmLine` | new words (section 5); new last parameter `zone: TimeZone = TimeZone.getDefault()` |
| `FreeUpRecord` | `volume: String = ""`, `groupSize: Int = 0` (at the end), `askedOnce` (read-only) |
| `FreeUpCandidate` | `groupSize: Int = 1` (at the end) |
| `FreeUpFacts` | `privateUnknown: Boolean = false`, `copiesSettledBeforeMs: Long = 0` (0 keeps every copy: the service fills it) |
| `FreeUpLimits` | `COPY_SETTLE_MS` (24 h) |
| `FreeUpRules` | `volumeRefusal(destination, volumes)`, `StorageVolumeInfo(uuid, primary, mounted)`; `batches(..., offered: Map<Long, Int>? = null)` |
| `FreeUpCounts` | `trashNote(records, ids, destination, looks = null)`; new `trashCopies(records, ids, destination)` |
| `FreeUpNotices` | `doneWanted(verified, appVisible)` |
| `LocalPort` | `absenceIsGone(volume): Boolean = false` (a default: other ports keep compiling, and keep) |
| `FreeUpMover` | new last constructor parameters `elapsed`, `sent: SentTimes`, `current`, `offered` (all with defaults) |
| `FreeUpRecovery` | new last constructor parameters `elapsed`, `sent` (defaults); `RecoveryOutcome.notVisible` |
| `FreeUpStore` | `damaged`, `saveOptions`, `options`, `awayAt`, `markAway`, `OPTIONS`, `AWAY`, `encodeOptions`, `decodeOptions` |
| new | `SentTimes`; internal `NoDrive`, `FreeUpService.recoverAtStart`, `FreeUpService.current`, `FreeUpGate.release(..., nowMs, ...)` |
| shared files | `JsonFileState.readOnly` now public, `movedAside`, `healthy`; `DateOverrideStore.healthy`; `Perf.appVisible`; internal `ProcessDialogs` (actions/MediaActions.kt, the process's dialog answers); `DeletePermanentlyDialog(..., freedUp: String? = null)` |
| behaviour | `move()` runs the rules again with the last check's choices, saved by `startCheck` (none saved or unreadable: `NOTHING_TO_MOVE`); `putBack` and the start-up restore work without a destination; 4127 only while no screen shows |

## 9. Tests

JVM tests in `app/src/test/kotlin/com/markfoundry/gallery/freeup/` (144) on fakes (`FreeUpFixtures.kt`: a library with real
bytes, hooks at named moments, a redacted view without location access; requests that Allow, Deny, give no answer, cannot
be shown, say yes but move nothing, or move with no answer seen; a drive over `FakeDocumentProvider`), plus
`PhotoWriteLocksTest`, `NotificationIdsTest`, `DateConsumersTest` and `JsonFileStateTest` for the shared files.

| Way to lose photos (design 8.1) | Test that pins it |
|---|---|
| 3 redacted against redacted | `FreeUpCheckerTest.aCopyMadeWithoutLocationAccessDoesNotMatchTheOriginal`, `withoutLocationAccessTheCheckDoesNotStart`; `BracketedReadTest.locationAccessTakenBackEndsTheReadInsteadOfARedactedOne`; `FreeUpGuardsTest.theOriginalsAreTheOnlyBytesTheLocalSideReads`; `FreeUpMoverTest.locationAccessTakenBackAtTheGateSendsNothing` |
| 4 trusting the ledger, a listing or a size | `FreeUpCheckerTest.aCopyThatDiffersByOneByteIsKept`, `missingCutShortOtherSizeAFolderOrAFailedListingNeverVerify`, `aDriveThatGivesNoSizesIsDecidedByTheFullRead`, `aPhotoChangedSinceTheBackupIsNotBackedUpAsItIsNow`; `DriveCopyReaderTest` (fresh listing, failed listing never there, no unknown size believed) |
| 5 the photo changes before the move | `FreeUpMoverTest.aFileEditedBetweenTheCheckAndTheMoveIsKeptEvenWhenTheRowDoesNotShowIt`, `aFileEditedWhileTheDialogIsUpIsPutBack`, `whileItsRequestIsUpAPhotoIsHeldAgainstOtherWrites`; `FreeUpCheckerTest.aPhotoEditedWhileItsCopyWasReadIsKept` |
| 6 the copy on the same storage | `FreeUpRulesTest.aDestinationOnThisPhoneOrOfAnotherProviderIsRefused`, `aPhotoOnTheDestinationsCardOrOfAnUnknownVolumeStays`, `sameVolumeMatchesMediaStoreNamesToTreeIds`; `FreeUpCheckerTest.aPhotoOnTheDestinationsVolumeIsKeptAtTheRead` |
| 7 items it did not move | `FreeUpMoverTest.anItemSomethingElseTrashedIsLeftAndNeverCountedAsOurs`; `FreeUpCountsTest.theTrashNoteCountsOnlyWhatFreeUpSpaceMovedThereAndWhenItWasChecked`, `theTrashLineStatesAPastCheckAndWhetherTheDriveWasLookedAtNow`; `FreeUpGuardsTest.itNeverDeletesOrWritesMediaStoreOrTheDrive`, `everyPermanentDeleteOfAnItemItMovedAsksWithWhenItsCopyWasChecked` |
| 8 a kill or a lost answer | `FreeUpRecoveryTest` (every kill point, `aJournalCutAnywhereInAMoveIsSettledRight`); `FreeUpStoreTest.aJournalCutAtAnyByteReadsAsTheLinesBeforeItAndTakesTheNextLine`; `FreeUpMoverTest.aKillWhileTheDialogIsUpFindsTheBatchMovingOnDisk`, `noAnswerLeavesTheBatchMovingAfterTheWaitAndRecoverySettlesALateAllow`, `aDialogThatSaysYesButMovedNothingMovedNothing`, `itemsThatMovedWithNoAnswerSeenAreCountedFromMediaStore`; `FreeUpCheckerTest.aKillMidCheckLeavesCheckingWhichRecoveryMakesACandidate` |
| 9 the destination changes | `FreeUpMoverTest.aDestinationChangedBetweenTheCheckAndTheMoveMovesNothing`, `aCopyGoneFromTheDriveOrADriveUnpluggedMovesNothingOfIt`; `FreeUpRulesTest.aCheckIsValidADayAtTheDestinationAndStampItWasMadeAt`; `FreeUpCheckerTest.aDriveThatVanishesMidCheckEndsItAndTheItemItWasOnIsACandidateAgain` |
| 10 Android empties Trash on its own | `FreeUpCountsTest.onlyWhatCanReallyMoveCountsAsCheckedAndTrashEndsAtTheEarliest` (the date the card shows) |
| 11 a read from the cache | `FreeUpRulesTest.aCopyWrittenInTheLastDayOrSinceThePhoneLastStartedStays`, `FreeUpStoreTest.aDriveSeenUnpluggedIsRememberedByItsVolumeAtMostOnceAMinute`; the cache itself is not testable on a JVM (section 11) |
| 12 half a pair | `FreeUpRulesTest.aPairIsAllOrNoneAndHalfEligibleKeepsBoth`, `aBurstIsOneGroupAndAPartnerNotBackedUpKeepsIt`, `batchesAreNeverOverTwoHundredAndKeepGroupsWhole`, `aCandidateKnowsItsGroupsSizeAndABatchNeedsTheWholeGroupCheckedAndOffered`; `FreeUpMoverTest.aPairGoesWholeOrNotAtAll`, `aPairThatLandsHalfIsPutBackWhole`, `aPairWithOnlyOneHalfCheckedDoesNotMove`; `FreeUpCheckerTest.aRecordKeepsHowManyItsGroupHadSoAHalfCheckedGroupNeverMoves` |
| 13 data only the app has | `FreeUpRulesTest.aFavouriteStaysUnlessIncluded`, `aPrivateFolderStaysEvenWhileRevealedUnlessIncluded`, `idKeyedDataAlwaysStaysAndAStoreThatCannotBeReadKeepsEverything`, `inUseRecoveryCopiesAndTheVaultStay`, `privateFoldersThatCannotBeReadKeepEveryPhotoUnlessPrivateIsIncluded`, `aStoreIsReadWholeOnlyWhenItsLoaderSaysSoAndNoDamagedCopyIsNewerThanIt`; `JsonFileStateTest.aStoreSaysWhenItHoldsLessThanItsFileDid`; `FreeUpMoverTest.anItemTheRulesNoLongerOfferIsNotMoved` |
| 14 too many Uris, the wrong batch | `FreeUpMoverTest.neverMoreThanTwoHundredInOneRequestAndADenyOnTheThirdLeavesExactlyFourHundred`; `FreeUpRulesTest.batchesAreNeverOverTwoHundredAndKeepGroupsWhole` |
| 15 ids given again | the bytes decide at the gate and after the move (rows 4 and 5) |
| a late Allow (review P2 2) | `FreeUpRecoveryTest.aLateAllowAfterTheRevertIsCheckedInTrashAndCountsAsMoved`, `aLateAllowOfAPhotoChangedWhileItWasAskedIsLeftAndTakenOutOfTrash`, `theTwoMinutesRunOnTheElapsedClockFromTheLaterOfTheStartAndTheRequest`; `FreeUpMoverTest.aLateAllowFoundAtTheGateIsCheckedInTrashAndNotAskedAgain`, `aLateAllowOfAPhotoChangedSinceIsTakenOutOfTrashAtTheGate`, `aDeclineKeepsTheRequestOnRecordSoALateAllowIsStillChecked`, `theWaitRunsOnTheElapsedClockWhateverTheWallClockDoes` |
| a row out of view (review P2 5) | `FreeUpRecoveryTest.aRowThatIsNotVisibleIsNotTakenAsGone`; `FreeUpMoverTest.aRowOutOfViewAfterTheRequestWaitsAsMovingAndIsNeverCountedGone`, `aPutBackWhoseRowIsOutOfViewIsStillInTrashNotGone`, `aRowThatLeavesTheLibraryEndsTheWaitAtOnce` |
| a destination on the phone (review P1) | `FreeUpRulesTest.everyTreeShapeIsToldApart`, `onlyAMountedVolumeThatIsNotThePhonesOwnLetsItGoOn` |
| a damaged store (review P2 8, P3 12) | `FreeUpStoreTest.aSnapshotThatCannotBeReadIsKeptAsideAndNeverCompactedOver`, `aRecordANewerVersionWroteIsNeverCompactedAway`, `aHealthyStoreCompactsEveryTimeAndADamagedCopyPutAsideEarlierStopsNothing` |
| one copy, two items (review P3 17) | `FreeUpRulesTest.ofItemsThatShareOneCopyOnlyOneIsOfferedAndNoneOnceTheCopyFreedAnother` |
| 1, 2, 16 the cloud | not built here |

Also: double start (`aSecondCheckWhileOneRunsDoesNothing`, `aSecondMoveWhileOneRunsAndAStoreThatCannotBeWrittenMoveNothing`,
`recoveryWaitsForARunningJob`), the age floor and both dates (`theAgeIsNeverUnderSevenDays`,
`takenAndAddedMustBothBeOlderThanTheAge`), a check older than a day (`aCheckOlderThanADayIsNotMoved`), Back up again
(`BackUpAgainTest`). Guard tests (`FreeUpGuardsTest`): logs carry counts and class names only, nothing about people, the
engine imports no Android, the only Trash request is the gate's, the worker is a counts-only `dataSync` foreground with
Stop, the notices are counts only, the journals it reads are the ones their owners write. `NotificationIdsTest` holds 4126
and 4127.

**Mutation pass** (27 Dec, `tools/freeup/mutate.py`: each edit is made in the working tree, the Free up space tests run, the
original bytes are written back and `git diff --quiet` is checked; never `git checkout`). 111 edits; 110 turned at least one
test red, and each of the 105 tests in `freeup/` went red under at least one edit. They cover the design's list 1 to 12 and
15 to 18 (13 and 14 are cloud), every kill point, the bracket, the strict listing and read, the gate's locks and groups, the
check after the move, both double starts, the store (cut lines, unknown states, failed writes, every field, no files
unused), every rule of 2.3, the guards (a delete call, a name or an exception in a log, a word about people, an Android
import in the engine, a second Trash request, a foreground type other than `dataSync`, no Stop, a name in a notice) and the
guard's own scanner. Seven edits stayed green the first time and their tests were made stronger until they went red: a
failed open on a drive that just went away, a stop or a hold before the next item is opened, the checker's own location
gate (the bracketed read refuses too, so the test now also asks that no line is written), Show them under another stamp, a
drive pulled before a batch's look (the move's start refuses too), a whole record with an unknown state. The one that stays
green drops only the `TreeIds.isPhoneStorage` arm of the phone check: it is the same condition as `folderOnThisPhone` (a
primary tree always has one), so the edit changes nothing; dropping the whole check turns
`aDestinationOnThisPhoneOrOfAnotherProviderIsRefused` red.

**Round 2** (27 Dec, same tool; `R*` edits, one per fix, each putting the old behaviour back). R1a to R1e (the destination)
and R2a to R19 (53 in all, with R7d: unreadable choices read as the defaults): every one turned a test red. One stayed green the first time, R5f (a row out of view at the gate
taken as gone), and `FreeUpMoverTest.aRowOutOfViewAtTheGateIsUnknownNotGone` was added until it went red. Nine edits of the
first pass no longer found their text after round 2 changed those lines (M7a, M8b, M12, M13, M14, M25, M38, B17b, B29);
they were pointed at the new code and all went red again. The other edits of the first pass were not run again (each
still finds its text once). 164 edits in the file.

## 10. Measured on the emulator

27 Dec 2026, 16:31 to 16:37 IST, emulator-5556 (AVD `stax_test`, Android 15, API 35, MediaProvider module 35), debug build
with `FreeUpHarnessActivity` (`app/src/debug/`, DUMP-protected, logcat tag `FreeUpHarness`, probes listed in its header; it
logs counts, booleans and ids only, keeps no photo bytes in a file, and its cleanup probe deletes any leftover
`cache/freeup-plain.jpg` of the first version). Procedure: `emu-lock.sh
acquire`; note the library, the installed build, its grants and `MANAGE_MEDIA`; pull the installed APK;
`tools/freeup/make_gps_fixture.py` (host, sips only) makes a 320 x 240 JPEG with a GPS block (N 48 51 30, E 2 17 40), 65,475 bytes; push it to
`Pictures/FreeUpProbePush/` and scan it (`content call --uri content://media --method scan_file`), so its owner is
`com.android.shell`, another app; install the debug build; run the probes; then delete every probe row and folder,
reinstall the build found, and check the library, the grants and `MANAGE_MEDIA` are as found; `emu-lock.sh release`.

| # | Unknown (design 9) | Result |
|---|---|---|
| 1 | Does a redacted read keep the file's size? | **Yes.** Without `ACCESS_MEDIA_LOCATION` the plain read gave 65,475 bytes, the same as the file, with another SHA-256; 14 bytes differed, all zeroed in place (the GPS block's values: the N and E letters and the numerators). A bare `setRequireOriginal` open threw `UnsupportedOperationException`; `LocalOriginals` refuses first (`LocationAccessLost`). With the permission both the plain and the original reads gave the file's own bytes. So a copy made with location access off has the right size forever and only a byte compare finds it: the hard gate stays |
| 2 | Can this app read the bytes of another app's item in Trash? | **Yes.** After a Trash request (media management on, no dialog, `RESULT_OK` in 1.5 s) the item's bracketed read with Trash included gave the same 65,475 bytes and SHA-256 as before, with media management on and again with it back to default. Trashing kept `SIZE` and `DATE_MODIFIED`, raised `GENERATION_MODIFIED` (2182143 to 2182152) and set `DATE_EXPIRES` 30 days ahead: the row fallback of the check after the move compares size and `DATE_MODIFIED` only, as built |
| 3 | Does a request of 2,000 Uris work? | **Yes on Android 15.** 2,000 of the app's own 8 x 8 photos: `createTrashRequest` made in 10 ms; without media management one dialog, "Allow Photos to move 2000 photos to trash?", Deny gave `RESULT_CANCELED` and 0 moved; with media management no dialog, `RESULT_OK` in 1.9 s, all 2,000 in Trash. 2,001 was also accepted (dialog "move 2001 photos"): this image has no cap. Android 16's 2,000 cap (target 36) was not measured: the only emulator allowed for this work is emulator-5556 (API 35), the only system image on this machine is API 35, and nothing was downloaded. The batch stays 200 (owner decision) |

**Tree shapes (review P1), 27 Dec 17:35 to 17:42 IST**, same emulator, the harness's `tree` probe (Android's folder picker,
`OpenDocumentTree`; it logs the provider, the root id, whether the id is `raw:`, the path depth, `destinationOf`'s refusal and
`volumeRefusal`, and the volumes' count and uuids). A virtual SD card was made for it (`sm set-virtual-disk true`,
`sm partition disk:7,336 public`, uuid `37ED-1911`) and removed after (`persist.sys.virtual_disk` was empty before, `false`
after); the probe folders were deleted, the build found reinstalled, its grants as found, no tree grant left.

| Folder picked | Tree | Refusal |
|---|---|---|
| Internal storage > Documents > a folder | Android's provider, root `primary`, depth 2 | `ON_THIS_PHONE` |
| Internal storage > Download > a folder | Android's provider, root `primary`, depth 2 | `ON_THIS_PHONE` |
| Downloads (the drawer entry) > a folder | the Downloads provider, a `raw:` id, depth 5 | `UNKNOWN_STORAGE` |
| SD card > a folder | Android's provider, root `37ED-1911`, depth 1 | none; volume mounted, not primary: none |
| SD card > a folder > a folder | root `37ED-1911`, depth 2 | none |
| SD card itself | the picker refuses it ("Can't use this folder") | not reached |

The `home` root (Documents as its own root) is not offered by this image's picker (the drawer lists only the device and the
SD card, and an initial `home:` Uri was ignored), so the review's shape was not reproduced here; it is refused by the rule and
by `FreeUpRulesTest.everyTreeShapeIsToldApart`. The old code gave the same results for every shape above.

## 11. Not verified

- A real USB drive and a memory card: that an unmount and a reboot really drop the page cache for a SAF read (2.4), a drive
  pulled mid-read, exFAT and FAT32 limits, a 4 GiB video.
- The `home` (Documents) root of a phone whose picker offers it (refused by the rule; not seen on this image).
- A card's `VOLUME_NAME` and its tree's volume id match on a real phone (the same-volume rule).
- Samsung One UI: media management silences the requests, its Recycle bin is Android's Trash, the 30-day expiry.
- Android 16: the 2,000-Uri cap, the job quota beside the foreground service; Android 15 on a phone: the 6-hour `dataSync`
  budget shared with the backup.
- A real kill (battery, reboot) between Allow and the row update; the time 200 re-fingerprints take on a phone (their locks
  are held that long).
- The viewer's forced confirm and the Trash screen's line were not driven on the emulator
  in round 2 (unit and guard tests only).
- The screens on a real phone: TalkBack reading order and the large-font look were checked on the emulator only (section 12).

## 12. The screens (`ui/freeup/`, branch `feat/freeup-ui`)

Built: **Free up space** (route `freeup`: Choose, Checking, Ready, Moving and the Result on one page, and every refusal, empty and
failure state of design 2.4), **Freed up** (route `freed`), the **Cleanup card** (`FreeUpToolCard`, above the other tools in
`OverviewScreen`), and the Settings search words (the existing "Free up space" entry, which opens Cleanup where the card is,
now also matches backed up, backup, drive, remove and trash; no second entry with the same title). Not built in this round: the
Back up page row and the "Stop using" warnings.

**Layers.** `FreeUpText` has every word. `FreeUpPages.of(ui)` is a pure function from what the engine says to the blocks of a
page (so each state and each refusal is a plain test). `FreeUpController` holds the state (`StateFlow<FreeUpUi>`), takes the
buttons (`perform(FreeUpAction)`) and calls the engine; `FreeUpHost` keeps it in an activity-scoped `ViewModel`, so leaving the
screen, turning the phone or a second visit finds the same state and never cuts a move off. Compose only draws:
`FreeUpScreen`, `FreeUpChoices` (age, kinds, folders, the two Keep switches, the folder sheet and the no-match sheet),
`FreedScreen`, `FreeUpCard`. The journal stays the truth: every step ends by reading the engine again, a result seen in this
process is dropped when nothing of it is in Trash any more, and a new process rebuilds from `recover` and `summary`
(`recover(null)` at start-up is in `MediaActions`; the screen's own `recover(requests)` runs when it opens).

**What the code holds to** (guards in `FreeUpUiGuardTest`, controller and page tests):
- The only call that can move a photo is `engine.move`, inside `confirmMove`, which does nothing unless the confirm is up, no
  move runs and nothing is busy. `confirming` is set in one place (the Move button) and the dialog's Back and outside tap are
  Cancel. The dialog is the dot kit's (the one `AlertDialog` of the feature, the kit's import pinned), has two buttons and no tick
  box in any file (the folder sheet's boxes and the two Keep switches are the only ones, and are pinned as such). Every state change
  goes through `FreeUpController.change`, which drops `confirming` unless the Ready page with checked copies is the page in front,
  so a confirm that a check, a refusal or a result hid never comes back by itself. The guard counts every `.move(` (any receiver,
  split over lines, or none) in `ui/freeup/`: exactly one, the engine's, in `confirmMove`.
- No screen has a delete or write path of its own: no `.trash(`, `.restore(`, `deletePermanently`, `ContentResolver`,
  `MediaStore`, `createDeleteRequest`; `MediaActions` is used only to make the requests the engine is handed
  (`freeUpRequests()`), and `FreeUp.engine(` is reached from the host and the card only. The one pass-through is
  `ForwardingRequests` (round 2): the move is handed the shell's requests once and the activity can be made again in the middle of it,
  so each call looks up the requests the screen holds now; the guard allows exactly its two calls (`current().trash(items)`,
  `current().restore(items)`) and the engine's guard names it.
- Choose never wakes the drive: it reads the ledger and the library (`offer`), and asks the drive's root only on the Check tap,
  on Try again, or when the offer cannot be had. A drive that is not connected is said when Check is tapped. The card never asks.
- A second tap does nothing at every step (`busy`, `move != null`, the engine's own double-start guards). Back while moving asks
  the move to stop after its batch and keeps the screen until it ends: the system Back and the top bar's arrow are both
  `FreeUpController.back()`, and leaving the app (`ON_STOP`) asks the same stop.
- The words: what happens, what stays, how to undo (Trash 30 days, Put them back), what "only copy" means (on Choose, Ready, the
  confirm, Freed up); "Empty Trash to get the space now" and an Open Trash button, never an empty button of its own; no
  pre-ticked "I understand"; no people wording; the app's name only through `AppInfo.NAME`; "favorite" spelling.

**Choices made while building.**
- *Put back from the copy* (design 2.5, `FreeUpState.RESTORED`) is not built: the engine has no function for it, and the owner has
  not waived it. Until that is decided Freed up lists the items by drive and month, each row with the folder and name of its copy
  on the drive (only on that screen: never in a log, a notification or the card) and an "Open <drive>" action that opens the Drives
  browser at that folder, and it says what comes back and what does not (below, "Round 2 of the screens review").
- *A card in the phone versus a USB drive* cannot be told apart (only the volume id is known), so the card warning is a
  conditional line on Choose: "If <drive> is a memory card in this phone, the copy is lost with the phone."
- *Media management* is allowed, not required: Ready says how many system confirmations to expect (one per 200 items) and offers
  the system page; with it allowed the line says Android will not ask.
- *Folders* come from the backup's own list (`rememberBackedUpFolders`); "all" is `null` and a tick of every folder goes back to
  `null` (`FolderPicks`).
- *Back up now* and *Back up again* use `rememberStartBackup()` and `engine.backUpAgain()`; nothing here edits the backup files.

**Round 2 adaptations** (after the merge of the engine's round 2): the words for `COPY_JUST_WRITTEN` and `SHARES_A_COPY` (rows under
"Stays on this phone"), for `MoveResult.notOffered` and `landedEarlier` (lines on the Result; a late landing also offers Open
Trash and the Empty Trash line, and both count in "N of M" of a stopped move), the Moving line "Leave these photos as they are
until this is done", and the confirm's "Each one was checked against its copy on <drive>" (a past check, never a promise that
the copy is there now). The check starts with the same options the Choose page shows (`state.options`), which `move()` needs
saved. No second start-up `recover(requests)` anywhere in the screens: the one in `rememberMediaActions` is the only one, and the
screen's own `recover(requests)` runs once when it opens. *Not done, on purpose*: a notice before the start-up Restore dialog (shown
with media management off, only when an item's bytes changed in Trash). It would have to live in `actions/` (`rememberMediaActions`),
which this branch does not touch, and Android's dialog already names the app and the count; if one is wanted, it is a short plain
line there ("An item you moved to Trash changed since. Android asks to put it back.") shown once, before the request.

**Round 2 of the screens review** (27 Dec, after an Opus review of the screens: 1 P1, 12 P2, P3s). Each item, what was done:
- *P1, Freed up named the wrong drive.* `engine.freed()` returns the records of every target, and the screen passed the current
  drive's name for all of them. `FreedList.page` now groups by the record's own `target` and `stamp`: the current backup drive first,
  with its name; every other drive is "the drive they were backed up to" in its title, its only-copy line and its way back, and its own
  days of checking. A record carries no name for its drive (`FreeUpRecord` keeps `target`, `stamp`, `destPath`, `verifiedAt`,
  `freedAt`; `FreeUpDestination.name` is the current one only), so nothing else can be said of an old drive: **a `destName` on the
  record, written when its check passes, would let the screen name each drive** (a request for the engine side).
- *P2, "Go on", "Try again" and "Move N to Trash" on a result did nothing visible.* `askMove` now lets the result go (and `choosing`),
  so the Ready page builds the confirm through its one path. `confirming` is kept only while that page is in front
  (`FreeUpController.change`), so a confirm hidden by a check, a refusal, a result or copies that ran out does not come back later.
- *P2, recovery once per activity.* Every `open()` settles again (`recover(null)`, from MediaStore and the bytes, no request); the
  first one of the process also gives `recover` the requests for a Restore. While `summary.moving > 0` the page reads again every 4 s,
  at most 45 times, and not after the screen is left.
- *P2, "Go on" after a restart checked with the defaults.* On Ready "Go on" opens Choose (the choices are shown, then "Go on" there
  starts the check with them). Until the engine offers a getter for the saved `options.json`, this is the safe way; with one, Ready
  could continue straight away.
- *P2, a move that threw said "Nothing was moved."* It builds its result from the summary after the move (what is in Trash now that was
  not before, and what waits), says "Android has not answered yet", and a headline of "Waiting for Android" when nothing is in Trash
  yet; "Nothing new was moved." when only earlier requests landed.
- *P2, leaving mid-move.* The top bar's arrow is the same `FreeUpController.back()` as the system Back (stop after the batch, stay),
  and `ON_STOP` asks the stop too. Assumption not verified on a phone: Android's Trash dialog leaves this activity started (it is
  a dialog over it); if some Android shows it as a full activity, a big move stops after each batch and "Go on" continues it.
- *P2, "backed up very recently".* The row says: "backed up in the last day or since the phone last started. Restart the phone, or
  unplug <drive> and plug it in again while Free up space is open, then check again after a day."
- *P2, location access off was a dead end.* "Allow photo locations" asks for `ACCESS_MEDIA_LOCATION` at runtime and asks the engine
  again; when Android will not ask again the button becomes "Open settings". The same button is on a check or a move that lost the
  access.
- *P2, big moves without media management on Android 16.* Chunking above the 2,000-Uri cap is the engine's. The screens never claim
  "all": a move that ended `DONE` with `notMoved > 0` says "2,000 of 2,500 moved to Trash. 500 items stay on this phone, not moved yet"
  with a Move button for the rest, and "Put them back" says "Put back 120 of 200 items. The rest are still in Trash."
- *P2, TalkBack hears nothing when a move succeeds.* The Result headline is a polite live region (the notes are banners, which already
  are); the progress line is said at first sight, at each tenth, at the end and otherwise at most every 6 s (`ProgressSpeech`). Not
  heard on a screen reader (none on the emulator).
- *P2, README and the Play text said the app never deletes anything.* README.md (the Back up line and the FAQ) and
  docs/play/PERMISSIONS.md (the usage text and Script F) now say the backup never deletes, and that Free up space is a separate step the
  user starts, that moves only photos whose copy was read back and matched, to Trash first, with 30 days. `BackupEntry` (its two
  lines) is left for the cloud merge. For a cloud destination: `FreeUpRefusal` has **no cloud value** (`FreeUpRules` returns
  `NO_DESTINATION` when `treeUri` is null), so a screen cannot say it; its words are ready, "Free up space works with a drive backup
  for now", for when the engine adds `FreeUpRefusal.CLOUD_DESTINATION`. Meanwhile the `NO_DESTINATION` line no longer says "Back up
  first", which a bucket user would have read as false: "Back up to a USB drive or a memory card first. Free up space removes only photos
  with a checked copy on one."
- *P2, put back from the copy.* Not built (the engine has no call). Each Freed up row shows the folder and name of its copy
  (`FreeUpText.freedCopyAt`, on that screen only) and "Open <drive>", which opens the Drives browser at that folder:
  `DriveLocation.inside(tree, folder)` writes the folder's document ids for the system's storage provider and falls back to the
  drive's root for any other provider; the entry carries the tree and folder in its nav entry's saved state and uses them once. If the
  drive is not in "Drives and folders" it is added first (read access, the tree the backup already holds; nothing on it changes),
  because the browser ends a visit to a folder that is not in that list. What the screen says about getting a photo back: still in
  Trash, "Put them back" or Restore in Trash; already emptied, copy it from the drive with "Copy to phone". What "Copy to phone"
  does and does not bring back, read from `DriveCopier`/`LibraryCopies.insertFrom` and not driven on a device: the bytes are copied
  as they are (the picture and the date and place inside the file are the same, which the check proved by hash); the file lands as
  a new item in `Pictures/<name of the folder it is copied from>/` (videos fall back to `Movies/`); a file with the same name and size
  already there is skipped; **not restored**: the old folder (DCIM/Camera), its albums, tags, favorite mark, memory-cover use and any
  date set in Photos (all keyed by the old item), and its modified date is the copy's. Not verified: what date the library shows for
  the new item.
- *P3.* The move's requests are looked up at each call (`ForwardingRequests`) and handed over while the screen composes, before its
  first read. Words: "check them again before moving", "about 49 times in all", the plurals for one (kept rows, left lines, a no),
  a blank drive name at the start of a sentence, a year in "checked between" days, "noticed gone on" for the freed date (the record's
  `freedAt` is when recovery saw the row gone, not when Trash was emptied), the stopped count (a late landing counts in both numbers),
  the busy line (another window), a resumed check ("Android paused the check. It starts again by itself.", not "if a backup is
  running"), "Checking moves nothing." on Choose, and what the confirm says of favorites and private folders: from what the check was
  started with in this process, or after a restart "Favorites and photos in private folders are moved too if you chose to check them."
  (**a count of verified favorites and private items on `FreeUpSummary` would let it say what is true after a restart**).
  Layout: the confirm scrolls, names wrap, a disabled banner action looks disabled (`BannerAction.disabled`), the Cleanup card is
  also there when the analysis failed, leads when there is nothing to clean up and reads its line once for the screen, the card and
  Freed up open once (`launchSingleTop`), and the check's two notifications open Free up space (`AppLaunch.intent(context, route)`,
  one route allowed). Guards: every `.move(` is counted, tick boxes and the kit's dialog are pinned in every file, the harness
  permission (`android:permission="android.permission.DUMP"`) is pinned, no name is cut short, every way to the screens opens it
  once. *Not changed*: "Put them back" is shown while the summary has something in Trash (`s.inTrash > 0`) and the move moved
  something; a count of this move's items still in Trash would make it exact, and the engine has none.

**Tests** (`app/src/test/kotlin/com/markfoundry/gallery/ui/freeup/`, 141): `FreeUpTextTest` (22, every sentence and plural),
`FreeUpPagesTest` (51, every step, refusal and failure state), `FreeUpControllerTest` (50, on `FakeFreeUpEngine` which records
every call), `FreeUpFoldersTest` (5), `FreedListTest` (5), `FreeUpUiGuardTest` (8), plus the new routes in `RouteTest`.
**Mutation pass** (`tools/freeup/mutate_ui.py`, 110 edits in the controller, pages, words, folders, freed list, guards and the
route, same method as `mutate.py`): the first pass (94 edits) left 11 loose (an old stop stopping the next move, the move's starting
total, `Done` not closing the confirm, the Move button live while busy, Put back after a move that moved nothing, the "always
stay" line, the Back up now button when only Trash is left, "albums" in that line, a redundant condition on the still-moving
note, and two equivalent ones); each got a test or a simplification and was killed on the second pass. The emulator walk then found
three things the tests did not (a duplicate Freed up button, a waiting note and a user's own "no" shown as warnings); each got a
test and a mutation (P31 to P33). Round 2 added P34 and X21 to X27; the review of this work added C32 (the check starts with the options the page shows), X28, X29, F8 and F9 (Freed up says the day their copies were checked, never that the copy is there now). Still alive, by reading: C9 (`requestStop` with no move sets a
flag that `confirmMove` resets before the next move), P8 (`MoveEnd.DONE` in `canMoveAgain` is never asked, the DONE ending has no
line), and C2 (`move != null` inside the confirm: the confirm cannot be up while a move runs; the guard test pins the line).

**Debug harness** (`src/debug` only, never in release; the release manifest has no entry for it): `FreeUpHarnessActivity --es probe
screens --es scenario <name> [--es then check,ask,confirm,stop,choose,tryagain,show]` draws the real screens over `ScenarioEngine`,
which answers a named scenario and never opens MediaStore, a drive or a backup file; its scenario names are in the activity's
header. A guard test checks that neither file is in `src/main` and that the manifest entry is the debug one.

**Seen on the emulator** (API 35, `stax_test`, the debug build): the harness walked 42 scenarios in light and dark at normal and 1.3x font
scale (168 screenshots, later re-shot for the states that changed). I looked at about 65 of them as contact sheets (every state in light at
normal scale, the key states in dark and at 1.3x); the rest were only checked by a script that flags a blank or splash frame, and the
images were deleted afterwards. What those showed: every state of design 2.4 and every refusal reads in plain words with its buttons on
the screen at 1.3x (nothing clipped, banner actions wrap under the text, the dialog grows); the confirm has both ways out and no tick
box; Back while moving stops after the batch and keeps the screen ("Stopping after this batch."); the folder sheet ticks a folder off and
the row says "2 of 3 backed-up folders"; the switch and segmented rows are one checkable node each in the accessibility tree; in a
right-to-left locale (Arabic app locale, English words) the back arrow, banner icons, buttons and dialog mirror with nothing overlapping.
Tap targets were measured on Choose only (every clickable node at least 126 px, 48 dp); elsewhere `TouchTargetLintTest` is what holds.
The real app was also launched once with the real engine: Library, Cleanup, the Free up space card, the screen (no destination: "Back up
first"), its Back up photos button to the Back up page. The walk found and I fixed a duplicate Freed up button, warnings for waits and
for the user's own no or Stop, and two harness scenarios that did not reach the screen they name. Not seen: TalkBack speaking (the tree
was read, not heard), a real drive, a card, a Samsung phone, Android 16, the paused line of a running check (the harness has no scan
policy), and the card with a drive set up (in the real app there is none). The Back up page still says Photos "never deletes anything
from this phone"; that page is not in this round and now contradicts this feature.
