# Performance

How the release build is measured, what was found and fixed (perf3 and round 4, 25 Dec 2026), and what is still open.
Budgets are in design section 8.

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
- `ab.sh <flow> <rounds> name=apk|name=pkg:<package> ...` interleaves rounds of several builds and keeps each run's
  breakdown (`tmp/perf/ab-<flow>-<name>-<round>.txt`). `AB_FRESH_THUMBS=1` empties the media provider's thumbnail
  cache before every run (round 4: with the full library it fills the emulator's disk).
- `measure.py look Dot` (or `Classic`, ...) applies a Look through the Settings home card, to measure the other looks.

Flows (`measure.py`, 1080 x 2400 at 420 dpi, Classic look): `startup`, `fling` (8 fast flings down, 8 up), `slow`
(drags), `scroller` (thumb drag down and up), `scroller_stops` (thumb dragged down in four legs, resting 400 ms after
each), `pinch` (two-finger raw touch events: out, out, in, in), `viewer_open` (tap a tile, back, four times), `viewer`
(open, six swipes, info sheet up and down, swipe down to close), `tabs` (Utilities, Search, Photos, three times),
`library` (open Utilities and fling it), `settings` (gear, scroll, back, three times), `select` (long press and drag down,
three taps, back), `observer` (scrolling while another app favourites and unfavourites a photo, so two real
content-observer reloads land mid-scroll).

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

## Round 4: grid tiles, fast scroller, album stores (perf4, 25 Dec 2026)

Library: 15,000 photos, 1,800 videos and the sample items (`make_library.py`). Base = main `6556eb1`; every build is a
release build installed side by side (a local `applicationIdSuffix`, not committed) and speed-compiled, and every A/B
interleaves its rounds. Each run is one cold start, one warm-up play and one traced play (`ab.sh`); every round's
breakdown is in the tables below. `trace_frames.py` now also prints the GCs in the trace and how long the main thread
waited on GC suspends (`FullSuspendCheck`, thread list lock contention, `WaitForGcToComplete`).

Summary (medians of interleaved rounds, emulator; per-round values in the sections below). The right column is fin
(b6) except the Classic scroller row (b5, which that flow cannot tell from b6); the branch is fin without the request
size, measured against fin in the last two rows:

| Flow | Metric | Base | fin |
|---|---|---|---|
| Fast-scroller drag, Classic (5 rounds, b5) | WORK per frame; p99; worst frame | 20.6; 162; 250 ms | 10.8; 54; 61 ms |
| | main thread waiting on GC; thumbnail loads | 177 ms; 1,929 | 64 ms; 85 |
| Fast-scroller drag, Dot (5 rounds) | WORK per frame; p99; worst frame | 14.7; 85; 113 ms | 9.0; 52; 59 ms |
| Stop-and-go drag, Classic (3 rounds) | worst frame; frames over 16.7 ms | 115 ms; 27 | 22.5 ms; 1 |
| Fast fling, Classic (5 rounds) | WORK total; main-thread CPU; p99 | 2,026; 1,763; 28.3 ms | 1,785; 1,553; 24.0 ms |
| Fast fling, Dot (5 rounds) | WORK total; main-thread CPU; p99 | 1,643; 1,566; 19 ms | 1,717; 1,584; 28 ms (no gain) |
| Cold start (5 rounds) | Fully drawn | 219 ms | 220 ms |
| Viewer open and back x4; select; pinch (3 rounds) | WORK total | 417; 127; 193 ms | 412; 132; 191 ms |
| Album edit, search index (host JVM) | rebuild | 5 ms | 1 ms |
| Album stores at start (host JVM, 349 KB file) | load | 12 ms (3 parses) | 4 ms (1 parse) |
| | | **fin** | **branch** |
| Fast fling, Classic, fin against the branch (5 rounds) | main-thread CPU; p99; worst frame | 1,540; 20.7; 52 ms | 1,622; 24.4; 35 ms |
| Fast fling, Dot, fin against the branch (5 rounds) | main-thread CPU; p99; worst frame | 1,477; 19.0; 35 ms | 1,431; 16.9; 29 ms |

What changed:

1. **A tile is one layout node with almost no per-tile setup** (`MediaTile.kt`, `TileMotion.kt`). Before, each tile
   was two nested Boxes plus the image, ran three `animateFloatAsState` (selection, favourite, press: each one an
   `Animatable`, a coroutine and a channel, even when nothing ever animates), read `selecting` in composition and
   built a fresh `TileSemantics` with four lambdas per tile. Now the whole chain (semantics, selection ring,
   shared bounds, scale and clip, background, badges) sits on the image's own node. `TileFloat` starts a coroutine
   only when its target changes, the grid has one `PressFeedback` that animates only the pressed and the released
   tile, and one `TileShared` and `TileA11y` per grid carry what every tile shares. `selecting` (for the click label)
   is read inside the semantics block instead of in each tile's composition; the grid's list, actions and source are
   snapshot state read there too, so a tile that skips a recomposition still gets fresh TalkBack actions.
2. **The thumbnail request has its memory key, not its size** (`MediaThumb.kt`, `MediaTile.kt`). The explicit
   `memoryCacheKey` lets a paused tile check the cache (3). The fetcher now reports `isSampled = false`: its result
   depends only on the key's size bucket, and a "sampled" 400 x 300 result was treated as too small for a 320 request
   and fetched again. An explicit `.size(thumbPx)` (instead of Coil's `ConstraintsSizeResolver`, 7.5% of main-thread
   time in the perf3 profile) was in every build up to fin and then dropped: with a known size Coil starts the request
   inside `AsyncImagePainter.onRemembered`, which moved that work into the node's first apply without saving any, and
   on its own it helped Classic flings a little and hurt Dot flings a little (A/B below).
3. **Thumbnail loads pause while the fast-scroller thumb moves** (`ThumbLoads`, `FastScroller.kt`; design 5.5: the
   grid may show placeholders; thumbnails for the landing position load first). Each drag frame shows a new page;
   loading every page only to drop it a frame later meant about 1,900 decodes per drag and 180 ms of main-thread GC
   waits. While paused, a tile shows a thumbnail already in memory or its placeholder. After 150 ms without moving,
   or on release, the tiles on screen start loading, six a frame from the top: switching every waiting tile to an
   image in one frame (b4 below) cost that frame 110 to 240 ms here. A release that jumps the grid to its landing row
   pauses the loads first, so the landing page comes in the same way (b6). Behaviour change: during a drag, pages that
   were never loaded stay as placeholders until the thumb rests.
4. **The search index keeps its library part across album edits** (`domain/Search.kt`, target 4). The sorted items,
   names, folder strings, date keys and screenshot flags depend only on the visible items and the zone; an album edit
   now only rebuilds the album overlay. `Albums.visibleItems` returns the same list for the same items and hidden set,
   so the reuse holds across recompositions. Host JVM, 16,800 items and 20 albums of 500: full build 5 ms, overlay
   1 ms.
5. **Album stores parse each file once at start** (`data/OrganizeStores.kt`, `settings/DurableJson.kt`). The damage
   check, the version read and the decode each parsed `virtual_albums.json` and `album_prefs.json`; now one parsed
   object serves all three (`JsonFileState.ofObject`). Host JVM, a 349 KB `virtual_albums.json`: 12 ms before, 4 ms
   after. The test installs have no virtual albums, so the start-up runs below cannot show this one. Behaviour change:
   an `album_prefs.json` that is valid JSON but not an object (an array) now counts as damaged and is moved to
   `.bak`, as `virtual_albums.json` already was.

Builds: base; b1 = changes 1 and 2; b2 = b1 with hardware thumbnails (rejected below); b4 = b1 with change 3, resuming
every tile at once; b5 = b4 with the ramped resume; b6 (fin) = b5 with the landing paused too; the branch = fin without
`.size()`; box = b4 with `SharedTransitionLayout` replaced by a `Box` (an experiment, not kept).

The emulator's data partition is 6 GB. With the full synthetic library, the media provider's thumbnail cache
(`Pictures/.thumbnails`, about 130 KB a thumbnail) outgrew it during these runs: at 100% the app crashed at start
(WorkManager could not create its database) and the provider stopped caching. The cache was emptied once before the
scroller set below, and from then on `ab.sh` empties it before every run (`AB_FRESH_THUMBS=1`); each run's warm-up
play fills it again for that flow. Results from before and after are not compared with each other.

**Tiles and the sized request, first set** (`fling`: 8 fast flings down and 8 up; base, b1 and b2 interleaved over 5
rounds; b1's first round was lost to an adb disconnect, so its rounds are 2 to 5).

| Fling, first set | base | b1 | b2 |
|---|---|---|---|
| WORK total, ms | 1703, 1766, 1612, 1713, 2923 (**1713**) | 1487, 1521, 1127, 1339 (**1413**) | 3066, 1580, 2633, 2108, 2721 (**2633**) |
| frames | 505, 446, 289, 426, 244 (**426**) | 459, 421, 403, 351 (**412**) | 330, 452, 441, 444, 443 (**443**) |
| WORK p50, ms | 2.5, 3, 3.4, 2.8, 6.2 (**3**) | 2.2, 2.6, 2, 2.9 (**2.4**) | 2.5, 1.8, 2.6, 2.4, 2.8 (**2.5**) |
| WORK p90, ms | 6.9, 7.9, 11.4, 8.5, 22.9 (**8.5**) | 6.8, 7.9, 6.2, 8 (**7.35**) | 22.8, 8.1, 16.5, 11.9, 16.3 (**16.3**) |
| WORK p99, ms | 14, 17.1, 49.4, 19.1, 116.9 (**19.1**) | 10.7, 17, 13.8, 17.1 (**15.4**) | 81.5, 28.6, 41.2, 30.3, 41.8 (**41.2**) |
| WORK max, ms | 23.2, 28.4, 58.9, 23.9, 248.8 (**28.4**) | 62.6, 21.2, 23.7, 28.6 (**26.15**) | 265.1, 45.4, 62.4, 48.2, 63.2 (**62.4**) |
| frames over 8.3 ms | 30, 38, 48, 46, 96 (**46**) | 27, 35, 23, 32 (**29.5**) | 98, 45, 85, 73, 92 (**85**) |
| frames over 16.7 ms | 2, 6, 17, 6, 38 (**6**) | 3, 6, 3, 4 (**3.5**) | 49, 11, 44, 28, 43 (**43**) |

b1 won all four paired rounds on WORK total (median 1,413 against 1,713 ms), with p90 7.3 against 8.5 ms and half as
many frames over 16.7 ms. b2 decoded the system thumbnail itself (`openTypedAssetFile` and `ImageDecoder` with the
hardware allocator, software for rotated ones) instead of `loadThumbnail`: its main-thread WORK was above b1's in all
four paired rounds (median 2,633 ms, p90 16.3 ms, 43 frames over 16.7 ms), so it was dropped. This set ran before the
thumbnail cache was emptied; the final comparison is below.

**Fast-scroller drag** (`scroller`: thumb down 2.5 s, rest, up 2.5 s; 5 interleaved rounds, values per round and the
median in bold). Every round drew at least as many frames in b4 and b5 as in base, so every drag grabbed the thumb.

| Scroller drag | base | b4 | b5 |
|---|---|---|---|
| WORK total, ms | 3574, 4163, 4058, 3728, 3853 (**3853**) | 3126, 3204, 3042, 2888, 3029 (**3042**) | 3218, 2953, 2924, 2808, 2938 (**2938**) |
| frames | 201, 145, 182, 181, 187 (**182**) | 268, 175, 277, 278, 275 (**275**) | 223, 273, 269, 280, 275 (**273**) |
| WORK per frame, mean ms | 17.8, 28.7, 22.3, 20.6, 20.6 (**20.6**) | 11.7, 18.3, 11, 10.4, 11 (**11**) | 14.4, 10.8, 10.9, 10, 10.7 (**10.8**) |
| WORK p90, ms | 54.8, 75.9, 59.8, 50.3, 56 (**56**) | 29.5, 39.2, 24.4, 25.7, 27.5 (**27.5**) | 30.2, 27.9, 29.2, 27.1, 28.1 (**28.1**) |
| WORK p99, ms | 76.6, 232.7, 121.2, 215.2, 162 (**162**) | 70.9, 105.4, 56.9, 58.4, 61.9 (**61.9**) | 70.5, 48.7, 53.8, 48.2, 53.7 (**53.7**) |
| WORK max, ms | 187.6, 345.6, 124.3, 249.7, 293.9 (**249.7**) | 236.4, 121.1, 163.8, 130.7, 108.2 (**130.7**) | 113.6, 60.1, 61.1, 54.4, 77.4 (**61.1**) |
| frames over 16.7 ms | 66, 65, 81, 57, 73 (**66**) | 70, 75, 73, 67, 74 (**73**) | 87, 76, 73, 64, 70 (**73**) |
| GCs | 12, 7, 13, 11, 11 (**11**) | 18, 14, 19, 20, 20 (**19**) | 17, 18, 17, 19, 18 (**18**) |
| main thread waiting on GC, ms | 86, 287, 177, 109, 287 (**177**) | 56, 54, 86, 111, 62 (**62**) | 80, 94, 58, 45, 64 (**64**) |
| thumbnail loads | 1620, 1105, 1929, 2095, 2261 (**1929**) | 315, 281, 332, 377, 378 (**332**) | 85, 85, 85, 85, 85 (**85**) |

b5 against base: WORK per frame halves (20.6 to 10.8 ms) and the drag draws half as many frames again (182 to 273
over the same gesture), p99 falls from 162 to 54 ms, the worst frame from 250 to 61 ms, GC waits from 177 to 64 ms,
and loads from about 1,900 to the 85 tiles of the two landing pages. The count of frames over 16.7 ms did not move,
because the drag now draws more frames and each still composes a whole new page of tiles: what remains is
`measureAndLayout` composing that page (about three quarters of the main-thread work), the date headers' text
measure (about 6%) and GC suspends. b4 against b5: the same per-frame cost, but b4's worst frame in every round
(108 to 236 ms) was a resume frame, where every waiting tile switched to an image at once (`AsyncImagePainter`
remembers inside it); b5's worst frames (54 to 114 ms) hold no such switch. b6 differs from b5 only when the thumb
rested before the release, which this flow never does. b1 alone did not move the scroller (an earlier 5-round set:
WORK median 3,511 ms against 3,580 ms for base).

**Stop-and-go drag** (`scroller_stops`: the thumb dragged down in four legs with a 400 ms rest after each, as someone
hunting for a month does, through `Touch.java`; 3 interleaved rounds).

| Stop-and-go drag | base | b5 | b6 |
|---|---|---|---|
| WORK total, ms | 1319, 1185, 1272 (**1272**) | 705, 630, 747 (**705**) | 762, 591, 497 (**591**) |
| frames | 221, 194, 211 (**211**) | 203, 204, 201 (**203**) | 175, 207, 214 (**207**) |
| WORK per frame, mean ms | 6, 6.1, 6 (**6**) | 3.5, 3.1, 3.7 (**3.5**) | 4.4, 2.9, 2.3 (**2.9**) |
| WORK p90, ms | 15.6, 23.6, 19.6 (**19.6**) | 8.3, 6.4, 8.4 (**8.3**) | 12.6, 7.9, 5.9 (**7.9**) |
| WORK p99, ms | 106.1, 66.9, 50.2 (**66.9**) | 17.1, 14.5, 21.6 (**17.1**) | 23.8, 13.3, 13.2 (**13.3**) |
| WORK max, ms | 129.8, 85.7, 115.3 (**115.3**) | 128.2, 137.1, 158.2 (**137.1**) | 30.6, 22.5, 16.3 (**22.5**) |
| frames over 16.7 ms | 20, 29, 27 (**27**) | 3, 1, 4 (**3**) | 8, 1, 0 (**1**) |
| main thread waiting on GC, ms | 55, 50, 22 (**50**) | 5, 6, 4 (**5**) | 7, 6, 1 (**6**) |
| thumbnail loads | 568, 685, 649 (**649**) | 206, 196, 185 (**196**) | 161, 144, 125 (**144**) |

Here each of the four rests loads the page under the thumb, so most of these loads are real work, not waste. b5 still
had one bad frame per drag, 128 to 158 ms: on release the grid jumps to the first row of the month (design 5.5), and the
loads were already open after the last rest, so the whole landing page switched to images in one frame. b6 pauses the
loads for a landing that moves the grid and ramps that page in too: its worst frame is 16 to 31 ms, and frames over 16.7
ms drop from 27 (base) to 1. b6 is the branch.

**SharedTransitionLayout** (target 3, design 10.4). Every shared element in the app flies between two `NavHost`
destinations: grid tile and viewer page (`MediaTile`, `ViewerTransition`), memory card and memory viewer
(`MemoryCard`), face and person page (`PeopleUi`). Both ends of a shared element must sit inside one
`SharedTransitionLayout`, so it cannot be scoped narrower than the `NavHost` without taking the viewer (and the
memory and person pages) out of navigation into an overlay, a rewrite of the `Routes` shell. Before deciding that,
the cost was measured again on the round 4 tiles: b4 against the same build with a `Box` in its place (no hero, no
lookahead), 5 interleaved fling rounds and 3 viewer-open rounds.

| Fling, SharedTransitionLayout vs Box | b4 | box |
|---|---|---|
| WORK total, ms | 1534, 1733, 1750, 1666, 1846 (**1733**) | 1606, 1672, 1432, 1761, 1773 (**1672**) |
| frames | 413, 356, 377, 389, 418 (**389**) | 334, 412, 400, 382, 402 (**400**) |
| WORK per frame, mean ms | 3.7, 4.9, 4.6, 4.3, 4.4 (**4.4**) | 4.8, 4.1, 3.6, 4.6, 4.4 (**4.4**) |
| WORK p90, ms | 8, 11.1, 10.9, 9, 10.5 (**10.5**) | 10.9, 9.4, 7.6, 10.8, 9.8 (**9.8**) |
| WORK p99, ms | 19.6, 33.4, 22, 28.1, 24.5 (**24.5**) | 27, 19.7, 25.4, 27.4, 21.8 (**25.4**) |
| WORK max, ms | 33.2, 36.6, 37.5, 48.1, 30.6 (**36.6**) | 50.8, 43.1, 30.8, 59.3, 52.4 (**50.8**) |
| frames over 16.7 ms | 6, 16, 12, 11, 14 (**12**) | 17, 6, 6, 16, 12 (**12**) |

| Viewer open and back, 4 times | b4 | box |
|---|---|---|
| WORK total, ms | 431, 466, 401 (**431**) | 241, 282, 302 (**282**) |
| WORK p90, ms | 4.9, 6.1, 4 (**4.9**) | 1.7, 3.1, 3.1 (**3.1**) |
| WORK p99, ms | 17.6, 16, 15.7 (**16**) | 16.1, 14.4, 15.5 (**15.5**) |
| WORK max, ms | 24.5, 20, 17.2 (**20**) | 16.3, 16, 19.6 (**16.3**) |
| frames over 16.7 ms | 3, 2, 1 (**2**) | 0, 0, 2 (**0**) |

In the fling the two cannot be told apart: WORK per frame 4.4 ms in both, box ahead in 3 rounds of 5, p99 and the
worst frame no better. So the lookahead pass costs nothing measurable while scrolling on the round 4 tiles (perf3's
3-of-5 result on the old tiles was the same kind of tie). What the layout does cost is the hero itself: about 150 ms of
main-thread work over four opens and closes (about 37 ms per round trip, spread over the frames of each flight) and
one to three frames over 16.7 ms, which the `Box` build saves only by not flying the photo (it falls back to the
route's own transition). Decision: keep `SharedTransitionLayout` around the `NavHost` (design 7.1 asks for the
flight); the integrator need not change `Routes`.

**Final against base, Classic** (base against b6 = fin; cache emptied before every run; 5 fling rounds, 3 rounds of the
others).

| Fling, final | base | fin |
|---|---|---|
| WORK total, ms | 2089, 2026, 1607, 2476, 1649 (**2026**) | 1785, 1399, 1725, 2041, 1810 (**1785**) |
| frames | 442, 433, 401, 445, 364 (**433**) | 410, 385, 404, 416, 369 (**404**) |
| WORK per frame, mean ms | 4.7, 4.7, 4, 5.6, 4.5 (**4.7**) | 4.4, 3.6, 4.3, 4.9, 4.9 (**4.4**) |
| WORK p90, ms | 10.6, 10.5, 7.8, 12.5, 10.4 (**10.5**) | 9.7, 8.6, 9.5, 10.1, 11.1 (**9.7**) |
| WORK p99, ms | 28.3, 29, 17.1, 34.6, 22.5 (**28.3**) | 24, 17.1, 22.2, 30.1, 37.1 (**24**) |
| WORK max, ms | 44, 39.9, 28.5, 47.5, 29.2 (**39.9**) | 32.3, 22.3, 46, 53.6, 82.3 (**46**) |
| frames over 8.3 ms | 65, 68, 37, 91, 60 (**65**) | 47, 41, 54, 59, 57 (**54**) |
| frames over 16.7 ms | 19, 11, 5, 23, 9 (**11**) | 10, 4, 10, 14, 18 (**10**) |
| main thread waiting on GC, ms | 40, 42, 37, 83, 35 (**40**) | 56, 50, 57, 63, 50 (**56**) |

The fling gain is smaller here than in the first set: fin won 3 rounds of 5 (median WORK 2,026 to 1,785 ms, per frame
4.7 to 4.4 ms, p90 10.5 to 9.7 ms, p99 28.3 to 24.0 ms); with the first set, 7 of 9 paired rounds. The worst frame did
not improve (46 against 40 ms), nor did GC waits (56 against 40 ms). Inside the slow frames, `Compose:recompose` and
`measureAndLayout` went down in 4 rounds of 5 (`Record View#draw()` in 3), and `Compose:applyChanges` doubled (about 230
to 430 ms per run): with a known size, Coil starts each request inside `AsyncImagePainter.onRemembered` (92 to 145 ms
per run) to answer from the memory cache in the same frame. Base did that work inside measure instead, when
`ConstraintsSizeResolver.setConstraints` resumed the request (7.5% of main-thread time in the perf3 profile), so this
part moved rather than shrank. Main-thread CPU over the whole trace, which counts both: base 1,763, 1,833, 1,593, 2,086,
1,569 ms, fin 1,553, 1,324, 1,614, 1,850, 1,512 ms (lower in 4 rounds of 5, median 12% lower).

| Viewer open and back, 4 times | base | fin |
|---|---|---|
| WORK total, ms | 511, 393, 417 (**417**) | 429, 412, 398 (**412**) |
| WORK p90, ms | 6.4, 4.5, 4.5 (**4.5**) | 5.2, 5.2, 4.6 (**5.2**) |
| WORK p99, ms | 26.6, 12.9, 14.5 (**14.5**) | 18.3, 13.1, 14.6 (**14.6**) |
| WORK max, ms | 46.2, 16.8, 25 (**25**) | 22.6, 16.4, 19 (**19**) |
| frames over 16.7 ms | 6, 1, 2 (**2**) | 3, 0, 1 (**1**) |

| Long press, drag, 3 taps | base | fin |
|---|---|---|
| WORK total, ms | 127, 134, 122 (**127**) | 132, 132, 133 (**132**) |
| WORK p99, ms | 8.2, 8.5, 9.8 (**8.5**) | 10.9, 9.7, 8.8 (**9.7**) |
| WORK max, ms | 10, 11.9, 10.1 (**10.1**) | 11.5, 13.1, 12.7 (**12.7**) |
| frames over 8.3 ms | 1, 2, 2 (**2**) | 3, 3, 3 (**3**) |

Viewer open and close and selection did not change. Cold start did not change either: Fully drawn, median of 5
interleaved, 219 ms (196 to 559) for base and 220 ms (182 to 239) for fin; Displayed 174 ms for both.

| Pinch out, out, in, in (from 4 columns) | base | fin |
|---|---|---|
| WORK total, ms | 229, 193, 192 (**193**) | 264, 191, 161 (**191**) |
| WORK p99, ms | 21.1, 26.2, 11.6 (**21.1**) | 27.4, 25.4, 11.8 (**25.4**) |
| WORK max, ms | 30, 27.7, 33.5 (**30**) | 30, 28.3, 35.9 (**30**) |
| frames over 16.7 ms | 2, 2, 1 (**2**) | 4, 2, 1 (**2**) |

Pinch did not change either.

**The request size alone** (fin against the branch, which is fin without `.size(sizePx)`; every run from 4 columns,
5 interleaved rounds in each look):

| Fling, Classic | fin (sized) | branch (no size) |
|---|---|---|
| WORK total, ms | 1568, 2142, 1610, 1740, 1583 (**1610**) | 1828, 1935, 1622, 2159, 1740 (**1828**) |
| main-thread CPU, ms | 1418, 1759, 1540, 1563, 1409 (**1540**) | 1622, 1669, 1561, 1623, 1523 (**1622**) |
| WORK p99, ms | 19.7, 35.1, 20.7, 22.2, 17.5 (**20.7**) | 18.1, 24.5, 14.1, 34, 24.4 (**24.4**) |
| WORK max, ms | 52.1, 57.1, 27.2, 43.3, 53.1 (**52.1**) | 22.6, 60, 30.5, 55.7, 35.1 (**35.1**) |
| frames over 16.7 ms | 8, 18, 10, 8, 7 (**8**) | 6, 13, 3, 19, 11 (**11**) |
| main thread waiting on GC, ms | 43, 66, 21, 64, 41 (**43**) | 62, 51, 44, 84, 47 (**51**) |

| Fling, Dot | fin (sized) | branch (no size) |
|---|---|---|
| WORK total, ms | 1743, 1525, 1790, 1485, 2280 (**1743**) | 1349, 1564, 1678, 1514, 1909 (**1564**) |
| main-thread CPU, ms | 1458, 1477, 1642, 1376, 1943 (**1477**) | 1310, 1410, 1484, 1431, 1664 (**1431**) |
| WORK p99, ms | 21.6, 14.9, 18.3, 19, 26.2 (**19**) | 15.6, 16, 19, 16.9, 26.2 (**16.9**) |
| WORK max, ms | 52, 25, 34.7, 29.1, 65.3 (**34.7**) | 19.7, 25.2, 35.8, 29.4, 41.9 (**29.4**) |
| frames over 16.7 ms | 11, 1, 7, 7, 17 (**7**) | 3, 3, 7, 5, 19 (**5**) |
| main thread waiting on GC, ms | 72, 31, 71, 52, 69 (**69**) | 40, 40, 56, 66, 54 (**54**) |

Classic: fin ahead in 4 rounds of 5 on main-thread CPU (median 5% lower) and on p99, but with the worse median worst
frame (52 against 35 ms). Dot: the branch ahead in 4 rounds of 5 on CPU (3% lower) and on every tail number. A small
gain in one look, a small loss in the other and a worse worst frame in both: dropped. The scroller and stop-and-go sets above were taken with the size in
place; the pause and the ramp do not depend on it, but those flows were not re-run without it.

**Dot look** (both builds switched with `measure.py look Dot`; every run starts at 4 columns; 5 interleaved rounds).

| Fling, Dot | base | fin |
|---|---|---|
| WORK total, ms | 1643, 1991, 1311, 1700, 1635 (**1643**) | 1717, 1714, 2060, 2080, 1443 (**1717**) |
| frames | 495, 418, 343, 417, 431 (**418**) | 485, 432, 298, 456, 436 (**436**) |
| WORK per frame, mean ms | 3.3, 4.8, 3.8, 4.1, 3.8 (**3.8**) | 3.5, 4, 6.9, 4.6, 3.3 (**4**) |
| WORK p90, ms | 7, 11.2, 7.9, 9, 7.9 (**7.9**) | 7.1, 9.2, 15, 10.3, 7.2 (**9.2**) |
| WORK p99, ms | 18.8, 31.9, 24.9, 19, 18.8 (**19**) | 22, 30.4, 80.4, 28.4, 13.5 (**28.4**) |
| WORK max, ms | 35.8, 49.8, 31.5, 27.6, 28.3 (**31.5**) | 51.4, 45.2, 90.3, 53.1, 22.5 (**51.4**) |
| frames over 16.7 ms | 7, 17, 9, 7, 8 (**8**) | 8, 13, 24, 25, 2 (**13**) |

In Dot the tiles bring no fling gain: base ahead in 3 rounds of 5 on WORK (median 1,643 against 1,717 ms) and on the
tail (p99 19 against 28 ms, 8 against 13 frames over 16.7 ms), main-thread CPU over the trace 1,566 against 1,584 ms
(fin lower in 2 rounds). The same shift as in Classic shows in every round (`Compose:applyChanges` 305 to 594 ms against
168 to 281 ms, `AsyncImagePainter.onRemembered` 65 to 248 ms), while `Compose:recompose` went down in 3 rounds and
`measureAndLayout` in 2. Why Dot gains nothing while Classic gains about 12% is not clear from these traces: before,
both looks ran the same three animations per tile, the Dot tile draws its selection and layer (`drawDotSelection`,
`dotTileLayer`) in the same places as before, and the spread between rounds (base 1,311 to 1,991 ms) is as large as the
difference. Fin's third round drew 298 frames against 430 to 490 in the others and holds its 86 and 90 ms frames. Read
together: the tile work is a small gain in Classic and none in Dot; it is not a fling fix.

| Scroller drag, Dot | base | fin |
|---|---|---|
| WORK total, ms | 3528, 3364, 3357, 3413, 3466 (**3413**) | 2572, 2703, 2574, 2589, 2659 (**2589**) |
| frames | 229, 273, 220, 234, 236 (**234**) | 289, 288, 287, 290, 286 (**288**) |
| WORK per frame, mean ms | 15.4, 12.3, 15.3, 14.6, 14.7 (**14.7**) | 8.9, 9.4, 9, 8.9, 9.3 (**9**) |
| WORK p90, ms | 45.9, 40.9, 42.2, 42.6, 49.3 (**42.6**) | 24.9, 25.4, 23.4, 26.6, 27.6 (**25.4**) |
| WORK p99, ms | 84.5, 90.8, 121.3, 76.7, 73.2 (**84.5**) | 41.8, 53.9, 56.5, 51.4, 51.9 (**51.9**) |
| WORK max, ms | 112.9, 121.6, 233.9, 101.8, 102.6 (**112.9**) | 50.4, 61.3, 59.3, 57.7, 82.9 (**59.3**) |
| frames over 16.7 ms | 69, 59, 57, 71, 71 (**69**) | 63, 68, 64, 63, 64 (**64**) |
| main thread waiting on GC, ms | 136, 60, 80, 25, 93 (**80**) | 41, 41, 45, 60, 45 (**45**) |
| thumbnail loads | 1203, 1096, 1150, 1194, 978 (**1150**) | 81, 81, 81, 81, 81 (**81**) |

The scroller pause holds in Dot, every round: WORK per frame 14.7 to 9.0 ms over 23% more frames, p99 85 to 52 ms, the
worst frame 113 to 59 ms, GC waits 80 to 45 ms, loads 1,150 to the 81 tiles of the two landing pages.

**Main thread over 16.7 ms elsewhere** (target 5; fin only, 2 traced runs each, Classic):

- Tab switches (`tabs`): at most one frame over 16.7 ms per run (15 to 19 ms, `Compose:recompose` 5 to 10 ms as a tab
  first composes).
- Settings (`settings`): one frame per run of 50 and 72 ms, almost all `measureAndLayout`, when the Settings home first
  composes. That screen's App look card draws five live previews of 36 thumbnails each (`HomeLookCard`,
  `LookPreviewTiles(count = PREVIEW_ITEMS * 3)`), 180 image nodes in that one frame; see the experiment below.
- Viewer (`viewer`: swipes, info sheet, swipe down): one or two frames over 16.7 ms per run (18 and 31 ms):
  `Compose:recompose` up to 13 ms on a page change and `Compose:onForgotten` up to 9 ms as a page leaves.
- Cold start and viewer open: above.
- Dot (fin, 2 runs each): the Settings open frame is 43 and 51 ms, the same `measureAndLayout` frame; the shutter
  (`dotShutter`) reads its blades only while drawing and shows no cost of its own. Viewer open and back four times: 392
  and 694 ms of WORK; the second run had two frames of 52 and 57 ms on its first open (`Compose:recompose` 15 to 24 ms,
  `Compose:onForgotten` 10 ms), the other run none over 18.4 ms. The Dot header reveal plays once per grid as it first
  shows, inside the start of each trace that `ab.sh` skips, so these runs say nothing about it (not measured).

**Settings open experiment** (a local build of fin whose App look card previews draw no tiles, `count = 0`, never
committed; 3 interleaved rounds in Dot):

| Settings and back x3, Dot | fin | exp |
|---|---|---|
| WORK total, ms | 350, 252, 240 (**252**) | 242, 231, 224 (**231**) |
| WORK max, ms | 58.3, 49.3, 40.3 (**49.3**) | 17.1, 19.1, 18.1 (**18.1**) |
| frames over 16.7 ms | 3, 2, 3 (**3**) | 1, 1, 1 (**1**) |

The five previews (36 thumbnails each) are the Settings open frame: without them its worst frame is 17 to 19 ms instead
of 40 to 58 ms. That screen is not perf4's; the request to its owner is in the round 4 report (fewer preview tiles, or
previews that compose a few at a time after the first frame).

