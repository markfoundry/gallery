# Save space: JPG to HEIC

Library > Cleanup > "Save space: JPG to HEIC". The design and the measurements behind it are in
[HEIC-CONVERT-PLAN.md](HEIC-CONVERT-PLAN.md); this file describes what was built and what the emulator showed.
The encoder is `androidx.heifwriter:heifwriter:1.2.0` (Apache-2.0, listed under AndroidX in Settings > About > Open
source licences).

## What the user sees

- **Card** on the Cleanup overview, under the categories (also when there is nothing else to clean up). It stays
  hidden until this phone's HEIC encoder has passed its self-test, and while there is nothing to say. Its line:
  the run's progress, "Paused at 120 of 1,508", "8 JPGs ready for Trash", "About 3.4 GB smaller" once estimated,
  else "1,508 JPGs, 6.6 GB" (quick rules only, no file read).
- **Screen**: the file check ("Checking 300 of 1,508 JPGs"), then the number of JPGs and bytes, **the line under the
  title** (see "Why Convert can be off" below: it always says what to expect, or the specific reason Convert is off),
  a collapsed **Details** row (the six sample photos at every quality tried), Quality (High (default) / Smaller),
  the choices (Include portraits; Trim odd-size photos, on; Include Ultra HDR photos, off; Include photos with extra
  images inside, off; each with the number of photos it concerns and what is lost), Only photos older than 7 days
  (off), Only while charging (on by default above 200 photos, and it says so), "Convert N photos" with
  "2,683 will be converted; 2,417 stay JPG" under it, and "Staying as JPG": the number of different photos that stay
  and every reason with its count. A choice row is shown only when it concerns at least one photo, and stays
  reachable when everything is filtered out (all Ultra HDR, say). Photo location access can be allowed from the
  "hidden location" row; the check then runs again.
- When High cannot work on this phone and Smaller would, a banner says so with measured numbers and offers "Use
  Smaller" (the screen never switches by itself).
- **Confirm dialog**: the HEIC is made next to the JPG and checked, only then the JPG goes to Trash for 30 days,
  nothing is deleted for good; only the losses of the choices that are on and have photos are named (portraits lose
  Samsung's blur data, Ultra HDR photos their extra highlight brightness, photos with extra images those pictures, odd
  photos one pixel row or column); some apps can't open HEIC; and either "Android
  will ask you ... once for every 200 photos" or, with media management, "the JPGs move to Trash while this screen
  is open". A new run says that it ends Undo all for the last one.
- **Run**: a foreground notification (dataSync, quiet, Pause action) with "Converted 120 of 1,508, 310 MB smaller so
  far"; the same line on the screen, read by TalkBack (polite live region); Pause, Resume, Cancel; "Waiting for the
  charger". POST_NOTIFICATIONS is asked only when Convert is tapped; the run works without it.
- **End**: "12 MB smaller once Trash empties. 8 converted, 1 skipped: ...", Undo all, Convert more, the photos that
  could not be converted by name, and the reasons the rest stayed. A notification says the same, or "N HEICs are
  ready. Open Cleanup to move their JPGs to Trash."

## One photo (plan g)

Every step is written to `no_backup/heic-convert/journal.jsonl` (one fsynced JSON line) before the next relies on it.

1. The JPG is read as the original (`setRequireOriginal`, so GPS is real) and checked by the file rules.
2. Decoded upright in sRGB (`ImageDecoder`, every EXIF orientation applied; an Ultra HDR photo gives its base picture
   and its gain map is let go), turned into full-range BT.601 I420, and encoded with `HeifWriter` in buffer mode (the
   bitmap mode wrote noise on the emulator and still said it succeeded). **An odd side is trimmed first**: the frame
   is the even top-left region (the last pixel column and/or row go, never more than one), and everything after is of
   that region (the check decodes the HEIC back and compares it with that frame, `verify` expects its size). EXIF goes
   in with Orientation 1 and no thumbnail when turned, and the new pixel size when turned or trimmed.
