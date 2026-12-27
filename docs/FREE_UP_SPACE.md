# Free up space (drive backup)

Written 27 Dec 2026, branch `feat/freeup` (off `main` 8d8d5957). Free up space removes the phone's copy of a photo or video
once a checked copy exists on the backup drive (a USB drive, a memory card or a folder the drive backup writes to). It is
built for the **drive backup only**: nothing here reads a bucket, and the cloud part waits for the cloud branch (design 5.2).
Paths are under `app/src/main/kotlin/com/markfoundry/gallery/` unless they start with `docs/` or `app/`.

**Status.** The engine and the phone's side are in `freeup/`, with JVM unit tests on fakes, guard tests and a mutation pass
(section 9). The screens are in `ui/freeup/` on branch `feat/freeup-ui` (section 12): the Free up space flow, Freed up, the
Cleanup card, the routes `freeup` and `freed` and the Settings search words. The Back up page row and the "Stop using"
warnings are not in this round. Three unknowns were measured on the emulator (section 10). None of it has run against a real
drive, a memory card or a Samsung phone (section 11).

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
`BackupConfig.folderOnThisPhone` or `TreeIds.isPhoneStorage`); it is a tree of Android's own storage provider, so its volume
is known (`UNKNOWN_STORAGE` otherwise: any other provider is refused, since "same volume" cannot be told); photo access
(`NO_PHOTO_ACCESS`); `ACCESS_MEDIA_LOCATION` (`LOCATION_ACCESS_OFF`: a hard gate, as `ReplaceEngine` has); the grant
(`NO_GRANT`, `SafGrants.canWrite`); no Vault import open and no photo waiting in the Vault's inbox (`VAULT_IMPORT_OPEN`); no
backup running (`BACKUP_RUNNING`); the drive's root answers (`NOT_CONNECTED`, asked once, never listed). `offer` uses the
same list without the last step, so the Choose numbers never wake the drive.

### 2.2 The destination's identity (`FreeUpDestination`)

`target` is the backup's own target id (`saf:<tree Uri>`), `stamp` is `vol:<volume id>` from the tree (a card formatted
again gets a new serial and so a new stamp). Every check is stored with both; a check under another target or stamp is
dropped before any move (`MoveEnd.DESTINATION_CHANGED`).

### 2.3 What is offered (`FreeUpRules.offer`, `KeptReason`)

Offered when all hold, each failure counted under its first reason:
its kind and folder are chosen (`NOT_CHOSEN`); taken **and** added more than the age ago (`RECENT`; a date that is not known
is not old); not modified in the last 24 hours (`CHANGED_TODAY`); the ledger has a row for it at the current destination
with its current size and modified time, through `BackupSelection.sources` and its `key#id` rule (`NOT_BACKED_UP_AS_NOW`);
not a favourite unless included (`FAVOURITE`); not in a private folder unless included (`PRIVATE_FOLDER`); no id-keyed data
(`ID_DATA`: a date set in Photos, a virtual album, a memory cover, a tag; a store that cannot be read keeps everything); not
in another write's way (`IN_USE`: a kept original for Undo, a pending turn, a JPG to HEIC run that has not ended); not a
recovery leftover (`RECOVERY_COPY`: `_original`, `_earlier`, `_unfinished`); not offered to the Vault (`VAULT`); not on the
destination's volume (`SAME_VOLUME`; a blank volume counts as the same); not in a step of its own (`IN_PROGRESS`).
Groups go whole: a still and its clip, a RAW and its JPEG (folder and name before the extension) and a Pixel burst (its
token) are one group, and one member kept keeps the others (`PARTNER_KEPT`).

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

No cache drop: `posix_fadvise` is not public API on Android, so the copy may be read from the page cache (section 11).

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
"changed while moved"; `MOVING` not in Trash waits two minutes from the process start (a dialog may still be answered),
then is `VERIFIED` again; `MOVING` whose row is gone is `LEFT`; `IN_TRASH` gone is `FREED`, back in the library is
`PUT_BACK`; a MediaStore that does not answer changes nothing. A kill with the dialog up leaves the batch `MOVING` on disk
before the request is out (tested by reading the journal from the request itself).

## 5. The move to Trash (`FreeUpMover`, `FreeUpGate`), from the screen

Batches of at most 200, groups whole, oldest first:
1. the quick look: each copy listed again with the checked size (`CopyReader.look`, strict as in 2.4);
2. `FreeUpGate`, under the photos' locks (`PhotoWriteLocks.tryWithLocks`, an item another write holds is "in use" and the gate
   never waits for it): each row read again (in the library, same size, `DATE_MODIFIED` and `GENERATION_MODIFIED`) and the
   whole file hashed again; it must be the checked bytes; a group with one member out stays whole on the phone;
