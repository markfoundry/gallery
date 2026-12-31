# Free up space (drive backup)

Written 27 Dec 2026, branch `feat/freeup` (off `main` 8d8d5957). Free up space removes the phone's copy of a photo or video
once a checked copy exists on the backup drive (a USB drive, a memory card or a folder the drive backup writes to). It is
built for the drive backup first; since 30 Dec (branch `feat/free-up-bucket`) a bucket is a destination too: Free up space for the bucket (F1),
section 14 here and sealed-bucket/spec/CLOUD_DELETE.md section 11. Since 31 Dec a check of a bucket can be the opt-in Quick check
(section 16); the full read-back stays the default.
Paths are under `app/src/main/kotlin/com/markfoundry/gallery/` unless they start with `docs/` or `app/`.

**Status.** The engine and the phone's side are in `freeup/`, with JVM unit tests on fakes, guard tests and a mutation pass
(section 9). The screens are in `ui/freeup/` on branch `feat/freeup-ui` (section 13): the Free up space flow, Freed up, the
Cleanup card, the Back up page row (for a drive backup, and since F1 a bucket: section 14), the routes `freeup` and `freed` and the Settings search words. The
"Stop using" warnings are not built. Three unknowns were measured on the emulator (section 10). None of it has run against a real
drive, a memory card or a Samsung phone (section 11). Round 2 (27 Dec, after the review: 1 P1, 8 P2, 12 P3) is in sections 2 to
9 and listed with its interface changes in section 8.1; round 3 (27 Dec, after the second review: 1 P1, 6 P2 and P3s) likewise, its
interface changes in section 8.2; round 4 (27 Dec, after the third review: 1 P2, 7 P3) likewise, its additions in section 8.3;
round 5 (27 Dec, after the fourth review: 2 P2, 10 P3) likewise, its additions in section 8.4 and what is left in section 12; round
6 (27 Dec, after the fifth review: 1 P2, 8 P3), its additions in section 8.5; round 7, the last (27 Dec, after the sixth review: 1 P2,
7 P3), its changes in section 8.6. The screens' own round 6 (28 Dec, after the review of b0e930fd: 6 P2 and P3s) and the merge of that
last engine round are in section 13.

## 1. Owner decisions this is built to

- **Trash first, always.** Free up space moves items to Trash and stops there. It has no "Empty them from Trash now": the
  owner's rule of 24 Dec stands (permanent delete only from the Trash screen, with a confirm). The result tells the screen
  what was moved and when Android empties it; the screen says "To get the space now, delete them in Trash. Emptying Trash also deletes anything else in it." and opens the Trash screen.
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
its size a moment before the request. (The one exception is opt-in, for a cloud backup only: the Quick check of section 16, which takes
the cloud's word for a copy its own upload recorded and reads a few back.) Ledger rows, listings and sizes choose what to check; they never prove anything. A
doubt of any kind (an error, a timeout, a missing size, an answer that is not known) keeps the photo.

### 2.1 Before anything starts (`FreeUpEngine.refusal`, `FreeUpRefusal`)

In this order (`FreeUpRules.refusalOf`, each step asked only when the ones before passed): a destination exists
(`NO_DESTINATION`); it is not on this phone's own storage (`ON_THIS_PHONE`: `BackupConfig.folderOnThisPhone`,
`TreeIds.isPhoneStorage`, or a tree root of `primary` or `home`, the phone's own storage and its Documents root); it is a tree
of Android's own storage provider with a root id, so its volume is known (`UNKNOWN_STORAGE` otherwise: any other provider, a
Downloads tree, a `raw:` or `msf:` id, a document Uri, a blank root); the tree is not inside `Android/` of its volume
(`IN_ANDROID_FOLDER`, any case: `Android/data` and `Android/media` go with the app they belong to); its root id is not the
primary volume's (`ON_THIS_PHONE`, from `FreeUpRules.volumeRefusal`); photo access (`NO_PHOTO_ACCESS`);
`ACCESS_MEDIA_LOCATION` (`LOCATION_ACCESS_OFF`: a hard gate, as `ReplaceEngine` has); the grant (`NO_GRANT`,
`SafGrants.canWrite`); no Vault import open and no photo waiting in the Vault's inbox (`VAULT_IMPORT_OPEN`); no backup running
(`BACKUP_RUNNING`); then the volume is one Android lists (`StorageManager.storageVolumes`) and mounted now, read-write or
read-only (`NOT_CONNECTED` otherwise, and when the list could not be read at all); last the drive's root answers
(`NOT_CONNECTED`, asked once, never listed). So `NOT_CONNECTED` comes after `BACKUP_RUNNING`. `offer` uses the same list
without the last step and without `NOT_CONNECTED`, so the Choose numbers never wake the drive. A tree from ChromeOS's My files
(or a drive plugged into a Chromebook) was not seen: refused as `UNKNOWN_STORAGE` if it is not Android's own provider, not
verified (section 11). A backup to a bucket (no tree, a cloud target) has its own rules (section 14): without the repository's
stamp the phone reads for it, it is `CLOUD_DESTINATION` (a bucket whose saved settings or key cannot be used now), never
`NO_DESTINATION`. As asked here before it was built, F1 verifies the object each row names (its head read now and a `HEAD` of the
exact length) whatever made the row, since a row of a file the bucket held already names another file's object (CLOUD_BACKUP.md
13.14, DEDUP.md section 4), and compares the file's SHA-256 with the `h256` of that object's live index entry. The tree shapes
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
the drive was seen unplugged (`away.json`, `FreeUpRules.settledBefore`). An unplug is noted only when a refusal or the mover
finds the volume not mounted **and** Android's volume list answered with the phone's own storage in it (`unplugSeen`: a list
that could not be read, or one without the primary volume, notes nothing), at most once a minute in a boot. The note keeps the
boot count (`Settings.Global.BOOT_COUNT`) and counts only in the boot it was made in and only when it is not dated after now
(a wall clock set back or ahead in between); a phone that gives no boot count counts only its start. Else `COPY_JUST_WRITTEN`; the screens say "Unplug the drive and plug it in again, or restart the phone, then check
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
Records also keep `destName`, the drive's name as the backup showed it at the check, for the Freed up list after a drive
change (`""` for records from before; shown, never logged). Beside the store: `options.json` (the choices of the last check,
which the move uses again, and `savedOptions()` gives the screens) and `away.json` (2.4). In
`options.json` a missing or unknown age, kinds, favourites or private field makes the whole file unreadable (nothing moves,
never the defaults); `folders` is written only when the check chose some, so a file without it reads as every folder, as that
check chose. `saveOptions` (round 4) makes a marker, `options.saving`, first, then writes the new choices through a temporary
file renamed over the old ones, and takes the marker away last. While the marker is there (a write that failed, a kill in
between, after a restart too) no choices are believed and a move moves nothing, never by an earlier check's choices; a failed
save is also not believed for the rest of the process. A folder that cannot be written at all keeps the old file and gets no
marker (and a journal that is already there can still be appended to), so the worker starts a check only when the store keeps
exactly that check's choices (`FreeUpRules.choicesEnd`: none kept ends it `NO_ROOM`, others kept `STOPPED`): the old choices
only ever meet the old check's records, after a restart too. The next `startCheck` tries again.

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
the bytes; it never sends a Trash request. It reads the rows of the records that can still change only (`MOVING`, `IN_TRASH`,
`EMPTYING`, `VERIFIED` asked for once, and `LEFT` changed while moved), in one query. `MOVING` in Trash is checked there (below)
and becomes `IN_TRASH`, or `LEFT` with "changed while moved"; `MOVING` not in Trash waits two minutes (a dialog may still be
answered), then is `VERIFIED` again with its `sentAt` and `batch` kept, unless its row is no longer the one checked (size,
`DATE_MODIFIED` or `GENERATION_MODIFIED` differ: edited while the dialog was up, or put back after it changed while that write
failed): then it is `NO_MATCH` / `PHOTO_CHANGED` with its request kept (round 7; it was `VERIFIED` with the old hash and counted
as checked for up to a day), and a late Allow that still trashes it is checked in Trash and put back like any other
(`FreeUpRecord.changedAfterAsking`); `MOVING` whose row is gone is `LEFT`; a MediaStore that does not answer changes nothing.

- **`IN_TRASH` is checked every time** against its row: it stays ours only while the row is in Trash with the checked size and
  `DATE_MODIFIED` (trashing changes neither, measurement 2) and, when one was kept, the same `DATE_EXPIRES` (a second trash
  sets a new one): `FreeUpRules.stillAsMoved`. Anything else in Trash (taken out, edited or not, and trashed again by this app,
  the Vault or another app) is `LEFT` / `PHOTO_CHANGED` for good: never counted, named or `FREED`. Gone is `FREED`, back in the
  library is `PUT_BACK`, out of view stays unknown (below). The delete confirm does the same check (5).
- **`LEFT` / changed while moved** (no checked copy) is checked too: back in the library is `PUT_BACK`; in Trash with another
  `DATE_EXPIRES` is `LEFT` / `ALREADY_IN_TRASH` (not ours to put back); deleted from Trash is `LEFT` / `GONE`, so it is not looked
  up again. A kill with the dialog up leaves the batch `MOVING` on disk
before the request is out (tested by reading the journal from the request itself).

- **A late Allow.** A `VERIFIED` (or `MOVING`) record with `sentAt > 0` (`askedOnce`: a request went out once) that is found in
  Trash is that request's Allow only when it was trashed from 5 seconds before the request was first stamped to 10 minutes
  after it was really out (`FreeUpRules.answers`, `FreeUpLimits.LATE_ALLOW_MS`, `TRASH_TIME_SLACK_MS`; the trash time is
  `DATE_EXPIRES` less 30 days, as measured on Android 15; no expiry date is never an answer). The request is stamped twice:
  `firstSentAt` and `sentAt` are written with `MOVING` before the request, and `sentAt` (and `SentTimes`) is taken again once
  the request is really out (round 4): the app's bulk-action lock can hold a request behind another action's dialogs (a Restore
  in turns waits up to 10 minutes a turn), and with media management 200 renames on a slow card can take more than 30 seconds
  before the request returns, so the first items may be trashed long before the second stamp. The first stamp is the lower
  bound and the second the start of the window (round 5; round 4 moved the lower bound to the second stamp and widened the
  slack to 30 s, which a slow card still beat). A first stamp of 0 (a record written before round 5) or after the second is not
  believed: the second alone counts. Then it runs the check after the move: same bytes is `IN_TRASH`, changed is `LEFT` /
  `CHANGED_WHILE_MOVED`, but only when **no other Trash request of this app went out since the request** (`FreeUpRules.noOtherTrashSince`,
  round 7): a Deny then the Vault a minute later trashes the very bytes inside the window. With one since, whose trash it is cannot be
  told, so it is never ours (but still read, below). **A trash outside the window** (Android's dialog can stay up past the two-minute wait and be answered later
  than 10 minutes) is taken as that request's late Allow only under the narrow rule (round 7, `FreeUpRules.mayBeLateAllow`, decided
  before anything is read): a checked hash is kept; it went to Trash from just before the request to `FreeUpLimits.LATE_CLAIM_MS` (24
  hours) after it; and no other Trash request of this app went out since the request (as in the window). Then its bytes there, read whole
  (`AfterMove.inTrash`), make it ours only when they are the checked ones: `IN_TRASH` with no look after yet (`lookedAfter` false, so a
  bucket's copy is looked at by the next session), counted, in Put them back by its move, and freed when Trash empties. **Not taken as
  ours is still read** (round 8): anything of ours in Trash from just before its request to a day after it (`FreeUpRules.mayBeOurTrash`)
  that the rules above do not claim (another Trash request since, a time that could not be read, the first run after an update) is read
  once, only to tell: the checked bytes, or bytes Trash will not let be read with the checked size and modified time, are `LEFT` /
  `ALREADY_IN_TRASH`; other bytes, bytes that change while read, other row values, or a record whose hash was dropped when its row changed
  after the request (not read: nothing can match it) are `LEFT` / **`CHANGED_THEN_TRASHED`**, with the trash's expiry date kept: Free up
  space may have moved it there after it changed, or another app did (a Deny, an edit, then any trash within the day looks the same).
  Never put back by itself (the trash may be the Vault's, and putting it back would undo the Vault), and in none of the put backs (the
  start's, Put them back by its move, the gone and not-looked ones); said instead, with the day Android deletes the first of them (round
  9: the settle that files them can come weeks after the trash, so never a fixed "30 days"): "2 photos may have been moved to Trash by
  Free up space or another app after they changed. Check Trash: Android deletes them by itself from 11 Jan."; within 3 days of that day
  (`FreeUpTrashText.SOON_MS`) "Android deletes them for good from 3 Jan. Check Trash now, and restore those you want to keep."; with no
  expiry date known, "Check Trash; they stay there for up to 30 days." It is said at the shell's start (in the put back's line when there
  is one: one line at a time; only by the start whose settle filed them, so a shell that could not show it then does not say it again), on
  every Free up page while they are in that trash (with the way to Trash, and no word of deleting there; `FreeUpSummary.changedThenTrashedEndsSec`),
  under a move's result (`MoveResult.changedThenTrashed`, not in "Left alone: already in Trash"), and in a permanent delete's confirm ("1
  of these may have been moved here by Free up space or another app after it changed: it has no checked copy."). Recovery
  watches them as it does the changed ones: taken out is `PUT_BACK`, trashed again is `ALREADY_IN_TRASH` (no longer said), deleted is
  `GONE`. Nothing known now (photo location access off, the row gone meanwhile) leaves the record as it is, as the window's own check
  does. Recovery and the gate (`landedEarlier`, `changedThenTrashed`) use the same rule. Earlier or later than that day it is something
  else's and is not read.
  The other features' requests are one durable time (`InAppTrash`, `no_backup/freeup/trash-requests.json`, no ids, no names): every
  `MediaActions.trash` (the Vault, JPG to HEIC, the library's Move to Trash) and `OriginalWrites.trashCopies` keep it on the IO thread
  before their writes or dialog (a permanent delete is no Trash request and keeps none); Free up space's own requests
  (`MediaActions.trashForFreeUp`, through `freeUpRequests`) do not, so its own second batch never rules out the first's late Allow, and
  nothing else calls them (`FreeUpGuardsTest.everyTrashOfTheAppButFreeUpSpacesOwnKeepsItsTime`). The time only goes forward (the later of
  the clock and the kept one). Anything unsure keeps now (round 8): a damaged file, or a write that never finished (its temporary file
  left), is written again at the next look as the later of now and any time still readable in either; a write that fails takes the old
  file away, so the next look, in this process or after a restart, keeps now instead of an older time; when even that write fails, nothing
  is claimed. With no time kept yet (a new install, or an update from a build that kept none, whose Vault may have trashed something an
  hour ago) the first look keeps now and gives it, so nothing asked before this build ran is ever claimed. Why not the dialog's own answer: the launcher drops the result code when no
  `MediaActions` holds it (`latest.value()` in `rememberMediaActions`), and a process killed with the dialog up gets no result at all, so
  a Deny then a kill then the Vault is exactly what a result code misses. **Why the rule (coordinator decision, 31 Dec, the broad byte
  claim of round 6 not accepted):** after a Deny the Vault trashes the very bytes that were checked; filed as ours, one tap of Put them
  back would bring a vaulted photo back to the library in the clear. With the rule, a photo the user did allow, whose copy is checked,
  can be missing from Freed up (bookkeeping only). The one case that was more than bookkeeping (round 7: an Allow of a photo that changed
  after its check, with another in-app Trash request since, filed `ALREADY_IN_TRASH` with no word) is `CHANGED_THEN_TRASHED` since round 8:
  still not put back, but said, and in a delete's note. A record whose row changed after its request (`NO_MATCH` / `PHOTO_CHANGED`, in
  recovery as at the gate) keeps no hash, so nothing after it is ever claimed by bytes. Known limits: another app's trash after a Deny
  leaves no time here, so the same bytes trashed by it within the window or the day are still taken as ours; a clock set back between
  our request and another feature's can make that one look older; a clock set ahead when another feature's request went out keeps that
  later time, so nothing asked before the clock catches up with it is claimed (it is still read, and said when it changed); a phone that
  cannot read Trash files a late Allow `LEFT` (with the checked size and modified time) or `CHANGED_THEN_TRASHED` (other row values).
  **One kept time, not a few** (round 8, owner-level P3 decided): any other in-app Trash request since ours rules out every later claim
  of that request, also when it went out after the photo was already in Trash, so a real late Allow of unchanged photos then ends
  `ALREADY_IN_TRASH` (bookkeeping: the photo is in Trash with its checked copy; a changed one is said). Keeping a few recent times and
  comparing each with the photo's trash time would claim those, but it trusts the clock between another feature's stamp and its own
  trash: a clock set back during that request's dialog makes its trash of the checked bytes look earlier than its stamp, so it would be
  claimed, and Put them back would undo the Vault. The one time fails closed there, so it stays. **Unverified assumption** (the
  rule's ordering): another feature's request stamped before ours whose dialog is answered after ours (its wait ended with the dialog
  still up, then ours went out) would have its trash taken as ours in the window. It assumes Android shows such dialogs one at a time
  and in order, and the app's bulk-action lock holds every request behind the one before (it does, up to that request's wait): not
  measured on a phone. The request's start is its first stamp, not its second: another feature's request between the two rules out
  its Allow (`FreeUpRecoveryTest.anotherTrashOfTheAppBetweenARequestsFirstStampAndItsSecondRulesOutItsAllow`). A re-check writes a fresh record (`sentAt` 0) and a check expires after 24 hours (dropped), so an Allow of
  a request older than that belongs to no record: that photo in Trash is not Free up space's. A phone whose Trash keeps items
  for another length than 30 days gets no late Allow at all (its trashes fall outside the window): they stay, in Trash or not,
  and are never counted as freed.
- **The two minutes** run on `SystemClock.elapsedRealtime`, never the wall clock (which can be set back or ahead), from the
  later of the process start and this process's own request (`SentTimes`, in memory: a request of a dead process is older
  than this process). `TrashWait` in the mover uses the same clock.
- **A row that is not there** is gone only when the port can tell: full photo access and the record's volume among
  `MediaStore.getExternalVolumeNames` (`LocalPort.absenceIsGone`). Else (partial access, a card taken out, a record without a
  volume) the record stays as it is and is counted (`RecoveryOutcome.notVisible`). The same holds in the mover's settle,
  restore and gate, and a wait ends when a row leaves the view.
- **A row without a size** is skipped (`LocalOriginals.rows`): that item is unknown and stays, the others are settled. In the
  delete confirm such an item makes the note unknown (round 5, `FreeUpCounts.trashNote`): a changed photo with no checked copy
  is never deleted for good without the line, whatever the confirm setting says.
- **At start**, `FreeUpService.recoverAtStart(offer)` (from `rememberMediaActions`, through `StartUp`) settles what a kill
  left and counts the photos that changed while they were moved and are still in their Trash (`FreeUpMover.changedInTrash`).
  When there are any, the shell first says why in its message bar, "A photo changed while Free up space moved it to Trash. It
  has no checked copy, so it is being put back." (or "N photos changed while Free up space moved them to Trash. They have no
  checked copy, so they are being put back.", `FreeUpTrashText.changedAtStart`), and 2.5 seconds later
  (`FreeUpLimits.START_LINE_MS`) sends the Restore request (`FreeUpService.putBackAtStart(scope, requests)`, which needs no
  destination: `NoDrive`); Android's dialog follows unless media management is on. It is used up once a process only when it
  ran (`StartUp.putBackOnce`, `FreeUpMover.putBackChangedAtStart`): its Restore request went out (no dialog of the process
  failed to open while it was sent; whatever the answer, and also when the screen closes while the dialog is up), or none is
  left in Trash. A start while a check or move holds the engine, with no message bar, whose put back found the engine held,
  could not read MediaStore (round 5: an unread Trash is not "none left") or could not show the request, or whose screen closed
  during the 2.5 seconds gives the offer back, and the next shell start in the process offers again. The settle can outlast the
  shell (Back, or a screen recreated for a locale or font change while it hashes a late answer): a shell whose scope is no
  longer active shows no line and launches nothing (`if (!startScope.isActive) return@recoverAtStart false`), and the put back
  is launched with `CoroutineStart.ATOMIC` (`StartUp.launchPutBack`), so a scope cancelled between the check and the launch
  still runs its body, which ends at once after the delay (`ensureActive`, round 6: a delay of 0 returns even when cancelled)
  and gives the offer back (round 5: with the default start the body never
  ran, the offer stayed taken, and every later start in the process offered nothing). The put back runs in the shell's scope,
  not the service's, because the request needs that screen to show Android's dialog. A declined dialog is not asked again in
  that process; the next process asks again. While Android's dialog is up
  the engine is held (`FreeUpRunning`, up to `TrashWait`), so a check or move started then ends `BUSY`.
- **The worker** that finds the engine held (`RecoveryOutcome.busy`) returns retry, never success; recovery takes the lock
  before it reads anything.

## 5. The move to Trash (`FreeUpMover`, `FreeUpGate`), from the screen

First the rules run again (`choice`) with the choices of the last check (`options.json`; when it is missing or cannot be
read whole nothing moves, `NOTHING_TO_MOVE`: the defaults could offer more than the check chose, such as every folder or a
younger age, and an earlier check's records could then move): only what they offer now moves, so an item checked on Monday and put in an
album, tagged or given a date on Tuesday stays (`MoveResult.notOffered`; it also counts what was deleted, changed, went out of
view or is in Trash already, since the rules read only the library). A group moves only with every member checked at the
size the group has in the library now (`groupSize`): a check that stopped between a still and its clip moves neither.
Batches of at most 200, groups whole, oldest first, each after the destination is asked again (`FreeUpService.current`:
`backup.json` and the mounted volumes; gone is `DESTINATION_GONE`, another one `DESTINATION_CHANGED`):
1. the quick look: each copy listed again with the checked size (`CopyReader.look`, strict as in 2.4);
2. `FreeUpGate`, under the photos' locks (`PhotoWriteLocks.tryWithLocks`, an item another write holds is "in use" and the gate
   never waits for it): each row read again (in the library, same size, `DATE_MODIFIED` and `GENERATION_MODIFIED`) and the
   whole file hashed again; it must be the checked bytes; a group with one member out stays whole on the phone. A record
   asked for once and found in Trash within the window (4, "a late Allow") is checked there, counted `landedEarlier`, and not
   asked again. That path is rare in a move from the screen: `move()` passes the rules' offer, and the rules read only the
   library, so a late Allow that landed before the move is not offered (`notOffered`) and is settled by recovery (the move's
   own start, or the next one). The gate sees one only when the Allow lands between the rules' read and the gate
   (`FreeUpMoverTest.withTheOfferedMapALateAllowIsLeftToRecoveryNotMovedAgain`);
3. `MOVING` written, the request sent through `MediaActions.trash` (its `Job`), waited for with `TrashWait` (two minutes, or
   three seconds after an answer); the locks go when the wait ends. The process's answer count is read after the job ends
   (round 5): the job can wait behind another action's dialogs on the app's bulk-action lock, and an answer to one of those
   must not end this wait. The job ends once Android's dialog is launched (a request of at most 2,000 never asks in turns),
   so this request's own answer always comes after. The count of requests that could not be shown is still read before: one
   that fails is counted inside the job (`MediaActions.request`);
4. settled from MediaStore, never from the answer: in Trash and its bytes in Trash are the checked ones: `IN_TRASH`;
   changed: `LEFT` and taken out of Trash (an `IN_TRASH` row gone by then was deleted from Trash: `FREED`, never `LEFT`); still in the library after an answer: declined (`VERIFIED` again, its `sentAt` and
   `batch` kept so an Allow that still comes is checked in Trash); no answer: stays
   `MOVING` for recovery; a request Android could not show: `COULD_NOT_ASK` at once. A group with a member that did not
   land is put back whole.

The check after the move reads the trashed item's original bytes (`LocalPort.openOriginal` ignores its `trashed` flag on the
phone: an id opens the same in Trash, measurement 2). When they cannot be read it compares the row's size and
`DATE_MODIFIED` with those taken just before the request (not `GENERATION_MODIFIED`: trashing changes it, section 10). That
fallback is weaker: another app that edits the photo while the dialog is up, keeps its size and saves within the same second
would not be seen (this app's own writes are held off by the locks). Measurement 2 says Android 15 reads Trash, so the
fallback is for phones that do not; the Moving screen must say "Leave these photos as they are until this is done".
**Taking out of Trash** (Put them back, a group that landed half, a photo that changed while moved, the start-up put back) goes
in requests of at most 200 (`FreeUpLimits.BATCH_SIZE`; Android 16 takes no more than 2,000 in one), groups whole
(`FreeUpRules.putBackChunks`), one after the other. The first request that does not bring all of its items back (declined, no
answer, not shown) stops it: the rest stay in Trash under their records. Put them back reads the move's rows first (round 4,
one query; a MediaStore that does not answer puts back nothing): only a photo still as it was moved (`stillAsMoved`) is sent;
one taken out by hand and trashed again (by the Vault, say) is `LEFT` / `PHOTO_CHANGED` and stays where it is, never pulled
back into the library in the clear; one already out of Trash is `PUT_BACK`; one deleted from Trash is `FREED`. `putBack`
returns `PutBackResult(back, total, stillInTrash, busy, gone)`, read from MediaStore, where back, still in Trash and `gone`
(deleted meanwhile, or not the photo moved any more) add up to the total; calling it again puts the rest back. A late Allow of a
photo changed since its check, found at the gate, is counted once, in `MoveResult.putBack`, not also in `changed`; one whose
Restore is declined (still in Trash with no checked copy) is counted in `changed` (round 5), at the gate and after a batch.
With a full disk (`FreeUpStoreFull`) Put them back goes on (round 5): putting back is the safe way, so a record that cannot be
written does not stop the request, its counts come from the records as settled, and the next settle files them again from
MediaStore. Put them back settles first (round 7, `FreeUpService.putBack`): what a full disk or a kill left `MOVING` is filed
from MediaStore, so a photo in Trash is under its record when it looks. The same holds for a batch's settle (round 6): a disk that fills while the dialog is up no longer ends the move
before a photo that changed while moved is taken out of Trash. The move then ends `NO_ROOM` with the batch's counts (moved,
put back), never `DONE`; its records stay `MOVING` on disk, which recovery settles again and a delete confirm treats as unknown
(Put them back settles them first). A disk that fills between batches (the next batch's first write) ends the move `NO_ROOM`
too, with what the batches before it moved and the move's id (round 7: it gave a bare `NO_ROOM`, "nothing was moved", with no
Open Trash and no Put them back though those photos were in Trash); the batch that could not be written and the rest are
counted as not moved. The Trash
screen's own Restore and Empty go through `ActionEngine`, which asks in turns of 2,000 (`ActionEngine.MAX_URIS`) for a Restore
or a permanent delete bigger than that (since 12-31 also for a Trash or Favourites change bigger than that, which Android 16
refuses as one request; the Vault asks for its originals in requests of at most 2,000 itself), counts what really changed
in the library after each answer, stops at the first turn that did
not all happen and says how far it got ("Restored 2,000 of 4,500 items", "Deleted ..."); up to 2,000 it is one request, as
before. A permanent delete in turns reads the Trash again before each turn (round 4), and a direct one (media management)
before each chunk of 50 (round 5; it read the Trash once at the start). The direct delete itself deletes a row only while it
is in the Trash (round 6, `LibraryPort.deleteIfTrashed`: `resolver.delete(uri, "is_trashed = 1", null)`), so a photo restored
between two deletes of one chunk is left out too; and what the direct writes could not delete (another app's photos) is read
against the Trash again just before it goes to the system dialog (round 6: it was sent after all the chunks with no read, so
one restored while they ran would have been deleted for good). A photo restored meanwhile is left out, and the end says how
many were deleted ("Deleted 119 of 120 items"); when some were left out and some still need the dialog, the dialog part is
asked in turns (one turn up to 2,000), each answer counted, and the end says "X of Y" after it (round 6; before, a turn that
followed a left-out one started as whole and said nothing). A Trash read of a delete asks MediaStore for the chunk's own ids
only, 500 a query, in the Trash only (`MATCH_ONLY`, round 6): it read the whole Trash once per chunk of 50, about 200 full reads
for 10,000 items, which could outlast the Trash screen's 60-second wait for the end. A Trash that cannot be read part way stops it
there with its reason: "Could not read the Trash, so it stopped: deleted 50 of 120 items." (`ActionUi.trashUnreadable(done,
total)`, `ActionText.trashUnreadableAfter`). The engine calls `onStopped` whenever it says "X of Y" itself (left out, a lost
Trash read, declined, Cancel), and the Trash screen then says no "Deleted N" of its own (round 5; that count came from the
first look). The screen reads that after the engine's job ends (`job?.join()`): during a long direct delete the list can
refresh before the engine's end. The viewer's Delete permanently (an item in the Trash) asks for the same check (round 7,
`onlyStillTrashed = true`); its Remove from library, for a photo whose file is gone, does not. Android's own delete dialog is
not conditional (section 12). A Trash request of more than 2,000 (the Vault's move) is still one request, not changed here.

A batch that does not end `DONE` ends the move. `MoveResult` counts only what MediaStore holds afterwards: `moved`,
`movedBytes`, `trashEndsSec` (the earliest date Android empties them), what was not moved and why, and the move's `batch`
for Put them back. `freeup/` never calls a delete, never writes `IS_TRASHED` and never sends a delete request.

Every permanent delete in Trash of an item Free up space moved asks first, with one more line (`DeleteNote`,
`FreeUpTrashText.confirmLine`): the Trash screen's Empty trash and Delete permanently, and the viewer's Delete permanently
(`ViewerScreen`), whatever the confirm setting says. The decision is `DeleteNote.ask`: the confirm shows when Free up space
moved any of them there, when its list or the Trash's rows could not be read (`FreeUpTrashText.UNKNOWN`: "Free up space could
not tell whether any of these were freed up."; round 4: a rows query that fails gives `FreeUpTrashNote.unknown`, never a count
of the records as they are; round 6: so does a record of them still `MOVING`, whose check after the move never ran), or when
the setting asks. The viewer's "Remove from library" (5.46) is
a permanent delete too, but it is offered only when the file itself is gone, so no bytes are left to lose and it has no line;
an `IN_TRASH` record of such an item becomes `FREED` once its row goes (other states keep theirs).

The confirm opens at once (`trashNote`: the store and one MediaStore query, never the drive), with the past check and, while
the drive is read, "Looking at Stick now."; the drive's line replaces it when `trashLook` ends (`DeleteNote.after`; a look that
fails gives the not-connected line). A tap while a note is made does nothing, and a sleeping drive never holds the confirm.
Both run off the main thread (`withContext(IO)` in the service) and `DeleteNote.of` turns any failure but a cancel into
`unknown`. The line states a past check, never that a copy is there now: "9,790 of these were freed up. They were checked
against their copies on Stick between 20 Dec 2026 and 27 Dec 2026." and then what the drive says now. When the drive is
mounted (`FreeUpService.current`) its listing is read (`CopyReader.look`, nothing read in full): "Just now Stick listed every
copy with the same size.", or how many were missing or of another size, or could not be looked at. Else: "Stick is not
connected or could not be read, so the copies were not looked at now." (for another drive: "The copies were not looked at
now."). For one photo (the viewer) it says "Free up space moved this here. It was checked against its copy on Stick on
20 Dec 2026." and "its copy", "the copy". Items it moved after they changed (`LEFT` / changed while moved, still in the trash it
saw) are counted too, and the confirm always shows for them: "M of these were moved here by Free up space after they changed:
they have no checked copy." (one photo: "It was moved here by Free up space after it changed: it has no checked copy."). The
dates come from the records' `verifiedAt` (a record with none dates nothing). This replaces the design's quick
look before emptying (1.6), which cannot exist here: Free up space has no Empty, and the Trash screen deletes without it, so
the confirm is the last look. Android's own empty after 30 days has none (design 7, accepted). Only `IN_TRASH` items whose
row is still the one moved count as freed (4, `stillAsMoved`); one that is not is made `LEFT` by the note itself. Other `LEFT`
items never count.

## 6. The check worker (`FreeUpWorker`, `FreeUpScheduler`)