Not measured in round 4: the phone (S24) itself; TalkBack with a real screen reader (the tile semantics were read from
UI dumps only: every tile still carries its "Photo, <date>" description); the Dot header reveal; a real finger on the
scroller (all drags are injected). The shared-element flight was checked by eye on a screen recording (tile to viewer
and back, Classic and Dot), not measured.

## Formats: the library query (formats, 25 Dec 2026)

`feat/formats` lists untyped photos and videos too (docs/FORMATS.md), so every library read (the index's id pass,
fetch and first build, the Trash, plain reads, the Cleanup scanner) asks for more than `media_type IN (1, 3)`. Library:
15,000 photos and 1,800 videos (`make_library.py`) plus 3,000 non-media files in `Download` (1,500 untyped `.bin`,
1,500 `.txt` documents) for the untyped half to look past. Before = main `a15acaa` (`.ibase`), after = `feat/formats`
(`.ifix`), release builds side by side, speed-compiled. Reloads: the app open on the grid while a `DCIM/Perf` photo
is favourited and unfavourited 6 times, 2.5 s apart, traced (`atrace -a`), 3 interleaved rounds, so 18 reloads per
build (`tmp/perf/reloads.py`, a local script, not kept).

What was tried, in order (medians of the 18 reloads unless marked):

