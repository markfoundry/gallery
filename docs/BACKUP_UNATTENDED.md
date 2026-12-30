# A backup that finishes by itself

What the cloud backup does so that it finishes without anyone watching, and what it says when it cannot. Built on the branch
`feat/backup-unattended` (31 Dec 2026). Every claim is marked VERIFIED (a test or the code named proves it), INFERRED (it rests on
Android's documented behaviour, not seen on a phone) or NOT DONE. No run on a real phone has been made for anything on this page:
that needs the owner (section 9).

The words a user sees are collected in section 8 for sign-off. None is final until the owner says so.

## 1. Android's time limits, by name

Two limits end a backup run on Android 15 and newer (targetSdk 36):

| Limit | What ends | How the run learns of it | In the log |
|---|---|---|---|
| Six hours in twenty-four for a `dataSync` foreground service, counted for the whole app | the run's time in the foreground | WorkManager 2.11.2's `SystemForegroundService.onTimeout(int, int)` stops every foreground worker of that type with the stop reason `STOP_REASON_FOREGROUND_SERVICE_TIMEOUT` (-128). VERIFIED by reading the classes of the AAR with `javap`. INFERRED: that Android calls `onTimeout` at six hours | `why=time_limit systemStop=foreground_timeout` |
| About ten minutes for plain background work | one slice of a run that has no foreground | WorkManager stops the work with `STOP_REASON_TIMEOUT` (3). INFERRED from the Android pages | `why=time_limit systemStop=timeout` |

Before this branch both read `why=other` (`systemStop=unknown` for the first). `BackupWhy.ofStop`, `stopReasonName`, `isTimeLimit`
and `isForegroundLimit` hold the names (`BackupWhyTest`).

**What happens next.** A run that ended as Stopped for either limit goes on in a **fresh request with a fixed wait of 30 seconds**
(`BackupScheduler.continueSoon`, `SliceEnd`, `SliceEndTest`), under a work name of its own, and the stopped work is taken out of the
queue (`BackupHost.retire`). Before, WorkManager ran the same work again after 30 seconds times its start count, so the thirtieth
slice of a long first backup waited a quarter of an hour. The fresh request goes through the same gate as a bucket retry
(`RetryGate`): a Stop or a change of destination that came first wins, and then nothing is queued. Every other stop (the phone said
pause, the network or the charger went) is still run again by WorkManager itself.

**What the user is told.** When the six-hour limit ends a run with files left, one notification is posted, at most once in 24 hours
(section 4 has the channel and the rule): "Backup paused by Android after 6 hours" / "It continues on its own." The time is kept in
`files/backup-watch.json` (`BackupWatchState.foregroundLimitAtMs`) so the page can say it too. The ten-minute limit is told to
nobody: it ends every slice of a background run.

**The hours are no longer shared with the scans.** Ten workers used the one `dataSync` type. Each was read and classified
(`ForegroundTypesTest` holds the list and fails when a worker names a type of its own):

| Worker | What it does | Type now |
|---|---|---|
| `backup/BackupWorker.kt` | sends to a bucket, or copies to a drive | `dataSync` |
| `backup/cloud/restore/RestoreWorker.kt` | downloads from the bucket | `dataSync` |
| `ui/drives/DriveCopyWorker.kt` | copies from a drive to the phone | `dataSync` |
| `freeup/FreeUpWorker.kt` | reads the backup's copies back to check them | `dataSync` |
| `ml/ModelDownloadWorker.kt` | downloads model files | `dataSync` |
| `ml/ScanWorker.kt` (People) | finds faces in photos on the phone | `mediaProcessing` on Android 15+, else `dataSync` |
| `ml/smart/SmartScanWorker.kt` | Smart search over photos on the phone (through People's notice builder) | the same |
| `ml/ocr/LiveTextWorker.kt` | reads text in photos on the phone (through People's notice builder) | the same |
| `convert/ConvertWorker.kt` | JPG to HEIC | the same |
| `convert/SingleWorker.kt` | converts or compresses chosen photos | the same |

`mediaProcessing` exists from API 35 and has six hours of its own; before API 35 there is no such type and no daily limit, so the
five stay `dataSync` there (`ForegroundTypes.media`). The manifest declares `dataSync|mediaProcessing` and the new permission
`FOREGROUND_SERVICE_MEDIA_PROCESSING` (a normal permission, no prompt), which is on the build's allow-list, the Privacy page, PRIVACY.md
and the Play page. INFERRED: that Android counts the two types apart, and that Play accepts the three scans under `mediaProcessing`
(docs/play/PERMISSIONS.md, flag 1).

## 8. Words for sign-off

| Where | Words | Section |
|---|---|---|
| Notification channel | "Backup status" / "When a backup is paused, has failed, or has photos waiting for more than a day." | 4 |
| Notification, six-hour limit | "Backup paused by Android after 6 hours" / "It continues on its own." | 1 |

## 9. Not verified

- Nothing here ran on a real phone. The six-hour stop, the ten-minute slices and the fresh request were not seen on the S24.
