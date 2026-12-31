# What is in the bucket is always shown and can be restored

Written 31 Dec 2026 on `feat/library-integrity`. The engine's rules are in the package's own page,
[sealed-bucket/spec/LIBRARY_CHECK.md](../sealed-bucket/spec/LIBRARY_CHECK.md). This page is the app's side: what the Cloud library shows, the
words that are new (for the owner to sign off), and what was decided. The recovery code's part is in
[CLOUD_BACKUP.md](CLOUD_BACKUP.md) section 8.1, and its words are in section 4 here.

## 1. What changed on the Cloud library screen

1. The list shows as before, at once (the saved list, then the bucket's parts).
2. Then the app compares the list with the files the bucket itself holds, behind the grid: one listing request for every 1,000 files. The
   state line over the tiles says "Checking your library" with the items so far, and claims no total while this goes on.
3. A file that is in the bucket and in no part of the list is **added to the grid** from its own record (one small read each, at most 2,000
   a visit, kept on the phone still encrypted so the next visit does not ask again). It can be opened and restored like any other.
4. When such files were found the banner says how many, and that the next backup adds them to the list. The next backup run does that
   in its own check, which that finding makes due at once instead of within a week.
5. When the comparison could not be finished (no network, mobile data not allowed, the bucket stopped answering, more files than one visit
   reads) the banner says so with Try again, the state line says "so far" and no total. **With no item to show, "Nothing in the cloud yet" is
   said only when the bucket's own files were compared, none is left out and no part of the list is unread**; otherwise the page says "No
   items to show yet" with the banner's words, and Try again whenever another try can change what is shown (not after a finished
   comparison with nothing more to read), and "Checking your library" while the comparison goes on. When another try would read the same files again
   (more than 20,000 files in no part of the list, or no room on the phone to keep what was read) there is no Try again, and the banner
   says the next backups add them.
6. A part of the list that cannot be read is said only while a file may be missing with it, with Try again when the comparison did not
   finish or more can be read. Once every file of the bucket is on the screen,
   the warning goes. The Back up page's "damaged" count follows the same rule after the next check.
7. Two different photos that share a folder and a name are two tiles. Only the same photo sent twice (the same bytes) is one tile with
   "+1 older". A photo edited in place now shows as two tiles (the old version and the new one).

A restore names files the same way: a file of a lost part of the list is restored from its own record, and an item is called "not in the
bucket any more" only when the bucket was listed to its end and does not hold it.

## 2. New words (for sign-off)

| Where | Words |
|---|---|
| Cloud library, state line while the cloud's files are compared with the list | Checking your library. 31 items so far, 48.4 MB. |
| Cloud library, banner, files found that the list does not name (one) | 1 item is shown here, and the next backup adds it to the list. |
| The same, several | 23 items are shown here, and the next backup adds them to the list. |
| Cloud library, banner with Try again, files that could not be shown this visit (one) | 1 item in your cloud is not shown here yet. It is not gone. |
| The same, several | 310 items in your cloud are not shown here yet. They are not gone. |
| Cloud library, banner with no Try again, files that another visit would not show either (one) | 1 item in your cloud is not shown here yet. It is not gone, and the next backups add it. |
| The same, several | 310 items in your cloud are not shown here yet. They are not gone, and the next backups add them. |
| Cloud library, banner with Try again, the comparison could not be finished | Could not check everything in your cloud. Some items may be missing here; they are not gone. |
| Cloud library, no item to show and the bucket not known to be empty, title (the text under it is the banner's own words, with Try again when the banner has it) | No items to show yet |
| Cloud library, state line while the list is not known to be whole | 31 items so far, 48.4 MB |
| Cloud library, state line of a whole list | 18,204 items in your cloud, 96.1 GB |

Words that did not change and now show in fewer cases: "Part of the list cannot be read ..." (only while a file may be missing with it; how
many parts is no longer said).

The screen's layout (UI polish, 31 Dec): one state line over the tiles says what is on screen (how much is in the cloud, loading, checking,
offline, mobile data, a cloud that cannot be read now) and carries the one button when the state itself has one (Use mobile data this time,
Try again); a banner is only for something wrong with the list, one at a time, with its own Try again. The state line and the banner never
both carry a button, and a page with no tiles has its title as its state and one button at most. The bottom footer is gone.

## 3. Decisions made here (the owner can overrule each)