| Read | Index.ids.query | Index.fetch.query | Index.sync |
|---|---|---|---|
| main: `media_type IN (1, 3)` | 26.4 to 27.0 ms | 3.3 to 4.3 ms | 48.9 to 54.9 ms |
| One selection, `IN (1, 3) OR (media_type = 0 AND ...)` (traced starts only) | 258 and 74 ms (main 33 and 11) | | |
| One selection, `IN (0, 1, 3) AND (media_type != 0 OR ...)` (traced starts only) | 50 and 507 ms (main 15 and 13) | | |
| Two queries, one after the other | 35.6 ms | 4.9 ms | 65.4 ms |
| Two queries side by side | 28.8 ms | 5.1 ms | 57.7 ms |
| Side by side, untyped half skipped for a minute after a read found none (kept) | 27.0 ms (main 27.0 in the same rounds) | 4.1 ms (main 4.3) | 55.2 ms (main 54.9) |

A single selection that holds both halves changes MediaStore's plan for the whole query (its own visibility filter is
ANDed on top); traced cold starts were too noisy for a median (main itself ranged from 7 to 465 ms while the emulator
swapped), but every one was several times main's. The kept read runs main's query unchanged and the untyped one on a
helper thread, and skips the untyped one for 60 s after a whole read found no untyped row (`UntypedGate`): stock
Android shows an app no untyped rows but its own, so on most phones the untyped query only runs about once a minute.

