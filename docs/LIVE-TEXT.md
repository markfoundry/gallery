# Live Text: copy text from a photo, search the text in photos

Branch `feat/livetext`, 25 Dec 2026. Two PP-OCRv4 files run on the ONNX Runtime the app already has. They are **downloaded
on request** through the model catalogue (section 1), not bundled in the APK and not in git, and nothing leaves the phone.
**It has never run on a real photo taken with a camera**: the checks below are unit tests against fakes and synthetic maps,
plus four rendered images on the emulator (sections 9 to 11). Every threshold is UNVERIFIED until the phone has run it
(section 8).

## 1. The two files (downloaded on request, read through the model store's seam)

Owner decision 25 Dec 2026 (APK size, one story for Play): the Live Text models are downloaded through the model catalogue, never
bundled. `ModelCatalog.OCR` (docs/models.md section 10.2) holds them:

| File (`no_backup/models/ppocr-v4/`) | Source | Bytes | SHA-256 |
|---|---|---|---|
| `ocr_det.onnx` | RapidOCR `PP-OCRv4/ch_PP-OCRv4_det_infer.onnx`, Apache-2.0 | 4,745,517 | `d2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9` |
| `ocr_rec.onnx` | RapidOCR `PP-OCRv4/ch_PP-OCRv4_rec_infer.onnx`, Apache-2.0 | 10,857,958 | `48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b` |

Both are at `https://huggingface.co/SWHL/RapidOCR/resolve/main/PP-OCRv4/`. The files stay in `~/markLab/gallery/tmp/models/dl/`
on the build machine and out of `app/src/main/assets` and out of git (`OcrModelSourceTest.noOcrFileIsInTheApp` fails if one
comes back; the earlier bundled copies were removed from this branch's history).

- **Asking for them**: `OcrModelSource` (`ml/ocr/OcrModelSource.kt`) on top of `BundledOrDownloaded(store) { null }`: the
  downloaded copy, hashed against the pin twice (the store, then here), or a clean `ModelLoadException`. `OcrService.available()`
  says whether both files are there.
- **Dictionary**: there is no dictionary file to name or pin. The recogniser's 6,623-character list is the model file's own
  `character` metadata (below); `OnnxMetadata` reads it when the model loads and it is never copied out, shipped or downloaded
  by itself. NOTICE says so. RapidOCR's notes on dictionaries were not available offline, so the owner may want to confirm
  that the embedded list falls under the model's Apache-2.0 grant; if it does not, the way out is a recogniser that does
  not embed it, which this design cannot use (UNVERIFIED).
- **Without the files** (a fresh install, a deleted model, a failed download): the viewer reads nothing and shows a "Get Live
  Text" chip; the index pass is not scheduled (and `runScan` returns `MODEL_FAILED` without touching a photo, so nothing is marked
  failed); Settings > Live Text shows Model files with Download (about 16 MB), progress, Cancel and Try again; the index row
  says it waits for the model files and offers no Scan now. Search still finds what an earlier index holds. Nothing crashes.
- **Ready again**: a finished download flips `ModelUi.Ready`, which restarts the viewer's read and `LiveTextSync` (it
  schedules the daily and catch-up passes). Deleting the model under Settings > Privacy > Downloaded models switches it off
  at once (`available()` is not remembered).
- Licences: `licenses/Apache-2.0-PaddleOCR.txt` and `licenses/Apache-2.0-RapidOCR.txt` (fetched from the upstream
  repositories, not typed), `res/raw/licence_apache_2_*.txt`, NOTICE, Settings > About > Licences. The consent sheet
  shows the catalogue's own "Apache License 2.0" line.

What the files really contain (read from the real bytes with a protobuf parser, not assumed; the check that needs the file runs when `MODEL_FILES_DIR` points at it):

- Detector: input `x` `[N, 3, H, W]` float, output `sigmoid_0.tmp_0` `[N, 1, H, W]`, already a sigmoid. Opset 12.
- Recogniser: input `x` `[N, 3, ?, W]`, output `softmax_11.tmp_0` `[N, T, 6625]`, already a softmax. Opset 12.
- The recogniser has ONNX metadata `character`: 6,623 entries separated by newlines (the first is `'`, it includes U+3000,
  no duplicates, no trailing newline). Classes are blank (0), the 6,623 entries, then a space: 6,625. The app reads the
  list from the file (`OnnxMetadata`, a small protobuf reader, because the ORT Java API is not needed for it) and checks
  its length against the output. It never guesses a dictionary; a recogniser without `character` is a model-load failure.
