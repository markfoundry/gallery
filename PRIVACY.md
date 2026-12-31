# Privacy

Photos (working name), version 0.1. Written 25 December 2026.

## The short version

- **Photos collects nothing.** Photos can connect to the internet to download model files you choose and, only if you set it up and allow it, to back up to cloud storage of your own, encrypted on this phone first. It never sends an identifier, and nothing else leaves the phone. A backup request carries the key ID of your cloud's key, in its signature, because your provider needs it to check the request; the application key itself is never sent. The folder name you give the backup is part of the address of each request: your provider sees it and the network on the way does not (the connection is encrypted), but Photos does not encrypt it, so keep anything private out of it. Each share link you make puts one more file in that cloud, encrypted on this phone, and goes only where you copy or send it. Only if you also set up a share service of your own and allow it, Photos sends that service the link's id, the ids of its items and when it ends, never a file name, a decryption key or a photo; each request carries your owner token, so the service knows it is you. There is no server of ours to send anything to.
- **Model downloads are off until you allow one.** Photos asks on a sheet that names the files, their sizes, where they come from and what is sent. After that the model runs on the phone without a connection.
- **What it makes is kept on your phone,** in the app's own storage. Android does not back it up, and uninstalling Photos removes it. A cloud backup you set up is the one exception: besides the files it copies, it sends their thumbnails and an index of them (names, folders, file types, sizes, dates, dimensions, a fingerprint of each file, and whether its folder is one you blur), all encrypted on this phone first. Each share link you make adds one more encrypted file to that cloud.
- **No account, no ads, no analytics, no crash reports.** The only outside parties your phone talks to are the model file hosts, when you download a model, and the storage provider you chose, which gets a cloud backup you set up, encrypted, and, only if you set one up for share links, a share service of your own.

This page matches what the app shows under **Settings > Privacy**. That page reads the permission list from Android while the app runs, and lists every file below with its size.

## What Photos can access

