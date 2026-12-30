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

## 2. "Back up now" as a user-initiated data transfer job

**Chosen: built, with WorkManager kept as the way back.** On Android 14 and newer a press of "Back up now" for a bucket asks Android for
a user-initiated data transfer job (`JobInfo.Builder.setUserInitiated(true)`, permission `RUN_USER_INITIATED_JOBS`, a `JobService` that
calls `setNotification` first thing). Code: `backup/BackupJobs.kt` (`BackupJobs`, `BackupJobService`), routed from
`BackupScheduler.start`. Tests: `BackupJobsTest`.

**Why.** Such a job is not a foreground service, so the six hours a day of `dataSync` do not apply to it, and it is not ended after ten
minutes like plain work. It shows in Android's list of running apps with a Stop of its own. Android accepts it only while the app is in
front, and a press is exactly that. `specialUse` was not used: it would remove the limit on a sideloaded build and Play would likely
refuse it for a backup (comparison D.1, point 6).

**What is the same.** The run is the same code: `BackupRun` asks its host (`BackupHost`) when to stop and where to show progress, and the
job is a second host beside the worker. The notification is the worker's (same channel, id 4120, Stop button). The one-run-at-a-time flag,
the pacer (battery saver, heat, memory), the ledger and every ending are untouched.

| Question | Answer | Proof |
|---|---|---|
| When is the job used | Android 14+, the destination is a bucket, the start is a press. A drive stays on WorkManager (a job of this kind must name a network, a drive needs none). An automatic start stays on WorkManager (Android refuses the job to anything but a press) | VERIFIED `BackupJobs.usesJob`, `BackupJobsTest.onlyAPressForABucketOnAndroid14GoesAsAJob` |
| What if Android says no | `schedule` returns false (not in front, a rule of the phone, an argument it rejects) and the same press queues WorkManager work | VERIFIED `BackupJobs.route`, `aRefusedJobFallsBackToWorkManagerAndAnAcceptedOneDoesNot` |
| What it waits for | An unmetered network always, the charger when "Only while charging" is on: the same two rules as the work | VERIFIED in `BackupJobs.schedule` (code read) |
| A second press | Does nothing while a job waits or runs (scheduling the id again would stop the running one) | VERIFIED `route` |
| Stop | The page's Stop, the notification's Stop and a change of destination cancel the job with the work (`BackupScheduler.stop`, `stopAndWait`); Stop in Android's list of running apps reads as the user's Stop | VERIFIED `stopReachesTheJobAndTheChecksForARunGoingSeeIt`, `theSystemsStopReasonsAreWorkManagersNumbers` |
| The page | A job that runs or waits reads as work that runs or waits (`BackupJobs.merge` into `BackupScheduler.state`) | VERIFIED `thePageSeesAJobAsItSeesWork` |
| Others that ask "is a backup going" | A new restore, the open-time look for a drive and the Free up space check ask `BackupScheduler.activeNow` or `runningNow`, which count the job | VERIFIED the same test |
| A pause (battery saver, heat, memory) | The run ends at a file boundary as before and Android is asked to run the job again (`jobFinished(params, true)`) | INFERRED: that a job run again keeps its user-initiated standing |
| The network or the charger goes | `onStopJob` answers "run again"; Android starts it when both are back | INFERRED |
| Android's own limit for such a job | When it stops the job for time (`STOP_REASON_TIMEOUT`), the run goes on as WorkManager work after 30 seconds (section 1) and the job is not run again beside it | VERIFIED `aStoppedJobIsRunAgainByAndroidUnlessTheUserStoppedItOrTheRunGoesOnAsWork`. INFERRED: how long Android lets such a job run (not stated on the Android page) |

**New in the manifest.** The permission `RUN_USER_INITIATED_JOBS` (normal, no prompt: on the allow-list, the Privacy page, PRIVACY.md, the
Play page) and the service `.backup.BackupJobService` (not exported, `BIND_JOB_SERVICE`). The job's id lives in a JobScheduler namespace of
its own (`forNamespace`), so it cannot meet a WorkManager job id.

