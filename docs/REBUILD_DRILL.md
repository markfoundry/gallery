# The rebuild drill: losing the phone's state and getting the backup back

Run 30 Dec 2026, 20:15 to 20:28, on the emulator `stax_test` (Android 15, API 35), with the debug build of `feat/rebuild-drill` (base `9ba97219`
plus the drill's harness). The question was the owner's: **a crash, a cleared cache or cleared app data must not cost the backup.** Until now
the "lost ledger" path of [CLOUD_BACKUP.md](CLOUD_BACKUP.md) section 7 had only been run in JVM tests.

**Result.** The backup's state on the phone rebuilds from the bucket and the recovery code in every case tried, and **no file was uploaded a
second time** by a kill, by `pm clear`, or by losing the secrets file or its key. What does not come back is the user's own data in the app
([DATA_LOCATIONS.md](DATA_LOCATIONS.md), category C): `pm clear` removed all of it. Three weaknesses were found around a lost index segment
(section 7); none loses a file.

## 1. The rig

- **The app is the real one**: the setup flow the page runs (`CloudSetupFlow` with the page's own parts), "Back up now" through
  `BackupScheduler.start` and the real `BackupWorker` under WorkManager, the real ledger, journal, state and Keystore, the real cloud library
  visit. Started over adb through `DrillHarnessActivity` (debug only, needs DUMP). The screens themselves were **not** tapped.
- **The bucket is outside the phone**, so it outlives `pm clear`: the package's own `FakeS3Server` (the tests' server, which checks the
  Signature Version 4 of every request) kept running on the computer by `tools/drill/DrillBucket.java`, reached from the emulator at
  `10.0.2.2` over plain http (the debug network config allows that one address). It holds everything in memory and counts every request.
- **One hook in main code**: `CloudSession.harnessTransports` (the engine's network; until R31 also `harnessDoors`, the Kotlin engine's), null unless `app/src/debug`
  sets it; `CloudSessionWiringTest` pins that nothing in
  main does. While the drill's port file is in `no_backup/drill/`, requests for the destination `s3.drill.invalid` go to the fake bucket.
- **The media**: 30 JPEGs of 1600 x 1200 (893,165 to 901,149 bytes, all different) and one H.264 video of 21,483,555 bytes (three
  parts of a multipart upload at the 8 MiB part size), made with ffmpeg, pushed to `Pictures/Drill/`. 31 files, 48,396,083 bytes. The backup
  was set to that folder only, with "only while charging" off. A little user data was written through the app's own stores: a tag, a date set
  in the app, an album, a hidden album, a blurred folder.
- **Every signature was good**: the bucket counted 0 requests with a bad signature in the whole drill.

To run it again: `./gradlew :app:assembleDebug`, `tools/drill/drill.sh bucket` in one terminal, then `drill.sh probe arm`, `drill.sh setup`,
`drill.sh probe backup`, `drill.sh ask stats` and so on (the script's header lists them; it refuses any device but the AVD `stax_test`).
`probe restore` restores everything the library shows through the real queue and worker, and `probe forget` is Stop using (both added for R31).

**Run again 2 Jan 2027 for R31** (the Rust engine only, 4 photos and a 23 MB video): setup, 5 files uploaded with no bad signature, the list read,
the files deleted from the phone and restored with the same SHA-256, Stop using, then the same bucket opened with the code and a backup that sent nothing.

## 2. Setting up (a new repository)

9 requests: 2 `ListObjectsV2`, 3 `GET repo.json`, 1 `GET k`, 2 `PUT k`, 1 `PUT repo.json`. The second `PUT k` is a retry: the first got a
`SocketException` from the fake server and the client asked again after its 1 s wait
(`W/S3Client: exec: PUT will be tried again, error=Unreachable cause=SocketException, retry 1 of 5`). It was the only retry of the drill. The
bucket then held `k` (73 bytes) and `repo.json` (63 bytes).

## 3. (a) Kill the app mid-run, run again

| When | What | Numbers |
|---|---|---|
| 20:16:53 | "Back up now" | `I/PhotoBackup: run: start files=31 mb=48 uploads=3 network=wifi charging=yes auto=no` |
| 20:17:14 | `kill -9` of the app's process, when the bucket held 10 originals | 42 requests so far: 9 `PUT o/`, one multipart (1 create, 3 parts, 1 complete), 10 `PUT t/`, 8 `HEAD o/`, 9 reads and lists. 29,575,460 bytes sent to `o/` |
| after the kill, on the phone | Ledger 8 rows; `cloud-index.journal` 2,818 bytes (8 sealed entries); `cloud-state.json` `"uploads":[]`, `"nextSeq":1`; no segment in the bucket yet | So **2 objects were in the bucket with no entry and no ledger row** (killed between the object and its `HEAD`) |
| 20:17:54 | **Android started the work again by itself**, 40 s after the kill, in a new process | `run: start files=23 mb=20` (31 less the 8 ledger rows). The journal went up first as segment 1: `I/LibraryIndex: visit: 1 segments, 1 fetched, 0 unreadable, 8 rows` |
| 20:18:36 | The run ended | `doWork: ended Complete, copied 21, already there 2, duplicates 0, failed 0, too big 0, lost 0, damaged 0, remaining 0, why=none, elapsed=41s` |

- **No duplicates.** The two objects the kill left without an entry were found by their id and their own metadata block (2 ranged
  `GET o/`) and counted "already there". 9 + 21 single `PUT o/` and one multipart make 31 objects, and the bucket held exactly 31 `o/`
  (48,461,627 bytes), 31 `t/` (452,843 bytes) and 2 `x/` (2,641 and 7,306 bytes: 8 and 23 entries).
- **The journal was recovered**: its 8 entries were uploaded as a segment before anything else, and it was 0 bytes afterwards.
- Requests of the second run after the counter was marked: 93 (21 `PUT o/`, 21 `PUT t/`, 44 `HEAD o/`, 2 ranged `GET o/`, 2 `GET x/`, 2 lists of
  `x/`, 1 `PUT x/`). Its first 7 requests (the preflight and the journal's segment) were made before the mark and are not broken down.
- Then: ledger 31 rows, `"nextSeq":3`; the cloud library read `31 items shown, 31 entries, 48396083 bytes, fresh true,
  LibraryHealth(unreadable=0, gaps=0, badLines=0, lost=0, keyObjectMissing=false)` with 4 requests; and **a run with nothing new made 0
  requests** (`run: start files=0`, `copied 0`).
- The user data written before the run was unchanged after the kill (the same five file sizes).

**Not seen:** a kill in the middle of a multipart upload. The video's upload had completed before the kill, so the path that aborts a
stale upload id was not exercised here (the JVM tests cover it).

## 4. (b) `pm clear`, then the same bucket and the recovery code

`pm clear` left the app's data folder empty: no ledger, journal, state, secrets, saved list, log, and none of the user data
(`report: user data, tags.db -1 B, dates -1 B, albums -1 B, album prefs -1 B, blurred folders -1 B`).

| Step | Requests | Uploaded | Log |
|---|---|---|---|
| Setup: Test connection, then the recovery code | **3**: 1 list, 1 `GET repo.json`, 1 `GET k` | nothing written | `setup: a backup is there (marker check present), opening it with the code`, done 3 s after it started |
| The first "Back up now" | **45, every one a read**: 31 ranged `GET o/` (the first 2,088 bytes of each object), 4 `GET x/`, 2 `GET k`, 2 `GET repo.json`, lists of the prefix, `o/`, `t/`, `x/` (2) and the open uploads | **0 bytes, 0 `PUT`** | `run: start files=31 mb=48`, `visit: 2 segments, 2 fetched, 0 unreadable, 31 rows`, `doWork: ended Complete, copied 0, already there 31, duplicates 0, ... elapsed=24s` |

- **No file was uploaded again.** The bucket's listing after the run had the same names and sizes for every `o/`, `t/`, `k` and `repo.json`
  as before the clear, and the two segments were untouched (no entry was written again, since the index already named every file).
- **The ledger was rebuilt**: 31 rows. **The library shows everything**: `31 items shown, 31 entries, ... gaps=0`.
- **Skip duplicates still works after the rebuild.** Two photos were copied under new names and one had its modified time changed (a new id
  for each): `run: start files=3`, `doWork: ended Complete, copied 0, already there 0, duplicates 3`, 13 requests (6 `HEAD o/`), 0 bytes sent.
- The cost of a cleared phone is therefore one small read per file plus the list: 45 requests and 24 s for 31 files. For 20,000 files that is
  about 20,000 ranged reads of 2 KB and 20 lists; not measured at that size.

## 5. (c) One index segment deleted from the bucket

The newest segment, `x/0ece...` (7,306 bytes, 23 of the 31 entries), was removed from the fake bucket.

| Step | What was seen |
|---|---|
| The cloud library, read at once | `library: ready, 8 items shown, 8 entries, 27755342 bytes, fresh true, LibraryHealth(unreadable=0, gaps=0, ...)`. **23 items missing from the list and no warning**: nothing later than the newest segment says it existed (CLOUD_BACKUP.md section 5, "What a gap cannot say") |
| "Back up now" | `run: start files=0`, `copied 0`, **0 requests**. The check against the bucket is weekly and was made minutes earlier |
| The weekly check made due (`reconciledAt` in `cloud-state.json` set 8 days back by hand), then "Back up now" | 32 requests: **23 ranged `GET o/`** (one per object no entry named), **1 `PUT x/`** of 5,982 bytes (the 23 rebuilt entries), lists of `o/`, `t/`, `x/`, `GET k`, `GET repo.json`, 1 `GET x/`. `copied 0`, elapsed 31 s. `"nextSeq"` went from 3 to 4 |
| The cloud library again | `31 items shown, 31 entries, 48396083 bytes, fresh true, LibraryHealth(unreadable=0, gaps=1, ...)` |

- **The entries were rebuilt from the objects' own blocks**, with nothing uploaded and nothing downloaded beyond 2,088 bytes an object.
- The list is whole again but now carries `gaps=1` for good (segment number 2 is gone and the new one is number 3), which the app words as
  the list being incomplete until a compaction exists. The words on the screen were not looked at; the health value is what the screen reads.
- **Rebuilt entries have no content hash, so skip duplicates stops working for those files** (documented in DEDUP.md, now measured). After
  the rebuild the modified time of 21 files was changed: the 14 whose entries had been rebuilt were **uploaded again** (`copied 10, duplicates
  0`, 8,992,747 bytes; then `copied 4, duplicates 7`, 3,601,417 bytes), the 7 whose entries were in the surviving segment were skipped.
  Before the segment was lost the same change cost nothing (step b).

## 6. (d) The secrets file or its key is lost

Three ways, each tried on a phone with a full ledger:

| What was done | What the app did |
|---|---|
| The Keystore key `photos_cloud_device` deleted, `cloud-secrets.bin` left (a copy of the app's storage on another phone would be this) | `W/PhotoBackup: doWork: the cloud destination cannot be used, why=NO_SECRETS`; the library: `session: cannot, why=NO_SECRETS`. **0 requests** |
| `cloud-secrets.bin` overwritten with 23 bytes of rubbish | The same, 0 requests |
| `cloud-secrets.bin` deleted | The same, 0 requests; the ledger still had its 33 rows |

**What the user sees** (`BackupStatus.kt`, read in the source, not on the screen): "The saved key cannot be used. Photos cannot use the key and
the recovery code it saved on this phone for this bucket (a phone that was reset or restored loses them ...), so nothing was sent. Set up this
bucket again in Back up photos, with your key and the recovery code."

**How they recover**: the same setup as on a new phone, for the same bucket, with the key ID, the application key and the recovery code. It
was 3 requests and wrote nothing. The ledger's rows of the bucket are cleared when the key the phone held cannot be compared, so the next run
looks at every file again:

- after the deleted key: `run: start files=33`, `copied 2, already there 22, duplicates 9, damaged 1`, 48 requests, 1,794,571 bytes sent. The 2
  uploads are files whose only entry had lost its hash in step (c): without that step it would have been 0;
- after the deleted file: `copied 0, already there 24, duplicates 9, damaged 1`, 44 requests, all reads, 0 bytes sent.

`damaged 1` is the gap step (c) left. **The recovery code is the single point of failure**: the phone's only copy of it is inside
`cloud-secrets.bin`, so "Show the code again" is gone in exactly the cases where it is needed. Nothing in the bucket can replace it.

## 7. (e) What happens to the user's own data, and what was found

| Category C data (DATA_LOCATIONS.md section 1) | (a) kill | (b) `pm clear` | (c) a segment lost | (d) secrets or key lost |
|---|---|---|---|---|
| Tags, ratings, labels (`tags.db`) | kept | **lost** | kept (nothing on the phone changes) | kept (same sizes before and after a key loss and a new setup) |
| Dates set in the app, albums, album choices, blurred folders | kept | **lost** | kept | kept |
| Settings, memories' choices, searches | kept | **lost** | kept | kept |
| The Vault, people's names (not seeded in the drill; same folder, read in the source) | kept | **lost** | kept | kept (they have keys of their own) |
| Share links' list, share site | kept | **lost** | kept | **the list is lost at the new setup** (read in `CloudSetupFlow.keepOpened`, not tried: a setup that cannot compare the old key clears that destination's local files, the list among them); the share site's file is sealed by the lost key |
| Favourites and Trash (MediaStore's) | kept | kept | kept | kept |
| The recovery code on the phone | kept | **lost** | kept | **lost** |

Seen for the five stores the drill seeded; the rest of the column is what the code says, since `pm clear` empties the whole folder and the other
steps touch only the files named.

**Defects and weaknesses found.** None was small enough to fix here with a test; each has a proposal.

1. **A lost newest segment is silent for up to a week** (step c): the library showed 8 of 31 items as a complete, fresh list, and a backup run
   asked the bucket nothing. On a reader that never runs a backup (the iPhone app, the web viewer) it would stay so. *Proposal:* the phone
   already holds two facts that give it away, and either should make the check due at once and the list say "N parts are missing": the
   phone's own `nextSeq` (it wrote segment 2, the bucket's highest is 1), and its saved list (`SegmentCache` had a segment the listing no
   longer has). For readers without either, compare the number of entries with a count of `o/` (one list request per 1,000 objects) and say
   how many files are in the bucket and not in its list. This is package code (`sealed-bucket/kotlin/core`), so it is left as a
   proposal.
2. **After the rebuild the list is whole and is called incomplete for good** (`gaps=1`), and every run says `damaged 1`. *Proposal:* once a
   check has found an entry for every object in `o/`, write a segment whose `replaces` names the missing numbers. Version 1 readers already
   honour `replaces` ("a number a segment replaces is not a gap"), so this is a writer change only; it needs the owner's and the format
   review's yes because no version 1 writer has ever written a non-empty `replaces`.
3. **Rebuilt entries carry no hash**, so a lost segment quietly turns skip duplicates off for its files (14 of 21 re-uploaded above), and the
   same holds for a file "found again" after a lost ledger whose only entry was a rebuilt one. *Proposal:* when the phone still has the file
   of a rebuilt entry, hash it locally during the check and write a full entry (the spec already lets a full entry replace a rebuilt one);
   the cost is one read of each such file. For the owner to decide.
4. **The Privacy page's list misses two files**: `shared_prefs/grid_hints.xml` (two one-time hints) and `files/profileInstalled`
   (AndroidX). `StoredDataTest` scans `File(...)` and `SQLiteOpenHelper(...)` but not `getSharedPreferences(...)`. *Proposal:* a
   `Folder.SHARED_PREFS`, two rows in `PrivacyReport.stored`, the scan extended, and PRIVACY.md's table with them. Not a loss of data.
5. **Setting up again after a lost key throws away the list of share links**, although it is sealed with a key made from the master key
   and would open again once the code has opened `k` (read in the source, not tried). *Proposal:* when the old secrets cannot be read, keep
   the files that are stamped for this destination and open with the new master key (the list of links, the journal), and clear only what does
   not open.
6. Not a defect of the app: the fake server dropped one `PUT` (section 2). The client retried it as designed.

## 8. What this drill did not verify

- The screens: the setup page, the Back up page's words for `NO_SECRETS` and for an incomplete list, the cloud library's tiles. The flows
  behind them ran; no screen was looked at.
- A real provider (Backblaze B2 or any other), TLS, real latency, and a library of real size. 31 files only; the 500-objects-a-run limit of
  the rebuild was never reached.
- A kill during a multipart upload, a kill during the weekly check, two phones on one bucket.
- A real loss of a Keystore key (a factory reset, a phone-to-phone transfer). The key was deleted through the Keystore API on the emulator.
  That Clear storage removes the key, and that Smart Switch brings no app data, are Android's documented behaviour and were not checked.
- A restore of the files themselves after a loss (the restore path has its own harness, CLOUD_BACKUP.md 13.4).
- Whether the user data that survives on the phone still finds its photos after a restore to a new phone (it is keyed by folder, name and
  size: USER_DATA_SYNC.md section 4).

## 9. After the drill

The emulator was left with the app's data cleared, the drill's media deleted and the debug build of this branch installed. The fake bucket
was stopped; it kept nothing on disk.
