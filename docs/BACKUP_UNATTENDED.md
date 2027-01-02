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

**One thing the two types still share.** WorkManager runs every foreground worker in one service. Its `onTimeout` stops the workers of
the type that ran out, but Android's timeout is for the service: when a scan's `mediaProcessing` hours end, the service loses the
foreground for a backup that runs beside it as well (VERIFIED in WorkManager 2.11.2's `SystemForegroundService`; INFERRED: what Android
then does with the `dataSync` part). So a scan that uses up its hours can demote a running backup to background slices for the rest of
that day. The backup goes on (section 1) and large files wait (section 3a). A "Back up now" as a transfer job is not touched.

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
| 8a | the user did not stop the backup in the last 24 hours (`BackupWatchState.userStopAtMs`) | `waits` |
| 8b | the last slice in the background did not end with nothing copied in the last 6 hours (`noProgressAtMs`, section 3a) | `waits` |
| 14 | the last run did not end in a way that would only repeat, less than 24 hours ago: a full phone, a reason of the bucket that needs the user (key refused, consent, full bucket, ...), or only failures with nothing new since | `waits` |

**A Stop is remembered when it is pressed, not when a run ends** (`BackupStops.user`, called by `BackupScheduler.stop` through
`stopWith`). An ending is saved only by a run that was inside its work, so a Stop on work that only waited left no trace: an automatic
run that Android stopped when the phone was unplugged, the 30 seconds between two slices, a transfer job that had not begun. The next
look then saw an old good ending and started a run in the background, with no notification on most phones. Now the time of the Stop is
written to `files/backup-watch.json` at once and row 8a holds on it; the saved ending is no longer read for a Stop.
`CloudAutoLookTest.aStopOnWorkThatOnlyWaitedIsRememberedAndHoldsTheAutomaticBackupForADay` runs the four cases through the code Stop
runs, on a real file. A Stop in Android's own list of running apps is remembered the same way when the app is told of it (the job's
`onStopJob`, the worker's stop reason); **not** when Android kills the process without a word. A press of "Back up now" ends the hold
(`BackupStops.pressed`, through `BackupScheduler.noteStart`, which the test calls), and so does turning the switch off and on again
(`BackupScheduler.turnedOn`). OK on the "Automatic backup is on" banner does not: it only marks the banner read
(`BackupScheduler.seen`). A Stop that only met a selection's work is the selection's and holds nothing here
(`BackupStops.holdsAutomatic`). While it holds, the page says so: "You stopped the backup, so it does not start by itself for a day. Tap
Back up now, or turn the automatic backup off and on, to start it again." A clock that goes back a little after a Stop does not release
the hold (`BackupStops.holds` is true while the two times are less than the hold apart, either way). Row 12 does not count files that are left to a run with the foreground (section 3a) unless battery use is
Unrestricted.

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
  start a backup when the phone is next put on the charger at home. Each look queues it again, since such work runs once. A look
  that new photos asked for reads the whole library, so at most one is taken in 15 minutes (`CloudAuto.looks`; kept in memory, so a
  new process takes one).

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
charger. Turning the switch off cancels every piece of work the app started by itself, the one that is running too
(`BackupScheduler.cancelAutomatic`, by the tag `photo-backup-automatic` that automatic work, its retries and its continuations carry),
and one that still comes due ends at once (`BackupScheduler.autoStillOn`). Changing "Only while charging" puts automatic work back as
automatic work, not as a press (`restartsAsAuto`). An automatic start does not take down an ending the user has not seen.