3. `MOVING` written, the request sent through `MediaActions.trash` (its `Job`), waited for with `TrashWait` (two minutes, or
   three seconds after an answer); the locks go when the wait ends;
4. settled from MediaStore, never from the answer: in Trash and its bytes in Trash are the checked ones: `IN_TRASH`;
   changed: `LEFT` and taken out of Trash; still in the library after an answer: declined (`VERIFIED` again); no answer: stays
   `MOVING` for recovery; a request Android could not show: `COULD_NOT_ASK` at once. A group with a member that did not
   land is put back whole.

The check after the move reads the trashed item's original bytes; when they cannot be read it compares the row's size and
`DATE_MODIFIED` with those taken just before the request (not `GENERATION_MODIFIED`: trashing changes it, section 10).
A batch that does not end `DONE` ends the move. `MoveResult` counts only what MediaStore holds afterwards: `moved`,
`movedBytes`, `trashEndsSec` (the earliest date Android empties them), what was not moved and why, and the move's `batch`
for Put them back. `freeup/` never calls a delete, never writes `IS_TRASHED` and never sends a delete request.

The Trash screen's Empty trash and Delete permanently confirms gain one line when items Free up space moved are among them
("N of these were freed up. Their only copy is on <drive>."), and a single delete always asks then. Only `IN_TRASH` items
count; `LEFT` items never do.

## 6. The check worker (`FreeUpWorker`, `FreeUpScheduler`)

A `CoroutineWorker`, unique work `free-up-check` (KEEP), a `dataSync` foreground service with notification 4126 (channel
`free_up`, counts only, Stop) and 4127 when a check ends away from the screen ("41 GB checked. Open <app> to finish", the name from `AppInfo.NAME`). Paced and paused as the backup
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
- **No page-cache drop**: `Os.posix_fadvise` is not in the public SDK.
- **The Vault's inbox holds the feature** while it has photos (it has no per-item view).
- **Groups are repaired by the mover only**: a group that landed half is put back whole in the same move; recovery settles
  each item on its own (it never sends a Trash request).
- **Partial photo access** (Android 14): items the app cannot see look gone to MediaStore queries; that only ever makes a
  record `LEFT` or `FREED` (history), never sends a request.

## 8. For the screens (`FreeUpEngine`, `FreeUp.engine(context)`)

`refusal()`, `offer(options)` (the Choose numbers and the kept counts), `startCheck(options)`, `stopCheck()`, `checkState()`
(a Flow), `summary()` (Ready, Result and card numbers), `move(requests, stop, progress)` (`MediaActions.freeUpRequests()`
makes the `TrashRequests`), `putBack(requests, batch)`, `recover(requests)`, `noMatches()` (Show them), `backUpAgain()`,
`freed()` (the Freed up list), `trashNote(ids)`. Every suspend function moves off the main thread itself. Limits in
`FreeUpLimits`, choices in `FreeUpOptions`, words for notices in `FreeUpNotices`, the Trash line in `FreeUpTrashText`.

## 9. Tests

JVM tests in `app/src/test/kotlin/com/markfoundry/gallery/freeup/` (105) on fakes (`FreeUpFixtures.kt`: a library with real
bytes, hooks at named moments, a redacted view without location access; requests that Allow, Deny, give no answer, cannot
be shown, say yes but move nothing, or move with no answer seen; a drive over `FakeDocumentProvider`), plus
`PhotoWriteLocksTest`, `NotificationIdsTest` and `DateConsumersTest` for the shared files.

