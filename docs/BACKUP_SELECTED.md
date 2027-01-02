# Back up a selection

"Back up" on chosen items copies exactly those items to the backup's destination (the bucket, or the drive or folder, whichever is chosen in Back up photos) and keeps the copies on the phone. It is the first slice of "Move to cloud": the second slice adds the check of each copy and the move to the Trash on top of the request described here.

Until now a backup only took whole folders (`BackupSelection.sources`). The folders' backup is unchanged.

## Where it is

- The selection bar, wherever items can be selected (the Photos grid, an album, Search, Map, Tags, Memories, Stats, Collections): More, then **Back up**.
- The viewer: the More menu of the item on screen, **Back up**. Not on a page that is still blurred, not for an item in the Trash, not for a file another app handed over.
- Back up photos: a card, **Your selection**, while something of a selection waits or has failed.

## Rules

1. **Exactly the chosen items.** No other file of their folders is read or copied. Each file gets the ledger key the folders' backup gives it (`BackupSelection.explicit`), so a file backed up from a selection is backed up for the folders' backup too and is never copied twice.
2. **One code path for copying.** The backup worker runs the set through the same engine, target, checks and ledger as every run (`SelectedWork`, `SelectedRun`): a file is recorded only after it is verified at the destination. To a drive it leaves the set at that ledger write, never before; to a bucket it stays in the set, marked as sent, until the bucket's index lists it (rule 14).
3. **Already backed up is skipped and said.** An item the ledger has, unchanged since (same size and modified time), is not copied again: "2 were already backed up." For a bucket, a copy its last check found missing counts as not backed up. A drive is not woken to look: its ledger is believed at the tap, and the folders' backup or Check copies finds a copy that was deleted there.
4. **No confirmation.** Backing up deletes nothing, so nothing is asked, except once for mobile data (rule 6). One line in the snackbar says what happens, with **View** to open Back up photos.
5. **One run at a time.** While a backup runs, the selection is queued behind it and the snackbar says so. Two runs never go together: the selection's work enters the same latch as every run (`BackupRunning`), and when it finds a run going WorkManager tries it again after its back-off (30 seconds for a bucket, 2 minutes for a drive, longer with each try). A second selection is appended after the first.
6. **Network.** A bucket waits for an unmetered network, as "Back up now" does. On mobile data the app asks once, with the size in words; "Use mobile data" lets this selection, and only it, go on any network; "Wait for Wi-Fi" queues it for Wi-Fi. On mobile data the duplicate check of the bucket is not read (as for any run), so a file whose bytes the bucket already holds under another name is sent again. The charger rule of the bucket ("Only while charging") applies as for "Back up now". A drive needs no network and is never asked.
7. **Battery, heat, memory.** The run is paced and deferred by the same rules as "Back up now" (`BackupPass`): a pause ends it at a file boundary and it goes on later from the set.
8. **Left out, with words.** An item in a blurred folder that is not shown now is not taken: show it, then back it up. Items in the Trash, a file another app handed over (it is not in the library) and copies in the backup's own folder are not taken either. The Vault's files are not in the library and cannot be chosen; while an import into the Vault is unfinished nothing is backed up, as for every run.
9. **Not during a restore.** While a restore from the bucket goes, "Back up" says "Restoring from the cloud. Back up when it ends." and queues nothing.
10. **It survives the process.** The set is one small file (`no_backup/backup-selected.log`): a request is written and forced to disk before its work is queued, each change is one appended line, and a line cut short by a kill is passed over. After a kill WorkManager runs the work again and it goes on from the set; a file whose ledger row was written just before the kill leaves the set without a second copy.
11. **A failed item stays, with its reason.** After a run that went through every file, each file it could not record stays in the set as failed: could not be copied, too big for this destination, or no longer on this phone. **Retry** makes them wait again and queues the work. A run that was stopped or lost the destination fails nothing it was still to copy: the rest waits. Two reasons are known before the first copy and are set then, also when that run is stopped afterwards: a file that is no longer on this phone, and one the destination already refused for its size and that has not changed.
12. **Stop.** "Stop" (the page's or the notification's) stops the selection's work with every other backup work. What was copied stays; the set is marked stopped, written down before Stop returns (one appended line, never a rewrite of the file, since Stop is pressed on the main thread), so nothing starts it again by itself (not even after the app is closed right then), and the card offers **Back up** (go on) and **Remove from list** (forget what is not backed up; nothing is deleted anywhere). A new selection or Retry also lets it go on.
13. **A changed destination.** A set that was made for another destination cannot run any more. It is dropped, and the file written again without it, when the destination changes (a drive chosen, a bucket set up, "Stop using": `BackupScheduler.cancelRetries`, which every change ends in), and again whenever a selection is asked for or its work runs.