**Told once, and at setup.** A phone that had its bucket before this version gets the switch on without having chosen it. At the first
run the app starts by itself there, one notification says so (`BackupAlerts.autoOn`, once ever, `autoToldAtMs`), under an id of its own
(4131) so it never takes the place of a failure nobody has seen. It counts as told **only when a notice can be shown**
(`BackupAlertPoster.canShow`: the permission, the app's notifications and the "Backup status" channel all on); otherwise the Back up page shows a banner with the same
words and an OK, until it is tapped (`BackupTruth.showsAutoOn`). A setup made with this version says it on its last step, when the
switch is on (a bucket set up again keeps the user's off, and then the line is not shown), and a new backup on a charging phone on
Wi-Fi starts at once. A look that new photos asked for and that is skipped for the 15-minute gap writes a line in the log.

**No start storm, no double run** (`CloudAutoRuleTest.noStartStorm`, `CloudAutoLookTest.manyLooksInARowStartOnce` and
`aRunThatIsGoingOrWaitingIsNeverDoubled`): row 13 is kept in `files/backup-watch.json` (`lastAutoStartMs`), row 9 reads WorkManager and
the transfer job, the two work names are started with KEEP, and the worker lets one run in at a time (`BackupRunning.tryEnterHost`).

**How far an automatic run gets.** It starts with the app off screen, where Android 12 and newer refuses a foreground service unless
battery use for the app is Unrestricted (section 5). Refused, it runs as plain work: about ten minutes a slice, then 30 seconds, then the
next slice (section 1), for as long as the phone charges on Wi-Fi. A file too big for one slice would start again from zero in each:
section 3a is the rule that stops that. With Unrestricted it runs in the foreground, up to six hours a day. INFERRED, all of it: Android's documented behaviour, not
seen on the S24.

## 3a. Large files and the background

A cut upload starts again from its first byte (section 7). In ten-minute slices a file that needs longer was sent again in every
slice, for as long as the phone charged: at 20 Mbit/s about 1.5 GB a slice, tens of gigabytes a night, and the file never arrived.

The rule (`BigFiles`, pure; `BigFilesTest` drives it with a fake slice clock through the three calls the run makes, with the review's
probes as tests):

- **In the background every small file goes first, then one big file at a time with nothing beside it**
  (`BackupControl.bigUploadsAllowed`, a new value of the package's control, said as 0 by a run without the foreground;
  `UploadSlots.take(limit, bigLimit)`: under one is "big files alone"). Big is 32 MiB or more, the lanes' own line. The photos are
  sure to fit, so they are copied before anything that can be cut, and a video then has the whole line and the best chance. Three videos side by side shared the line and all missed the cut where each alone gets through: three 700 MB videos
  at 20 Mbit/s were all cut twice before; now they are done in two slices (`threeVideosThatEachFitASliceAloneAllGetThrough...`,
  `ParallelUploadsTest.aHostThatAllowsOneBigUploadGetsOneVideoAtATime...` on the real engine).
- A **cut** is a file the run was stopped in. It **counts** only when all of this holds: Android's time limit ended a slice that had no
  foreground; and for the last 4 minutes before the stop the file was in flight with **no other upload beside it, photos included**
  (`BigFiles.Cut.aloneSeconds`, measured by the run log from the end of the last other file; none at all when another file was stopped
  with it). A video beside three photo lanes has a quarter of the line, and its ten minutes say nothing of what it needs alone: during
  the photo backlog of a first backup such cuts were counted, and every video at or above 700 MB was left out for a week. A Stop, a
  pause, a lost network and the six-hour limit count nothing.
- A file with **2 counted cuts** is left out of runs in the background **for 7 days after its last cut** (`cutAtMs`), then tried again
  like any other. A cut after that starts its count at one.
- With it, **every file at least as large** is left out for the same 7 days (`bigFromBytes`), so the others are not each sent twice to
  find out. **That size is never under 256 MiB** (`BigFiles.MIN_BYTES`): a slow evening cuts small files too, and that says nothing of
  the next night. A file under 256 MiB that was cut twice steps aside alone, for 12 hours (`SMALL_HOLD_MS`), so it does not hold the
  one lane from the files behind it that evening.
- A run **with the foreground takes every file**: a press on any Android version, the transfer job, and an automatic run on a phone
  where battery use is Unrestricted. A file that gets through is no longer counted.
- A slice in the background that **copied nothing and counted no cut** ends the chain: nothing is queued, the stopped work is taken out,
  and the time is saved (`noProgressAtMs`, `SliceEnd.Next.HOLD`). The automatic backup looks again 6 hours later (row 8b); a copy or a
  press ends the hold.
- A **new destination forgets all of it** (`BigFiles.forgotten`, in `CloudStores.keepNewDestination`): what was learnt of the line to
  one bucket is not another's, and since when files wait and when one was last copied start again, so a new bucket does not say
  "N files have waited more than a day" within its first hours.

So one 4 GB video among new photos costs two slices sent in vain, after the photos, and the run ends.

**Known edge.** A file that fits a slice alone can still be counted when it begins late in one (behind the photos, or behind another
video) and is cut after four minutes alone. Its next slice begins with it, so it gets through and the count is dropped; it is left out
only if new photos take the first minutes of that next slice too. It then waits for a press, or seven days.

**What the user is told.** On the page: "N large files need Back up now or Unrestricted battery use. Android stops a backup in the
background after about ten minutes, and a file that takes longer starts again each time." (`BigFiles.line`, counted by `BackupStatus`
from the pending files; shown only while the automatic backup is on and battery use is not Unrestricted, since otherwise every run takes
them), and after a hold "The backup stopped going on by itself: its last turn in the background copied nothing. Tap Back up now."
**And a notice of their own**: new photos are copied every night, so the backup as a whole is never "stale" (section 4) and that notice
would never come for them. The twice-daily look counts the large files that wait (`BackupWatchState.bigSinceMs`, `BackupTruth.bigStale`,
ignoring when anything else was copied) and after 24 hours posts, once a day, under an id of its own (4132, so it never takes the place of a
failure nobody has seen), "N large files are waiting for Back up now" / "They are too big for a backup in the background. Open Back up
photos and tap Back up now." A run that left files out does not take a notice down
(`BackupAlerts.clearsNotice(..., leftOut)`), and it is not "nothing left" for the watch.

Kept in `files/backup-watch.json`: library ids with a count and a time each (at most 500), a size and two times. No names. The Privacy
page and PRIVACY.md list them. **The numbers are guesses** to be set after a night on the S24: 4 minutes, 2 cuts, 7 days, 256 MiB, 12
hours, 6 hours. What a slow line teaches is still wrong for a week for files of 256 MiB and more: a 700 MB video cut twice on a slow
evening waits for a press, or for seven days. INFERRED: the ten minutes; not seen on the S24.

## 4. Telling the truth when nobody is looking

**One channel, one id, never a stream.** Every status notice goes to the channel "Backup status" (`photo_backup_status`, low
importance: it shows and makes no sound, since most of these come at night) under the one id 4130: a new notice replaces the one before it, they never stack. The same kind is posted at most once in 24
hours (`BackupAlerts.mayPost`, kept in `files/backup-watch.json`). A notice is posted only when no screen of the app shows
(`BackupAlerts.tells`): with one up, the page says it. A tap opens Back up photos (`AppLaunch.ROUTE_BACKUP`). A run of the whole library that ends complete
with nothing left takes an older notice down (`BackupAlerts.clearsNotice`). So does a run of the whole library at the first bytes it sends, when the
last notice said under the id is a pause (`PAUSED_*`, `BackupAlerts.pauseEndedBy`): "Backup paused" must not stay beside a backup that copies
for hours. It takes down that one id only, never a notice of an error (a retry can copy a little and crash again, and a run that gives up must not be
silent), of files that failed, waited a day or met Android's limit, and never for a selection or a mobile run. The pause is forgotten as said in the same
step (`BackupAlerts.forgotten`), so the same pause coming back that day is said again. "Sends" is bytes taken for sending, not a part the cloud answered for. Notices carry counts and reasons only, never a name, and a drive's own name is left out.
Tests: `BackupAlertsTest`, `NotificationIdsTest`.

| Kind | When | Title / text |
|---|---|---|
| `TIME_LIMIT` | section 1 | "Backup paused by Android after 6 hours" / "It continues on its own." |
| `FAILED` | a run ends in a way the page shows as a warning or an error: files not copied, or a reason that needs the user. Not for the user's own Stop | the page's own title for that ending (for example "3 files could not be copied", "Your cloud refused the key", "Could not reach the cloud" after the six retries) / "Open Backup to see what to do." |
| `PAUSED_BATTERY_SAVER` | the pacer defers a start or ends a run for battery saver | "Backup paused: battery saver is on" / "It continues when battery saver is off." |
| `PAUSED_LOW_BATTERY` | the same for a low battery, or WorkManager stops the work for it | "Backup paused: the battery is low" / "It continues when the phone is charging." |
| `PAUSED_NO_NETWORK` | WorkManager stops a run because the unmetered network went, with files left | "Backup paused: no Wi-Fi" / "It continues when the phone is on Wi-Fi or another unmetered network." |
| `PAUSED_MEMORY` | the pacer defers or ends a run for memory | "Backup paused: the phone is short of memory" / "It continues on its own." |
| `STALE` | files have waited more than a day and no run copied a file in that day | "N files have waited more than a day for backup" / "Open Backup to see why." No reason is guessed: the first row of the card (battery use) was named before, and it is not known to be the cause |
| `LARGE_WAITING` | large files have waited more than a day for a run with the foreground (section 3a), whatever else was copied | "N large files are waiting for Back up now" / "They are too big for a backup in the background. Open Backup and tap Back up now." |
| `AUTO_ON` | the first run the app starts by itself on a phone set up before this version (section 3), once ever, under its own id 4131 | "Automatic backup is on" / "<app> now backs up to your cloud by itself while the phone charges on Wi-Fi. You can turn this off in Back up photos." |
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

No line shows while a run is going: the card then has only Stop, and three of the lines say "Tap Back up now".

- "N files have waited more than a day." when stale, with no guessed reason;
- "Android's daily limit for long transfers was reached. The backup goes on in short turns. Tap Back up now to run it at full speed."
  for 24 hours after the limit, while files are left. (A press is a transfer job, section 2, so "full speed" is true on Android 14+.)
- the two lines of section 3a (large files; a slice that copied nothing) and the error line of section 6.

## 5. "Keep backups going"

A group on the Back up page, for a bucket (`ui/backup/KeepGoing.kt` pure, `KeepGoingCard.kt` reads the phone each time the page comes
to the front). One line says how many things are in the way; each is a row that opens the system screen where it is changed. **The app
never asks Android for the battery exemption itself** (that needs a permission Play restricts; `KeepGoingTest` fails if
`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` appears anywhere).

| Row | Read from | Words | Opens |
|---|---|---|---|
| Battery saver | `PowerManager.isPowerSaveMode` | "Battery saver is on" / "A backup waits while battery saver is on." | Battery saver settings |
| Mobile data only | `DeviceConditions.connection` | "The phone is on mobile data" / "A backup waits for Wi-Fi." | Wi-Fi settings |
| Not Unrestricted | `PowerManager.isIgnoringBatteryOptimizations` | "Battery use is not Unrestricted" / "Android may stop a long backup in the background, and an automatic backup then runs only in short turns. In the app's settings, open Battery and choose Unrestricted." | the app's settings page |
| Notifications off | `NotificationManagerCompat.areNotificationsEnabled` | "Notifications are off" / "The app cannot tell you when a backup is paused or has failed." | the app's notification settings |

With none the group is not shown at all (docs/CLOUD_BACKUP.md 13.18). (It cannot read Android's standby bucket or a maker's list of sleeping apps, and the card does not repeat the page's own switches.) On a Samsung phone (`Build.MANUFACTURER`) one more line, in words only, since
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
| Back up page, places banner for a bucket | "Without the Photo locations permission, copies do not keep where a photo was taken. Copies made without it have no place, and they are not sent again when you allow it later." Button: "Allow" | 6 |
| Back up page, after an error | "The last backup was stopped by an error. Tap Back up now to try again." | 6 |
| Notification, error | "Backup stopped by an error" / "It tries again on its own." and, after three in a row, "Open Backup to see what to do." | 6 |
| Back up page, large files | "N large files need Back up now or Unrestricted battery use. Android stops a backup in the background after about ten minutes, and a file that takes longer starts again each time." (singular: "1 large file needs ...") | 3a |
| Back up page, after a slice that copied nothing | "The backup stopped going on by itself: its last turn in the background copied nothing. Tap Back up now." | 3a |
| Back up page, after a Stop | "You stopped the backup, so it does not start by itself for a day. Tap Back up now, or turn the automatic backup off and on, to start it again." | 3 |
| Notification, large files | "N large files are waiting for Back up now" (singular: "1 large file is waiting for Back up now") / "They are too big for a backup in the background. Open Backup and tap Back up now." | 3a |
| Notification, a selection that needs the app (id 4133) | "N selected files need the app open to back up" (singular: "1 selected file needs the app open to back up") / "They could not finish in a backup in the background. Open Backup, tap Back up and keep the app open." | 11 |
| Back up page, the selection's card when its work was ended | "N selected items are not backed up yet: a backup in the background could not finish. Tap Back up and keep the app open until it is done." (singular: "1 selected item is ...") Button: "Back up" | 11 |
| Back up page, banner when no notice could say it | "Automatic backup is on: <app> backs up to your cloud by itself while the phone charges on Wi-Fi. The switch "Back up automatically while charging on Wi-Fi" below turns it off." Button: "OK" | 3 |
| PRIVACY.md, the privacy policy, the site's privacy page, the Play declaration | the "When" passages now say that a backup to a bucket starts by itself while charging on an unmetered network, on from setup, with the switch's name | 3 |
| Notification, once, older setups | "Automatic backup is on" / "<app> now backs up to your cloud by itself while the phone charges on Wi-Fi. You can turn this off in Back up photos." | 3 |
| Setup, last step (both forms) | "When this is done, the backup starts by itself whenever the phone is charging on Wi-Fi, the first one too. A switch in Back up photos turns that off." | 3 |
| Switch line, on (longer) | "... It waits while battery saver is on, and after the phone was restarted it waits until you open <app> once." | 3 |
| Keep backups going, none | nothing is shown | 5 |
| Notification channel description (changed) | "When a backup is paused, has failed, or has photos waiting for more than a day." (the channel is made quiet; the words do not promise it, since the user can change it) | 4 |
| Privacy page, `backup-watch.json` (longer) | every field by name: the times it told you, started, was stopped, was cut short, since when files wait, the last copy, failures in a row, and for large files their library numbers, cuts and the size learnt. "Times, counts and numbers only" | 3a |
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
- Section 3a was never seen on a phone: that a background slice is ten minutes on the S24, that the cut files are reported as the rule
  expects, and how many slices a real night takes. The numbers in it are arithmetic.
- A Stop in Android's list of running apps that kills the process without telling the app is not remembered.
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
7. **Large files wait for a press** (section 3a): in the background the photos first and then one big file alone, two cuts, four
   minutes alone on the line, a week, never under 256 MiB, twelve hours for a smaller file, six hours for the hold. All are guesses to
   be set after a night on the S24.
8. **The one-time notice "Automatic backup is on"** for phones set up before this version, and the line on the setup's last step.
9. **The published privacy texts were changed** (PRIVACY.md, docs/play/PRIVACY-POLICY.md, site/privacy.html, the Play declaration in
   docs/play/PERMISSIONS.md, the README's answer to "Does it back up my photos?"): they said a backup to a bucket runs only after a tap.
   **`site/privacy.html` is live text: publish it with the release.**
10. **The Play data-safety answers need the owner's eye again** (`docs/play/DATA-SAFETY.md`, the "user-initiated transfer" reasoning in
    its section on sharing and its row for the cloud backup): a backup to a bucket that the app starts by itself is not a transfer "based
    on a specific user-initiated action". The setup and the switch are the user's; whether that is enough is Google's wording to read.
    Not changed here.
11. **A Stop pressed while only a selection was queued or running** holds the selection (its card), not the automatic backup of the
    library. A Stop that met the library's work, a transfer job, or nothing at all holds the automatic backup for a day as before, and
    the page says so. A Stop from Android's list of running apps follows the same rule by the run it ended.
12. **A selected file that cannot finish in the background waits for the app to be open** (section 11): its work ends after two cuts
    and a notice says so. A queued selection goes before the automatic backup, and waits only for a run over the library that is going. With "Only while charging" on it needs the charger too, as "Back up now" does. Sending a selection as a transfer job on
    Android 14 and newer (no ten-minute slices) is the better answer and is not built.

## 11. "Back up selected" in this runner (the merge, `BackupWorker.kt`)

A run for chosen files (branch `feat/back-up-selected`, docs/BACKUP_SELECTED.md) came from main and met this branch in the runner. **The
merge is done**: the selection's code was written against the old worker and was carried by hand into `BackupRun` behind `BackupHost`
(`BackupHost.selected` is the work's kind, null for a run over everything; the transfer job's host never is one). The list below is what
had to hold; "How it was done" after it says where each point lives now. `SelectedWiringTest` pins the port.

1. `RunGuard.whenBusy(restoreActive, ownFiles)`: pass `ownFiles = true` for a selection. A selection that finds another run going is
   run again, never dropped (`RunGuardTest`).
2. A selection that Android stops for time must go on **as a selection**: `BackupScheduler.continueSoon` builds a whole-library request
   and `host.retire()` cancels the stopped work. A selection needs a continuation name of its own, its request must carry the
   selection's kind, the selections queued behind it must not be cancelled, and `cancelRetries` must cancel that name too.
3. `BackupHost` gets the selection's field; `BackupJobService`'s host answers it as "not a selection" (a job is "Back up now" only).
4. `BackupTruth.afterRun(..., wholePlan = false)` for a selection, so three copied files never say that no file waits (`BackupTruthTest`).
5. "Is a run going" for a selection must be `BackupScheduler.runningNow`, which also sees a "Back up now" that runs as a transfer job.
6. `BackupScheduler.needsCharger(auto = false, chargingOnly) == chargingOnly`: the charger rules agree as they are.

Four more, found in review. Each reads the one value `wholePlan` at the top of `BackupRun.runBackup` (true today): the merge sets it
to "not a selection" and nothing else has to be found.

7. **The last-copied time.** `BackupTruth.afterRun(..., wholePlan = false)` changes nothing at all, not even the time of the copy: a
   selection of three photos a day would otherwise keep the library's stale line and notice away for ever (`BackupTruthTest`).
8. **The status notice.** `BackupTell.ended(app, result, cloud, wholePlan)`: only a run of the whole library that ended with nothing
   left takes a notice down (`BackupAlerts.clearsNotice`, `BackupAlertsTest`). A selection that ended well must not remove the library's.
9. **The error line and count.** `RunGuard.ended` is called only when `wholePlan`: a selection that ended well does not clear "The
   last backup was stopped by an error" or reset the three-in-a-row count.
10. **The ending the automatic rule reads.** A selection saves its ending as the destination's last one. The rule no longer reads a
    Stopped ending at all (a Stop has its own time, section 3), so a stopped selection holds nothing through the ending. Two things
    remain and are meant: a **Stop the user presses** during a selection is a Stop (row 8a, a day, ended by any press), and a selection
    that ends on a reason of the bucket (key refused, full) holds the automatic backup like any run, since that reason is the bucket's.
    An all-failed selection holds only if the library has nothing else waiting (`pending <= failed`).

**It is a port, not a switch.** `git merge-tree` of this branch and the selection's shows 14 hunks in `BackupWorker.kt`. The selection
was written against the old worker (`Result.retry()`, `inputData`, `runAttemptCount`, `goForeground`); here the run lives in `BackupRun`
behind `BackupHost`. Its code has to be carried into `BackupRun`/`BackupHost` by hand, and `wholePlan` then covers points 7 to 10 only.
Five more things that would build and be wrong:

11. **The HOLD path.** A background slice of a selection that copied nothing must not end in `host.retire()` and DONE: that breaks the
    selection's rule of never leaving a set without work, and its `noProgressAtMs` would hold the library's automatic backup for 6 hours.
    For a selection `SliceEnd.afterStop` must be called with `background = false` (or its HOLD mapped to its own continuation), and
    `noProgressAtMs` written only when `wholePlan`.
12. **The big-file rule must not drop a selection's file in silence.** `BigFiles.forRun` would leave out a large file the user chose by
    hand, and the selection's own ending would then judge a file the engine never got. (Skipping the rule for a selection, as the merge
    first did, was worse: see "A selection in the background" below.)
13. **Two counts of a library that does not answer**: the selection's (`libraryMisses`, `runAttemptCount`) and `RunGuard.libraryFailed`
    in `BackupWatchState`. One must go: `RunGuard`'s, with the selection reading it, since `runAttemptCount` counts slices (G10).
14. **Two `request()` versions.** The selection's has `anyNetwork` for a selection the user allowed on mobile data; this branch's has
    `needsCharger` and the `photo-backup-automatic` tag. The merged one needs all of it, and `cancelAutomatic` must never cancel a
    selection (it carries no such tag: keep it so).
15. **A Stop pressed during a selection** writes `userStopAtMs` like any Stop (point 10). If the selection has a Stop of its own that
    cancels only the selection, that one must not go through `BackupScheduler.stop`.

**How it was done.**

- One value: `val wholePlan = picked == null` in `runBackup`. It guards the watch's last-copied time, the status notice, the error
  count, the waiting retry of the folders' run, the daily limit's line and the fresh continuation (points 4, 7 to 10).
- Busy: `RunGuard.whenBusy(restoreActive, ownFiles = host.keepsAsking || host.selected != null)` (point 1). The selection's own
  `whenARunIsGoing` is gone.
- A slice Android ended for its time (point 2): a selection's work is **run again by WorkManager** (`RunNext.AGAIN`, its linear
  back-off of 30 s times the start count), not replaced by a fresh request, which would be a run over the folders. So a long selection
  in the background waits longer between slices than the library's run does. It keeps its place and the selections queued behind it.
