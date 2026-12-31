# Where the app keeps data on the phone, and what survives losing it

Written 30 Dec 2026 on `feat/rebuild-drill` (base `9ba97219`). The question: **if the app's data is cleared, or the phone is replaced, what is lost?**
The drill that tested the answers is [REBUILD_DRILL.md](REBUILD_DRILL.md); the design that would close the gap is [USER_DATA_SYNC.md](USER_DATA_SYNC.md).

**The short answer.** Photos and videos in the shared library are not the app's data and are not touched. The cloud backup's own state on the
phone rebuilds from the bucket and the recovery code (drilled). **What the user made inside the app is only on the phone**: tags, ratings and
labels, dates set "In Photos only", albums of the user's own, pinned/hidden/renamed albums, blurred folders, people's names, settings, the list of
share links, and above all **the Vault**. None of it is in the bucket today and Android backs none of it up.

## How to read the table

- **A, cache**: rebuilt from the photos on the phone. Losing it costs time (a rescan) and nothing else.
- **B, backup state**: rebuilt from the bucket and the recovery code, or from the drive.
- **C, the user's own**: made by the user's hands or choices; nothing else holds it. Lost for good unless the user exported it.
- **T, temporary**: work in progress, undo copies, notes of a run. Losing it loses an Undo or a resume, not a result.
- **Verified**: "code" means the path and the content were read in the source at `9ba97219`; "drill" means seen on the emulator. Sizes are
  orders of magnitude; "measured" ones are from the drill (31 files), the rest are estimates from the record format.
- The app's own list of its files is `PrivacyReport.stored` (`settings/PrivacyReport.kt`), and `StoredDataTest` fails when the source makes a
  file under `filesDir`, `noBackupFilesDir`, `cacheDir` or a database that the list lacks. This table starts from that list and adds what it
  does not cover (shared preferences, the Android Keystore, MediaStore).

## 1. The user's own (category C): at risk