3. The HEIC in the cache is decoded back and compared with the frame it was made from: same size, chroma within 3
   of 255, luma SSIM at least the preset's floor (0.98 High, 0.96 Smaller), at least 10 % smaller than the JPG. A
   miss on the floor is tried once 10 higher.
4. A hidden (pending) row `<base>.heic` is inserted in the JPG's folder and volume; its id is journalled (`ins`)
   before a byte is written; the bytes are copied and fsynced; it is published through `LibraryCopies.published`
   (a publish that changes nothing is a failure) and read back: size equal, decodes at 1/8 with the frame's size.
   DATE_TAKEN is the camera's date (MediaStore also reads it from the EXIF); the favourite mark is copied.
5. `pub`, then the id remap (below), flushed to disk, then `map`.
6. The JPG goes to Trash through the system's request on the screen (below), then `trash`.

Crash rules (`ConvertRun.recover`, run at every start, resume, Cancel, screen open and before "Convert more" begins a new
journal): `ins` without `pub` deletes the row; `pub` without `map` reverses the remap and deletes the HEIC (the JPG never
moved), but only when every store gave the photo back: a store that cannot (the tags while their file is unreadable)
leaves the HEIC and the `pub` entry as they are and the next recovery tries again, and "Convert more" does not start while
one is left; `map` waits for Trash and becomes `trash` once MediaStore says the JPG is there (or gone for good). A failure
that is not a crash rolls the photo back the same way at once and keeps the JPG: "couldn't be saved" when Android refused
the HEIC, "its tags couldn't be moved" (`DATA_NOT_MOVED`) when a store refused the remap (only the stores that took the
photo have to give it back; the one that refused never did). The journal's `pub` line records the JPG as it was when moved
(`sname`, `spath`, `ssize`: it can differ from the plan when the photo was edited since), and every reversal uses it. A row
inserted before its id reached the journal is the one leftover possible: it stays hidden and MediaStore removes pending rows
after a week.

Before every photo's encode the run asks the stores whether they are ready (`MediaIdStore.ready`, default true; tags: the
file is readable and nothing waits to be written). If one is not, the run ends with `End.NOT_READY` ("your tags could not be
read or saved ... Open Tags and choose Try again"), without having encoded anything, and the same run goes on from there when
it is fixed.

## Trash and Undo all

Android lets an app trash another app's files (the camera's JPGs) only through `MediaStore.createTrashRequest`,
which needs an activity. On the emulator a direct `IS_TRASHED` update was refused with a
`RecoverableSecurityException` even with media management allowed. So the worker never trashes: converted JPGs wait
(`map`) and the screen sends them through `MediaActions.trash` in batches of 200. Without media management the
system asks once per batch (the "Move 200 JPGs to Trash" button); with it, nothing is asked and batches go as soon as
the screen is open (200 at a time during a run, the rest when it stops). After each answer the screen checks
`IS_TRASHED` for every waiting JPG. This differs from the plan: a run overnight frees nothing until the screen is
opened, and until then the JPG and its HEIC both show in Photos (and Cleanup's Similar review may pair them). So each
batch is checked as it is asked for: a JPG whose HEIC was trashed or deleted meanwhile stays, and its stores go back
to it.

Undo all: JPGs still waiting get their stores back and lose their HEIC at once; JPGs in Trash are restored through
`MediaActions.restore` (same batching), and each one that is back gets its stores back and loses its HEIC. A JPG
that left Trash for good keeps its HEIC: it is the only copy.

## Skip rules

Quick rules (library row only): not a JPG, more pixels than `HeicBudget` (heap 4.5 bytes a pixel, 60 % of the heap,
and the decode budget), already small (under 100 KB or 0.1 bytes a pixel: "they would save little", count only, no
choice), last 7 days (when chosen), **dated only by its file times** (MODIFIED, ADDED, UNKNOWN: the HEIC is a new file
and would show today; camera, file-name and set-in-Photos dates are kept), an editor Undo still pending, made by the
editor (`_edit`, `_original`, `_rotated`), a HEIC with the same name already in the folder. An odd width or height is
no longer a quick rule: see "Choices".

File rules (first 256 KB, last 64 KB), what can never convert first: unreadable, Motion Photo (XMP or Samsung
trailer), unusual JPEG (not 8-bit baseline/extended/progressive with 1 or 3 components, Adobe transform), Samsung edit
history, Samsung data the app can't name, damaged EXIF, GPS without photo location access. At run time: data after the
image that nothing explains (see below), vivid colours (more than 1 % of a 1/8 decode outside sRGB by more than 3/255),
failed check, too little gain, not saved, **no longer there** (moved or deleted before its turn). The last was added
while building (not in the plan).

Data after the primary image is explained by the Samsung trailer (as before) and by the pictures the multi-picture
index (MPF) lists: small ones (a preview, under 64 KB) always, big ones only for a photo let through as Ultra HDR or with
extra images; whatever the index does not account for (more than 1 KB) still keeps the JPG ("photo with extra data").

## Choices

One `Allow` (`ConvertJournal.kt`) holds what a run may take, and the run's journal keeps it (a journal from before has
none of the keys and reads as the old behaviour: nothing trimmed, Ultra HDR and extra images off). The file check asks
with everything allowed and keeps each photo's flags (`Candidate`), so flipping a choice changes the eligible set and
the counts at once, with no file read.