- One count of a library that does not answer: `RunGuard.libraryFailed`, for both kinds (point 13). `SelectedWork.libraryMisses` is gone.
- One `request()`: `needsCharger`, the automatic tag, `anyNetwork` and the selection's tag and kind together (point 14). After the
  rules change, the folders' run is put back as automatic only by its own work's tags, never by a selection's.
- Stop (point 15): `BackupScheduler.stop` remembers the Stop and marks the set stopped. A stop from Android's list of running apps
  during a selection does both too.
- "Is a run going" (point 5): the card reads `BackupWorkState`, which already counts a transfer job as a run.
- A slice of the library's run that finds a **selection's** run going is run again (`RunGuard.whenBusy(..., behindSelection)`), not
  dropped: the automatic chain would otherwise wait for the next look.

**A selection in the background** (points 11 and 12). A selection's work is plain WorkManager work, never the transfer job, and it has
the charger rule of "Back up now". So it often starts later with the app off screen: a tap while unplugged, "Wait for Wi-Fi", a turn
behind a running backup, a pause that ends in a re-run, a network that went and came back. It then has no foreground and Android ends
it every ten minutes. With the large-file rule skipped, a 2 GB video was sent again in every slice for days (about 40 GB the first
night), and its waiting work kept the automatic backup of the library from starting. Now (`SelectedPark`, `SelectedParkTest` with a
fake slice clock):

