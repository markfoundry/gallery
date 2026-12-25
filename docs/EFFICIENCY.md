# Efficiency: a good citizen on the phone

Written 25 Dec 2026 (branch `feat/efficiency`). Owner request: "make the app efficient and not crash other apps or
overload the system hardware", after a scan on the S24 showed about one core of CPU, 520 MB RSS (PSS 494 MB: Java 38,
native 120, graphics 186, code 28, swap 84), a GC thread at 22%, 1.7 GB of RAM left and swap 93% full while Android was
killing other apps.

**Status:** measured on the emulator only (section 7). Every number below is UNVERIFIED on the phone until the owner runs it
there (section 5 lists what to look at). The budgets (0.4, 0.6 and 0.8 core, the 20% battery line, the 85% swap line, 45 s
idle close) are first guesses, not tuned values.

## 1. What a scan is allowed to do now

| Rule | Where | What it does |
|---|---|---|
| One heavy scan at a time | `perf/ScanGate.kt` | Smart search, People, Cleanup and Places queue behind one gate. A "Scan now" jumps the queue and asks a running automatic or screen scan to stop at its next photo (it resumes from its checkpoint afterwards). It never pushes out another "Scan now". |
| CPU budget | `perf/DutyCycle.kt`, `perf/ScanPacer.kt` | After each photo the scan sleeps so its CPU (all threads of the process, ONNX's pool and the garbage collector included) averages at most 0.4 core for an automatic pass, 0.6 for a screen the user opened (Cleanup, Places), 0.8 for a "Scan now". Debts under 25 ms are carried, so fast photos run in slices; a sleep is at most 4 s. |
| Background priority | `perf/ScanThreads.kt` | Scans run on one thread at `THREAD_PRIORITY_BACKGROUND`. ONNX Runtime creates its pool from that thread, so the pool inherits it. |
| Pause and slow | `perf/ScanBudget.kt` | See the table below. |
| ONNX sessions | `perf/OrtTuning.kt` | 2 intra-op threads and 1 inter-op thread in sequential mode for a scan (4 for a search the user typed), no spinning, no memory-pattern planner, no CPU arena. |
| Models let go of | `perf/LazySession.kt` | Both scanners close their ONNX sessions after 45 s of pause, at once on low memory, and open them again when the pass goes on. The text model closes 45 s after the last search and on a memory trim. |
| Buffers reused | `perf/SizedPool.kt` | Decoded photo pixels (People 7.7 MB at 1600 px, Smart search 0.3 to 4 MB), YuNet's input floats, CLIP's input floats and an ONNX input buffer are reused instead of becoming garbage. |
| Thumbnail cache | `GalleryApp.kt` | Coil's memory cache is 12% of the app's memory class (it was 25%) and is emptied, not halved, on a trim of RUNNING_LOW or worse. |

`ScanBudget.decide(state, job)` (pure, one function, tested):

| Phone | Automatic pass | Screen the user opened | "Scan now" |
|---|---|---|---|
| Thermal MODERATE or worse | pause | pause | pause |
| Thermal LIGHT | slow (half budget) | slow | slow |
| Low memory (system flag, under twice its kill line or a tenth of the RAM, a trim of RUNNING_LOW or worse) | pause | pause | pause |
| Memory squeezed (under twice that, swap over 85%, trim RUNNING_MODERATE) | slow | slow | slow |
| Battery saver on | pause | runs | runs |
| Unplugged and under 20% | pause | runs | runs |
| Unplugged, "Only while charging" on | pause | runs | runs |
| App on screen with a finger on it (last 2.5 s) | trickle (0.1 core) | trickle | trickle |

A paused scan looks at the phone again after 5 s, then 10, 20, 40 and every 60 s (`Backoff`); the step is saved in
`no_backup/perf/scan-state.json` so a restart continues it. Settings shows one line under the scan: "Paused: phone is
warm", "Paused: low memory", "Paused: battery saver is on", "Paused: battery is low", "Paused: waiting for the charger",
"Slowed: ...", "Waiting: Smart search is scanning" (Smart search page, Index row; People banner).

## 2. For the integrator: putting a new scan behind the gate

The livetext, cutout, statsblur and usbbackup builders add background work at the same time. After merge, each of them
needs the same four lines. Nothing here is Android-specific except `Perf`.

```kotlin
val job = ScanJob("Live text", JobPriority.AUTOMATIC /* MANUAL for "Scan now", USER for a screen the user opened */,
    onlyWhileCharging = settings.liveTextCharging)          // the feature's own switch, if it has one

val lease = Perf.acquire(job) ?: return Result.retry()      // one scan at a time; an automatic pass gives up after 5 min
try {
    withContext(ScanThreads.dispatcher) {                   // background priority, and ONNX's pool inherits it
        val stop = { isStopped || lease.shouldYield() }     // yield to a "Scan now"
        val pacing = Perf.pacing(job, stop)                 // sleeps, pauses, reports the status line
        for (photo in todo) {
            work(photo)
            if (!pacing.between { reason, pausedMs ->       // false = stop (checkpoint already saved)
                    if (reason == Reason.LOW_MEMORY || pausedMs >= 45_000) session.closeNow()
                }) return@withContext STOPPED
        }
    }
} finally {
    lease.close(); Perf.finished(job)
}
```

- ONNX: `OrtTuning.configure(opts, OrtTuning.BACKGROUND_THREADS)` for a scan, `FOREGROUND_THREADS` for a request the user
  waits for. Open the session on the scan thread.
- Hold the session in a `LazySession(idleMs = 45_000, now) { open() }` and use it with `session.use { ... }`.
- Reuse big arrays with `SizedPool` (exact sizes); `Perf.memory.onShortage { ... }` registers a releaser for a memory trim.
- A scan loop that cannot return a value (a suspend function that returns a report) throws `ScanYielded` when
  `pacing.between` says stop, after saving its checkpoint; `CleanupEngine.start` shows the pattern: acquire again and carry on.
- A new stored file goes in `settings/PrivacyReport.kt` and `PRIVACY.md` as always.

Wiring already done: `SmartRuntime.runScan`, `ScanWorker` (People), `CleanupEngine.start`, `PlaceIndex.pass`.

## 3. What was found (and what each fix is worth)

Emulator numbers, before (main `e6763b9`) and after, same library of 6,000 photos, release build; the full table is in section 7.

| Finding | Cause | Fix | Worth |
|---|---|---|---|
| A Smart search pass used 2.5 of the emulator's 4 cores | 4 ONNX threads at normal priority on `Dispatchers.Default`, nothing slowing the loop, and ONNX's pool threads spin-wait between photos | One thread at background priority, 2 ONNX threads without spinning, duty cycle | 254% to 39% of one core; 101 ms of CPU per photo became 36 ms (2.8 times less), so the same library costs about a third of the CPU even though the pass takes 2.3 times longer (25.1 to 10.9 photos a second) |
| People's garbage collector ran at 34% of a core (S24: 22%) | Every photo made a 7.7 MB pixel array (1600 px), three planar float arrays for YuNet and a copy of every input tensor | `SizedPool` for pixels, pooled planar arrays, one direct buffer per ONNX input | GC thread 34% to 6%; People 169% to 74% of a core |
| Native memory 208 MB (Smart search) and 95 MB (People) | ONNX's CPU arena and memory-pattern planner keep the temporaries of the biggest run for the life of the session | Both off (`OrtTuning`), session closed after 45 s idle | 208 to 127 MB (Smart search), 95 to 57-60 MB (People); PSS 297 to 204-219 and 186-200 to 144-155 MB. The share of arena, threads and buffers was not measured one by one |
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
- Coil's memory cache was 25% of the memory class and is now 12%, and is emptied on a trim of RUNNING_LOW or worse. This
  helps the native heap, not Graphics. Memory trims also reach the renderer on their own.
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
- **Livetext, cutout, statsblur and usbbackup** are other branches; section 2 says how to wire them.
- **The first-scan estimate** on the Smart search page (`SmartTuning.SCAN_RATE_*`) is now 3 to 20 photos a second (was
  10 to 40), so a 60,000-photo library reads "about 50 minutes to 6 hours" (was "25 minutes to 2 hours"); the README says the same.
  `docs/SMART-SEARCH.md` still quotes the unthrottled 40 photos a second and 240 MB of native heap.
- **A/B of the ONNX arena alone**, one change at a time: only the sum is measured. `OrtTuning.CPU_ARENA` flips it.
- **People's own photos a second** was not measured (the harness does not count faces.db rows); only its CPU and memory.

## 5. UNVERIFIED (look at these on the S24)

- Every threshold: 0.4 / 0.6 / 0.8 core, 20% battery, thermal LIGHT / MODERATE, memory lines (twice the kill line or a tenth
  of the RAM), swap 85%, 2.5 s of "using the app", 5 s to 60 s backoff, 45 s model idle. None was tuned on a phone.
- Thermal and low-memory pauses (no sensor and no memory pressure on the emulator): unit tests with fake inputs only.
- That ONNX threads inherit `THREAD_PRIORITY_BACKGROUND` (the pool is created from the scan thread; the emulator shows the
  pool's CPU under the scan thread's name, `scan-bg`, which is the same inheritance of the thread name).
- Graphics, swap and the real GC thread share (section 3).
- Whether a scan survives Android's own freezer and Doze better or worse than before.
- The first-scan time on the phone (estimate above).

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

**The pause rules on a real pass** (`pausecheck`): unplugged at 18% (above Android's own 15% "battery low", which
stops work through WorkManager's own constraint and would hide the app's rule; a first try at 15% stopped and resumed
without any pause state saved, so it was that constraint, and it is not counted). The pass stopped within 15 s: 0 photos and 0% CPU in the next 10 s, against 32 photos per 10 s before.
`no_backup/perf/scan-state.json` held `LOW_BATTERY` with a 20 s back-off, Settings > Smart search read "Paused: battery
is low", and with the charger back the pass was indexing again 6 s later. Its line then read "Slowed: low memory": the
memory rule fires on the emulator's 2.5 GB with the app in front. Whether an S24 ever reaches it is UNVERIFIED.

## 8. Targets against results

| Target (UNVERIFIED, from the task) | Result on the emulator |
|---|---|
| Background scan CPU 40% of one core or less | 39% (Smart search, automatic). People's manual pass 74%, by design 0.8 core plus the collector |
| Scan-time PSS 300 MB or less | 204-219 MB (before: 297) |
| Graphics 100 MB or less in the grid | Not measurable here (section 3) |
| No PSS growth over 10 minutes | Flat: native heap 127.3 MB at every sample, PSS within 205-219 MB |
| Scroll p99 unchanged or better | Better: 150 ms against 550 ms during a pass; 133 against 250 with none (host load differs) |
| Index formats and results unchanged | Unit tests, and byte-identical vectors on the emulator |
