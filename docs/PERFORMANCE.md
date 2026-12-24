# Performance

How the release build is measured, what was found and fixed (perf3, 25 Dec 2026), and what is still open. Budgets are
in design section 8.

## Method

Release build only (`./gradlew :app:assembleRelease`: R8, debug-signed), compiled ahead of time with
`adb shell cmd package compile -m speed -f <package>`. A debuggable or uncompiled build measures something else
entirely (the first S24 lag was exactly that: an `adb install` leaves the app interpreted).

Tools, all in `tools/perf/`, emulator only (they refuse any serial that is not `emulator-*`):

- `make_library.py` fills the emulator with a synthetic library: 15,000 photos and 1,800 videos (ffmpeg test
  patterns, made on the host, no downloads) in `DCIM/Perf`, 60% in `Camera` and the rest over 79 albums, with dates
  from 2022 to 2026 in the file names. It scans the volume once (copies stay pending until then) and waits until
  MediaStore has every row. `--clean` deletes it all again.
- `measure.py install <apk>` installs, compiles with `speed` and grants access; `measure.py run <flow> --runs N`
  plays a flow from a cold start and reads `dumpsys gfxinfo`; `measure.py trace <flow>` records an atrace (`view
  input dalvik sched am` plus the app's own sections) of one warm-up run and one measured run. Every run first checks
  that the installed app is still a speed-compiled release build. `PERF_PKG` points at a side-by-side install (an
  `applicationIdSuffix` build), so two builds can be compared without reinstalling between runs. `--tail 3` keeps
  tracing after the flow so late thumbnail loads are counted. Pinch and long-press drags go through `Touch.java`
  (built on first use with a JDK `javac` and the SDK `d8`, run under `app_process` as the shell). SELinux keeps the
  shell from writing `/dev/input`, the emulator console does not reach the virtio touch device, and `input` has
  no second finger.
- `trace_frames.py <trace> --pid <pid>` reads that trace: frames, main-thread WORK per frame, main-thread time outside
  frames, the worst frames with what ran inside them, CPU per app thread, thumbnail loads and the landing time after
  the last touch, and the slowest named sections.
- `ab.sh <flow> <rounds> name=apk|name=pkg:<package> ...` interleaves rounds of several builds.

Flows (`measure.py`, 1080 x 2400 at 420 dpi, Classic look): `startup`, `fling` (8 fast flings down, 8 up), `slow`
(drags), `scroller` (thumb drag down and up), `pinch` (two-finger raw touch events: out, out, in, in), `viewer_open`
(tap a tile, back, four times), `viewer` (open, six swipes, info sheet up and down, swipe down to close), `tabs`
(Library, Search, Photos, three times), `library` (open Library and fling it), `settings` (gear, scroll, back, three
times), `select` (long press and drag down, three taps, back), `observer` (scrolling while another app favourites and
unfavourites a photo, so two real content-observer reloads land mid-scroll).

**What the numbers mean on this emulator.** The AVD renders with SwiftShader (ANGLE on the host CPU), so almost every
frame waits for the render thread: gfxinfo jank and frame percentiles measure SwiftShader, not the app (a fast fling
shows p50 near 28 ms in every build). The primary metrics are therefore:

1. **Main-thread WORK per frame**: `Choreographer#doFrame` minus the time it waits for the render thread
   (`postAndWait`, `dequeueBuffer`). That is what the app costs on a phone whose GPU keeps up (the S24); the budget
   is 8.3 ms at 120 Hz. Because the emulator draws at about 30 frames per second, a fling moves about four times
   as far per frame as on the S24 at 120 Hz, so per-frame composition work during flings reads high here.
2. **Named app sections on the main thread** in the frames that matter (a return from the viewer, a tab switch):
   `PhotosTab.shown`, `GridRows.rows`, `GridGeometry.build`, `Albums.from`, `Library.publish`.
3. **Fully drawn** (`reportFullyDrawn` when the Photos grid or its empty state shows; logcat `Fully drawn`) for
   cold start, and the number of `MediaSource.load` sections per start.

Noise: other builders' Gradle runs share the host, so the same build differs by 20 to 30% between rounds. Compare
interleaved rounds, never one run against one run.

Not available: a `macrobenchmark` module with a generated baseline profile. `androidx.benchmark`, `uiautomator` and
`androidx.test` are not in the Gradle cache and downloads are not allowed, so the wildcard profile in
`app/src/main/baseline-prof.txt` stays. With those three libraries a `:benchmark` module (StartupTimingMetric,
FrameTimingMetric over the same flows) and a `BaselineProfileRule` run are the next step.

Profiling app code: R8 merges identical classes and methods, so app symbols in `simpleperf` stacks are aliases
(ButtonKt, WorkSpecDao and TagPayloadReader lambdas showed up under the grid). Trust framework names; for app
attribution build a temporary variant with `-dontoptimize` and `<profileable android:shell="true"/>` (never commit
either) and run `simpleperf record --app <package> -e cpu-clock -g`.

## Findings and fixes

Library: 15,000 photos and 1,800 videos. Before = main `147ff7b`; after = `feat/perf3`. Both builds were installed side
by side (`.base` and `.fix` suffixes) and run in interleaved rounds.

1. **Two full library loads on every cold start, and one more on every return to the app.** `LibraryViewModel.init`
   loaded, and the `ON_RESUME` effect called `refresh()`, which cancelled that load and started another. Each load
   reads all 16,800 rows: 250 to 700 ms of IO, then `Albums.from` on the main thread. Now loads run one at a time
   (`RefreshGate`). A request made while a load runs queues one more load after it, and a blocking query is never
   cancelled. A resume loads only when the MediaStore version or generation changed (`LibraryStamp`), and an
   unchanged result is not republished. `Albums.from` runs on `Dispatchers.Default`.
2. **Coming back to Photos rebuilt the whole timeline on the main thread.** Returning from the viewer, Settings or
   another destination recomposes PhotosTab from scratch. It filtered and sorted all 16,800 items again
   (`PhotosTab.shown`, 2 to 4 ms) and rebuilt the grid rows and geometry (`GridRows.rows` 5 to 27 ms,
   `GridGeometry.build` 1 to 2 ms), all in the first frame. `TimelineMemo` and `GridRowsMemo` now keep the last
   results by list identity across destinations. A new sort or filter builds on `Dispatchers.Default`, which also
   warms the rows of the groupings a pinch can reach.
3. **The viewer indexed the whole library on every open** (`associateBy` over the list in composition). It now uses
   `LibraryViewModel.itemsById`, built once per load on the IO thread.
4. **The Library tab recomputed album summaries on every entry** (`Albums.summaries`, 3 to 7 ms). They are now
   memoized by list identity and the hour (`LastResult`).
5. **Every content-observer reload rebuilt the timeline on the main thread.** That covered `GridRows.rows`,
   `PhotosTab.shown` and `Albums.from`, about 6 to 10 ms per reload. Publishing the new list also ran on the main
   thread: setting a `StateFlow` compares the old and new values, a whole-library `equals`, 4 to 8 ms. The timeline
   and the rows for the new list are now built on `Dispatchers.Default`. The load publishes from its IO thread,
   which is safe because loads run one at a time.

| Flow | Metric (main thread) | Before | After |
|---|---|---|---|
| Cold start to first grid | Fully drawn, median of 5 interleaved | 353 ms | 265 ms |
| | Displayed (am start -W), range | 142 to 323 ms | 138 to 182 ms |
| | library loads per start | 2 | 1 |
| Grid to viewer and back, 4 times (1 round) | WORK total; frames over 8.3 ms; p99 | 464 ms; 10; 21.5 ms | 359 ms; 7; 16.9 ms |
| | the frame that shows the grid again | 18 to 24 ms, with `GridRows.rows` and `PhotosTab.shown` | about 11.5 ms, neither runs |
| Settings and back, 3 times (1 round) | max frame; app sections in return frames | 42.1 ms; 4 to 6 ms of rebuild | 27.1 ms; none |
| Library tab open and fling (1 round) | WORK total; max | 477 ms; 49.0 ms | 463 ms; 38.3 ms |
| Viewer: 6 swipes, info sheet up and down, swipe down (1 round) | WORK total; max | 418 ms; 37.5 ms | 421 ms; 24.3 ms |
| Tab switches (Library, Search, Photos, 3 times; 1 round) | WORK total | 224 ms | 261 ms (no app sections in either) |
| Fast fling, 16 flings (1 round) | WORK total | 2,686 ms | 2,890 ms (noise; see suspect 2) |
| Slow drags (1 round) | WORK total | 1,047 ms | 1,257 ms (the same 1.4 s of main-thread CPU in both) |
| Fast-scroller drag (1 round) | WORK p50; total | 14.1 ms; 4,379 ms | 19.1 ms; 4,380 ms (see suspect 1) |
| Select: long press and drag, 3 taps (2 rounds) | WORK total | 110, 116 ms | 131, 98 ms |
| Pinch out, out, in, in (2 rounds) | WORK total; max | 169, 212 ms; 21.8, 39.4 ms | 174, 172 ms; 16.2, 18.3 ms |
| Scrolling during 2 content-observer changes (2 rounds) | library loads in the trace | 4 (2 at start) | 3 (1 at start) |
| | app sections on the main thread | 20.5, 11.4 ms | 2.2, 1.4 ms (only `GridGeometry.build`) |
| | WORK total; max | 705, 587 ms; 47.6, 18.5 ms | 728, 546 ms; 24.9, 17.2 ms |

The robust results are structural: one library load per start instead of two, and no `GridRows.rows`,
`PhotosTab.shown` or `Albums.from` on the main thread on a return or a reload. Rows marked "1 round" are single
interleaved pairs, and their frame deltas sit inside the 20 to 30% host noise. The scroll flows did not move, since
the fixes do not touch them.

Which builds the "after" column used:

- Every "after" build carried the thumbnail lane that was later dropped (suspect 4).
- The pinch, select and observer rows also carry the publish from the IO thread (fix 5). Every one of those runs
  started at 4 columns (`--columns 4`).
- The final branch (no lane, IO publish) was not itself run on the emulator. The lane made no difference to
  main-thread WORK in its own A/B, and the IO publish was measured in the observer rows.

Checked and not a problem: Application and Activity init (nothing heavy; WorkManager init is about 26 ms of CPU off
the main thread); the place index EXIF scan (a `MIN_PRIORITY` thread); the Memories rebuild (`Dispatchers.Default`);
the Coil memory cache (the placeholder key keeps the old bitmap during a column change, as designed).

## Library index (index3, 25 Dec 2026)

PLAN 2 and 4, review P1 #10. `data/LibraryIndex.kt` keeps every photo and video's MediaStore row in SQLite
(`noBackupFilesDir/library-index.db`, `SqliteIndexStore`) and syncs it with MediaStore (`MediaStoreProvider`):

- **Start.** `MainActivity.onCreate` starts reading the saved index on a background thread (`AppLibraryIndex.preload`).
  It is shown at once (with full access, the same MediaStore version and volumes only), then a sync runs. The saved
  copy is never `confirmed`: `LibraryViewModel.confirmedItems` stays null until a sync was checked against MediaStore
  in this process, and Cleanup, People and the place index read that, not `items`.
- **Sync.** One light pass reads every live id with its `generation_modified`; rows that are new or whose generation
  moved are fetched by id (500 per query); ids that are gone are dropped. The volume stamp read before that pass is
  kept. A full read replaces everything when the diff cannot be trusted: no saved index, partial access, another
  MediaStore version or volume set, a generation that went back, a row the store says has not changed since the last
  sync yet the index lacks, more rows to fetch than a full read costs, or a saved file that cannot be read (deleted and
  rebuilt). Unchanged items keep their instances, so the whole-list compares of suspect 7 are mostly identity checks.
- **First build.** The first 600 rows (newest files first) are shown before the rest is read; after 400 ms the line
  under the title counts: "Reading 4,120 of 15,312" (design 5.4). It writes the file in one transaction.
- **EXIF dates.** Photos with no DATE_TAKEN and no date in the name get their DateTimeOriginal read on a low-priority
  thread, 25 at a time, at most 300 per pass with a 5 s pause, newest first; results (also "no date") are saved per row,
  so a later start goes on where this one stopped. The grid regroups at most every 2 s while a pass runs.
- **Trash.** Stays a plain MediaStore read on every sync (below: 15 to 37 ms, in parallel with the id pass, so it adds
  no time), and is never taken from the saved copy: "Empty Trash" must not act on a stale list.
- **Checks.** JVM tests drive the engine with a fake MediaStore (inserts, changes, deletes, trash and restore, pending
  files, restarts, a version change, a damaged file, a generation going back, a missed row, failed reads and writes,
  four threads syncing while the store changes, 2,000 random operations against a full read, and a 50k bound: the saved
  index of 50,000 rows loads in about 5 ms and a sync with 150 changes takes about 7 ms on the host JVM; the test
  allows 3 s and 1.5 s). Debug builds compare the index with a full read every minute (count, id checksum, content
  checksum), log a difference as an error and take the full read.

Verified on the emulator (API 35): a favourite, an unfavourite and a restore from Trash each move the row's
`generation_modified`; a trashed row leaves the default query (the id pass sees it gone). Deletes were not checked: the
id pass does not depend on them moving the generation.

Library: 15,000 photos, 1,800 videos and the 24 sample items. Before = main `545be6e` (`.ibase`), after = `feat/index3`
(`.ifix`), release builds side by side (a local `applicationIdSuffix` in the release build type, not committed),
speed-compiled. `tools/perf/index_runs.py` plays the cold starts and reads
`dumpsys meminfo`; "no saved index" = `pm clear` and the grants before the start. `tools/perf/sections.py` lists the
app's sections in a trace with their start after bindApplication.

| Flow | Metric | Before | After, saved index | After, no saved index |
|---|---|---|---|---|
| Cold start (5 interleaved rounds) | Fully drawn, median (range) | 529 ms (266 to 637) | 250 ms (228 to 315) | 253 ms (209 to 285), first 600 rows |
| | Displayed (am start -W), median | 250 ms | 191 ms | 187 ms |
| One traced start, ms after bindApplication | library read | 114 to 353 (MediaSource.load 239 ms, query 28 ms) | Index.load 53 to 83 (16,824 rows, 30 ms) | first 600 rows at 67 (query 24 ms) |
| | grid published; reportFullyDrawn | 353; 443 | 95; 223 | 67; 176 |
| | the rest | | sync 52 ms (id pass 45 ms) and Trash read 32 ms, in parallel | full read 198 ms, file write 88 ms, full list at 396 |
| Memory 8 s after start (median of 5) | Java heap; native heap; total PSS | 39.5; 66.6; 149.1 MB | 18.8; 27.6; 89.9 MB | 19.6; 63.2; 128.9 MB |
| Observer: two real changes mid-scroll (2 rounds each) | IO per reload | 134, 198, 238, 260 ms (full read) | 48, 61, 75, 116 ms (id pass 34 to 58, fetch of 1 row 6 to 13, write under 1) | |
| | publish (IO thread) | 2 to 10 ms | 1 to 3 ms | |
| | main-thread WORK total | 727, 598 ms | 697, 668 ms | |

Reading the table: the saved index halves the time to the first grid and removes the full MediaStore read from every
start and every reload. The memory columns are footprints, not live objects (no heap dump of a release build): most of
the difference is native heap still held after a full MediaStore read (cursor windows), which a start from the saved
index never does; a first build holds about as much as before. Main-thread WORK during the observer flow did not move:
the frames are the scroll's, and the reload was already off the main thread after perf3. Index file: 3.6 MB for
17,824 rows (read in Settings after the 1,000 EXIF photos below were added).

EXIF step: 1,000 photos named `DSC01234.JPG` with a DateTimeOriginal from 2015 to 2019, no offset and a file time of
now (`tools/perf/make_exif.py 1000`; `make_library.py --clean` removes them too). MediaStore left DATE_TAKEN empty
for all 1,000 (it cannot place an offset-less EXIF time more than a day from the file time). Passes of 300 took 1.0 to
1.2 s, about 3.5 ms a photo; the app was killed after one pass and the next start went on (400, then 100, then 0 left).
Afterwards main still showed them under Today; the index build no longer did (the top of its grid was the newest
synthetic day). At that rate the owner's 6,000 undated items take about 2 minutes of background passes; how many of
them carry a DateTimeOriginal is unknown (screenshots and chat images usually do not, and many have a date in the name
already).

Not measured: the phone (S24) itself, a Macrobenchmark run (no `androidx.benchmark` in the cache), memory as live
objects, a real SQLite corruption (the corrupt-file path is tested against the store interface only).

## Remaining suspects

1. **Fast-scroller drag.** Each drag event jumps the grid with `requestScrollToItem`, so every frame composes a
   whole new page of tiles. Frames of 80 to 110 ms of `measureAndLayout` appear here, with GC "thread list lock"
   waits inside them (about 12 background GCs per drag). Ideas: compose tiles without a request while the thumb is
   dragged quickly and request when it slows (a behaviour change, so it needs a design call), or cut the per-tile
   cost (next item).
2. **Per-tile composition during flings.** A simpleperf profile of a fling (profileable build) puts Text measure at
   about 13% of main-thread time, Coil's `ConstraintsSizeResolver.setConstraints` at 7.5% (the request has no
   explicit size, so every measure feeds Coil the constraints) and `invalidateSemantics` at 5.3%. Main-thread WORK
   during a fast fling is about 4 to 5 ms per frame at p50 and 13 to 17 ms at p90 on this 30 fps emulator. Next
   steps: `.size(sizePx)` on the MediaThumb request, a cached `TextMeasurer` layout for date headers, and cheaper tile
   semantics.
