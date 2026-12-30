# Back up a selection

"Back up" on chosen items copies exactly those items to the backup's destination (the bucket, or the drive or folder, whichever is chosen in Back up photos) and keeps the copies on the phone. It is the first slice of "Move to cloud": the second slice adds the check of each copy and the move to the Trash on top of the request described here.

Until now a backup only took whole folders (`BackupSelection.sources`). The folders' backup is unchanged.

## Where it is

- The selection bar of the Photos grid and of an album: More, then **Back up**.
- The viewer: the More menu of the item on screen, **Back up**. Not on a page that is still blurred, not for an item in the Trash, not for a file another app handed over.
- Back up photos: a card, **Your selection**, while something of a selection waits or has failed.

## Rules

1. **Exactly the chosen items.** No other file of their folders is read or copied. Each file gets the ledger key the folders' backup gives it (`BackupSelection.explicit`), so a file backed up from a selection is backed up for the folders' backup too and is never copied twice.
2. **One code path for copying.** The backup worker runs the set through the same engine, target, checks and ledger as every run (`SelectedWork`, `SelectedRun`): a file is recorded only after it is verified at the destination, and it leaves the set at that ledger write, never before.
3. **Already backed up is skipped and said.** An item the ledger has, unchanged since (same size and modified time), is not copied again: "2 were already backed up." For a bucket, a copy its last check found missing counts as not backed up. A drive is not woken to look: its ledger is believed at the tap, and the folders' backup or Check copies finds a copy that was deleted there.
4. **No confirmation.** Backing up deletes nothing, so nothing is asked, except once for mobile data (rule 6). One line in the snackbar says what happens, with **View** to open Back up photos.
5. **One run at a time.** While a backup runs, the selection is queued behind it and the snackbar says so. Two runs never go together: the selection's work enters the same latch as every run (`BackupRunning`), and when it finds a run going WorkManager tries it again after its back-off (30 seconds for a bucket, 2 minutes for a drive, longer with each try). A second selection is appended after the first.
6. **Network.** A bucket waits for an unmetered network, as "Back up now" does. On mobile data the app asks once, with the size in words; "Use mobile data" lets this selection, and only it, go on any network; "Wait for Wi-Fi" queues it for Wi-Fi. On mobile data the duplicate check of the bucket is not read (as for any run), so a file whose bytes the bucket already holds under another name is sent again. The charger rule of the bucket ("Only while charging") applies as for "Back up now". A drive needs no network and is never asked.
7. **Battery, heat, memory.** The run is paced and deferred by the same rules as "Back up now" (`BackupPass`): a pause ends it at a file boundary and it goes on later from the set.
8. **Left out, with words.** An item in a blurred folder that is not shown now is not taken: show it, then back it up. Items in the Trash, a file another app handed over (it is not in the library) and copies in the backup's own folder are not taken either. The Vault's files are not in the library and cannot be chosen; while an import into the Vault is unfinished nothing is backed up, as for every run.
9. **Not during a restore.** While a restore from the bucket goes, "Back up" says "Restoring from the bucket. Back up when it ends." and queues nothing.
10. **It survives the process.** The set is one small file (`no_backup/backup-selected.log`): a request is written and forced to disk before its work is queued, each change is one appended line, and a line cut short by a kill is passed over. After a kill WorkManager runs the work again and it goes on from the set; a file whose ledger row was written just before the kill leaves the set without a second copy.
11. **A failed item stays, with its reason.** After a run that went through every file, each file it could not record stays in the set as failed: could not be copied, too big for this destination, or no longer on this phone. **Retry** makes them wait again and queues the work. A run that was stopped or lost the destination fails nothing: the rest waits.
12. **Stop.** "Stop" (the page's or the notification's) stops the selection's work with every other backup work. What was copied stays; the set is marked stopped, so nothing starts it again by itself, and the card offers **Back up** (go on) and **Remove from list** (forget what is not backed up; nothing is deleted anywhere). A new selection or Retry also lets it go on.
13. **A changed destination.** A set that was made for another destination cannot run any more and is dropped the next time a selection is asked for or its work runs.

14. **A file sent to a bucket is done only when the bucket's index lists it.** An uploaded object whose index entry is still only in this phone's journal cannot be found by a restore or another phone. So a file recorded in a run to a bucket stays in the set as "uploaded, not listed"; after the run has put its index down the worker asks the destination (`KeyedTarget.listed`, which looks at the bucket and tries once more to store the journal) and only a yes makes those files done. A no is loud: the request ends with `flushFailed`, each such file answers `NotListed`, the log says how many, and the card says "sent, but the bucket's list of files could not be updated" with **Retry**. The next run for the selection (Retry, the next selection, or the app coming to the front) copies nothing again and asks the index again. A drive has no index: its file is done at the ledger write.
15. **A request never waits without work.** If the process is killed after a request was written and before its work was queued, or the work was cancelled with the rest when the bucket's rules changed, the app queues it again when it comes to the front, unless the user stopped it (rule 12).