Cold starts with the kept read (`index_runs.py`, 5 interleaved rounds; "no saved index" = `pm clear` first; the
first build of the schema-2 index happened in a warm-up start):

| Metric | main | feat/formats, saved index | feat/formats, no saved index |
|---|---|---|---|
| Fully drawn, median (range) | 282 ms (239 to 888) | 282 ms (250 to 324) | 255 ms (213 to 298) |
| Displayed (am start -W), median (range) | 201 ms (174 to 542) | 229 ms (189 to 235) | 188 ms (170 to 233) |
| Total PSS 8 s after start, median | 100 MB | 87 MB | 130 MB |

An earlier run of 5 rounds (with the first, slower single-query read) gave fully drawn 372 / 281 / 245 ms and
displayed 198 / 224 / 187 ms. Fully drawn (the grid on screen) did not move. Displayed with a saved index was about
25 ms later in both runs, so a third run of 10 rounds followed (same builds, the library made again, no junk files).
Paired by round, the branch with a saved index was faster than main in 7 of 10 rounds for Displayed (177 to 372 ms
against 247 to 329 in the first six) and in 7 of 10 for Fully drawn; its medians (337 and 468 ms against 304 and
438) come from the last rounds, where the emulator was swapping (185 MB free, 740 MB of swap) and both builds took 1
to 3 s. The 25 ms did not repeat; no regression is shown, and none is ruled out below that noise. Not measured: the phone itself, and a library that really has untyped rows (the
emulator's MediaStore shows the app none).

## Round 5: video autoplay and the preview strip (viewer3, 25 Dec 2026)

Same library, method and emulator as round 4. Base = main `447e46b`; fix = the branch; off = the branch with the
Preview strip switch off by default (autoplay and settings changes only). `dumpsys gfxinfo` per flow (`measure.py run`,
one run per build per round, three interleaved rounds), plus `ab.sh` traces (two rounds). New flows: `viewer_swipes`
(open the first photo, six pager swipes, back) and `strip_drag` (open, two slow drags and two flings on the strip,
back). On this emulator most frames miss the deadline in every build, and a round can swing a lot (base `viewer_open`
janky frames 101, 150, 106 in one set), so compare the builds side by side, not with other rounds.

The strip went through three versions; each was measured against base in its own interleaved set (medians of three
rounds; frames / janky / p90 / p99 / slow UI thread). Version 3 is commit `7d420dd`; the cleanup commits after it
(simplify pass) were not measured again.

| Flow | Strip version | Base | fix | off |
|---|---|---|---|---|
| viewer_open | 1: expands the bottom chrome as it shows | 205 / 153 / 93 / 117 / 72 | 268 / 181 / 93 / 150 / 90 | 229 / 146 / 81 / 113 / 77 |
| | 2: fades in a fixed slot | 228 / 142 / 85 / 113 / 62 | 236 / 157 / 93 / 150 / 76 | 221 / 139 / 85 / 117 / 64 |
| | 3: 2, plus the follow and slot below | 261 / 106 / 69 / 105 / 42 | 254 / 146 / 77 / 117 / 63 | |
| viewer_swipes | 1 | 206 / 110 / 69 / 93 / 43 | 213 / 96 / 69 / 89 / 43 | 198 / 112 / 69 / 101 / 40 |
| | 2 | 213 / 93 / 73 / 133 / 39 | 201 / 107 / 97 / 150 / 48 | 199 / 100 / 81 / 150 / 39 |
| | 3 | 224 / 81 / 69 / 113 / 37 | 229 / 79 / 61 / 150 / 26 | |
| strip_drag (fix only, 3 runs, version 2) | | | 289 / 153 / 85 / 150 / 63 | |

Version 3's first fix swipe round (156 / 149 / 150 / 250 / 86, the first run after the reinstall) is in its median
and is an outlier. Traces, main-thread WORK total per run:

| Flow | Version | Base | fix |
|---|---|---|---|
| viewer_swipes | 2 | 268, 256 ms | 390, 363 ms |
| | 3 | 289, 335 ms | 417, 388 ms |
| viewer_open | 2 | 436, 480 ms | 463, 543 ms |
| | 3 | 423, 369 ms | 439, 465 ms |

What changed:

1. **Autoplay** (`VideoAutoplay.kt`). One `videoAutoplayMode` (Off, Muted by default, With sound). A muted video takes
   no audio focus (`setAudioAttributes(..., handleAudioFocus = false)`; unmute asks for it). Checked with `dumpsys
   audio`: while a video autoplayed muted, the focus stack was empty; after Unmute the app held `GAIN` with
   `USAGE_MEDIA` / `CONTENT_TYPE_MOVIE`. off tracks base in both sets it ran in (versions 1 and 2), so autoplay costs nothing measurable.
2. **Version 1 to 2.** The strip shows once the open transition ends. Expanding the bottom chrome for it laid the chrome
   out again on every frame of the expand (open: 268 frames against 205). Version 2 keeps the strip's room and only
   fades it.
3. **Version 2 to 3.** The strip followed a pager swipe with `requestScrollToItem` on every frame, which measures the
   whole row again. Now a step under one item moves the laid-out items (`dispatchRawDelta`: no measure, and no scroll
   in progress, so it is never taken for a strip drag); jumps and a strip not in the layout still set the position.
   The strip's visibility is read in its own slot, so the end of the open recomposes only the slot. Checked on screen:
   after the first swipe, slow swipes, six fast swipes and one back, a tap two items over and a strip drag, the item
   under the ring was the page shown each time.
4. **Strip thumbnails** use the grid's size bucket and memory key, so around the opened photo they are memory hits:
   thumbnail loads per swipe trace were 23 to 24 in both builds.

Verdict: with the strip on, the viewer is still a little worse than main here. On open, version 3 has no long frames
but more janky frames (146 against 106). On swipes, janky frames and p90 are level, but p99 and the trace WORK are
higher (about 90 ms more per run), mostly one long frame per run (below). With the strip off (off) the viewer
matches main, so the switch (Settings > Viewer > Preview strip) is the way out.

Not measured in round 5: the S24; music from another app carrying on during muted autoplay (the emulator has no
second player); TalkBack reading the strip and the mute state; the strip under a real finger.

## Remaining suspects

1. **Fast-scroller drag.** Round 4 pauses thumbnail loads during the drag and ramps them in when the thumb rests:
   per-frame WORK halved and the worst frames went from 250 to 61 ms. Each drag frame still composes a whole new
   page of tiles (`requestScrollToItem`), about 10 ms of WORK per frame here, with date-header text measure and GC
   suspends inside. Next: cache the header text layouts (below), or compose fewer tiles per frame while the thumb
   moves fast.
2. **Per-tile composition during flings.** Round 4 made the tile one node with no per-tile animation coroutines and
   read `selecting` inside the semantics block (a small gain in Classic, none in Dot); a sized request only moved
   Coil's request start from measure into the node's first apply, so it was dropped. Still open: the
   date headers' `Text` measure (`TextStringSimpleNode::measure`: about 6% of a scroller drag, about 50 ms over a
   16-fling run); a `TextMeasurer` cache keyed by label and style would remove most of it.