| Permission | Shown as | Why | When it is asked |
|---|---|---|---|
| `READ_MEDIA_IMAGES` and `READ_MEDIA_VIDEO` (Android 13 and newer), `READ_MEDIA_VISUAL_USER_SELECTED` (Android 14 and newer), `READ_EXTERNAL_STORAGE` (Android 11 and 12) | Photos and videos | To show your library | At first start. On Android 14 and newer you can allow only some photos |
| `ACCESS_MEDIA_LOCATION` | Photo locations | To show where a photo was taken and to group trips. Places stay in a local index on the phone | With photo access |
| `MANAGE_MEDIA` (optional, Android 12 and newer) | Media management | To move, delete and edit without a prompt each time. Deletes still go to Trash first | Offered once. You allow it in Android's settings, or not |
| `USE_BIOMETRIC` | Fingerprint or face | To open the Vault | No prompt |
| `POST_NOTIFICATIONS` | Notifications | To show the progress of a scan, a conversion or a compress, a backup, a restore from a cloud backup, a Free up space check, a copy from a drive or a model download | On Android 13 and newer, when you tap Scan now in People, Smart search or Live Text (or Resume in the last two), Convert in Cleanup > Save space, or Back up now. Each of those runs the same if you say no; only its notification is hidden. Convert to HEIC and Compress on photos you chose, an automatic backup, Back up again, a retry, a restore from a cloud backup, a Free up space check, a copy from a drive and a model download never ask for it; their notification shows only if notifications are allowed |
| `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_DATA_SYNC`, `FOREGROUND_SERVICE_MEDIA_PROCESSING`, `RUN_USER_INITIATED_JOBS`, `WAKE_LOCK` | Work in the background | To keep a scan, a conversion or a compress, a backup, a restore from a cloud backup, a Free up space check, a copy from a drive or a model download going after you leave the app, with a notification while it runs in the foreground | No prompt |
| `...DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Internal messages | Added by an Android library so the app can talk to itself. Other apps cannot use it | No prompt |
| `INTERNET`, `ACCESS_NETWORK_STATE` | Internet | For model downloads you allow, which wait for Wi-Fi unless you allow mobile data, and for a cloud backup you set up and allow, encrypted on this phone first: a backup waits for an unmetered network, or uses mobile data for new items only after you allow it, and reading it back (the cloud library, a restore) uses mobile data only after you allow it | Nothing connects until you tap Download on a sheet, turn on Allow model downloads, or allow a cloud backup |

`RECEIVE_BOOT_COMPLETED`, which a library adds, is removed. Nothing else is added: a build check lists the permissions of the finished app and fails on any other, on a setting that would allow plain http, and on any trust of certificates you installed yourself.

## What Photos keeps on your phone

All of it is in the app's private storage, which other apps cannot read. Android's backup and device-to-device transfer are turned off for every part of it. The folders are the app's own: `files`, `no_backup`, `databases`, `cache` and `shared_prefs`, and, for the log file only, `external`, the app's own folder on shared storage (`Android/data/<package>/files`): other apps cannot read it either, but a computer can, over USB or `adb`.

**Indexes**

| File | Folder | What it holds |
|---|---|---|
| `library-index.db` | no_backup | A copy of Android's photo list for a quick start: names, folders, sizes, dates |
| `cleanup_index.db` | databases | Fingerprints (hashes) of photos, to find duplicates, similar shots and blur |
| `profileInstalled` | files | A note from Android's profile installer that this app's start-up profile was installed, so it starts faster. Nothing about a photo |
| `stats-index.db` | no_backup | Camera make, model and lens read from each photo, for Stats |
| `stats-cache.json` | no_backup | The last Stats numbers: counts by year and day, folders, formats and cameras |
| `places/locations.bin` | files | Where photos were taken, read from the photos, for Trips |
| `tag-labels.bin` | no_backup | Numbers for about 60 everyday words (beach, food, receipt...), made on this phone from the Smart search model, to suggest tags. Exists only after Smart search is set up |
| `androidx.work.workdb` | no_backup | Android's list of background work: scans, conversions and compresses, backups, restores from a cloud backup, Free up space checks, copies from a drive and model downloads |
| `freeup` | no_backup | Free up space: which photos and videos were checked against their copy, moved to Trash or freed, and where their copy is (with the drive's name): names, folders, sizes, dates and fingerprints, no photos |
| `drive-copy-request.json` | no_backup | The names (and Android's ids) of the photos and videos a Copy to phone from a drive is copying, kept only until it is done, so it can go on if Android closes the app. No photo content |
| `backup-selected.log` | no_backup | The photos and videos you chose with Back up on a selection (their folder, name, size and date, and Android's id) and, with each entry, the destination they were for (the cloud's address, name and folder, or the drive's folder), so the backup can go on if Android closes the app. Once a file is backed up, its name and where its copy is stay in the list until eight newer selections have finished and the file is next rewritten (at least every 200 changes). Remove from list, Stop using, or choosing another destination takes them out at once. No photo content |
| `backup-ledger.db` | no_backup | Which photos were copied to your backup folder or drive, and when: the photo's folder, name, size and date, and the name it was given there, the files the drive refused for their size, and how the last run ended. No photo content |

**Your choices**

| File | Folder | What it holds |
|---|---|---|
| `settings.json` | files | Settings, and whether the first-run steps (the question about the smart features, the tour) were shown |
| `album_prefs.json` | files | Pinned, hidden and sorted albums |
| `virtual_albums.json` | files | Albums you make and the photos in them |
| `date_overrides.json` | files | Dates you set with "In Photos only" (those files are not changed) |
| `tags.db` | databases | Tags, star ratings and colour labels you set on photos. The photo files are not changed, and the settings backup file does not include this |
| `recent_searches.json` | files | Recent searches |
| `private_folders.json` | files | Folders whose thumbnails are blurred |
| `cloud-hidden.json` | files | The photos in your cloud that you removed from Photos, by their ids in the cloud. No name and no picture. Emptied when you stop using that cloud |
| `search_prefs.json` | files | Notes you closed in Search |
| `memories.json` | files | Memories you hid and their covers |
| `onboarding.json` | files | Whether photo access was refused before |
| `grid_hints.xml` | shared_prefs | Two one-time hints: whether the scroller's tip was shown, and whether you said no to Lift subject. Nothing about a photo. It may have a `.bak` copy while it is rewritten |
| `drives.json` | files | The drives and folders you added under Utilities > Drives and folders: the address Android gave Photos, a name and the date |
| `backup.json` | files | Where your backup goes, which folders it takes, how it arranges them, and whether it starts when you open the app |

Each of these may also have a `.tmp` copy while it is saved, and, for the tags database, a `.bak`, `.bak2` or `.bak3` copy (with its journal files) and a `.kept` marker if it was ever found damaged. The databases may have their usual `-journal`, `-wal` and `-shm` files next to them.

**Cloud backup** (only after you set one up)

| File | Folder | What it holds |
|---|---|---|
| `cloud.json` | files | Where the cloud backup goes (endpoint, region, bucket name, folder), which cloud you allowed, the charging rule, whether it backs up automatically, how much room the cloud library's saved copies may take and whether you checked your copy of the recovery code (a yes or no). No key and no code |
| `backup-watch.json` | files | What the backup remembers so it does not repeat itself: when it last told you of each kind of pause or failure, when it last started by itself, when you last stopped it, when Android last cut it short, since when files wait and when one was last copied, how often it failed in a row, and for large files that could not finish in the background their numbers in the library, how often each was cut and the size it learnt from them. Times, counts and numbers only |
| `cloud-secrets.bin` | no_backup | The backup's key ID, application key, recovery code and the master key that opens the backed-up files, sealed with a key held in the Android Keystore |
| `cloud-index.journal` | no_backup | Entries of files just sent that are not in the cloud's encrypted list yet, each one encrypted |
| `cloud-state.json` | no_backup | The backup's bookkeeping: unfinished uploads, when its list was last checked against the cloud, files found missing, the next list number. Nothing secret |
| `cloud-library` | no_backup | The backup's list as last read from the cloud, each part still encrypted as it came, so the cloud library opens without reading it all again. With it, still encrypted too, the short records of files the cloud holds that its list does not name yet. Gone with Clear saved copies and Stop using this cloud |
| `cloud-restore.json` | no_backup | A restore, from the tap until you clear its card (it stays after the restore ends, for that card and Try again): which backed-up files (by their encrypted id, never a name), how far each is, and the hidden file each one is written into. While it runs its steps are kept beside it in a `.log` file, which holds the same and no more |
| `cloud-delete-notes.json` | no_backup | What the phone notes of the deletes you asked for in the cloud library: the size of each item and whether it is a video (by its id in the cloud, never a name), what the last delete did, as counts, why it did not finish, when the cloud was last checked for items to erase, and which deleted items were erased or left alone. Nothing in it can delete anything. Gone with Stop using this cloud |
| `cloud-removals-*` | no_backup | The deletes, erases and put backs you asked for in the cloud library that have not been sent to your cloud yet, encrypted with a key of the cloud backup: which items (by their id in the cloud, never a name), what was asked for each and when. One file for each cloud you use. It stays on this phone. Gone once the requests are done, and with Stop using this cloud |
| `cloud-removed-*` | no_backup | What this phone remembers of erasing the items you deleted in your cloud, not encrypted: which items (by their id in the cloud, never a name) it erased, left alone or put back, with the times of their deletion, and, once a run found that your cloud's key cannot erase files, the key ID of that key (never the application key). One file for each cloud you use. It stays on this phone. Gone with Stop using this cloud |
| `cloud-thumbs` | cache | Thumbnails seen in the cloud library and the previews of photos you moved to your cloud, still encrypted as they came from the cloud, at most 256 MB, those of the last week's photos the last to go (a note beside them says which those are and when they were taken). Gone with Clear saved copies and Stop using this cloud |
| `cloud-media` | cache | Saved copies of the photos and videos you open from the cloud library, still encrypted as they came from the cloud (never decrypted on the phone's storage), so they open again without downloading, offline too: each goes by the next time you open the app once 24 hours have passed since you last opened it (7 days for photos and videos taken in the last week), at most the size you choose (2 GB unless you change it) in all and never so much that the phone has less than 1 GB free; a note beside them says when each was taken and last opened. Gone with Clear saved copies and Stop using this cloud |
| `cloud-shares.json` | no_backup | The share links you made from the cloud library, encrypted with the cloud backup's master key: each whole link (so Copy gives back the same link), when it was made and ends, how many photos and videos it holds and whether it was cancelled, never a file name. Gone with Stop using this cloud, which does not end the links |
| `share-site.bin` | no_backup | The address of your share site, the host you allowed for your share service and its owner token, sealed with a key held in the Android Keystore. Gone with Stop using this cloud |
| `cloud-open` | cache | A photo too big to open in memory, open from the cloud backup now, decrypted; deleted when it is closed, at the next start and with Stop using this cloud |
| `cloud-send` | cache | A photo or video while Send from the cloud backup gets it ready, decrypted; deleted when it is ready, on Cancel, on a failure and at the next start |

**People** (only after you turn it on)

| File | Folder | What it holds |
|---|---|---|
| `people` | no_backup | Face vectors and names (encrypted), face boxes, and the People switch |

Each face vector and each name is encrypted with a key that is itself locked by the Android Keystore. Photo ids, face boxes and scores stay plain so the app can look them up; they are not face templates. Videos, Trash, hidden albums and the Vault are never scanned. There is no export of face data, and no guessing of age, gender or mood.

**Live Text** (on by default; the search index only fills while the phone is charging, unless you change that)

| File | Folder | What it holds |
|---|---|---|
| `livetext/text-index.db` | no_backup | One row per photo Live Text has looked at: the text it found, as plain text and a lower-case copy for searching, a count of lines, and the photo's modified time. A photo with no text has a row with nothing in it, so it is not read again |
| `livetext/state.json` | no_backup | Whether Live Text indexing is paused |

The text is not encrypted: the file is private to the app and Android never backs it up, but anyone who can read the app's storage (a rooted phone) can read what your photos say. Turn the search index off, or delete it, if that matters to you. The text you see in the viewer is read from the photo when you open it and kept only in memory. The index is not made at all while Live Text or "Search text in photos" is off. Videos, Trash, hidden albums and the Vault are never read. The two Live Text model files are not inside the app: they are downloaded once, after you say yes (see the model downloads section), and without them Live Text does nothing.

**Vault** (only after you set it up)

| File | Folder | What it holds |
|---|---|---|
| `vault` | no_backup | Encrypted photos and videos, their encrypted list and the locked keys |

**Smart search** (only after you turn it on and download or add the files)

| File | Folder | What it holds |
|---|---|---|
| `smartsearch/models` | no_backup | The model files you downloaded or added (about 150 MB), checked against their fingerprints. A download that is not finished is kept here as `.dl` and `.dl.json` files until it is (files you pick from a folder are copied through a `.part` file, which is removed when the copy ends) |
| `smartsearch/index.bin` | no_backup | 512 numbers for each photo that describe what is in it, made on this phone. It may have a `.tmp` copy while it is rewritten |
| `smartsearch/state.json` | no_backup | Whether Smart search indexing is paused |

While Smart search is off and was never set up, none of these files exist.

**Model downloads** (only after you allow one)

| File | Folder | What it holds |
|---|---|---|
| `models` | no_backup | The other model files you downloaded, checked against their fingerprints: Live Text (`ppocr-v4/`, about 16 MB) and Cut out subject (`u2netp/u2netp.onnx`, 4.6 MB). A download that is not finished is kept as `.dl` and `.dl.json` files until it is |
| `model-consent.json` | no_backup | Which model downloads you allowed (by model and by the list of its files and addresses, so a model whose files change asks again), and whether they may use mobile data. Kept apart from the settings file, so restoring a settings backup can never turn a download on |

Settings > Privacy > Downloaded models lists each model with its size.

**Log file** (on by default; Settings > Privacy > Log file, in Advanced)

| File | Folder | What it holds |
|---|---|---|
| `logs/gallery-log-0.txt` and `logs/gallery-log-1.txt` | external, else files | What Photos did, one line each: the time, a level, the part of the app that said it and a message made of counts, ids and reasons (for example that a backup started with 120 files, paused for the battery or asked again after an HTTP 503). Never a file, folder, place, person or tag name, a path, an address, a key or text read from a photo: a test reads every log call of the app for them, and a release build never writes an error's message, only its class and place (a debug build can write the message, which can name a file; a release build is the one that ships). Two files of 1 MB at most, so the last 2 MB: when the first is full it becomes the second, and the old second goes |

The log is for finding out why a long backup stopped, on this phone, by whoever holds it. It is written by a thread of its own and never waits for the disk; if the disk fails, the log turns itself off until the app starts again. Photos never sends it anywhere by itself: Share log hands a copy to the share sheet only when you tap it. The copy sits in `cache/share` until Clear log removes it, or until the next share made a day or more later does. Clear log deletes both files and every such copy. Turning Keep a log file off writes nothing more and deletes nothing.

## The only network use: model downloads and a cloud backup you set up

Photos has the `INTERNET` permission for three reasons: to fetch model files that are too big to ship inside the app; only if you set it up and allow it, to back up encrypted copies to cloud storage of your own and read them back from it (the cloud library and a restore; see `docs/CLOUD_BACKUP.md`); and to make the share links you ask for through that cloud and, only if you set one up and allow it, a share service of your own (`sealed-bucket/spec/WEB_SHARING.md`). Nothing else in the app opens a connection. All of it goes through one piece of code (`net/`), and a test fails if code anywhere else uses a network class or a networking library is added.

**You decide first.**

- **Allow model downloads** (Settings > Privacy) is off. While it is off, the app asks on a sheet the first time a feature needs a file. Download allows that one model only. Not now, Back or tapping outside allows nothing and queues nothing.
- **The first start asks once, for all three.** After the photo permission, one step says that the smart features (Smart search, Live Text and Cut out subject) need three sets of model files, how much that is in all (worked out from the list below, about 175 MB), and that they download on Wi-Fi from the hosts below (on mobile data only if you have allowed that in Settings > Privacy; the button then says Download). The yes button, Download on Wi-Fi, gives the same permission as Download on each model's own sheet, for those three models, and turns Smart search on; it does not turn on Allow model downloads. Not now allows nothing and queues nothing, and the step is not shown again (the files can still be added later from Settings, or when a feature asks). A Details link on that step lists every file with its size, the start of its SHA-256 fingerprint and its host. People is not part of it and downloads nothing.
- Turning Allow model downloads on lets Photos download the models its features need without asking. Turning it off again withdraws the permissions you gave on earlier sheets and stops anything running.
- While nothing is allowed, the code refuses before it opens a socket.

**What connects.**

| Host | Used for | Files (exact size) |
|---|---|---|
| `huggingface.co`, and the download servers it hands over to under `hf.co` and `huggingface.co` | Smart search model (CLIP ViT-B/32, MIT licence) | `vision_model_quantized.onnx` (89,117,001 bytes), `text_model_quantized.onnx` (64,504,507), `vocab.json` (862,328), `merges.txt` (524,619), `preprocessor_config.json` (520). 155,008,975 bytes in all |
| `huggingface.co`, same servers | Live Text model (PP-OCRv4 by RapidOCR, Apache 2.0) | `ocr_det.onnx` (4,745,517 bytes), `ocr_rec.onnx` (10,857,958) |
| `github.com`, and its release servers `objects.githubusercontent.com` and `release-assets.githubusercontent.com` | Cutout model for Cut out subject (u2netp from rembg, Apache 2.0). Opening Cut out subject without it asks first, on the same sheet | `u2netp.onnx` (4,574,861 bytes) |

Any other host is refused. A redirect is checked again, hop by hop, and at most five are followed.

**What is sent.** Plain `GET` requests, over `https` only (the code refuses plain http, and Android's own cleartext block is switched on for the whole app too). There is at least one for each file, and more than one when the source passes the download on to another server (each hop is another request, at most five) or when a download is resumed or tried again (each attempt asks for the rest of the file). Besides the standard connection headers (`Host`, `Connection`) the headers are fixed: the user agent `Photos-model-download`, `Accept: application/octet-stream`, `Accept-Encoding: identity`, and, to resume, `Range` and `If-Range`. `If-Range` carries the ETag or modification date that the server itself gave for that file in its earlier answer, saved next to the unfinished download so the server can tell the file has not changed; Photos adds nothing of its own to it, and a value that cannot be sent as a header (anything but plain ASCII) is dropped and the download starts again instead. No cookies, no referrer, no account, no identifier of you or your phone, and nothing about your photos or the library. The server can see your phone's IP address and the file asked for, as any website can. Hugging Face and GitHub have their own privacy policies; Photos has no say in them.

**What is checked.** Each file is first saved as a temporary file next to its place. It is kept only if its size and SHA-256 are exactly the ones listed in the app, then moved into place in one step. Any other file is deleted and nothing is installed. A changed file on the server can make a download fail; it cannot install something else.

**When it runs.**

- Wi-Fi (an unmetered network) and a battery that is not low are needed. Settings > Privacy > Download on mobile data is off; with it on, or with one tap on "Download now on mobile data" for one download, any network that is not roaming will do. Turning it off again stops a download that is running on mobile data; what was fetched is kept and carries on when Wi-Fi is back.
- **Allow model downloads is one switch for every model.** On, no sheet is shown and every model may be fetched. Turning it off withdraws it and also every permission you gave on a sheet, so each model asks again.
- It checks there is room first and says so if there is not.
- It runs as background work with a notification, and does not need the notification permission. It continues after the app is closed, resumes where it stopped when the server allows, tries again with growing waits if the connection drops, and you can stop it. Cancel in the app deletes the unfinished file and its record; a file of the model that was already finished and checked stays (Settings > Privacy > Downloaded models deletes it). Pause in the notification keeps the unfinished file for later.
- After a restart of the phone, a waiting download continues the next time you open Photos.

**The cloud backup** (`docs/CLOUD_BACKUP.md`). Off until you set it up in Utilities > Back up photos and allow the exact address and bucket name on a sheet that says what is sent. It starts by itself while the phone is charging on an unmetered network (usually Wi-Fi) and there are new photos: "Back up automatically while charging on Wi-Fi" is on from the moment you set a cloud backup up, and a switch in Back up photos turns it off. A second switch, "Back up new items on mobile data", is off until you allow it on its own sheet: photos and videos added after that are then also sent over mobile data when there is no Wi-Fi, on battery too, up to a limit a day that you choose (100 MB, 300 MB or 1 GB) and never while roaming; everything else still waits for Wi-Fi. With the switch off, a backup starts only when you tap Back up now, or Back up on photos you selected. Either way it goes on by itself after Android stopped it, and tries again up to six times within an hour when the cloud could not be reached. It waits for an unmetered network (usually Wi-Fi) and, unless you turn that off, the charger. It connects only to the address you allowed, over `https` on port 443, and follows no redirect. What goes there is encrypted on this phone with the backup's own key, which the phone keeps sealed and the cloud gets only locked by your recovery code: each photo and video, a thumbnail of each when Android can make one, and an index of them (names, folders, file types, sizes, dates, dimensions, a fingerprint of each file, and whether its folder is one you blur). Your cloud also gets one small plain file with the format version and a check value that cannot be turned back into the code. Your provider can see the key ID and the folder name (above), how many files there are, the exact size of each and when each was written, and your IP address. The application key and the recovery code are never sent. Photos erases files in the cloud only when you ask for it: you choose items in the Cloud library and confirm Delete from cloud, they are kept for 30 days (you can put them back in that time), and nothing is erased before that unless you choose Erase now for an item. Deleting a photo on the phone deletes nothing in the cloud. Stop using this cloud makes Photos forget it on this phone, and what is in the cloud stays there. With Skip files already backed up (on unless you turn it off), a file whose exact bytes the cloud holds already (the same photo copied from another phone, or in two folders) is not sent again: the phone works out each file's fingerprint while the backup runs (it keeps none afterwards), compares it with the ones in the encrypted index it reads back, and uploads nothing for a match. Without the Photo locations permission it fingerprints the copy it would send, with the location blanked, so a photo whose copy in the cloud keeps its place is uploaded again. When the phone has not just listed the cloud's files, it asks the cloud once for the matching object (its size only) before it records the match: your provider can then tell that a new file of this phone is a copy of that object.

**Browsing and restoring from the cloud backup.** The cloud library shows what is in your cloud. It reads: it fetches the encrypted list, a thumbnail only for a tile on screen (and, on Wi-Fi, the preview of each photo Free up space moved off this phone, so that the Photos tab can still show it), and a photo or video only when you open it. It writes to the cloud only when you ask: one encrypted file for each share link you make (below), and, when you confirm Delete from cloud, a small marker file and lines in the cloud's list of deleted items, and it erases the stored versions of the items you chose once they are due. What you open is kept on this phone as it came from the cloud, still encrypted, so it opens again without downloading, offline too (`cloud-media` above): nothing runs in the background, so it goes by the next time you open the app once 24 hours have passed since you last opened it (7 days for photos and videos taken in the last week), and the copies take at most the size you choose under Saved copies (2 GB unless you change it) and never so much that the phone has less than 1 GB free. Clear saved copies removes them, with the saved list and thumbnails. A file that is on this phone already is shown from the phone's own copy, with nothing read from the cloud. It uses mobile data only when you allow it for that visit (the list and thumbnails) or that file. A restore you start copies the files you chose back into your library: each one is written into a hidden file of Photos' own, checked against the fingerprint the backup recorded (an entry the index had to rebuild has none: its file is checked by the tag of each encrypted part and by its length only), and only then shown, in the folder it came from (or under Pictures/Restored when Android does not allow that folder). A file with the same name gets a new name; nothing on the phone is overwritten, and a file already on the phone is left out. It runs in the foreground with a notification, on an unmetered network unless you allow mobile data for that restore, and after any stop (Android's daily limit, the network gone, the app closed) it waits until you tap Continue. Stop using this cloud ends a restore first and deletes its hidden, unfinished files; restored files stay in your library. Browsing and restoring connect only to the cloud you allowed, under the same switch, and send nothing anywhere else: your provider sees which encrypted files are read and when, so which ones you view or restore, and for a video which parts, so roughly which part you watched, as it sees what a backup writes.

**Share links** (`sealed-bucket/spec/WEB_SHARING.md`). A share link you make in the Cloud library gives whoever has it, and any service that carries it (mail, chat, a keyboard that syncs its clipboard), the original files it holds, with their names and dates and, if a photo or a video holds one, the place it was taken: they can keep them and send the link on. Opening a link shows your cloud's address, name and folder, and your provider sees which shared files are read, when, and from which internet address. Your share service, if you set one up, learns each link's id, the ids of its items and when it ends, and, when a link is opened, which of its items are fetched, when, and the internet addresses of the people who open it; never a file name, a decryption key or a photo. It holds a read-only key of your cloud that can read every encrypted file under the backup's folder but decrypt none of them, and opening a link made with it shows that key's ID. A link made without the service shows your backup key's ID instead (never the application key) and cannot be cancelled early: it works until its end, at most 7 days. Cancelling a link cannot take back a file someone already saved.

Making a link reads the headers of the chosen files from the cloud, then writes one file there, encrypted with a key that is only in the link and in the phone's sealed list of links. A link made without a share service is signed on the phone with your cloud's key and makes no request to your share site. With a share service set up (Utilities > Back up photos > Share links > Share site) and allowed on a sheet that names its exact address, Photos sends it, over `https` on port 443 to that address only and following no redirect, the link's id, the ids of its items and when it ends, with the owner token you typed in a header (never in an address, never logged); the token is kept sealed with a key held in the Android Keystore. Turning the service off stops the next request, and a changed address asks again. Copy marks the link as sensitive on the clipboard and Share hands it to Android's own share sheet: Photos makes no connection for either. Stop using this cloud deletes the list of links and the share site from the phone, but does not end the links. After it, this phone can no longer cancel the links made with your share service one by one; Cancel all links still ends them once you set up the cloud and its share site again, and until then they work until they end.

**What never happens.** No connection at all while Allow model downloads is off, no sheet was accepted and no cloud backup is allowed. No analytics, crash reports, update checks or links to the web. Searching, People, editing and every other feature use no connection. The video players, and the readers that look at a photo's or clip's details, are only ever handed files on the phone (`file` and `content` addresses); anything else is refused before it is opened. The one other player is the cloud library's: it plays a video in your cloud through Photos' own `cloudvid` address, which names a file open in the cloud library and nothing else, and reads it only as encrypted parts from the cloud you allowed, decrypted on the phone; it has no web, file or other source of its own.

**The emoji font (not Photos' code).** Android's emoji library (`androidx.emoji2`, started by the app's startup component) may ask the phone's font provider app (on most phones with Google services, Google Play services) for a current emoji font. That request is made to the font provider through Android, not by Photos: the library's code (emoji2 1.7.0 and the font-provider code of androidx.core) contains no network classes, and it hands over nothing of yours. What the font provider app itself downloads, and from where, is its own business and was not observed here.

**Temporary files**

| File | Folder | What it holds |
|---|---|---|
| `share` | cache | Copies made to share without location, or a cut-out PNG, or the log file, or what Send from the cloud backup got ready, decrypted; any over a day old is removed the next time you open the app, and Clear log removes the log's |
| `motion` | cache | Motion Photo clips while they play, only the latest few |
| `edit-save-*` | cache | An edit while it is saved, as a copy or over the original |
| `originals` | no_backup | Exact copies of originals you replaced, or wrote a date or location change into, so Undo can put them back. Each is deleted after an hour, at the next start, or once a date change has checked out |
| `date-write-*` | cache | A photo while a new date is written into it and checked |
| `location-*` | cache | A photo while its location is removed and checked |
| `copy-*` | cache | A photo or clip while it is copied into a folder |
| `rotate-*` | cache | A photo while its rotation is checked |
| `rotate-journal` | no_backup | A note of the few bytes a Rotate is about to change in a photo, so a rotate the app was stopped in can be put right. Deleted when the turn is done or put back, and after a month at the latest |
| `perf/scan-state.json` | no_backup | Why a scan is paused (a warm phone, low memory, battery) and how long it waits before it looks again. Gone once the scan runs |
| `heic-convert/single.jsonl` | no_backup | The one-photo or selection conversion that is running (which photos, and how far each got), so a restart after a crash puts it right. Deleted when it ends |
| `heic-convert/single-preview` | cache | The test HEIC the Convert sheet makes to show its true size. Deleted when the sheet closes or the conversion uses it |
| `heic-convert/single` | cache | A photo while its HEIC or its smaller copy is made and checked. Deleted once it is in your library |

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
- **Back up photos** only reads your library. It writes copies to the folder or drive you chose, or, encrypted, to the cloud storage of your own you set up, and never changes or deletes anything on the phone.
- **Restore**, from the cloud library, adds the files you chose back to the library, each only after its fingerprint checked out (or, for an entry the index had to rebuild, which has none, the tag of each encrypted part and its length), in the folder it came from or under Pictures/Restored. A file with the same name gets a new name: nothing is overwritten.

Dates set with **In Photos only** never touch the file.

## What never happens

- Nothing connects except a model download you chose and what you set up and allowed: a cloud backup, and a share service for share links (see above).
- No account, no sign-in, no server of ours.
- No ads, analytics, tracking or crash reports.
- No Android cloud backup or device transfer of the app's data.
- Your face data, the names you give people, your tags, ratings and searches are never sent anywhere, and your settings only as far as a cloud backup needs them to reach your cloud (its address, its name and the folder name). Your photos and videos leave the phone only in a cloud backup you set up, encrypted on this phone first, with their thumbnails and an encrypted index of them; a share link you make gives whoever has it the originals of what it holds, from that cloud.

A few more things the app does to keep data in place:

- **Sharing removes location** from the shared copy by default (Settings > Delete and share).
- **Scan and backup notifications show counts only**, never a name or a face.
- **The Vault recovery code** is cleared from the clipboard a minute after you copy it. Your keyboard app may keep its own copy.
- **The cloud backup's recovery code** shows in Photos only on screens that Android keeps out of screenshots and the recent-apps list, and after your screen lock when you ask to see it again. Copy clears it from the clipboard a minute later, and it is never written to a log or a notification. If you choose Print, Android's own print screen shows the sheet, and Photos cannot keep that screen out of screenshots.
- **Screenshots of the Vault** come out black.

## Drives and backup

- **You choose where.** A drive, card or folder is added with Android's folder picker. Android then lets Photos read that one folder (for a backup destination, also write to it). Photos sees nothing else on the drive. Remove it under Utilities > Drives and folders, or stop using a backup destination in Back up photos, and Photos gives the permission back.
- **A drive backup goes only there.** Copies are written to the folder you picked and nowhere else. Inside it, Photos makes a folder called "Photos backup" with an empty `.nomedia` file, so the gallery does not list the copies as a second set of photos. A copy is written under a temporary name, read back from the drive and checked against the original, and only then renamed. A file already there is never written over. While photos you chose for the Vault are still in your library waiting to move to Trash, nothing is copied, so no photo is backed up without its protection.
- **The list of what was copied** (`backup-ledger.db`) holds each photo's folder, name, size and date, and the name it was given at the destination, the files the drive refused for their size, and how the last run ended. It holds no photo content and is not backed up by Android.
- **A backup runs without the notification.** If you do not allow notifications, it still runs; only the progress notice is hidden.
- **Copy to phone from a drive** runs as work Android keeps going after you leave the app, with its own notification (a count and a Stop button, never a name). If you do not allow notifications it still runs.

## Files you add or make

- **Smart search model files.** Photos downloads them after you say yes (above), or you pick them yourself with Android's file picker, which gives Photos access to only those files or that folder. Either way Photos keeps them in its own storage, checks each file's size and SHA-256, and deletes any wrong or partial file. Remove them under Settings > Smart search > Remove model files, or Settings > Privacy > Downloaded models.
- **Vault export files.** You choose where they go. They are encrypted and open only with your recovery code or the passphrase you set. They sit outside the app's storage, so uninstalling Photos does not remove them.
- **Recovery sheet.** From the cloud backup's recovery code (where it is first shown, and again after your screen lock) you can choose Save as a file or Print. The sheet holds the code and where the backup is (endpoint, region, bucket name and folder), never your cloud's key. It goes only where you choose, through Android's file picker or print screen. Photos keeps no copy and never sends it to the cloud. Anyone who has the sheet and a key for your cloud can open the backup, and a cloud drive keeps a copy on someone else's computer.
- **Settings backup files.** You choose where they go. They hold your look, theme, grid, viewer and delete options, never photos.

## How to erase it

| What | Where |
|---|---|
| Face data and names | People's settings > Delete all face data (turning People off does the same) |
| Text found in photos | Settings > Live Text > Delete text index (turning off Search text in photos stops new reading) |
| Smart search index | Settings > Smart search > Delete the index |
| Smart search model files | Settings > Smart search > Remove model files |
| Any downloaded model | Settings > Privacy > Downloaded models > Delete, or Delete all models. Nothing is deleted without a tap |
| Which downloads you allowed | Settings > Privacy > Allow model downloads, turned off |
| Recent searches | Settings > Privacy > Clear recent searches |
| The log file | Settings > Privacy > Log file > Clear log (it also removes the copy made for sharing; turning Keep a log file off stops new lines and deletes none) |
| The Vault | Vault settings > Delete Vault |
| A cloud backup | Utilities > Back up photos > Stop using this cloud: Photos forgets the cloud, its key and the recovery code on this phone. Stopping deletes nothing in the cloud, and after it the app erases nothing there: a delete that was not sent yet is dropped, and items you deleted that are not erased yet stay stored unless another phone or computer that uses this cloud erases them. To have the app erase items, use Delete from cloud in the Cloud library and keep using the cloud until they are erased (30 days or more, with a key that can delete files). After you stop, remove what is left with your provider's own tools |
| A share link | Utilities > Back up photos > Share links > Cancel link, for a live link made with your share service (Cancel all links ends every link it made). A link made without it cannot be cancelled early and works until its end, at most 7 days. Remove from list takes a link off this phone only |
| Everything Photos keeps | Android Settings > Apps > Photos > Storage > Clear storage, or uninstall Photos |

Clearing storage or uninstalling removes every file listed above, the Vault and face data included. It does not touch your photos in the shared library, export and backup files you saved elsewhere, or the copies in a cloud backup. It does remove that backup's key and recovery code from the phone: only the code you wrote down opens the backup then.

## Third parties

No third party gets your data from Photos except the storage provider you chose for a cloud backup, and that only encrypted, and the people you give a share link to, who get the original files it holds. The code that opens a connection is in one place (`net/`), and tests fail if other code does, or if a networking or analytics library is added. The only parties your phone talks to are the file hosts above, when you download a model (they see your IP address and the file you asked for), and that provider, when a cloud backup you set up runs (it sees what is said in the cloud backup paragraph above), and a share service of your own, if you set one up for share links (it learns what the share links paragraph above says). The two face models for People are inside the app. The Smart search, Live Text and Cutout models are downloaded after you say yes, or added by you. Their licences are in [NOTICE](NOTICE).

## Questions

Find markfoundry on GitHub at [github.com/markfoundry](https://github.com/markfoundry). Changes to this page show in the repository's history.