## How it runs

- `SelectedBackups.ask` sorts the chosen items (`SelectedAsk`), writes the request (`FileSelectedStore`) and queues the work (`BackupScheduler.startSelected`): unique work `photo-backup-selected-wifi` or `-mobile`, policy APPEND_OR_REPLACE, with the tag every backup work has, so Stop and the page follow it.
- `BackupWorker` with the input `selected` asks `SelectedWork` for its files in place of the folders' files, hands the engine a ledger that tells the set of each row (`SelectedRun.ledger`), and tells the set how the run ended (`SelectedRun.ended`). Everything else is the worker's own: the destination checks, the foreground notification ("N of M files"), the pacing, the ending saved for the page, the retry after a lost connection (a retry of its own kind, `retrySelectedIn`, never a run over the folders).
- Work that finds nothing waiting ends at once and leaves no ending and no notification.

## For "Move to cloud" (the next slice)

```kotlin
// Off the main thread. covered: the grid's rule is PrivateBlur.current::isBlurred.
val answer = SelectedBackups.ask(context, chosen, library, covered, mobileData = null)
when (val plan = answer.plan) {
    is AskPlan.Go -> answer.requestId            // in the set, its work queued
    is AskPlan.MobileData -> ...                 // ask, then call ask again with mobileData = true or false
    is AskPlan.NothingToDo -> plan.sorted        // already backed up, or left out
    else -> ...                                  // NoDestination, Restoring, VaultFirst, PhoneFull: nothing was queued
}
// plan.sorted: items (in the set), already, tooBig, refused (by library id, with the reason).

SelectedBackups.progress(context, requestId)     // Flow<SelectedProgress?>: total, done, pending, failed, notListed; null once forgotten
val end = SelectedBackups.await(context, requestId) // returns when no file of it waits to be copied
end?.flushFailed                                 // true: files were uploaded and the bucket's index does not list them
end?.outcomeOf(mediaId)                          // Done, Pending, NotListed or Failed(reason), for a file that was put into this request
```

Only `Done` is "uploaded and listed". `NotListed` is "uploaded, the index flush is pending or failed": never check or remove a phone copy for it. It becomes `Done` in a later run; follow `progress` to see it.

A finished request stays known until eight newer ones have finished. The items of `sorted.already` were not copied by this request: a caller that is about to remove the phone's copy must check each copy itself, for those too.

## Not done, and limits

- A selection queued behind a long run starts up to the back-off after that run ends, not at once (rule 5).
- The card counts; it does not list the failed items or open them.
- The selection is cleared when "Back up" is tapped, also when the answer is that some items were left out.
- Nothing here removes anything from the phone, the drive or the bucket.
- "Already backed up" at the tap is the ledger's word; it does not say the bucket's index lists that older file. "Move to cloud" must check those copies itself.
- The package gained one function, `KeyedTarget.listed()` (default true; the bucket target answers from its journal after trying to store it).

## For the owner to confirm

1. **A private folder that is shown is backed up.** Only an item that is blurred and not shown now is left out ("show them first"). Once the blur is lifted, or the viewer shows the page, the item is backed up like any other, as the folders' backup already takes a private folder that is chosen. To a bucket it keeps its private mark; to a drive the copy is a plain file. The other choice is to refuse every item of a private folder.
2. **The selection is cleared when "Back up" is tapped**, also when the answer is that some items were left out or that mobile data is asked about. The other choice is to keep the selection until the backup is accepted.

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
| A restore is going | Restoring from the bucket. Back up when it ends. |
| A Vault import is unfinished | Finish adding to the Vault first |
| The phone is full | Not backed up. The phone has no room to keep the list. Free up some space and try again. |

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
| Some failed | Your selection. 3 selected items were not backed up: 1 could not be copied, 2 are no longer on this phone | Retry, Remove from list |
| Too big | Your selection. 1 selected item was not backed up: 1 is too big for this destination | Retry, Remove from list |
| The bucket's index could not be updated | Your selection. 3 selected items were sent, but the bucket's list of files could not be updated. Not backed up yet: a restore would not find them. | Retry, Remove from list |
| The index is being tried again | Your selection. Updating the bucket's list for 3 selected items | none |

The notification and the main card of Back up photos are those of every backup: "Backing up photos", "5 of 12 files, 20.1 MB of 48.0 MB", Stop.