**Not feasible here, with the reason.** An automatic backup cannot use this job: Android gives it only to a start the user makes with the
app in front. Automatic runs stay WorkManager work, in slices of about ten minutes unless the app may start a foreground service from the
background (it may when battery use is set to Unrestricted: section 5). That is why resumable uploads (section 7) matter for them.

## 3. Automatic cloud backup

**"Back up automatically while charging on Wi-Fi"**: one switch on the Back up page, in the bucket's group, **on by default**, also for
a bucket that was set up before the switch existed (`CloudConfig.autoBackup`, read as on when the saved file has no such key). Setting
up another bucket (Change) keeps the user's choice.

**The rule** (`BackupAutoRule.cloudStart`, pure; the table is `CloudAutoRuleTest`). The app starts a cloud backup by itself when all of
this holds, asked in this order:

| # | Condition | Otherwise (the word in the log, `auto: no start, why=...`) |
|---|---|---|
| 1 | the switch is on | `off` |
| 2 | a bucket is the destination | `not_set_up` |
| 3 | the bucket is allowed ("Connect to this bucket") | `not_allowed` |
| 4 | the app may read photos | `no_photo_access` |
| 5 | the phone is charging | `not_charging` |
| 6 | the network is unmetered and validated | `metered` |
| 7 | battery saver is off | `battery_saver` |
| 8 | memory is not short (the backup's own light rule, the one that pauses a run) | `memory` |
| 9 | no backup work or transfer job is queued or running, a press included | `active` |
| 10 | no restore from the bucket is queued or going | `restoring` |
| 11 | no Vault import is unfinished | `vault_hold` |
| 12 | at least one file is new (the planner's count against the ledger) | `nothing_new` |
| 13 | the last automatic start was 15 minutes ago or more | `too_soon` |
| 14 | the last run did not end in a way that would only repeat, less than 24 hours ago: the user's Stop, a full phone, a reason of the bucket that needs the user (key refused, consent, full bucket, ...), or only failures with nothing new since | `waits` |

Rows 5 to 8 are asked before the library is read, so a phone on battery or mobile data reads nothing
(`CloudAutoLookTest.thePhonesStateIsAskedBeforeTheLibraryIsRead`). A lost connection and a wrong clock pass by themselves and hold
nothing. **Owner decision wanted:** row 14 means a Stop pauses the automatic backup for a day, not for good. The drive's rule (wait for
the user for ever) would be a silent stop here.

**No big foreground task rule exists to obey.** The code has no rule that refuses a start while the user does something heavy. What it
has is the pacer: while the app is on screen and touched, every paced job slows (`Reason.USING_APP`), and an automatic run is a paced job
at the automatic budget (0.4 of a core). Heat, battery saver, a low battery and short memory end a run that has begun at a file boundary,
exactly as for a press (`BackupPass`, unchanged).

**When the rule is asked** (`backup/CloudAuto.kt`). Two pieces of WorkManager work run the look (`CloudAutoLook`), both waiting for the
charger, an unmetered network and a battery that is not low, neither shown on the page as a backup:

- **every six hours** (`photo-backup-auto-every`, periodic). WorkManager keeps it in its own database. When its time comes on battery or
  mobile data it waits, and runs as soon as the phone charges on Wi-Fi;
- **soon after new photos** (`photo-backup-auto-new`): work with MediaStore's content trigger for photos and videos. A change is waited on
  60 seconds for more (a burst is one look), 10 minutes at most. It waits for the same three conditions, so photos taken during the day
  start a backup when the phone is next put on the charger at home. Each look queues it again, since such work runs once.

`CloudAuto.ensure` puts both in place or takes both away to fit the settings: at every start of the app (`GalleryApp.onCreate`), when a
bucket is set up, when the switch changes and after Stop using. A look that finds the switch off or the bucket gone removes its own work.

**After a restart of the phone: an owner decision.** WorkManager keeps both looks, and any run that was queued, in its database. But
the app removes `RECEIVE_BOOT_COMPLETED` from its manifest, and the build's permission check names that permission in its `NEVER` list
(`buildSrc/.../ManifestPolicy.java`, `ManifestPolicyTest`, PRIVACY.md, the Play page). Without it Android does not wake the app at boot, so
**after a restart nothing of the automatic backup runs until the app is opened once**: then WorkManager puts its work back and
`CloudAuto.ensure` checks it. That is the behaviour the manifest's own comment describes for all work, and this branch did not change it:
turning a `NEVER` into an allowed permission makes the whole app start at boot (every scan's queued work too) and adds "Run at start-up"
to the Privacy page, which is the owner's call. If the owner says yes it is one small change: drop the `tools:node="remove"` line and the
`NEVER` entry, add the permission to the allow-list, the reviewed manifest and the two permission tables. Until then a phone that
restarts overnight for an update does not back up that night. VERIFIED by reading the manifest and the policy; INFERRED that WorkManager
reschedules on the next start of the process (its documented behaviour).

**The run it starts** is ordinary backup work with `auto` set (`BackupScheduler.start(auto = true)`, the work name `photo-backup-auto`,
started with KEEP), bound to the bucket it was started for. It **always waits for the charger**, whatever "Only while charging" says for a
press (`BackupScheduler.needsCharger`). Unplugging stops it (`why=battery systemStop=charging`) and WorkManager runs it again on the
charger. Turning the switch off cancels a waiting automatic run, and one that comes due later ends at once
(`BackupScheduler.autoStillOn`).

**No start storm, no double run** (`CloudAutoRuleTest.noStartStorm`, `CloudAutoLookTest.manyLooksInARowStartOnce` and
`aRunThatIsGoingOrWaitingIsNeverDoubled`): row 13 is kept in `files/backup-watch.json` (`lastAutoStartMs`), row 9 reads WorkManager and
the transfer job, the two work names are started with KEEP, and the worker lets one run in at a time (`BackupRunning.tryEnter`).

**How far an automatic run gets.** It starts with the app off screen, where Android 12 and newer refuses a foreground service unless
battery use for the app is Unrestricted (section 5). Refused, it runs as plain work: about ten minutes a slice, then 30 seconds, then the
next slice (section 1), for as long as the phone charges on Wi-Fi. A file too big for one slice starts again from zero in each: that is
section 7. With Unrestricted it runs in the foreground, up to six hours a day. INFERRED, all of it: Android's documented behaviour, not
seen on the S24.

## 4. Telling the truth when nobody is looking

**One channel, one id, never a stream.** Every status notice goes to the channel "Backup status" (`photo_backup_status`, default
importance) under the one id 4130: a new notice replaces the one before it, they never stack. The same kind is posted at most once in 24
hours (`BackupAlerts.mayPost`, kept in `files/backup-watch.json`). A notice is posted only when no screen of the app shows
(`BackupAlerts.tells`): with one up, the page says it. A tap opens Back up photos (`AppLaunch.ROUTE_BACKUP`). A run that ends complete
with nothing left takes an older notice down. Notices carry counts and reasons only, never a name, and a drive's own name is left out.
Tests: `BackupAlertsTest`, `NotificationIdsTest`.

| Kind | When | Title / text |
|---|---|---|
| `TIME_LIMIT` | section 1 | "Backup paused by Android after 6 hours" / "It continues on its own." |
| `FAILED` | a run ends in a way the page shows as a warning or an error: files not copied, or a reason that needs the user. Not for the user's own Stop | the page's own title for that ending (for example "3 files could not be copied", "The bucket refused the key", "Could not reach the bucket" after the six retries) / "Open Back up photos to see what to do." |
| `PAUSED_BATTERY_SAVER` | the pacer defers a start or ends a run for battery saver | "Backup paused: battery saver is on" / "It continues when battery saver is off." |
| `PAUSED_LOW_BATTERY` | the same for a low battery, or WorkManager stops the work for it | "Backup paused: the battery is low" / "It continues when the phone is charging." |
| `PAUSED_NO_NETWORK` | WorkManager stops a run because the unmetered network went, with files left | "Backup paused: no Wi-Fi" / "It continues when the phone is on Wi-Fi or another unmetered network." |
| `PAUSED_MEMORY` | the pacer defers or ends a run for memory | "Backup paused: the phone is short of memory" / "It continues on its own." |
| `STALE` | files have waited more than a day and no run copied a file in that day | "N files have waited more than a day for backup" / the first thing in the way and "Open Back up photos to see what to do.", or "Open Back up photos to see why." |
| `ERROR` | section 6, G6 | "Backup stopped by an error" / "It tries again on its own." |

Not told: heat (it passes in minutes), unplugging (the user's own act), a Stop. The midnight pause of 30 Dec (`why=battery
detail=battery_saver`) is now `PAUSED_BATTERY_SAVER`: `BackupPass.deferral` hands the reason to `BackupTell.paused`.

**Stale.** `BackupTruth.pendingSince` keeps the first time files were seen waiting until the count is zero again, and `stale` is true
after 24 hours unless a run copied a file in the last 24 (a first backup of days that copies every night is going, not stale). The count
is taken by the automatic look (section 3) and by a look of its own, twice a day, by work that waits for nothing
(`photo-backup-watch`, `CloudWatchLook`): a phone that is never on the charger at home is the one whose backup goes stale. It exists
for every bucket, also with the automatic switch off. It reads the library and the ledger and sends nothing. Tests: `BackupTruthTest`,
`CloudAutoLookTest` (three), `CloudAutoWorkTest`.

**On the page** (`BackupTruth.lines`, a banner under the status card, for a bucket):

- "N files have waited more than a day." and the first thing in the way, when stale and no run is going;
- "Android's daily limit for long transfers was reached. The backup goes on in short turns. Tap Back up now to run it at full speed."
  for 24 hours after the limit, while files are left. (A press is a transfer job, section 2, so "full speed" is true on Android 14+.)

## 5. "Keep backups going"

A group on the Back up page, for a bucket (`ui/backup/KeepGoing.kt` pure, `KeepGoingCard.kt` reads the phone each time the page comes
to the front). One line says how many things are in the way; each is a row that opens the system screen where it is changed. **The app
never asks Android for the battery exemption itself** (that needs a permission Play restricts; `KeepGoingTest` fails if
`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` appears anywhere).

| Row | Read from | Words | Opens |
|---|---|---|---|
| Battery saver | `PowerManager.isPowerSaveMode` | "Battery saver is on" / "A backup waits while battery saver is on." | Battery saver settings |
| Mobile data only | `DeviceConditions.connection` | "The phone is on mobile data" / "A backup waits for Wi-Fi or another unmetered network." | Wi-Fi settings |
| Not Unrestricted | `PowerManager.isIgnoringBatteryOptimizations` | "Battery use is not Unrestricted" / "Android may stop a long backup in the background, and an automatic backup then runs only in short turns. In the app's settings, open Battery and choose Unrestricted." | the app's settings page |
| Notifications off | `NotificationManagerCompat.areNotificationsEnabled` | "Notifications are off" / "The app cannot tell you when a backup is paused or has failed." | the app's notification settings |

With none: "No setting on this phone is holding backups back." On a Samsung phone (`Build.MANUFACTURER`) one more line, in words only, since
Samsung's list of sleeping apps cannot be read or opened by an app: "On a Samsung phone, also open Settings > Battery > Background usage
limits > Never sleeping apps and add this app." INFERRED: the menu names on One UI 9 (taken from the brief, not seen on the S24).

Why Unrestricted matters twice: Android lets an app that is exempt from battery optimisation start a foreground service from the
background, so an automatic run gets the foreground (up to six hours a day) instead of ten-minute slices. INFERRED from the Android pages.

## 6. Five ways a run died or lied (the resilience audit's G3, G4, G5, G6, G10)

| Gap | What happened | What happens now | Tests |
|---|---|---|---|
| G6 | An exception that was no IOException (a media provider answers some rows that way) ended the work as FAILED: no ending saved, no retry, and the file that threw blocked every file behind it | In the package, an open that throws what a provider is known to throw (`IllegalStateException`, `IllegalArgumentException`, `UnsupportedOperationException`, `NullPointerException`: the list of the restore's `LocalMatch`, plus the last) is **one failed file** (`SourceOpens.orNull`, used by the engine and the hasher). In the app, `BackupRun.guarded` catches whatever still gets out: one log line (`doWork: stopped by an error, why=error kind=<class> errors=<n>`, the class name only), the "Backup stopped by an error" notice, and the work is run again. After three in a row it stops asking (`RunGuard.failed`); the automatic backup's next look, or a press, starts it again | `BackupEngineTest.aFileWhoseOpenThrowsOddlyIsOneFailedFileAndTheRunGoesOn`, `anErrorThatIsNoProvidersAnswerStillEndsTheRun`, `BucketBackupEngineTest.aFileWhoseOpenThrowsOddlyIsOneFailedFileAndTheOthersAreUploaded`, `RunGuardTest` |
| G5 | Backup work that came due while a restore held the run flag returned success: the chain ended with no message | It asks to be run again when a restore is queued or going (`RunGuard.whenBusy`); only a second **backup** run still ends at once. Continue and Try again of a restore were left as they are: a restore the user asked for goes first, and the backup now waits for it instead of dying | `RunGuardTest` |
| G10 | The retry budget for a library that cannot be read was WorkManager's attempt count, which counts every slice: after three slices one MediaStore hiccup ended a long backup as "cannot read your photos" | The run counts its own failures in a row (`BackupWatchState.libraryFails`, reset by a read that works): four in a row end it, whatever the slice number | `RunGuardTest`, `BackupWatchStateTest` |
| G3 | With "Selected photos" (or photos without videos) the run backed up what it could see and the page said "Everything is backed up" / the card "Up to date" | The overview carries `partial` (`MediaAccess.current == PARTIAL`). The page then says "The photos <app> can see are backed up" in place of "Everything is backed up", the card "Sees only some photos" in place of "Up to date", and a warning banner with an "App settings" button says why. The run logs it once | `BackupStatusTest`, `BackupPageTextTest`, `RunGuardTest` |
| G4 | A cloud backup without the Photo locations permission stored every copy with its place blanked and said nothing (the banner was for drives only) | The banner shows for a bucket too, with words of its own and an "Allow" button that asks Android for the permission (and opens the app's settings when Android will not ask again). The run logs it once. **Not done**: marking such copies and sending them again once the permission is given: that needs a flag in the ledger row and in the index entry (package and format work) | `BackupPageTextTest`, `RunGuardTest` |

## 7. Resumable uploads: stopped at the design

Not built. `docs/RESUMABLE_UPLOAD.md` says why (the object key comes from a salt that only the Rust format layer may draw, and a resume
needs a second sealer for a salt that was used before: unsafe unless every chunk's plaintext is proven the same), the design that makes it
safe, the tests to write first and four decisions for the owner. Until then a file that needs more than one ten-minute slice is uploaded
only by a run that has the foreground: a press of "Back up now", or an automatic run on a phone where battery use is Unrestricted.

## 8. Words for sign-off

| Where | Words | Section |
|---|---|---|
| Notification channel | "Backup status" / "When a backup is paused, has failed, or has photos waiting for more than a day." | 4 |
| Back up page, switch | "Back up automatically while charging on Wi-Fi" | 3 |
| Its line, on | "Starts by itself when the phone is charging on an unmetered network (usually Wi-Fi) and there are new photos. It looks about every six hours, and soon after new photos arrive." | 3 |
| Its line, off | "Off. A backup starts only when you tap Back up now." | 3 |
| Privacy page, stored file `backup-watch.json` | "What the backup remembers so it does not repeat itself: when it last told you of a pause or a failure and when it last started by itself. Times and counts only" | 4 |
| Privacy page, stored file `cloud.json` (changed) | "... the charging rule, whether it backs up automatically and how much room ..." | 3 |
| Notifications of a pause, a failure, stale files, an error | the eight rows of the table in section 4 | 4 |
| Back up page, stale line | "N files have waited more than a day." (and the first thing in the way) | 4 |
| Back up page, daily limit line | "Android's daily limit for long transfers was reached. The backup goes on in short turns. Tap Back up now to run it at full speed." | 4 |
| Back up page, group | "Keep backups going", its summary lines, the four rows and the Samsung line: all in section 5 | 5 |
| Back up page, partial access, in place of "Everything is backed up" | "The photos <app> can see are backed up" | 6 |
| Utilities card, partial access, in place of "Up to date" | "Sees only some photos" | 6 |
| Back up page, partial access banner | "<app> can see only some of your photos and videos, so only those are backed up. Allow all of them in the app's settings." Button: "App settings" | 6 |
| Back up page, places banner for a bucket | "Android hides where a photo was taken unless <app> has the Photo locations permission. Copies made without it have no place, and they are not sent again when you allow it later." Button: "Allow" | 6 |
| Back up page, after an error | "The last backup was stopped by an error. Tap Back up now to try again." | 6 |
| Notification, error | "Backup stopped by an error" / "It tries again on its own." and, after three in a row, "Open Back up photos to see what to do." | 6 |
| Notification, six-hour limit | "Backup paused by Android after 6 hours" / "It continues on its own." | 1 |

## 9. Not verified

- None of this ran on a real phone. The six-hour stop, the ten-minute slices and the fresh request were not seen on the S24.
- The transfer job (section 2) was never run against a real bucket. What Android does with it over many hours, after a pause, and
  whether Samsung's One UI treats it like stock Android are all INFERRED.
- The automatic backup (section 3) was never seen to start by itself on a phone: the periodic work, the start after new photos and
  the gap between starts are unit tests of the rule and of the request, not a night on a charger.
- The notices of section 4 and the "Keep backups going" rows were not looked at on a phone, and the settings screens the rows open
  were not checked on One UI 9.
- That a media provider throws the exceptions of section 6 (G6) on the S24 is INFERRED: the fix is tested with a reader that throws.
- "Allow" for Photo locations (G4) was not pressed on a phone. Copies already stored without their place are not sent again.
- Resumable uploads are a design only (section 7).
- On the emulator (API 35, `stax_test`) the debug build was installed and opened on the Back up page through the notice's route, with no
  crash and the two new permissions granted. No destination was set there, so no banner, card or run of this branch was seen on a screen.

## 10. Decisions for the owner

1. **After a restart of the phone nothing runs until the app is opened** (section 3): `RECEIVE_BOOT_COMPLETED` is on the build's
   list of permissions the app never asks for. Allow it for the backup, or keep the rule.
2. **A Stop holds the automatic backup for a day** (section 3). Shorter, or until the next charge?
3. **Scans now declare the `mediaProcessing` service type** (section 1): one more permission and one more line of the Play declaration.
4. **Two notes of `sealed-bucket/spec/FORMAT.md` were corrected** (automatic start, the dataSync limit): notes, not format.
5. **A new restore is refused while automatic backup work is queued** until Stop is tapped (existing rule, now met more often).
6. **Resumable uploads**: the four decisions at the end of `docs/RESUMABLE_UPLOAD.md`.

## 11. When "Back up selected" merges (notes for that merge, `BackupWorker.kt`)

A run for chosen files (branch `feat/back-up-selected`) lands on main first and meets this branch in the runner. Six points must hold
after the merge; each would build and pass if missed.

1. `RunGuard.whenBusy(restoreActive, ownFiles)`: pass `ownFiles = true` for a selection. A selection that finds another run going is
   run again, never dropped (`RunGuardTest`).
2. A selection that Android stops for time must go on **as a selection**: `BackupScheduler.continueSoon` builds a whole-library request
   and `host.retire()` cancels the stopped work. A selection needs a continuation name of its own, its request must carry the
   selection's kind, the selections queued behind it must not be cancelled, and `cancelRetries` must cancel that name too.
3. `BackupHost` gets the selection's field; `BackupJobService`'s host answers it as "not a selection" (a job is "Back up now" only).
4. `BackupTruth.afterRun(..., wholePlan = false)` for a selection, so three copied files never say that no file waits (`BackupTruthTest`).
5. "Is a run going" for a selection must be `BackupScheduler.runningNow`, which also sees a "Back up now" that runs as a transfer job.
6. `BackupScheduler.needsCharger(auto = false, chargingOnly) == chargingOnly`: the charger rules agree as they are.