| Decision | Taken | The other way |
|---|---|---|
| Who writes the found entries into the list | The backup, in its next run. The library only shows them, and stays read-only | The library writes a segment itself: one run sooner, and every screen becomes a writer |
| A file with no hash in the list | **Uploaded again** when its time changed (as before this branch), so it gets a full entry and "Free up space" can vouch for it. Reading its object back and hashing it is built and tested, and off | Turn read-back on: no second upload, but the file is then held only by an entry marked rebuilt, which the copy check of Free up space never accepts, so it could never be freed |
| A lost middle part of the list and Free up space | Back up says no damage once every file has an entry; Free up space still refuses a list with a gap and stays paused (safe) | Write a replacing segment (format review), or let the copy check accept such a gap |
| More files in no part of the list than one visit reads | The phone keeps up to 20,000 of their records (about 42 MB at most, only in that state), 2,000 more each visit | Keep fewer and read them again each visit |
| A key store that does not answer at setup | Its own words (restart the phone), never "free up space". No new key is made under the old name, also when no cloud file is kept: the same key seals the Vault | Make a new key when nothing of the cloud backup is kept: would orphan the Vault's files |
| Photos that share a folder and a name | Never one tile unless the bytes are the same | Also fold an edit under its newer version (same date taken and size in pixels): tidier, and a wrong guess hides a photo |
| "Damaged" after a repair | Not said once every file of the bucket has an entry | Write a segment that replaces the lost numbers: needs a format review, since no version 1 writer ever wrote one |

## 4. Words of the recovery code's safety and of the Privacy page list (for sign-off)

What was built is in [CLOUD_BACKUP.md](CLOUD_BACKUP.md) section 8.1.

`{NAME}` is the app's name (`AppInfo.NAME`). Source of every Kotlin string: `app/src/main/kotlin/com/markfoundry/gallery/ui/backup/RecoveryText.kt` unless a file is named.
Nothing is changed in the strings that already existed (Show the recovery code row, its summary, the lock prompt title and text, "The code is not on this phone any more...", Copy, Done, Cancel).

### A. The reminder card (Back up photos, cloud destination, until the check is done)

| Where | Words |
|---|---|
| Card text | Check that you wrote the recovery code down. It is the only way to open this backup on a new phone, and {NAME} cannot get it back for you. Use Show the recovery code below if you need to see it again. |
| Card button | I wrote it down |
| Snackbar after a right answer | Thank you. The recovery code was checked. |

### B. The check (after the card button)

| Where | Words |
|---|---|
| System screen-lock prompt, title (existing) | Recovery code |
| System screen-lock prompt, text (new) | Confirm it is you to check the recovery code. |
| Dialog title | Check your copy of the code |
| Dialog text | Type the last 4 characters of the recovery code from the copy you wrote down. Typing all of the code works too. |
| Field label | Last 4 characters or all of the code |
| Buttons | Check, and Cancel (existing word) |
| Wrong answer, under the field | That is not the recovery code. Look at your copy again. |
| No code on the phone to compare with, under the field | The recovery code saved on this phone cannot be read, so it cannot be checked here. Keep the copy you wrote down safe. Setting the backup up again with the whole code checks it, once this phone can keep a key again. |
| Setup, the phone's key store did not answer (`CloudSetupFlow.KEY_STORE_FAILED`), title | Could not keep the key on this phone |
| The same, body | This phone's key store did not answer, so the key was not kept. Restarting the phone may help. If it does not, this phone cannot keep a backup key for now. The recovery code you wrote down opens this backup, here later or on another phone. The backup that was running was stopped: Back up now starts it again. |

On a phone with no screen lock the check opens straight at the dialog (no prompt). Showing the code there still says the existing "Set a screen lock on this phone to see the recovery code again."

### C. Save as a file and Print (under the code, in the new-code step of setup and in the "Show the recovery code" dialog)