3. **SharedTransitionLayout lookahead** (design 10.4). The profile put lookahead remeasure at up to 49% of
   main-thread time, but that includes the subcomposition every frame needs anyway. In 5 interleaved fling rounds,
   a build with the layout replaced by a `Box` (no hero transition) had median WORK 1,976 ms against 2,435 ms
   (p90 12.5 against 14.4 ms). It won 3 rounds out of 5, which is not a consistent result. If S24 traces show
   lookahead in the fling frames, apply the 10.4 fallback: scope `SharedTransitionLayout` to the viewer open and close
   (or an overlay hero), not the whole `Routes` host.
4. **Thumbnail decode volume.** A fast fling decodes 1,400 to 1,900 400 px thumbnails and causes 10 to 15
   NativeAlloc GCs. A bounded lane was tried and dropped: at most 4 loads at once, with a cancelled load signalled
   to the provider. Over 3 interleaved fling rounds and 2 fast-scroller rounds it did not lower main-thread WORK
   (fling median 2,370 ms with the lane, 2,157 ms without). It did not shorten the time until the last tile fills
   after the gesture either: 0.4 to 1.0 s either way, plus one 2.6 s outlier without the lane. Each load was faster
   with the lane (scroller p50 23 ms against 432 ms), only because loads no longer queue in the media provider. Next
   ideas: hardware bitmaps (less heap churn, no upload on the render thread), a smaller decode while flinging fast,
   prefetch.
5. **Viewer open composition.** The open frame itself is still 14 to 18 ms of `Compose:recompose`.
6. **Other grids** (album, search, trash) rebuild their lists when opened; the row memo only helps a list instance
   that survives the destination change.
7. **A second whole-list compare on the main thread** (not traced, not verified). Each
   `collectAsStateWithLifecycle` collector writes into a `mutableStateOf` with structural equality. A changed
   library is therefore probably compared again with `equals` on the main thread, once per collector. That would
   explain why observer WORK totals did not drop even though the named sections left the main thread. A possible
   fix: collect into a state with `referentialEqualityPolicy`, or publish a wrapper whose `equals` is identity.
8. **First load time.** Done by the library index (above): a start reads the saved index (30 ms) and a first build
   shows its first 600 rows before the full read.
9. Whether a delete bumps the MediaStore generation is still unverified (`get_generation` is not callable from the
   shell). It no longer matters for the index, whose id pass finds deletions by comparing ids; favourites, trash and
   restore do move `generation_modified` (checked on API 35).
