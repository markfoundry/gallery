# Privacy

Photos (working name), version 0.1. Written 25 December 2026.

## The short version

- **Photos collects nothing.** It has no internet permission and no server, so it cannot send anything anywhere.
- **What it makes stays on your phone,** in the app's own storage. Android does not back it up, and uninstalling Photos removes it.
- **No third party gets any data.** No account, no ads, no analytics, no crash reports.

This page matches what the app shows under **Settings > Privacy**. That page reads the permission list from Android while the app runs, and lists every file below with its size.

## What Photos can access

| Permission | Shown as | Why | When it is asked |
|---|---|---|---|
| `READ_MEDIA_IMAGES` and `READ_MEDIA_VIDEO` (Android 13 and newer), `READ_MEDIA_VISUAL_USER_SELECTED` (Android 14 and newer), `READ_EXTERNAL_STORAGE` (Android 11 and 12) | Photos and videos | To show your library | At first start. On Android 14 and newer you can allow only some photos |
| `ACCESS_MEDIA_LOCATION` | Photo locations | To show where a photo was taken and to group trips. Places stay in a local index on the phone | With photo access |
| `READ_MEDIA_AUDIO` | Music and audio | Only for Library > Audio | The first time you open Audio (Android 13 and newer; before that the storage permission covers it) |
| `MANAGE_MEDIA` (optional, Android 12 and newer) | Media management | To move, delete and edit without a prompt each time. Deletes still go to Trash first | Offered once. You allow it in Android's settings, or not |
| `USE_BIOMETRIC` | Fingerprint or face | To open the Vault | No prompt |
| `POST_NOTIFICATIONS` | Notifications | Only for a scan or backup you start | When you tap Scan now or Back up now (Android 13 and newer). A backup runs the same if you say no; only its notification is hidden |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `WAKE_LOCK` | Work in the background | To finish a scan or backup you start, with a notification | No prompt |
| `...DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Internal messages | Added by an Android library so the app can talk to itself. Other apps cannot use it | No prompt |
| `INTERNET` | | **Not requested.** Removed from the app on purpose, and a build check fails if any library adds it back | Never |

`ACCESS_NETWORK_STATE` and `RECEIVE_BOOT_COMPLETED`, which some libraries add, are removed too.

## What Photos keeps on your phone

All of it is in the app's private storage, which other apps cannot read. Android's backup and device-to-device transfer are turned off for every part of it. The folders are the app's own: `files`, `no_backup`, `databases` and `cache`.

**Indexes**

| File | Folder | What it holds |
|---|---|---|
| `library-index.db` | no_backup | A copy of Android's photo list for a quick start: names, folders, sizes, dates |
| `cleanup_index.db` | databases | Fingerprints (hashes) of photos, to find duplicates, similar shots and blur |
| `stats-index.db` | no_backup | Camera make, model and lens read from each photo, for Stats |
| `stats-cache.json` | no_backup | The last Stats numbers: counts by year and day, folders, formats and cameras |
| `places/locations.bin` | files | Where photos were taken, read from the photos, for Trips |
| `tag-labels.bin` | no_backup | Numbers for about 60 everyday words (beach, food, receipt...), made on this phone from the Smart search model, to suggest tags. Exists only after Smart search is set up |
| `androidx.work.workdb` | no_backup | Android's list of background work, for a scan or backup you start |
| `drive-copy-request.json` | no_backup | The names (and Android's ids) of the photos and videos a Copy to phone from a drive is copying, kept only until it is done, so it can go on if Android closes the app. No photo content |
| `backup-ledger.db` | no_backup | Which photos were copied to your backup folder or drive, and when: the photo's folder, name, size and date, and the name it was given there, the files the drive refused for their size, and how the last run ended. No photo content |

**Your choices**

| File | Folder | What it holds |
|---|---|---|
| `settings.json` | files | Settings |
| `album_prefs.json` | files | Pinned, hidden and sorted albums |
| `virtual_albums.json` | files | Albums you make and the photos in them |
| `date_overrides.json` | files | Dates you set with "In Photos only" (those files are not changed) |
| `tags.db` | databases | Tags, star ratings and colour labels you set on photos. The photo files are not changed, and the settings backup file does not include this |
| `recent_searches.json` | files | Recent searches |
| `private_folders.json` | files | Folders whose thumbnails are blurred |
| `search_prefs.json` | files | Notes you closed in Search |
| `memories.json` | files | Memories you hid and their covers |
| `onboarding.json` | files | Whether photo access was refused before |
| `drives.json` | files | The drives and folders you added under Library > Drives and folders: the address Android gave Photos, a name and the date |
| `backup.json` | files | Where your backup goes, which folders it takes, how it arranges them, and whether it starts when you open the app |

Each of these may also have a `.tmp` copy while it is saved, and, for the tags database, a `.bak`, `.bak2` or `.bak3` copy (with its journal files) if it was ever found damaged. The databases may have their usual `-journal`, `-wal` and `-shm` files next to them.

**People** (only after you turn it on)

| File | Folder | What it holds |
|---|---|---|
| `people` | no_backup | Face vectors and names (encrypted), face boxes, and the People switch |

Each face vector and each name is encrypted with a key that is itself locked by the Android Keystore. Photo ids, face boxes and scores stay plain so the app can look them up; they are not face templates. Videos, Trash, hidden albums and the Vault are never scanned. There is no export of face data, and no guessing of age, gender or mood.

**Vault** (only after you set it up)

| File | Folder | What it holds |
|---|---|---|
| `vault` | no_backup | Encrypted photos and videos, their encrypted list and the locked keys |

**Smart search** (only after you turn it on and add the files)

| File | Folder | What it holds |
|---|---|---|
| `smartsearch/models` | no_backup | The model files you added (about 150 MB), checked against their fingerprints |
| `smartsearch/index.bin` | no_backup | 512 numbers for each photo that describe what is in it, made on this phone. It may have a `.tmp` copy while it is rewritten |
| `smartsearch/state.json` | no_backup | Whether Smart search indexing is paused |

While Smart search is off and was never set up, none of these files exist.

**Temporary files**

| File | Folder | What it holds |
|---|---|---|
| `share` | cache | Copies made to share without location, or a cut-out PNG; the next such share removes any over a day old |
| `motion` | cache | Motion Photo clips while they play, only the latest few |
| `edit-save-*` | cache | An edit while it is saved, as a copy or over the original |
| `originals` | no_backup | Exact copies of originals you replaced, or wrote a date or location change into, so Undo can put them back. Each is deleted after an hour, at the next start, or once a date change has checked out |
| `date-write-*` | cache | A photo while a new date is written into it and checked |
| `location-*` | cache | A photo while its location is removed and checked |
| `copy-*` | cache | A photo or clip while it is copied into a folder |
| `rotate-*` | cache | A photo while its rotation is checked |

## What changes your shared photo library

Your photos live in Android's shared library, which your camera and other apps use too. Photos changes it only when you do something:

- **Favourite** marks the photo in Android's library.
- **Move to Trash** uses Android's own trash. Items wait 30 days, then Android deletes them.
- **Delete permanently**, from Trash only, after a confirm (on by default).
- **Save as copy**, **Save a copy with this date**, **Save a copy without it** and **Copy to folder** add new files.
- **Replace original**, **Write to the file** (a date) and **Remove from the file** (a location) change the file itself, after an exact backup is kept for Undo.
- **Move to folder** moves the file.
- **Move to Vault** takes the photo out of the library: the encrypted copy is checked first, then the original goes to Trash.
- **Copy to phone**, from a drive you added, adds new files under Pictures (a video under Pictures or Movies). Nothing on the drive is changed.
- **Back up photos** only reads your library. It writes copies to the folder or drive you chose, and never changes or deletes anything on the phone.

Dates set with **In Photos only** never touch the file.

## What never happens

- No network connection of any kind.
- No account, no sign-in, no server.
- No ads, analytics, tracking or crash reports.
- No cloud backup or device transfer of the app's data.
- Your photos, faces, names, searches and settings are never sent anywhere.

A few more things the app does to keep data in place:

- **Sharing removes location** from the shared copy by default (Settings > Delete and share).
- **Scan and backup notifications show counts only**, never a name or a face.
- **The Vault recovery code** is cleared from the clipboard a minute after you copy it. Your keyboard app may keep its own copy.
- **Screenshots of the Vault** come out black.

## Drives and backup

- **You choose where.** A drive, card or folder is added with Android's folder picker. Android then lets Photos read that one folder (for a backup destination, also write to it). Photos sees nothing else on the drive. Remove it under Library > Drives and folders, or stop using a backup destination in Back up photos, and Photos gives the permission back.
- **A backup goes only there.** Copies are written to the folder you picked and nowhere else. Inside it, Photos makes a folder called "Photos backup" with an empty `.nomedia` file, so the gallery does not list the copies as a second set of photos. A copy is written under a temporary name, read back from the drive and checked against the original, and only then renamed. A file already there is never written over. While photos you chose for the Vault are still in your library waiting to move to Trash, nothing is copied, so no photo is backed up without its protection.
- **The list of what was copied** (`backup-ledger.db`) holds each photo's folder, name, size and date, and the name it was given at the destination, the files the drive refused for their size, and how the last run ended. It holds no photo content and is not backed up by Android.
- **A backup runs without the notification.** If you do not allow notifications, it still runs; only the progress notice is hidden.
- **Copy to phone from a drive** runs as work Android keeps going after you leave the app, with its own notification (a count and a Stop button, never a name). If you do not allow notifications it still runs.

## Files you add or make

- **Smart search model files.** You pick them with Android's file picker, which gives Photos access to only those files or that folder. Photos copies them into its own storage, checks each file's size and SHA-256, and deletes any wrong or partial file. Remove them under Settings > Smart search > Remove model files.
- **Vault export files.** You choose where they go. They are encrypted and open only with your recovery code or the passphrase you set. They sit outside the app's storage, so uninstalling Photos does not remove them.
- **Settings backup files.** You choose where they go. They hold your look, theme, grid, viewer and delete options, never photos.

## How to erase it

| What | Where |
|---|---|
| Face data and names | People's settings > Delete all face data (turning People off does the same) |
| Smart search index | Settings > Smart search > Delete the index |
| Smart search model files | Settings > Smart search > Remove model files |
| Recent searches | Settings > Privacy > Clear recent searches |
| The Vault | Vault settings > Delete Vault |
| Everything Photos keeps | Android Settings > Apps > Photos > Storage > Clear storage, or uninstall Photos |

Clearing storage or uninstalling removes every file listed above, the Vault and face data included. It does not touch your photos in the shared library, or export and backup files you saved elsewhere.

## Third parties

None receive any data. The libraries inside the app run on the phone and cannot connect either, because the app has no internet permission. The two face models for People are inside the app. The Smart search model is added by you. Their licences are in [NOTICE](NOTICE).

## Questions

Find me on GitHub at [github.com/Priyans-hu](https://github.com/Priyans-hu). Changes to this page show in the repository's history.