14. **A file sent to a bucket is done only when the bucket's index lists it.** An uploaded object whose index entry is still only in this phone's journal cannot be found by a restore or another phone. So a file recorded in a run to a bucket stays in the set, marked as sent, and counts as waiting (`Pending`, the request not `finished`) until the run has ended and asked the index: between its upload and that question it is neither done nor "not listed", also after a kill at that moment. After the run has put its index down the worker asks the destination (`KeyedTarget.listed`, which looks at the bucket and tries once more to store the journal) and only a yes makes those files done. A no is loud: the request ends with `flushFailed`, each such file answers `NotListed`, the log says how many, and the card says "sent, but the bucket's list of files could not be updated" with **Retry**. The next run for the selection (Retry, the next selection, or the app coming to the front) copies nothing again and asks the index again. A drive has no index: its file is done at the ledger write.
15. **A request never waits without work.** If the process is killed after a request was written and before its work was queued, the app queues it again when it comes to the front, unless the user stopped it (rule 12). A set that only waits for the bucket's index (rule 14) is started this way at most every 15 minutes, so an index that cannot be stored does not start a run, with its notification, at every return to the app.
16. **Changed rules.** When "Only while charging" is changed for the bucket, each kind of work is started again under the new rule only if that kind was active: a selection's work is queued again as a selection's work, and a run over the folders is started only if one was queued or running. A selection never turns into a backup of the folders.
17. **"Stop using" forgets the selections of that destination**, with the ledger's rows: what waited, what failed and what the finished requests kept. The file is written again at once without them, as it is for "Remove from list" and for a set dropped by rule 13. A place that is set up again later starts with an empty list. In "Stop using" the selections go after the ledger's rows and before the key and this phone's journal, so a kill in between leaves no file marked as sent without a journal.
18. **Setting up the same place again.** When a setup clears the ledger's rows or this phone's records of the bucket (a new repository, one joined with another key, or one joined with the same key that this phone held for another place: the ledger stays, the journal goes), the selections of that place are forgotten at the same moment (`CloudSetupFlow.keep`): a file that was sent and not yet listed would otherwise read as listed, because the journal that held its entry is gone and an empty journal answers "everything is listed". As a second guard, a file marked as sent is listed only while the ledger still has the very row that was recorded for it (the same object, size and time); if not, it goes back to waiting and is sent again (`SelectedRun.ended`). That guard sees lost ledger rows only: a journal lost while the ledger and the set are kept would still read as listed, and it is the forgetting above, not the guard, that covers every place where the journal is deleted today. The row is looked up by the key the ledger row itself carries, so a file renamed between the tap and the run, or one whose key changed because a twin with its name came or went, is done after one run. A setup that fails after the selections were forgotten (a full phone at the ledger, a restore that did not stop) has still dropped the list: nothing is lost but the list, and the items can be chosen again.
19. **A selection's run leaves the folders' backup alone.** Its ending does not cancel a retry the folders' backup has waiting, and its own retries are work for the selection again. A library that cannot be read is tried again as for every run, by the run's own count of failed reads in a row (`RunGuard.libraryFailed`, three tries, then reported): the waits behind a running backup (rule 5) are not counted, and the count starts again when the library is read. And a selection that runs without the foreground never sends a file that cannot finish in ten minutes over and over: after two counted cuts of a file, or a slice that copied nothing, its work ends, the files stay waiting, and a notice and the card say that the app must be open (docs/BACKUP_UNATTENDED.md section 11, `SelectedPark`). `await` does not return for such a request until a run with the app open has taken it. A selection that is queued keeps the automatic backup of the library from starting, and waits only for a run over the library that is going; when that run leaves, the selection goes next.

## How it runs