- The run counts cuts for a selection as for every run, and sends its big files alone, after the small ones.
- A file with two counted cuts is not handed to the engine by a run in the background (`SelectedRun.notGiven`: it stays waiting in the
  set, it has not failed). When nothing of the set may be taken, or a slice copied nothing and counted no cut, or the run went through
  what it took and files were left out, **the work ends**: nothing is queued again, the kind of work is marked in
  `BackupWatchState.selectedParked`, and a notice of its own says "N selected files need the app open to back up" / "They could not
  finish in a backup in the background. Open Backup, tap Back up and keep the app open." The card says "N selected items are
  not backed up yet: a backup in the background could not finish. Tap Back up and keep the app open until it is done." The words name
  no cause: it can be a file too big for ten minutes, a line that stalled, or a slice that only met files the bucket had. A 2 GB video
  costs two slices (3 GB at 20 Mbit/s), once.
- Opening the app queues the set again (`SelectedQueue.onAppOpened`, as for any set without work), and so does Back up on the card. A
  run that gets the foreground takes every file. One that starts in the background again ends at once: that is decided **before the
  bucket is asked anything** (the foreground is asked for first, and without it no cloud session is opened).
- **The mark is kept per kind of work** (the requests that wait for Wi-Fi, those that may use mobile data) and goes, with the notice
  once no kind is marked, when that kind runs with the foreground, finishes or has nothing waiting, on Stop, and on "Remove from list"
  (`SelectedPark.clear`). A clear of one kind also drops the mark of any kind that has nothing waiting any more: the work of the
  Wi-Fi requests takes every request's files, so it can be marked for a file that the mobile-data work copies later. So a later, unrelated selection's card does not say it.