| Where | Words |
|---|---|
| Buttons | Save as a file, Print |
| Note under the buttons | The sheet holds the code and where the backup is, never your cloud's key. It goes only where you choose, and {NAME} never sends it anywhere. Anyone who has the sheet and a key for your cloud can open the backup, and a cloud drive keeps a copy on someone else's computer. |
| Second note | Android shows the sheet in its own print screen, which {NAME} cannot keep out of screenshots. |
| After a save | Saved the recovery sheet. |
| A save that failed | Could not save the file. Try another place. |
| Print that could not start | Could not open the print screen on this phone. |
| File name offered by the picker | `{slug}-backup-sheet.txt` (for example photos-backup-sheet.txt) |
| Print job name (shown by Android's print queue, default PDF name) | `{slug}-backup-sheet` |

### D. The recovery sheet itself (file text and printed page)

```
Recovery sheet for the cloud backup in {NAME}

Recovery code
XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX-XXXX

Where the backup is
Endpoint: <host>
Region: <region>
Bucket: <bucket>
Folder: <folder>            (only when a folder was typed)

Made on <date, long form, the phone's language>

To open this backup on a new phone, install {NAME} and choose Back up to the cloud. Type the details above and a key for your cloud from your provider. When the app finds the backup, it asks for the recovery code.

This sheet does not hold the key for your cloud. Keep that key where you keep your provider's login.

Keep this sheet private. Anyone who has it and a key for your cloud can open the backup. A cloud drive keeps a copy on someone else's computer.
```

### E. Privacy page ("What is in it" rows, `settings/PrivacyReport.kt`) and PRIVACY.md

| Where | Words |
|---|---|
| Settings and your choices: grid_hints.xml | Two one-time hints: whether the scroller's tip was shown, and whether you said no to Lift subject. Nothing about a photo |
| Library index group: profileInstalled | A note from Android's profile installer that this app's start-up profile was installed, so it starts faster. Nothing about a photo |
| cloud.json (changed) | Where the cloud backup goes (endpoint, region, bucket, folder), which bucket you allowed, the charging rule, how much room the cloud library's saved copies may take and whether you checked your copy of the recovery code. No key and no code |
| PRIVACY.md, intro of "What Photos keeps on your phone" | ...The folders are the app's own: `files`, `no_backup`, `databases`, `cache` and `shared_prefs`, and, for the log file only, `external`... |
| PRIVACY.md, cloud.json row (changed) | ...the charging rule, how much room the cloud library's saved copies may take and whether you checked your copy of the recovery code (a yes or no). No key and no code |
| PRIVACY.md, new rows | `profileInstalled` and `grid_hints.xml` (same words as above; the second adds: It may have a `.bak` copy while it is rewritten) |
| PRIVACY.md, "A few more things" (new bullet) | The cloud backup's recovery code shows only on screens that Android keeps out of screenshots and the recent-apps list, and after your screen lock when you ask to see it again. Copy clears it from the clipboard a minute later, and it is never written to a log or a notification. If you choose Print, Android's own print screen shows the sheet, and Photos cannot keep that screen out of screenshots. (First words: "shows in Photos only on screens that...") |
| PRIVACY.md, "Files you add or make" (new bullet) | Recovery sheet. From the cloud backup's recovery code (where it is first shown, and again after your screen lock) you can choose Save as a file or Print. The sheet holds the code and where the backup is (endpoint, region, bucket and folder), never your bucket's key. It goes only where you choose, through Android's file picker or print screen. Photos keeps no copy and never sends it to the bucket. Anyone who has the sheet and a key for your cloud can open the backup, and a cloud drive keeps a copy on someone else's computer. |

## 5. Not seen

No screen was looked at on a phone for this. The states have debug scenarios in `DemoCloudLibrary` (`ready-checking`, `ready-repairing`,
`ready-not-shown`, `ready-not-shown-for-now`, `ready-could-not-check`, `ready-gaps-whole`, `empty-not-read`).

## 6. Still open (for the owner)

- **The other readers.** The browser viewer (`sealed-bucket/js`), the iPhone core (Swift) and the Rust core still fold entries by folder and
  name, and none of them looks at `o/`: two different photos with one name are one tile there, and a file in no part of the list is not
  shown. Only the Android app has the new rules.
- **Read-back is off** (section 3): a second upload after a lost part of the list is back, by choice, until the copy check accepts it.
- **Free up space after a lost middle part** stays paused (section 3). Its words are on its own branch and were not changed here.
- **A key that is there and cannot be read** fails every setup, now with its own words, which no longer promise that setting up again
  works. Stop using removes the file, never the key. What mends such a key on a real phone is not known here.
- **A file in the bucket whose length is not the one its listing gave** is left alone and does not keep the list "not complete", as a
  file that does not open: nothing could restore it. The other way: count it as not shown, for ever.
- **More than 2,000 files under `o/` that are not this backup's**, sorting before its own, would hide its own unlisted files from every
  visit (LIBRARY_CHECK.md section 7). No bucket the app wrote is like that.
- **The reminder card after the phone's key was lost** stays until the backup is set up again with the whole code (the words now say so).
- **Save as a file after the app was killed behind the picker** leaves an empty file (it is removed when the place allows it): the
  picker's result comes back to a dialog that is not rebuilt. Moving the picker to the page was not done.
- **The mobile-data figure** counts the list and the listing pages, not the records of files the list does not name (at most about 4 MB a visit).
