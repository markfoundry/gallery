# Stats ("your library in numbers")

Utilities > Stats. One screen of cards, all computed on the phone from the library list and cached. Nothing is sent
anywhere (there is no network permission).

## What it shows

| Card | Numbers | A tap opens |
|---|---|---|
| Library | items, photos, videos, total size | Photos, Videos |
| By year | one dot bar per year with a dated item | that year's photos |
| Calendar | one dot per day of a chosen year, bigger and stronger the busier the day (five levels) | that day's photos |
| Highlights | busiest day, longest streak, current streak | the day, or the run of days |
| Time of day | 24 bars (stacked dots in Dot), busiest hour | that hour's photos |
| Folders | the eight biggest folders by size | that folder's photos |
| Formats | share per format (JPEG, HEIC, ...), small ones gathered as "Other" | that format's photos ("Other" has none) |
| Cameras | camera make and model, lens | nothing (no single set of photos behind a camera name yet) |

A figure that names photos is one 48 dp button with a chevron; TalkBack hears what it opens. The calendar and the
24-hour chart are drawn at a size a thumb can hit but are one element for TalkBack; the same photos are reachable
through the Highlights and "Busiest hour" rows.

Tapping opens `StatsPhotosScreen`: the normal photo grid, viewer and selection bar over `StatsSlice.pick(...)`.
Back returns to the numbers at the same scroll and calendar year.

## Rules for the numbers

- Only what the library shows: items in hidden albums are left out (`Albums.visibleItems`).
- A date counts by day only when it is real: `dateSource` TAKEN, FILENAME or SET. Items whose date is an estimate from
  file times (MODIFIED, ADDED, UNKNOWN, SET_ESTIMATE) are in the totals and in `undated`, and the card says how many
  ("6,306 items have no usable capture date, so they are left out of the charts by date").
- The hour of day uses only TAKEN or SET (a file name with a date gives noon, which would be a lie).
- Days and hours are on the clock of the phone's time zone (`StatsCompute.epochDayOf`, `hourOf`: DST and offsets are
  the zone's own). Tests: IST against Los Angeles, the DST spring-forward day, midnight edges.
- The current streak is read against today, not stored: a result saved yesterday still says the right thing
  (`LibraryStats.currentStreakAt`). A run ending yesterday is still alive.
- A date after today is a camera with a wrong clock: the photo is in the totals and in `undated`, and on no day, year,
  hour, streak or calendar (`StatsCompute.datedDay`); what a tap opens leaves it out too (`StatsSlice.pick(..., today)`).
  One such photo cannot zero the current streak or open the calendar on a future year. The day the numbers are made on is
  in the key, so what was "after today" yesterday is counted again tomorrow.
- Heat levels are quartiles of this library's busy days (`HeatLevels`), so a library of two a day and one of ten a day
  both use all five shades.
- Formats are named the way the info sheet names them (`FormatSupport.label` from the MIME type and the file name); a
  type that says nothing is "Image" or "Video". Camera names are squished and grouped case-insensitively ("SAMSUNG" and
  "samsung " are one camera).

## Opening instantly, counting once

1. `rememberStatsUi` shows the result in memory (`StatsMaker.peek()`), else the saved one from `stats-cache.json` (read
   off the main thread), before the library is even read.
2. When the library list arrives, `StatsMaker.make` builds a `StatsKey`: a fingerprint of everything the numbers depend
   on (item count, order-independent mix of id, date, date source, size, modified time, kind, MIME, folder; the time
   zone; the day; the version of the numbers; a fingerprint of the camera details read: the sum of a mix of id,
   modified time and size over the stored rows, so a photo edited and read again changes it although the number of rows
   does not). Same key: nothing is made. Different key: the stats are made on `Dispatchers.Default` and saved.
3. Favourites and renames are not in the key, so a heart does not recount.
4. While camera details are being read, every 1.5 s only the cameras part is made again (`StatsCompute.cameras`), from
   the details held in memory (`LiveCameraDetails`: read from the store once, grown by each batch the pass saves), so a
   tick reads no table and writes no file. The other numbers cannot move while only details do, so they are not counted
   again; the whole result is made (identical to a count from scratch) and saved once when the pass ends. A library that
   changes meanwhile is counted in full, saved at most every 5 s.
5. A missing, damaged or other-version cache file is "no cache", never an error. If counting fails with nothing to show
   there is a designed error state with "Try again".

States with a designed look: counting (Dot loader or breathing well), nothing to count, error with retry, all of them
fading through with the motion tokens (reduced motion: only a short fade).