- `SelectedBackups.ask` sorts the chosen items (`SelectedAsk`), writes the request (`FileSelectedStore`) and hands the work to WorkManager (`BackupScheduler.startSelected`, through `SelectedQueue`, which holds the rules of when work is queued): unique work `photo-backup-selected-wifi` or `-mobile`, policy APPEND_OR_REPLACE, with the tag every backup work has, so Stop and the page follow it.
- `BackupWorker` with the input `selected` asks `SelectedWork` for its files in place of the folders' files, hands the engine a ledger that tells the set of each row (`SelectedRun.ledger`), and tells the set how the run ended (`SelectedRun.ended`). Everything else is the worker's own: the destination checks, the foreground notification ("N of M files"), the pacing, the ending saved for the page, the retry after a lost connection (a retry of its own kind, `retrySelectedIn`, never a run over the folders).
- Work that finds nothing waiting ends at once and leaves no ending and no notification.

## For "Move to cloud" (the next slice)

```kotlin
// Off the main thread. covered: the grid's rule is PrivateBlur.current::isBlurred.
val answer = SelectedBackups.ask(context, chosen, library, covered, mobileData = null)
when (val plan = answer.plan) {
    is AskPlan.Go -> answer.requestId            // in the set (on disk); its work is handed to WorkManager, which queues it on its own thread
    is AskPlan.MobileData -> ...                 // ask, then call ask again with mobileData = true or false
    is AskPlan.NothingToDo -> plan.sorted        // already backed up, or left out
    else -> ...                                  // NoDestination, Restoring, VaultFirst, PhoneFull: nothing was queued
}
// plan.sorted: items (in the set), already, tooBig, refused (by library id, with the reason).

SelectedBackups.progress(context, requestId)     // Flow<SelectedProgress?>: total, done, pending, failed, notListed; null once forgotten
val end = SelectedBackups.await(context, requestId) // returns when no file of it waits to be copied and the run has asked the index; no time limit
end?.flushFailed                                 // true: files were uploaded, the run ended, and it could not confirm that the bucket's index lists them
end?.outcomeOf(mediaId)                          // Done(copy), Pending, NotListed, Failed(reason) or NotInRequest
```

`outcomeOf(mediaId)`, for the request it is asked of:

| Answer | Meaning |
|---|---|
| `NotInRequest` | The id was not put into this request's set: left out at the tap (blurred, in the Trash, too big, not in the library, a copy in the backup's folder, already backed up), part of another request, or unknown. **The request says nothing about it. Never done.** |
| `Pending` | In the set: waiting to be copied, or sent to the bucket by a run that has not yet ended and asked the index. |
| `NotListed` | Uploaded, the run that sent it has ended, and that run could not confirm that the bucket's index lists it: the index, asked at that end, said no (the flush failed), or the backup's own list could not be read then, so the copy could not be vouched for and the index was not asked. Never check or remove a phone copy for it. A file is `Pending`, not `NotListed`, from the moment a run sends it until that run has asked. A file that an earlier run left `NotListed` stays `NotListed` while a later run goes (that run sends nothing again, so nothing changes until it asks at its end). It becomes `Done` when a later run's question is answered yes; follow `progress`. |
| `Failed(reason)` | Not backed up: `NOT_COPIED`, `TOO_BIG` or `GONE`. |
| `Done(copy)` | A member of the request that is backed up: copied and verified by its runs, or found by them in the ledger with the size and modified time it has now and present at the destination; for a bucket also listed by the index. `copy` is the ledger row of that copy (`BackupRecord`: key, size, modified time, the drive's path or the bucket's object `o/<id>`, when), or null when it was not kept (a request written by an older build): then the ledger is asked. |

The members are kept with the request (`SelectedRequest.members`), on disk too, so the answer is the same after a restart and after the file was rewritten. `Done` is answered only for a member that neither waits, nor failed, nor is unlisted.

**`Done` is not a licence to remove the phone's copy.** It says the file, as it was when it was copied, is at the destination. The file can be edited afterwards, and the copy can be lost afterwards. A caller that is about to remove the phone's copy must check every item again itself, the `Done` ones as well as those of `sorted.already` (which this request did not copy): compare `copy` (size, modified time, and the content hash the bucket keeps for the object) with the file as it is now, and check that the copy is still there and listed. It must also check that `request.target` is the destination chosen now: a request made for another destination can still answer `Done` for the old one until it is dropped.

`copy` is the row of the copy this request's file was done on. A later upload of the same file by another request (the file was edited and chosen again) does not change it: that copy is the later request's, with its own `NotListed` or `Done`.