- There is no direction classifier: upside-down text is not read (out of scope).

## 2. Engine (`ml/ocr/`)

- **Detector input** (`DetPrep`): the photo is decoded to a long side of 1,600 (`OcrTuning.DECODE_LONG_SIDE`), then shrunk
  so the long side is at most 960 (`limit_side_len`, type max, never enlarged); each side is rounded to the nearest
  multiple of 32 (Python's round-half-even, minimum 32). Channels are **BGR**, scaled `x / 255`, then ImageNet mean
  `0.485, 0.456, 0.406` and std `0.229, 0.224, 0.225` **by channel index** (so the B plane uses 0.485 and 0.229, which is how
  PaddleOCR's `NormalizeImage` is applied to a BGR array).
- **Boxes** (`DbPost`, no OpenCV): threshold 0.3; 8-connected blobs of at least 8 pixels; hull of the row ends; rotating
  calipers for the minimum-area rectangle; score = mean probability inside the rectangle, kept when at least 0.6 (`box_thresh`,
  fast mode); unclip distance `w * h * 1.5 / (2 * (w + h))`; the grown rectangle must have a short side of at least 5 (3
  before growing); corners ordered top-left, top-right, bottom-right, bottom-left; scaled to the photo and clipped; boxes of
  3 pixels or less on a side are dropped; at most 300 lines are read (`MAX_LINES`).
- **Recogniser input** (`RecPrep`): each box is cut from the photo by a bilinear affine sample (not a perspective warp: the
  boxes are rectangles), turned a quarter turn when it is taller than 1.5 times its width, scaled to height 48 and a width
  that keeps its shape, normalised `(x / 255 - 0.5) / 0.5` with channels B, G, R (PaddleOCR feeds the recogniser the BGR array OpenCV gives it). Boxes are sorted by aspect
  ratio and read in batches of 6; a batch is as wide as its widest box (at least 320, at most 2,400), padded with 0.
- **Decode** (`Ctc`): greedy. Drop repeats, then blanks; the line's score is the mean probability of the characters kept. A
  line under **0.5** is not kept (`MIN_LINE_SCORE`, RapidOCR's `text_score`), so noise is not indexed.
- **Order** (`LineOrder`): rows by the centre of the box (boxes whose centres are within half the smaller box height share a
  row), then left to right inside a row. The box of each line is kept, normalised to the photo, for the overlay.
- **Cancel**: `recognize(image, cancelled)` checks between the detector and every recogniser batch, so a swipe stops it.
- **Memory**: ORT's CPU arena and memory-pattern planning are off (`OrtOcrRunner` takes its options from `OrtTuning`, like
  every session of the app: two threads that do not spin, so the viewer stays responsive). `OcrService` holds the models in a
  `LazySession`: opened on first use (a pass opens them on the scan thread, so ONNX's pool runs at background priority),
  shared between the viewer and the index pass (one photo per lock) and closed a minute after the last use, when memory is
  short (never within a minute of opening them), and when a pass that waits in the process has been paused 45 s or more (they
  open again on the next photo). The detector's input floats (about 11 MB for a photo shrunk to 960 px) come from a `SizedPool`
  and go back after each run, and the decoded pixels go back to the decoder's pool: about 16 MB less garbage per 12 MP photo.
  The resized copy for the detector (about 2.7 MB), the detector's output map and the recogniser's batches are still new for
  every photo. No GC measurement was taken (UNVERIFIED on the phone).

## 3. The viewer (`ui/viewer/LiveText*.kt`)

When a photo settles (the pager stops on it) and stays for 250 ms, it is read off the main thread. A swipe cancels the read.
Not read: videos, items in the Trash, files another app handed over, items MediaStore left untyped. A Motion Photo is read
from its still. Results are kept in memory, by photo and modified time, 24 at a time (`OcrCache`); nothing is written.

- Without the model files the chips row shows **Get Live Text** (cloud icon, black 50%, dotted in Dot) on a photo Live Text could
  read, instead: tapping it asks (`ModelDownloads.request(ModelCatalog.OCR)`: the consent sheet names the files, the host and
  the size; Not now allows nothing). It is a chip and never a sheet by itself; once tapped it stays away until the next start
  (kept in memory only, `LiveTextRuntime.offerAsked`), and a failed download shows it again. Turning Live Text off removes it.
- A **Text** chip joins the chips under the top bar, only if text was found. It is the Motion chip's sibling: black 50% (Dot:
  black and dotted), white with black text while open, with a signal dot in Dot.
- Tapping it opens the overlay in the zoomed layer, so the lines follow pinch and pan. Strokes keep their screen width
  while zoomed. Standard: thin white outlines with a faint fill, theme-coloured fill when picked. Dot: dotted outlines
  ("could be picked"), solid and filled when picked.
- A tap picks or releases a line. A tap within half a touch target of a line counts (small print is finer than a finger).
  Taps are not consumed, so double-tap zoom and paging still work; while the overlay is open a tap does not hide the
  chrome. The chip says "Tap a line", then "2 selected".
- The bottom toolbar becomes **Copy** (the picked lines, disabled with none), **Copy all**, **Share text** (the picked
  lines, or everything when none), **Done**. Back closes the overlay first. Paging, opening the info sheet or turning
  Live Text off closes it.
- TalkBack: every line is a checkbox with the line's text, in reading order, over the line's box; the chip says what a
  double tap does.
- Known gaps: no drag handles and no word-level selection (lines only); no long press (it is the Motion Photo's hold);
  double tap on a line zooms and also toggles it twice, so nothing changes.

## 4. The index (`data/TextIndex*.kt`, `ml/ocr/TextScanner.kt`)

- **Where**: its own SQLite file `noBackupFilesDir/livetext/text-index.db` (Android never backs it up). Not the library's
  database: that one is a cache of MediaStore that is rebuilt freely, this one holds hours of work.
- **Rows**: one per photo looked at: `id`, `version` (modified time), `lines`, `failed`, `missing` (since when it has been
  out of sight), `raw` (the text, as read), `norm` (folded for searching). A photo with no text has a row with nothing in it,
  so it is not read again; a photo that could not be read has `failed` set and is tried again only when its file changes.
- **Pass** (`TextScanner`): the same planner as People and Smart search (`ScanPlanner`, `ScanRules`, the 30-day
  `ForgetGuard`): new and edited photos first, vanished photos forgotten after the grace, a checkpoint every 5 photos, stop
  at once on pause, constraints or the system's limit, resumable. Videos, Trash, hidden albums and the Vault are skipped. A
  photo's text is capped at 4,000 characters.
- **Schedule** (`LiveTextWorker`): WorkManager unique work `livetext-scan-now`, `-catchup`, `-daily` (24 h, idle). "Only
  while charging" (default on) and "battery not low" are constraints on all of them, "Scan now" included. "Scan now" runs in
  the foreground (the manifest's existing dataSync service) with a progress notice on its own quiet channel; automatic
  passes never show one. Opening Search keeps the index up with new photos, like Smart search. **A "Scan now" is a manual pass
  only on its first try and with a screen of the app showing** (`WorkerPass.manual`): one that WorkManager runs again, or one
  that starts with no screen (it waited for the charger), cannot show its notification, so it runs as an automatic pass (0.4 of
  a core, the battery rules, and the automatic scans do not give way to it). Asking for "Scan now" again while one is queued or
  running changes nothing, its wait included (`ScanNowPolicy`); the Settings page and Search queue nothing when they are shown,
  they only replace a waiting "Scan now" when "Only while charging" changed (`followCharging`). A stop by the system counts as
  a try, so the linear back-off applies to it too (`setBackoffForSystemInterruptions`: WorkManager otherwise starts the work
  again at once, which is how one day's log held 1,234 starts). Each stopped run logs its stop code once, and a refused
  foreground start is logged once an hour per worker (`perf/ForegroundStart`); a stop is never logged as a refusal.
- **Pausing for the phone** (`TextPass`, `TextScanner`, docs/EFFICIENCY.md): the index pass is CPU and model-memory bound, so it
  takes the app's one-heavy-scan-at-a-time gate (job "Live Text": automatic for the scheduled and catch-up passes, manual for
  "Scan now"), runs on the scan thread and averages at most 0.4 of a core (0.8 for "Scan now"; a trickle while a finger is on
  the app). It does not start, or stops after the photo in hand with the group saved, on a hot phone, low memory, battery
  saver or (unplugged) under 20%; "Only while charging" is the pass's own switch and still holds. A scheduled pass that has to
  pause ends at once, before it opens the models, and is run again after 2 minutes (linear: 2, 4, 6 ...; the daily pass needs an
  idle phone, which WorkManager refuses a back-off on, so it starts a one-time catch-up pass instead). "Scan now" waits
  in the process and lets go of the models after a long pause. A second automatic pass that finds one running ends at once as
  "nothing to do", before it takes the gate. An automatic pass that arrives during a long "Scan now" ends as done the same way:
  photos added while that pass ran wait for the next pass (accepted). **Photos being added to the Vault stay in the library, in
  the clear, until their move to Trash is confirmed (the Vault's import journal exists meanwhile, for days if the Trash dialog was
  cancelled): their text must not reach the plain index** (`VaultImportHold`). A pass that finds the journal when it starts does
  nothing at all, checked before everything else: no place in the gate's line (a "Scan now" would make running scans give way for
  nothing), no foreground notification, no retry (`TextOutcome.VAULT_IMPORT_OPEN` is answered with success: the daily pass or the
  next new-photos pass goes on once the import is over), and the page says "Finish adding to the Vault first" under "Text index"
  until the journal is gone (the page looks every 2 s while it shows that line). An import that begins during a pass stops it at
  the next photo (also from the pacer's sleep: a "Scan now" that waits for a pause ends the moment an import starts); its retry
  then finds the journal and ends as above. The pacer is not asked after the last photo of a pass, so a pass that finishes
  does not end in a pause. A pass that could not get the gate ("Scan now" waits 20 s for it) shows "Waiting: People is
  scanning" (not "Waits for the charger", and nothing when the holder is a Live Text pass) and the page says "Will try again in a
  few minutes" until WorkManager's retry; a "Paused: ..." line never counts as a reason for a queued Scan now (it is attended and
  waits in the process, so a pause left under it is an automatic pass's), and the constraint lines ("Waits for the charger. Turn
  off Only while charging") say why it is queued. A
  memory trim closes the models from a background thread (closing takes the session's lock, which a model load holds for about a
  second, and Android calls the trim on the main thread); a pass whose next read has to reopen them and fails, because they were
  closed meanwhile (the close is counted: `OcrService.closeCount`, compared with the count from BEFORE the last good read, so a
  trim that lands during a read is still seen), ends as STOPPED, not as a broken model. What the user sees, under "Text index" on the Live Text page:
  "Paused: phone is warm" (or "low memory", "battery saver is on", "battery is low", "waiting for the charger"), "Slowed: ..."
  while it runs at half speed, or "Waiting: Smart search is scanning" while it queues behind another scan. A photo is never
  marked failed because the phone paused. Search and the viewer are not paused. The models are 16 MB, in this process: the
  CPU budget sees all of it (unlike ML Kit through Play Services). A scheduled pass that was told to leave the phone alone also
  closes the models as it ends (`OcrService.closeNow`; a viewer read in progress delays that to its end), so they are not held for
  the minute the idle timer would give them. UNVERIFIED: a real battery-saver or thermal pause on the S24.
- **No FTS (decision)**: a search reads every `norm` once into an in-memory `TextSnapshot` and scans it with
  `String.indexOf`. Reasons: an FTS module is not guaranteed on every SQLite build, FTS tokenisers fold accents but not
  Chinese substrings (the common use), and 50,000 photos with 30% holding 150 characters is about 2 MB of text. Measured:
  16,700 texts of 150 characters, 300 hits, 4.8 ms on the JVM (`TextSearchSnapshotTest`); real SQLite and the same search
  on the emulator are in section 9. The snapshot is built when Search opens (`warm()`) and dropped after a minute idle.
- **Plain text (decision for the owner)**: the text is stored as read, not encrypted, unlike People's face data. The Privacy
  page and PRIVACY.md say so. If you want it encrypted, `SqliteTextIndexStore` is the one place to change (the search needs
  the folded text in memory either way).

## 5. Search (`domain/TextSearch.kt`, `ui/search/`)

A query is folded (case, accents, full-width forms) and split into words (at most 8). A photo matches when every word
is found. A word matches at the **start of a word** (typing "pass" finds "password"); a word that starts with Chinese or
Japanese script matches **anywhere**; and a word of **three letters or more is also found inside a word**, because the
first real run showed PP-OCRv4 dropping the spaces of small English print ("Thankyouforyourbusiness", "Totaldue:1,286.20").
Two-letter words must start a word ("no" is not in "know"). Ranking: more whole-word matches, then more word starts, then an
earlier match, then newer. At most 300 hits. The excerpt is about 90 characters around the first match, with every
occurrence marked.

In the Search tab, with Live Text and its index on: a **Text in photos** list under the name and date results (alone when
there are none), inside the chosen filters (type, date, folder). Each row has the photo, the excerpt with the matched words
bold on a tint (Dot: underlined), and the date. A photo already in the name and date results is not listed again. Tapping
opens the viewer on the matches. The no-results sentence names "text in photos" while it is searched. Hidden albums, Trash
and the Vault never appear (the search only sees the visible library).

## 6. Settings (Settings > Live Text)

`liveTextEnabled` (on), `liveTextIndex` (on, "Search text in photos"), `liveTextCharging` (on, "Only while charging").
Model files (state, Download (about 16 MB), progress, Cancel, Try again; Delete is under Privacy > Downloaded models). Progress ("Indexed 1,240 of 6,252", time left), Scan now, Pause and Resume, "Delete text index" (stops the pass, removes the
file). Honest copy at the top: printed Chinese and English only, no handwriting, no Hindi or other scripts yet, plain text on
the phone. Privacy page: a Live Text row with the size of the index. Everything is in the settings search.

## 7. Public API and integrator notes

- No entry in `ModelFiles` any more: the pins are `ModelCatalog.OCR` (main's), the names `OcrFiles.DETECTOR` and `RECOGNIZER`.
- `OcrFiles` (`DETECTOR`, `RECOGNIZER`) and `OcrModelSource(model, BundledOrDownloaded)` with `bytes(name)` and `available()`;
  `LiveTextRuntime.offerAsked`; `LiveTextOffer.shows(ModelUi?, askedThisRun)`; `LiveTextText.action(..., modelReady)` and
  `indexLine(..., modelReady = ...)`.
- `LiveTextRuntime.get(context)`: `read(id, modifiedSec)` (the viewer), `search(query, allowed)` returns `TextHit(id, snippet)`,
  `warm()`, `runScan`, `coverage`, `deleteIndex`, `progress`, `index`, `version`, `counts()`, `cache`.
- `TextIndexStore` (interface) and `SqliteTextIndexStore`; `TextScanner`; `OcrEngine(detector, recognizer, alphabet)`.
- `AppSettings`: `liveTextEnabled`, `liveTextIndex`, `liveTextCharging` at the end of the constructor and of the JSON.
- `Results(...)` in `ui/search/SearchResults.kt` gained three optional parameters (`textMatches`, `textSearch`, `onOpenText`).
- The foreground notice id is 4110 (4109 went to the HEIC run's end notice on main) and the channel `live_text_index` (Smart search and People have their own).
- Merging with another branch that touches the shared lists: all additions are at the end of their lists, in their own block.

## 8. Tuning and what is UNVERIFIED

Nothing here was tuned on real photos. Each line says what to check on the phone.

| Constant | Value | Where | Check |
|---|---|---|---|
| Detector long side | 960 | `OcrTuning.DET_MAX_SIDE` | Small print on a full-size photo: compare 960 with 1,280. |
| Decode long side | 1,600 | `DECODE_LONG_SIDE` | Crops are cut from this; a small sign in a wide shot may need more. |
| Pixel threshold, box threshold, unclip | 0.3, 0.6, 1.5 | `OcrTuning` | PaddleOCR's defaults. Missed lines: lower the box threshold. Boxes too loose or too tight: unclip. |
| Channel order and mean/std | BGR, by channel index | `DetPrep` | The one place a silent mistake would still produce output: the real-model run in section 9 is the check; compare with a photo whose text is known. |
| Recogniser width cap | 2,400 | `RecPrep.MAX_WIDTH` | A very long line (a URL) may need more. |
| Line score floor | 0.5 | `MIN_LINE_SCORE` | Text found in photos that have none (patterns, foliage): raise it. Missed real text: lower it. |
| ORT arena and memory pattern | off | `OrtTuning` | Speed against peak memory on a 48 MP photo. |
| Threads | 2 | `OrtTuning.BACKGROUND_THREADS` | Viewer smoothness while the index pass runs. |
| Reading-order row tolerance | half the smaller box height | `LineOrder` | Columns and tables: lines of two columns can interleave. |
| Excerpt size | 90 characters | `TextSearch.SNIPPET_CHARS` | Look of the rows at font scale 1.5. |
| Text per photo kept | 4,000 characters | `TextIndexTuning.MAX_CHARS` | A page of small print is about 3,000. |
| Index speed estimate | 0.4 to 1.5 photos/s | `TextIndexTuning.SCAN_RATE_*` | A guess for "about N minutes left" before the first pass has measured its own rate. |
| Hit slop for a tap | half a touch target | `LiveTextPick` | Small print on a small phone. |

Also not verified: rotated text beyond a few degrees (the detector finds the box, the recogniser sees a quarter-turned crop
only when the box is much taller than wide), vertical Chinese, handwriting, any script outside the 6,623-character list.

## 9. What was run, and where

- Unit tests (JVM): preprocessing arithmetic, detector box extraction on synthetic maps, CTC decode on synthetic logits,
  reading order, normalisation and matching, the scanner against a map store, the hit testing, the cache, the settings and
  licence wiring, and the Search merge. The real models cannot load on the JVM (no native ONNX Runtime), so the engine
  tests use `FakeRunner`.
- Emulator (`emulator-5556`, x86_64, debug harness `LiveTextHarnessActivity`, debug builds only) and a RELEASE build: see
  sections 10 and 11. The runs in section 10 were made while the models were still bundled in the APK; section 12 is the
  same app with the models downloaded on request.

## 10. Emulator results

Emulator `emulator-5556` (x86_64, AVD stax_test), 25 Dec 2026. Four images were rendered on the Mac with a font (not
photographed): a Chinese price sign, an English invoice page (13 lines), a small English menu, and a road-sign style
card turned by -5 degrees. Each is 1080 x 1440. They were pushed to the app's own external folder for the harness and, for
the release run, to `Pictures/lt-check`; all of that was deleted afterwards and the app data cleared.

**Real models, debug harness** (`LiveTextHarnessActivity`, mode `files`):

| Image | Lines | First / warm run | Result |
|---|---|---|---|
| Chinese sign | 4 | 1,127 / 427 ms | 4 of 4 lines right in characters; the spaces between the Chinese and the number were dropped ("今日特价红烧牛肉面28元") |
| Invoice page | 13 | 1,064 / 1,083 ms | text right, but many English spaces missing |
| Menu | 6 | 484 / 532 ms | text right, some spaces missing |
| Rotated card | 3 | 406 / 405 ms | found and read with the -5 degree turn; "AI" came out as "Al" |

Line scores were 0.94 to 0.999. Over the four images: **8 of 26 lines exact, 471 of 525 characters right**. Every error but
one is a missing space (`InvoiceNo:20481`, `Totaldue:1,286.20`, `Paymentwithin15daysofinvoicedate`, `BlueDoor Cafe`,
`Espresso3.50`, `GateB12`, `Boarding18:45`). Lines with big gaps came out right ("Flat white 4.20", "Subtotal: 1,090.00",
"Tax 18%: 196.20"). The one other error is the capital I read as a lower-case l in a sans-serif font. The models load in
about 0.4 s, the native heap peaked near 42 MB. The detector boxes hug the glyphs tightly (about 3 pixels of margin on the
sides), so the overlay draws the outline a little outside the box (`ui/viewer/LiveText.kt`, 18% of the line height).

What this means: the pipeline (channel order, normalisation, box geometry, CTC, dictionary) is right, because Chinese
reads without a single wrong character and English reads with the right letters. PP-OCRv4 as shipped by RapidOCR drops spaces
in small, tightly set English print; this is the model, not something the preprocessing here was found to cause, but it was not
ruled out on a camera photo. Two consequences, both handled and stated on the Live Text page: search also finds a word of
three letters or more inside a run of letters (ranked below a word start), and copied text may lack spaces.

**Index store on a real SQLite** (debug harness, mode `store`): 50,000 rows (15,000 holding 150 to 300 characters) written in
1,211 ms, a 5 MB file; the in-memory snapshot of the 15,000 texts loads in 25 ms; searches: 'pass' 300 hits 58 ms (first, cold JIT),
'invoice 12' 0 hits 15.8 ms, 'wifi gate' 300 hits 20 ms, 'zzzq' 0 hits 8 ms; marking 50,000 photos present 22 ms; cleared, file gone.

**RELEASE build (R8 shrunk, minified), same emulator**: installed over the debug build, 24 photos in the library (4 rendered
images plus others already there).

- The first release run found a bug the debug build did not: the index pass overflowed the stack
  (`StackOverflowError`, about 900 repeats of `runBlocking`). `OcrService.blocking()` ran `runBlocking` inside the pass coroutine,
  which nests event loops. Fixed in commit 7782eea (a plain `ReentrantLock`); the next release run finished the scan itself
  (8 s for 24 photos, "Up to date: 24 photos, 15 with text").
- Viewer: the Text chip appeared on the invoice photo, the overlay opened, taps picked lines ("2 selected"), Copy answered
  "Copied" and the clipboard held exactly the two picked lines in reading order, Back closed the overlay and then the viewer.
- Search "business" listed "Text in photos, 1 photo" with the excerpt marked (bold on a tint; Dot: bold underlined, outlined
  row), a tap opened the viewer.
- Settings > Live Text, Standard light, Dot light, Dot dark; font scale 1.5 kept the chip and toolbar inside the screen.
- `adb logcat -b crash -d` showed nothing for the app (checked again after the second release run).
- Overlay look: the first version's white outlines were invisible on a white page and hid the glyph edges; now a dark halo
  under a white stroke, drawn outside the glyphs; picked lines tinted with the theme colour (Standard blue, Dot red, same as
  Dot's signal); idle outlines dotted in Dot. In Dot, neighbouring dotted outlines overlap and look busy on a dense page: a
  taste item for the owner (smaller growth or no halo in Dot), not tried on a phone.
- Not done on the emulator: a Chinese query typed into Search (adb `input text` cannot type it; the matching is unit
  tested), the Search section at font 1.5 and in dark, a photo with no text, a Motion Photo, and a camera photo of any kind.

**After merging main (model downloads, cutout, tags, stats, private blur), RELEASE build again**: the APK is 57,398,092 bytes
(the two models are 15.6 MB of it). On the same emulator, Standard look: the index pass started
from Search and finished by itself, the log showed the models opening through the store's seam ("models loaded (6625 classes)",
nothing had been downloaded, so it was the bundled copy) and "runScan: DONE" (55 s for 24 photos on a heavily loaded Mac); Search "business" listed
"Text in photos / 1 photo" with the word marked; the viewer's Text chip opened the overlay (thin outlines with the dark halo, the
Copy, Copy all, Share text, Done toolbar); Settings home showed "Live Text, On, copy text and search it"; Settings > Privacy showed
the Live Text row (16 kB, chevron) next to Smart search, Downloaded models and the others, with the grouped corners right; the
crash log was empty. Not repeated after the merge: Dot look, dark, font scale 1.5, the Settings > Live Text page itself, and Copy.

Left behind on the emulator after the runs: nothing of mine (images, MediaStore rows, app data, screenshots and the UI dump
file deleted; font scale 1.0, night mode off).

**Unverified from these runs (check on the phone):** detector box tightness and the unclip ratio (1.5 here, RapidOCR's
default 1.6: raise if the boxes cut letters on camera photos), the missing spaces on camera photos of small print, I against
l in sans-serif type, the overlay look on a real photo, indexing speed on a phone chip (the emulator is x86_64 on a Mac), and
the memory of a 48 MP photo.

## 11. Moving from bundled to downloaded (what changed, 25 Dec 2026)

The models were bundled until the owner's decision of 25 Dec 2026 (the section 10 runs). Changes:

1. `assets/models/ocr_detector.onnx` and `ocr_recognizer.onnx` removed from the tree and from this branch's history (the branch was
   never pushed); `ModelFiles.OCR_*`, `ocrPins()` and `OcrModelFilesTest` removed; the catalogue pins replace them.
2. `OcrService` reads through `OcrModelSource` with nothing bundled. `LiveTextRuntime.read` and `runScan` return early without
   the files; `LiveTextScheduler.sync` schedules nothing without them.
3. Screens: the viewer's "Get Live Text" chip (`LiveTextOffer`, `LiveTextOfferChip`), Settings > Live Text > Model files
   (`LiveTextModelRow`, the registry card `liveTextModel`), the index row waiting line.
4. Words: NOTICE ("downloaded on request", the dictionary note), PRIVACY.md, README (size 55 MB back to 40 MB, a Live Text line of
   16 MB), `LiveTextText.PRIVACY`, docs/models.md, the licences comment.

Not changed: the consent, host list, downloader and worker of the model downloads (main's, as merged). The download itself was
not run against the real host from here (no real host may be reached): UNVERIFIED on a phone, the same list as docs/models.md 10.9.

## 12. Release build, models downloaded on request (emulator, 25 Dec 2026)

`app-release.apk` (R8 shrunk) after merging main: **41,958,652 bytes**, no `ocr_*` entry in its `assets/models/` (the earlier
bundled build was 57,398,092). `emulator-5556`, Standard look, light. Two images rendered with Java2D (the invoice page, a menu)
in `Pictures/lt-check`. The model files were put in place with `adb root`, `adb push` into `no_backup/models/ppocr-v4/`, `chown`
and `restorecon` to the app's user, then `adb unroot` (the release build is not debuggable, so `run-as` is not possible); they are the
two approved files from `tmp/models/dl`. The download itself was **not** run: Download was never tapped, no real host was
contacted.

**State A, model files missing** (fresh `pm clear`):
- A photo showed the chip "Get Live Text" (cloud icon, black pill). Tapping it raised the consent sheet: "Download the Live Text
  model?", the honest sentence, "15.6 MB in 2 files (15,603,475 bytes)", both file names with sizes and the first 12 hex digits of
  each SHA-256, the source host and the CDN hosts, what is sent, what is checked, the network rule, "Licence: Apache License
  2.0.", Download and Not now. "Not now" closed it, allowed nothing, and the chip went away for the rest of the run.
- Settings > Live Text: Model files "Not downloaded. 15.6 MB" with "Download (about 16 MB)"; the Text index row said "Waiting for
  the model files. Download them under Model files above" and had no Scan now.
- Search "business": "No results", no crash. No Live Text work was scheduled (nothing in the log).
- `adb logcat -b crash -d`: nothing for the app.

**State B, model files present**:
- The viewer showed the Text chip (no offer), the overlay with its outlined lines, and the toolbar. The log showed the models
  opening through the store ("models loaded (6625 classes)").
- The index pass started by itself when the files were seen (Search tab) and finished: "runScan: DONE" in 6 s for 21 photos
  (13 with text). Search "business" listed "Text in photos / 1 photo".
- Settings > Live Text: Model files "Downloaded. 15.6 MB on this phone"; Text index "Up to date: 21 photos, 13 with text, 16.4 KB".
- Settings > Privacy > Downloaded models listed "Live Text model, Downloaded. 15.6 MB on this phone" with Delete; Delete and
  its confirm ("Delete the Live Text model? ... Live Text stops until you download it again") removed the files, and the next
  photo showed "Get Live Text" again. The existing index kept answering searches, as designed.
- `adb logcat -b crash -d`: nothing for the app. Left behind: nothing (images, MediaStore rows, app data and the root state
  undone; font scale 1.0, night mode off).

Not done on the emulator: the same states in the Dot look and in dark, the offer chip at font scale 1.5, a download against a
real host (resume, Wi-Fi only, the foreground notice, the failure texts), Not now then Download from the Settings button, a
model that was deleted while the viewer was open, and Chinese queries.

## 13. Behind the efficiency pacer: emulator check (25 Dec 2026, branch `feat/wirescan`)

Release APK (speed-compiled) on the `stax_test` emulator, the two downloaded model files placed in the app's model folder,
19 library photos, "Only while charging" off, the app opened on Settings > Live Text. Nothing here is the S24.

- **Runs, with the gate and the pacer in the way:** the catch-up pass opened the models ("models loaded"), read the 19 photos
  and ended DONE, about 24 s after the page opened. Over 12 s of that pass the app used **42% of one core, 41% of it on the
  scan thread** (`scan-bg`, 1% the garbage collector): the 0.4 core budget of an automatic pass. `adb logcat -b crash` was empty
  after every run.
- **Battery saver (the app's own rule):** unplugged at 50% with battery saver on, the pass ended at once with
  `runScan: STOPPED` and the worker answered RETRY; the models were never opened and no index file was made; the page read
  "Indexed 0 of 19" and "Paused: battery saver is on"; `no_backup/perf/scan-state.json` held `BATTERY_SAVER` with a 5 s back-off.
  With battery saver off and the battery reset, WorkManager ran the pass again **121 s after the pause** (its 2 minute linear
  back-off), it ended DONE, and the state file was gone.
- **Emulator quirk:** `settings put global low_power 1` does nothing while it already reads 1, and Android turns battery saver
  off again by itself when the battery is 90% or more ("sticky" auto-disable). Unplug, set the level to 50, write 0 and then 1.
- **Not run:** a thermal or low-memory pause (the emulator has neither), a "Scan now" on a phone that pauses, and the viewer's
  read while a pass runs.