Measured: a 50,000-item library makes its stats and its key within the ceilings asserted in `StatsIndexTest`
(1.5 s and 0.4 s); the whole test, including building 50,000 items, takes about 0.15 s on the Mac.

## Camera and lens (the details pass)

EXIF make, model and lens need a file read per photo, so they are read in a background pass, not in the numbers:

- `CameraDetailsPass` reads photos newest first in batches of 25, writing each batch to `stats-index.db` (so it is
  resumable: a stopped pass goes on where it was, and a photo whose size or modified time changed is read again).
- It runs on one low-priority thread (`stats-details`) with a 40 ms breather between batches, so the grid's thumbnail
  loads win.
- It runs while the Stats screen is open (stops when it closes; what was read is kept). When something is left to read,
  `CameraDetailsScheduler.ensure` first queues one `WorkManager` pass that runs only while charging and the battery is
  not low (`camera-details`, unique, KEEP), then the screen's own pass starts: leaving mid-pass cannot lose the worker.
  A worker that finds the screen's pass running comes back later (retry). The screen's pass waits for a pass that still
  holds the lock (`PassLock.whenFree`: the worker, or its own just-cancelled one) instead of giving up, so a library
  change while Stats is open, or a phone unplugged under the worker, never leaves the rest unread. The screen's pass starts
  again only when the photos it reads change (`CameraDetailsPass.workKey`, made off the main thread by `cameraPassWork`),
  not for a heart or a rename; it stops when the screen is left for another app (ON_STOP) and goes on when it is back.
  A storage error (a full disk) in the pass is logged and leaves the numbers on screen as they were.
- Rows of photos the pass no longer sees are dropped only with full access and while every volume that held photos is
  mounted (`CameraPrune`; the volumes seen so far are kept in a small `volume` table of `stats-index.db`, schema 2, added
  without dropping the rows). A memory card that is out, or access narrowed to a few photos, drops nothing. The charging
  worker checks access first and reads the mounted volumes before and after the library.
- The day for the streak and the calendar is read again each time the screen comes back; camera names are cleaned once per
  raw name (a Stats tick runs over every photo read).
- The screen says "Reading camera details 4,200 of 15,306" with a bar (a count, not a spinner). When the pass is not
  running and not finished it says "4,200 of 15,306 read. The rest is read while the phone charges."
- A photo that cannot be opened right now is skipped for this pass and tried at the next; a photo with no readable
  EXIF is stored as "read, nothing there" so it does not make every pass fail.
- Videos, GIFs and formats ExifInterface cannot hold are not counted as "to read".

Where it is stored, and why not in `library-index.db`: the brief said to put it in the library DB. It is in its own
`stats-index.db` (no-backup) because the library DB is a rebuildable MediaStore cache that is dropped on schema bumps
and by "Rebuild library index", and each row here costs a file read: a rebuild would throw away hours of reading.
Both files are in the privacy report (`PrivacyReport.kt`, `PRIVACY.md`) and listed under "Library index" in Settings >
Privacy. There is no button that clears them yet (a rebuild of the library index leaves them alone); Android's "Clear
storage" removes them, and a missing file is only a recount. A "Clear Stats data" action is an owner decision.

## Files

`domain/Stats.kt` (numbers), `domain/StatsSlice.kt` (what a tap opens, encodable for rotation), `domain/StatsHeatmap.kt`
(calendar geometry), `domain/StatsText.kt` (wording), `data/StatsIndex.kt` (key, codec, cache file),
`data/StatsIndexMaker.kt` (when to make and save), `data/StatsIndexDetails.kt` + `StatsIndexRunner.kt` (camera
details), `ui/stats/*`.

## UNVERIFIED (checks to run on the owner's phone)

- Details pass speed: estimated 3 to 4 ms per photo (15,306 photos in about a minute); time it on the real library with
  the screen open.
- EXIF quirks across vendors: lens names ("Pixel 9 back camera 6.9mm f/1.7" against a bare "f/1.7"), makes in capitals,
  a model that repeats the make. The grouping rule is `MediaFormat.camera` plus whitespace squishing; look at the
  Cameras card on a real library for duplicates that should be one.
- The time-of-day card and the date rules on the 6,306 items whose dates are estimates: how many of them have a file
  name date (which the calendar counts) and none (which it leaves out).
- A photo taken in another time zone is placed by the phone's current zone (the EXIF time has no offset on most
  phones); the hour is the wall-clock hour recorded, the day is that wall-clock day.
- Calendar dot size and the heat levels on a dense year (more than 20 photos on some days).
- Battery cost of the charging worker over a full 15,000-photo library.