| Store (path under the app's data) | Holds | Size | In the bucket today | Other way out | Verified |
|---|---|---|---|---|---|
| `no_backup/vault/` | The Vault: photos and videos **moved out of the library**, encrypted; `keys.json` (the keys wrapped by PIN, recovery code and, optionally, biometrics), `vault.json`, the import journal | The files' own size | **No** (a Vault item is not in MediaStore, so no backup ever reads it) | Vault > Export (one encrypted file, opened by the recovery code or a passphrase). Manual | code |
| `databases/tags.db` | Tags, star ratings, colour labels, and for each photo that has any its print (folder, name, size, last MediaStore id) | 53 KB with one tag (measured); about 100 B a tagged photo | No | None ("No Export tags file exists yet", `TAGS.md`) | code, drill |
| `files/date_overrides.json` | Dates set "In Photos only" (the file is not changed), keyed by MediaStore id and print | About 110 B an entry (measured) | No | "Write to the file" puts a date into the photo instead; per photo, manual | code, drill |
| `files/virtual_albums.json` | Albums the user made: name, cover, members (id, print, when added) | About 120 B an album plus 60 B a member | No | None | code, drill |
| `files/album_prefs.json` | Pinned, hidden, renamed and sorted albums, the row order, per-album views | Under 10 KB | No | None | code, drill |
| `files/private_folders.json` | Folders whose thumbnails are blurred | Under 1 KB | Only as a per-file flag `p` in each entry backed up while the folder was marked; the list itself, no | None | code, drill |
| `no_backup/people/faces.db`, `face.key`, `people.json` | Face vectors and boxes (cache), and **the names the user gave people, hidden people, merges and "not the same person"** (C). Rows encrypted by a data key wrapped by the Keystore key `people_face_data` | MBs for a large library | No | None. A rescan finds the faces again, not the names | code |
| `files/settings.json` | Every setting, and which first-run steps were shown | About 1 KB | No | Settings > Back up settings (a JSON file the user saves; People, Vault and Trash settings are left out) | code |
| `files/memories.json` | Memories the user hid, and covers they chose | Under 10 KB | No | None | code |
| `files/recent_searches.json`, `files/search_prefs.json`, `files/onboarding.json` | Recent searches, notes closed in Search, whether access was refused before | Under 10 KB | No | None. Low value | code |
| `no_backup/cloud-shares.json` | Every share link made: the whole link text with its secret, its times and counts. Sealed with a key made from the master key | About 1 KB a link | The manifests `s/<id>` are; **the links (their secrets) are not** | None. The links keep working; Copy, per-link Cancel and the list are gone. Also cleared by a new setup after a lost key (REBUILD_DRILL.md section 7) | code |
| `no_backup/share-site.bin` | The share site's address and owner token, sealed by the Keystore key | Under 1 KB | No | Typed again | code |
| `files/drives.json`, `files/backup.json`, `files/cloud.json` | Drives and folders added, where and what Back up photos copies, the bucket's endpoint, region, bucket, folder, consent, "only while charging", the saved copies' cap, "skip duplicates" | Under 1 KB each (243 B, 177 B measured) | No (the endpoint and bucket are what the user types at setup) | Typed again. Android drops a drive's permission with the app's data in any case | code, drill |
| `no_backup/model-consent.json` | Which model downloads were allowed, and whether on mobile data | Under 1 KB | No | Asked again | code |
| `no_backup/freeup/` | Free up space: what was checked, trashed and freed, **and where the only copy of a freed file is** (the drive's name) | About 300 B a file | No | The copies are still on the drive; the record of which drive is not | code |

## 2. Backup state (category B): rebuilds

| Store | Holds | Size | Rebuilt from | Verified |
|---|---|---|---|---|
| `no_backup/cloud-secrets.bin` | Key ID, application key, **the recovery code and the master key**, sealed by the Android Keystore key `photos_cloud_device` (AES-256-GCM, no user authentication) | 226 B (measured) | **Only from what the user wrote down**: endpoint, bucket, folder, key ID, application key, recovery code. The phone holds the only other copy of the code | code, drill (d) |
| `no_backup/backup-ledger.db` | One row per file copied, per destination (bucket or drive), the last run, what was skipped | A 4 KB file and a 370 KB write-ahead log after the drill's runs with 31 rows (measured); about 200 B a row once settled (estimate) | The bucket: each file is looked for by its id and its own metadata block (one ranged read each on a new phone). A drive: by name and size | code, drill (b) |
| `no_backup/cloud-index.journal` | Index entries of files just uploaded, not yet in a segment, each sealed | 352 B an entry (measured: 2,818 B for 8) | The objects' own metadata blocks (the weekly check) | code, drill (a) |
| `no_backup/cloud-state.json` | Open multipart upload ids, when the list was last checked, losses, the next segment number, the stamp | 151 B (measured) | Worked out again from the bucket (first use is a full check) | code, drill (b) |
| `no_backup/cloud-library/` | The index segments as last read, still encrypted | About the size of `x/` (10 KB for 31 entries) | The bucket | code, drill |
| `no_backup/cloud-restore.json` (and `.log` while it runs) | A restore's queue and how far each file is; the log holds the steps since the queue was last written whole | Small | The restore is started again | code |
| `no_backup/cloud-delete-notes.json` | The app's own notes of the deletes asked for on this phone: sizes by object id, the last run's counts, why it did not finish, when the cloud was last looked at for items to erase, the ids erased or left alone | Small | Not rebuilt and not needed: a deleted item then shows without its size. Nothing that is deleted or kept depends on it | code |
| `no_backup/cloud-removals-<place>.json` (the package's `RemovalQueue`, one for each place) | The requests to delete, erase now or put back that no run has settled yet: object ids, the action, the hold, when it was asked, how far each id is and the lines seen and written. Sealed with the journal key, bound to the stamp | Small; removed when the queue is empty | Not rebuilt: a lost request deletes nothing and is asked again by the user | code |
| `no_backup/cloud-removed-<place>.json` (the package's `RemovalState`, one for each place) | **Plain JSON**: the ids the purge erased, the ids it left alone with the two times of their line, the ids put back and looked at once more, the stamp, and, when a version could not be erased, **the access key ID** that could not (not the application key). The key ID is otherwise only inside the Keystore-sealed `cloud-secrets.bin` | Small | Not rebuilt: an id is then asked about once more. Nothing in it can cause an erase | code |

## 3. Caches (category A): rebuilt from the photos

| Store | Holds | Size | Cost to rebuild | Verified |
|---|---|---|---|---|
| `no_backup/library-index.db` | A copy of MediaStore's list for a fast start | About 200 B a photo | Seconds to minutes | code |
| `databases/cleanup_index.db` | Fingerprints for duplicates, similar shots and blur | About 100 B a photo | A full scan | code |
| `no_backup/smartsearch/index.bin`, `state.json` | 512 numbers a photo for Smart search | About 2 KB a photo (40 MB at 20,000) | Hours of indexing | code |
| `no_backup/smartsearch/models/`, `no_backup/models/` | Downloaded model files (Smart search about 150 MB, Live Text 16 MB, Cut out 4.6 MB) | 170 MB | Downloaded again after consent | code |
| `no_backup/livetext/` | Words found in photos, as plain text | About 1 KB a photo with text | Hours of indexing | code |
| `no_backup/tag-labels.bin` | Numbers for about 60 words, to suggest tags | Under 200 KB | Seconds, with the model | code |
| `no_backup/stats-index.db`, `stats-cache.json` | Camera make, model and lens; the last Stats numbers | About 100 B a photo | A scan | code |
| `files/places/locations.bin` | Where photos were taken, read from the photos | About 20 B a photo | A scan | code |
| `cache/cloud-thumbs/`, `cache/cloud-media/`, `cache/cloud-open/` | Cloud library thumbnails (up to 256 MB) and saved copies (2 GB unless changed), encrypted as in the bucket; a large photo while it is open | Up to GBs | Downloaded again when looked at | code |
| `no_backup/androidx.work.workdb` | WorkManager's list of background work | About 100 KB | Android queues work again when asked | code, drill |

## 4. Temporary (category T)

`no_backup/originals/` (exact copies of originals replaced or written into, for Undo: an hour, up to 30 days when one cannot be settled),
`no_backup/rotate-journal`, `no_backup/heic-convert/` (the last conversion's Undo and crash recovery), `no_backup/perf/scan-state.json`,
`no_backup/drive-copy-request.json`, and in `cache/`: `share`, `motion`, `edit-save-*`, `date-write-*`, `location-*`, `copy-*`, `rotate-*`,
`heic-convert`. The log is `Android/data/<package>/files/logs` on shared storage (2 MB), or `files/logs`. **Clearing the app's data inside the
Undo window of a "Replace original" removes the only copy of the old version.** (code)

## 5. Not under the app's data folder

| Where | Holds | Survives "Clear storage" | Survives a new phone |
|---|---|---|---|
| The shared library (`DCIM/`, `Pictures/`, ...) | The photos and videos, edits saved as copies, restored files (`Pictures/Restored/`) | Yes | Only if the user copies them, or restores from the bucket |
| MediaStore's own columns | **Favourites** (`IS_FAVORITE`) and **Trash** (`IS_TRASHED`, 30 days). The app writes them through MediaStore and keeps no copy (code: `MediaActions`, `MediaStoreProvider`) | Yes | No: they are the old phone's MediaStore rows. Not in the bucket's entries |
| Files the user saved elsewhere | Vault export files, the settings file, a backup on a drive | Yes | Yes, where the user put them |
| Android Keystore | `photos_cloud_device` (seals `cloud-secrets.bin` and `share-site.bin`), `people_face_data`, the Vault's device key and its biometric key | **No** (Android removes an app's keys when its storage is cleared; its documented behaviour, not checked in the drill, where the sealed file went with them) | **Never**: a key does not leave the secure hardware it was made in |
| `shared_prefs/grid_hints.xml` | Two one-time hints (the scroller's, "lift subject" declined) | No | No |

`shared_prefs/grid_hints.xml` and `files/profileInstalled` (written by the AndroidX profile installer, seen in the drill) are **not** in
`PrivacyReport.stored`, because `StoredDataTest` reads `File(...)` and `SQLiteOpenHelper(...)` and not `getSharedPreferences(...)`. Neither holds
anything about a photo. It is a gap in the Privacy page's list, not a loss; the fix is proposed in REBUILD_DRILL.md section 7.

## 6. What Android itself backs up: nothing

Verified in the source and pinned by `BackupExclusionTest` and `ReleaseHygieneTest`:

- `AndroidManifest.xml`: `android:allowBackup="false"`, `android:dataExtractionRules="@xml/data_extraction_rules"`,
  `android:fullBackupContent="@xml/backup_rules"`.
- `data_extraction_rules.xml` (Android 12 and later) excludes the domains `root`, `file`, `database`, `sharedpref` and `external` for **both**
  `<cloud-backup>` and `<device-transfer>`; `backup_rules.xml` (Android 11) excludes the same five.
- `no_backup/` is never part of an Android backup whatever the rules say; the secrets, the Vault and the face data are there on top of the
  exclusions.

So a Google backup holds nothing of this app, and a phone-to-phone transfer (Google's cable or Wi-Fi transfer, Samsung Smart Switch) brings the
app without its data. **Inferred, not seen on a device:** that Smart Switch honours `device-transfer` exclusions as Android's own transfer does;
the rules are the ones Android documents for both.

**What happens to `cloud-secrets.bin` on a restored or new phone.** By the rules above the file does not arrive. If a copy of the app's storage
did arrive some other way (a rooted copy, a maker's clone tool that ignores the rules), the Keystore key that sealed it stayed in the old
phone's secure hardware, so the file is there and cannot be opened. That exact state was made in the drill (the key deleted, the file left;
also the file corrupted, and the file deleted): the run answers `why=NO_SECRETS` **before any request** ("The saved key cannot be used ... Set
up this bucket again in Back up photos, with your key and the recovery code"), and setting up the same bucket again with the key ID, the
application key and the recovery code puts everything back with no file uploaded again (REBUILD_DRILL.md, step d). **Without the recovery code
written down, the bucket cannot be opened by anyone**: the phone's copy of it is in that same file.

## 7. What is at risk, in order

1. **The Vault.** Originals that exist nowhere else. Clear storage, an uninstall or a lost phone deletes them. Only the manual export helps.
2. **Tags, ratings, labels, albums, dates set in the app, people's names.** Hours of the user's work, on the phone only, no export.
3. **The recovery code**, if it was not written down: the bucket is then unreadable after any loss of the phone's storage.
4. **Share links' secrets and the free-up record** (where a freed file's only copy is).
5. Favourites and Trash on a new phone (they survive a clear on the same phone).
6. Everything in category A: time only. Category B: one pass of small reads (45 requests for 31 files in the drill), nothing uploaded again.
