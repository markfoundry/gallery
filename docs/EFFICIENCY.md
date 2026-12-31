# Efficiency: a good citizen on the phone

Written 25 Dec 2026 (branch `feat/efficiency`). Owner request: "make the app efficient and not crash other apps or
overload the system hardware", after a scan on the S24 showed about one core of CPU, 520 MB RSS (PSS 494 MB: Java 38,
native 120, graphics 186, code 28, swap 84), a GC thread at 22%, 1.7 GB of RAM left and swap 93% full while Android was
killing other apps.

**Status:** measured on the emulator only (section 7). Every number below is UNVERIFIED on the phone until the owner runs it
there (section 5 lists what to look at). The budgets (0.4, 0.6 and 0.8 core, the 20% battery line, the memory and swap lines,
the thermal headroom lines, 45 s idle close) are first guesses, not tuned values. Revised after the review of `1596085`
(section 9 says what changed and why).

## 1. What a scan is allowed to do now

| Rule | Where | What it does |
|---|---|---|
| One heavy scan at a time | `perf/ScanGate.kt`, `perf/ScanRunner.kt` | Smart search, People, Live Text and Cleanup queue behind one gate. A "Scan now" jumps the queue and asks a running automatic or screen scan to stop at its next photo (it resumes from its checkpoint afterwards). It never pushes out another "Scan now". `ScanRunner` is the one place that takes the gate, the extra lock Smart search needs, the pacer and the status line and gives them all back, whatever happens (cancel while waiting, throw, end). **Places and Backup are not behind the gate**: they are input and output bound and long, so they are only paced (Places on its own thread, `place-index`, like an automatic pass; Backup as automatic for an automatic start and manual for "Back up now", both unattended: a pause ends the run at a file boundary and WorkManager runs it again; a bucket's uploads at once end at a pause for heat or memory and finish at one for the battery, docs/CLOUD_BACKUP.md 13.11; Backup is **light** for memory: swap alone never pauses it, below), and neither waits for a scan nor pushes one out. |
| CPU budget | `perf/DutyCycle.kt`, `perf/ScanPacer.kt` | After each photo the scan sleeps so its CPU (all threads of the process, ONNX's pool and the garbage collector included) averages at most 0.4 core for an automatic pass (Smart search, People, Live Text, Places, Backup), 0.6 for a screen the user opened (Cleanup), 0.8 for a "Scan now". Debts under 25 ms are carried, so fast photos run in slices; **a sleep is at most 4 s and a larger debt is dropped, so the budget is approximate**: a heavy unit (a very large People photo, the merge pass, a compaction, a model reopen) can use more than its share once. The 40% figure is an average over a pass, not a ceiling at every instant. **The figures count this process only.** That is the whole cost of Smart search, People and Live Text (ONNX runs inside the app), but **not of Backup**: most of a backup's CPU is in other processes (MediaProvider, the FUSE daemon, the drive's storage provider), which `Process.getElapsedCpuTime` cannot see, so the "0.4 core for Backup" is the budget of the app's own share and the real cost on the phone is higher (the same caveat as ML Kit below; measure it with those pids). |
| Background priority | `perf/ScanThreads.kt` | Scans run on one thread at `THREAD_PRIORITY_BACKGROUND`. ONNX Runtime creates its pool from that thread, so the pool inherits it. |
| Pause and slow | `perf/ScanBudget.kt` | See the table below. |
| ONNX sessions | `perf/OrtTuning.kt` | 2 intra-op threads and 1 inter-op thread in sequential mode for a scan (4 for a search the user typed), no spinning, no memory-pattern planner, no CPU arena. |
| Models let go of | `perf/LazySession.kt` | An automatic pass that has to pause does not wait at all: it ends, and its models close with it. A pass that waits in the process (Scan now, a screen) closes its ONNX sessions at the first pause check after 45 s of pause, and at once on low memory, but **never within 60 s of opening them** (a phone hovering at its memory line would otherwise close and reopen about 100 MB of model every few seconds), and opens them again when the pass goes on. The pause checks are 5, 10, 20, 40 and 60 s apart, so "45 s" is in practice the check at about **75 s** of pause (0, 5, 15, 35, 75 s). A model that cannot be opened again after such a close stops the pass (it is tried again by the next one); only a model that never opened is reported as failed. The text model closes 45 s after the last search and on a memory trim. |
| Buffers reused | `perf/SizedPool.kt` | Decoded photo pixels (People 7.7 MB at 1600 px, Smart search 0.3 to 4 MB), YuNet's input floats, CLIP's input floats and an ONNX input buffer are reused instead of becoming garbage. The pools are one per process and are emptied on a memory trim or when the app leaves the screen (`Perf.memory.onShortage`). |
| Thumbnail cache | `GalleryApp.kt`, `ui/viewer/ZoomableImage.kt` | Coil's memory cache is 18% of the app's memory class (it was 25%, then 12%) and is emptied, not halved, on a trim of RUNNING_LOW or worse. The viewer's screen-sized photos are **not** kept in it (see section 3), so paging through photos never pushes the grid's thumbnails out. |
| Memory trims | `perf/MemoryPolicy.kt`, `perf/MemoryGuard.kt` | Android 14 and later send only UI_HIDDEN and BACKGROUND: they say "the user left", not "memory is short". They release caches (pools, models, text session) but are never counted as pressure. Pressure comes from `ActivityManager.getMemoryInfo` and `/proc/meminfo`, and from RUNNING_MODERATE / LOW / CRITICAL where an older Android still sends them. |
| Deferral | `perf/ScanPacer.kt`, `ml/WorkerPass.kt` | An unattended (automatic) pass that the budget says to pause saves its checkpoint, shows "Paused: ...", ends and returns `Result.retry()`; WorkManager runs it again after a short linear back-off (2 min, then 4, 6 ...). The two daily passes need an idle phone and WorkManager refuses a back-off on such work (it throws when the request is built: the first release build of this change crashed at start on the emulator, `WorkBackoffGuardTest` now guards it), so a stopped daily pass ends normally and starts a one-time catch-up pass (`people-scan-catchup`, `smart-scan-catchup`) that carries the back-off. Nothing sleeps inside a running WorkManager job: a sleeping job counts as running work (Android reaps the user's cached apps before it, and it holds a wake lock). A pass the user is waiting for (Scan now, a screen) waits in the process, in 1 s slices. |

`ScanBudget.decide(state, job)` (pure, one function, tested):

| Phone | Automatic pass | Screen the user opened | "Scan now" |
|---|---|---|---|
| Thermal SEVERE or worse | pause | pause | pause |
| Thermal MODERATE | pause, but **slow** when charging and `getThermalHeadroom` (10 s forecast) is under 0.85 | pause | pause |
| Thermal LIGHT, or headroom of 0.9 or more | slow (half budget) | slow | slow |
| Low memory: the system's flag, available memory under the line (the larger of twice the kill threshold and a tenth of the RAM), swap over 90% with available memory under twice the line (not for Backup), a trim of RUNNING_LOW or worse | pause | pause | pause |
| Memory squeezed: available under twice the line, swap over 85% with available under three times the line (not for Backup), trim RUNNING_MODERATE | slow | slow | slow |
| Battery saver on | pause | runs | runs |
| Unplugged and under 20% | pause | runs | runs |
| Unplugged, "Only while charging" on | pause | runs | runs |
| App on screen with a finger on it (last 2.5 s) | trickle (0.1 core) | trickle | trickle |

Swap alone never signals anything: a phone with swap 93% full and 3 GB free is fine, and one with 1.7 GB free is not (the
S24 case). Once low memory has been declared, the scan goes on only when available memory is 1.5 times the line for two
samples in a row (`MemoryJudge`), so a phone hovering at the line does not flip between running and paused. While swap is
over 90% that recovery line is doubled (3 times the line), so a scan that paused with swap full waits for a lot of room.

**Backup is light** (`ScanJob.light`, set once in `BackupPass.job`; `MemoryRule.LIGHT`): an upload holds about 10 MiB, so swap says
nothing about it. A Samsung with RAM Plus sits at 90 to 99% swap all day, and with 1.5 GB free the scan rule above paused the
backup for hours (the S24's log: `pause: why=memory ... availMb=1482 thresholdMb=390 lineMb=780 swapUsedPct=94 systemLow=no`, and the
same numbers deferring every start). For Backup only the system's own signals stop it: its flag, available memory under the line,
a trim of RUNNING_LOW or worse; the swap clauses are left out of both rows above, and the doubled recovery line is gone (it goes on
at 1.5 times the line twice in a row, whatever the swap). Swap that would have paused a scan (over 90% with available under
twice the line, `MemoryPolicy.swapSqueezed`: 1,560 MB on the S24, whose line is 780 MB) only narrows the uploads to one at a time
(`PacerPause.uploadsAllowed`, asked before each file starts through `BackupControl.uploadsAllowed`). The scan rule's wider band (over 85%
with under three times the line) narrowed them too until 30 Dec. That day's log on the S24: swap at 90 to 99% from 01:38 to 20:53; in the
evening's run it moved around the 85% line (83 to 89% with 1.5 to 2.0 GB available where the limit flipped between 3 and 1, and 96% with
1,307 MB at 23:41); the limit was 1 for about 80% of that run by its limit lines (120 of 150 minutes; 70% of its heartbeats); one upload
made 1.35 MB/s by the heartbeats' byte counts against 2.0 to 2.2 MB/s for two or three; nothing was stopped or killed for memory. Between
85 and 90% swap, and at any swap with two lines or more available, the uploads now keep the usual count. A reading like 96% with 1,307 MB
still narrows them: that is under two lines, where swap pauses a scan. The narrowing is made at once and lifted only where the pacer was asked: at the end of
the next file that finished with the pacer saying to go on, so a lifted limit starts a file only after a pause check (heat, battery, memory), except a twin's give-back (a file that waited for the twin with its hash frees its slot with no file end and no check). The approval at the start of a run is the deferral check taken before the library was read, not a check at the moment of the first start.
A memory that cannot be read (an exception, or `/proc/meminfo` unreadable) keeps the narrowing it had. A real shortage is acted on at the next look of
the run (about a second, `BackupControl.urgentPause`, `PacerPause.memoryShort`), not at the next file's end: no file starts and the uploads in flight end. The scanners (Smart search,
People, Live Text, Cleanup, Places, Free up space) keep the rule in the table. Two judges run, one per rule, each fed every
reading (`MemoryJudges`, so each keeps its own latch), and `DeviceState.withMemory` sets the three fields from one reading.

A scan that waits in the process looks at the phone again after 5 s, then 10, 20, 40 and every 60 s (`Backoff`), in 1 s
slices that also look for a stop; the time spent paused is not counted as work, and not in "time left". The step is saved in
`no_backup/perf/scan-state.json` so a restart continues it, and the file is deleted as soon as the scan runs again (paused,
slowed or not). An automatic pass does not wait: it ends at once (above) and the next run looks at the phone again. Settings shows one line under the scan: "Paused: phone is
warm", "Paused: low memory", "Paused: battery saver is on", "Paused: battery is low", "Paused: waiting for the charger",
"Slowed: ...", "Waiting: Smart search is scanning" (Smart search page, Index row; Live Text page, Text index row; People banner; the Backup card while a run is going or queued).

## 2. For the integrator: putting a new scan behind the gate

The livetext, cutout, statsblur and usbbackup builders add background work at the same time. After merge, each of them
needs the same few lines. Nothing here is Android-specific except `Perf`.

```kotlin
val job = ScanJob("Live Text", JobPriority.AUTOMATIC /* MANUAL for "Scan now", USER for a screen the user opened */,
    onlyWhileCharging = settings.liveTextCharging)          // the feature's own switch, if it has one

// In a worker or a coroutine on any thread EXCEPT ScanThreads.dispatcher (it throws there: a wait would block the scan).
val outcome = Perf.gated(job, busy = { STOPPED }) { run ->   // one scan at a time; everything is given back, whatever happens
    withContext(ScanThreads.dispatcher) {                    // background priority, and ONNX's pool inherits it
        val stop = { isStopped || run.shouldYield() }        // yield to a "Scan now"
        val pacing = run.pacing(stop)                        // sleeps, pauses, reports the status line
        if (!pacing.mayStart()) return@withContext STOPPED   // a hot or low phone: do not even open the model
        for (photo in todo) {
            work(photo)
            if (!pacing.between { reason, pausedMs ->        // false = stop (save the checkpoint first)
                    if (reason == Reason.LOW_MEMORY || pausedMs >= 45_000) session.closeIfIdle(0)
                }) return@withContext STOPPED
        }
        DONE
    }
}
return if (outcome == STOPPED) Result.retry() else Result.success()
```

- **Deferral.** For an automatic job `between` returns false at once when the phone says pause (`pacing.deferredFor` says why).
  Save your checkpoint, return, and let the worker answer `Result.retry()`; WorkManager's back-off for scan work is linear
  2 min (`setBackoffCriteria(LINEAR, 2, MINUTES)` on the request). **Not on a request that needs an idle phone** (a daily
  pass): WorkManager throws when it is built. Answer `WorkerPass.retrySoon(periodic = true)` there: end normally and start a
  one-time catch-up request. Never sleep in a worker to "wait out" a pause.
- **Threads.** Never call `Perf.gated` (or the gate) on `ScanThreads.dispatcher`; never call `between()` on the main thread
  (both throw). A screen the user opened (Cleanup) takes the gate from a normal coroutine and runs the scan on the scan thread.
- **Names.** `ScanJob.name` keys the status line and its saved state, so it must be unique per scan ("Smart search", "People",
  "Cleanup", "Places", "Live Text", "Backup"; a unit test lists them). A second scan with a name already in use would wipe the other's line.
- **Extra locks** (Smart search's `scanLock`): pass them as `enter`/`leave` to `Perf.gated`, never take them yourself after
  acquiring: the gate is already held there and a cancel at that point must give it back. `SmartPassControl` is the example.
- **Scans that are not CPU bound.** Gate only what competes for the CPU and the model memory. **Places** (EXIF reads) and
  **Backup** (a long copy to a drive) are input and output bound and long: pace them (`Perf.paced(job, shouldStop) { pacing -> ... }`,
  which obeys the battery, heat and memory rules and shows the line) and do **not** put them behind the gate, or they
  would block (or be blocked by) a scan for hours. A network download (`modeldl`) is likewise not gated. Backup's pacer sees only the
  app's own CPU (the copy itself runs in MediaProvider, the FUSE daemon and the drive's provider), so its sleeps keep the app's share
  low but cannot bound the phone's real cost.
- **ML Kit through Play Services** (anything that calls Google's on-device models) runs in **another process**: the app's CPU
  budget (`Process.getElapsedCpuTime`) cannot see it. Pace the requests (one image at a time, `between()` after each) and expect
  the real cost to be higher than the budget says; measure it with the other process's pid. **Live Text is not that case**: it
  runs PP-OCRv4 on ONNX Runtime inside this process, so the budget sees all of its CPU.
- ONNX: `OrtTuning.configure(opts, OrtTuning.BACKGROUND_THREADS)` for a scan, `FOREGROUND_THREADS` for a request the user
  waits for. Open the session on the scan thread.
- Hold the session in a `LazySession(idleMs = 45_000, now, minOpenMs = 60_000) { open() }` and use it with `session.use { ... }`.
  A reopen that fails after a pause should end the pass as STOPPED (tried again next time), not as a broken model.
- Reuse big arrays with `SizedPool` (exact sizes), as a per-process pool in a companion, and register it once with
  `Perf.onShortage(pool::clear)`. Do not register per scan: registrations are kept.
- A scan loop that cannot return a value (a suspend function that returns a report) throws `ScanYielded` when
  `pacing.between` says stop, after saving its checkpoint; `CleanupPass.untilDone` shows the pattern: take the gate again and carry on.
- A new stored file goes in `settings/PrivacyReport.kt` and `PRIVACY.md` as always.

Wiring already done: `SmartRuntime.runScan` (through `SmartPassControl`), `ScanWorker` (People, through `WorkerPass`),
`CleanupEngine.start` (through `CleanupPass`), `PlaceIndex.pass` (through `PlacePass`, paced, no gate),
`LiveTextRuntime.runScan` + `LiveTextScanWorker` (Live Text, through `TextPass`, which reuses `SmartPassControl`'s lock and
flags: gated and paced, job "Live Text", models in a `LazySession` in `OcrService` (closed from a background thread on a memory
trim, counted so a failed reopen after a close is a STOP), the detector's input floats and the decoded pixels pooled, a stopped
one-time pass retries with the 2 min linear back-off and the daily one starts `LiveTextScheduler.catchUp`; the Vault-import hold
stops a pass that is running or waiting in the pacer, and a pass that finds an import open at its start takes no gate, goes to no
foreground and is not retried ("Finish adding to the Vault first" on the page); a second automatic pass skips at once, before it
takes the gate, and one that arrives during a long "Scan now" ends as done: photos added meanwhile wait for the next pass
(accepted); a gate that could not be had says whom the pass waits for (not itself) until the retry; the pacer is not asked after
the last photo),
`BackupWorker` (through `BackupPass` and `BackupControl.between`, paced, no gate, job "Backup": an automatic start asks
`BackupPass.deferred` before it reads or shows anything and ends at once on a phone to be left alone, "Back up now" too (it is
unattended, so the battery rules apply to it and a pause ends the run and retries instead of waiting in the process), the stop
ends the run at a file boundary as Stopped, the Vault-import hold is part of the pacer's stop test, no pacer call after the last
file, turning "Back up when I open the app" off cancels a waiting automatic run; the card says what to change for a battery-saver
or low-battery pause, and a card opened after a restart shows the pause the phone's state gives now). Each of those pieces is a pure class with unit tests for
the lease, the status line and the order of events; copy that split.

Not a pass: the lift on a photo (`ml/cutout/CutoutModelSession`, docs/CUTOUT.md) runs for a press the person is waiting for, so it takes no gate and no pacer. It holds the cut-out model in a `LazySession` for 60 s after its last use (so the next press and the Cut out screen do not load it again; it closes by itself, and at once on low memory through the one `Perf.onShortage` registration made in its `init`), keeps the last 3 photos' answers in memory for the viewer's life (`SubjectCache`, freed when the viewer closes, and for a photo that is covered, trashed, moved or changed), keeps the pictures of the last lift (one entry, `LiftFlow`: a repeat of the same subject only draws them; freed with the viewer, on a cover, a trash, a move, a rotate and on a memory warning), and starts its first model pass when the finger has been down for half the long-press time, still, with the pager at rest (dropped if the finger moves or lifts, or the lift is dismissed; a run of the model itself cannot be interrupted, so a dropped pass ends when its run does and its answer is thrown away). A covered page never reaches the decoder or the model, and nothing the model found is kept before the cover check that follows it.

## 3. What was found (and what each fix is worth)

Emulator numbers, before (main `e6763b9`) and after, same library of 6,000 photos, release build; the full table is in section 7.

| Finding | Cause | Fix | Worth |
|---|---|---|---|
| A Smart search pass used 2.5 of the emulator's 4 cores | 4 ONNX threads at normal priority on `Dispatchers.Default`, nothing slowing the loop, and ONNX's pool threads spin-wait between photos | One thread at background priority, 2 ONNX threads without spinning, duty cycle | 254% to 39% of one core; 101 ms of CPU per photo became 36 ms (2.8 times less), so the same library costs about a third of the CPU even though the pass takes 2.3 times longer (25.1 to 10.9 photos a second) |
| People's garbage collector ran at 34% of a core (S24: 22%) | Every photo made a 7.7 MB pixel array (1600 px), three planar float arrays for YuNet and a copy of every input tensor | `SizedPool` for pixels, pooled planar arrays, one direct buffer per ONNX input | GC thread 34% to 6%; People 169% to 74% of a core |
| Native memory 208 MB (Smart search) and 95 MB (People) | ONNX's CPU arena and memory-pattern planner keep the temporaries of the biggest run for the life of the session | Both off (`OrtTuning`), session closed after a pause of 45 s or more (at the first check past it, about 75 s) | 208 to 127 MB (Smart search), 95 to 57-60 MB (People); PSS 297 to 204-219 and 186-200 to 144-155 MB. The share of arena, threads and buffers was not measured one by one |
| Scrolling while a pass runs was the worst case | The pass took every core the grid needed | Background priority, and a pass trickles (0.1 core) while a finger is on the app | p99 frame 550 ms to 150 ms during a pass (idle reference in the same session: 250 and 133); the pass does 0.6 photos a second during the fling instead of 7.7 |
| Two heavy scans could run together | Smart search, People, Cleanup and Places each had their own start | `ScanGate`: one at a time, "Scan now" first | Not run in parallel on the emulator; covered by unit tests only |
| Nothing noticed a hot phone, low memory or a low battery | No input from the system | `ScanBudget.decide`, `MemoryGuard`, `ThermalMonitor`, a visible status line | Pause on unplug at 15% checked on the emulator (section 7); thermal and low-memory pauses are unit tests only (the emulator has no thermal sensor) |

**The 186 MB "graphics" number (not reproduced, nothing changed for it).** The emulator's `dumpsys meminfo` shows Graphics
0 MB in every state (its GPU is host-side), so this cannot be measured here. What the code says:
- Thumbnails come from `ContentResolver.loadThumbnail` as software bitmaps (`MediaThumbFetcher`), kept in Coil's memory
  cache (native heap, not Graphics) and uploaded as a texture when the grid first draws them. The texture is a second copy.
- Android's UI renderer caps its texture cache at about 12 screens of pixels (from memory of AOSP `CacheManager`, not
  checked here: surface area times 12 times 4 bytes, about 121 MB at 1080 x 2340) and keeps about half in the background. 186 MB is that cap plus the
  window buffers and glyph atlas: a bounded cache, not a leak, and it is the size of the phone's screen, not of the library.
- The app can change the bytes per texture only through the thumbnail buckets (`GridMath.THUMB_BUCKETS` 192, 320, 512, 768,
  1024: a 4-column tile of 270 px asks for 320 px, 410 KB, where 270 px would be 290 KB). Tighter buckets would cost
  reloads when the columns change, which the buckets exist to avoid, so they were left alone. Owner decision if the S24
  still shows more than 100 MB.
- **The viewer's photos count as Graphics.** The viewer decodes each photo to the screen (about 3.5 MB for a 4:3 photo, 10 MB
  for a tall one) and Coil keeps it as a hardware bitmap, which lives in graphics memory, not on the Java or native heap.
  Kept in the shared memory cache, a dozen of them filled it and pushed the grid's thumbnails out (the grid then reloaded
  every tile on the way back), and they added to the Graphics number above. They are no longer cached
  (`CachePolicy.DISABLED` on the viewer's full-size request; its thumbnail request and the grid keep using the cache).
- Coil's memory cache was 25% of the memory class, was cut to 12% (the emulator's class is 192 MB, so 23 MB: room for
  about 55 grid thumbnails of 410 KB; a phone with a 256 MB class has 31 MB) and is now 18% (35 MB on the emulator): the
  viewer no longer shares it, so the grid keeps more of what it showed. It is emptied on a
  trim of RUNNING_LOW or worse. This helps the native heap, not Graphics. Memory trims also reach the renderer on their own.