| Way to lose photos (design 8.1) | Test that pins it |
|---|---|
| 3 redacted against redacted | `FreeUpCheckerTest.aCopyMadeWithoutLocationAccessDoesNotMatchTheOriginal`, `withoutLocationAccessTheCheckDoesNotStart`; `BracketedReadTest.locationAccessTakenBackEndsTheReadInsteadOfARedactedOne`; `FreeUpGuardsTest.theOriginalsAreTheOnlyBytesTheLocalSideReads`; `FreeUpMoverTest.locationAccessTakenBackAtTheGateSendsNothing` |
| 4 trusting the ledger, a listing or a size | `FreeUpCheckerTest.aCopyThatDiffersByOneByteIsKept`, `missingCutShortOtherSizeAFolderOrAFailedListingNeverVerify`, `aDriveThatGivesNoSizesIsDecidedByTheFullRead`, `aPhotoChangedSinceTheBackupIsNotBackedUpAsItIsNow`; `DriveCopyReaderTest` (fresh listing, failed listing never there, no unknown size believed) |
| 5 the photo changes before the move | `FreeUpMoverTest.aFileEditedBetweenTheCheckAndTheMoveIsKeptEvenWhenTheRowDoesNotShowIt`, `aFileEditedWhileTheDialogIsUpIsPutBack`, `whileItsRequestIsUpAPhotoIsHeldAgainstOtherWrites`; `FreeUpCheckerTest.aPhotoEditedWhileItsCopyWasReadIsKept` |
| 6 the copy on the same storage | `FreeUpRulesTest.aDestinationOnThisPhoneOrOfAnotherProviderIsRefused`, `aPhotoOnTheDestinationsCardOrOfAnUnknownVolumeStays`, `sameVolumeMatchesMediaStoreNamesToTreeIds`; `FreeUpCheckerTest.aPhotoOnTheDestinationsVolumeIsKeptAtTheRead` |
| 7 items it did not move | `FreeUpMoverTest.anItemSomethingElseTrashedIsLeftAndNeverCountedAsOurs`; `FreeUpCountsTest.theTrashNoteCountsOnlyWhatFreeUpSpaceMovedThere`; `FreeUpGuardsTest.itNeverDeletesOrWritesMediaStoreOrTheDrive` |
| 8 a kill or a lost answer | `FreeUpRecoveryTest` (every kill point, `aJournalCutAnywhereInAMoveIsSettledRight`); `FreeUpStoreTest.aJournalCutAtAnyByteReadsAsTheLinesBeforeItAndTakesTheNextLine`; `FreeUpMoverTest.aKillWhileTheDialogIsUpFindsTheBatchMovingOnDisk`, `noAnswerLeavesTheBatchMovingAfterTheWaitAndRecoverySettlesALateAllow`, `aDialogThatSaysYesButMovedNothingMovedNothing`, `itemsThatMovedWithNoAnswerSeenAreCountedFromMediaStore`; `FreeUpCheckerTest.aKillMidCheckLeavesCheckingWhichRecoveryMakesACandidate` |
| 9 the destination changes | `FreeUpMoverTest.aDestinationChangedBetweenTheCheckAndTheMoveMovesNothing`, `aCopyGoneFromTheDriveOrADriveUnpluggedMovesNothingOfIt`; `FreeUpRulesTest.aCheckIsValidADayAtTheDestinationAndStampItWasMadeAt`; `FreeUpCheckerTest.aDriveThatVanishesMidCheckEndsItAndTheItemItWasOnIsACandidateAgain` |
| 10 Android empties Trash on its own | `FreeUpCountsTest.onlyWhatCanReallyMoveCountsAsCheckedAndTrashEndsAtTheEarliest` (the date the card shows) |
| 11 a read from the cache | not testable on a JVM (section 11) |
| 12 half a pair | `FreeUpRulesTest.aPairIsAllOrNoneAndHalfEligibleKeepsBoth`, `aBurstIsOneGroupAndAPartnerNotBackedUpKeepsIt`, `batchesAreNeverOverTwoHundredAndKeepGroupsWhole`; `FreeUpMoverTest.aPairGoesWholeOrNotAtAll`, `aPairThatLandsHalfIsPutBackWhole` |
| 13 data only the app has | `FreeUpRulesTest.aFavouriteStaysUnlessIncluded`, `aPrivateFolderStaysEvenWhileRevealedUnlessIncluded`, `idKeyedDataAlwaysStaysAndAStoreThatCannotBeReadKeepsEverything`, `inUseRecoveryCopiesAndTheVaultStay` |
| 14 too many Uris, the wrong batch | `FreeUpMoverTest.neverMoreThanTwoHundredInOneRequestAndADenyOnTheThirdLeavesExactlyFourHundred`; `FreeUpRulesTest.batchesAreNeverOverTwoHundredAndKeepGroupsWhole` |
| 15 ids given again | the bytes decide at the gate and after the move (rows 4 and 5) |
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

## 10. Measured on the emulator