- It never writes the library's hold (`noProgressAtMs`).
- **Who goes first.** A selection's work that is queued or blocked keeps the automatic backup of the library from starting
  (`BackupScheduler.activeNow` counts it, as before this branch): between two slices a selection is only queued, and an automatic
  start in that gap would take the one run at a time and leave the user's own request behind the whole library. A parked selection has
  no work, so it holds nothing. The other way round, a selection **yields only to a run over the library that is going**: its work is
  run again while that run goes, and when the run leaves, the selection's work is queued afresh (`BackupScheduler.nudgeSelection`,
  `waitsOutBackOff`), so it goes next and at once instead of at the end of a back-off that grew with every wait. How long that wait
  can be: a run over the library with the foreground goes for up to six hours a day as work (battery use Unrestricted), and **on
  Android 14 and newer a "Back up now" to a bucket is a transfer job** (`BackupJobs.usesJob`), which has no six-hour day: the selection
  waits for that whole job, hours or days on a first backup. The nudge fires when it ends.
- **Two races that are left, neither with data at risk.** (a) The nudge reads the selection's work and then replaces it; the two are
  not one step. In the few milliseconds between, WorkManager can start that work, and the replace then cancels a run that has just
  begun: it ends as "Stopped" though nobody stopped it, the file in flight starts again, and the fresh work runs. (b) Stop is done off
  the main thread: "Back up" on the selection's card tapped within milliseconds of Stop can be overtaken by that Stop and lose its
  start, and needs a second tap.