A duplicate: when the bucket already holds the same bytes under another file, nothing is uploaded and the ledger row names the other file's object (`destPath` is the twin's `o/<id>`). `Done(copy)` then points at an object that is not this file's own, and this file has no index entry of its own; a restore gets it through the twin. The row does not say that it is a duplicate, so a check that looks for this file's own object or index entry must allow for it.

A finished request stays known until eight newer ones have finished, or until "Remove from list", "Stop using" or another destination forgets it: `progress` and `await` then answer null, which is not done either.

### What slice B changes in its port

`PhoneBackupSelected` was written against the first shape of `SelectedOutcome` and does not compile against this branch (`Done` is a class now, and there is a new answer). The changes:

```kotlin
when (val o = progress.outcomeOf(mediaId)) {
    is SelectedOutcome.Done -> uploadedAndListed(o.copy)     // was: SelectedOutcome.Done ->. Keep o.copy: it is the copy to verify (null: ask the ledger)
    SelectedOutcome.NotInRequest -> notBackedUpByThisRequest // new. Never maps to done: the request says nothing about this id
    SelectedOutcome.NotListed -> uploadNotListed             // final for this run: the index was asked and said no
    SelectedOutcome.Pending -> stillWaiting                  // await has not returned, or the request was stopped
    is SelectedOutcome.Failed -> failed(o.why)
}
```

- Check `progress.request.target` against the destination chosen now before anything else: a request for another destination is not an answer about this one.
- `await` returns only when the run has ended and asked the index, so a `NotListed` seen after `await` is that run's answer, not a moment in between. `await` has no time limit: a request the user stopped, or whose work was killed or waits for Wi-Fi or the charger, stays `Pending` and `await` keeps waiting. B must bound its own wait (today its port ends only on B's cancel).
- Act on the snapshot `await` returned. "Asked" is kept per destination, not per request: when another request later sends files to the same bucket, a file this request left `NotListed` reads `Pending` again until that run has asked. Reading `progress` again later can therefore differ from what `await` returned; neither answer is `Done`.
- `progress` and `await` answer null for a request that was forgotten ("Remove from list", "Stop using", another destination, a setup of the same place that cleared its records): not done.
- Verify every item before the phone's copy goes, `Done` ones included (see above), and allow for a duplicate's row.

### What is checked by reading the source only