27 Dec 2026, 16:31 to 16:37 IST, emulator-5556 (AVD `stax_test`, Android 15, API 35, MediaProvider module 35), debug build
with `FreeUpHarnessActivity` (`app/src/debug/`, DUMP-protected, logcat tag `FreeUpHarness`, probes listed in its header). Procedure: `emu-lock.sh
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

## 11. Not verified

- A real USB drive and a memory card: the check reads the medium and not the page cache (no `posix_fadvise` in the SDK, so
  a copy written in the last few minutes may be read back from memory; the 30-day age makes this rare), a drive pulled
  mid-read, exFAT and FAT32 limits, a 4 GiB video.
- A card's `VOLUME_NAME` and its tree's volume id match on a real phone (the same-volume rule).
- Samsung One UI: media management silences the requests, its Recycle bin is Android's Trash, the 30-day expiry.
- Android 16: the 2,000-Uri cap, the job quota beside the foreground service; Android 15 on a phone: the 6-hour `dataSync`
  budget shared with the backup.
- A real kill (battery, reboot) between Allow and the row update; the time 200 re-fingerprints take on a phone (their locks
  are held that long).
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
  Cancel. The dialog is the dot kit's, has two buttons and no tick box.
- No screen has a delete or write path of its own: no `.trash(`, `.restore(`, `deletePermanently`, `ContentResolver`,
  `MediaStore`, `createDeleteRequest`; `MediaActions` is used only to make the requests the engine is handed
  (`freeUpRequests()`), and `FreeUp.engine(` is reached from the host and the card only.
- Choose never wakes the drive: it reads the ledger and the library (`offer`), and asks the drive's root only on the Check tap,
  on Try again, or when the offer cannot be had. A drive that is not connected is said when Check is tapped. The card never asks.
- A second tap does nothing at every step (`busy`, `move != null`, the engine's own double-start guards). Back while moving asks
  the move to stop after its batch and keeps the screen until it ends.
- The words: what happens, what stays, how to undo (Trash 30 days, Put them back), what "only copy" means (on Choose, Ready, the
  confirm, Freed up); "Empty Trash to get the space now" and an Open Trash button, never an empty button of its own; no
  pre-ticked "I understand"; no people wording; the app's name only through `AppInfo.NAME`; "favorite" spelling.

**Choices made while building.**
- *Put back from the copy* (design 2.5, `FreeUpState.RESTORED`) is not built: the engine has no function for it. Freed up lists
  the items by month with a line on how to copy one back by hand (open the drive on a computer, or add it in Drives and folders).
- *A card in the phone versus a USB drive* cannot be told apart (only the volume id is known), so the card warning is a
  conditional line on Choose: "If <drive> is a memory card in this phone, the copy is lost with the phone."
- *Media management* is allowed, not required: Ready says how many system confirmations to expect (one per 200 items) and offers
  the system page; with it allowed the line says Android will not ask.
- *Folders* come from the backup's own list (`rememberBackedUpFolders`); "all" is `null` and a tick of every folder goes back to
  `null` (`FolderPicks`).
- *Back up now* and *Back up again* use `rememberStartBackup()` and `engine.backUpAgain()`; nothing here edits the backup files.

**Tests** (`app/src/test/kotlin/com/markfoundry/gallery/ui/freeup/`, 137): `FreeUpTextTest` (22, every sentence and plural),
`FreeUpPagesTest` (48, every step, refusal and failure state), `FreeUpControllerTest` (50, on `FakeFreeUpEngine` which records
every call), `FreeUpFoldersTest` (5), `FreedListTest` (4), `FreeUpUiGuardTest` (8), plus the new routes in `RouteTest`.
**Mutation pass** (`tools/freeup/mutate_ui.py`, 94 edits in the controller, pages, words, folders, freed list, guards and the
route, same method as `mutate.py`): the first pass left 11 loose (an old stop stopping the next move, the move's starting
total, `Done` not closing the confirm, the Move button live while busy, Put back after a move that moved nothing, the "always
stay" line, the Back up now button when only Trash is left, "albums" in that line, a redundant condition on the still-moving
note, and two equivalent ones); each got a test or a simplification and was killed on the second pass. Still alive, by
reading: C9 (`requestStop` with no move sets a flag that `confirmMove` resets before the next move), P8 (`MoveEnd.DONE` in
`canMoveAgain` is never asked, the DONE ending has no line), and C2 (`move != null` inside the confirm: the confirm cannot be
up while a move runs; the guard test pins the line).

**Debug harness** (`src/debug` only, never in release): `FreeUpHarnessActivity --es probe screens --es scenario <name> [--es then
check,ask,confirm,stop,choose,tryagain,show]` draws the real screens over `ScenarioEngine`, which answers a named scenario and
never opens MediaStore, a drive or a backup file; its scenario names are in the activity's header. A guard test checks that
neither file is in `src/main` and that the manifest entry is the debug one.

**Seen on the emulator** (API 35, `stax_test`, the debug build, normal and 1.3x font scale, light and dark): EMULATOR