A `CoroutineWorker`, unique work `free-up-check` (KEEP, or REPLACE under other choices), a `dataSync` foreground service with notification 4126 (channel
`free_up`, counts only, Stop) and 4127 when a check ends with something checked and **no screen of the app showing**
(`FreeUpNotices.doneWanted`, `Perf.appVisible`: any activity of the app between start and stop, any screen, not only the Free
up screen; someone in the app is meant to see the card or the screen instead. A check that ends while the viewer, or any
screen other than the Free up screens, is open leaves no notice; what shows it then is the Cleanup card, which is the screens'
work and not on this branch) ("41 GB checked. Open <app> to finish", the name from `AppInfo.NAME`). Paced and paused as the backup
(`BackupPass`, `Perf.runner`: heat, low battery). It stops at the next item when a backup starts, the Vault holds, the
destination changes or Stop is pressed; a stop by Android (Android 15's `dataSync` time, Android 16's job quota) leaves what
was checked and retries after 2 minutes; `WorkInfo.getStopReason` is logged as a count. A check that finds the engine held
returns retry. `startCheck` saves the choices and starts the worker off the main thread (a scope of its own on IO, with an
exception handler that logs the class name only). A start with the choices already kept uses KEEP (a second start while one
runs or waits does nothing); one with other choices, or none kept, uses REPLACE (round 5, `FreeUpRules.replacesCheck`): with
KEEP a check waiting to retry under the old choices held the new one back and then ended STOPPED at its own start
(`choicesEnd`). A replaced check that is still finishing holds the engine, so the new one finds it held and retries (`if
(result.busy) return@withContext Result.retry()`); the two never run at once. The worker checks that the store keeps its
choices once, at its start; a later start under other choices replaces it, and the move offers only what the kept choices
offer, so a record written under the old choices is never moved under the new ones. Moving needs the screen: a request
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
makes the `TrashRequests`), `putBack(requests, batch)` (a `PutBackResult`), `recover(requests)`, `noMatches()` (Show them),
`backUpAgain()`, `freed()` (the Freed up list; each record's `destName` names the drive its copy is on), `trashNote(ids)` and
`trashLook(ids)` (through `DeleteNote`, section 5), `savedOptions()` (the last check's choices, null when none or unreadable,
to seed Choose and Ready in a new process). Every suspend function moves off the main thread itself. Limits in
`FreeUpLimits`, choices in `FreeUpOptions`, words for notices in `FreeUpNotices`, the Trash line in `FreeUpTrashText`.

**Start-up and openings.** The start-up put back is wired already (`rememberMediaActions` calls `FreeUpService.recoverAtStart`,
section 4): the screens must **not** add a start-up recovery in `AppRoot`. `recover(null)` only settles (no request, no
dialog, nothing while a check or move holds the engine): call it on every opening of the Free up screens. `recover(requests)`
also sends the Restore request for photos that changed while moved, so Android's dialog may come up at once; a screen that
uses it must first show why, with `FreeUpTrashText.changedAtStart(n)`, or pass null and leave it to the shell's start.

Words the screens need:
- `COPY_JUST_WRITTEN`: "Backed up in the last day, or since the phone last started: unplug the drive and plug it in again,
  or restart the phone, then check again".
- `SHARES_A_COPY`: "Identical to another photo that has the one copy on the drive".
- `MoveResult.notOffered` (round 3, replaces "changed since the check"): "No longer offered: put in an album, tagged or given a
  date, changed, deleted, already in Trash or chosen differently since the check, so not moved".
- `MoveResult.landedEarlier` (round 3): "Moved by an earlier request" (rare: only an Allow that lands while this move starts;
  they count with what is in Trash).
- The Moving screen: "Leave these photos as they are until this is done" (5).
- The start-up line, shown before Android's Restore dialog (wired, section 4): "A photo changed while Free up space moved it
  to Trash. It has no checked copy, so it is being put back." or "N photos changed while Free up space moved them to Trash.
  They have no checked copy, so they are being put back."
- `PutBackResult` with `stillInTrash > 0`: "Put back B of T. The rest are still in Trash: Put them back again for them."; with
  `gone > 0` (round 4): "G are no longer in Trash as Free up space left them (deleted, or moved there again), so they stay as
  they are."; with `busy`: "Free up space is busy. Try again in a moment."
- `IN_ANDROID_FOLDER`: "This backup folder is inside Android/ on the drive, which Android empties with the app it belongs to.
  Choose another folder for the backup."
- `CLOUD_DESTINATION`: "Your cloud cannot be used now. Open Back up to see why." (since F1; the bucket's own refusals are in section 14).
- The Freed up list, a record with `destName` `""` (checked before round 3): "on the drive it was backed up to".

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

### 8.2 Interface changes in round 3 (off 4c1b286a, addendum included)

Breaking for a caller: `putBack` returns `PutBackResult` (was `Int`); two new enum constants; `ActionUi.ask` is a new abstract
member. Everything else is added with defaults. `TrashRequests` and `MediaActions.freeUpRequests()` are as they were.

| Where | What |
|---|---|
| `FreeUpEngine.putBack` | returns `PutBackResult(back, total, stillInTrash, busy = false)` (was the count) |
| `FreeUpEngine` | new members with default bodies: `trashLook(ids)` (= `trashNote` by default), `savedOptions(): FreeUpOptions? = null` |
| `FreeUpEngine.recover(null)` | unchanged signature; now does nothing while another job holds the engine (settle only, as before) |
| `FreeUpRefusal` | `IN_ANDROID_FOLDER`, `CLOUD_DESTINATION` at the end: an exhaustive `when` needs both |
| `FreeUpTrashNote` | `changed: Int = 0` (at the end) |
| `FreeUpTrashText` | `confirmLine(..., ofOne = false, looking = false)` (and new words for one photo: "its copy", "the copy"); `UNKNOWN`, `changedAtStart(n)` |
| new `DeleteNote` | `DeleteNote(note, unknown = false, looking = false)`, `line(ofOne)`, `of(engine, ids, look)`, `ask(note, setting)`, `looks(note)`, `after(quick, looked)` |
| `FreeUpRecord` | `destName: String = ""` (at the end), `isChangedLeft` (read-only) |
| `FreeUpLimits` | `TRASH_KEEPS_MS`, `LATE_ALLOW_MS`, `TRASH_TIME_SLACK_MS` |
| `FreeUpRules` | `volumeRefusal(dest, volumes: List<StorageVolumeInfo>?)` (nullable); new `refusalOf`, `unplugSeen`, `settledBefore`, `inAndroidFolder`, `isCloud`, `trashedAtMs`, `answers`, `stillAsMoved`, `sameTrash`, `putBackChunks`; new `AwayNote(atMs, boot)` |
| `FreeUpCounts` | `trashNote(..., rows = null)`, `trashCopies(..., rows = null)`; new `notOursAnyMore` |
| `FreeUpStore` | `awayAt` returns `AwayNote?`; `markAway(volumeId, atMs, boot)`; a failed `saveOptions` leaves no choices |
| `FreeUpMover` | `putBack` returns `PutBackResult`; new `tryPutBackChanged`, `changedInTrash` |
| `FreeUpRecovery` | new `StartUp(settle, changedInTrash)` |
| `LocalPort` | new `Absence.isGone(volume, fullAccess, mounted)` (the phone port's rule, testable) |
| `FreeUpService` (internal) | `recoverAtStart(offer: (Int) -> Boolean): Int` (was `(requests)`), new `putBackChanged(requests)`, `volumes()` nullable, `boot()` |
| `actions/ActionUi` | new abstract `suspend fun ask(kind, items): Boolean` (an implementation outside this branch must add it) |
| `actions/ActionEngine` | constructor `maxUris = MAX_URIS`, `landPollMs` (defaults); `MAX_URIS = 2000` |
| shell | `rememberMediaActions` shows the start-up line, then puts back 2.5 s later (was: the Restore request at once) |
| shared screens | `TrashScreen` and `ViewerScreen` ask `DeleteNote` (confirm at once, the look later, taps ignored while a note is made) |

What `feat/freeup-ui` (76b93a5f) must change when it merges this branch (the textual merge is clean, `git merge-tree`):
`FreeUpController.kt:337` (`putBack` gives a `PutBackResult`: say "B of T", and the rest when `stillInTrash > 0`, or busy);
`FreeUpController.kt:89` (`recover(restoreWith)` on every settle now raises Android's Restore dialog with no line: pass null,
the shell's start does it with its line); `FreeUpText.kt:170-178` and `:187-193` (exhaustive `when`s need
`IN_ANDROID_FOLDER` and `CLOUD_DESTINATION`); `FreeUpText.kt:372` (the `notOffered` words, 8); `FreeUpHost.kt:44` (the Freed
up list names today's drive: use each record's `destName`); `FreeUpUiFixtures.kt` `FakeFreeUpEngine.putBack` (the new return
type).
| merge with `feat/cloud-backup` | textually clean (`git merge-tree` at 2b38a654), not compiled. `BackupConfig` is not touched here; `isCloud` reads `treeUri == null && hasDestination`, which the cloud branch's `hasDestination` makes true for a bucket. After the merge `config.isCloud` may replace it; nothing else to reconcile in Free up space |

### 8.3 Additions in round 4 (off fa384010)

Only additions with defaults; no signature changed.

| Where | What |
|---|---|
| `PutBackResult` | `gone: Int = 0` (at the end) |
| `FreeUpTrashNote` | `unknown: Boolean = false` (at the end); `DeleteNote.of` turns it into `DeleteNote(unknown = true)`, `confirmLine` into `UNKNOWN` |
| `FreeUpTrashText.UNKNOWN` | new words: "Free up space could not tell whether any of these were freed up." |
| `FreeUpLimits` | `START_LINE_MS = 2_500`; `TRASH_TIME_SLACK_MS` is now 30 s (was 5 s) |
| `StartUp` | `suspend fun putBackAfter(delayMs, putBack: suspend () -> Boolean)` |
| `FreeUpMover` | `suspend fun putBackChangedAtStart(requests): Boolean` |
| `FreeUpService` (internal) | `suspend fun putBackAtStart(requests)` (the shell calls it instead of `putBackChanged`) |
| `FreeUpStore` | `OPTIONS_SAVING` (the marker's name) |
| `FreeUpRules` | `choicesEnd(saved, asked): CheckEnd?` (the worker's start rule) |
| behaviour | `FreeUpCounts.trashNote(rows = null)` gives an unknown note (was: counted as they are); `trashCopies(rows = null)` is empty; `putBack` reads rows first; delete turns read the Trash per turn |

### 8.4 Additions in round 5 (off 68044db4)

Additions with defaults. Two parameters are inserted before a trailing lambda (`ActionEngine.run(onStopped)`,
`MediaActions.deletePermanently(onStopped)`): every caller that passes the lambda after the parentheses or by name is
unchanged (all of this branch compiles); a caller that passes `onFiltered` or `onDeleting` by position inside the parentheses
would break.

| Where | What |
|---|---|
| `FreeUpRecord` | `firstSentAt: Long = 0` (after `destName`), stored as `firstSent`: the request's first stamp, the late Allow's lower bound |
| `StartUp` | `suspend fun putBackOnce(delayMs, putBack: suspend (sent: () -> Unit) -> Boolean)` and `fun launchPutBack(scope, delayMs, putBack): Job` (ATOMIC start); `putBackAfter` stays |
| `FreeUpService` (internal) | `fun putBackAtStart(scope: CoroutineScope, requests): Job` (the shell calls it); the suspend `putBackAtStart(requests)` stays |
| `FreeUpMover` | `putBackChangedAtStart(requests, onSent: () -> Unit = {})`; `fun changedInTrashOrNull(): List<FreeUpRecord>?` (null: MediaStore could not be read); `changedInTrash()` is its `orEmpty()` |
| `FreeUpRules` | `replacesCheck(before: FreeUpOptions?, asked: FreeUpOptions): Boolean` |
| `FreeUpScheduler.start` | `replace: Boolean = false` (at the end) |
| `ActionUi` | `fun trashUnreadable(done: List<MediaItem>, total: Int)`, by default `stopped(BulkKind.DELETE, done, total)` |
| `ActionEngine.run` | `onStopped: () -> Unit = {}` (before `onFiltered`): the end was told as "X of Y" |
| `MediaActions.deletePermanently` | `onStopped: () -> Unit = {}` (before `onDeleting`) |
| `ActionText` | `trashUnreadableAfter(done, total)`: "Could not read the Trash, so it stopped: deleted X of Y items." |
| `FreeUpLimits` | `TRASH_TIME_SLACK_MS` back to 5 s (30 s in round 4) |
| behaviour | the start-up put back counts as run once its request is out (no answer and a decline included) and not when MediaStore could not be read; answer counts are read after the request's job; `trashNote` is unknown when a record's row is missing; `MoveResult.changed` counts a declined Restore of a changed photo; `putBack` goes on with a full store; a start under other choices replaces a waiting or running check; a direct delete reads the Trash before each chunk |

### 8.5 Additions in round 6 (off 9e47a831)

| Where | What |
|---|---|
| `LibraryPort` | `fun deleteIfTrashed(item): Boolean`, by default `delete(item)`; the phone's port deletes with `is_trashed = 1`. The engine uses it for a delete with `onlyStillTrashed` |
| behaviour | `ActionEngine`: what goes to the dialog is read against the Trash first; some left out with some for the dialog ask in turns and end with "X of Y"; `onStopped` also runs when the Trash could not be read at the first look. `MediaActions`: a Trash read covers the given ids only. `FreeUpCounts.trashNote` and the service's note: a `MOVING` record among the ids makes the note unknown. `FreeUpMover`: a batch's settle goes on with a full disk, puts the changed ones back and ends `NO_ROOM` with its counts. `StartUp.putBackOnce`: checks it is still wanted after the delay |

### 8.6 Changes in round 7 (off 03a51c67)

| Where | What |
|---|---|
| `LibraryPort.deleteIfTrashed` | **breaking for ports:** the default (`delete(item)`) is gone, so every `LibraryPort` must implement it. In this branch the phone's port and `ActionEngineTest.FakeLibrary` do (the test's other ports delegate to that fake); no test fake had to change this round |
| `RecoveryOutcome` | `changedSinceCheck: Int = 0` (at the end): `MOVING` records filed `NO_MATCH` because their row changed |
| `FreeUpRecord` | `changedAfterAsking: Boolean` (a getter): `NO_MATCH` / `PHOTO_CHANGED` with a request sent |
| `FreeUpCounts` | `atDelete(records, ids)`: the records a delete note is made of, used by `trashNote` and the service |
| behaviour | a disk that fills between batches ends `NO_ROOM` with the earlier batches' counts and the move's id; `putBack` settles first; a changed `MOVING` row outside Trash is `NO_MATCH`, its late Allow still caught; the viewer's Delete permanently deletes only what is still in the Trash |

## 9. Tests

JVM tests in `app/src/test/kotlin/com/markfoundry/gallery/freeup/` (189) on fakes (`FreeUpFixtures.kt`: a library with real
bytes, hooks at named moments, a redacted view without location access; requests that Allow, Deny, give no answer, cannot
be shown, say yes but move nothing, or move with no answer seen; as on the phone, an answer lands after the request is out, at
the caller's next look at the library, and one that cannot be shown counts at once; rows with no size, which a single read
cannot read and a batch read leaves out, as on the phone; a drive over `FakeDocumentProvider`), plus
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
| 11 a read from the cache | `FreeUpRulesTest.aCopyWrittenInTheLastDayOrSinceThePhoneLastStartedStays`, `copiesSettleAtTheStartOfThePhoneOrAnUnplugOfThisBoot`, `anUnplugIsNotedOnlyWhenAndroidAnsweredWithTheWholeList`; `FreeUpStoreTest.aDriveSeenUnpluggedIsRememberedByItsVolumeAndBootAtMostOnceAMinute`; the cache itself is not testable on a JVM (section 11) |
| 12 half a pair | `FreeUpRulesTest.aPairIsAllOrNoneAndHalfEligibleKeepsBoth`, `aBurstIsOneGroupAndAPartnerNotBackedUpKeepsIt`, `batchesAreNeverOverTwoHundredAndKeepGroupsWhole`, `aCandidateKnowsItsGroupsSizeAndABatchNeedsTheWholeGroupCheckedAndOffered`; `FreeUpMoverTest.aPairGoesWholeOrNotAtAll`, `aPairThatLandsHalfIsPutBackWhole`, `aPairWithOnlyOneHalfCheckedDoesNotMove`; `FreeUpCheckerTest.aRecordKeepsHowManyItsGroupHadSoAHalfCheckedGroupNeverMoves` |
| 13 data only the app has | `FreeUpRulesTest.aFavouriteStaysUnlessIncluded`, `aPrivateFolderStaysEvenWhileRevealedUnlessIncluded`, `idKeyedDataAlwaysStaysAndAStoreThatCannotBeReadKeepsEverything`, `inUseRecoveryCopiesAndTheVaultStay`, `privateFoldersThatCannotBeReadKeepEveryPhotoUnlessPrivateIsIncluded`, `aStoreIsReadWholeOnlyWhenItsLoaderSaysSoAndNoDamagedCopyIsNewerThanIt`; `JsonFileStateTest.aStoreSaysWhenItHoldsLessThanItsFileDid`; `FreeUpMoverTest.anItemTheRulesNoLongerOfferIsNotMoved` |
| 14 too many Uris, the wrong batch | `FreeUpMoverTest.neverMoreThanTwoHundredInOneRequestAndADenyOnTheThirdLeavesExactlyFourHundred`; `FreeUpRulesTest.batchesAreNeverOverTwoHundredAndKeepGroupsWhole` |
| 15 ids given again | the bytes decide at the gate and after the move (rows 4 and 5) |
| a late Allow (review P2 2) | `FreeUpRecoveryTest.aLateAllowAfterTheRevertIsCheckedInTrashAndCountsAsMoved`, `aLateAllowOfAPhotoChangedWhileItWasAskedIsLeftAndTakenOutOfTrash`, `theTwoMinutesRunOnTheElapsedClockFromTheLaterOfTheStartAndTheRequest`; `FreeUpMoverTest.aLateAllowFoundAtTheGateIsCheckedInTrashAndNotAskedAgain`, `aLateAllowOfAPhotoChangedSinceIsTakenOutOfTrashAtTheGate`, `aDeclineKeepsTheRequestOnRecordSoALateAllowIsStillChecked`, `theWaitRunsOnTheElapsedClockWhateverTheWallClockDoes` |
| a row out of view (review P2 5) | `FreeUpRecoveryTest.aRowThatIsNotVisibleIsNotTakenAsGone`; `FreeUpMoverTest.aRowOutOfViewAfterTheRequestWaitsAsMovingAndIsNeverCountedGone`, `aPutBackWhoseRowIsOutOfViewIsStillInTrashNotGone`, `aRowThatLeavesTheLibraryEndsTheWaitAtOnce` |
| a destination on the phone (review P1) | `FreeUpRulesTest.everyTreeShapeIsToldApart`, `onlyAMountedVolumeThatIsNotThePhonesOwnLetsItGoOn` |
| a damaged store (review P2 8, P3 12) | `FreeUpStoreTest.aSnapshotThatCannotBeReadIsKeptAsideAndNeverCompactedOver`, `aRecordANewerVersionWroteIsNeverCompactedAway`, `aHealthyStoreCompactsEveryTimeAndADamagedCopyPutAsideEarlierStopsNothing` |
| one copy, two items (review P3 17) | `FreeUpRulesTest.ofItemsThatShareOneCopyOnlyOneIsOfferedAndNoneOnceTheCopyFreedAnother` |
| a record in Trash that is no longer the photo moved (review 3 P1) | `FreeUpRulesTest.aRecordInTrashIsStillOursOnlyWhileItsRowIsTheOneItPutThere`; `FreeUpRecoveryTest.aPhotoPutBackAndTrashedAgainIsNeverOursAgainNorFreed`; `FreeUpCountsTest.theNoteVouchesOnlyForRowsStillAsFreeUpSpaceLeftThem` |
| a changed photo in Trash at delete time (review 3 P2 2) | `FreeUpCountsTest.theLineSaysWhichHaveNoCheckedCopyAndSpeaksOfOnePhotoInTheViewer`, `aDeleteAsksForWhatFreeUpSpaceMovedOrCannotTellWhateverTheSetting`; `FreeUpRecoveryTest.theStartOffersOnceAProcessAndOnlyWhatItCouldShow` |
| old records taking later trashes (review 3 P2 3) | `FreeUpRulesTest.aTrashIsALateAllowOnlyWithinTenMinutesOfTheRequest`; `FreeUpRecoveryTest.aTrashLongAfterTheRequestIsSomethingElsesNotALateAllow`, `aChangedPhotoTakenOutByHandIsPutBackAndOneTrashedAgainIsNeverRestored`; `FreeUpMoverTest.aTrashLongAfterAnEarlierRequestIsNotTakenAsItsAllowAtTheGate` |
| a failed save of the choices (review 3 P2 4) | `FreeUpStoreTest.aFailedSaveLeavesNoEarlierChoicesBehind` |
| the confirm waiting on a drive (review 3 P2 5) | `FreeUpCountsTest.theConfirmOpensWithThePastCheckAndSaysTheDriveIsBeingLookedAtUntilTheLookEnds`; the screens' wiring by `FreeUpGuardsTest.everyPermanentDeleteOfAnItemItMovedAsksWithWhenItsCopyWasChecked` only |
| the gate's late Allow with the rules' offer (review 3 P2 7) | `FreeUpMoverTest.withTheOfferedMapALateAllowIsLeftToRecoveryNotMovedAgain` |
| review 3 P3 9, 10, 14, 15 | `FreeUpRecoveryTest.onlyRecordsThatCanStillChangeAreLookedUp`; `FreeUpMoverTest.aPutBackThatMeetsAnEmptyTrashIsFreed`; `FreeUpRulesTest.aFolderInsideAndroidIsRefusedWhereverItIs`, `aMissingRowIsGoneOnlyWithFullAccessAndItsVolumeMounted`, `theRefusalsComeInTheirOrderAndEachIsAskedOnlyWhenTheOnesBeforePassed` |
| a big put back or Restore, Android 16's cap (addendum A) | `FreeUpMoverTest.aBigMoveIsPutBackTwoHundredARequestAndADeclineLeavesTheRestForTheNextTry`, `aPutBackRequestNeverSplitsAPairAndABusyEngineSaysSo`; `ActionEngineTest.aRestoreOfMoreThanOneRequestTakesAsksInTurnsAndSaysChangedOnce`, `aTurnDeclinedOrNotShownEndsItAndSaysHowFarItGot`, `emptyingABigTrashDeletesInTurnsOfWhatIsStillInIt` |
| the screens' getters (addendum B) | `FreeUpStoreTest.everyFieldComesBackAfterARestartAndAfterCompaction`, `aRecordFromBeforeTheVolumeAndGroupSizeWereKeptHasNeither` (`destName`); `FreeUpCheckerTest.anEqualCopyVerifiesTheItemBoundToTheDestinationAndTheTime`; `FreeUpRulesTest.aDestinationOnThisPhoneOrOfAnotherProviderIsRefused` (`isCloud`); `savedOptions` and the cloud line in `destinationOf` by `FreeUpGuardsTest.theScreensGettersAndTheCloudRuleAreWired` only |
| the start-up put back lost (review 4 P2) | `FreeUpRecoveryTest.theStartOffersAgainWhenItsPutBackDidNotRunOrTheScreenClosedFirst`; `FreeUpMoverTest.theStartUpPutBackRanOnceItsRequestWentOutOrNoneIsLeft`; the shell's wiring by `FreeUpGuardsTest.theShellPutsBackAtStartWhatChangedWhileMovedAfterSayingWhyOnceAProcess` only |
| review 4 P3 7, the worker's start | `FreeUpRulesTest.aCheckStartsOnlyUnderTheChoicesTheMoveWillUse`; `FreeUpStoreTest.theChoicesKeptAreTheOnesACheckWasAskedWithSoItMayStart`; the worker's wiring by `FreeUpGuardsTest.aCheckStartsOnlyWhenTheStoreKeepsItsChoices` only |
| review 4 P3 1 to 7 | `FreeUpMoverTest.theRequestTimeIsTakenWhenTheRequestIsReallyOut`, `aPutBackLeavesAPhotoTrashedAgainWhereItIsAndSaysWhatIsGone`, `aLateAllowOfAChangedPhotoAtTheGateIsCountedOnceAsPutBack`; `FreeUpRulesTest.aTrashIsALateAllowOnlyWithinTenMinutesOfTheRequest`; `FreeUpCountsTest.theNoteVouchesOnlyForRowsStillAsFreeUpSpaceLeftThem`, `aDeleteAsksForWhatFreeUpSpaceMovedOrCannotTellWhateverTheSetting`; `ActionEngineTest.aDeleteInTurnsLooksAtTheTrashBeforeEachTurnAndNeverDeletesAPhotoRestoredMeanwhile`; `FreeUpStoreTest.aFailedSaveLeavesNoEarlierChoicesBehind` |
| the start-up put back after the shell closed (review 5 P2 1, P3 3, P3 4) | `FreeUpRecoveryTest.aPutBackLaunchedFromAScreenAlreadyClosedGivesTheOfferBackAndOneSentKeepsIt` (no yield before the cancel); `FreeUpMoverTest.theStartUpPutBackRanOnceItsRequestWentOutOrNoneIsLeft`; the shell's `isActive` check by `FreeUpGuardsTest.theShellPutsBackAtStartWhatChangedWhileMovedAfterSayingWhyOnceAProcess` only |
| an unread Trash taken as none left (review 5 P2 2) | `FreeUpMoverTest.theStartUpPutBackRanOnceItsRequestWentOutOrNoneIsLeft` (`rowsFail`) |
| another dialog's answer (review 5 P3 4, P3 8) | `FreeUpMoverTest.anAnswerToAnotherDialogWhileTheMoveWentOutIsNotItsAnswer`, `anAnswerToAnotherDialogWhileThePutBackWentOutIsNotItsAnswer` |
| a full disk during Put them back (review 5 P3 5) | `FreeUpMoverTest.putThemBackGoesOnWhenThePhoneHasNoRoomToWriteTheList` |
| a row with no size at delete time (review 5 P3 6) | `FreeUpCountsTest.theNoteVouchesOnlyForRowsStillAsFreeUpSpaceLeftThem`; `FreeUpMoverTest.aChangedPhotoWhoseTrashRowHasNoSizeStaysWhereItIsAndMakesTheConfirmAsk` (the fake library's row with no size) |
| a declined Restore of a changed photo (review 5 P3 7) | `FreeUpMoverTest.aLateAllowOfAChangedPhotoThatIsNotPutBackIsCountedAsChanged`, `aChangedPhotoWhoseRestoreIsDeclinedAfterTheMoveIsCountedAsChanged` |
| a slow request's first items (review 5 P3 9) | `FreeUpRulesTest.aRequestStampedAgainAfterSlowWritesStillOwnsWhatItsFirstWritesTrashed`, `aTrashIsALateAllowOnlyWithinTenMinutesOfTheRequest`; `FreeUpMoverTest.aPhotoTrashedEarlyInASlowRequestIsStillItsAfterAKill`; `FreeUpStoreTest.everyFieldComesBackAfterARestartAndAfterCompaction` |
| a direct delete of a photo restored meanwhile (review 5 P3 10) | `ActionEngineTest.aDirectDeleteLooksAtTheTrashBeforeEachChunkAndNeverDeletesAPhotoRestoredMeanwhile`, `aDirectDeleteWhoseTrashCannotBeReadPartWayStopsThereAndSaysWhy`, `aDeleteInTurnsLooksAtTheTrashBeforeEachTurnAndNeverDeletesAPhotoRestoredMeanwhile`; the Trash screen's count and its wait for the engine's job by `TrashDeleteGuardTest.theScreensOwnDeletedCountGivesWayToTheEnginesXOfY` only |
| a photo restored while a direct delete ran (review 6 P2 1, P3 2, 3) | `ActionEngineTest.aPhotoTheDirectWritesCouldNotDeleteAndAnotherAppRestoredIsNeverSentToTheDialog`, `aPhotoRestoredBetweenTwoDeletesOfOneChunkIsLeftOutByTheDeleteItself`, `someLeftOutAndSomeForTheDialogAreAskedInATurnAndTheEndSaysHowManyWereDeleted`, `manyForTheDialogAfterOneWasLeftOutStillEndWithHowManyWereDeleted`, `aTrashThatCannotBeReadBeforeTheDialogStopsThereAndSaysWhy`; the phone's port by `TrashDeleteGuardTest.theTrashIsReadByIdsAndADirectDeleteTakesOnlyWhatIsStillInIt` only |
| a full disk while the dialog is up, a MOVING record at delete time (review 6 P3 5) | `FreeUpMoverTest.aFileEditedWhileTheDialogIsUpIsPutBackEvenWhenThePhoneRunsOutOfRoom`; `FreeUpCountsTest.theNoteVouchesOnlyForRowsStillAsFreeUpSpaceLeftThem`; the service's filter by `FreeUpGuardsTest.everyPermanentDeleteOfAnItemItMovedAsksWithWhenItsCopyWasChecked` only |
| a start-up put back with no delay on a closed screen (review 6 P3 8) | `FreeUpRecoveryTest.aPutBackLaunchedFromAScreenAlreadyClosedGivesTheOfferBackAndOneSentKeepsIt` |
| the unreadable Trash's end (review 6 P3 9) | `ActionEngineTest.ifTheTrashCannotBeReadNoItemIsDeletedAndTheScreenSaysSo` (`onStopped` and `onFiltered` by name) |
| a disk that fills between batches (review 6 P2) | `FreeUpMoverTest.aDiskThatFillsBetweenBatchesKeepsTheCountsAndTheIdOfWhatMoved` (batch 2 of 2, batch 3 of 3) |
| Put them back after a full disk (review 6 P3 5) | the service's settle first by `FreeUpGuardsTest.theShellPutsBackAtStartWhatChangedWhileMovedAfterSayingWhyOnceAProcess` only |
| a MOVING photo changed outside the Trash (review 6 P3 6) | `FreeUpRecoveryTest.aMovingPhotoThatChangedOutsideTheTrashIsNoLongerCheckedAndALateAllowIsStillCaught` |
| one filter for the delete note (review 6 P3 7) | `FreeUpCountsTest.theNoteVouchesOnlyForRowsStillAsFreeUpSpaceLeftThem` (through `trashNote`); the service's use by `FreeUpGuardsTest.everyPermanentDeleteOfAnItemItMovedAsksWithWhenItsCopyWasChecked` only |
| the viewer's Delete permanently | `TrashDeleteGuardTest.theViewersDeletePermanentlyTakesThePhotoOnlyWhileItIsStillInTheTrash` only (Compose wiring) |
| a check held back by a waiting one (review 5 P3 11) | `FreeUpRulesTest.aCheckStartsOnlyUnderTheChoicesTheMoveWillUse` (`replacesCheck`); the wiring by `FreeUpGuardsTest.aCheckStartsOnlyWhenTheStoreKeepsItsChoices`, `aCheckThatFindsTheEngineHeldRunsAgainAndTheChoicesAreSavedOffTheMainThread` only |
| 1, 2, 16 the cloud | built by F1 (the bucket): its guards, tests and mutation table are in section 14 |
| the cloud's word taken for a copy (the Quick check, section 16) | `QuickCheckTest` (the four conditions, each with its negative; the read-back of one per window; the stop), `QuickChoicesTest`, `BucketEndToEndTest` (the Quick check over the real session), the table in section 16 |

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

**Round 3** (27 Dec, same tool, Gradle under `nice -n 15` with `--max-workers=2`, nothing else running). 47 `S*` edits, at
least one per round-3 fix and addendum item, each putting the old behaviour back, and the 53 `R*` edits of round 2 run again
(ten of their texts, and four first-pass edits M7a, M35, B23 and G8, were pointed at the changed code first; R3c again after
the start-up change). All 104
turned a test red. One stayed green the first time, S3c (the mover's put-back of changed photos in any trash): recovery had
always filed the record again before the mover looked, so `FreeUpMoverTest.aChangedPhotoTrashedAgainBeforeRecoveryRanIsNeverPutBack`
was added until it went red; SB3 did not compile at first and was reworded. **Caught only by a guard** (`FreeUpGuardsTest` the
only red class: Android wiring a JVM test cannot run): R3b, R3c, R4e, R4f, R7c, R8a, R11, R15 and R19 (9 of the 53 `R` edits;
R1e, R3a and R3d are caught by behaviour now, through `refusalOf` and `StartUp`), S11 (a held check succeeds), S12 (choices
saved on the main thread), SB3 (a held `recover(null)` compacts), SB4b (the cloud line of `destinationOf`) and G8. Every other
edit is caught by at least one test of behaviour. `MediaActions.ask` (the wait for each answer of a request in turns) has no
test: it is Android code, and the turns are tested through `ActionEngine` with a fake. 211 edits in the file.

**Round 4** (27 Dec, same tool and rules). 20 `T1a` to `T9b` edits, at least one per round-4 fix, each putting the old
behaviour back, and 20 earlier edits whose code round 4 touched or that share the `T` prefix (seven repointed: M7a, B23, R3c,
S1g, S4a, S4b, SA4; the new `T2` was renamed `T2a`, apart from the first pass's T2). All went red. Two stayed green the first time: T3d (the service counting unread rows: Android code, so a guard was added and it is
caught only by a guard) and T4b, which as first written was the same as the code (an empty map sends nothing either); it was
rewritten to take unread rows as gone, and went red. Guard-only in round 4: T3d, T9b and R3c (Android wiring). 231 edits in
the file.

**Round 5** (27 Dec, same tool and rules). 26 `U1a` to `U11b` edits, at least one per round-5 fix, each putting the old
behaviour back (U4a and U4b put the answer count back before the request, U5a to U5c the full disk, U9a to U9e the first
stamp, U10a to U10f the per-chunk read and the Trash screen's count), and 13 earlier edits whose code round 5 touched (twelve
repointed: M13, R3c, S1a, S1b, S12, T1a to T1d, T2b, T3a, T7; T2b now widens the slack to 30 s again). All 39 went red. One
stayed green the first time: U9b (a first stamp after the second believed), whose test only had a case outside both
windows; a case inside the second's window and before the first's was added, and it went red. Guard-only in round 5: U1b (the
shell's `isActive` check), U10e and U10f (the Trash screen's count and its wait for the job), U11b (KEEP or REPLACE), with
R3c and S12 again. The request fake
was changed to answer after the request is out, as `MediaActions` does (the job ends once the dialog is launched); every
earlier test passed unchanged on it. 257 edits in the file.

**Round 6** (27 Dec, same tool and rules). 13 `V1a` to `V9` edits, one per round-6 fix, each putting the old behaviour back
(V1a to V1c the read before the dialog and the conditional delete, V2 and V3 the turns after a left-out photo, V4 the ids-only
read, V5a to V5e the full disk, its `NO_ROOM` end and the `MOVING` note, V8 the check after the start-up delay, V9 the unreadable Trash's
`onStopped`), and 12 earlier edits whose code round 6 touched (four repointed: SA6, T1b, T3a, U6; T1b's first rewrite did not
compile and was reworded as a catch that rethrows), with U5a and U5b again after the `NO_ROOM` end. All 27 went red. Guard-only in round 6: V1c and V4 (the phone's port) and
V5d (the service's note filter). 270 edits in the file.

**Round 7** (27 Dec, same tool and rules). 8 `W1a` to `W5` edits, one per round-7 fix (the default's removal is checked by the
compiler, not by an edit), each putting the old behaviour back, and 8 earlier edits whose code round 7 touched (two repointed:
S9a, and V5d, which now swaps the shared filter for a filter of the service's own). All 16 went red. Guard-only in round 7: W2
(Put them back settles first), W5 (the viewer's flag) and V5d. 278 edits in the file.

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
- ChromeOS: which provider My files and a drive plugged into a Chromebook come through, and so which refusal they get.
- Android 16's 2,000-Uri cap for a Restore or a delete sent in turns (`ActionEngine`, `MediaActions.ask`): unit tests on fakes
  only; the wait for each answer reads the process's dialog counts, which was not driven on a device.
- A card's `VOLUME_NAME` and its tree's volume id match on a real phone (the same-volume rule).
- Samsung One UI: media management silences the requests, its Recycle bin is Android's Trash, the 30-day expiry.
- Android 16: the 2,000-Uri cap, the job quota beside the foreground service; Android 15 on a phone: the 6-hour `dataSync`
  budget shared with the backup.
- A real kill (battery, reboot) between Allow and the row update; the time 200 re-fingerprints take on a phone (their locks
  are held that long).
- The viewer's forced confirm, the Trash screen's line, the "Looking at" line and the start-up put back were not driven on the
  emulator in rounds 2 and 3 (unit and guard tests only; in round 3 another agent held the emulator, and nothing of round 3 needed a
  measurement).
- That `DATE_EXPIRES` is 30 days after the trash on other phones (measured on the emulator only): the late-Allow window and the
  start-up put back rely on it; a phone with another length keeps its photos (4).
- The screens on a real phone: TalkBack reading order and the large-font look were checked on the emulator only (section 13).

## 12. Known residual risk

Left after round 5, the last engine round. Each keeps photos (doubt keeps) unless it says otherwise.

- **The count of requests Android could not show is read before the request's job.** The job can wait on the app's
  bulk-action lock behind another action, and a dialog of that action that fails to open meanwhile ends this wait at once:
  the move says `COULD_NOT_ASK` and the start-up put back counts as not sent (the next start offers again, so a second dialog
  can follow). This request's own dialog may still be up; an Allow of it is checked in Trash as a late Allow. Reading it after
  the job would miss this request's own failure, which is counted inside the job; telling the two apart needs `TrashRequests`
  to say whether its own request was shown (an interface change). Review 5 P3 8 asked for both counts after the job: the
  answer count is (P3 4 and P3 8 for answers), this one is not, for that reason.
- **A Restore or delete of more than 2,000 asks in turns inside the job** (`MediaActions.ask`), so its answers come before the
  job ends. Free up space never sends one (a request is at most 200, `putBackChunks` caps at 2,000), so its count after the job
  never misses its own answer; a later caller that sent more through `TrashRequests` would wait the full two minutes after a
  Deny.
- **A start under other choices replaces a running check** (REPLACE, round 5) as Stop does: what it checked stays checked.
  Two starts within the same moment with different choices can leave the store with one's choices and run the other, which
  then ends STOPPED at its start; starting again runs it. REPLACE itself was not driven on a device (unit and guard tests).
- **The worker reads the kept choices once, at its start.** A check whose choices are replaced while it runs is stopped by
  REPLACE; the move's own offer (the kept choices and the rules, section 5) is what keeps a record of the old choices from
  moving under the new ones.
- **An `options.json` that is there but cannot be read, or is damaged, reads as no choices:** the check ends `NO_ROOM` ("no
  room to write the free-up list") though the disk may have room, and nothing moves. `DurableJson.load` tells the cases apart
  (`readOnly`), but a better end needs a new `CheckEnd` value that the screens' `when` must handle: left for the screens.
- **A changed photo whose row in Trash has no size** (`LocalOriginals.rows` leaves such a row out) is not counted at start,
  not offered and not put back: whether it is still in the trash Free up space saw cannot be told, and pulling back a photo
  something else trashed (the Vault) would put it in the library in the clear (section 5). It stays in Trash with no checked
  copy until its row reads again, the user restores it, or Android empties it after 30 days; a delete of it asks with the
  unknown line (`FreeUpMoverTest.aChangedPhotoWhoseTrashRowHasNoSizeStaysWhereItIsAndMakesTheConfirmAsk`).
- **A Trash request of more than 2,000** (the Vault's move) is one request; Android 16 would refuse it.
- **Android's delete dialog is not conditional** (`createDeleteRequest`): a photo another app restores while that dialog is up
  (up to 10 minutes a turn) is deleted when the user taps Allow. The engine reads the Trash right before each dialog, not during.
- **The app-wide bulk-action lock is held while the user answers a dialog**, at their own pace: for a permanent delete that
  asks in turns, which since round 6 includes a one-photo delete whenever something was left out (before, only deletes over
  2,000). Restore, Empty trash, the Vault's Trash and a Free up move wait behind it. `MediaActions.ask` ends on any dialog
  answer in the process, also an `askWrite` one (which does not take that lock), so it can say "X of Y" while its own dialog is
  still up.
- **A photo moved by a batch whose settle could not be written and then deleted from Trash before any settle** is `LEFT` /
  `GONE` at the next settle, never `FREED`: it is not counted as freed (a delete of it asked with the unknown line).
- **A declined start-up put back is asked again only in the next process** (once a process, by design). Likewise when the
  shell is recreated while its Restore request is out: the request counts as sent, so this process does not offer it again
  even if the recreation took the dialog away (review 6 P3 6).
- **A shell that closes while the start-up Restore is being sent** can show "Could not restore. Try fewer items at once."
  (`ActionText.couldNotAsk`): the request could not open without the screen. No photo changed; the next process offers
  again (review 6 P3 6).
- **The phone's conditional delete and its ids-only Trash read were not driven on a device** (unit tests on fakes and source
  guards). Should MediaStore refuse the `is_trashed = 1` condition, every direct delete returns 0 and its photos go to the
  system dialog after the read before it: the user is asked, nothing is deleted unasked.
- **Android wiring a JVM test cannot run** is pinned by guards only: the shell's start-up wiring and its `isActive` check,
  the scheduler's KEEP or REPLACE, the Trash screen's own count, `MediaActions.ask`.
- **A put back on a full disk answers the same thing every time** (`FreeUpMover.putBack`, `putIfRoom`). The rows of a batch that are
  already out of Trash count as back (they are in `settled`, which counts `PUT_BACK`), nothing is written while the disk is full,
  and the batch stays `MOVING` in the journal, so each tap returns `back = N` again with nothing left in Trash and the journal
  unchanged. The engine keeps no state between taps and its answer does not say that nothing was written, so a screen cannot tell
  this from progress. The screens (round 9) treat the same back, left and count of photos being settled, with no request sent, as
  a tap that changes nothing: the words stop inviting another tap and Put them back looks dead until the journal's count moves.
  An answer that says the records were not written (a flag on `PutBackResult`) would let the page say why; not done, the engine
  was not touched in that round.
- **A result is held aside at the ask of the next move** (screens round 11, was a residual of round 10; reworked in round 12).
  "Move N" after a no, "Go on" after Stop and "Try again" after a failed ask go through `askMove`, which puts the result in
  `FreeUpUi.held` instead of dropping it (always overwritten, so a later ask never brings back an older one; a second tap before the
  choices came back leaves the first one's alone). `held` is set only while the confirm is up: when it closes, whatever closed it (Cancel,
  a backup that started and refused the drive, a check that started, the copies running out), `settleConfirm` puts the result back
  through `keepResult`, the same rules `load()` keeps a result by, against the journal as it is then. So a note that says "still being
  settled" after a late Allow landed, or "80 items are still in Trash." after some were restored, is dropped, and a result with nothing
  left in Trash is let go as the next read would. Cancel also reads the journal again. Only Move (a move runs: nothing is brought back
  over it) and Done (`dismiss` clears it) let it go. A check that starts while the confirm is up gives the result back too: Checking
  shows, and when the check ends the result is the page again.
- **A result stays while any move's photos are in Trash or settling** (round 10): `load()` reads the whole journal, not this
  batch. Another move's photos in Trash keep a result of this one (which moved nothing and got no answer) with a Put them back that
  acts on this batch only and says what it found there.
- **After a late Allow the headline still says "Moved N items to Trash."** with N the count the move saw; the line under it says the
  ones that waited for Android may be in Trash too and that Put them back puts back this move's photos that are in Trash as they were
  moved, and, when the move counted changed photos, that it does not put back the changed ones (only while Put them back is offered). No new figure: the journal's batch count is not read for it. After a put back that leaves some of the
  move's own items (round 11) the headline is "N items are still in Trash." and the line under it says how many were moved; but a put
  back that leaves none of them while others settle keeps "Moved N items to Trash.", because the put back's counts are not cumulative.
- **A move that threw cannot be put back from this page** (round 11, freeup-7). The move id is minted inside the engine's `move()`
  (`"m${now()}"`) and a thrown move gives `MoveResult(MoveEnd.NO_ANSWER)` with `batch = ""`, so the controller has no batch for Put
  them back. The page says it cannot tell which photos are in Trash and says to open Trash to look. Since round 12 it says nothing of
  Restore there: the Trash screen does not mark which photos Free up space put there, so Restore cannot be done for this move's alone.
  The engine would have to expose the id (or a thrown move's batch) for this to change.
- **Put them back does not cover photos that changed after their copies were checked** (round 11, freeup-5; words reworked in round
  12). They are `LEFT / CHANGED_WHILE_MOVED` rows, and `FreeUpMover.putBack(batch)` acts on `IN_TRASH` rows only. Two ways to a
  changed photo of this move in Trash: the move's Restore request did not bring it back (`MoveResult.changed` counts it) or it changed
  during the wait and landed late (recovery files it as that row and `changed` stays 0: no warning, nothing on the page can say it; it
  is also why the words after a put back that leaves some "still being settled" promise only what lands "in Trash as they were
  moved"). The sentences about what Put them back covers say "in Trash as they were moved", which holds for both, and add "It does not
  put back the changed ones." when the move counted some. The shell asks to put changed photos in Trash back
  (`recoverAtStart`: it says why, then Android's own dialog unless media management is allowed, which the owner can decline) at the
  next creation of the shell activity in a process that has not offered yet (`MediaActions.kt`'s `LaunchedEffect(actions)`;
  `StartUp.offered`): a cold start, or Back out of the app and open it again, or a change of font or language (which makes the activity
  again). A return from Home asks nothing (the activity is not made again). A process uses its offer up once its Restore dialog has been
  answered (a Deny too) or has timed out and the engine has seen that: `FreeUpMover.restoreOnce` calls `onSent` after the request's job
  returns, and the job waits for the answer (`MediaActions.kt`, `ask`). So after a Deny only a new process asks again. A shell activity that
  is made again before that (a font or language change, or Back, while the line or Android's dialog is up, or in the instant of the
  answer, before the engine has seen it) cancels the wait and gives the offer back (`StartUp.putBackOnce`), and the next creation
  asks again with the line first: a font change right after the dialog came up can raise a second dialog, and one after the engine has
  seen the Deny cannot. A dialog that could not open gives the offer back too. Restore in Trash does it at once. Whether the engine should put them back
  from Put them back too is open.
- **`MoveResult.changed` counts two kinds of photo** (round 12, words fixed in round 13): one the last look before the request caught
  (never sent, still on this phone: the common case) and one moved before its change was seen that is still in Trash after the move's
  Restore request, for any reason (the dialog was declined, could not open, or nobody answered it within the wait, as when the screen
  went off or the app was left during a batch; `FreeUpMover.kt` counts every changed row still in Trash). The page cannot tell them
  apart, so the warning says "on this phone, or in Trash if it could not be put back" (never "declined") and that Free up space asks to
  put the ones in Trash back the next time the app opens, and Open Trash is not the accent button for it. A put back that ends the result says the warning again in its note (`PutBackNote.changed`, the
  warning tone), since the result and its own warning go with it.
- **A Go on, Move or Try again whose confirm cannot come up** (introduced by round 12's held result, fixed in the same round, words
  added in round 13): when the engine refuses the drive at that moment (a backup running, an import open, no destination) the page is not
  Ready, so the confirm closes at once and the result comes back as it was; in round 11 the tap let the result go and showed the
  refusal. The button under the ending line looks off while `ui.refusal` is set or the list could not be read (`ui.couldNotRead`: the
  confirm would close at once too), and the page says why in a note under the ending, with the Blocked page's own line for the
  refusal (`FreeUpText.refusal`) or "Could not read the list. Leave this page and open it again." (a backup running passes by itself:
  the screen reads again every few seconds; Done shows the refusal and its button). The permission button of a lost location access is
  not about the drive and stays live, with no note. **The drive being gone is not one of them:** `FreeUp.offer()` ignores
  `NOT_CONNECTED` (it needs only the ledger and the library), so with the drive unplugged `load()` leaves `ui.refusal` empty, the
  page stays Ready, Go on stays live and the confirm comes up; the move then ends `DESTINATION_GONE` at its start, with a result that has
  no batch and moved nothing. Since round 13 `confirmMove` keeps what the ask put aside until the move returns, and a move that did
  nothing (`batch` empty, `moved`, `waiting` and `landedEarlier` all 0, and it did not throw: the engine makes the batch id only after
  its early returns) brings the earlier result back through `keepResult`, with its Put them back, and says the ending as a notice;
  before, the refused move's "Nothing was moved." result replaced the page and the earlier move's photos in Trash lost Put them back.
  A move refused at its start for another reason (a backup or an import starting between the confirm and the tap) takes the same path.
- **The screen's own timeout stopped a move** (found in round 11, fixed in round 12): `FreeUpScreen` stops a move on Back, the top bar's
  arrow, `ON_STOP` and dispose, and the screen turning off is `ON_STOP`; a batch can wait two minutes for Android's dialog. The screen
  is now kept on while the step is Moving (`View.keepScreenOn`; written only while Moving and let go only by the effect that set it, since
  the view is the activity's own and the viewer's keep-on while a video plays writes the same flag; a guard test pins it). Turning
  the screen off by hand still stops the move after its batch, and the Moving note says so ("leaving it, leaving the app or turning the
  screen off"). Checked in the harness with `dumpsys window` (see the round 12 paragraph).
- **The age choice is cut off at font scale 2.0** (freeup-13): done by fix/ux3 in the shared `SegmentedChoice`; not touched here.
- **A put back with photos settling follows them for about 3 minutes** (`followMoving`, 45 reads 4 s apart), the dialog of a late
  Allow lives up to 10 minutes. After the 3 minutes the button is dead (when the tap had nothing to do) and the words say to open
  Free up space again in a few minutes; opening it reads the journal, and the engine's own start-up settle covers the rest.
- **Allowing photo locations keeps a result that holds photos in Trash** (round 10): its note "Allow photo locations first" and the
  button stay under it until Done (the page reads the end of the move, not the permission), with Put them back live.
- **Not measured** (section 11): Android 16's 2,000-Uri cap and job quota, Samsung One UI, `DATE_EXPIRES` 30 days after the
  trash on other phones (the late-Allow window and the start-up put back rely on it), ChromeOS providers, a real drive or card,
  a real kill between Allow and the row update, and how long 200 renames take on a slow card (the late Allow's first stamp
  covers any length).

## 13. The screens (`ui/freeup/`, branch `feat/freeup-ui`)

Built: **Free up space** (route `freeup`: Choose, Checking, Ready, Moving and the Result on one page, and every refusal, empty and
failure state of design 2.4), **Freed up** (route `freed`), the **Cleanup card** (`FreeUpToolCard`, above the other tools in
`OverviewScreen`), and the Settings search words (the existing "Free up space" entry, which opens Cleanup where the card is,
now also matches backed up, backup, drive, remove and trash; no second entry with the same title) and, since round 5, a row on the
Back up page (shown for a drive backup, and since F1 for a bucket, and since screens round 6 not for a folder on the phone itself or in
Android's own folders, where Free up space refuses: `FreeUpRow.shown`). Not built: the "Stop using" warnings. The Cleanup card's own status
wins when it has one (checking, checked, in Trash, offer: `FreeUpText.cardStatus`); when it has none and the backup has no drive,
`CleanupModel.freeUpLine` (added by fix/ux3, not in `ui/freeup/`) says where things stand: "Needs a drive backup first" for no
destination (since F1 a bucket has its own line or none), "Needs a drive or card, not this phone" for a folder on the phone's own storage (`TreeIds.isPhoneStorage`),
and nothing while the backup is not read yet, rather than something that may be wrong a moment later.

**Layers.** `FreeUpText` has every word. `FreeUpPages.of(ui)` is a pure function from what the engine says to the blocks of a
page (so each state and each refusal is a plain test). `FreeUpController` holds the state (`StateFlow<FreeUpUi>`), takes the
buttons (`perform(FreeUpAction)`) and calls the engine; `FreeUpHost` keeps it in an activity-scoped `ViewModel`, so leaving the
screen, turning the phone or a second visit finds the same state and never cuts a move off. Compose only draws:
`FreeUpScreen`, `FreeUpChoices` (age, kinds, folders, the two Keep switches, the folder sheet and the no-match sheet),
`FreedScreen`, `FreeUpCard`. The journal stays the truth: every step ends by reading the engine again, a result seen in this
process is dropped when nothing of it is in Trash any more, and a new process rebuilds from `recover` and `summary`
(`recover(null)` at start-up is in `MediaActions`, which is also where a Restore for an item that changed in Trash is asked, with its
words; the screen's own `recover(null)` runs on each open and never sends a request).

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
  confirm, Freed up); "To get the space now, delete them in Trash. Emptying Trash also deletes anything else in it." and an Open Trash button, never an empty button of its own; no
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
Trash and the delete-in-Trash line, and a late landing counts among the moved of a stopped move), the Moving line "Leave these photos as they are
until this is done", and the confirm's "Each one was checked against its copy on <drive>" (a past check, never a promise that
the copy is there now). The check starts with the same options the Choose page shows (`state.options`), which `move()` needs
saved. No second start-up `recover(requests)` anywhere in the screens: the one in `rememberMediaActions` is the only one (and the
screen's own `recover` is `recover(null)` since round 3). *Not done, on purpose*: a notice before the start-up Restore dialog (shown
with media management off, only when an item's bytes changed in Trash). It would have to live in `actions/` (`rememberMediaActions`),
which this branch does not touch, and Android's dialog already names the app and the count; if one is wanted, it is a short plain
line there ("An item you moved to Trash changed since. Android asks to put it back.") shown once, before the request.

**Round 2 of the screens review** (27 Dec, after a review of the screens: 1 P1, 12 P2, P3s). Each item, what was done:
- *P1, Freed up named the wrong drive.* `engine.freed()` returns the records of every target, and the screen passed the current
  drive's name for all of them. `FreedList.page` now groups by the record's own `target` and `stamp`: the current backup drive first,
  with its name; every other drive is "the drive they were backed up to" in its title, its only-copy line and its way back, and its own
  days of checking. A record had no name for its drive then; the engine's round 3 adds `FreeUpRecord.destName`
  (below), which names each group.
- *P2, "Go on", "Try again" and "Move N to Trash" on a result did nothing visible.* `askMove` now lets the result go (and `choosing`),
  so the Ready page builds the confirm through its one path. `confirming` is kept only while that page is in front
  (`FreeUpController.change`), so a confirm hidden by a check, a refusal, a result or copies that ran out does not come back later.
- *P2, recovery once per activity.* Every `open()` settles again (`recover(null)`, from MediaStore and the bytes, no request; the
  first one of the process gave `recover` the requests for a Restore in round 2, and does not any more, see round 3). While `summary.moving > 0` the page reads again every 4 s,
  at most 45 times, and not after the screen is left.
- *P2, "Go on" after a restart checked with the defaults.* On Ready "Go on" opens Choose (the choices are shown, then "Go on" there
  starts the check with them). Round 3: the engine's `savedOptions()` prefills those choices, so Choose shows what the last check was
  started with; Ready's "Go on" still opens Choose (one more tap, the choices in front of the user).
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
  "all": a move that ended `DONE` with `notMoved > 0` says "2,000 moved to Trash. 500 items stay on this phone, not moved yet" (round 4: no "of M", see there)
  with a Move button for the rest, and "Put them back" says what its counts say (round 3: "Put back 120 of 200 items. 80 are still in Trash. Tap Put them back again for them.")
- *P2, TalkBack hears nothing when a move succeeds.* The Result headline is a polite live region (the notes are banners, which already
  are); the progress line is said at first sight, at each tenth, at the end and otherwise at most every 6 s (`ProgressSpeech`). Not
  heard on a screen reader (none on the emulator).
- *P2, README and the Play text said the app never deletes anything.* README.md (the Back up line and the FAQ) and
  docs/play/PERMISSIONS.md (the usage text and Script F) now say the backup never deletes, and that Free up space is a separate step the
  user starts, that moves only photos whose copy was read back and matched, to Trash first, with 30 days. `BackupEntry` (its two
  lines) is left for the cloud merge. For a cloud destination the engine had no value in round 2 (round 3 added `FreeUpRefusal.CLOUD_DESTINATION`, below). The
  `NO_DESTINATION` line no longer says "Back up first", which a bucket user would have read as false: "Back up to a USB drive or a
  memory card first. Free up space removes only photos with a checked copy on one."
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
  started with in this process, or after a restart from the engine's saved choices (round 3, `savedOptions()`); only when none were saved "Favorites and photos in
  private folders are moved too if you chose to check them." (**a count of verified favorites and private items on `FreeUpSummary`
  would let it say what is true when neither is known**).
  Layout: the confirm scrolls, names wrap, a disabled banner action looks disabled (`BannerAction.disabled`), the Cleanup card is
  also there when the analysis failed, leads when there is nothing to clean up and reads its line once for the screen, the card and
  Freed up open once (`launchSingleTop`), and the check's two notifications open Free up space (`AppLaunch.intent(context, route)`,
  one route allowed). Guards: every `.move(` is counted, tick boxes and the kit's dialog are pinned in every file, the harness
  permission (`android:permission="android.permission.DUMP"`) is pinned, no name is cut short, every way to the screens opens it
  once. *Not changed*: "Put them back" is shown while the summary has something in Trash (`s.inTrash > 0`) and the move moved
  something; a count of this move's items still in Trash would make it exact, and the engine has none.

**Round 3 adaptations** (27 Dec, after the merge of `feat/freeup` at fa384010; the engine's list is section 8.2). Each item, what the
screens do now:
1. *`putBack` returns `PutBackResult(back, total, stillInTrash, busy)`.* `FreeUpController.putBack` keeps the result and its "Put them
   back" button while `stillInTrash > 0` or the engine was busy, so a second tap puts back the rest (200 a request); otherwise the
   result is let go as before. The words are `FreeUpText.putBackDone(r)` and say only what its counts say, never "the rest are in Trash"
   (see round 4 for `gone`): "Put back 120 of 200 items. 80 are still in Trash. Tap Put them back again for them." (one: "1 is still in
   Trash. Tap Put them back again for it.") / "Nothing was put back yet. 200 items are still in Trash. Tap Put them back to try again." / "Put back
   120 of 200 items." (the rest changed or are gone) / "Free up space is busy. Try again in a moment." They show on the Result page
   (an INFO note under the headline) and on Choose.
2. *`recover(restoreWith)` raised Android's Restore dialog with no explanation.* The screen passes `null` on every settle, the first
   too (the `recovered` flag and the requests are gone from the controller). The shell's start-up step (`MediaActions`) is the only
   place that asks, and it says why first. `settle()` still skips the call while this process's move runs, which a test pins.
3. *Two new `FreeUpRefusal` values.* `IN_ANDROID_FOLDER`: the engine's words ("This backup folder is inside Android/ on the drive, which
   Android empties with the app it belongs to. Choose another folder for the backup."). `CLOUD_DESTINATION`: "Free up space works with
   a drive backup for now, not with the cloud. Back up to a USB drive or a memory card to use it." Both end in "Back up photos".
4. *`notOffered` covers more.* "N are not offered any more, so they were not moved: since the check they were put in an album, tagged,
   given a date, changed, deleted or put in Trash, or the choices are not the same." (singular and plural).
5. *Freed up names each group by its records' own `destName`.* The newest non-blank `destName` of a group names it, so a renamed or a
   swapped drive is said as it was when its copies were checked. A record from before has "": the backup drive now is named by its
   name now (same target and same volume, so it is the same drive), any other group is "the drive they were backed up to". Never
   today's name for another drive.
6. *Put back left some in Trash: the figure under the headline.* Found on the emulator: after "Put back 200 of 9,790 items" the result
   still said "41.0 GB will be free when Trash is emptied". When fewer items are in Trash than the move put there (`summary.inTrash` in
   `1 until moved`) the line under "Moved N items to Trash." is "40.0 GB is in Trash now. It will be free when Trash is emptied, on
   26 Jan." (`FreeUpText.inTrashNowWillBeFree`). Round 3 compared the journal's whole in-Trash count with the move's; round 4 uses the
   engine's own count (below), and the journal's count only when no put back of this move said one.
7. *Fixtures and the saved choices.* `FakeFreeUpEngine.putBack` returns a `PutBackResult` (`putBackAnswer`, `putBackStill`,
   `putBackTotal`, `putBackBusy`) and has `savedOptions()` (with a gate to test a read that is slow). `trashLook` has a default body and
   the screens do not call it. The controller reads `savedOptions()` once per process, at the first read: it prefills `options` when
   the user has not chosen anything yet, and is what the confirm says was included until a check of this process says otherwise. The
   debug harness's `ScenarioEngine.putBack` returns a `PutBackResult`.

**Round 4 adaptations** (27 Dec, after the merge of `feat/freeup` at 68044db4; the engine's additions are section 8.3, all with defaults):
- *`PutBackResult.gone`* (back + stillInTrash + gone = total). `putBackDone` says each count with its own words and never "the rest": "Put
  back 200 of 500 items. 50 were already gone from Trash. 250 are still in Trash. Tap Put them back again for them."; gone only: "Put back 5
  of 8 items. 3 were already gone from Trash." / "Nothing was put back. 8 were already gone from Trash."; gone and still in Trash with nothing
  back: "Nothing was put back yet. 3 were already gone from Trash. 5 items are still in Trash. Tap Put them back to try again." Only
  `stillInTrash > 0` (or busy) keeps the result and its "Put them back" button; gone alone drops them. Busy says only that it is busy.
  Tests: gone only, gone and still, all three, in the words and in the controller.
- *The figure under "Moved N items to Trash."* uses `PutBackResult.stillInTrash` of the last put back of this move (`FreeUpUi.putBackBatch`
  and `putBackLeft` then, `FreeUpUi.putBack` since round 5; a busy answer keeps the last count). Fewer than were moved: if the journal
  holds no more than those left (`1..left` in Trash) "N GB is in Trash now. It will be free when Trash is emptied, on 26 Jan."; if
  older items are in Trash too the journal's bytes are not this move's (they could even be more than the move's own, so the figure would
  grow after a put back), and the line is only the count: "50 of them are still in Trash." (`PutBackResult` has no bytes). Without a put
  back of this move it is the round 3 comparison of the journal's count with the move's.
- *No "N of M" in the ending of a move.* A photo whose Restore was declined after a late Allow is in no count of the result, so a total
  made of the counts can be one short. The lines say their own counts: "2,000 moved to Trash. 500 items stay on this phone, not moved
  yet." / "Stopped: 4,000 moved to Trash. 5,790 items stay on this phone, not moved yet." (`FreeUpText.total` is gone). The moving line
  "Moving 2,000 of 9,790 to Trash" is the count the move was started with, not a sum of the result, and stays. The headline and the counts
  can still leave that one photo out; the engine's delete confirm and the next start mention it.
- *Nothing to switch.* The screens call none of `putBackChanged`, `putBackAtStart`, `StartUp.putBackAfter`, `START_LINE_MS`,
  `OPTIONS_SAVING` or `choicesEnd` (the shell's start-up step in `MediaActions` uses `putBackAtStart`), and show no Trash note or delete
  confirm of their own (the Trash screen and the viewer use `DeleteNote`, which turns `FreeUpTrashNote.unknown` into the engine's
  `UNKNOWN` words); the harness and the fake engine still answer `trashNote` with null.

**Round 5 changes** (27 Dec, after the review of bb560ae1: 3 P1, 6 P2, P3s; merges of `main` at b49d0395 and of `feat/freeup` at 9e47a831):
- *Merge of main (cloud backup).* `README.md` conflicted in two hunks (the bullet that Free up space is the one place photos leave the phone,
  and the bucket FAQ line): both kept, and the FAQ line now says "Neither backup deletes anything from the phone. Taking backed-up photos
  off the phone is a separate step, Utilities > Cleanup > Free up space ...". `BackupEntry.kt` says the same in the cloud and drive privacy
  texts and the empty state, names the app only through `AppInfo.NAME`, and has a row "Free up space" ("Take photos that are backed up
  off this phone. They go to Trash first.", `FreeUpText.BACKUP_PAGE_ROW`) under a drive destination only, since Free up space works with a
  drive backup only; `AppRoot` passes `onOpenFreeUp`. `CloudText`'s "Nothing is deleted in the bucket or on this phone" (true of the
  backup itself, pinned by `CloudTextTest`) is the cloud branch's and stays; `docs/play/LISTING.md` line 107 is reworded, and its "not a
  cloud service" phrase (the cloud branch's) is stale.
- *P1-1, the words for items no longer in Trash as left.* "N were already gone from Trash" said more than the engine knows (an item can be
  deleted, or taken out and trashed again as something else; the engine counts both as "no longer as left", `gone = total - back - left`). `putBackDone` now uses the
  engine's own words: "N are no longer in Trash as Free up space left them (deleted, or moved there again), so they stay as they are."
  ("1 is no longer in Trash as Free up space left it (...), so it stays as it is."), and the note has an Open Trash button when the page
  has no way to Trash of its own. "Gone" is never said alone.
- *P1-2, the put back state outliving its result.* `FreeUpUi.putBack: PutBackNote(text, batch, left, gone, inTrashAt)` replaces `notice`
  for a put back and `putBackBatch`/`putBackLeft`. The note belongs to the result with its batch: `load()` drops it when the result is
  dropped, and when the journal's in-Trash count is not what it was after the put back (`inTrashAt`, saved after the put back's own read);
  `check()`, `askMove()`, `confirmMove()` and `dismiss()` clear it. A busy answer keeps the last counts. `notice` stays for Back up again.
- *P2-3, the headline's figure.* `FreeUpUi.resultInTrash` is the journal's in-Trash count when the result was first read. If a later
  read differs (a Restore or delete in the Trash screen) and no put back of this move said its own count, the headline stands alone:
  "Moved N items to Trash." and no figure for how much will be free.
- *P2-4.* A result with no answer (`NO_ANSWER`, or items waiting) is dropped once the journal says nothing is moving.
- *P2-5.* A read applies its offer only for the choices now on the screen (`it.options == options`): a slower older read cannot overwrite
  a newer one.
- *P2-6.* `askMove()` reads `engine.savedOptions()` just before the confirm, so its favorites line says what the check used, not what this
  window remembers.
- *P2-7.* Every engine call a button makes is in `launchSafely`: an exception is logged by its class name only, busy is reset and the page
  says "That did not work. Try again."; a read that fails shows Try again when nothing was known; the host's scope has a
  `CoroutineExceptionHandler` that logs the class. The fake engine can throw (`throwOn`): tests for put back, check, try again, back up
  again, the first read, the read after a put back and after a move.
- *P2-8.* The wait for a backup to finish reads again only while the screen is in front (`LifecycleResumeEffect`).
- *P2-9.* The Back up page wording and row (above).
- *P3, all done.* Every button of a note that asks the engine (Try again, Go on, the ending's Move, Go on, Try again, Allow, Back up again) and Put them back is disabled while busy (the buttons that only open a screen are not); the spoken progress ends on the last count (`ProgressSpeech.untilNextMs` sets a
  trailing update); the DONE and STOPPED lines and the headline both use `r.moved`; "Android starts emptying it by itself from <date>";
  no offer is read while a move runs; `seeded` is set only after a read that answered (a cancelled one leaves it to the next); the host
  releases the media-actions requests when its screen leaves (only if they are still its own); both Open Trash buttons are
  `launchSingleTop`; the paused line shows only while a check runs; the month on Freed up is the standalone form (`LLLL yyyy`); the
  Freed up how-to-get-back line names Restore in Trash only (that screen has no "Put them back"); the two tests that could not fail
  (`stopWhenNothingMovesDoesNothing`, `ProgressSpeechTest.theGapIsSecondsNotMilliseconds`) are replaced by tests of behaviour.
- *A notification tap (seen on the emulator).* `AppLaunch.intent` used NEW_TASK and RESET_TASK_IF_NEEDED: with the app running, in front or
  behind, a tap stacked a second `MainActivity` over the first (two entries of one task in `dumpsys activity`), the route working through
  onCreate and not onNewIntent. With SINGLE_TOP added the intent reaches the one instance ("intent has been delivered to currently running
  top-most instance"). The flags are `AppLaunch.FLAGS`, pinned by `AppLaunchTest`; every notification of the app uses them.
- *Engine round 5 (9e47a831).* This file's section 12 is now the engine's list of what is left; the screens' section moved to 13. No
  screen call changed: nothing passes `onFiltered` or `onDeleting` by position, the screens implement no `ActionUi`, and use none of
  `FreeUpScheduler.start(replace)`, `FreeUpRules.replacesCheck`, `firstSentAt`, `putBackAtStart(scope, requests)`. One thing the screens
  say was wrong: `MoveResult.changed` now also counts a changed photo whose Restore was declined, which is in Trash with no checked copy,
  so "N changed since the check and stay on this phone" is now "N changed since the check and have no checked copy now. They are on this
  phone or in Trash." and the Result page offers Open Trash for it (and says nothing of freeing space). No line prints a total that has to
  add up. A changed photo whose row in Trash has no size is not put back and stays in Trash: the engine leaves its record as it was, so the put back counts it as still in Trash (never "gone"; "Put them back" can be tapped again and will skip it as long as its row cannot be read), and Freed up lists only what left the phone (`FreeUpCounts.freed` keeps the `FREED` state), so it is not there either. Its Trash line and delete confirm are the engine's (`FreeUpTrashNote.changed`, `unknown`).

**Round 6 merge** (27 Dec, `feat/freeup` at 03a51c67, section 8.5): the one interface addition is `LibraryPort.deleteIfTrashed`; the
screens, their fakes and the harness implement no `LibraryPort`, so nothing in `ui/freeup` or `src/debug` had to change. What the
screens say for the engine's new behaviour was checked. `NO_ROOM` can now come with counts (a batch's settle goes on with a full
disk, puts changed photos back and ends there, not as `DONE`): the headline says what is in Trash, the ending is the warning "Not
enough room on this phone to keep the list.", no button offers to move again and nothing says done
(`aMoveThatEndedWithNoRoomToKeepTheListSaysSoWithItsCountsAndNeverDone`). The engine's delete-path changes (the Trash read per chunk,
the conditional delete, "X of Y" after the dialog, a `MOVING` record making the confirm's note unknown) belong to the Trash screen's
and the viewer's confirm and are not drawn by these screens. The merge conflicted once, in this file's header paragraph (both sides
kept: section 12 is the engine's list of what is left, section 13 is this one).

**Screens round 6** (28 Dec, after the review of b0e930fd: no P1, six P2 and P3s; the launch flags and the round 5 claims held).
Every fix has a test that fails without it and a mutation.
- *P2-1, the shell's requests.* The host let go of the requests by the `MediaActions` object they came from. A screen composes
  before the one it replaces is disposed, so Ready, Freed up, Back, Move left the Move with no requests and the move ended "Could not
  ask Android". Each composition now has a token (`remember(host, actions)`), `RequestHolder.release(token)` lets go only of what
  that token handed over, and a later take replaces it. `RequestHolderTest` walks Ready, Freed up, Back, Move through the controller;
  the old guard that pinned the `requestsFrom === from` line is now a guard on the token, the keep flag and the main dispatcher.
- *P2-2, a configuration change.* A release does nothing while the activity is being made again (`isChangingConfigurations`: font
  scale, locale, density; not rotation or dark mode, which `MainActivity` declares in `configChanges`) or while a move runs, so a
  move is never left with no requests in the gap. The rule is in `RequestHolder` (`release(token, changingConfigurations)` and a
  `moveRuns` lambda) and runs in `RequestHolderTest`; the host's wiring of the two facts (the lambda `controller.ui.value.move != null`,
  `owner.isChangingConfigurations`, one hold per set of actions, the main dispatcher) is pinned by `FreeUpUiGuardTest` only
  (guard-only: H7 to H10; N12 and the other hold entries are `ShellHold`'s and `RequestHolderTest` kills them), because `FreeUpHost` is a view model that needs a context and a main dispatcher and the project
  has no Robolectric or coroutines-test. A release skipped for a move leaves the old composition's requests (and its activity) in the
  holder until the next screen takes them; the host's scope, and with it the move, ends with the activity. `NoRequests`, what the holder holds when it holds nothing, reports the process's own
  `ProcessDialogs` counts and counts each call as unasked, so the engine sees that no dialog was shown and ends `COULD_NOT_ASK` with
  every photo untouched (`RequestHolderTest` runs the real mover over it). The host's scope is cancelled with the activity
  (`onCleared`), so a move never outlives its activity except across a configuration change. Residual: the unasked count is
  process-wide, so a shell dialog asked in the same instant sees its counter move; the engine compares counts only around its own call.
- *P2-3, a move that throws.* The result stays until Done (`FreeUpUi.moveFailed`; the next read does not drop it) and reads "N more
  items in Trash now." (what the journal holds beyond before the move, never "Moved N"; "Waiting for Android" or "Nothing new was seen
  in Trash." when there is nothing more), with the warning "That did not work. Try again.", Open Trash and Done. No Put them back: a
  move that threw has no batch to put back (the Trash screen has Restore).
- *P2-4, Put them back and photos still being settled.* The result stays while the journal still holds a photo of the move as
  `MOVING` (`summary.moving > 0`), and the note adds "Some photos of this move are still being settled. Tap Put them back again for
  them." with no count (the engine's settle decides, and round 7 settles `MOVING` records at the start of a put back, so the second
  tap finds them). The button count alone is not relied on.
- *P2-5, the privacy pages.* The notifications and background-work rows of the in-app privacy page, `PRIVACY.md`, `README.md`,
  `docs/play/PRIVACY-POLICY.md`, `site/privacy.html`, `site/index.html` and `docs/play/PERMISSIONS.md` (POST_NOTIFICATIONS row, the
  `FOREGROUND_SERVICE_DATA_SYNC` use cases, a new use case 6, Free up space: Check) now name the Free up space check (`FreeUpWorker`,
  a `dataSync` foreground service, notifications 4126 and 4127). Pinned by `PrivacyReportTest` and a new `PrivacyClaimsTest` test
  that reads every one of those files. `docs/models.md` quotes the old words as history and is left alone.
- *P2-6, an unreadable journal.* `freed()` and `noMatches()` catch in the controller (the class only is logged) and return null;
  Freed up and the no-match sheet say "Could not read the list of backed-up photos. Try again." instead of ending the app.
- *P3s, all done.* The host's scope runs on `Dispatchers.Main.immediate` (its Android-settings read moved to `Dispatchers.IO`); the
  journal is read first and the result, its mark and the journal arrive in one change with the figure's baseline; `move` is reset in a
  `finally` (an `Error` no longer leaves the page on Moving with Back blocked); "STILL_MOVING" now says "Some photos are still being
  settled. Android has not answered yet. Free up space settles them when it opens."; the left-alone line says "already in Trash or
  are no longer on this phone"; the Back up page row is hidden for `ON_THIS_PHONE` and `IN_ANDROID_FOLDER`; `AppLaunchTest`'s second assert was deleted rather than replaced (W3 is killed by the first assert and
  `LauncherGlueTest`); the stale KDocs in `ProgressSpeech.kt` and `FreeUpText.putBackDone` are fixed. Skipped: none.
- *Shared files touched:* `BackupEntry.kt` (the row condition), `PrivacyReport.kt` and its tests, the privacy and permission pages
  above, `AppLaunchTest.kt`, and the debug harness.

**Round 7 merge** (28 Dec, `feat/freeup` at 73293d95, section 8.6). The merge conflicted once, in this file's header paragraph (both
sides kept). `LibraryPort.deleteIfTrashed` has no default now: nothing in `ui/freeup` or `src/debug` implements `LibraryPort`, so
nothing changed. A full disk at batch 2 or later ends `NO_ROOM` with the earlier counts and the move id, which the Result page already
draws (round 6 merge). `putBack` settles `MOVING` records first: P2-4 keeps the result until the journal says none are left. A changed
`MOVING` photo is now a `NO_MATCH` with `PHOTO_CHANGED`, which the no-match sheet lists as "Changed while it was checked" (a loose
word for a photo that changed between the check and the move; left as it is). The Viewer's two Delete permanently calls pass
`onlyStillTrashed = true` (`ViewerScreen.kt`, checked after the merge; the third delete there is the separate "remove a missing
file" one and is unchanged by design).

**Screens round 7** (28 Dec, after the review of 6bce4d43: one P1, two P2 and six P3s). It changes some of what the round 6
paragraph above says; where it does, this is the truer one.
- *P1, a move that threw.* The headline was built once from `r.moved` and `r.waiting`, the difference of two reads of the journal, and
  was never compared with the journal again: after an Allow it still said "waiting", after a Restore or an empty in Trash it still
  said "N more items in Trash now", and a settle before the move (`IN_TRASH` turned `FREED`) made the difference 0 and said "Nothing
  new was seen in Trash" while the move's photos were in Trash (so did a failed read after the throw). Now a move that threw has no
  count at all (`confirmMove` gives `MoveResult(NO_ANSWER)`, no `afterFailure`): the headline is "The move stopped with an error."
  and the warning under it "Some photos may be in Trash now. Open Trash to see where they are.", with Open Trash and Done. Only while
  the journal shows `summary.moving > 0` NOW is the headline "Waiting for Android" (the warning then also says the move stopped with
  an error); the page is built again with every read of the journal, so it stops saying it when nothing waits. The page also skips the
  result's own counts for a move that threw (`leftLines`, the "empty Trash" line). `inTrashNowHeadline`, `NOTHING_NEW_SEEN` and
  the "That did not work. Try again." under a thrown move (a sentence with no button) are gone. Tests: the three thrown-move tests of
  `FreeUpControllerTest` change the journal after the throw and read again (Allow, Restore, a settle that empties the baseline, a
  failed read), and `FreeUpPagesTest` builds the page from results that carry counts; each fails against the old headline.
- *P2-1, an ordered map of holds.* `RequestHolder` kept one owner, so Free up space (A), tap the Freed up note, Freed up takes (B), Back
  before the transition ends (A's composition is kept and takes nothing again), B is disposed and its release matched: the holder was
  empty and the next Move ended "Could not ask Android". It is now a map of token to requests in the order taken: `take` puts its
  hold on top and `release` removes only its own. `current` is then the latest hold left; with none left it stays as it was in a
  configuration change or under a running move, and is `NoRequests` otherwise. A release removes the token's hold in every case, so a
  gone activity's requests never come back from underneath. Tests: A, B, release B gives A's requests; the reverse; three holds and a hold taken again; a gone
  activity's hold never returns.
- *P2-2, the check does not ask for notifications.* Round 6 wrote that Check asks (`FreeUpScreen` registers only the location
  launcher; the worker only checks the permission; Back up now, Convert and Scan now do ask). `PRIVACY.md`, `README.md`,
  `docs/play/PRIVACY-POLICY.md`, `site/privacy.html` and `docs/play/PERMISSIONS.md` now say that a Free up space check, a copy from a
  drive and a model download do not ask, and that their notification shows only if notifications are allowed; the Play page lists
  `BackupEntry.kt` (Back up now), not a Free up space screen, as where it is asked. No prompt was added. `PrivacyClaimsTest` reads the
  "when it is asked" cell of each page and fails for a sentence that says a check asks, or that never says it does not.
- *P3-1.* The put back note no longer says "of this move" (the journal's `MOVING` can be another move's): "Some photos are still
  being settled." The tap again is offered only when this tap put some back (`r.back > 0`), so a tap that changes nothing ends the
  result and its button instead of looping.
- *P3-2.* The `finally` of `confirmMove` reads the journal again (`loadQuietly`), so an `Error` does not leave the page on the
  counts from before the move.
- *P3-3.* The round 6 sentence "never left with no requests in the gap" overstated it: the old requests' launcher
  (`rememberLauncherForActivityResult`, `MediaActions.kt`) is unregistered with the old composition, so a batch sent through them in
  the gap cannot show its dialog and the engine counts it as not asked, as it would through `NoRequests`. The skipped release keeps
  `current` from dropping to `NoRequests` and nothing more; `RequestHolder` says so. `RequestHolderTest` now checks that the batch
  after the new screen took over went to the new requests (and the earlier one to the old), compares the count the engine reads
  through the forwarder with one more not asked per call (the old assert could never fail), and puts the process counters back.
- *P3-4.* Freed up and the no-match sheet have no retry button, so they say "Could not read the list. Leave this page and open it
  again." (`COULD_NOT_READ_LIST`; the list is Free up space's own record, not the backup's). Freed up reads the list when it opens and
  again when the journal's freed count changes (`ui.summary.freed`, `ui.loaded`); the sheet reads it once each time it opens
  (`produceState(null)` in `FreeUpChoices`). The Choose page keeps `COULD_NOT_READ` with its Try again button. A guard test pins both
  screens to their words (round 8 gave the sheet words of its own).
- *P3-5.* `docs/play/PERMISSIONS.md` row 6 and use case 6 no longer say a check "never starts by itself": only the tap starts one, a
  check the user started carries on by itself (WorkManager retry after a pause or a stop by the phone or Android) and every run
  goes in the foreground (`goForeground()`), so the section 5 sentence about automatic runs now excepts it.
- *P3-6.* The notifications row and the background row name the same six things on every page (a scan, a conversion, a backup, a
  Free up space check, a copy from a drive and a model download, "a download" in the policy): `PRIVACY.md`, `README.md`, the policy, `site/privacy.html`,
  `site/index.html`, `PERMISSIONS.md` and `PrivacyReport.kt`; `PrivacyClaimsTest` compares them.
- *Emulator, not done:* the lock was held by another builder for the whole 10 minutes the acquire waited (01:42 to 01:52), so the new
  words were checked by the page tests only. A scenario for the reviewer's case A was added to the harness for the next walk
  (`result-threw-waiting` with `--es then ask,confirm`: "Waiting for Android", and 15 seconds later, with no tap, "The move stopped
  with an error."), and `result-threw` and `result-noroom` with `putback` show the other new words.
- *Not done:* the Play page's section 5 still lists six features and does not list Live Text indexing or the copy from a drive,
  which also run as foreground services; they are not Free up space's. Round 7 changed three things on that page: the section 5
  sentence about automatic runs, row 6 and use case 6 (P3-5).

**Screens round 8** (28 Dec, after the review of round 7 at 0eec76e7: one P1 and the code and doc P3s). Where it changes what the
round 7 paragraph says, this is the truer one.
- *P1, a put back note that outlived the photos being settled.* A move can end with its last batch `MOVING`. The first Put them back
  returned 200 and kept the button; the second returned nothing, so the result went and the note read "Nothing was put back. Some
  photos are still being settled.", which `load()` kept for as long as its batch was empty. While photos were `MOVING` the page said
  "still being settled" twice (the note and `STILL_MOVING`), and after the Allow that settled them the note still said it. Now
  `FreeUpText.putBackDone` says "still being settled" only while the result stays (something came back, or something is left to put
  back): a tap that ended the result says only what it did, and the page says the rest once, while it is true. And a note made while
  photos were `MOVING` remembers how many (`PutBackNote.movingAt`, -1 for none): `load()` drops it when that is no longer the
  journal's count, with or without a batch and whether or not the count in Trash changed. A batch note that goes this way leaves the
  result with Open Trash and Put them back (the journal has photos in Trash); an empty-batch note leaves the standing "in Trash"
  note with Open Trash. A busy tap keeps the count of the answer before it, so its note goes the same way. Tests: the second tap of
  `putThemBackWithPhotosStillBeingSettledAndNothingPutBackNeverKeepsTheButton` and of the round 6 settling test says only "Nothing was
  put back." and the page says "still being settled" once; with `moving` at 0 and a read, the note and the words are gone and Open
  Trash is there; the batch-note case (120 back, 80 in Trash, seven settling, then none, the count in Trash unchanged), the same count
  of seven kept, another count dropped, and the busy note.
- *P3-4, a thrown move read from the journal of before it.* `waitingNow` is `summary.moving > 0 && resultInTrash >= 0`: only a read
  after the move sets `resultInTrash`, so when both reads after a throw fail the page says "The move stopped with an error." and not
  "Waiting for Android" from the journal it held before the move. A controller test makes both reads fail with 30 photos waiting
  before the move, then reads again (12 waiting) and expects "Waiting for Android"; a page test pins `resultInTrash` -1 and 0.
- *P3-5, a hold never let go when a composition is abandoned.* The hold was taken in a `remember` and let go only by a committed
  `DisposableEffect`, so a composition thrown away before it was applied left it in the holder to come back from underneath. The hold
  is now a `ShellHold` (`RememberObserver`, in `RequestHolder.kt`): it takes in its constructor and lets go in `onForgotten` and
  `onAbandoned`, asking `owner.isChangingConfigurations` when it lets go. `FreeUpHost.holdRequests` makes it; `takeRequests` and
  `releaseRequests` are gone. `RequestHolderTest` drives it (forgotten, abandoned, an abandoned hold never returns from underneath,
  the configuration question asked at release time); the host's wiring is pinned by `FreeUpUiGuardTest` as before.
- *P3-6, a put back that never ends.* A second tap that put nothing back and left the same ones in Trash (`stillInTrash > 0`,
  `back == 0`, the count the same as the tap before) now ends the result and its button: "Nothing was put back. N items are still in
  Trash. Open Trash to see which are there.", and the standing note has Open Trash. One tap that puts nothing back is allowed (a
  declined request can be asked again), a tap that puts some back, or leaves fewer in Trash, starts again, and a busy tap changes
  nothing of it. `PutBackNote.idle` records the tap that put nothing back. That note says how many are in Trash, so `load()` drops it
  when the journal's count in Trash moves (the user opened Trash and restored or emptied); an empty-batch note that says no count
  ("Put back 200 items.") still stays. The reading of "a tap that put nothing back and changed nothing" is this: the first such tap
  keeps the button, the second with the same count left ends it.
- *P3-7, words.* "Open Trash to see where they are" is "Open Trash to see which are there" (the thrown move's warning). The no-match
  sheet, which is not a page, says "Could not read the list. Close this and open it again." (`COULD_NOT_READ_SHEET`); Freed up keeps
  "Leave this page and open it again." The guard test pins each screen to its own words.
- *P3-8, docs and tests.* The P2-1 sentence about `current` is one sentence now (above); the P3-4 bullet says Freed up re-reads when
  the journal's freed count changes and the sheet reads once each time it opens; `RequestHolderTest` has 14 tests (11 before this
  round; round 7 wrote 10) and the whole count is 278; the "not otherwise touched" sentence names the three things round 7 changed on
  the Play page; the `FreeUpUi.moveFailed` KDoc says what the page does now (no counts; "Waiting for Android" only after a read of the
  journal that shows photos waiting) and `FreeUpHost.releaseRequests` is gone with its KDoc; `RequestHolderTest` no
  longer repeats an assert in `anActivityMadeAgain...`, and `aScreenUnderneathLettingGoLeavesTheOneOnTopItsRequests` takes the screen
  underneath's requests again over the one on top, so it fails on the single-owner holder (its release made the last owner let go).
- *Emulator, not done:* the lock was held by another builder from 01:53 to past 02:40, and three more builders were waiting for it, so
  the 10 minutes of waiting ended with no lock (other acquire scripts were waiting too; the lock directory may be stale) and the new
  words were checked by the page and controller tests only. The debug build
  was made (`:app:assembleDebug`, rc 0). For the next walk: `result-threw-waiting` with `--es then ask,confirm` ("Waiting for Android"),
  `result-threw` ("The move stopped with an error." and "Open Trash to see which are there."), and `result-noroom` with `then
  ask,confirm,putback` (the put back note, and a second tap that puts nothing back); the stalled words need a fake engine that
  answers none back twice, which the harness does not have.

**Screens round 9** (28 Dec, after the review of round 8 at 6b944e9b: one P1, one P2 and three P3s). Where it changes what the round 8
paragraph says, this is the truer one.
- *P1, photos of the move in Trash with no Put them back.* Two routes. (a) A move that ended with its last batch `MOVING`: tap 1 put
  back 200 and said to tap again, tap 2 returned nothing, so the result went, and when the batch settled into Trash only the standing
  "in Trash" note was left. (b) `load()` let a result go once nothing was `MOVING` when it had ended with no answer or had photos
  waiting, even when it had moved some: after two batches, the first allowed and the second waited out, a late Allow ended "Moved 200"
  with its button and its note, with the photos in Trash (with or without a tap on Put them back first). Now (1) that clause of `load()`
  applies only to a result that moved nothing; (2) the lines that say Android has not answered ("Android has not answered yet. ..." and
  "N are waiting for Android. ...") are dropped once a read after the move (`resultInTrash >= 0`, as for `waitingNow`: the summary
  from before the move says nothing of what waits) shows no photos for it (`summary.moving == 0`), since after the Allow they are false; (3) a put back with photos being settled always keeps the result (`more` includes `unsettled`). When that tap
  has nothing for another tap to do (nothing came back and nothing is left in Trash, or it gave the same answer again) the note says so
  (`PutBackNote.waits`): Put them back is shown but dead (`PageAction.enabled` is false, and `putBack()` returns) until the journal's
  count of photos being settled moves, which drops the note (`movingAt`) and gives the button back. Each tap after that needs a change in
  the journal, so it cannot loop. The round 8 rule that ended the result on a tap that put nothing back while photos were being settled
  is gone (that was the bug; a tap that put nothing back with photos still in Trash and gave the same answer twice, with nothing being
  settled, still ends it), and `putBackDone` says "still being settled" whenever the journal holds photos so, because the result is
  always there then (the page does not show its standing note under a result, so it is not said twice). A batch note that goes with
  the count leaves the result with Open Trash and Put them back for every result that moved photos under a batch, not only `DONE` and
  `NO_ROOM` (a thrown move has no batch, so it never offers Put them back). Left as it is: after a late Allow the headline still says "Moved 200 items to Trash." while 400 of the move are in
  Trash (the sub-line under it drops, as it does for any change in Trash since the move); no new figure was added. Tests: route (a) is the second tap of
  `putThemBackWithPhotosOfTheMoveStillBeingSettledKeepsTheResultAndSaysSoWithoutACount` (result kept, "Nothing was put back. Some
  photos are still being settled.", the button dead and a tap on it asking the engine for nothing, then the batch settles and the
  button is live); route (b) is two new controller tests (`NO_ANSWER` with 200 moved and 200 waiting, then the Allow lands, with and
  without a put back before it) and a page test (`noAnswerAndWaitingAreSaidOnlyWhile...`).
- *P2, a working Put them back ended.* The engine returns the same answer (back 0, the same count left) for a Trash row that cannot be
  read, a Restore the owner declined and a dialog that never opened. `putBack` now reads the shell's `answered` and `unasked` counts
  before and after the engine call: a tap that sent a request (an answer, or a dialog that could not open) is never stalled, so two
  declines in a row keep the button. A tap is the same answer only with the same back, the same left and the same count of photos
  being settled as the tap before, and no request sent by either tap: the note of a tap that sent a request carries no back count
  (`PutBackNote.back` is -1), so no tap after it equals it, and a third tap may raise a working dialog. Tests: three declines, two
  dialogs that could not open, a tap with no request (button kept), then another with none (ends it); a change in left with the same
  journal count, and in photos being settled, is not the same answer. Residual: a dialog left unanswered for the whole wait moves no
  count, so it reads as no request, and two of those in a row with the same answer end the button; with the real engine a full disk
  stalls one tap later than in the tests, since its first tap does a real restore.
- *P3-1, the note and the page read different journals.* `putBack` read the journal once for the note and `load()` read it again
  inside the same tap, so an Allow landing between the two dropped the new note at once. It now reads once (`loadQuietly`) and makes
  the note from the summary the page holds, with `inTrashAt` (the stamp after the read is gone) and `movingAt`, which is set exactly
  when the words say photos are being settled, which is whenever the journal holds photos so (a note that says nothing of them is not
  tied to them). Test: the journal changes after its first read and the note is still made, with seven, from that first read.
- *P3-2, an endless button on a full disk.* The engine counts rows already out of Trash as back and writes nothing while the disk is
  full, so every tap returns the same back with the batch still `MOVING` (section 12 has the observation; the engine was not touched).
  The same back, left and photos being settled with no request sent is the P2 rule's stalled tap: the words stop inviting another tap
  and the button is dead until the journal's count moves. Test: two taps with `putBackAnswer` 200 and 200 `MOVING`.
- *P3-3.* `PutBackResult(0, 8, 0, gone = 0)` in `FreeUpTextTest` (an answer the engine cannot give: back, left and gone must add up to
  the total) is `gone = 8`, and the settling words are pinned for the answers the engine can give. The same shape was wrong in five more calls
  there (`PutBackResult(0, 8, 3)`, now `(0, 3, 3)`: the words do not use the total when nothing came back), in a `(5, 8, 0)` that
  the valid `(5, 8, 0, gone = 3)` already covers (removed), and in a controller test that set `putBackTotal = 200` with 120 back and
  nothing left (it sets `putBackGone = 80` now and the note says so). The busy note keeps the previous answer's `movingAt` on purpose:
  it is the stall baseline and carries `left`, so it goes with the answer it carries.
- *Emulator:* walked on emulator-5556 under the lock (asked for at 03:35, had it by 03:41, released at about 03:44; font scale, night mode and
  stay-awake are as found and the screenshots are deleted). `result-noroom` with `then ask,confirm,putback`: "Put back 200 items.
  Some photos are still being settled. Tap Put them back again for them." with Put them back live; with `putback,putback` the second tap
  gives the same answer with no request, and the page says "Put back 200 items. Some photos are still being settled.", with Open
  Trash, a greyed Put them back and Done. `result-threw` shows "The move stopped with an error." and "Some photos may be
  in Trash now. Open Trash to see which are there." Not walked: the late Allow (no scenario for it) and the stalled Trash words.

**Screens round 10** (28 Dec, after the review of round 9 at 45d53db0). The last round for this area: every review found the same family,
a result dropped or kept at the wrong moment around a late Allow, so this round deletes more than it adds. It does not go as far as "a
result with a batch is never dropped by `load()`": one is still let go once the journal holds no photo in Trash and none being settled, since
keeping it then would leave "Moved N items to Trash.", "To get the space now, delete them in Trash." and Open Trash on a page whose photos all left Trash
(Restored or deleted in the Trash screen), and stopping that would take more page rules, not fewer. Where it changes what the round 9
paragraph says, this is the truer one.
- *P1, a one-batch move with no answer lost its Put them back.* 200 or fewer photos, `NO_ANSWER`, `moved` 0, `waiting` 200: the late
  Allow settles them into Trash, and `load()` dropped the result (nothing moved, nothing `MOVING`), so only the standing "in Trash" note
  was left, and the button needed `r.moved > 0` anyway. The rule is now one line and shorter than before: `load()` keeps a result while
  a move runs or threw, or the journal holds photos `MOVING` or in Trash, or it moved nothing and waited for nothing (a no, a stop,
  "could not ask": the page says what happened until Done). The second clause of round 9 is deleted. A result that waited for an answer
  and moved nothing is let go only once the journal holds nothing at all (`aResultThatEndedWithNoAnswerIsOverWhenNothingWaitsAndNothingCameToTrash`).
  Put them back is offered when the result has a batch, it moved some or waited for an answer (`waited`: `NO_ANSWER` or `waiting > 0`) and the
  journal holds photos in Trash or `MOVING`. Once a read after the move shows that nothing waits (`settledLate`) the headline "Waiting for
  Android" is replaced by "Some photos may be in Trash now. Open Trash to see which are there." (`FreeUpText.MAY_BE_IN_TRASH`, the words
  of a thrown move), with Open Trash as the primary button and no "has not answered" line; before that read it still says "Waiting for
  Android". Tests: the late Allow of a one-batch move keeps the result and its button
  (`aResultThatEndedWithNoAnswerKeepsPutThemBackWhenTheLateAllowLandsAndPutsItsPhotosInTrash`), a result that settled into nothing is over,
  and the page test `aMoveThatGotNoAnswerAndMovedNothingOffersPutThemBackAndSaysWhereToLookOnceItsPhotosSettled`.
- *P2, an untrue figure under the headline.* Two batches of 200, the second allowed late, the first put back and the second declined
  leaves 200 in Trash, which is what `resultInTrash` was, so the page took the Trash as unchanged and said the first batches' bytes
  and date under "Moved 200". A result whose waiting photos settled counts as changed (`settledLate` joins `changedSince`), so the
  figure is gone, and a line says what is true: "The ones that were waiting for Android are settled now. Open Trash to see which are
  there." (`WAITING_SETTLED`, under a headline that moved some; under "Some photos may be in Trash now" it would say it twice). Test:
  `aLateAllowOfTheSecondBatchLeavesNoFigureOfTheFirstBatchsBytesAfterAPutBackOfOnlyTheFirst`.
- *P3.* (1) A stalled tap with `back > 0` (the rows were already out of Trash and nothing could be written) said "Put back 200 items."
  with the disk full; it says "200 items are out of Trash." now (`putBackDone`, `stalled`). (2) "Tap Put them back again for them" was said
  while the rest were still being settled, which a tap cannot put back: it says "Put them back again once they are in Trash." (the words
  were kept rather than dropped: they tell the owner what the next tap is for). (3) The dead button had no hint, and `followMoving` ends
  after about 3 minutes (45 reads, 4 s apart; the dialog lives up to 10): the note says "Open Free up space again in a few minutes."
  when the button waits (`waits`, passed to `putBackDone`). (4) The line for a result that waited and now has nothing waiting is the
  P2 line above. The settling words by case: the tap put some back and was not stalled, "Put them back again once they are in Trash as they were moved." (round 13: a waiting photo that lands changed is filed as changed and Put them back leaves it, so the words promise only the ones that land as they were moved);
  the button waits, "Open Free up space again in a few minutes."; otherwise only "Some photos are still being settled.".
- *Same class, not ranked.* `locationAnswered(granted)` let go a `LOCATION_ACCESS_LOST` result whatever it had moved: it keeps one that
  moved some or left photos waiting, so Put them back stays (the note "Allow photo locations first" and its button stay under it
  until Done; section 12). Go on, Try again and Move N still drop the result at the ask (`askMove`): keeping it until the confirm is
  accepted needs `stepOf` (RESULT outranks READY), the note and `cancelMove` to change together, which is more than a few lines, so it is
  in section 12 as a residual with the other four listed there.
- *Emulator:* walked on emulator-5556 under the lock (taken at 04:40, released a few minutes later; the font scale, night mode and stay-awake
  were not changed, the screenshots are deleted). The harness scenario `result-noanswer` is now one batch of 200 whose Allow lands 15
  seconds later (it had no batch and an empty journal, which the new rule rightly lets go at once). First the page says "Waiting for
  Android", "Android has not answered yet. ...", "200 are waiting for Android. ...", a live Put them back and Done; after the Allow it
  says "Some photos may be in Trash now. Open Trash to see which are there." as the headline (long for that type size: four lines at
  normal font), Open Trash, Put them back and Done, with no "has not answered" line; Put them back then shows "Put back 200 items."
  over the Free up space page. `result-noroom` with `then ask,confirm,putback`: "Put back 200 items. Some photos are still being
  settled. Put them back again once they are in Trash." with Put them back live; with `putback,putback`: "200 items are out of
  Trash. Some photos are still being settled. Open Free up space again in a few minutes." and a greyed Put them back. Not walked: the
  location Allow with a kept result (no scenario).

**Screens round 11** (28 Dec, the words round, after the reviewer's audit of the Free up space screens against the code, findings
freeup-1 to freeup-24; each was checked in this tree before it was changed, and every changed sentence was checked against this
document and the engine). Done, in the order asked:
- *freeup-5 (P1), changed photos.* The note sits right under the headline in the warning tone (`NoteTone.WARNING`), before every other
  note: "N photos changed after their copies were checked. Any of them in Trash has no checked copy. Restore them in Trash before Trash
  is emptied." (singular variant). It does not say "Put them back", because that would be false: `putBack(batch)` acts on `IN_TRASH`
  rows and a changed photo is a `LEFT / CHANGED_WHILE_MOVED` row (section 12). The old changed line in `leftLines` is gone and the
  "delete them in Trash" line is not shown while any photo changed.
- *freeup-6, Empty Trash.* Ready no longer has "Empty Trash..." anywhere. The line is now "To get the space now, delete them in Trash.
  Emptying Trash also deletes anything else in it." on the Result, the standing in-Trash note and the card ("X in Trash. Delete them in
  Trash to free the space"); it is not shown after a put back or beside changed photos. Open Trash stays the way on, with no Empty
  button. *Primary button (my judgment):* on a clean result Done is the filled primary and Open Trash and Put them back are outlined,
  so the accent does not lead to the one step that cannot be undone; where the page itself sends the owner to Trash (changed photos,
  a move that threw, photos that settled late) Open Trash stays the primary.
- *freeup-1, 2, 3, 4, 18, Ready and Choose words.* Ready says "Move sends these N photos and videos on this phone to Trash. They stay
  there 30 days and you can put them back. When Trash is emptied, <drive> holds the only copy. Keep it safe." (singular variant; the
  sentence "Nothing happens until you tap Move" is dropped); the button is "Move N items to Trash"; the only-copy line and the Choose
  card note are no longer quiet text; the confirm body is three short paragraphs (Trash for 30 days and put them back; the drive then
  holds the only copy; the checked and favorites lines); the card says "About X is backed up on <drive>. Check the copies to free it.".
- *freeup-7, 8, 9, 15, stopped and waiting words.* A move that threw says "The move stopped." and a note that says an error stopped it,
  that some photos may be in Trash and that this page cannot tell which, with Restore in Trash as the way (the id is not exposed: section
  12). Failed writes have words of their own for the check (`CHECK_NO_ROOM`) and the move (`MOVE_NO_ROOM`, which says the photos not
  moved stay on this phone). "N photos are waiting for Android's answer. If its dialog is open, answer it. This page looks again by
  itself for a few minutes. They are on this phone or in Trash." (`followMoving` reads for about 3 minutes, so the sentence is time
  bounded); the Open Trash action there only when nothing is in Trash yet. "Android has not answered yet. This page looks again by
  itself for a few minutes."
- *freeup-10, 11, after a put back.* With some of the move's own items still in Trash the headline is "N items are still in Trash.",
  with what will be free (when the journal agrees) and "9,790 were moved to Trash." under it; "all put back" is not used (the note's
  counts are not cumulative and photos may still settle). The put-back line says what could not be put back and why ("they were deleted
  from Trash, or put there again later. A deleted one has its only copy on <drive>, as last checked.").
- *freeup-12, the Moving note* ends "Stay on this screen: leaving it or the app stops the move after the batch it is on." (true of
  `FreeUpScreen`; nothing is claimed about the screen turning off).
- *freeup-14, a result kept through the ask.* `FreeUpUi.held` (section 12): Cancel at the confirm brings the Result page back.
- *freeup-16, 17, 19, 20, 21, 22, 23, 24.* Dates read "will be free when Trash is emptied. Android starts emptying Trash by itself from
  D." and "checked until D, 8:00 AM"; the "backed up too recently to check" row gets a quiet how-to under Stays; a blocked page with
  nothing the owner did wrong (no destination, a cloud destination, the drive is this phone) is neutral, a running backup or a vault
  import is info, the rest warning; Stop is an outlined button on Checking and Moving; Freed up moves the "what is lost" paragraph under
  the first section, labels its rows with the muted colour, gives the second drive's heading more room, says "left Trash by D" and
  offers "Open Drives and folders"; labels "See them" and "Open Back up"; "Waiting for the backup to finish. This page looks again by
  itself."; a queued check says "Waiting to start" and why; "Android's confirmation could not be shown. Try again."; and the
  harness scenario `result` now reaches a real Done result with `--es then ask,confirm` (freeup-24).
- *Skipped, and why.* freeup-13 (the age choice cut off at font scale 2.0): done by fix/ux3 in the shared `SegmentedChoice`, which this
  round may not edit. freeup-22 in part: the EmptyState component is a `fillMaxSize` scrolling composable and cannot sit inside the
  LazyColumn the pages are drawn in, so only its words changed. The headline "Moved N items to Trash." after a late Allow, and
  after a put back that leaves none while photos settle, stays (section 12).
- *Emulator.* Walked on emulator-5556 under the lock (28 Dec, about 6 AM IST; the font scale, night mode and stay-awake were not
  changed, the screenshots are deleted, the lock is released). The debug build of this round's code was installed over the one there (the build found was not put back). The Ready page (`result-changed` before the ask):
  "Move sends these 9,790 photos and videos on this phone to Trash. ...", the button "Move 9,790 items to Trash". `result` with `then
  ask,confirm`: "Moved 9,790 items to Trash.", "41.0 GB will be free when Trash is emptied. Android starts emptying Trash by itself from 27 Jan.", the line "To
  get the space now, delete them in Trash. Emptying Trash also deletes anything else in it.", then Done as the filled button with Open
  Trash and Put them back outlined. `result-changed`: the warning "18 photos changed after their copies were checked. ..." in the
  warning colours straight under the headline, no delete line, Open Trash filled. `result-threw`: "The move stopped." and the note
  with Restore as the way, Open Trash filled. `result-declined`, then Move and Cancel on the confirm (its three paragraphs read as written):
  the "Nothing was moved." page came back with its Move button (the held result). `moving`: an outlined Stop and the note ending
  "Stay on this screen: ...". `freed-two-drives`: "left Trash by 28 Dec", "Open Drives and folders", the lost paragraph under the first
  section. Not walked: the late Allow, the stalled put-back words, `result-noroom`, the Choose card and the blocked tones (page tests
  only), and font scale 2.0.

**Screens round 12** (28 Dec, the last round for this area, after the review of round 11 at 8f47ccfc: one P1, seven P2, seven P3). Where it
changes what the round 11 paragraph says (the changed warning's words, tone and accent button, the order of the buttons, the date lines, the
no-answer and still-moving words, the thrown move's note, the Moving note, the Ready sentence), this is the truer one. Prefers deleting
claims to adding them: each sentence below was checked against the engine.
- *P1, Put them back is not promised for what it leaves in Trash.* "Put them back puts back this move's photos that are in Trash as they
  were moved." under the late-settled headline and in the line under "Moved N items to Trash.", plus "It does not put back the changed
  ones." when `changed` is above 0 (section 12 for the two paths). Page test: changed 1, moved 200, waiting 200, batch "m1", nothing
  moving, `resultInTrash` 0.
- *P2-1, the changed warning sends to Trash for photos mostly on the phone.* It says "N photos changed after their copies were checked, so
  they have no checked copy. They are on this phone, or in Trash if their Restore was declined. Free up space asks to put the ones in Trash
  back when the app next starts. To do it now, Restore them in Trash." (Reworded in round 13: "if they could not be put back" and "the next
  time the app opens", see below. "Asks to put back", not "puts back": the shell says why and then Android's own dialog comes up unless
  media management is allowed, and the owner can decline it.) Restore in
  Trash stays in the words although the Trash screen does not mark which photos they are: it is the only way to do it at once, and a
  changed photo has no checked copy, so looking for it is worth the owner's trouble; the thrown move's note dropped the same sentence
  because there nothing was known to be wrong with any photo. Open Trash is the outlined button, Done the accent, since nothing says
  they are in Trash. Not built: a button that calls `recover(requests)` (a new action, controller path and tests; no new features).
- *P2-2, a put back that ends the result wiped the warning.* The result is kept while it has more to put back (its own warning stays);
  when the put back ends it, the note says the warning again (`PutBackNote.changed`, taken at the tap, because the read after it can let
  the result go first) in the warning tone.
- *P2-3 and P2-4, the held result.* `settleConfirm` and `keepResult` (section 12): one helper used when the confirm closes for any
  reason and by `load()`. Cancel reads the journal again. Tests change the journal while the confirm is up (a late Allow, Trash emptied,
  some restored, a refusal, the copies gone, a check that starts).
- *P2-5, the screen turned off.* Kept on while Moving; the Moving note says leaving it, leaving the app or turning the screen off stops
  the move after the batch it is on.
- *P2-6, opposite advice.* The standing in-Trash note leaves out "To get that space now, delete those photos in Trash. ..." while a put
  back's note stands (it says "Restore in Trash puts them back"). Section 13's earlier line that it is not shown after a put back is true
  now for the standing note as well as the result's.
- *The button after a refusal.* Go on, Move and Try again under an ending line look off while the engine refuses the drive (section 12:
  the held result made the tap do nothing, which round 11's did not).
- *P2-7, Done leads.* Put them back, Open Trash, then Done (filled) last: `FreeUpBlock.Buttons.primaryLast`, set when the accent is Done.
  Where Open Trash leads (an error, photos that settled late) it is drawn first and Done is last as before.
- *P3.* (a) the thrown move's note no longer says "Restore there puts photos back" (the Trash screen shows days left per tile but
  Free up space's photos are not marked, so the sentence cannot be done for this move's alone: dropped). (b) One instruction for a wait:
  "Android has not answered yet. Open Free up space again in a few minutes." and the still-moving note ends the same way; the claim
  that the page looks again by itself is gone from both (it is true for about 3 minutes only; the backup wait line, which loops for as
  long as the screen is in front, keeps it). (c) A second tap on Move or Go on before the choices came back returns early. (d) The date
  lines say "Android deletes these items by itself from D." (the earliest of Free up space's items; the standing note says "those
  photos"). (e) The card says "X in Trash. Delete those photos in Trash to free the space" (round 13: "X of photos in Trash. ..."). (f) Ready says "Move sends up to N photos
  and videos on this phone to Trash" (the last look before the request can keep some), and for one "unless something changed since its
  check". (g) The cancelled-confirm tests are rewritten and a test pins that Done during the confirm brings nothing back; `held = null`
  is no longer set in `confirmMove` (the `move != null` guard in `settleConfirm` does that, a test holds the move to see it).
- *Emulator.* Walked on emulator-5556 under the lock (28 Dec, about 7 AM IST; font scale, night mode and stay-awake not changed, the
  screenshots deleted, the lock released); the debug build of this round's code was installed over the one there (the build found was
  not put back). `result-changed` with `then ask,confirm`: the warning in the warning colours straight under the headline with both
  places and the next start, then Put them back, Open Trash (both outlined) and Done filled at the bottom; the date line "Android
  deletes these items by itself from 27 Jan.". `result`: "To get the space now, delete them in Trash. ...", then Put them back,
  Open Trash, Done (filled, last). `moving`: the note ending "leaving it, leaving the app or turning the screen off stops the move after
  the batch it is on."; `dumpsys power` shows a `SCREEN_BRIGHT_WAKE_LOCK` from the window manager for the app while Moving (none
  on `ready`, none after the app was stopped). Not walked: the release when the step changes (the harness's Moving scenario never
  ends; the guard test pins `onDispose { view.keepScreenOn = false }`), the held result's cancel (round 11's walk stands; the
  controller tests cover the new closes), and font scale 2.0.

**Screens round 13** (28 Dec, the last round for this area, after the review of round 12 at 364d0b3a: one P1, two P2, P3s; Release 14). Where
it changes what the round 12 paragraph and section 12 say, this is the truer one. No new feature: each item is a word that was untrue or
a path that lost something.
- *P1, "declined" was one of three causes.* `MoveResult.changed` counts every changed photo still in Trash after the move's Restore request
  (`FreeUpMover.kt`): a dialog that was declined, one that could not open, and one nobody answered within the wait (the screen went off, or
  the app was left, during a batch). The warning says "It is on this phone, or in Trash if it could not be put back." and for several "They
  are on this phone, or in Trash if they could not be put back." It says "asks to put it back the next time the app opens" (the app's
  name through `AppInfo.NAME`) instead of "when the app next starts": section 12 says when the ask really runs (the next creation of the
  shell activity in a process that has not offered yet; a return from Home asks nothing).
- *P2-1, a move refused at its start no longer takes the earlier result's Put them back.* With the drive unplugged `offer()` still
  answers (it ignores `NOT_CONNECTED`), so Go on stays live and the confirm comes up; the move then ends `DESTINATION_GONE` with no batch.
  `confirmMove` keeps what the ask put aside until the move returns. A result with an empty batch and `moved`, `waiting` and `landedEarlier`
  all 0 (the engine makes the batch id after its early returns), from a move that did not throw, did nothing: the earlier result comes back
  through `settleConfirm` and `keepResult`, judged by the journal read after the move, and the ending (`FreeUpText.moveEnded`) is a
  notice. Any other result, a thrown move and a move with nothing held are as before. Section 12's claim that "the drive gone" leaves the
  page not Ready was wrong and is corrected there.
- *P2-2, the settling words promised Put them back for photos it may leave.* "Some photos are still being settled. Put them back again
  once they are in Trash as they were moved." (a waiting photo that lands changed is filed changed, and Put them back takes only rows that
  landed as moved).
- *P3.* (1) The button under an ending that looks off (Go on, Move, Try again while the drive is refused) now has its reason in a note
  under the ending: the Blocked page's line for the refusal (`FreeUpText.refusal`, same tone), or "Could not read the list. Leave this
  page and open it again." (the existing no-button sentence) when `couldNotRead`, which counts as refused too (the confirm used to close
  at once under a button that looked live). No note beside the permission button of a lost location access (its button is live), and none
  where no button is offered. (2) Cancel reads the journal first and closes the confirm with that read, so the result that comes back is
  never judged by the old figures for a moment; a read that fails closes with the old summary. The confirm is still up during the read
  (a hop to IO on the phone), so the page is busy meanwhile: a tap on Move to Trash then starts nothing, and a second Cancel is ignored. (3) `HeldResult.result` can be null: a put
  back note that ended the result (with its changed warning) is put aside for the confirm and comes back at Cancel on Ready. (4) The docs
  of the start-up ask are corrected (section 12). (5) The round 12 quote of the warning says "asks to put". (6) The standing note and the
  card say "X of photos in Trash.", so "those photos" has something to refer to when the delete sentence is left out, or on the card.
  (7) A source guard pins `ButtonsColumn` drawing the primary last when `primaryLast` (turning that line off removed Done from every
  result page with every JVM test green). (8) The keep-on writes `true` only while Moving and lets go only if that effect set it, so the
  viewer's keep-on (a playing video, the same root view) is not cleared by this page.
- *Emulator.* Walked on emulator-5556 under the lock (28 Dec; font scale and night mode not changed, the screenshots deleted, the lock
  released); the debug build of this round's code was installed over the one there. `result-changed` with `then ask,confirm`: the warning
  in the warning colours under the headline reads "... They are on this phone, or in Trash if they could not be put back. Free up space
  asks to put the ones in Trash back the next time Photos opens. To do it now, Restore them in Trash." ("Photos" is the app's name
  now), then Put them back and Open Trash outlined and Done filled last. `moving` with `then ask,confirm`: the app's window has
  `KEEP_SCREEN_ON` and `dumpsys power` shows the window manager's `SCREEN_BRIGHT_WAKE_LOCK` for the app; on `ready` and on the result
  the window has no `KEEP_SCREEN_ON`. Not walked: the reason note and a refused move (the harness's scenarios cannot unplug the drive; the
  page and controller tests cover them), the release when the step changes (the Moving scenario never ends; the guard pins the effect), and
  font scale 2.0.
- *Not done, not asked.* The start-up ask is still not offered from Put them back, and a changed photo that landed late stays outside the
  warning (section 12).

**Tests** (`app/src/test/kotlin/com/markfoundry/gallery/ui/freeup/`, 333 after screens round 13): `FreeUpTextTest` (32, every sentence and
plural), `FreeUpPagesTest` (85, every step, refusal and failure state), `FreeUpControllerTest` (152, on `FakeFreeUpEngine` which records
every call and can run a hook at each read of the journal), `FreeUpFoldersTest` (5), `FreedListTest` (16), `FreeUpUiGuardTest` (20),
`ProgressSpeechTest` (6), `RequestHolderTest` (14) and `FreeUpRowTest` (3), plus the new routes in `RouteTest`, `AppLaunchTest`
(3), `BannerActionTest`, and `PrivacyReportTest` and `PrivacyClaimsTest` (19) for the privacy pages. Whole suite at round 4: 466 result files, 4,808 tests, 0 failures, 10 skipped; at
round 5 (with `main`'s cloud backup and the engine's 9e47a831): 493 result files, 5,275 tests, 0 failures, 10 skipped; at
round 6 (the engine head 03a51c67): 493 result files, 5,285 tests, 0 failures, 10 skipped; at screens round 6 (the final engine head
73293d95): 495 result files, 5,308 tests, 0 failures, 10 skipped (the ten are `ml` tests that skip unless a model file is on the machine). Screens round 7 ran only filtered classes (`ui.freeup.*`, `PrivacyClaimsTest`, `settings.*`), 266 + 19 + the settings tests, all green (the count written here then, 265, missed one `RequestHolderTest` test); screens round 8 ran only `ui.freeup.*` and the guard classes, 0 failures; screens round 9 ran `ui.freeup.*` (288) with the round 8 guard classes (402 tests in 25 classes), 0 failures; screens round 10 ran `ui.freeup.*` (295) with the same guard classes (409 tests in 25 classes), 0 failures; screens round 11 ran `ui.freeup.*` (307) with the same guard classes (430 tests in 25 classes), 0 failures, and then the whole chain once, `./gradlew :app:testDebugUnitTest :app:assembleDebug` in the worktree: 505 result files, 5,474 tests, 0 failures, 10 skipped (the ten `ml` tests), the debug APK built, exit code 0; screens round 12 ran `ui.freeup.*` (323) with the same guard classes (446 tests in 25 classes), 0 failures, and the whole chain once on the branch after merging `integ` (round 11 and fix/ux3), run in the worktree because `~/markLab/gallery/tmp/check.sh` does `cd ~/markLab/gallery` (the main checkout): 507 result files, 5,530 tests, 0 failures, 10 skipped, the debug APK built, exit code 0; screens round 13 ran `ui.freeup.*` (333) with the same guard classes (456 tests in 25 classes), 0 failures, and the whole chain once in the worktree (`./gradlew :app:testDebugUnitTest :app:assembleDebug`, the branch already had `integ` at cc82f474): 507 result files, 5,540 tests, 0 failures, 10 skipped, the debug APK built, exit code 0.
**Mutation pass** (`tools/freeup/mutate_ui.py`, 246 edits after round 5 in the controller, pages, words, folders, freed list, guards,
the launch route and the wiring, same method as `mutate.py`; 110 of them were the first pass): the first pass (94 edits) left 11 loose (an old stop stopping the next move, the move's starting
total, `Done` not closing the confirm, the Move button live while busy, Put back after a move that moved nothing, the "always
stay" line, the Back up now button when only Trash is left, "albums" in that line, a redundant condition on the still-moving
note, and two equivalent ones); each got a test or a simplification and was killed on the second pass. The emulator walk then found
three things the tests did not (a duplicate Freed up button, a waiting note and a user's own "no" shown as warnings); each got a
test and a mutation (P31 to P33). Round 2 added P34 and X21 to X27; the review of this work added C32 (the check starts with the options the page shows), X28, X29, F8 and F9 (Freed up says the day their copies were checked, never that the copy is there now). Round 3 changed or added R1 to R24 (round 4 reworked R9 to R11, R20 to R24, X19, X37, X38, dropped X16, X21 and X22 with `FreeUpText.total`, and added S25 to S37), C18, C25, C35, C47, X24, X31, X37 and P36: three survivors of the first runs got a test (C35, `settle` under our
own move; R21, `0 B is in Trash now`; R8, a late read of the saved choices replacing a check's own) and all are killed. Round 5 reworked 18 entries whose code moved (C4, C5, C17, C23, C27, C33, C47, X19, X38, P29, P38, R4, R19, S25, S26, S28, S29, S35) and added 34 (T1 to T7 words and the way to Trash, L1 to L3 the put back note tied to its result and journal, H1 and H2 the headline figure, C48b the no-answer result, O1 to O8 reads, failures and cancellation, N1 to N13 the P3s; B2 to B4, the Back up page, came with the merge of `main`); the first run of the 52 changed or new left six alive (O5, O7, O8, N2, N8, T7), each got a test and all are killed; W3 (the launch flags, run on `AppLaunchTest` and `LauncherGlueTest`) and T8 to T10 (the disabled buttons) came after and are killed too. The whole pass (246 edits, one at a time, alone) was then run on the final merged tree: 241 killed, 5 alive. C49, R6 and R8 (what the check was started with and the last choices, which the confirm now also reads from the engine at the ask, so the tests passed through the fake engine alone) got tests of the fallback when the engine cannot say them (the fake's slow read now answers with what it held when it began) and are killed. Alive, by reading: C9 (`requestStop` with no move sets a
flag that `confirmMove` resets before the next move), P8 (`MoveEnd.DONE -> r.notMoved > 0` against `true` in `canMoveAgain`: equivalent, not unasked. The DONE ending has a line only when
`notMoved > 0`, and `endActions` is reached only through that line, so whenever `canMoveAgain` is asked for DONE both versions return true), and C2 (`move != null` inside the confirm: the confirm cannot be up while a move runs; the guard test pins the line).
**Screens round 6 mutation pass.** `mutate_ui.py` has 282 entries (284 edits) after screens round 6: 36 new (H3 to H12 the requests
holder and the host, K1 to K10 the thrown move, the put back with photos still being settled and the unreadable journal, G1 to G9 the
words and pages for them, B5 to B7 the Back up row, W4 to W7 the privacy pages) and 13 rewritten because their code moved (C22, C23,
C27, C33, C41, C47, P5, P6, S28, S35, B2, N11, N12). Every entry was run, one at a time and alone, in pieces on the tree as it grew
(all 281 before the last change, which moved the release rule into `RequestHolder`); the entries on the files that change touched (H, N11,
N12, U) were run again after it. Result: 280 killed, 2 alive and equivalent (C9 and P8, as above; C2 is killed now). Guard-only, by the
source text pinned in `FreeUpUiGuardTest` and nothing else: H7 to H10 and N12 (the host's wiring, see P2-2), and U10. Two of the new
edits (K4, K5: the journal beside the result, the figure's baseline) survived the first run, because a flow collector on an unconfined
scope is handed only the last of two quick changes; the test now records the page at each read of the journal
(`FakeFreeUpEngine.onSummary`) and both are killed. U10 (the debug manifest's DUMP permission, read by a guard test as a plain file)
showed a false survivor: Gradle does not see that file as an input of the test task and skips the task as up to date when the other
inputs match its last run; the entry now names its test class so the task always runs, and the result is a kill. K1 to K10 and H11 were
first named F1 to F10 and H1 and collided with older ids, so they were renamed.
**Screens round 7 mutation pass.** `mutate_ui.py` has 299 entries (the machine was shared, so only what changed was run): C41, C42 and O8
are gone (they mutated `afterFailure`, which is gone), C22, C23, P34, N11, K7, G1, G2, G3, G6, G7 and W4 to W7 were rewritten for the new
code, and 20 are new (M1 to M14: the finally's refresh, counts given to a thrown move, the holder's order, a take that does not move to
the top, a release under a move that keeps the gone screen's requests, the put back's button and its words, the page's counts and "empty Trash" line for a thrown move, the two unreadable-list
screens and their words; W8 to W13: a page that says Check asks, the landing page without the conversion, the policy without the
backup, the Play page listing a Free up space screen, PRIVACY.md without its "do not ask" sentence, the in-app row without the copy from
a drive). Run, one at a time and alone: M, G, K, H, W, L and S, plus N11, N12, C22, C23 and P34: 82 entries, all killed, none alive; the 17 on
`RequestHolder` (H, M3, M4, M14, N11, N12) ran again after its last change. The other 217 were not run: their code did not change,
their anchors still match once, but four thrown-move tests were rewritten, so an older entry that only one of those killed is not
verified this round.

**Screens round 8 mutation pass.** `mutate_ui.py` has 321 entries. Run, one at a time and alone: 98 (the put back, the thrown-move
headline, the hold and the words: C47, H1 to H12, K1 to K11, G1 to G9, M1 to M15, N11 to N17, L1 to L4, P43, P44, R1 to R3, R9 to R11,
R19, R23 to R25, S25 to S45, T1, T2, X45 to X48). 20 of them were rewritten because their code moved (C47, R1 to R3, S28, S35, N12,
M6, M12, H8, H9, K7, K8, G1 to G3, G7, M7, L1, L2; N12, H8 and H9 now name `ShellHold` and `holdRequests`) and 22 are new (N14 to N17
the hold's observer, M15 and X45 to X48 the words, K11, R25, S38 to S45 and P43, P44 the put back's drop, stall and the read after a
throw, L4 the stalled note's count in Trash).
First run (97 entries): 95 killed, 2 alive. S39 (a busy tap forgetting the count of photos being settled) got a test. M7 became
equivalent: the first branch of the settling `when` now returns nothing for a tap that put nothing back and left nothing, so
`r.stillInTrash <= 0` in the branch after it could not be reached with `back == 0`; it now mutates the last branch to offer a tap
again for photos being settled when something is left in Trash. Both are killed. A review of the work found that the stalled note, the
first empty-batch note to say a count in Trash, outlived that count; `load()` now drops it (L4 is that) and the 54 entries on the put
back and its words ran again on the new code: all killed. One more entry written with them, L5 (a note of another batch kept beside a
result), was removed: the state it asks for cannot exist, since a new move and Done both clear the note, so the `result.batch ==
n.batch` clause of `load()` is defensive. The other 223 entries were not run: their code did not change and their anchors match once
(every anchor of the 321 matches exactly once), but several put back tests were rewritten, so an older entry that only one of those
killed is not verified this round.

**Screens round 9 mutation pass.** `mutate_ui.py` has 339 entries, and from this round it waits (two minutes at a time) before each
Gradle run until the one-minute load is under 8 and at most one Gradle Test Executor is running. The first sweep of the round ran
before that gate existed: it ran 124 entries one after another while the load reached 7 with three test executors on the machine, and
its interrupt did nothing (a background job ignores SIGINT), so it ran to the end; later sweeps waited as needed. Run, one at a time
and alone: 125 distinct entries (C17, C20, C21, C48b, C50, C51; R, S, L, K, M, G, T; P43 to P48; X45 to X48). 24 of them were rewritten
because their code moved (C20, C21, C48b, R1 to R3, S35, S38 to S40, S42 to S45, L3, M5, M8, K1, K6, K7, G3, G7, X45, X46; five of
those, S40, S42, L3, P45 and G10, again for the stall rule) and 18 are new (C50 and C51, the dead button's guard and the result that
moved something; G10, P45 to P48, the lines that say Android has not answered and the button looking dead; S47 to S57, the requests
sent, the same answer, the dead button and the single read). Survivors, each handled: S44 (the same answer ignoring what is left)
needed a test where the engine's left changes and the journal's count does not; M9 (a thrown move listing its result's counts) no longer
showed in the test, since `waiting` is zeroed when nothing is `MOVING`, so the result in that test carries a count that is not gated;
S47 (the same answer ignoring that this tap sent a request) needed a tap with no request followed by one that declines. All three are
killed. S46 (a busy answer losing `waits`) was written and removed: a busy answer cannot follow a note that has `waits`, since the tap
is refused before the engine is asked. The other 214 entries were not run: their code did not change and their anchors match once
(every anchor of the 339 matches exactly once), but several put back tests were rewritten, so an older entry that only one of those
killed is not verified this round.

**Screens round 10 mutation pass.** `mutate_ui.py` has 362 entries (339, 23 new, Q1 to Q19 and Q21 to Q24; Q20 was written and removed
with the clause it guarded). Nine were rewritten because their code moved (P5, P6, P35, C46, C48b, C51, K1, K8, K11). Run, one at a time
and alone behind the load gate: 72 entries, Q20 among them (the 9, the 24 new, and the 39 whose anchors sit on or next to a line this round changed:
C17, P7, P27, P29, P34, C45, P45 to P48, X37, X45, X46, R9, R19, S29 to S31, S35, S38, S39, S51 to S55, T4, O1, T6, T7, M7 to M10, K7, G4,
G6, G7, G10). 66 were killed at once. Six survived and each was handled: Q3 and Q4 (a result that moved nothing, with photos waiting or with
no answer, kept for ever once the journal is empty: the new controller test runs a no-answer result with nothing waiting and a stopped
one with five waiting), Q6 (a location Allow letting go a result that has photos waiting: a new controller test), Q8 and Q9 (the Put
them back offer for a no answer alone and for waiting photos alone: a new page test) and Q20 (the settled line after a thrown move:
a thrown move's result moves nothing, so `r.moved > 0` already keeps the line away, and the clause `!ui.moveFailed` was deleted rather than
tested). The re-run of those and of Q18, Q19, P5 and P6 killed all. The other 291 entries were not run: their anchors match exactly once
and their code did not change, but a test that only an older entry killed may have changed meaning.

**Screens round 11 mutation pass.** `mutate_ui.py` has 393 entries (362, 31 new in family V: the held result and its restore, the changed
warning's place and tone, the accent button on a clean result, the headline after a put back, the blocked tones, the outlined Stop, the
how-to under Stays, the queued reason and the joins of lines; 50 older ones that were rewritten or sit next to lines this round changed: C6,
C27, C33, K8, K11, P5 to P7, P21 to P23, P29, P31, P35, P36, S26, S30, S31, S33, S34, S37, G3, G6, G9, T1, T5, N3, X6, X12, X13, X17, X25, X26,
X42, X44, X48, Q7 to Q19 and Q23). Run, one at a time and alone behind the load gate: 81 entries (the 31 new and those 50), then 47 more older ones
chosen because this round changed the tests that killed them (the buttons and the Trash line: P25, P34, X9, X18, M10, G4, G5, T2 to T4,
T6, T7, P32, P33, X10, X23, X24, X27 to X29, N4, P37, P8; the confirm and the put back in the controller: C1 to C3, C8, C34, K1; the
put-back and result words: S25, S27, S32, S36, X37, R10, R23, Q21, Q24, M7, M8, G7, G1, M9, X20, X38, X41, X43). 79 of the 81 were
killed at once; Q17 survived (a late Allow with a put-back note that lost some: the note carried a second Open Trash beside the
button) and was killed after a page test for it, and V6 did not compile as first written (a nullable left unchecked), was rewritten to keep
the check and add an always-false clause, and is killed. Of the 47, 44 were killed at once. P8 survives and is equivalent (recorded in the round 5 and 6 passes:
whenever `canMoveAgain` is asked for DONE both versions return true). M10 and G4 survived for a reason of this round: the
test that killed them found a digit ("30 days") in the old delete line, which the new line "To get the space now, delete them in Trash."
does not have, so the thrown-move page test now asserts that line is absent and that a put-back note there has no second Open Trash;
both are killed. Ten entries fail only on their anchors (W4 to W13: the privacy pages and docs that other builders changed in `main`; not
this round's and left as they are). The other 255 were not run: their anchors match exactly once and their code did not change, but a
test that only an older entry killed may have changed meaning, as the M10 and G4 case shows.

**Screens round 12 mutation pass.** `mutate_ui.py` has 420 entries (393, 27 new in family Z: the held result's restore and its rules,
a second ask, the changed line of a put back, the standing note, the order of the buttons and Done last, what Put them back covers, the
changed warning's places, the Ready "up to", the screen kept on, the button that opens the confirm while the drive is refused, and the words of
the waits and the dates). Twenty-nine older ones were rewritten because their code or words moved (C4 to C6, C17, C34, P25, X6, X13, S40,
S42, S57, B2, B3, H2, N1, N3, T5, K1, K8, K11, Q1, Q23, V2, V3, V5, V6, V17, V23, V28). Run, one at a time and alone behind the load gate: 109 entries (the 26 first new, the 28 first rewritten, the rest of
family V, and older ones on the buttons, the confirm and the put back words whose tests this round changed). 106 were killed at once.
Three survived and each got a test: C4 (an ask with nothing checked: `settleConfirm` closes the confirm anyway, so the early return
only shows in what the ask would have changed, the engine's saved choices; the test now sets them), V5 (a held result brought back
without the baseline of its figures: the test reads `resultInTrash` after Trash changed), and Z1 (a held result brought back without
the journal's rules: Cancel's own re-read hid it, so a test closes the confirm by a refusal in a read where a late Allow landed).
All three are killed. A late change (the warning says the app "asks to put back", and the button after a refusal) added Z27 and the N1 rewrite; Z27, N1 and the entries on the changed words (Z17, Z18, Z20, T5) were run again and are killed. Z21 and Z22 (the screen kept on) are killed only by the source-text guard `theScreenIsKeptOnWhileMovingAndLetGoOtherwise`, not by behaviour (a Compose effect has no JVM test); the wake lock on the emulator is the behaviour check. Ten entries fail only on their anchors (W4 to W13, as in round 11). The other 299 were not run.

**Screens round 13 mutation pass.** `mutate_ui.py` has 452 entries (420, 32 new in family Y: a move refused at its start and each condition that
says it did nothing, what it says and what it brings back, Cancel's read and its order, the put back note that is put aside, the keep-on,
Done drawn last, the reason under an ending, the busy page during Cancel's read, and the words of the changed warning, the settling
sentence and the Trash size). Eight older ones were rewritten because their code or words moved (C6, P33, Q24, Z3, Z17, Z18, Z21, Z22). Run,
one at a time and alone behind the load gate: 54 entries (the 32 new, the 8 rewritten, and 14 older ones on the same code and words: C4, Z1,
V5, Z9, Z24, Z25, N1, N3, Z26, Z27, T5, K8, K11, Q23); the cancel ones (C6, Z3, Y12 to Y14, and Y30 to Y32) were run again after the
review of this round added the busy page and moved their anchors. All were killed on the first run, none survived (Y30, the busy page,
is killed by the test the review asked for: a Move tapped from inside the journal read). The tests for Y10, Y12 and Y13 read the page at the second read of the
journal after a move or a cancel, because the read that follows puts the page right whatever the first change did, so the end state alone
cannot tell them. Y15 to Y18 and Z21 and Z22 (the keep-on written only while moving, let go only by the effect that set it, and Done drawn
last) are killed only by the source-text guards `theScreenIsKeptOnWhileMovingAndLetGoOtherwise` and
`theButtonsColumnDrawsThePrimaryLastWhenThePageSaysSo`, not by behaviour (a Compose effect and a column have no JVM test); the wake lock on the
emulator is the behaviour check for the first. The `onFailure` of `cancelMove`'s launch is not reached by a test: the block cannot throw (the
summary read catches its own failures), and it only closes the confirm and lets go of busy. Ten entries fail only on their anchors (W4 to W13, as in round 11).
The other 388 were not run.

**Debug harness** (`src/debug` only, never in release; the release manifest has no entry for it): `FreeUpHarnessActivity --es probe
screens --es scenario <name> [--es then check,ask,confirm,stop,choose,tryagain,show]` draws the real screens over `ScenarioEngine`,
which answers a named scenario and never opens MediaStore, a drive or a backup file; its scenario names are in the activity's
header. Screens round 6 added the scenarios `result-threw` and `result-noroom`, the probe `host` (`--es scenario host-ready`: the real
`rememberFreeUpHost` and `FreedEntry` over one `rememberMediaActions`, swapped as navigation does, whose Move asks the real requests for
one request on an item no library has and logs only whether it found requests) and the probe `backupcfg --es tree <uri>|clear` (sets or
clears the emulator app's own backup destination, logging booleans only; used to see the Back up row). A guard test checks that neither file is in `src/main` and that the manifest entry is the debug one.

**Seen on the emulator in screens round 6** (28 Dec, emulator-5556 under the lock, the debug build; font scale, night mode, stay-awake and
the app's own backup destination were changed and put back, and the screenshots were deleted): `moving` with `then ask,confirm` in light,
dark and at 1.3x font ("Moving 2,000 of 9,790 to Trash", the bar, Stop, and "Each photo is checked once more before it moves, so the
number can drop. Android may ask you to allow it. Leave these photos as they are until this is done."; read from screenshots, since
uiautomator returns no tree while the bar animates); `result-threw` at 1.3x ("120 more items in Trash now.", the warning "That did not work.
Try again.", Open Trash and Done, no Put them back); `result-noroom` in dark ("Moved 400 items to Trash.", "800 MB is in Trash now.", "Not
enough room on this phone to keep the list.", Open Trash, Put them back, Done), and with `putback` the note "Put back 200 items. Some
photos of this move are still being settled. Tap Put them back again for them." with the result and Put them back still there. P2-1: the
probe `host` (Ready, tap the Freed up note, Back, Move 9,790 to Trash, confirm) logged "the move found requests=true" and the page said
"Moved 1 item to Trash."; the same again after a font scale change had made the activity again (the page and its state were kept, the
requests were found; that does not reach the gap P2-2 covers, a move running across the recreation, which only the JVM tests cover). The Back up row in the real app (Settings, Back up photos) with `backupcfg`: shown for a card tree in light and dark;
absent for a folder on the phone (the existing "on the phone itself" note is there instead) and for an Android folder on a card. Not seen:
TalkBack, a real notification tap, a configuration change while Android's own dialog was up (the harness's request is cancelled at once),
Freed up with a list that cannot be read (JVM tests only), a real drive, and the owner's phone or any real phone.

**Seen on the emulator in round 5** (emulator-5556, the debug build, harness, light, normal font): `result-putbackgone` with `then
ask,confirm,putback`: "Put back 9,000 of 9,790 items. 200 are no longer in Trash as Free up space left them (deleted, or moved there
again), so they stay as they are. 590 are still in Trash. Tap Put them back again for them.", one Open Trash (the primary button, none on
the note), Put them back, Done, and "2.4 GB is in Trash now. It will be free when Trash is emptied, on 26 Jan." under the headline; and
`result-changed`: "18 changed since the check and have no checked copy now. They are on this phone or in Trash." with Open Trash. The
real app (not the harness) was started and then sent `am start` with the launch intent's flags, in front and behind: the old flags left two
`MainActivity` entries in one task, SINGLE_TOP left one ("intent has been delivered to currently running top-most instance"). Not seen:
the Moving page again (the run stopped at the confirm; the trailing spoken progress is Compose-only), the Back up page row (it needs a
drive backup, and the real app on the emulator has none), TalkBack, the new lines in dark or at a large font.

**Seen on the emulator in round 4** (emulator-5556, debug build, harness, light, normal font): `result-rest` ("2,000 moved to Trash. 7,790 items
stay on this phone, checked until 28 Dec, not moved yet." with "Move 7,790 to Trash"), `result-stopped` ("Stopped: 4,000 moved to Trash.
5,790 items stay on this phone, checked until 28 Dec, not moved yet." with "Go on"), and `result-putbackgone` (back 9,000, gone 200, still in
Trash 590: "Put back 9,000 of 9,790 items. 200 were already gone from Trash. 590 are still in Trash. Tap Put them back again for them.", the
button still there, "2.4 GB is in Trash now" under the headline). Not seen on the emulator, JVM tests only: older items in Trash beside the
move's own (the count-only line), a busy put back, and the engine's real `PutBackResult`.

**Seen on the emulator in round 3** (API 35, emulator-5556, the debug build, harness scenarios, light, normal font): the two new
refusals (`blocked-clouddestination`, `blocked-inandroidfolder`: the words fit, one button "Back up photos"), a result with items no longer
offered and a late landing (`result-late`), a put back that leaves 9,590 in Trash (`result-putbackrest` with `then ask,confirm,putback`: the
note under the headline, "Put them back" still there, the headline's figure is what is in Trash now; the first walk showed the stale
"41.0 GB will be free" and led to item 6), and Freed up with two drives (`freed-two-drives`: "On Backup SSD" from the current drive
for records with no name, "On Old memory card" from the records' own `destName`, "Open Old memory card" on its rows). Not driven: dark
and large-font renders of these, the engine's real `putBack` and `savedOptions` (the harness has no saved choices), TalkBack.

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
policy), and the card with a drive set up (in the real app there is none). (The Back up page said then that the app "never deletes anything
from this phone"; round 5 fixed that wording and added the row, below.)

## 14. Free up space for the bucket (F1, branch `feat/free-up-bucket`)

Built 30 Dec 2026 off `main` 9ba97219 to sealed-bucket/spec/CLOUD_DELETE.md sections 11, 12.1 and 13.2, in Kotlin against today's version 1 cloud code,
through the cloud package's facade: a later switch of that engine to Rust changes nothing here. It never writes to the bucket.

**Where.** Utilities > Cleanup > Free up space (and the Back up page's row), the same screens and engine as for a drive. With a bucket as the
destination the refusal page is replaced by the flow; `FreeUpUi.bucket` gives the screens the words of `BucketText` (13.2).

**The pieces.**
- The package's half, `backup/cloud/library/CopyCheck.kt` (`CopyCheck.of`, `CopyCheck.refusalOf`): one read-only session over
  `Repository.checkReader` (no share writer in it) that opens on an unmetered network only, reads `repo.json` and `k`, then every index
  segment fetched now (no cache); `verify` (guards 3 to 6, with guard 5's read-back of the content, `CopyReadBack`), `look` and `lookAfter`
  (a `HEAD` of each object whatever the list says).
- `freeup/BucketCopies.kt`, the only Free up space file that names any cloud code, the package's or the app's own (the restore's scheduler,
  for `restoreRunning`; `BucketReadOnlyTest` holds that): the destination's stamp (`place`, from the saved secrets, no request), the probe for
  `refusal()` (marker and `k`, no index), and sessions (`open`) behind `BucketSession`. `freeup/BucketCopyReader.kt` is the second
  `CopyReader`; with `HashedLook` the mover's looks compare the hash too.
- `FreeUpDestination` of a bucket: the cloud target id and `repo:<repository stamp>`, no tree, no volume (`FreeUpRules.destinationOf`).
- Refusals, in 13.2's order (`FreeUpRules.bucketRefusalOf`): no consent (from the destination), photo access, photo locations, the Vault,
  a backup or a restore running, an unmetered network (`BUCKET_OFFLINE`), then the bucket's answer (`BUCKET_WRONG_KEY`, `BUCKET_NEWER_FORMAT`,
  `BUCKET_OTHER_BACKUP`, `BUCKET_REPOSITORY_DAMAGED`). Damage or a newer line in the list is found when the check's worker opens its session
  (`BUCKET_LIST_DAMAGED`, kept on the page until Try again, as `NOT_CONNECTED` is).
- Rules that differ from a drive's: no volume rules, no `COPY_JUST_WRITTEN` (a bucket's copy is not read back from the phone's memory), a
  file whose row is of another size or time is `CHANGED_SINCE_BACKUP`, an entry without a checksum is `NO_CHECKSUM`, "Back up again" is
  not offered, and the Trash screen's permanent delete note does not look at the bucket: it says "They were verified against their
  copies in your bucket on <date>. Your cloud is not looked at for this." (`FreeUpTrashNote.bucket`, never "Looking at" or "not
  connected").
- The move: a session of its own; before each batch the new segments and a `HEAD` of each object with the checked size and hash; the
  same look again right before Android is asked (after the photos' second read), where the 24 hours of the check are checked again too:
  a photo whose check is older by then is not sent and is counted apart ("2 were checked more than a day before Android was asked, so
  they were not moved. Check them again."), while the others still go, each looked at and its hash compared. A read of the new segments
  that fails part way keeps nothing of it (a segment counts as read only once every new one is fetched and merged), and a request for
  the list that failed spoils the session: no later look of it vouches for a copy (`look` says "not checked" for each; `lookAfter` says
  it for one whose `HEAD` finds the right length, and still says missing or another size when its `HEAD` finds that), so no batch moves
  against a list it may not have read whole (a gate that refused before asking spoils nothing: the next read asks again). After each batch (and before the first) `AfterMoveLook`: a `HEAD` of every photo of the bucket in Trash with no look since it
  got there (`FreeUpRecord.lookedAfter`: the batch's own, a late Allow's, one a kill left), whatever the list says. One whose copy is gone
  or changed is filed under its own move's `<move>/gone` (`FreeUpMover.goneBatchOf`). The journal counts them (`FreeUpSummary.copyGone`,
  whatever the backup goes to now), so "Put them back" for exactly those (`FreeUpAction.PUT_BACK_GONE`) is offered on every page, after a
  restart and after a switch of the backup too, and no page invites emptying Trash while they stand. The Cleanup card says so too ("2
  photos in Trash are no longer in your cloud. Open to put them back."), and a put back's line for a deleted one says its only copy is "in
  your bucket, as last verified".
- A look after the move that cannot be made (no unmetered network) is never silent: those photos stay pending (`FreeUpSummary.notLookedAfter`),
  the Done page and the others say "3 photos in Trash could not be looked at in your bucket after their move, so whether their copies are
  still there is not known. Look again on Wi-Fi, or put them back on this phone.", with no invitation to delete, a "Look again" button
  (`FreeUpAction.LOOK_AGAIN`: `AfterMoveLook.again` over a session of its own, so it works with nothing left to check) and a "Put them
  back" for exactly those (`FreeUpAction.PUT_BACK_UNLOOKED`, `FreeUpMover.putBackNotLooked`, whatever their batch). Its answer never
  vouches for one it could not look at ("1 is no longer in your cloud. 2 are in your bucket. 3 could still not be looked at. Look again
  later, on Wi-Fi."); those of a bucket or key the backup no longer uses are said to be so, with Put them back. When no look could be
  made it says why (`LookAgain`): busy ("Free up space is busy with your cloud. Look again when it has finished."), no room, no Wi-Fi,
  the bucket not reached, and for an answer no later look changes (the list damaged, a newer format, the repository damaged, no consent,
  another key or backup) the bucket's own words and "Whether their copies are still there cannot be told now: put them back to keep
  them on this phone.". The next check's session (`FreeUpWorker`, under the engine's hold) looks at them too, and so does a later move
  that has something to move. The Trash confirm says it ("Its copy could not be looked at in your bucket after
  the move."), with a drive's photos too, and Freed up says "They were verified in your cloud on <date>. The copy of 1 of them could not
  be looked at after its move." instead of "They are in your bucket".
- A bucket, or a key, the backup no longer uses (another bucket, the same one under another key, a drive now, none): Freed up names it
  "In the cloud they were backed up to", says "They were verified in the cloud they were backed up to on <date>. Your backup no longer
  uses that bucket or key, so this phone cannot look at them." and "A photo already emptied from Trash is only in that bucket, under the
  key it was backed up with: this phone cannot restore it now." (no Cloud library); the Trash confirm says "in the bucket they were backed
  up to" and "Your backup no longer uses that cloud or key, so it is not looked at." (`FreeUpTrashNote.elsewhere`: target and stamp).
  One rule says which photos those are (`FreeUpCounts.elsewhere`), for Look again, the summary, the Trash confirm and Freed up alike.
- The backup's own bucket when the phone cannot use it now (consent off, the saved key, a newer format, a folder or endpoint it cannot
  use: `FreeUpRules.refusedOf` gives a `RefusedBucket`, its target and why) is still "your bucket", never one the backup no longer
  uses. A photo under another key of it counts as its own: no key can be told while it cannot be used. Look again says why in the
  backup's own words for it (for the consent: "Cloud backup is not allowed. ... Allow this bucket in Back up photos, then back up
  again.") and "Whether their copies are still there cannot be told now: put them back to keep them on this phone."; the Trash
  confirm says "They were verified against their copies in your bucket on <date>." and "Your bucket cannot be used now: cloud backup
  is not allowed. Allow this bucket in Back up photos." (for any other reason "Your bucket cannot be used now. Open Back up to see
  why."); Freed up shows them first, under "In your bucket", with "They were verified in your cloud on <date>.", the same line, and
  "A photo already emptied from Trash comes back from the Cloud library once your bucket can be used again, if your backup still uses the key
  it was backed up under: pick it and use Restore." (the key cannot be read while the bucket is refused, so a photo moved under an older key
  of the same bucket counts as the bucket's and is told that condition)
- Photos in Trash of a bucket or key the backup no longer uses (`FreeUpSummary.goneElsewhere` and `notLookedElsewhere`,
  `FreeUpTrashNote.goneElsewhere` and `notLookedElsewhere`) are never said to be in "your bucket", whatever the backup goes to now: the
  card says "1 photo in Trash is no longer in the cloud it was backed up to. Open to put it back." (for a drive's backup too), the
  pages "... are no longer in the cloud they were backed up to as they were checked, ...", the Trash confirm "1 of these has no copy
  in the cloud it was backed up to: ..." and, among a drive's photos, "1 of them could not be looked at in that bucket after the
  move.". With some of them among the backup's own the line says "the cloud they were backed up to", which is true of both. When
  every photo not looked at is of such a bucket no look from here can help: the page says "3 photos in Trash could not be looked at in
  the cloud they were backed up to after their move, and your backup no longer uses that cloud or key, so whether their copies are
  still there cannot be told from here. Put them back on this phone." and the card "... Open to put them back." (the Look again button
  stays, and says the same).
- Off the move's result the gone note has no list to point at: "1 photo in Trash is no longer in your cloud as it was checked, ...".
  A bucket's gone photo among a drive's in a delete no longer keeps the drive's copies from being looked at.
- The Trash screen's permanent delete confirm never vouches for a photo whose copy was not found after its move: "1 of these has no copy in
  your bucket: it was not found there after Free up space moved it here. Deleting it is permanent, and nothing can bring it back." Freed
  up lists such photos apart ("Not in your bucket": "They cannot be restored from your cloud or from this phone."), never as in the bucket.
- **The read-back (round 5, 31 Dec).** The check proved structure, not bytes: a `HEAD` of the right length, the first 2,088 bytes and the
  index's own hash. Now `CopyCheck.verify` reads the copy back from the bucket (the restore's windowed reader, `CloudChunks.window`, every
  answer a `206` of exactly the range, every chunk opened with its own counter and tag): an object of up to 32 MiB of content whole, and the
  SHA-256 of its plain bytes must be the entry's, which `FreeUpChecker` then compares with the file's own hash read fresh on the phone (the
  drive's rule of section 2: the bytes read back equal the phone's bytes). A bigger object (a video) is spot-checked: its first and its last
  chunk opened (the last carries counter `n - 1` and the last flag, so the object is whole, of one write, under this key), unless the new
  Choose switch "Check videos in full" (off by default; `FreeUpOptions.checkVideosInFull`, kept with the choices, a choice saved before it
  reads as off) has it read whole too. A tag that does not pass, other bytes, a short or other answer, or leaving the unmetered network
  keeps the photo (`NotSame` or `NotChecked`); nothing is trashed on doubt. Unmetered only, as the whole check is. Stop, and leaving the
  unmetered network, are asked before each window of 8 MiB of a read-back: either ends the check there (`STOPPED`, `DESTINATION_GONE`),
  never files the photo as "Could not be checked". The rule is by size, so an image over 32 MiB (a RAW, a panorama) is spot-checked too, and
  the words say "item". The words, for sign-off:
  - Choose, under Check with your bucket: "The check will download about 1.2 GB from your cloud to read the copies back." (said before
    the check, never as progress; `CopyReadBack.bytesFor` of each item not checked as far as the choices ask) and, when some are
    spot-checked, "3 items over <32 MiB in the app's size words> are spot-checked: their first and last parts are read back. Turn on Check
    videos in full to read them whole." Then: "Uses Wi-Fi only, never mobile data. If Wi-Fi drops while a copy is read back, the check
    stops and that copy is not counted as checked. Nothing is removed in this step."
  - The switch: "Check videos in full", "Off: an item over <32 MiB> (a video, mostly) is spot-checked by its first and last parts. On: all
    of it is read back."
  - The move's confirm, from the records of what moves (`FreeUpSummary.verifiedSpot`), never one phrase for all: "Each one was read back
    from your bucket in full and matched this phone's file." when none was spot-checked; else "2 were read back from your bucket in full
    and matched this phone's file. 1 item over <32 MiB> was spot-checked: its first and last parts were read back and matched this phone's
    file there, and the checksum your backup recorded matched the whole file. Its middle was not read." Then "Your bucket is looked at
    again just before and after each batch."
  - After a check that left long reads for the foreground: "2 items over <32 MiB> were not read in full yet: a read that long runs only
    while the check shows its notification, until it ends. Check again with this screen open." (the same words whether Android refused the
    foreground or the cap of runs was reached: `runAttemptCount` counts every retry of the work, the pacer's and a backup's too)
- **How far each copy was read (round 6, from the Opus review of rounds 4 and 5).** Turning on Check videos in full did nothing for items
  already checked: the check, the offer and the move took any record of the last 24 hours, and the record did not say whether its copy
  was read whole. Now `FreeUpRecord.readLevel` (`WHOLE`, `SPOT`, `NONE`; kept as `readLevel`) is written by every check (a drive's copy is
  always `WHOLE`; a bucket's from `CopyCheck.readBackOf`), and `FreeUpRules.isValid(..., inFull)` takes a `SPOT` record only while the
  switch is off, in the checker (so it reads it again, whole), the offer (counted as not checked, its full download in the line), the
  summary (the Move button) and the move (both looks) alike. **A record kept by a build before this reads as `NONE` and is never a check:
  it is checked again, not trusted** (recovery drops such a `VERIFIED` record; its photo is a candidate again). Move to cloud shares
  `isValid`: its check opens with `inFull` false and writes `SPOT` records, which F1 with the switch on does not take.
- **The spot check compares bytes too.** The read-back of a spot-checked copy kept nothing of its first and last chunks, and what matched
  the phone's file was the checksum the backup recorded. Now `CopyCheck.readBackOf` gives each part's content offset, length and the
  SHA-256 of its plain bytes, and `FreeUpChecker` reads the phone's file at the same offsets (a second read of two chunks, inside the
  row's bracket): other bytes there are `COPY_DIFFERENT`, a file that cannot be read `PHOTO_NOT_READ`. The middle is still not read; the
  words say so.
- **A long read in the background.** With the switch on, a whole read of an item over 32 MiB (1.8 GB at 3 MB/s is ten minutes) can
  outlast plain background work, and a restart reads it from its first byte. Such items are checked after the others, only while the
  check runs in the foreground (`setForeground` allowed), and not after `FreeUpLimits.LONG_READ_TRIES` (3) runs of the same check
  (`FreeUpRules.longReadsNow` and `retryForLongReads`, round 7, with a test of their own; a retry for a busy engine counts as a run); those
  left are counted (`CheckResult.waitingLong`, the work's `waitingLong`, `FreeUpCheckState.waitingLong`) and said after the check, and
  their records are not touched (they stay to be checked). A read is not resumed inside an item.
- Owner decisions for the read-back, taken 31 Dec ("recommended answers are fine"): **no mobile data ask** (Wi-Fi only stays; the Choose
  note says so, and that a drop during a read-back stops the check with that copy not counted as checked); **progress per item** only (a
  long full read of a video shows no movement until it ends); and instead of a second download per batch, **the `ETag` compare** (round 6):
  `CopyCheck.verify` keeps the provider's `ETag` of the bytes it read back (every answer of one read-back must give the same one, else the
  copy is not checked; `CopyCheck.tagOf`), the checker writes it on the record (`FreeUpRecord.copyTag`, kept in the list as `copyTag`), and
  every `HEAD` of the move, before each batch, right before Android is asked and after it, compares it (`HashedLook`'s `tags`,
  `CopyCheck.look`/`lookAfter`): another one keeps the photo (`COPY_DIFFERENT`), so a copy written again between the check and the Trash
  request with other bytes of the same length never lets its photo go. A provider that gives no `ETag` on reads, and a record from before
  tags were kept, fall back to the length and the list (as before; `BucketEndToEndTest.withAProviderThatGivesNoTag...`); a tag kept and a
  `HEAD` with none is not checked. Assumption, not verified on B2: the same `ETag` on a ranged `GET` and a `HEAD`; a provider that differs
  fails closed: every copy reads as changed at the move's first look, every photo stays, and the lines say "1 stays on this phone: at
  the last look, its copy in your bucket was gone or had changed since it was checked." (round 7: these lines, the gone-after-move,
  card and Look again lines no longer say a copy of another length or tag has "no copy there"; it may still be in the bucket). To verify
  on B2: compare a `HEAD`'s `ETag` with a ranged `GET`'s of one object (`b2-check` does not do it yet).
- Still open: the switch's name, since the rule is by size (rename it "Check large items in full", or always read images whole).
- **For Move to cloud (`feat/move-to-cloud`), at its next merge of this branch** (round 7: it will not compile until it chooses).
  - How far a copy is read has no default any more: `BucketCopies.open(app, dest, wanted, inFull)`, `FreeUpChecker(..., inFull)`,
    `FreeUpMover(..., inFull)`, `FreeUpRules.isValid(..., inFull)` and `batches(..., inFull)`, `FreeUpCounts.summary(..., inFull)`, and
    `CopyRead.Read.level` / `BucketRead.Whole.level` must be passed. `SelectedMover` must pass one `inFull` to its open, checker and
    mover, and say what it read (`BucketText.spotChecked`, `BucketText.readBackLine` with `FreeUpSummary.verifiedSpot`).
    `FreeUpRecord.readLevel` defaults to `NONE`, which is never a check: a record B builds (and `FreeUpUiFixtures`) must say `WHOLE` or
    `SPOT`, from the read (`BucketRead.Whole.level`, and `copyTag` from `.tag`). In this branch only `FreeUpChecker` sets them.
  - `FreeUpEngine.move(requests, counted, stop, progress)`: the ids the confirm counted (`FreeUpSummary.verifiedIds`, its new last field);
    fakes of the engine take it. `FreeUpMover` has `counted` (null: no limit) and `otherTrashAt` (by default "just now", so nothing in
    Trash after the late Allow's window is ever claimed); `MoveResult.notCounted` is its new last field; `FreeUpGate.release` takes
    `otherTrashAt`. `AfterMove.sameBytes` (round 7) is gone since round 9: B's branch (de0e62f2, 161ddb99) calls it only in F1's own
    files, which now read with `AfterMove.inTrash(local, r, row)`, once, answering `CHECKED_BYTES`, `CHANGED`, `SAME_ROW` or `UNKNOWN`
    (leave the record).
  - Round 8, all added, nothing B uses changed: `FreeUpWhy.CHANGED_THEN_TRASHED` (a new value, last: **an exhaustive `when` over
    `FreeUpWhy` in B's code needs a branch**; the labels are `FreeUpText.CHANGED_THEN_TRASHED`), `FreeUpRecord.isChangedThenTrashed`,
    and new last fields `MoveResult.changedThenTrashed`, `FreeUpSummary.changedThenTrashed`, `FreeUpTrashNote.changedThenTrashed`,
    `RecoveryOutcome.changedThenTrashed`, `FreeUpGate.Before.changedThenTrashed`; `FreeUpRules.mayBeOurTrash`; overloads
    `StartUp.run(filed, offer)` and `FreeUp.recoverAtStart(filed, offer)` beside the one-lambda forms (since round 9 `filed` takes the
    count and the earliest expiry, `(Int, Long)`; `RecoveryOutcome.changedThenTrashedEndsSec` and `FreeUpSummary.changedThenTrashedEndsSec`
    are new last fields, and `FreeUpTrashText.changedThenTrashed` and `atStart` take that day and now); `FreeUpTrashText.changedThenTrashed`
    and `atStart`. **Every gate (B's mover too, with or without `otherTrashAt`) now reads**, under the photos' locks, an earlier
    request's item it finds in Trash within a day of that request and does not claim, and files a changed one `CHANGED_THEN_TRASHED`,
    not `ALREADY_IN_TRASH` (`mayBeOurTrash` does not look at the other-trash time): a B test that asserts such an item is not read fails
    once B merges this; `SelectedMover.strays` no longer sees the changed ones, and B's pages should say them as F1's do
    (`FreeUpSummary.changedThenTrashed`). `InAppTrash.lastAt` keeps its signature; a damaged or half-written file now gives now
    (written again) instead of `Long.MAX_VALUE` until the next request.
  - A late Allow outside the 10-minute window is claimed only within a day, with no other Trash request of the app since, by its bytes
    (above). A Move to cloud request that should not rule out F1's late Allow must go through `freeUpRequests` (which calls
    `trashForFreeUp`; since round 8 the guard holds that nothing else calls `trashForFreeUp`, and that nothing under `vault/` or `convert/`
    takes `freeUpRequests`), never `MediaActions.trash`, which keeps the time; B's mover gets the rule only if it passes `otherTrashAt = { InAppTrash.lastAt(app) }`
    (with the default, its gate files every earlier request's item found in Trash `LEFT`, in the 10-minute window too).
    So `SelectedMover.strays` (`LEFT` / `ALREADY_IN_TRASH` and asked) still sees real late Allows the rule declines: it cannot be narrowed.
  - A read-back cut by Stop or a lost Wi-Fi ends the check `STOPPED` or `DESTINATION_GONE` part way through an item, never
    `COPY_NOT_CHECKED`: its result handling must cover both. `BucketCopy.Whole.sha256` is the hash of the bytes read back (lower-case)
    when read whole. `BucketSession.look`/`lookAfter` and `HashedLook.lookHashed`/`lookHashedAfter` take a `tags` map (default empty).
- Tests that only scan source text, not behaviour (each names what it holds; none is the only test of a rule's logic):
  `FreeUpGuardsTest.theChecksSessionReadsEveryCopyBackAsTheChoicesSay`, `FreeUpGuardsTest.theServiceGivesTheBackupsBucket...`,
  `FreeUpUiGuardTest.freedUpAndTheCard...`, `FreeUpGuardsTest.everyTrashOfTheAppButFreeUpSpacesOwnKeepsItsTime` (round 7: the requests
  need Android; the kept time's own rules are `InAppTrashTest`, the engine's mark `ActionEngineTest.aTrashsMarkRuns...`), and
  `FreeUpGuardsTest.theMoveRunsTheRulesAgainWithTheChoicesOfTheCheck`, which since round 7 holds only the service's wiring: what the move
  plan and the summary take from the kept choices is behaviour (`FreeUpRulesTest.aMovesPlanIs...`, `FreeUpCountsTest.theStoresSummary...`),
  and with the defaults gone the compiler makes every caller pass `inFull`.
- For the owner: round 5 (362a555c) changed prose in `sealed-bucket/spec/FORMAT.md` (lines 397 and 398, where Free up space reads an object
  back; no later round touched it), and rounds 5 to 7 prose in `CLOUD_DELETE.md` (sections 11, 12.1, 13.2 and guard 6); no byte of the
  format changed. Is the format freeze meant to cover prose too?
- Known clashes with the library-integrity branch (R2), **merged and live on this branch since 9253e9da** (main b4680c61), left as they are
  (owner decision): that branch reports no damage once every object has
  an entry, but `CopyCheck.open` still refuses `LIST_DAMAGED` on any gap in the segment numbers (it fails safe: Free up space pauses); and
  an entry rebuilt from an object's own block that gets a hash by a read-back still answers `NoHash` (`entry.rebuilt || hash == null` in
  `verify`), so such photos stay on the phone.
- Words that are not 13.2's (13.2 has none for them): "Not found in your cloud" (a kept file the ledger counts as backed up whose copy is not
  there; never "Not backed up yet"), the gone and not-looked-at lines above, Look again and its answers (each reason), the not-looked
  Put them back, Freed up's "were verified" line and its lines for a bucket or key the backup no longer uses, the Trash confirm's
  "the cloud they were backed up to", the expired line, "nothing more was moved" when a move ends after some batches, and the lines
  for the backup's bucket that cannot be used now.

**Tests.** `CopyCheckTest` (sealed-bucket/kotlin/transport-jdk, 56), `BucketCopyReaderTest`, `BucketRulesTest`, `BucketMoverTest`, `BucketEndToEndTest` (the real
session over a fake bucket on loopback, the real checker and mover over the fake library; the bucket sees GET and HEAD only),
`BucketReadOnlyTest` (no call in Free up space can put, delete, erase, upload or tombstone, or reach the backup's target, a setup, links or a
writer; the check's session is `checkReader`'s), `BucketPagesTest`, `BucketControllerTest`, and in `FreeUpCountsTest` and `FreeUpStoreTest` the
gone and not-looked-at counts (a drive's record from before is never one to look at).

**Mutation check** (one plant at a time, run against its tests, then the file written back as it was and its hash compared):

| Guard (12.1) | Plant | Caught by |
|---|---|---|
| 1 | a check older than 24 hours is valid | `BucketMoverTest.guard1_...` |
| 1 | a session of another target or stamp is used | `BucketEndToEndTest.guard1_...` |
| 1 | no check that the bucket is still current at each batch | `BucketMoverTest.guard1_...` |
| 2 | a ledger row of another size or time counts | `BucketRulesTest.aFileChangedSinceItsBackup...` |
| 2 | a generation change during the read is ignored | `BucketCopyReaderTest.guard2...` |
| 3 | the hash is not compared | `BucketCopyReaderTest.guard3...`, `BucketEndToEndTest` |
| 3 | a rebuilt entry is accepted | `CopyCheckTest.aRebuiltEntryKeepsThePhotoEvenWithAHash` |
| 4 | a damaged list is accepted | `CopyCheckTest` (bad line, gap, newer line, endless listing, unreadable segment), `BucketEndToEndTest.guard4_...` |
| 4 | a marker of a newer format is accepted | `CopyCheckTest.aMarkerOfANewerFormatRefuses` |
| 5 | no head read | `CopyCheckTest` (block of another id or key, a range answered whole, another length, ...) |
| 6 | an id in the lost list is accepted | `CopyCheckTest.anObjectTheLastBackupCheckFoundMissingKeepsThePhoto` |
| 6 | no look before a batch | `BucketMoverTest.guard6_...`, `BucketEndToEndTest` |
| 6 | no look after a batch | `BucketMoverTest`, `BucketEndToEndTest` |
| 6 | no `HEAD` in a look | `CopyCheckTest.aLookHeadsEachObjectWithItsExactLength` |
| 7 | batches over 200 | `BucketMoverTest.guard7_...` |

The review round of 30 Dec (each fix with a test that fails without it; plants in `tmp/progress.md`, each restored by editing and its hash compared):

| Finding | Plant | Caught by |
|---|---|---|
| 1 | gone photos counted as vouched in the Trash confirm | `FreeUpCountsTest.aTrashNoteNeverVouchesFor...` |
| 1 | gone photos in Freed up's "In your bucket" | `BucketPagesTest.freedUpSaysTheyAreInTheBucket...` |
| 2 | `lookAfter` silent once the list is spoiled | `CopyCheckTest.theLookAfterAMoveHeadsEveryObject...` |
| 2 | no page word for a look that could not be made | `BucketPagesTest.aLookAfterTheMoveThatCouldNotBeMade...` |
| 3 | only the move's own landings looked at | `BucketMoverTest.guard6_photosThatReachedTrashOutsideTheirBatch...`, `guard6_aLookAfterTheMoveThatCannotBeMade...` |
| 3 | the MOVING write keeps an old `lookedAfter` | `BucketMoverTest.guard6_aPhotoMovedAgainHasNoLookAfter...` |
| 4 | no look right before the dialog | `BucketMoverTest.guard6_aCopyGoneOrALostNetworkRightBeforeTheDialog...` |
| 4 | the 24 hours checked once per move | `BucketMoverTest.guard1_aMoveThatCrossesTheTwentyFourHours...` |
| 5 | "nothing was moved" after batches moved | `BucketPagesTest.aMoveThatEndsAfterSomeBatches...` |
| 5 | the gone note only with a bucket destination | `BucketPagesTest.oneGoneAfterTheMove...` |
| 5 | `COPY_MISSING` says "Not backed up yet" | `BucketPagesTest.theKeptReasonsAtChooseAreThoseOf13_2` |
| 5 | no gone count with no destination | `BucketMoverTest`, `FreeUpStoreTest` |
| 6 | the check's session given a share writer | `BucketReadOnlyTest.theChecksSessionIsTheOneWithNoWriter` |
| 6 | a second Free up file names the app's cloud code | `BucketReadOnlyTest.theCloudPackageIsImportedByOneFreeUpFileOnly` |
| 2 | no Look again on the not-looked note | `BucketPagesTest.aLookAfterTheMoveThatCouldNotBeMade...` |
| 2 | Look again does nothing | `BucketControllerTest.lookAgainLooksAtThePhotosNotLookedAt...` |
| 2 | Look again ignores the key, or does not count the photos it cannot look at | `BucketMoverTest.guard6_lookAgainLooksAtThisBucketsOwn...` |
| 2 | Look again's answer vouches with none found | `BucketPagesTest.lookAgainSaysWhatItFound...` |
| 2 | Freed up says "They are in your bucket" with some not looked at | `BucketPagesTest.freedUpSaysTheyAreInTheBucket...` |
| 2 | the mixed Trash confirm leaves out the not-looked line | `FreeUpCountsTest.aBucketsTrashNoteSaysWhenItsCopiesWereVerified...` |
| 2 | Put them back keeps Look again's line, or Look again runs during a check | `FreeUpControllerTest.putThemBackAfterLookAgainDropsTheLookLine...` |

Round 3 (30 Dec, the review of f9bd3fa9):

| Finding | Plant | Caught by |
|---|---|---|
| P1 (guard 4) | a segment marked read before it is fetched and merged | `CopyCheckTest.aSegmentReadJustBeforeTheWiFiWentIsReadAgainWhenItIsBack` |
| P1 (guard 4) | a failed request for the list does not spoil the check | `CopyCheckTest.aReadOfTheListThatFailedSpoilsTheRestOfTheCheck...` |
| P1 (guard 4) | both | the two above, `CopyCheckTest.aNewSegmentWhoseReadFailedDuringALook...`, `BucketEndToEndTest.guard4_aReadOfTheListThatFailsDuringOneBatch...` |
| P2 dead end | Look again drops the reason | `BucketMoverTest.guard6_lookAgainLooksAtThisBucketsOwn...` |
| P2 dead end | a damaged list, or busy, said as the Wi-Fi | `BucketPagesTest.lookAgainThatCouldNotLookSaysTheRealReason...`, `BucketControllerTest.lookAgainRefusedForGood...` |
| P2 dead end | no Put them back on the not-looked note, or it does nothing | `BucketPagesTest.aLookAfterTheMoveThatCouldNotBeMade...`, `BucketControllerTest.lookAgainRefusedForGood...` |
| P2 dead end | Put them back takes the whole batch | `BucketMoverTest.putThemBackForTheNotLookedTakesExactlyThose...` |
| P2 words | Freed up calls an old bucket or key "your bucket" | `BucketPagesTest.freedUpSaysTheyAreInTheBucket...` |
| P2 words | the confirm compares the target only, or says "your bucket" | `FreeUpCountsTest.aBucketsTrashNoteForABucketOrKey...` |
| P3 | a gone bucket photo keeps the drive from being looked at | `FreeUpCountsTest.aGoneBucketPhotoAmongADrives...` |
| P3 | "of these" with no list | `BucketPagesTest.oneGoneAfterTheMove...` |

Round 4 (31 Dec, the review of cbd8c4e2):

| Finding | Plant | Caught by |
|---|---|---|
| P2-1 | the backup's bucket that cannot be used now is not named (`refusedOf` gives none) | `BucketRulesTest.theBackupsOwnBucketThatCannotBeUsedNow...` |
| P2-1 | `FreeUpCounts.elsewhere` ignores that bucket | `BucketMoverTest.guard6_lookAgainForTheBackupsOwnBucket...`, `FreeUpCountsTest.aBucketsTrashNoteForTheBackupsBucket...`, `FreeUpCountsTest.theSummaryCounts...`, `BucketPagesTest.freedUpForTheBackupsBucket...` |
| P2-1 | Look again counts its photos as another bucket's | `BucketMoverTest.guard6_lookAgainForTheBackupsOwnBucket...` |
| P2-1 | the confirm drops `refusedNow`, does not say it, or loses the consent's fix | `FreeUpCountsTest.aBucketsTrashNoteForTheBackupsBucket...` |
| P2-1 | Freed up ignores it, the summary drops it, or puts it after a drive's | `BucketPagesTest.freedUpForTheBackupsBucket...` |
| P2-2 | the summary's elsewhere counts are 0, or ignore that bucket | `FreeUpCountsTest.theSummaryCounts...` |
| P2-2 | the Trash gone line or the mixed not-looked line says "your bucket" | `FreeUpCountsTest.aTrashNoteForPhotosOfABucketTheBackupNoLongerUses...`, `aTrashNoteNeverVouches...`, `aBucketsTrashNoteSaysWhen...` |
| P2-2 | the card, the page notes or their counts say "your bucket", or "look again" when none can be | `BucketPagesTest.photosInTrashOfABucketTheBackupNoLongerUses...`, `oneGoneAfterTheMove...` |
| classifier | another key of the backup's bucket counted as its own | `BucketMoverTest.guard6_lookAgainLooksAtThisBucketsOwn...`, `FreeUpCountsTest.aBucketsTrashNoteForABucketOrKey...`, `theSummaryCounts...` |
| wiring | a call drops the refused bucket or the counts (the service's three and its one read, Freed up's two, the card's two) | `FreeUpGuardsTest.theServiceGivesTheBackupsBucket...`, `FreeUpUiGuardTest.freedUpAndTheCardAreGiven...` |
| P3a | `lookAfter` as the first call does not spoil the check | `CopyCheckTest.aReadOfTheListThatFailedInTheLookAfterAMove...` |
| P3b | Look again drops the bucket's refusal, or ignores another job's hold | `BucketEndToEndTest.lookAgainPassesTheBucketsRefusalOn...` |

Round 5 (31 Dec, the read-back; the tests were written first: 6 of the first 7 new `CopyCheckTest` cases failed before it, the seventh, an
object cut short, a range answered whole and a whole object of another key, is caught by the head already; the metered and the Stop cases
were written after the read-back, and plants R6 and R8 prove them):

| Guard 5 | Plant | Caught by |
|---|---|---|
| read-back | no read-back at all | 7 `CopyCheckTest` cases (flipped byte mid-chunk and in the last chunk, other bytes sealed right, another key's chunks, empty file, spot check, metered mid-way), `BucketEndToEndTest.aCopyWhoseBytesAreNotTheFiles...` |
| read-back | the entry's hash vouched for, not the bytes read | `CopyCheckTest.anObjectOfOtherBytesOfTheSameLengthSealedRight...` |
| read-back | the spot check skips the last chunk | `CopyCheckTest.aVideoOverTheLimitIsSpotChecked...` |
| read-back | read whole only below the limit (`>=`), or `inFull` ignored | `CopyCheckTest.aVideoOverTheLimitIsSpotChecked...` |
| read-back | no unmetered check between windows | `CopyCheckTest.leavingTheUnmeteredNetworkDuringTheReadBack...` |
| read-back | the whole buffer hashed, not the chunk's bytes | `CopyCheckTest` (whole read cases) |
| read-back | Stop not asked between windows | `CopyCheckTest.aStopDuringTheReadBack...` |
| read-back | a cut read-back filed as "Could not be checked" | `BucketCopyReaderTest.aStopOrALostNetworkDuringOneReadBack...` |
| switch | the session or the worker drops it, the store forgets it, the spot line is not said | `FreeUpGuardsTest.theChecksSessionReadsEveryCopyBack...`, `FreeUpStoreTest.checkVideosInFullComesBack...`, `BucketPagesTest.chooseSaysWhatTheCheckDownloads...` |

Round 6 (31 Dec: the `ETag` compare, the late Allow, and the Opus review of rounds 4 and 5; plants applied a few at a time where each
is caught by a test the others do not touch, each restored by editing and its hash compared; the log is in `tmp/progress.md`):

| Item | Plant | Caught by |
|---|---|---|
| E1 `ETag` | the `HEAD`'s `ETag` not compared | `CopyCheckTest.anObjectWrittenAgainWithOtherBytesOfTheSameLengthSinceItsReadBackIsNotThere` |
| E2 `ETag` | two `ETag`s in one read-back allowed | `CopyCheckTest.anObjectWrittenAgainBetweenTheAnswersOfOneReadBackIsNotChecked` |
| E3 `ETag` | the store forgets `copyTag` | `FreeUpStoreTest.everyFieldComesBackAfterARestartAndAfterCompaction` |
| E4 `ETag` | the mover passes no tags | `BucketMoverTest.guard6_everyLookComparesTheTag...`, `BucketEndToEndTest.aCopyWrittenAgainWithOtherBytes...` |
| E5 `ETag` | the checker writes no tag | `BucketEndToEndTest.aCopyWrittenAgainWithOtherBytes...` |
| L1 late Allow | recovery's byte match outside the window off | `FreeUpRecoveryTest.aDialogAnsweredLongAfterItsRequest...` |
| L2 late Allow | the gate's byte match outside the window off | `FreeUpMoverTest.anAllowTappedLongAfterAnEarlierRequest...` |
| L3 late Allow | the row values alone allowed outside the window | `FreeUpRecoveryTest.aTrashLongAfterTheRequestIsSomethingElsesNotALateAllow` |
| P1a read level | `isValid` ignores the level | `BucketEndToEndTest.turningOnCheckVideosInFull...`, `FreeUpStoreTest.aRecordFromBeforeCopyTagsWereKept...` |
| P1b read level | the store forgets `readLevel` | `FreeUpStoreTest.everyField...` and two more |
| P2a spot parts | the parts not compared with the phone's file | `BucketEndToEndTest.aSpotCheckedCopyWhoseFirstPartIsNotThePhones...` |
| PK spot parts | the package keeps no parts | `CopyCheckTest.whatTheReadBackReadIsKeptWholeOrTheSpotChecksParts...` |
| P2b words | the move's line ignores the spot-checked count | `BucketPagesTest.chooseSaysWhatTheCheckDownloads...` |
| LR long reads | the foreground gate off | `BucketCopyReaderTest.aLongReadIsLeftForARunThatMayStartOne...` |

L1 to L3 held round 6's broad byte claim, which round 7 replaced (the two tests it had changed are back as they were).

Round 7 (31 Dec, from the Opus pass on 55fc0d6e: safe on photo safety, no P1; three P2s and P3s):

- **The narrow late claim** (P2-1): the rule, the kept time of the app's other Trash requests and why not the dialog's result code are in
  the move's rules above ("A trash outside the window", `FreeUpRules.mayBeLateAllow`). Tests: `FreeUpRecoveryTest.aDenyThenTheVaultTrashingTheSameBytesWithinADayIsNeverClaimed`,
  `aRowOnlyChangeAfterTheRequestDropsTheHashSoNoLaterTrashIsEverClaimed`, `aTrashMoreThanADayAfterTheRequest...`,
  `aLateAllowWhoseBytesCannotBeReadNowIsLeftAsItIs`, `FreeUpMoverTest.aVaultTrashAfterADenyIsNotTakenAsALateAllowAtTheGate`,
  `InAppTrashTest`, `ActionEngineTest.aTrashsMarkRunsOffTheCallingThreadBeforeAnyWriteOrDialog`; the two positive late Allow tests are
  one dialog that stayed up, with no other request since (`otherTrashAt` given), and the two round-6 edits are restored verbatim.
- **The window too** (from the closing review): the 10-minute window still took a Deny then a Vault trash a minute later as the
  request's Allow; the window's claim now needs no other trash since as well (`aVaultTrashSoonAfterADeny...` in recovery and at the
  gate; the window's own tests give `otherTrashAt` as none since). And no kept time reads as the first look's now, not 0
  (`InAppTrashTest.withNoTimeKeptTheFirstLookKeepsNow...`).
- **The move takes only what its confirm counted** (P2-2): the confirm is built from the summary the page last read, but the move's
  start settles first, and a request with no answer seen goes back to checked after its wait (a spot-checked video among them) while the
  confirm says "Each one was read back from your bucket in full". The summary now carries the ids it counted (`verifiedIds`), the confirm
  passes them to `FreeUpEngine.move`, and the mover sends only those (a group with a member not counted stays whole); the others stay
  checked and are said apart ("1 more became ready to move while you decided, so it was not moved and stays on this phone. Move to Trash
  again to move it.", `MoveResult.notCounted`). Tests: `FreeUpMoverTest.aSpotCheckedItemSettledBackToCheckedAfterTheConfirmWasBuiltIsNotSent`,
  `aGroupWithAMemberTheConfirmDidNotCountStaysWhole`, `BucketControllerTest.theMoveIsGivenExactlyTheIdsTheConfirmCounted`.
- **No default that fails open** (P2-3): above, in the notes for Move to cloud. A read that does not say how far it went, or a spot
  check with no parts, is `COPY_NOT_CHECKED` (`FreeUpCheckerTest.aReadThatDoesNotSayHowFarItWentOrASpotCheckWithNoPartsIsNotACheck`);
  a record built with no level is never valid (`FreeUpRulesTest.aRecordThatDoesNotSayHowFarItsCopyWasReadIsNeverValid`). Recovery drops a
  `VERIFIED` record only for its destination and time (`isValid(..., inFull = false)`): how far it was read is the offer's and the move's
  to judge.
- P3: the words for a copy of another length or tag (the result, gone-after-move, card and Look again lines; not the kept list's label
  for `COPY_DIFFERENT`, "The copy in the cloud is not the same file", which is 13.2's own and stays for the owner); the long-read rule tested; the stale KDocs (`FreeUpRecord.VERIFIED`, the checker,
  `CopyReader`, `BucketCopyReader`, the rules' bucket settle line and window, `LATE_ALLOW_MS`); this doc's `FORMAT.md` note.

| Item | Plant | Caught by |
|---|---|---|
| Pa (a) | recovery keeps the hash of a record whose row changed | `FreeUpRecoveryTest.aRowOnlyChangeAfterTheRequestDropsTheHash...` |
| Pb (b) | no 24-hour bound | `FreeUpRecoveryTest.aTrashMoreThanADayAfterTheRequest...` |
| Pc (c) | the other-trash time not compared | `FreeUpRecoveryTest.aDenyThenTheVault...`, `FreeUpMoverTest.aVaultTrashAfterADeny...`, both restored round-6 tests |
| Pd (c) | Free up space's own requests keep the time | `FreeUpGuardsTest.everyTrashOfTheAppButFreeUpSpacesOwnKeepsItsTime` |
| Pe | location access off reads as other bytes | `FreeUpRecoveryTest.aLateAllowWhoseBytesCannotBeReadNowIsLeftAsItIs` |
| Pf P2-2 | the mover ignores `counted` | `FreeUpMoverTest.aGroupWithAMemberTheConfirmDidNotCount...` |
| Pg P2-2 | the confirm passes no ids | `BucketControllerTest.theMoveIsGivenExactlyTheIdsTheConfirmCounted` |
| Ph P2-2 | the summary keeps no ids | `FreeUpCountsTest.theStoresSummary...`, `FreeUpMoverTest.aSpotCheckedItemSettledBack...` |
| Pi | the store's summary ignores the kept choices | `FreeUpCountsTest.theStoresSummaryCountsASpotCheckedCopyOnly...` |
| Pj | the move plan ignores the kept choices | `FreeUpRulesTest.aMovesPlanIsTheOfferWithItsGroups...` |
| Pk P2-3 | the record's level defaults to `WHOLE` again | `FreeUpRulesTest.aRecordThatDoesNotSayHowFarItsCopyWasReadIsNeverValid` |
| Pl | a level-less or part-less read is a check | `FreeUpCheckerTest.aReadThatDoesNotSayHowFarItWentOrASpotCheck...` |
| Pm | one more long-read retry | `FreeUpRulesTest.longReadsRunOnlyInTheForegroundAndAreTriedAFewTimesInAllThenSaid` |
| Pn | recovery's window ignores the other-trash time | `FreeUpRecoveryTest.aVaultTrashSoonAfterADenyIsNotTakenAsTheRequestsAllow` |
| Po | the gate's window ignores it | `FreeUpMoverTest.aVaultTrashSoonAfterADenyIsNotTakenAsItsAllowAtTheGate` |
| Pp | no kept time reads as 0 | `InAppTrashTest.withNoTimeKeptTheFirstLookKeepsNowSoNothingAskedBeforeIsEverClaimed` |

The defaults removed from `CopyRead.Read`, `BucketRead.Whole` and the `inFull` parameters are held by the compiler, not by a test.

Round 8 (31 Dec, from the Opus pass on f61811f4: SAFE, no P1; one P2, five P3s):

- **A trash of ours not claimed is still read** (P2, owner-level, the reviewer's recommendation taken): an Allow of a photo that changed
  after its check, with another in-app Trash request since (or a kept time damaged or half-written, the first run after an update, a
  clock set ahead), ended `ALREADY_IN_TRASH` unread, with "Left alone: 1 was already in Trash or is no longer on this phone." and
  nothing in a delete's note. Now it is read and filed `CHANGED_THEN_TRASHED` (the rule and the words are in the move's rules above,
  "Not taken as ours is still read"), never put back. Tests: `FreeUpRecoveryTest.aChangedPhotoAllowedAfterAnotherTrashOfTheAppIsSaidAndNeverPutBack`,
  `aTimeOfTheAppsOtherTrashNeverKeptDamagedOrHalfWrittenClaimsNothingButAChangedPhotoIsStillSaid` (through the real `InAppTrash.lastAt`),
  `aPhotoSaidAsMaybeChangedIsWatchedUntilItLeavesThatTrashAndThenNotSaid`, `theStartSaysWhatEachSettleFiledAsMaybeChanged...`,
  `FreeUpMoverTest.aPhotoThatChangedAndWasAllowedAfterAnotherTrashOfTheAppIsSaidAtTheGateNotLeftAlone`,
  `FreeUpCountsTest.aPhotoMaybeMovedAfterItChangedIsInTheNoteApartWhileItIsInThatTrash`,
  `FreeUpPagesTest.photosMaybeMovedAfterTheyChangedAreSaidOnceWithTheWayToTrashAndNoWordOfDeleting`. **Superseded assertions** (they
  pinned "not even read", which this item reverses; only those lines changed, and the four `...NorRead` names lost that word):
  `FreeUpRecoveryTest.aTrashLongAfterTheRequestIsSomethingElsesNotALateAllow`, `aDenyThenTheVaultTrashingTheSameBytesWithinADayIsNeverClaimed`,
  `aVaultTrashSoonAfterADenyIsNotTakenAsTheRequestsAllow`, `FreeUpMoverTest.aVaultTrashSoonAfterADenyIsNotTakenAsItsAllowAtTheGate`,
  `aVaultTrashAfterADenyIsNotTakenAsALateAllowAtTheGate` (each now asserts the read, and still no claim); and
  `FreeUpRecoveryTest.aRowOnlyChangeAfterTheRequestDropsTheHash...` ends `CHANGED_THEN_TRASHED`, still unread and never ours.
- P3 (1) decided: one kept time, documented as a known limit with the reason (above, "One kept time, not a few").
- P3 (2): the request's start is its first stamp, tested (`FreeUpRecoveryTest.anotherTrashOfTheAppBetweenARequestsFirstStampAndItsSecondRulesOutItsAllow`);
  the dialogs' ordering is written down as an unverified assumption (above).
- P3 (3): `FreeUpGuardsTest.everyTrashOfTheAppButFreeUpSpacesOwnKeepsItsTime` now also holds that `trashForFreeUp` is named only where
  it is defined and in `FreeUp.kt` (app and debug sources), and that nothing under `vault/` or `convert/` takes `freeUpRequests`.
- P3 (4): the kept time fails closed on a failed write and heals a damaged or half-written file; a clock set ahead is documented
  (`InAppTrash`, above; `InAppTrashTest.aWriteThatFailsTakesTheOlderTimeAway...`, `aWriteThatNeverFinishedKeepsTheLaterOfNowAndWhatItHeld`,
  `aDamagedFileOrAWriteThatNeverFinishedClaimsNothing`, whose two values are now the healed time, not `Long.MAX_VALUE`).
- P3 (5): "a delete" left the kept time's words (`InAppTrash`, `FreeUpRules.noOtherTrashSince`, the guard's comment): a permanent delete is
  no Trash request and keeps no time.

| Item | Plant | Caught by |
|---|---|---|
| Qa P2 | recovery reads an unclaimed trash only when it could be claimed | `FreeUpRecoveryTest.aChangedPhotoAllowedAfterAnotherTrash...` (and 5 more) |
| Qb P2 | the gate the same | `FreeUpMoverTest.aPhotoThatChangedAndWasAllowedAfterAnotherTrash...AtTheGateNotLeftAlone` |
| Qc P2 | recovery claims the checked bytes whatever the rule says | `FreeUpRecoveryTest.aDenyThenTheVault...`, `aVaultTrashSoonAfterADeny...` |
| Qd P2 | the gate the same | `FreeUpMoverTest.aVaultTrashSoonAfterADeny...`, `aVaultTrashAfterADeny...` |
| Qe P2 | the expiry date not kept (the note's `sameTrash` drops it) | `FreeUpRecoveryTest.aChangedPhotoAllowedAfterAnotherTrash...` |
| Qf P2 | the gate counts it as already in Trash | `FreeUpMoverTest.aPhotoThatChangedAndWasAllowed...` |
| Qg P2 | a delete's records leave it out | `FreeUpCountsTest.aPhotoMaybeMovedAfterItChanged...` |
| Qh P2 | a note with only these is none | `FreeUpCountsTest.aPhotoMaybeMovedAfterItChanged...` |
| Qi P2 | recovery does not watch them | `FreeUpRecoveryTest.aPhotoSaidAsMaybeChangedIsWatched...` |
| Qj P2 | the summary does not count them | `FreeUpRecoveryTest.aChangedPhotoAllowed...`, `aPhotoSaidAsMaybeChangedIsWatched...` |
| Qk P2 | the standing note not shown | `FreeUpPagesTest.photosMaybeMovedAfterTheyChanged...` |
| Ql P2 | the result counts the move's own twice | `FreeUpPagesTest.photosMaybeMovedAfterTheyChanged...` |
| Qm P2 | the Trash note says how to delete beside them | `FreeUpPagesTest.photosMaybeMovedAfterTheyChanged...` |
| Qn P2 | the start does not hand the count on | `FreeUpRecoveryTest.theStartSaysWhatEachSettleFiled...` |
| Qo P2 | the shell says nothing when there is nothing to put back | `FreeUpGuardsTest.theShellPutsBackAtStart...` |
| Qp P3 (4) | a failed write leaves the older time | `InAppTrashTest.aWriteThatFailsTakesTheOlderTimeAway...` |
| Qq P3 (4) | a left temporary file blocks claims for good | `InAppTrashTest.aDamagedFile...`, `aWriteThatNeverFinishedKeeps...` |
| Qr P3 (4) | the heal forgets a later time it could read | `InAppTrashTest.aWriteThatNeverFinishedKeeps...` |
| Qs P3 (2) | the request starts at its second stamp (M15) | `FreeUpRecoveryTest.anotherTrashOfTheAppBetweenARequestsFirstStamp...` |
| Qt P3 (3) | the Vault's import takes the unmarked request (M13) | `FreeUpGuardsTest.everyTrashOfTheAppButFreeUpSpacesOwnKeepsItsTime` |
| Qu P2 | an unreadable Trash file is always "changed" | `FreeUpMoverTest.anAllowTappedLongAfterAnEarlierRequest...` |
| Qv P2 | a record with no hash is read anyway | `FreeUpRecoveryTest.aRowOnlyChangeAfterTheRequestDropsTheHash...` |
| Qw P2 | these join the start's put back | `FreeUpRecoveryTest.aChangedPhotoAllowedAfterAnotherTrash...` |
| Qx P3 (3) | JPG to HEIC takes the unmarked request | `FreeUpGuardsTest.everyTrashOfTheAppButFreeUpSpacesOwnKeepsItsTime` |

That a record filed so survives the start's compaction and a restart, with its reason and its trash's expiry date, is
`FreeUpRecoveryTest.aPhotoSaidAsMaybeChangedKeepsItsReasonAndItsTrashAcrossACompactAndARestart`; the bucket's pages,
`BucketPagesTest.photosMaybeMovedAfterTheyChangedAreSaidOnTheBucketsPagesOnceAndNoDeleteIsInvited`. The start's line comes only from the
settle that files them: when the shell could not show it then, it does not come back (the pages and a delete's note still say them).

Round 9 (1 Jan, from the Opus delta check on 9c185c56: SAFE, no P1; 35 mutations, 5 survived):

- **The day, not "30 days"** (P2-1): a record is filed by the first settle that sees it, which can be weeks after its trash (a request,
  an edit, a late Allow, the app first opened 25 days later), so the line says the day Android deletes the first of them from the expiry
  the records keep, as now within 3 days, and "for up to 30 days" only with no expiry known (above). Tests:
  `FreeUpRecoveryTest.photosMaybeChangedAreSaidWithTheDayAndroidDeletesThemAndAsNowWhenItIsClose`, `theStartSaysWhatEachSettleFiled...`
  (the day handed on), `FreeUpPagesTest.photosMaybeMovedAfterTheyChanged...` (the summary's day on the pages).
- **The surviving mutations** (P2-2): changed bytes claimed when the late claim holds (M36 in recovery, M37 at the gate):
  `FreeUpRecoveryTest.aLateAllowOfAPhotoThatChangedIsNeverClaimedThoughNoOtherTrashOfTheAppWentOutSince`,
  `FreeUpMoverTest.aLateAllowOfAPhotoThatChangedIsNotTakenAsOursAtTheGateThoughNoOtherTrashOfTheAppWentOutSince`; a row gone during the
  read taken as changed (M11): `FreeUpRecoveryTest.aPhotoGoneFromTrashWhileItIsReadIsLeftAsItIs`; an unreadable file always taken as the
  checked row (M13): `aChangedPhotoWhoseBytesTrashWillNotLetBeReadIsToldByItsRow`; the filed count handed on only before the first offer
  (M29): `theStartSaysWhatEachSettleFiled...`.
- P3: "by Free up space or another app" in every line of them; the settle's log line counts them; `AfterMove.sameBytes` deleted (no
  caller in B's branch); the start's line is once, documented (above and in `FreeUpTrashText.atStart`).

| Item | Plant | Caught by |
|---|---|---|
| Ra M36 | recovery claims changed bytes when the late claim holds | `FreeUpRecoveryTest.aLateAllowOfAPhotoThatChangedIsNeverClaimed...` |
| Rb M37 | the gate the same | `FreeUpMoverTest.aLateAllowOfAPhotoThatChangedIsNotTakenAsOursAtTheGate...` |
| Rc M11 | a row gone during the read is "changed" | `FreeUpRecoveryTest.aPhotoGoneFromTrashWhileItIsReadIsLeftAsItIs` |
| Rd M13 | an unreadable Trash file is always the checked row | `FreeUpRecoveryTest.aChangedPhotoWhoseBytesTrashWillNotLetBeReadIsToldByItsRow` |
| Re M29 | the filed count handed on only before the first offer | `FreeUpRecoveryTest.theStartSaysWhatEachSettleFiled...` |
| Rf P2-1 | the line says a fixed 30 days again | `FreeUpRecoveryTest.photosMaybeChangedAreSaidWithTheDay...`, `FreeUpPagesTest.photosMaybeMovedAfterTheyChanged...` |
| Rg P2-1 | never said as now | `FreeUpRecoveryTest.photosMaybeChangedAreSaidWithTheDay...` |
| Rh P2-1 | the summary keeps no day | `FreeUpRecoveryTest.aChangedPhotoAllowedAfterAnotherTrash...` |
| Ri P2-1 | the settle hands on no day | `FreeUpRecoveryTest.aChangedPhotoAllowedAfterAnotherTrash...` |

**Seen on the emulator** (stax_test, Android 15, debug build, no network): the harness screens (`bucket-*` scenarios) in 13.2's words; and
the real engine over the integration harness's bucket (`CloudIntegHarnessActivity --es probe seed --ez freeup true`, which puts 11 photos on
the phone, their copies in the harness bucket and the ledger rows, with the clock moved 33 days on so they are old enough): Cleanup's card
"About 198 KB is in your bucket", Choose "9 items, 198 KB can be checked", the check (6 verified; kept: "Not found in your cloud", not the
same file, no checksum), Move 6 through Android's own Trash dialog, Put them back through its Restore dialog; then a second move with every
object erased while the dialog was up: "6 of these are no longer in your cloud", still offered after Done and opening the screen again, and
put back. That walk found "Back up again" in a bucket's kept list and the Trash note inviting a delete while copies were gone; both are
fixed. The review round's walks (30 Dec): with every object erased during the dialog, Trash's permanent delete confirm for one of them read
"1 of these has no copy in your bucket: it was not found there after Free up space moved it here. Deleting it is permanent, and nothing can
bring it back."; with the harness bucket made unreachable during the dialog, the Done page said the 6 could not be looked at, with no
invitation to delete, and Trash's confirm said "Its copy could not be looked at in your bucket after the move."; Look again with the bucket
still unreachable said "Your cloud could not be looked at now. Look again later, on Wi-Fi." (the words of that build, before round 3 gave
each reason its own; an unreachable bucket now reads "Could not reach your cloud. Look again in a moment."), and with it back "Their
copies are in your bucket." (the note went), then Put them back brought the 6 back. That walk found Look again's line left on the page after
Put them back; fixed. After the merge onto the renamed package (31 Dec, cbd8c4e2): Look again with the harness bucket down was refused as
`BUCKET_UNREACHABLE` in the log (its line on the screen was not captured), and with a junk segment in the list the page said the damaged
list's words ("Free up space is paused: part of your backup's list cannot be read. ..."); Put them back said "6 are back on this phone.".
Not seen: a real bucket, a real phone, TalkBack speaking, and round 4's lines (the backup's bucket that cannot be used now, with consent off;
the photos of a bucket the backup no longer uses on the card, the pages, the Trash gone line and the mixed confirm).

**Not verified.** Against a real provider (B2, R2, S3): the `HEAD` lengths, ranged reads and listing as each answers them, and that its
`ETag` is the same on a ranged `GET` and a `HEAD`. The read-back's time and cost on a real library: every copy is downloaded once per
check (whole up to 32 MiB), so 17,000 photos of about 3 MB each are about 50 GB, about 4.7 hours at 3 MB/s, and a provider may charge
for that download (egress; B2 and R2 price it differently, S3 per GB); the Choose line says the size before the check starts. A large library
(the whole index is read for every check and every move). The check on a metered network that turns unmetered mid-run. The photos' locks are
held across the look right before the dialog (up to 200 `HEAD`s): its time against a real provider. Photos moved against a bucket or key
the backup no longer uses stay not looked at (Look again says so, and offers Put them back) until it goes there again.
Look again's one look (`AfterMoveLook.lookOnce`: no unmetered network, busy, the bucket's refusal as it is, and a look over the session) is
tested over a real session in `BucketEndToEndTest`; `FreeUpService.lookAfterMoves` only gives it the phone's network, the engine's hold and
`BucketCopies.open` (seen on the emulator: the two refusals above), and `FreeUpGuardsTest.theServiceGivesTheBackupsBucket...` holds that
it, the summary and the Trash confirm are given the backup's bucket that cannot be used now (`FreeUpUiGuardTest` holds the same for Freed
up and the card's counts). The 24 hour re-check per batch is the
drive's too, so its expired line can show for a drive.


## 15. Screen polish (31 Dec, branch `chore/ui-polish-freeup`)

From the 31 Dec audit of the Utilities pages. Words, layout and motion only: no rule, state or engine call changed, and
`FreeUpPages` still decides every block. Where a sentence quoted in sections 13 and 14 differs from the list below, this
list is what the app says now.

- **One state at the top.** While the first answer is read the page shows "Reading your backup…" over a moving bar. A
  refusal is the page's top, not a notice card: a few words (`FreeUpText.refusalTitle`, "Back up first", "Drive not
  connected"), the refusal's sentence, and its button as the page's one filled button.
- **Steps change with a fade.** `AnimatedContent` keyed on the step: the new step fades in (150 ms) and settles up 12 dp,
  the old one fades out in 100 ms. Inside a step the page only updates. Reduced motion keeps a 100 ms fade and nothing
  moves.
- **Display type is for numbers.** `HeadlineParts` draws the number at the start of a headline big and its words as a
  title; a headline with no number ("Moved 212 items to Trash.") is a title. A screen reader still hears the sentence
  as it was written.
- **One line in view, the rest behind a row.** Choose shows `PROMISE`, Ready shows `READY_PROMISE`, Moving shows
  `MOVING_STAY` (staying on the screen is what keeps a move going, so it is never hidden). How a check works, the only
  copy, the memory card, what always stays and the notes of the check are `FreeUpBlock.Text(detail = true)` and are
  drawn together in one closed "How it works" row at the foot of the page. The confirm before a move is unchanged.
- **Buttons.** "Continue" (was "Go on"), "Change choices", "Back to results", "Show", "Open Backup", "Open Vault". Put
  them back under a warning is tonal, so the page has one filled button.
- **Plain words.** No "batch" ("Stopping after these photos.", "The next request was not allowed."), no "checksum"
  ("the fingerprint your backup recorded"), "its start and end are read back" for a spot-check.
- **Cleanup card.** Its line is at most 45 characters: "5.0 GB in Trash. Open to free it", "About 9.0 GB can be checked
  and freed". With no backup chosen it says "Needs a backup first" (a cloud backup counts too).
- **Freed up.** A moving bar while its record is read, an empty state ("Nothing freed yet"), and how a photo comes back
  with what a copy is not behind one "How to get a photo back" row under each drive.
- **Sheets.** A moving bar while the list is read, "Nothing here now." when it is empty.

Tests: `FreeUpPartsTest` (the headline split loses no word, every refusal has a title, the lines in view are under 90
characters, the old button words are gone), `FreeUpPagesTest` (which lines are in view and which are behind the row).
Not seen on a phone or emulator beyond the blocked page: every other step needs a removable drive or a cloud.

## 16. Quick check (31 Dec, branch `feat/free-up-quick-check`, off `main` 4853bbc3)

For a cloud backup only. The full read-back of section 14 downloads every copy once per check (about 50 GB and hours for 17,000
photos). The Quick check is a second way to check, chosen per run on Choose ("How to check": Full, the default, or Quick). It
is weaker than a read-back and says so everywhere: its stamp keeps its method, and nothing takes it for a read-back.

**The rule, as built** (`FreeUpChecker`, `QuickCheck`). An item passes the Quick check only when all six hold. Else its copy
is read back exactly as a full check reads it, and that decides; nothing passes by default and nothing moves on a missing field.

- (a) **The ledger row has an upload record** (`FreeUpRules.uploadProof`): the SHA-256 of the bytes the upload sealed and sent
  (64 lower-case hex characters) and the cloud's tag of the stored object, both, the tag in a checksum's form (32 hex
  characters, or those with a dash and a count of parts). A row with neither, half, or a tag of any other form has none.
- (b) **The cloud reports that object now** (`HashedLook.lookQuick`, the package's `CopyCheck.look(strict = true)`, one
  request with no body per object, after the new parts of the list are read): the list still names it live with that size and
  that SHA-256, not rebuilt, and a `HEAD` gives exactly the length that size makes and the same tag. The strict look takes
  nothing on a missing answer: a tag must have been given for the object, the `HEAD`'s tag must be a strong one of the same
  form (a weak `W/` tag, an opaque one or none is not passed), and the object must be in the provider's standard storage
  class (`S3Head.standard`: any other `x-amz-storage-class`, an `x-amz-archive-status`, or an `x-amz-restore` header means a
  read of it is not answered now, so it is not passed; a provider that sends none of these is as before). Another tag, another
  length, no object, a request that failed, or a list that could not be read: not passed. The look before a move of a copy
  that was read back (`look` without `strict`) is unchanged.
- (c) **The phone's file is those bytes now**: read whole and bracketed as ever (`BracketedRead`), its SHA-256 and length must
  be the record's, and its row is read again after the cloud answered (a change in between is not passed).
- (d) **The cloud's lost list does not name it** (the same look: `reader.lostIds`).
- (e) **No read-back has refused this copy** (`FreeUpRules.copyRefused`): an item whose record says its copy was missing,
  different, not vouched for or without a checksum never passes, whatever the cloud says now. Its record is not written over
  while it waits (a kill keeps it), and only a full read-back that matches clears it. The copy a stop's read-back refused
  is also kept with the choices (`"quickRefused"` in `options.json`, `FreeUpStore.refusedCopies`), for the case that its own
  record was never filed; `copyRefused` asks both.
- (f) **"Check videos in full" is off, or the item is at most 32 MiB** (`FreeUpRules.quickTakes`): with the switch on, a
  bigger item is read back whole as the switch says, and a Quick stamp of one is not a check for the offer, the summary or
  the move.

**The read-back of a few** (the canary). Items that pass wait together, at most `FreeUpLimits.QUICK_WINDOW` (20), each still
`CHECKING` in the store. Then the cloud is asked about all of them in one look, and **one of those that passed is read back
as a full check does** (whole up to 32 MiB, else spot-checked, as the choices say), picked at random among them
(`QuickCheck.pick`, by default `QuickCheck.RANDOM`), so it is not the first files only. So one in 20 is read back (5%), at least one for every 20 Quick-checked
items and so at least ten for a Trash request of 200, and at least one in any run that Quick-checks anything. Only when it
matches are the others filed `VERIFIED` with `ReadLevel.QUICK`; the one read back is filed with what was read (`WHOLE` or
`SPOT`). A pause closes the window first (its read-back is made); a stop, a lost network or a kill files none of the waiting
items (they are candidates again).

**When a read-back fails on the copy's side** (it does not match, or cannot be made: a missing object, a copy that could not
be vouched for, a long read that may not start now). A read-back that fails on the phone's side (the photo changed or could
not be read while its copy was read) says nothing of the copy: it is that item's answer alone, and another of the waiting
items is read back; if none is left, none is filed. The Quick check stops (`drop`), in an order that fails safe when a write fails part way (a
full phone):

1. `QuickCheck.dropped` is told first, with the refused copy (its destination and path; none when no read could start). The
   worker keeps the choices with Full, the mark `"quickStopped": true` and that copy among `"quickRefused"`, in one write
   (`FreeUpRules.keepFull`, `FreeUpStore.saveOptions`: a temporary file renamed over the old one). So a kill or a full phone
   right after it, before step 2, cannot let that copy pass a later Quick check: recovery makes its `CHECKING` record a
   candidate again, and the kept list still refuses it. Every later save of the choices carries the list on; only a read-back
   of that copy that matches takes it off (`FreeUpStore.unrefuse`). From here the summary, the Move button and the move take no
   Quick-checked record. A save that fails leaves the choices unreadable (`saveOptions` removes what it could not replace), and
   then nothing moves at all.
2. The read-back's own answer is filed (the copy that did not match is `NO_MATCH`, and (e) keeps it out of every later Quick
   check).
3. Every Quick-checked record of this destination that is `VERIFIED` or `MOVING` is taken back (`FreeUpRecord.revoked`, kept
   as `"revoked": true` only when set; `isValid` refuses it under any choices), those whose Trash request already went out
   too. It keeps its level and its request times. Recovery removes a taken-back record with no request out (a candidate again)
   and keeps one whose request is out for as long as it would have kept it otherwise, so a late Allow still finds its record:
   it is then filed `IN_TRASH` with the level `QUICK` and no look after the move yet, so the look is made, and the Trash note
   and Freed up count it as Quick-checked, never as verified. A new check does not write such a record over while it waits.
4. The items this run had Quick-checked and every item still to do are read back in full by this run.

The same work going on after a pause stays Full and says so (`FreeUpRules.checkOptions`, `dropped`, which ask for the mark: a
save of the Quick choices that merely failed is not said as a stop). The screen follows: the controller sets its own choice
and the choices of the last check to Full when the check that stopped ends, and when it loads or starts a check over kept
choices that carry the mark (`FreeUpController.backToFull`, `fullIfQuickStopped`), until the user picks Quick again. The page
says, whatever the check's end was: "The Quick check stopped itself: a copy read back from your cloud did not match this
phone's file, or could not be read. How to check is on Full again, and nothing the Quick check passed counts as checked now.
Items still on this phone are checked as a full check does: check again if this check did not finish. Items already in Trash
were not checked again." (A full check spot-checks an item over 32 MiB, so no line says "in full".)

**Why this is the safer variant of the brief** (the brief's assumptions against the code).

- *The ledger row had no hash and no identity.* `BackupRecord` kept the key, size, modified time, path and time. The cloud's
  own list (the sealed index) already kept `h256`, the SHA-256 of the plain bytes, taken from the very stream that is sealed
  (`BucketBackupTarget.Upload.output` updates the digest and hands the same bytes to the seal; no second read of the file).
  **Added**: `BackupRecord.sha256` and `copyTag` (both null by default), `StoredCopy`, `KeyedTarget.storedAs`, and two columns
  in `backup-ledger.db` (`sha`, `tag`, schema 3, `LedgerSql`). The row of an upload this run made keeps that same hash and the
  cloud's tag. Rows from before, a file found already in the cloud, a duplicate recorded against another object, a row the
  restore wrote and a drive's row keep none, and no row is filled in afterwards: they use the full read-back.
- *What identity the transports give.* A plain `PUT` and each part answer an `ETag`; a `HEAD` and a ranged `GET` answer the
  object's `ETag`; a listing gives sizes only. No version id and no provider checksum is asked for anywhere. So the identity is
  the `ETag` of the `HEAD` the upload already makes after its write (no new request).
- *Is the write verified?* Before: each part is sent with its signed SHA-256, its `ETag` is compared with the MD5 of the bytes
  sent while the provider's tags are of that form (`S3Client.checkEtag`), and the stored length is asked afterwards. A provider
  whose tags are of another form is still accepted by the backup (lengths only). **So the tag is kept only when it proves the
  write**: the upload works out the tag the sealed bytes make (their MD5 for one write; for parts, the MD5 of the parts' MD5s
  and their count, S3's form) from the very buffers it sends, and keeps the `HEAD`'s tag only when it is that. A cloud that
  encrypts with a key of its own, or whose tags are of any other form (a custom provider), leaves no record, and the Quick
  check then reads every copy back. Nothing is recorded from a second read.
- *Rows are not rewritten.* Additive only; an old build reads a new database (it names its columns) and its writes leave both
  columns NULL (`LedgerSqlTest`). The upgrade asks the table for its columns first (`PRAGMA table_info`,
  `LedgerSql.addUploadColumns`) and adds only those missing, so it can run again over a database an older build opened in
  between (which sets the version back and keeps the columns), and under a later schema.
- *A record is of its own upload only.* `BucketBackupTarget` sets the record as the last step of a commit, after everything
  that can fail, takes away any earlier one of the same object when a commit starts, and a try that is thrown away
  (`discard`) takes it away too. So a row written later for a file found already there keeps nothing of another try.

**The stamp and its consumers.** The method is the record's `readLevel` (`QUICK`, kept as `"readLevel": "QUICK"`). Everything
that reads a `VERIFIED` stamp goes through `FreeUpRules.isValid`, whose new `quick` parameter is false by default: a
Quick-checked record is valid only when the caller says the kept choices ask for the Quick check, at a cloud destination, with
its tag, and not for an item "Check videos in full" wants read back whole ((f)). The callers: the checker (a full check reads a Quick-checked item back again; a Quick check takes a read-back as
enough), the offer, the summary and the Move button (`FreeUpCounts.summaryOf`: the kept choices), the move, and recovery (which
judges only the destination and the 24 hours, and leaves the method to the others). No other feature reads these stamps:
nothing outside `freeup/` names `FreeUpState.VERIFIED` or `isValid`, and the Cleanup card reads the summary. The 24 hours, the settle rules and the states are unchanged.

**The move.** Unchanged: Android Trash only, requests of 200, groups whole, Put them back by the move's batch. What it adds for
a Quick-checked record, with the same method or more: the rules run again and the ledger row must say now what it said at the
check (`MovePlan.proofs`, `FreeUpRules.movable`: the same SHA-256 and tag), before each request and again right before Android
is asked; the gate hashes the phone's file again (c); and each look (before the request, right before the dialog, after it)
asks the cloud as (b) and (d) do, the strict way (`FreeUpMover.lookAt` sends Quick-checked records to `lookQuick` and those
read back to `lookHashed`), with the upload's tag (`FreeUpRecord.copyTag`, never empty for it). With the kept choices on
Full, or unreadable, no Quick-checked record moves.

**What is kept on disk.** `options.json` gets `"method": "full"` or `"quick"`, and `"quickStopped": true` only while the
kept choices are those a stop wrote (the next save from Choose writes none). A file without it is Full. Any other value makes
the whole file unreadable: no choices, so nothing moves and the next check must be started from Choose. An older build ignores
the field (Full) and reads a `QUICK` record's level as none, so it checks that item again. Records, the journal and `items.json`
have no new field. The worker's input carries the method; missing or unknown there is Full.

**Words** (cloud, never the other word; `NoBucketInUserTextTest` holds it).
- Choose, the new row: "How to check", "Full" / "Quick", "Full: reads every copy back from your cloud." / "Quick: asks your
  cloud for each copy's size and checksum, and reads a few back."
- Under Check with Quick chosen: "Quick check: your cloud is asked for the size and checksum of 1,200 copies. About 1 in 20 of
  them is read back. If one of those does not match, the Quick check stops and the items still on this phone are checked as a
  full check does. 40 items have no record the Quick check can use, so they are checked as a full check does." The download line counts those 40 and a twentieth of the 1,200.
- After a stop: the text above ("The Quick check stopped itself: ...").
- The Trash screen's permanent delete note, for items moved on a Quick check, never says "verified against": "They were
  checked in your cloud on 27 Dec 2026. For 2 of them the check compared the size and checksum the cloud reports for the copy.
  It did not read the copy back." (one item: "It was checked in your cloud on <date>. That check compared the size and
  checksum the cloud reports for the copy. It did not read the copy back."). `FreeUpTrashNote.quick` counts them.
- Freed up, for photos that went on a Quick check: "They are in your cloud, checked on <date>. For 2 of them the check
  compared the size and checksum the cloud reports for the copy. It did not read the copy back. To see them on a new phone you
  need your recovery code." The lines for a cloud the backup no longer uses, and for one that cannot be used now, say
  "checked" and the same sentence; "verified" is said only when every one was read back.
- The move's confirm: "3 were checked by the Quick check: your cloud reported each copy with the size and checksum recorded
  at backup, and this phone's file matched that record. They were not read back." beside the lines for those read back.
- Section 15 took "checksum" out of the pages; the brief's words for this row use it, so it is back in these lines only.

**Known limits, not hidden.**
- A copy damaged at rest while the cloud still answers the upload's tag and length is found only when it is the one read back
  (`BucketEndToEndTest.aCopyDamagedBehindAnUnchangedTagStopsTheQuickCheckWhenItIsTheOneReadBack`). That is the method's price:
  one damaged copy among N Quick-checked items is read back with a chance of about 1 in 20; a pattern of damage (1 in 20 or
  more) is very likely seen. The full read-back has no such gap.
- A Quick-checked item over 32 MiB is not read at all unless it is the one picked (a full check would spot-check it). With
  "Check videos in full" on, such an item is not Quick-checked at all.
- The tag proves the cloud stored the sealed bytes that were sent. That those bytes open to the file is the seal's own
  correctness, which only a read-back shows.
- A Quick check that stopped keeps the choice on Full until the user picks Quick again. Picking Quick again is allowed at
  once: the stamps of before the stop have no level, so every item is checked anew, and a copy a read-back refused stays out.
- "Check videos in full" still decides how far a read-back goes (the picked one, and every fallback).
- A full phone at the stop. The choices, with the refused copy, are one write and come first. If that write fails, the
  choices are unreadable and nothing moves; the refused copy is then known only by its own record, and if that cannot be
  written either it is a candidate again with nothing kept against it (both writes must fail). Choices that are already
  unreadable when the stop comes (a save of new ones that did not finish, a file this version cannot read, no file) are left
  as they are, and the refused copy is still added to their file (`FreeUpStore.refuse`), so a kill before its own record is
  filed does not lose it; a file that holds only refused copies is no choices. If the choices are written and
  the list of records cannot be, the refused copy is still refused (the kept list), and the old Quick stamps stay on disk not
  taken back: they count nowhere under Full, and would count again only if Quick is picked again within their 24 hours, when
  the move still asks the cloud and the ledger row again for each.
- A taken-back stamp whose Trash request is out waits (not checked again) until recovery settles it: its late Allow, or the
  end of its 24 hours. Until then the rules do not offer it either (`FreeUpRules.waitsForRecovery`, kept as "in progress"), so
  Choose's counts and its download estimate are of the items a check reads. Items already in Trash when a Quick check stops are not read back; the stop's text says so.
- The kept list of refused copies grows by one per stop and is cleared only by a matching read-back of that copy. An older
  build that saves the choices drops it (it does not know the field); it also runs no Quick check.
- A Quick-checked record whose ledger row changed since its check is counted by the summary (which has no ledger) and left by
  the move; the move's result counts it with those that stayed (`notOffered`), so the numbers add up. One that is also no
  longer offered is counted there once (`notOffered` is everything the summary counts less what the rules move now).
- Storage class: only what the `HEAD` says is known. A provider that archives without saying so on a `HEAD` is not seen (S3,
  B2 and R2 say it). A class named anything but `STANDARD` (S3's `STANDARD_IA` too) is read back in full: slower, never wrong.
- A commit that ends part way after its upload record was set is not reachable any more (the record is set last); the order
  itself is not planted (no failure can be put between the two lines), only the `discard` half is.

**Superseded assertions** (wiring held as text; behaviour tests are unchanged): `FreeUpGuardsTest.theChecksSessionReadsEveryCopyBackAsTheChoicesSay`
(the checker's constructor line now ends `, quick = quick)`, the offer's `isValid` line passes the method, and `readBackBytes`
adds the sampled bytes) and `theMoveRunsTheRulesAgainWithTheChoicesOfTheCheck` (the mover line passes `plan.proofs`).

**Tests** (as first built; the counts after the review are below). `QuickCheckTest` (24, the checker, the stamp and the mover over the fake session), `QuickChoicesTest` (8, the kept
choice, the record's level, the worker's rules), `QuickCheckPagesTest` (4, the words), `BucketEndToEndTest` (4 more, the real
session over the fake cloud on loopback), `LedgerSqlTest` (2, the ledger's SQL run by sqlite3), `BucketBackupEngineTest` (5
more, sealed-bucket/kotlin/transport-jdk: what an upload records), `FreeUpGuardsTest.theWorkerKeepsTheFullReadBackOnceTheQuickCheckStopsAndGoesOnUnderIt`.

| Rule | Test that pins it |
|---|---|
| (a) an upload record, whole | `QuickCheckTest.conditionA_aRowWithNoUploadRecordOrHalfOfOneIsReadBackInFullNeverPassed`, `QuickChoicesTest.anUploadRecordIsOnlyAWholeOneWithATagOfAChecksumsForm` |
| (b) the cloud reports that object | `QuickCheckTest.conditionB_aCopyTheCloudReportsUnderAnotherTagOrNotAtAllOrCannotBeAskedAboutIsNeverPassed`, `BucketEndToEndTest.aCopyWrittenAgainGoneOrOnTheLostListIsNeverPassedByTheQuickCheck`, `withACloudThatGivesNoTagOnReadsTheQuickCheckReadsEveryCopyBack` |
| (c) the phone's file is the record's | `QuickCheckTest.conditionC_aFileThatIsNotTheBytesItsUploadRecordedIsNeverPassed`, `conditionC_aFileThatChangesBetweenItsHashAndTheCloudsAnswerIsNeverPassed` |
| (d) the lost list | `QuickCheckTest.conditionD_anObjectOnTheLostListNeverPassesThoughItsTagAndSizeAreAsRecorded`, `BucketEndToEndTest.aCopyWrittenAgainGoneOrOnTheLostList...` |
| a pass reads no body | `BucketEndToEndTest.theQuickCheckTakesACopyOnTheCloudsWordWithNoBodyReadAndReadsOneBackThenTheMoveLooksAgainTheSameWay` |
| the default is unchanged | `QuickCheckTest.aFullCheckNeverAsksTheCloudToVouchAndFilesNoQuickRecord`, `aDriveIsNeverQuickCheckedWhateverTheChoicesSay`, every earlier test |
| one read back per window, at random | `QuickCheckTest.oneOfEveryWindowIsReadBackAndNotOnlyTheFirstFiles`, `withNoPickGivenTheOneReadBackIsAnyOfItsWindowNotAFixedPlace` |
| a failed read-back stops it | `QuickCheckTest.aReadBackThatDoesNotMatchStopsTheQuickCheckAndEveryItemIsReadBackInFull`, `aReadBackThatCannotBeMadeStopsTheQuickCheckToo`, `whenNoWaitingItemCanBeReadBackNowTheQuickCheckStopsAndTheyWaitForALongRead`, `BucketEndToEndTest.aCopyDamagedBehindAnUnchangedTag...` |
| waiting items are never half filed | `QuickCheckTest.aLostNetworkOrAStopWhileItemsWaitFilesNoneOfThem`, `aPauseReadsOneOfTheWaitingItemsBackFirstSoNoneIsLeftHalfChecked` |
| the stamp keeps its method | `QuickCheckTest.aQuickCheckedRecordCountsOnlyWhereTheChoicesAskForTheQuickCheck`, `aFullCheckReadsAQuickCheckedItemBackAgain`, `recoveryKeepsAQuickCheckedRecordForTheOfferAndTheMoveToJudge`, `QuickChoicesTest.aQuickCheckedRecordKeepsItsLevelAcrossARestartAndAnUnknownLevelIsNotACheck`, `theStoresSummaryCountsAQuickCheckedRecordOnlyWhileTheKeptChoicesAskForTheQuickCheck` |
| the move, mixed | `QuickCheckTest.aMixedBatchMovesExactlyTheProvenOnes`, `aMoveUnderTheFullChoicesTakesNoQuickCheckedRecord`, `aQuickCheckedCopyWrittenAgainOrLostBeforeTheMoveKeepsItsPhoto`, `putThemBackWorksForQuickMovedItemsTheSame` |
| `options.json` both ways | `QuickChoicesTest.choicesKeptBeforeTheMethodWasAreTheFullReadBack`, `aMethodThisVersionDoesNotKnowMakesTheChoicesUnreadableNeverAGuess`, `theMethodComesBackAfterARestart` |
| a dropped check stays Full | `QuickChoicesTest.aQuickCheckThatDroppedToFullStaysFullForTheWorkThatGoesOn`, `FreeUpGuardsTest.theWorkerKeepsTheFullReadBack...` |
| what an upload records | `BucketBackupEngineTest.theLedgerRowOfAnUploadKeepsTheHashOfWhatWasSealedAndTheTagTheBucketGaveIt`, `theHashKeptIsOfTheBytesThatWereSentNotOfTheFileAsItWasPlanned`, `aBucketWhoseTagIsNotTheChecksumOfTheBytesSentKeepsNoHashAndNoTag`, `aFileFoundAlreadyInTheBucketGetsARowWithNoHashAndNoTag`, `anUploadInPartsKeepsItsTagOnlyWhenTheBucketsTagIsTheOneItsPartsMake`; `LedgerSqlTest` |
| the words | `QuickCheckPagesTest` |

**Plants** (31 Dec: 36, one at a time by `tmp/plants.py`, each run against `QuickCheckTest`, `QuickChoicesTest`, `QuickCheckPagesTest`,
`BucketEndToEndTest` and `FreeUpGuardsTest`, or `BucketBackupEngineTest` for U1 to U3; the file then copied back from its copy and
its SHA-256 compared; all 36 went red, none survived).

| Plant | What was put in | Caught by |
|---|---|---|
| U1 | the tag is kept without comparing it with the sealed bytes | `BucketBackupEngineTest.aBucketWhoseTagIsNotTheChecksumOfTheBytesSentKeepsNoHashA...`, `BucketBackupEngineTest.anUploadInPartsKeepsItsTagOnlyWhenTheBucketsTagIsTheOneIt...` |
| U2 | the hash kept is not of the bytes sealed | `BucketBackupEngineTest.anUploadInPartsKeepsItsTagOnlyWhenTheBucketsTagIsTheOneIt...`, `BucketBackupEngineTest.theHashKeptIsOfTheBytesThatWereSentNotOfTheFileAsItWasPla...` (and 1 more) |
| U3 | a found file gets the upload record of nothing (never forgotten) | `BucketBackupEngineTest.aBucketWhoseTagIsNotTheChecksumOfTheBytesSentKeepsNoHashA...`, `BucketBackupEngineTest.aFileFoundAlreadyInTheBucketGetsARowWithNoHashAndNoTag` (and 1 more) |
| A1 | (a) a row with half an upload record counts | `QuickCheckTest.conditionA_aRowWithNoUploadRecordOrHalfOfOneIsReadBackInF...`, `QuickChoicesTest.anUploadRecordIsOnlyAWholeOne` |
| A2 | (a) any text counts as a hash | `QuickChoicesTest.anUploadRecordIsOnlyAWholeOne` |
| B1 | (b) the cloud's answer is not asked for | `BucketEndToEndTest.aCopyWrittenAgainGoneOrOnTheLostListIsNeverPassedByTheQui...`, `BucketEndToEndTest.withACloudThatGivesNoTagOnReadsTheQuickCheckReadsEveryCop...` (and 2 more) |
| B2 | (b) the upload's tag is not given to the look | `BucketEndToEndTest.aCopyWrittenAgainGoneOrOnTheLostListIsNeverPassedByTheQui...`, `BucketEndToEndTest.withACloudThatGivesNoTagOnReadsTheQuickCheckReadsEveryCop...` (and 3 more) |
| B3 | (b) a look that could not be made passes | `BucketEndToEndTest.withACloudThatGivesNoTagOnReadsTheQuickCheckReadsEveryCop...`, `QuickCheckTest.conditionB_aCopyTheCloudReportsUnderAnotherTagOrNotAtAllO...` |
| B4 | (b) a tag kept but none on the HEAD passes (package) | `BucketEndToEndTest.withACloudThatGivesNoTagOnReadsTheQuickCheckReadsEveryCop...` |
| C1 | (c) the file's hash is not compared with the record | `QuickCheckTest.conditionC_aFileThatIsNotTheBytesItsUploadRecordedIsNever...` |
| C2 | (c) a change of the file after its hash is not looked for | `QuickCheckTest.conditionC_aFileThatChangesBetweenItsHashAndTheCloudsAnsw...` |
| D1 | (d) the lost list is not asked in a look (package) | `BucketEndToEndTest.aCopyWrittenAgainGoneOrOnTheLostListIsNeverPassedByTheQui...` |
| K1 | no read-back at all | `BucketEndToEndTest.aCopyDamagedBehindAnUnchangedTagStopsTheQuickCheckWhenItI...`, `BucketEndToEndTest.aCopyWrittenAgainGoneOrOnTheLostListIsNeverPassedByTheQui...` (and 6 more) |
| K2 | a failed read-back fails only its own item | `BucketEndToEndTest.aCopyDamagedBehindAnUnchangedTagStopsTheQuickCheckWhenItI...`, `QuickCheckTest.aQuickCheckedRecordWhoseTrashRequestWentOutIsKeptForItsLa...` (and 3 more) |
| K3 | a stop leaves the earlier Quick-checked records | `QuickCheckTest.aReadBackThatDoesNotMatchStopsTheQuickCheckAndEveryItemIs...` |
| K4 | a stop leaves an earlier run's Quick-checked records | `QuickCheckTest.aReadBackThatDoesNotMatchStopsTheQuickCheckAndEveryItemIs...` |
| K5 | the one read back is always the first | `BucketEndToEndTest.aCopyDamagedBehindAnUnchangedTagStopsTheQuickCheckWhenItI...`, `QuickCheckTest.aPauseReadsOneOfTheWaitingItemsBackFirstSoNoneIsLeftHalfC...` (and 3 more) |
| K6 | the window never closes before the end | `QuickCheckTest.aReadBackThatDoesNotMatchStopsTheQuickCheckAndEveryItemIs...`, `QuickCheckTest.oneOfEveryWindowIsReadBackAndNotOnlyTheFirstFiles` (and 1 more) |
| K7 | the stop is not told (the kept choices stay Quick) | `BucketEndToEndTest.aCopyDamagedBehindAnUnchangedTagStopsTheQuickCheckWhenItI...`, `QuickCheckTest.aReadBackThatCannotBeMadeStopsTheQuickCheckToo` (and 1 more) |
| K8 | items that wait are left as they are when the check ends | `QuickCheckTest.aLostNetworkOrAStopWhileItemsWaitFilesNoneOfThem` |
| S1 | a Quick stamp is taken wherever a check is | `QuickCheckTest.aFullCheckReadsAQuickCheckedItemBackAgain`, `QuickCheckTest.aQuickCheckedRecordCountsOnlyWhereTheChoicesAskForTheQuic...` (and 1 more) |
| S2 | a Quick stamp with no tag, or off a bucket, counts | `QuickCheckTest.aQuickCheckedRecordCountsOnlyWhereTheChoicesAskForTheQuic...` |
| S3 | the method is not recorded (filed as a read-back) | `BucketEndToEndTest.theQuickCheckTakesACopyOnTheCloudsWordWithNoBodyReadAndRe...`, `QuickCheckTest.aFullCheckReadsAQuickCheckedItemBackAgain` (and 6 more) |
| S4 | the move does not ask the ledger row again | `QuickCheckTest.aMixedBatchMovesExactlyTheProvenOnes` |
| S5 | a full check trusts a Quick stamp | `QuickCheckTest.aFullCheckReadsAQuickCheckedItemBackAgain` |
| S6 | recovery drops a Quick-checked record | `QuickCheckTest.recoveryKeepsAQuickCheckedRecordForTheOfferAndTheMoveToJudge` |
| S7 | the store's summary counts a Quick stamp under any choices | `FreeUpGuardsTest.theWorkerKeepsTheFullReadBackOnceTheQuickCheckStopsAndGoe...`, `QuickChoicesTest.theStoresSummaryCountsAQuickCheckedRecordOnlyWhileTheKept...` |
| S8 | a drive is Quick-checked | `QuickCheckTest.aDriveIsNeverQuickCheckedWhateverTheChoicesSay` |
| O1 | an unknown method is read as Full | `QuickChoicesTest.aMethodThisVersionDoesNotKnowMakesTheChoicesUnreadableNev...` |
| O2 | an unknown method is read as Quick | `QuickChoicesTest.aMethodThisVersionDoesNotKnowMakesTheChoicesUnreadableNev...` |
| O3 | a file with no method is unreadable | `QuickChoicesTest.choicesKeptBeforeTheMethodWasAreTheFullReadBack` |
| O4 | a file with no method is Quick | `QuickChoicesTest.choicesKeptBeforeTheMethodWasAreTheFullReadBack` |
| O5 | the move plan gives upload records under the full choices | `FreeUpGuardsTest.theWorkerKeepsTheFullReadBackOnceTheQuickCheckStopsAndGoe...`, `QuickCheckTest.aMoveUnderTheFullChoicesTakesNoQuickCheckedRecord` |
| O6 | a dropped Quick check goes on as Quick | `QuickChoicesTest.aQuickCheckThatDroppedToFullStaysFullForTheWorkThatGoesOn` |
| T1 | the confirm says a Quick-checked copy was read back | `QuickCheckPagesTest.theMovesConfirmNeverSaysAQuickCheckedCopyWasReadBack` |
| T2 | the stop is not said | `QuickCheckPagesTest.aQuickCheckThatStoppedItselfIsSaidWithTheChecksEnd` |

Not planted: the second place the move asks `FreeUpRules.movable` (right before the dialog; the same map as the first, so no
test can tell them apart), the worker's own lines (Android; held as text by `FreeUpGuardsTest`), and `SqliteBackupLedger`'s
Kotlin (Android; its SQL is `LedgerSqlTest`'s).

**After the data-loss review of 31 Dec** (head 9e73fb44 was judged not safe; nine findings, each fixed with a test that failed
first and a plant). Counts now: `QuickCheckTest` 30, `QuickChoicesTest` 11, `QuickCheckPagesTest` 4, `BucketEndToEndTest` 5 for
the Quick check, `LedgerSqlTest` 3, `BucketControllerTest` 3 for it, `FreeUpCountsTest` 1, `BucketBackupEngineTest` 6,
`CopyCheckTest` 1 (57 in all). The tests' tags are now of a checksum's form, as (a) asks.

| Finding | What changed | Test |
|---|---|---|
| P1-1 the stop did not fail safe | the order above: choices first, then the answer, then every Quick stamp to no level (asked ones too) | `QuickCheckTest.aStopOnAPhoneThatCannotWriteItsListStillKeepsTheFullChoicesFirstSoNoQuickStampCounts`, `whenTheQuickCheckStopsEveryQuickStampNotInTrashLosesItsLevelTheAskedOnesTooAndNoneMovesAgain`, `QuickChoicesTest.aStopKeepsTheFullChoicesWithItsMarkAndTheNextStartsSaveTakesTheMarkAway`, `choicesThatCannotBeKeptAtAStopAreNotBelievedAtAll` |
| P1-2 a refused copy could pass again; the screen kept Quick | (e); the controller goes back to Full | `QuickCheckTest.aCopyAReadBackFoundWrongNeverPassesALaterQuickCheckThoughTheCloudStillVouchesForIt`, `aRefusedCopyStaysRefusedThroughAStopAKillOrAPhotoThatCannotBeReadAndOnlyAMatchingReadBackClearsIt`, `BucketControllerTest.afterAQuickCheckStoppedItselfTheScreenShowsFullAndTheNextCheckIsAFullOne`, `aStopWhoseKeptChoicesCannotBeReadStillShowsFullWhenItsCheckEnds`, `aStopThatLeftNoOutputIsStillSeenAtTheNextCheckAndOnlyPickingQuickAgainStartsOne` |
| P2-4 the ledger upgrade could not run twice | columns asked for first | `LedgerSqlTest.theUpgradeRunsAgainOverADatabaseAnOlderBuildOpenedInBetween` |
| P2-5 an archived object passed | the strict look reads the storage class and archive state | `CopyCheckTest.aStrictLookTakesOnlyAStandardObjectUnderTheVeryChecksumTagItWasGiven`, `BucketEndToEndTest.anObjectInAnArchiveClassOrWithAWeakTagIsNeverPassedByTheQuickCheck`, `QuickCheckTest.anArchivedObjectIsNeverPassedThoughItsLengthAndTagAreAsRecorded`, `theMoveLooksAtAQuickCheckedCopyTheStrictWayAndAtAReadBackOneAsBefore` |
| P2-6 words said more than was done | the Trash note, the stop's text, the note under Check, a failed save not said as a stop | `FreeUpCountsTest.aTrashNoteNeverSaysAQuickCheckedCopyWasVerifiedAgainstAndSaysHowItWasChecked`, `QuickCheckPagesTest.aQuickCheckThatStoppedItselfIsSaidWithTheChecksEnd`, `chooseSaysWhatTheQuickCheckAsksAndWhatItStillReadsBack`, `QuickChoicesTest.aQuickCheckThatDroppedToFullStaysFullForTheWorkThatGoesOn` |
| P3-9 any tag counted | checksum form in (a) and in the strict look; a weak tag, or no tag given, never answers THERE | `QuickChoicesTest.anUploadRecordIsOnlyAWholeOneWithATagOfAChecksumsForm`, `CopyCheckTest.aStrictLook...` |
| P3-7 "Check videos in full" took a Quick stamp | (f) | `QuickCheckTest.withCheckVideosInFullAnItemOverTheSpotCheckSizeIsReadBackNotQuickChecked`, `QuickChoicesTest.withCheckVideosInFullAQuickStampOfAnItemOverTheSpotCheckSizeIsNotACheck`, the offer's line held as text by `FreeUpGuardsTest` |
| P3-8 tests that pinned nothing | the default pick is `QuickCheck.RANDOM` and is run by a test with no pick given (600 photos, 30 windows: not one fixed place) | `QuickCheckTest.withNoPickGivenTheOneReadBackIsAnyOfItsWindowNotAFixedPlace`, and the P1 tests above |
| P3-10 a stale upload record | set last, cleared at a commit's start and on `discard` | `BucketBackupEngineTest.aTryThatIsThrownAwayLeavesNoRecordForALaterRowOfTheSameFile` |

Plants of this round (`tmp/plants2.py`, `tmp/plants3.py`; the same way: one at a time, the file copied back and its SHA-256
compared). All went red. R7 and V3 were not caught the first time; a test was added for each
(`BucketControllerTest.aStopWhoseKeptChoicesCannotBeReadStillShowsFullWhenItsCheckEnds`, the offer's line in `FreeUpGuardsTest`)
and they were run again.

| Plant | What was put in | Caught by |
|---|---|---|
| R1 | the stop is told after the stamps are written | `QuickCheckTest.aStopOnAPhoneThatCannotWriteItsList...` |
| R2 | a stop leaves the Quick stamps their level | `QuickCheckTest.whenTheQuickCheckStopsEveryQuickStamp...`, `aReadBackThatDoesNotMatchStops...` |
| R3 | a stop leaves the stamps whose Trash request went out | `QuickCheckTest.whenTheQuickCheckStopsEveryQuickStamp...` |
| R4 | a refused copy is Quick-checked again | `QuickCheckTest.aCopyAReadBackFoundWrongNeverPasses...`, `aRefusedCopyStaysRefused...` |
| R5 | a refused copy's record is written over when its check starts | `QuickCheckTest.aRefusedCopyStaysRefused...` |
| R6 | a copy found different is not a refused one | the same two |
| R7 | the screen keeps Quick when the check that stopped ends | `BucketControllerTest.aStopWhoseKeptChoicesCannotBeRead...` (added after a first run that did not catch it) |
| R8 | the screen keeps Quick over choices a stop made Full | `BucketControllerTest.aStopThatLeftNoOutput...` |
| R9 | the kept choices of a stop carry no mark | `QuickChoicesTest.aStopKeepsTheFullChoicesWithItsMark...`, `QuickCheckTest.aStopOnAPhone...` |
| R10 | a stop keeps the Quick choices | the same two |
| R11 | the store does not write the mark | the same two |
| R12 | a failed save of Quick is said as a stop | `QuickChoicesTest.aQuickCheckThatDroppedToFullStaysFull...` |
| L1 | the upgrade adds both columns whatever is there | `LedgerSqlTest.theUpgradeRunsAgain...` |
| H1 | a strict look takes an archived object | `CopyCheckTest.aStrictLook...` |
| H2 | a strict look takes a weak tag | `CopyCheckTest.aStrictLook...` |
| H3 | a strict look with no tag kept answers THERE | `CopyCheckTest.aStrictLook...` |
| H4 | a strict look takes a tag of any form | `CopyCheckTest.aStrictLook...` |
| H5 | an archive state is the standard class | `CopyCheckTest.aStrictLook...` |
| H6 | the app's Quick look is not the strict one | `BucketEndToEndTest.anObjectInAnArchiveClassOrWithAWeakTag...` |
| H7 | the Quick check looks the way a move after a read-back does | `BucketEndToEndTest.anObjectInAnArchiveClass...`, `QuickCheckTest.anArchivedObjectIsNeverPassed...` |
| H8 | the move looks at a Quick-checked copy the weaker way | `QuickCheckTest.theMoveLooksAtAQuickCheckedCopyTheStrictWay...` |
| H9 | an upload record with a tag of any form counts | `QuickChoicesTest.anUploadRecordIsOnlyAWholeOneWithATagOfAChecksumsForm` |
| V1 | a Quick stamp of a big item counts under Check videos in full | `QuickChoicesTest.withCheckVideosInFullAQuickStamp...`, `QuickCheckTest.withCheckVideosInFull...` |
| V2 | the check Quick-checks a big item under Check videos in full | `QuickCheckTest.withCheckVideosInFull...` |
| V3 | the offer counts a big item as a Quick one under Check videos in full | `FreeUpGuardsTest.theWorkerKeepsTheFullReadBack...` (text; added after a first run that did not catch it) |
| K9 | with no pick given the one read back is always the first | `QuickCheckTest.withNoPickGivenTheOneReadBackIsAnyOfItsWindowNotAFixedPlace` |
| D1 | a try thrown away leaves an earlier record | `BucketBackupEngineTest.aTryThatIsThrownAway...` |
| W1 | the Trash note says a Quick-checked copy was verified against | `FreeUpCountsTest.aTrashNoteNeverSaysAQuickCheckedCopyWasVerifiedAgainst...` |
| W2 | the stop says every item was read back | `QuickCheckPagesTest.aQuickCheckThatStoppedItselfIsSaidWithTheChecksEnd` |
| S9 | the worker does not ask for the mark | `FreeUpGuardsTest.theWorkerKeepsTheFullReadBack...` (text) |

Of the first round's 36 plants, eight no longer applied as text after these changes. Seven were written again for the new
code and run (`tmp/plants3.py`: A1, A2, C1, K2, K7, S1, S2); K4 (the removal it changed is gone) is R2 and R3 now. The other
28 were not run again after the review's changes.

Not planted in this round: the order of the two last lines of a commit in `BucketBackupTarget` (the record after the index
flush: no failure can be put between them from a test), the `W/` line of the strict look on its own (the form check after it
refuses a weak tag too; H2 takes both away), and the worker's and `FreeUp.kt`'s Android lines except as text.

**After the second review of 31 Dec** (head 32e91e39: safe for a release candidate; six more findings for general release).

| Finding | What changed | Test | Plants |
|---|---|---|---|
| N1 a stop set asked stamps to level none | `revoked` instead: recovery keeps the record for a late Allow, the notes count it as Quick-checked, never valid again | `QuickCheckTest.aStampTakenBackWhileItsTrashRequestWasOutIsKeptForTheLateAllowInEitherOrderAndSaidAsQuickChecked` (a recovery step after the stop, both orders, the Trash note, a restart), `whenTheQuickCheckStopsEveryQuickStampNotInTrashIsTakenBackTheAskedOnesTooAndNoneMovesAgain` | N1a to N1e |
| N2 a kill between the choices and the refused copy's record | the refused copy is written with the choices | `QuickCheckTest.theRefusedCopyIsKeptWithTheChoicesInOneWriteSoAKillBeforeItsRecordCannotLetItPassAgain` | N2a to N2g |
| N3 Freed up said "verified" | `quickHow`, `FreedList.quick` | `QuickCheckPagesTest.freedUpNeverSaysAQuickCheckedCopyWasVerified`, `BucketPagesTest.freedUpNeverSaysVerifiedOfPhotosThatWentOnAQuickCheckWhicheverCloudTheyAreIn` | N3a to N3c |
| N4 "read back in full" | "checked as a full check does" | `QuickCheckPagesTest.aQuickCheckThatStoppedItselfIsSaidWithTheChecksEnd`, `chooseSaysWhatTheQuickCheckAsksAndWhatItStillReadsBack` | N4 |
| N5 a phone-side failure stopped the Quick check and blamed the copy | another item is read back | `QuickCheckTest.aReadBackThatFailsOnThePhonesSideIsThatItemsAnswerAloneAndAnotherIsReadBack` | N5 |
| N6 "Move N" and what moved | counted in `notOffered` | `QuickCheckTest.aMixedBatchMovesExactlyTheProvenOnes` | N6 |
| N7 merge with ledger schema 4 | nothing to change: `LedgerSql.addUploadColumns` (after `PRAGMA table_info`) is the only place the two columns are added on an upgrade; a schema 4 step must not add them itself | `LedgerSqlTest` | L1 |

Plants of this round: `tmp/plants4.py`, 18, the same way.

**Four small findings of the stability review, fixed after it** (fix/restore-upload-robustness).

| Finding | What changed | Test |
|---|---|---|
| The refused copy was not written when the choices could not be read at the stop | `FreeUpRules.keepFull` adds it to the file as it is (`FreeUpStore.refuse`) | `QuickChoicesTest.aRefusedCopyIsKeptEvenWhenTheChoicesCannotBeReadAtTheStop` |
| The offer counted a taken-back stamp whose request is out as still to check; the check skips it | `FreeUpRules.waitsForRecovery`, one rule for both: not offered, kept as in progress | `FreeUpRulesTest.aStampTakenBackWhileItsRequestIsOutIsNotOfferedSoTheCountsAreWhatACheckReads` |
| A record not offered and unproven was in neither part of `notOffered` | one count: checked by the choices' method less what the rules move | `QuickCheckTest.aRecordThatIsNotOfferedAndWhoseRowChangedTooIsCountedOnceWithThoseThatStay` |
| The comment on reading `revoked` said an older version reads the level as none because of it | it says what is so: the key came with the Quick level, a version from before knows neither | none (a comment) |

Planted together (each key line put back, the three classes run): exactly the three tests above failed.

**Not verified.** That S3, B2 and R2 send `x-amz-storage-class` or an archive header on a `HEAD` of an archived object as
their documents say (the fake cloud sends what the test tells it to). No real provider: that B2, R2 or S3 answer the same `ETag` on the `HEAD` after a write and on a later `HEAD`,
that B2's tag for an upload in parts has S3's form (if not, such videos simply have no record and are read back), and the time
of 200 `HEAD`s per look. No phone and no emulator: the new row on Choose (its look, TalkBack reading the segmented choice), the
worker's wiring (held as text only), and the ledger's upgrade from schema 2 on a real database (`SqliteBackupLedger`'s Kotlin
runs on Android only; its SQL is tested with sqlite3). The Rust engine, when it replaces the Kotlin upload, must record the same
two fields or every row falls back to the full read-back.

## 17. A delete from the cloud that waits (1 Jan, branch `fix/delete-consistency-words`)

Found by review: Free up space never looked at the queue of deletes that wait. A delete saved on Wi-Fi while its worker could not run (a low
battery, or five busy tries beside a restore) left the cloud's list calling the item live; the check and the last look vouched for the copy, the
phone's original went to Trash, the worker then applied the delete, and after the hold both copies were gone. "They stay in your backup" was false.

The rule now (sealed-bucket/spec/CLOUD_DELETE.md 12.1, guard 8): **a copy with a delete or an erase that waits on this phone, or one the
backup's list on this phone holds as deleted, is not a backup.**

- `BucketCopies.leaving(app, dest)`: the ids of every waiting delete and erase (the package's read-only `Repository.waiting`) and of every row of
  the ledger's `removed` table. Null when either cannot be read. Nothing is written and no request is made.
- `BucketCopyReader` takes it as a question, asked again at every call: `read` (the check) answers `Missing` without reading the copy;
  `lookHashed` (the last look before a move), `lookQuick` (the Quick check and the last look of a Quick-checked record) and `lookHashedAfter`
  (the look after a move) answer `MISSING` whatever the cloud said, asked after the cloud answered so a delete saved during the look counts.
  Null answers "not checked" for every copy: nothing moves. There is no reader without the question (`FreeUpGuardsTest`).
- The offer (`FreeUpRules.stillBackedUp`) drops such rows from the backup's list before the rules run, so the item is offered as little as one
  never backed up; the counts (`FreeUpCounts.summary`, `leaving`) do not count a checked record whose copy is leaving, so the Move button
  never counts it.
- A photo already in Trash whose copy got a delete afterwards is filed as "copy gone" by the look after the move, so Put them back takes it.

Not covered: a delete asked in the Cloud library after the photo's own 30 days in Trash have begun and after the last look after the move is
only found by the next look (a check, a move, Look again). Whether the delete sheet counts a photo that is in Trash as "on this phone" was not checked in this round.

Tests: `RepositoryWaitingTest` (package), `BucketCopyReaderTest`, `BucketMoverTest`, `QuickCheckTest`, `FreeUpRulesTest`, `FreeUpCountsTest`,
`FreeUpGuardsTest` (the wiring, as text).