3. **SharedTransitionLayout lookahead** (design 10.4). Measured again in round 4: no fling cost against a `Box` (5
   rounds, WORK per frame 4.4 ms in both); the hero flight costs about 37 ms of main-thread work per open and close.
   Kept around the `NavHost`; the 10.4 fallback (an overlay hero) is only worth it if S24 traces disagree.
4. **Thumbnail decode volume.** A fast fling decodes 1,400 to 1,900 400 px thumbnails and causes 10 to 15
   NativeAlloc GCs. A bounded lane was tried and dropped: at most 4 loads at once, with a cancelled load signalled
   to the provider. Over 3 interleaved fling rounds and 2 fast-scroller rounds it did not lower main-thread WORK
   (fling median 2,370 ms with the lane, 2,157 ms without). It did not shorten the time until the last tile fills
   after the gesture either: 0.4 to 1.0 s either way, plus one 2.6 s outlier without the lane. Each load was faster
   with the lane (scroller p50 23 ms against 432 ms), only because loads no longer queue in the media provider. Round 4
   tried hardware bitmaps (rejected: more main-thread WORK than without them in every paired fling round) and paused loads during scroller drags
   (kept). Still open: a smaller decode while flinging fast, prefetch.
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
10. **A long disposal frame with the strip on** (round 5). Three of the five fix `viewer_swipes` traces have a 40 to 50
    ms frame that is almost all `Compose:onForgotten`, besides the close frame; none of the four base traces has one.
    The one kept fix trace (version 3) has a single long frame instead, the close, 0.7 s after BACK: 41.9 ms
    (`applyChanges` 28.7, `onForgotten` 12.9), of which the main thread ran 5.9 ms and slept the rest, in three waits
    of about 12 ms: in that close frame something being disposed waits instead of working. The separate
    `onForgotten` frames in the other traces were not split into running and waiting time. The bottom chrome's
    `AnimatedVisibility` also drops the strip (20 or so thumbnails in a LazyRow) whenever the chrome hides (tap to
    hide, sheet, leaving), and composes it again when the chrome shows. Next: a kept base trace of the same flow and
    `sched_wakeup` events to name the thread the main thread waits for, and a strip kept composed (alpha only) while
    the chrome is hidden.