- A Stop in Android's list of running apps is not asked for again: the stopped work is taken out (`SliceEnd.afterStop` gives DONE for
  it, for every kind of run), and work that still comes for a set the user stopped does nothing (`SelectedRun.stopped`) until Back up
  on its card.
- `SelectedBackups.await` does not return for such a request until a run with the app open has taken it. "Move to cloud" must bound
  its wait, as the function's own note says.

**A limit that stays.** Only Android's time limit counts a cut. A slice that Android ends for another reason (the app's standby
bucket or quota, Doze, the network or the charger going) is run again by WorkManager, and a big file in flight starts again from its
first byte each time. Nothing bounds that but WorkManager's back-off: 30 seconds times the start count, so about 5 minutes after ten
such stops and at most 5 hours. On a line of 20 Mbit/s a 1 GB video (400 seconds alone) is sent again in full at each stop that comes
before it ends. Counting such a stop as a cut would leave a file out for a week because the Wi-Fi dropped twice, so it is not done;
resumable uploads (section 7) are the answer.

**Left as it is, for the owner.** "Back up" on a selection does **not** end the day's hold of a Stop for the automatic backup:
choosing three photos is not asking for the whole library again. "Back up now" still does. The rest is in section 10 (points 11, 12).

## 12. Tests that only read the source