| Choice | Default | What is lost | Rule |
| --- | --- | --- | --- |
| Include portraits | on | Samsung's blur data | Samsung `DualShot` / `Depth` trailer |
| Trim odd-size photos | on | the last pixel column and/or row (one pixel at most) | width or height odd |
| Include Ultra HDR photos | off | the extra highlight brightness on HDR screens (the HEIC is the base picture) | `hdrgm` / `GainMap` in the XMP |
| Include photos with extra images inside | off | the extra picture (a depth map, a second shot) | an MPF picture over 64 KB, beyond the gain map of an Ultra HDR photo |

A photo stays for each choice that is off and applies to it, so the counts of "Staying as JPG" can overlap (an
Ultra HDR photo that is also odd-sized); the screen therefore states the number of different photos that stay, and
`eligible + staying = the JPGs the check looked at` (unit-tested for every combination of the options). Everything
else (Motion Photos, Samsung edit history, unreadable Samsung data, dated by file, editor files, an existing HEIC, too
large) is not a choice.

## Why Convert can be off (the gate)

Every photo is checked again at run time (SSIM floor, at least 10 % smaller, one retry ten higher) and simply stays a
JPG when it fails, so the estimate only answers "does this phone's encoder mostly work". It converts six sample
photos (`SpaceEstimate.samplePicks`) at qualities 70, 75 ... 90 (Smaller: from 65) and stops at the first quality where
at least **4 of 6** (two thirds, rounded up) look the same (SSIM at least the preset's floor) **and at least 2 pass**
(`QualityLadder.isGood`); when no quality gets there, the one with the most passing samples, then the most that look the
same (lowest on a tie). A sample **passes** when it looks the same and its HEIC is at least 10 % smaller. The second
condition matters for small, easy photos: they reach the floor at the first quality while their HEIC is bigger than the
JPG, and the bigger photos only get smaller from the next quality up (seen on the emulator: stopping at 70 said "not
smaller", 75 passed 5 of 6). **A run is offered when at least 2 samples pass.** The line under the title then says, with
the measured numbers:

- offered: "4 of 6 sample photos made a good HEIC: about 2 of 3 photos are expected to convert, about 2.2 GB smaller
  (estimate), once the JPGs leave Trash" (saving and the free space a run needs follow the share that passed, not all
  eligible photos);
- samples look the same but are not smaller: "At the quality that looks the same (75), this phone's HEIC is 94% of the
  JPG's size on average, measured on 6 sample photos. Converting would save almost nothing, ...";
- too few look the same at any quality tried, or the encoder made no HEIC at all: said as such;
- no photo left under the choices, or not enough free space for the HEICs while the JPGs wait in Trash: said as such.

Samples come from the middle of the sizes (not the smallest 15 %, nothing under 400 KB; if that leaves fewer than six,
the six largest), evenly spread with both ends of that band in, plus the portrait and the night shot (taken 21:00 to
05:00 local time) nearest the middle of the band when there are any; ties go by position so the picks are the same
for the same library. Photos that need a choice (Ultra HDR, extra images) are not sampled while enough plain ones exist,
so the picks do not move when a choice is flipped.

**Details** (collapsed by default) lists each sample: its size, SSIM, HEIC size and share of the JPG at every quality
tried, why it did not pass, and the chosen quality. The same numbers go to `logcat` (tag `HeicConvert`): the six picks
(id, size, kind), one `estimate:` line per quality, and the final `estimate: decision=... passed=4/6 ...` line; the
file check logs `scan: jpgs=... candidates=... stay=...` and the number of photos each choice concerns.

When High fails and Smaller would pass, the banner offers Smaller (the other preset is estimated at once in that case).

## UNVERIFIED (nothing can be tuned on real photos here; each is a named constant)

| Constant | Value | Check on the phone |
| --- | --- | --- |
| `QualityLadder.REQUIRED_SHARE_NUM/DEN` | 2/3 (4 of 6) | does the chosen quality land where the run's own check passes most photos? |
| `SpaceEstimate.MIN_PASSED` | 2 | the run's `converted / (converted + too little gain + failed check)` against the estimate's "about a of b" |
| `QualityLadder.MAX_RATIO` | 0.9 | (unchanged) |
| `SpaceEstimate.LOW_SHARE`, `MIN_SAMPLE_BYTES` | 15 %, 400 KB | whether the samples' share that passes matches the whole library's |
| `SpaceEstimate.NIGHT_FROM_HOUR`, `NIGHT_UNTIL_HOUR` | 21, 5 | is "taken at night" a hard photo for the S24 encoder |
| `SkipRules.MPF_EXTRA_LIMIT` | 64 KB | the S24's 608 "extra images" are depth maps or second shots, and what a gain map weighs there |
| `SkipRules.TRAILING_SLACK` | 1 KB | bytes after the picture on S24 Ultra HDR files that the index does not list |
| Ultra HDR base picture only | on API 34+ | an Ultra HDR JPG converted on the S24 looks like the same photo on a normal screen |

## The id remap hook

A store of the app's own that keys something by MediaStore id registers once per process:

```kotlin
MediaIdRemap.register(object : MediaIdStore {
    override val name = "smart search"
    override fun remap(changes: List<IdChange>): Boolean { /* move each oldId's entry to newId */ return true }  // false: could not move or save, the JPG stays
})
```

`IdChange(oldId, newId, old: FileId, new: FileId)` carries the new file's name, folder and size, which stores that
check an entry against its file (`SameFile`) need. `remap` must be idempotent and must accept reversed changes
(Undo all and crash recovery call it with `IdChange.reversed()`); it runs off the main thread after the HEIC is
published and checked, before the JPG goes to Trash. **A throw or a `false` is logged and reported, and the photo
stays a JPG** (its HEIC is taken back, the JPG does not go to Trash): answer `false` when the data could not be moved or
saved, and `true` for anything that is only a rebuildable cache (a `false` stops the photo). Built in (`BuiltInRemaps`):
dates set in Photos (`date_overrides.json`), albums of the user's own (members and cover), memory covers
(`memories.json`), People (`PeopleEngine.movePhotos`: faces, names and cannot-links move, the scan marker takes the HEIC's
version so it is not scanned again), and tags (`TagStore.remap`, ratings and colour labels with them: false while the tags
file cannot be read or the move could not be saved; docs/TAGS.md section 4). The JSON stores answer only after their write
is on disk (`BuiltInRemaps.flush()` is true), so a stuck writer keeps the JPG too.

Undo all and the "HEIC is gone" path (`ConvertRun.undo`) are all or nothing for a batch: if any store cannot give the photos
back to their JPGs, no HEIC is deleted and no photo is noted as undone, the stores that did move are put right again, the
screen says so (`State.undoBlocked`) and Undo all can be asked again.

Not remapped, on purpose: the library index, Cleanup's fingerprints and the places index rebuild from MediaStore
(the HEIC is fingerprinted and placed like any new photo); favourites are MediaStore's own (copied).

## Files

`no_backup/heic-convert/journal.jsonl` (the last run: which photos and how far each got, compacted to one line a
photo at the end) and `support.json` (the self-test's answer per app version and system build);
`cache/heic-convert/` (the HEIC being made, the estimate's samples). Both are on Settings > Privacy > On this phone
only.

## Measured on the emulator (stax_test, API 35 arm64, 2 GB, software HEVC encoder)

| | |
| --- | --- |
| Self-test (1024 x 768 ramp + noise, q70) | PSNR 42.1 dB, passes (floor 35) |
| Estimate, 6 samples at q70 | SSIM 0.9859 to 0.9893, ratio 0.58, about 30 s with the file check |
| 12 MP photo (4000 x 3000) | read + decode 88 to 143 ms, encode + decode-back check 0.8 to 1.4 s |
| 23.5 MP photo (5600 x 4200) | read + decode 239 ms, encode + check 2.2 s, in the app process (192 MB heap) |
| 48 MP photo (8000 x 6000) | skipped as too large: the budget there is about 26.8 MP |
| 8 photos, 29.0 MB of JPG | 17.1 MB of HEIC (0.59), 11.9 MB smaller, all at q70, about 12 s |

Checked there: EXIF (DateTimeOriginal, OffsetTimeOriginal, make, model, GPS) survives; an orientation-6 JPG comes
out 3000 x 4000 with Orientation 1; DATE_TAKEN equals the JPG's; the favourite mark is copied; an album member, its
cover and a date set in Photos move to the HEIC and back with Undo all; both Trash paths (system dialog per batch,
and silent with media management), Undo all on both; Pause, Resume, Cancel (stops after the current photo, keeps what
is done); "Only while charging" waits while discharging and starts when plugged in; the process killed mid-run: the
system restarted the work after its backoff (about 45 s), the run went on by itself as background work (a
foreground start from the background is refused and handled), and ended with exactly one HEIC per JPG and no
pending leftovers.

## Checking on the emulator (12-25 changes: odd-size trim, Ultra HDR, extra images, the gate)

The unit tests cover the rules, the gate, the sampling, the trim maths, the EXIF patch and the totals (JVM only). What
only a device shows is `PhotoConverter.prepare` with a trimmed frame and the real encoder, and the screen. **Not yet run:
the builder never got the emulator lock (about 100 minutes of waiting), so this is the procedure and what to expect.**
Release build (`./gradlew --offline -q :app:assembleRelease`, R8 on), emulator-5556 only, under `tmp/emu-lock.sh`:

1. `tools/heic/make_fixtures.py OUT_DIR` (host; ffmpeg and sips), then push the six files to `/sdcard/DCIM/HeicMaxFix/` and
   scan them (`am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file://...`). Note the library as found
   first (`content query --uri content://media/external/images/media`), install the release APK, `pm clear`, grant the
   media permissions and POST_NOTIFICATIONS, `appops set com.markfoundry.gallery MANAGE_MEDIA allow`.
2. Library, Cleanup, "Save space: JPG to HEIC". Expect in `logcat -s HeicConvert`: `scan: ... oddSizes=2 ultraHdr=2
   extraImages=2` plus the sample photos already on the emulator, and the options rows with those counts. Default options:
   the two odd photos and the plain one are eligible; Ultra HDR on adds `..13` (not `..15`, which also has extra images),
   extra images on adds `..14`; "Staying as JPG" counts add up (`eligible + stay` = the JPGs listed).
3. Convert. Expect: `..11` becomes a 2000 x 1500 HEIC, `..12` a 1500 x 2000 HEIC with Orientation 1 and no thumbnail (read it
   back: `sips -g pixelWidth -g pixelHeight`, and the EXIF PixelXDimension/PixelYDimension are the new size); `..13` with
   Ultra HDR on logs `srgb: gain map not carried, base picture only` (API 34+) and its HEIC matches the JPG's base picture
   (compare with ffmpeg `ssim`); `adb logcat -b crash -d` shows nothing for the app. The estimate's Details row lists the
   six samples; `estimate: decision=... passed=a/b` is in the log.
4. Restore the emulator: Undo all, delete `/sdcard/DCIM/HeicMaxFix` and rescan, `pm clear`, delete every screenshot.

## Only the S24 can tell

The hardware HEIC image encoder's output (size, quality per setting, speed: the ladder picks the phone's own
quality on the samples), Samsung portrait files and their trailers as the rules read them, wide-gamut (Display P3)
camera JPGs and how many fall under "vivid colours", real time per photo and battery over 1,508 photos, the
foreground service under One UI's battery rules, the system Trash dialog for 200 photos and Samsung Gallery's view
of the HEICs and of the JPGs in Trash, and whether DATE_TAKEN and the favourite mark show in Samsung Gallery.

## From the photo's own menu: Convert to HEIC... and Compress... (owner request 12-25)

In the viewer's More menu (a JPG gets both, a PNG or WebP gets Compress; not videos, GIF, HEIC, AVIF or Trash items) and in
the selection menu (before Details). Code: `convert/Single*.kt`, `convert/CompressPlan.kt`, `ui/viewer/convert/*`.

**Convert to HEIC...** A Dot sheet. For one photo the HEIC is really made (off the main thread, background priority, with a
spinner) at the chosen quality and shown as "about 3.1 MB to 1.4 MB, 53% smaller"; High starts at 70 and Smaller at 65 with
the preset's SSIM floor, one retry 10 higher, and "This photo would not get smaller, so it stays a JPG" when the HEIC is not
at least 10 % smaller. That checked file is kept in `cache/heic-convert/single-preview` and published as it is when Convert
is tapped at the same setting (one encode, not two). The bulk skip reasons become findings (`SingleRules`): warnings the
owner ticks (Motion Photo as a still, Ultra HDR, extra images, Portrait, vivid colours, and an odd size, which loses one pixel
row or column through the bulk tool's `OddSize` and starts ticked, like its "Trim odd-size photos"), notes (already small, dated
by its file only: the HEIC keeps that date through a date set in Photos), and
blocks (not a JPG, too large for memory, a HEIC of that name already there, unusual JPEG, Samsung edit history or data the
app cannot read, data after the picture nothing explains, location access off, damaged EXIF, unreadable, no gain). "Keep the
JPG" (default) saves `<name>.heic` beside it and touches nothing else. "Move the JPG to Trash" remaps favourites, albums,
People, tags, dates and memory covers to the HEIC (`MediaIdRemap`; a store that does not take a photo over, such as tags that
cannot be saved, leaves the JPG alone and not in Trash, as in the bulk run; the run stops before an encode when a store already
knows it would refuse, `End.NOT_READY`), then asks the system for Trash and waits (`TrashWait`). What the wait ends with decides
what is done (`SingleSettle`): every JPG in Trash is done; a dialog the asking screen saw answered, three seconds
(`MediaActions.answered` of the screen that asked) before a JPG that is still not in Trash, is a "no": the stores go back to the
JPG, and only after that does the date rule of the HEIC apply (a reversal moves a date override back onto the JPG), and the line says "The JPG stayed". No answer in two
minutes (the phone slept with the dialog up) or Cancel is not a "no": the stores stay on the HEIC, the journal keeps the photo,
and the line says "The JPG moves to Trash when you allow it"; the answer, whenever it comes, settles it a moment later
(`MediaActions.onAnswered`), and so does the next start or run. The journal is deleted only when no photo is undecided or half done.
Undo (the shell's snackbar) reads the JPG's state when it runs: it brings the JPG back from Trash (one request for all the
photos), confirms it is out, reverses the remap (the HEIC stays when a store does not take its data back, and the stores that did
are put on the HEIC again), and only then deletes the HEIC, never while its JPG is in Trash or gone (`SingleUndo`).

**Compress...** Medium (quality 80), Small (65), Tiny (50), and Resize: keep, 2048, 1600 or 1080 px on the long side (only
the ones that shrink this photo). The size is read off the real photo: decoded once at the target size
(`ImageDecoder.setTargetSize`, held only while the sheet is open), compressed into a stream that only counts, debounced 250
ms and replaced when a chip moves. PNG and lossless WebP have no quality, so only Resize is offered. Saved as
`<name>_compressed.jpg` (numbered when taken) with its EXIF (PNG included), date and location unless "Remove location" is on; a date the
file's times gave, or one the EXIF could not carry, is kept through a date set in Photos (shown as an estimate); or over the
original through `OriginalWrites.replace` (backup, checked write, Undo for an hour) when Settings > When saving an edit and
the photo (`ReplaceRules`) allow it; Ask offers both, Copy offers a copy only, Replace starts on replacing. Nothing is saved
that is not smaller. Ultra HDR and Motion Photos ask for a tick (the gain map and the moving part are dropped) and are
copy-only. A selection is always saved as copies.

**Runs.** `SingleEngine` is the app's, not the sheet's: a run continues when the viewer closes or the phone turns, and its
result (and Undo) comes in the shell's snackbar. Conversion is the bulk tool's own `ConvertRun` loop over its own journal
(`no_backup/heic-convert/single.jsonl`, put right at the next start, and before every run, like the bulk run) and its own temp
folders; the bulk journal is never touched. The work runs on the engine's own two threads at background priority. A
selection of three or more photos also keeps the process in the foreground with a notification and Cancel
(`SingleRunWorker`, channel `single_convert`, ids 4124 and 4125); a run the system ended anyway is told at the next start
("A conversion stopped part way ...").

**One lock (`SingleGate`).** One process-wide gate: a single-photo run, its estimate and its Undo on one side; the bulk
tool's estimate, run (the worker waits for it) and Undo all on the other, which may overlap each other as before. A refused
side says "A bulk conversion is running." or "Another conversion is running."

**Compress rules that need the opened file.** An animated WebP or PNG is not offered (a smaller file would keep one frame; in a
selection it stays and is counted). The decoder is the truth about an Ultra HDR gain map: one the file's XMP did not show is
found at decode and treated as Ultra HDR (Convert asks for the Ultra HDR tick, or the photo stays; Compress asks the HDR tick
and Replace is blocked). Replace is blocked for Samsung edit history, camera data or portrait data (a copy goes on, with a
note), and while the editor's one-hour backup of the photo exists (a second replace would lose the first original). "Remove
location" is honoured when replacing, and a location Photos cannot read no longer blocks a replace that removes it. A selection
is checked photo by photo.

**For the integrator.**
- `ConvertEngine` takes `SingleGate.gate` in `estimate` (waits), `runWork` (waits, Pause ends the wait), `undoAll` and
  `afterSystemDialog`; `start` only queues, the encode is `runWork`.
- "A selection of more than about 10 photos uses the bulk worker" is not done: the worker's journal has no "keep the JPG"
  mode and no item list. Selections run in the app's process, kept in the foreground by `SingleRunWorker`; a run the system
  ends anyway loses its remaining photos (they stay as they were) and is told at the next start.
- `DateOverrideStore.setKeys` got an `estimated` parameter; `MediaActions` got `onAnswered`; `HeicSupport.cached` reads the kept answer.
- The notification ids 4124 and 4125 are named constants (`SingleNotifications`): list them in `NotificationIdsTest` after usbbackup lands.

**UNVERIFIED (nothing here was tuned on real photos).** Check each on the S24.
1. Start qualities 70 and 65 and their floors 0.98 and 0.96 were tuned on the emulator's software encoder; the S24's hardware
   encoder maps quality its own way and a single photo has no per-phone ladder. Convert five camera JPGs, read the sizes (the
   emulator gave 0.5 to 0.6) and look at one at 100 %.
2. "At least 10 % smaller" for one photo you chose: it may be too strict for an owner who only wants the HEIC.
3. Compress qualities 80, 65 and 50 and the 2,000 byte allowance for the carried EXIF in the estimate: compare the estimate
   with the saved size on five photos (expect within a few percent).
4. Vivid colours (more than 1 % of the photo outside sRGB by more than 3/255) is a warning here; Samsung edit history and
   other Samsung data are blocks even with the JPG kept: they could be warnings when the JPG stays.
5. Two minutes to answer the system's Trash dialog (a "Deny" is noticed after three seconds). After two minutes nothing is
   undone: the stores stay on the HEIC and settle when the dialog is answered. If the process dies with the dialog still up
   and the owner allows it later, the JPG goes to Trash while its stores were already put back on it at the next start:
   restore it from Trash and nothing is lost. Check: sleep the phone with the dialog up, allow it three minutes later, and see
   where the albums and tags are.
6. A photo dated only by its file keeps its date through a date set in Photos (shown as an estimate): check where the HEIC sorts.
7. The sizes of 12 MP and larger photos: peak memory is the decoded picture plus the I420 frame plus the encoder's two
   buffers (about 4.5 bytes a pixel); the same budget as the bulk tool decides "too large".
8. The encode runs at background priority on the app's thread; HeifWriter's own handler thread keeps its default priority.
9. On the emulator the MediaStore row of a HEIC made by `HeifWriter` reads a wrong size (for example 24585 x 2055 for a
   2400 x 1800 photo), so Details shows that size; the file's own `ispe` is right and the picture shows correctly. The bulk
   tool publishes the same way. Check on the phone: Details of a converted HEIC.

10. New checks of the 12-25 review round, all by reading code and JVM tests, none on a phone: the animated WebP head (first
    64 KB, VP8X flag or ANIM/ANMF chunk) and APNG (`acTL` before `IDAT`) tests, `hasGainmap()` at decode (API 34+ only), the
    Samsung trailer kinds that block a replace (edit history, other, portrait), the single photo's 50 MB free margin (the
    bulk loop's 500 MB is kept for the bulk tool), the foreground notification of a selection (Android may refuse it when
    the run starts in the background), and the three seconds after an answer.

## Code

`convert/`: `JpegStructure`, `ExifBlock`, `SamsungTrailer`, `SkipRules`, `SpaceEstimate`, `QualityLadder`,
`EstimateGate` (`SampleResult`, `Round`, `Decision`, `GateVerdict`), `I420` (and `OddSize`, `PlaneCompare`,
`HeicBudget`), `ConvertJournal` (and `Allow`, `RunOptions`), `ConvertText`, `MediaIdRemap`, `ConvertPlan` (pure, with
JVM tests); `HeicCodec` (+ `HeicDecode`, `HeicSupport`, `ConvertFiles`), `PhotoConverter`, `HeicLibrary`, `ConvertRun`
(the per-photo loop on a port, crash-tested on the JVM), `ConvertStores`, `ConvertEngine`, `ConvertWorker`.
`ui/cleanup/HeicConvertScreen.kt`: the card and the screen.