- Swap (84 MB used, 93% full on the S24) is a result, not a cause: Android swaps out the cold native pages of whatever
  was in the background. A smaller native heap during a pass (above) is the only lever.

**The scrolling peak.** While a pass runs and the user flings the grid, the app's native memory swings widely (section 7,
`gridscan`: 124 to 411 MB between samples, 208 MB right after a forced collection, 139 MB 20 s after leaving the app). The
before build did the same (208 to 329 MB, 272 MB after a collection and still 272 MB 20 s later), so its PSS at the peak
was 427 MB and the after build's 505 MB. The most likely cause is thumbnail bitmaps the grid has dropped and the collector
has not freed yet (a bitmap's pixels are freed with its Java object, and the after build makes much less Java garbage, so
collections come less often); a forced collection took 411 MB of native heap back to 208 and the background sample to 139,
which fits. Not proven (no heap dump was taken) and not fixed: there is no safe way to free them sooner. UNVERIFIED on the phone.

## 4. Not done

- **Duplicate-hash prefilter in Cleanup** (hash only files that share a size with another): it would skip hashes the
  stored index holds today, so the index would differ. Left out because "index formats and results must not change".
- **`ExifDates`** (the library index's EXIF date pass) is already paced (300 photos per 5 s); not put behind the gate.
- **Cutout and statsblur** are other branches; section 2 says how to wire them. Live Text and Backup are wired (section 2).
- **Touch detection through dialogs.** "A finger is on the app" is heard through a wrapper around each activity window's
  callback (`TouchListener`). A `Dialog`, a `ModalBottomSheet` or a `Popup` has a window of its own and is not heard, so a scan
  does not trickle while a finger scrolls inside one. Hearing them needs a wrapper per window; not done.
- **Charging passes on a hot phone** use `PowerManager.getThermalHeadroom` (API 30): a charging unattended pass on thermal
  MODERATE with headroom under 0.85 is slowed instead of stopped. Not exercised anywhere (the emulator has no thermal model).
- **The first-scan estimate** on the Smart search page (`SmartTuning.SCAN_RATE_*`) is now 3 to 20 photos a second (was
  10 to 40), so a 60,000-photo library reads "about 50 minutes to 6 hours" (was "25 minutes to 2 hours"); the README says the same.
  `docs/SMART-SEARCH.md` still quotes the unthrottled 40 photos a second and 240 MB of native heap.
- **A/B of the ONNX arena alone**, one change at a time: only the sum is measured. `OrtTuning.CPU_ARENA` flips it.
- **People's own photos a second** was not measured (the harness does not count faces.db rows); only its CPU and memory.

## 5. UNVERIFIED (look at these on the S24)

- Every threshold: 0.4 / 0.6 / 0.8 core, 20% battery, thermal LIGHT / MODERATE, thermal headroom 0.9 (slow) and 0.85 (a
  charging pass on MODERATE), memory lines (twice the kill line or a tenth of the RAM, 1.5 times that to resume), swap 85% and
  90%, 2.5 s of "using the app", 5 s to 60 s backoff, 45 s (in practice 75 s) model idle, 60 s minimum open, 2 min retry.
  None was tuned on a phone, except the band that narrows the uploads (swap over 90% with under two lines, section 1): it was
  set from the S24's log of 30 Dec.
- What the S24 does with the memory rules: with 1.7 GB free and swap 93% a scan should say "low memory" and pause (unit test with
  those numbers); with 3 GB free and the same swap it should run. Look at the line in Settings during a pass. A cloud backup is light:
  at 1.5 GB free and swap 94% it should keep uploading, one file at a time (`inflight=1` in the heartbeat), and not pause or defer
  (unit tests with the numbers of the S24's log; on the phone UNVERIFIED until a run is read in the log).
- That WorkManager really runs a deferred pass again after about 2 minutes on the phone (the emulator did, section 7), and
  that Android does not hold the retried jobs back longer in Doze or standby buckets.
- Thermal and low-memory pauses (no sensor and no memory pressure on the emulator): unit tests with fake inputs only.
- That ONNX threads inherit `THREAD_PRIORITY_BACKGROUND` (the pool is created from the scan thread; the emulator shows the
  pool's CPU under the scan thread's name, `scan-bg`, which is the same inheritance of the thread name).
- Graphics, swap and the real GC thread share (section 3).
- Live Text and Backup (branch `feat/wirescan`). Live Text was run on the emulator (docs/LIVE-TEXT.md section 13: a release
  build, battery saver deferring the pass, WorkManager's retry 121 s later, 42% of one core); Backup only in unit tests that run
  the real engine, runner (no gate taken) and pacer against a plain folder and fake device states. Phone-only: a thermal or
  low-memory pause of either (the emulator has neither), a real drive backup stopped and resumed at a file boundary, the
  "Paused: ..." line on the Backup card, the garbage saved by pooling the detector's input, and the ONNX pool's priority when
  the viewer opened the models first.

## 6. How to measure again

```
./gradlew --offline -q :app:assembleRelease                      # AFTER; build the baseline from main the same way
python3 tools/perf/make_library.py --photos 6000 --videos 0 --albums 20    # emulator only, hold the emulator lock
python3 tools/perf/scan_profile.py install app/build/outputs/apk/release/app-release.apk
python3 tools/perf/scan_profile.py smart --label after --seconds 60 --minutes 10   # CPU per thread, PSS parts, 10-minute series
python3 tools/perf/scan_profile.py people --label after
python3 tools/perf/scan_profile.py fling --label after --idle    # the reference without a pass
python3 tools/perf/scan_profile.py fling --label after           # scroll while a pass runs
python3 tools/perf/scan_profile.py gridscan --label after        # memory while scrolling during a pass
python3 tools/perf/scan_profile.py pausecheck                    # unplug at 15%: pause, status line, resume
python3 tools/perf/scan_profile.py cleanup-emulator; python3 tools/perf/make_library.py --clean
```
Results are appended to `tmp/perf/scan-profile.jsonl`. The harness needs `adb root` (a userdebug emulator) to place the
model files because the release app is not debuggable, refuses any serial that is not `emulator-5556`, and leaves
nothing behind but what `cleanup-emulator` and `--clean` remove.

## 7. Measured on the emulator

AVD `stax_test` (4 cores, 2.5 GB, userdebug, SwiftShader), release APK compiled with `cmd package compile -m speed -f`,
6,000 synthetic photos in 20 albums, Smart search on with its five model files, "Only while charging" off, the charger
plugged in at 100%. The Mac that hosts the emulator was busy with other builds, so absolute times drift between runs:
only the comparisons inside one session mean something. "CPU" is the sum over all threads of the process, as % of one core.

| Measure | Before (main `e6763b9`) | After |
|---|---|---|
| Smart search, automatic pass: CPU over 60 s | **254%** (scan 246, GC thread 7) | **39%** (scan 39, GC 0.4) |
| Smart search: photos a second / CPU per photo | 25.1 / 101 ms | 10.9 / 36 ms |
| Smart search: PSS, Java / native / code / graphics | 297 MB (25-30 / 208 / 46 / 0) | **204-206 MB** (16-18 / 127 / 47 / 0) |
| Smart search: RSS | 394 MB | 303 MB |
| People "Scan now" (manual budget, 0.8 core): CPU | 169% (scan 134, GC thread 34) | 74% (scan 67, GC thread 6) |
| People: PSS, Java / native | 186-200 MB (24-42 / 95) | 144-155 MB (24-35 / 57-60) |
| Fling on the Photos grid, no pass: frame p50 / p90 / p99 | 93 / 150 / 250 ms | 57 / 81 / 133 ms |
| Fling during a Smart search pass: p50 / p90 / p99 | 133 / 250 / 550 ms | 69 / 97 / 150 ms |
| Photos a second the pass does during that fling | 7.7 | 0.6 |
| Graphics (`dumpsys meminfo`) | 0 (not reported by the emulator) | 0 |
| `adb logcat -b crash` for the app after every run | nothing | nothing |

Medians of 3 flings; frame times are the emulator's software renderer (docs/PERFORMANCE.md explains why they are slow), and
the two sessions ran under different host load (the idle fling moved from 250 to 133 ms at p99), so read each pair
against the idle fling of its own session: p99 was 2.2 times idle before and 1.1 times after.

**No PSS growth over 10 minutes** (after build, `smart --minutes 10`, one sample a minute; the pass indexed 944 to 5,968 of
6,000 photos in that time). The before pass finished in about 4 minutes, so there is no 10-minute series for it.

| Minute | 0 | 1 | 2 | 3 | 4 | 5 | 6 | 7 | 8 | 9 | 10 |
|---|---|---|---|---|---|---|---|---|---|---|---|
| Photos indexed | 944 | 1,576 | 2,216 | 2,832 | 3,440 | 4,048 | 4,560 | 4,888 | 5,184 | 5,520 | 5,968 |
| PSS (MB) | 205.5 | 212.3 | 211.2 | 210.3 | 207.4 | 218.7 | 218.0 | 218.8 | 212.0 | 207.0 | 212.0 |
| Native heap (MB) | 127.3 | 127.2 | 127.3 | 127.3 | 127.3 | 127.3 | 127.3 | 127.3 | 127.3 | 127.3 | 127.3 |
| Java heap (MB) | 15.4 | 22.2 | 21.1 | 20.2 | 17.3 | 28.7 | 27.9 | 28.6 | 21.8 | 16.8 | 21.8 |

The PSS wobble is the Java heap's sawtooth (garbage waiting for a collection); the native heap does not move.

**Memory while the grid is scrolled during a pass** (`gridscan`: 30 s into a pass, then three flings, a forced GC, and the app
in the background for 20 s):

| Moment | Before: PSS / native | After: PSS / native |
|---|---|---|
| On the Search tab, 30 s into the pass | 293 / 208 MB | 209 / 124 MB |
| After fling 1 | 342 / 254 MB | 328 / 243 MB |
| After fling 2 | 338 / 253 MB | 235 / 140 MB |
| After fling 3 | 427 / 329 MB | 505 / 411 MB |
| After a forced garbage collection | 367 / 272 MB | 296 / 208 MB |
| App in the background for 20 s | 370 / 272 MB | 226 / 139 MB |

One sample per row, so the peaks are single instants. Between samples while the user scrolled the before pass indexed 56 to 112 photos and the after pass 8 to 32 (a finger on the app slows it to a trickle).

**The results do not change.** Unit tests: a throttled and an unthrottled scan write byte-identical indexes (Smart search),
find the same faces (People) and write the same report (Cleanup). On the emulator the before build (4 ONNX threads, arena
and memory pattern on, spinning on) and the after build (2 threads, all three off) indexed the same photos: 336 records, the header and every record (key, int8 vector, scale and CRC) identical. People already used 2 threads before, so only its arena, memory pattern and spinning changed, which do not change numbers (not compared on faces on the emulator).

**The pause rules on a real pass** (`pausecheck --via saver`, release build, final code): an automatic Smart search pass (the
catch-up request) was indexing 80 photos in 10 s; with battery saver turned on (unplugged at 100%: Android turns it off again
by itself while the charger is connected) it **ended at once**: 0 photos and 0% CPU in the 10 s that began 15 s later,
`no_backup/perf/scan-state.json` held `BATTERY_SAVER` with a 5 s back-off, and Settings > Smart search read "Paused: battery saver
is on". WorkManager ran the pass again by itself after its 2-minute linear back-off, 124 s after the pause and 88 s after
battery saver went off, and the line went. Nothing slept inside the job. The earlier way of pausing, unplugged at 18%, does not
test the app's own rule on this emulator under load: it broadcasts BATTERY_LOW up to a quarter of a minute late and
WorkManager's own constraint stops the work first (no pause state saved, resumed 52 to 55 s after the charger). Whether an
S24 ever reaches the memory rule is UNVERIFIED.

**Grid, viewer, grid** (`scan_profile.py roundtrip`, release build, 1,500 synthetic 800 x 600 photos, Smart search off, memory class 192 MB:
the cache is 23 MB at 12% and 35 MB at 18%). Drag down two screens and back, open the first photo, page through 24 photos, go back,
drag over the same screens again; thumbnails loaded each time (three trials per build, a temporary log line in both builds counts them):

| Thumbnails loaded | Cache 12%, viewer photos cached (before this change) | Cache 18%, viewer photos not cached (now) |
|---|---|---|
| Filling the grid | 20, 21, 21 | 21, 21, 21 |
| On closing the viewer | 15, 14, 14 | 14, 14, 14 |
| Dragging over the same screens again | 38, 37, 34 | 32, 32, 32 |
| PSS in the viewer / back in the grid (MB) | 127 / 133, 131 / 132, 120 / 127 | 130 / 134, 145 / 142, 133 / 137 |

**Read this honestly:** the change made little difference here. The thumbnails that reload on closing the viewer (14) are the
same in both builds, so something other than the cache causes them; dragging back reloads 32 against 34 to 38 (about 10% fewer).
The synthetic photos are 800 x 600, so a viewer photo decodes to 1.9 MB; a 12 MP phone photo decoded to the screen is 3.5 to
10 MB, so the real effect on the shared cache is larger than this test can show (UNVERIFIED). PSS is 5 to 12 MB higher in the
new build, which is the larger share (35 against 23 MB). The case for not caching the viewer's photos is therefore
memory (they are graphics memory, section 3) and fairness to the grid, not a measured saving in reloads. Cost: paging back
to a photo you just left decodes it again (its 512 px thumbnail shows first); that was not measured.

## 8. Targets against results

| Target (UNVERIFIED, from the task) | Result on the emulator |
|---|---|
| Background scan CPU 40% of one core or less | 39% (Smart search, automatic). People's manual pass 74%, by design 0.8 core plus the collector |
| Scan-time PSS 300 MB or less | 204-219 MB steady (before: 297). **Not met at the scrolling peak: 505 MB** in one sample while the grid was flung during a pass (before: 427; a forced garbage collection brought it to 296 MB, section 3 and 7). Graphics is not measurable here |
| Graphics 100 MB or less in the grid | Not measurable here (section 3) |
| No PSS growth over 10 minutes | Flat: native heap 127.3 MB at every sample, PSS within 205-219 MB |
| Scroll p99 unchanged or better | Better: 150 ms against 550 ms during a pass; 133 against 250 with none (host load differs) |
| Index formats and results unchanged | Unit tests, and byte-identical vectors on the emulator |

## 9. After the review (what changed, and why)

An independent review of the first version (`1596085`) found no blocker and one serious problem. All of it is fixed here
with tests first; the numbers in sections 7 and 8 are the first version's unless this section says otherwise.

| Finding | Fix |
|---|---|
| **An automatic pass slept inside its running WorkManager job** while paused (minutes, up to hours), which keeps the process "running" (Android reaps cached apps first) and holds a wake lock | An automatic pass that must pause saves its checkpoint and ends at once; the worker returns `Result.retry()` with a linear 2 min back-off. `mayStart()` asks before anything is opened, so a retry on a hot phone costs nothing. Scan now and screens still wait in the process, in 1 s slices |
| A "Scan now" stopped by the system was started again at once, as a manual pass with no notification, about once every 70 s for hours (12-30: 1,234 "not allowed now" lines, which were stops, not refusals; five low-memory kills in two days) | A stop by the system counts as a try and gets the linear back-off (`setBackoffForSystemInterruptions` on the one-time scan requests); a "Scan now" that is run again or starts with no screen is an automatic pass (`WorkerPass.manual`); asking again keeps the queued request (`ScanNowPolicy`); a stop is thrown on, and a refusal is logged once an hour per worker (`perf/ForegroundStart`) |
| People's grouping (every face's vector) stayed on the heap for the life of the process | `PeopleEngine.release`: on a memory trim or when the app leaves the screen, and after 60 s unused with no screen showing; the next use loads it again |
| The Compress sheet kept its decoded picture (up to 64 MP, about 256 MB) with the app in the background | Let go on ON_STOP; the next measure decodes it again |
| A save that the process ended under left its working file in the cache folder (up to the size of a video) | `actions/TempSweep`: a little after each start, off the main thread, working files nothing wrote to for a day are deleted |
| Memory trims misread on Android 14 and later (only UI_HIDDEN and BACKGROUND arrive) | They release caches but are not pressure; pressure is read from `getMemoryInfo` and `/proc/meminfo`; the trim history is reset when an activity starts |
| The S24 case (1.7 GB free, swap 93%) was not detected and the thresholds had no hysteresis | Swap only widens the band; low memory resumes at 1.5 times the line for two samples; a session is not closed within 60 s of opening |
| Gate leaks: a cancel between the gate and Smart search's lock leaked the lease; the 5-minute wait could drop a lease handed over at the limit | One `ScanRunner` for all scans; the timeout is judged inside the gate under its lock; tests cancel at every point |
| Places was a "user" scan that ran by itself, pushing out automatic passes and ignoring battery rules | Paced as an automatic pass, never gated (section 1) |
| Cleanup waited behind the gate even for the categories that need no hashing | Screenshots and large files show at once; the status line is on the Cleanup screen |
| A queued "Scan now" waited inside a foreground service | The worker takes the gate (20 s at most) before it shows its notification |
| A failed model reopen after a pause became a lasting "model failed" | The pass stops and is tried again; only a first-open failure is "failed" |
| WorkManager's default back-off (30 s doubling to hours) after each yield | Linear 2 min for scan work |
| The Coil cache cut was shared with the viewer's photos | 18% and the viewer's photos are outside it (section 3 and the round trip below) |
| Smaller items | The saved pause is deleted whenever a scan runs again; People saves its batch when it first pauses; "time left" leaves paused time out; pools are emptied on a trim; an interrupt ends the pass without poisoning the thread's next sleep; the status file is read lazily, off the main thread; touch is heard through a window callback (no `MainActivity` override); the first-scan text says an automatic scan can take longer; thermal headroom lets a charging pass go on at half speed |
| **Two bugs only a release run showed** (the unit tests were green) | (1) The release app crashed at start when Smart search was on: WorkManager throws `Cannot set backoff criteria on an idle mode job` for a request that needs an idle phone, and the daily passes do; they now end normally and start a catch-up pass that carries the back-off (`WorkBackoffGuardTest` reads the sources for it). (2) The pacer decorator `GuardedPacing` was written with `by inner`, and Kotlin does not forward interface members that have a default body: `deferredFor` always read "not deferred", so a deferred pass wiped its own "Paused" line and saved state. It is written out member by member and a test goes through the decorator |

After the review's changes, one release build on the emulator (speed-compiled, same library, host load average above 40, so the
photo rates are not comparable with section 7): an automatic Smart search pass used **39%** of one core, PSS 201 to 209 MB
(native 124 MB); People "Scan now" used 77%, PSS 150 to 175 MB; `adb logcat -b crash` showed nothing after the fixes.