Plain JUnit cannot run a worker, a job or a Compose page (no Robolectric here), so some tests assert that a line of source is there.
They catch a removed call; they do not prove the call does what it says. Listed so nobody takes them for more:

| Test class | Source-reading tests | What stands behind them instead |
|---|---|---|
| `CloudAutoWorkTest` | the work is put in place at every start; one switch and what it cancels; the setup words are shown; the charger-rule restart | `CloudAutoLookTest` runs the look itself; `restartsAsAuto`, `looks`, `wanted`, `constraints` are called directly |
| `BackupJobsTest` | the manifest declares the service; the job host's `keepsAsking`; the routing lines | `route`, `merge`, `reschedulesAfterStop`, `cancelled` are called directly; the stop reasons are now compared with `JobParameters`' own constants, name by name |
| `RunGuardTest` | the run asks who holds the flag and catches what gets out; the library's tries are its own count; the two log lines | every rule of `RunGuard` is called directly |
| `SliceEndTest` | the fresh request's wiring | the table of `afterStop` |
| `BigFilesTest` | `theRunTakesTheSameThreeSteps` | the simulation calls the same three functions; the run log's hand-over is called directly |
| `CloudAutoLookTest` | `stopStartAndTheSystemsOwnStopAllGoThroughTheSameMemory` | the Stop itself runs through `BackupScheduler.stopWith` on a real file |
| `KeepGoingTest` | no battery-exemption request anywhere; the card's wiring | the list and words are called directly |
| `ForegroundTypesTest` | which worker names which type | `ForegroundTypes.media` is called directly |
| `BackupPageTextTest`, `BackupStatusTest`, `BackupAlertsTest` | the banners' wiring, `partial` on the overview, the channel's importance, the one-time notice's two call sites | the words and rules are called directly |