These need Android or the page to run, so the tests read the code for them (`SelectedWiringTest`): the order of the steps in `CloudStores.forgetNow` (the selections go after the ledger's rows and before the key and the journal), the `forgetSelections` lambda in `CloudSetupPage`, `BackupScheduler.cancelRetries` calling `SelectedBackups.destinationChanged`, a selection's ending not dropping the folders' waiting retry, `reapplyRules` starting each kind only if it was active, and Stop writing before it returns. The rules behind them are tested by running them (`SelectedQueueTest`, `SelectedSetTest`, `CloudSetupFlowTest`).

## Not done, and limits

- Stop is pressed on the main thread and writes one line there. In a process that has not used the set yet, that first use also reads the whole list (a small file), and it can wait for a rewrite of the list that the worker is doing at that moment.

- A selection queued behind a long run starts up to the back-off after that run ends, not at once (rule 5).
- The card counts; it does not list the failed items or open them.
- The selection is cleared when "Back up" is tapped, whatever the answer: also when some or all items were left out, when no destination is chosen, during a restore, when the phone is full, while a Vault import is unfinished, and when the question about mobile data is dismissed.
- "Already backed up" is judged against the library as the screen has it at the tap, which can be the list kept from the last look: a file edited a moment ago can still be counted as backed up on its old size and time. The run itself reads the library again and copies a file as it is then.
- The ending of a selection's run is saved like any run's, so it replaces "Last backup" on the page (with the selection's counts) until the next run.
- The names of the files of a selection, their destination and where each copy is stay in `backup-selected.log` after they are backed up, until eight newer selections have finished and the file is next rewritten (at least every 200 changes), or until "Remove from list", "Stop using" or another destination, which rewrite it at once.
- Nothing here removes anything from the phone, the drive or the bucket.
- "Already backed up" at the tap is the ledger's word; it does not say the bucket's index lists that older file. "Move to cloud" must check those copies itself.
- The package gained one function, `KeyedTarget.listed()` (default true; the bucket target answers from its journal after trying to store it), and one fix: `CloudIndex` no longer takes a journal it could not read to its end for an empty one (it asks again at every question, so `listed()` answers false and no rewrite drops the entries it did not read).

## For the owner to confirm

1. **A private folder that is shown is backed up.** Only an item that is blurred and not shown now is left out ("show them first"). Once the blur is lifted, or the viewer shows the page, the item is backed up like any other, as the folders' backup already takes a private folder that is chosen. To a bucket it keeps its private mark; to a drive the copy is a plain file. The other choice is to refuse every item of a private folder.
2. **The selection is cleared when "Back up" is tapped**, also when the answer is that some items were left out, that mobile data is asked about (and the question is then dismissed), that no destination is chosen, that a restore or a Vault import is going, or that the phone is full. The other choice is to keep the selection until the backup is accepted.
3. **"Listed" is the package's word, with its limit.** `KeyedTarget.listed()` for a bucket means "this phone's journal has no entry left to store". A journal record that does not open (damaged on disk) is skipped when the journal is read, so a damaged record reads as nothing waiting, and the file it was for reads as listed although no segment may hold its entry. This is how the package reads its journal for every run, not something this slice added; "Move to cloud" relies on it. To decide: accept it (B checks the index itself before it removes a phone copy), or change the package so a record that does not open counts as waiting.

## Words for owner sign-off

Menu entry (selection bar More menu, viewer More menu): **Back up**

Snackbar, with the action **View** where marked:

| When | Words |
|---|---|
| Started (View) | Backing up 12 photos |
| Started, mixed (View) | Backing up 1,200 photos, 3 videos |
| Some were backed up before (View) | Backing up 5 photos. 2 were already backed up. |
| A backup is running (View) | 12 photos will be backed up after the backup that is running |
| A bucket, no Wi-Fi now (View) | 12 photos will be backed up on Wi-Fi |
| Some are blurred (View) | Backing up 4 photos. 2 are blurred and were left out: show them first. |
| Some are in the Trash (View) | Backing up 4 photos. 1 is in the Trash and was left out. |
| Some are copies in the backup's folder (View) | Backing up 4 photos. 2 are already copies in the backup's own folder. |
| Some are too big (View) | Backing up 4 photos. 1 is too big for this destination. |
| All backed up before | All 7 are already backed up |
| One item, backed up before | Already backed up |
| One item, blurred | Not backed up. It is blurred: show it first. |
| One item, in the Trash | Not backed up. It is in the Trash. |
| One item from another app | Not backed up. It was not saved to your library. |
| One item, a copy in the backup's folder | Not backed up. It is a copy in the backup's own folder. |
| One item, too big | Not backed up. It is too big for this destination. |
| Nothing could be taken | Nothing to back up. 2 were already backed up. 3 are blurred and were left out: show them first. |
| No destination chosen (View) | Choose where to back up first |
| A restore is going | Restoring from the cloud. Back up when it ends. |
| A Vault import is unfinished | Finish adding to the Vault first |
| The phone is full | Not backed up. The phone has no room to keep the list. Free up some space and try again. |
| The backup engine cannot be used | Not backed up. Backup cannot be used right now. Restart the app and try again. |

The question about mobile data (a bucket, the phone on mobile data):

- Title: **Use mobile data?**
- Text: The phone is on mobile data. Backing up 12 photos sends about 48.0 MB.
- Buttons: **Use mobile data**, **Wait for Wi-Fi**

The card on Back up photos (it starts with "Your selection."):

| When | Words | Buttons |
|---|---|---|
| Its run is going | Your selection. Backing up your selection: 5 to go | none (Stop is on the main card) |
| It waits for a run, the network or the charger | Your selection. 5 selected items are waiting to be backed up | none |
| After a Stop | Your selection. 5 selected items are not backed up yet | Back up, Remove from list |
| Sent by a run that was cut off before it asked the bucket's list | Your selection. 3 selected items are not backed up yet | Back up, Remove from list |
| Some failed | Your selection. 3 selected items were not backed up: 1 could not be copied, 2 are no longer on this phone | Retry, Remove from list |
| Too big | Your selection. 1 selected item was not backed up: 1 is too big for this destination | Retry, Remove from list |
| The bucket's index could not be updated | Your selection. 3 selected items were sent, but the cloud backup's list of files could not be updated. Not backed up yet: a restore would not find them. | Retry, Remove from list |
| The index is being tried again | Your selection. Updating the cloud backup's list for 3 selected items | none |

The notification and the main card of Back up photos are those of every backup: "Backing up photos", "5 of 12 files, 20.1 MB of 48.0 MB", Stop.