Named one by one, the tests of this branch that read source and nothing else: `SelectedParkTest.theRunEndsTheWorkSaysSoAndNeverHoldsTheAutomaticBackup`
(where the run parks a selection; the rule and the slices are run in the same class), `aSetThatCouldOnlyParkAgainIsDecidedBeforeTheBucketIsAskedAnything`,
`stopIsTakenOffTheMainThreadByEveryCaller`, the call sites of `nudgeSelection`, `selectionRunning` and `activeSelected` (their rules
are pure and run: `waitsOutBackOff`, `selectionRuns`, `activeSelected`), `BigFilesTest.theRunTakesTheSameThreeSteps` (except its
last lines, which call the run log), `CloudAutoLookTest.stopStartAndTheSystemsOwnStopAllGoThroughTheSameMemory` (the job's `onStopJob`
and the worker's stop reason are covered by nothing else), `CloudAutoWorkTest`'s wiring tests, `BackupAlertsTest` (where the one-time
notice is posted, `canShow`, the channel's importance, the notice id at the call site), `BackupJobsTest` (`keepsAsking`),
`BackupSchedulerTest` (what Stop cancels), `RunGuardTest` (`whenBusy` at the call site, `wholePlan`), `BackupPageTextTest` (the
banners), `PrivacyStoredTextTest` reads documents, which is its purpose. "A press ends the hold" is no longer one of them:
`CloudAutoLookTest.aPressEndsTheHoldOfAStopAndAStartOfTheAppsOwnDoesNot` runs `BackupScheduler.noteStart` on a real file.

None of the wiring was seen running on a phone (section 9).

## 13. New items on mobile data (`MobileData.kt`, `CloudMobile.kt`, `MobileRun.kt`)

What it is for the user: docs/CLOUD_BACKUP.md 13.17. Here: the work, and why the Wi-Fi backup of section 3 is as it was.

**The Wi-Fi backup's pieces are not touched.** `CloudAuto.constraints()` and `BackupScheduler.constraints(...)` take no new argument and
are built as before: the two looks still wait for the charger, an unmetered network and a battery that is not low, and the run they start
still waits for both. Nothing the user allows for mobile data loosens them (`MobileWiringTest`).

**Pieces of its own**, in place only while both switches are on and a bucket is the destination (`MobileData.wanted`, `CloudAuto.ensureMobile`):

| Work | Name | Waits for |
|---|---|---|
| look, every six hours | `photo-backup-mobile-every` | a network that is not roaming, a battery that is not low |
| look, soon after new photos | `photo-backup-mobile-new` | the same, and MediaStore's content trigger with the same quiet time |
| the run | `photo-backup-mobile` (tags: backup, automatic, mobile) | a network that is not roaming, a battery that is not low |

**The look** (`CloudMobileLook`) asks the link first and reads nothing for a link it cannot use: on Wi-Fi it does nothing at all, whatever
the charger says (`on_wifi`); then `data_saver`, `no_network`, `roaming`. Then what holds the Wi-Fi backup (`BackupAutoRule.cloudStart`
with the charger and the network taken as given: a run going or waiting, a restore, a Stop of the user's, battery saver, memory, a Vault
import, the last ending), with a gap of its own (`lastMobileStartMs`) so that neither backup's start delays the other's. Then the library
and the ledger: `nothing_new` when no new item waits, `limit` when none fits what is left of the day.

**The run** is ordinary backup work with `mobile` set. It decides again from the link it finds when it starts (`MobileRun.mayStart`): on
Wi-Fi, roaming, under Data Saver or with a switch off it ends having done nothing. A run that began on Wi-Fi is never turned into a mobile
run, and a mobile run that finds Wi-Fi asks for one more look of the Wi-Fi backup (`photo-backup-auto-after-mobile`, with that look's own
constraints, the charger included) and leaves. It takes only its plan (`MobileRun.taken`), counts what it sends, and says nothing of the
library: no "nothing left", no cut counted for `BigFiles`, no hold after a slice that copied nothing (the limit a day bounds what is sent
again). A mobile run that must wait (battery saver, heat, memory) ends instead of waiting in the queue; the next look starts another. Its
retry after a bucket that could not be reached is a mobile run again.

**One run at a time** is still the worker's flag (`BackupRunning.tryEnterHost`): the start that finds a run going ends at once.

**The page.** The status card's line for queued work says "Waiting for mobile data or Wi-Fi, not roaming" when only the mobile run waits.
Under the card one line says what new items wait for: that mobile data is allowed, "Today's limit for mobile data is used", "Waiting for
Wi-Fi: 3 items are bigger than what is left of today's limit", "Data Saver is on", "The phone is roaming" (`MobileText.line`).
"Keep backups going" says "New items go on mobile data, up to the limit a day. Everything else waits for Wi-Fi." in the place of its mobile-data row.

**The notice.** `MOBILE_LIMIT`, id 4135, "3 new items wait for Wi-Fi": when new items wait only because of the limit, at most once a day
(`BackupAlerts.mayPost`), only when no screen of the app shows, taken down by a run of the library that left nothing.

**Not verified on a phone:** none of it. Whether a content-triggered job with a network constraint runs promptly on mobile data in Doze,
what `activeNetwork` reads under Data Saver on each Android version, and how often a ten-minute background slice finishes a video on a
slow link (a cut upload starts again and its bytes count against the day) were not seen.
