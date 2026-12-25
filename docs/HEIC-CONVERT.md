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
- **Screen**: the file check ("Checking 300 of 1,508 JPGs"), then the number of JPGs and bytes, the estimate (six
  photos really converted into the cache), Quality (High (default) / Smaller), Include portraits (on, with the blur
  warning), Only photos older than 7 days (off), Only while charging (on by default above 200 photos, and it says
  so), "Convert N photos", and "Staying as JPG" with every reason and its count. Photo location access can be
  allowed from the "hidden location" row; the check then runs again.
- No run is offered when too few of the six samples made a good HEIC (an encoder that fails at full size is caught
  there, not 1,508 photos later).
- **Confirm dialog**: the HEIC is made next to the JPG and checked, only then the JPG goes to Trash for 30 days,
  nothing is deleted for good; portraits lose Samsung's blur data; some apps can't open HEIC; and either "Android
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
2. Decoded upright in sRGB (`ImageDecoder`, every EXIF orientation applied), turned into full-range BT.601 I420, and
   encoded with `HeifWriter` in buffer mode (the bitmap mode wrote noise on the emulator and still said it
   succeeded). EXIF goes in with Orientation 1, the new pixel size and no thumbnail when turned.
3. The HEIC in the cache is decoded back and compared with the frame it was made from: same size, chroma within 3
   of 255, luma SSIM at least the preset's floor (0.98 High, 0.96 Smaller), at least 10 % smaller than the JPG. A
   miss on the floor is tried once 10 higher.
4. A hidden (pending) row `<base>.heic` is inserted in the JPG's folder and volume; its id is journalled (`ins`)
   before a byte is written; the bytes are copied and fsynced; it is published through `LibraryCopies.published`
   (a publish that changes nothing is a failure) and read back: size equal, decodes at 1/8 with the frame's size.
   DATE_TAKEN is the camera's date (MediaStore also reads it from the EXIF); the favourite mark is copied.
5. `pub`, then the id remap (below), flushed to disk, then `map`.
6. The JPG goes to Trash through the system's request on the screen (below), then `trash`.

Crash rules (`ConvertRun.recover`, run at every start, resume, Cancel and screen open): `ins` without `pub` deletes
the row; `pub` without `map` reverses the remap and deletes the HEIC (the JPG never moved); `map` waits for Trash and
becomes `trash` once MediaStore says the JPG is there (or gone for good). A failure that is not a crash rolls the
photo back the same way at once and keeps the JPG ("couldn't be saved"). A row inserted before its id reached the
journal is the one leftover possible: it stays hidden and MediaStore removes pending rows after a week.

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

Quick rules (library row only): not a JPG, odd width or height, more pixels than `HeicBudget` (heap 4.5 bytes a
pixel, 60 % of the heap, and the decode budget), already small (under 100 KB or 0.1 bytes a pixel), last 7 days
(when chosen), **dated only by its file times** (MODIFIED, ADDED, UNKNOWN: the HEIC is a new file and would show
today; camera, file-name and set-in-Photos dates are kept), an editor Undo still pending, made by the editor
(`_edit`, `_original`, `_rotated`), a HEIC with the same name already in the folder.

File rules (first 256 KB, last 64 KB): unreadable, Motion Photo (XMP or Samsung trailer), Ultra HDR, extra MPF
images over 64 KB, unusual JPEG (not 8-bit baseline/extended/progressive with 1 or 3 components, Adobe transform),
Samsung edit history, Samsung data the app can't name, portraits when not included, damaged EXIF, GPS without photo
location access. At run time: data after the image that no trailer explains, vivid colours (more than 1 % of a 1/8
decode outside sRGB by more than 3/255), failed check, too little gain, not saved, **no longer there** (moved or
deleted before its turn). The two in bold were added while building (not in the plan).

## The id remap hook

A store of the app's own that keys something by MediaStore id registers once per process:

```kotlin
MediaIdRemap.register(object : MediaIdStore {
    override val name = "smart search"
    override fun remap(changes: List<IdChange>) { /* move each oldId's entry to newId */ }
})
```

`IdChange(oldId, newId, old: FileId, new: FileId)` carries the new file's name, folder and size, which stores that
check an entry against its file (`SameFile`) need. `remap` must be idempotent and must accept reversed changes
(Undo all and crash recovery call it with `IdChange.reversed()`); it runs off the main thread after the HEIC is
published and checked, before the JPG goes to Trash. A throw is logged and the run goes on. Built in
(`BuiltInRemaps`): dates set in Photos (`date_overrides.json`), albums of the user's own (members and cover),
memory covers (`memories.json`), and People (`PeopleEngine.movePhotos`: faces, names and cannot-links move, the
scan marker takes the HEIC's version so it is not scanned again). The JSON stores are flushed before Trash.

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
owner ticks (Motion Photo as a still, Ultra HDR, extra images, Portrait, vivid colours), notes (odd size trimmed by one
pixel row or column, already small, dated by its file only: the HEIC keeps that date through a date set in Photos), and
blocks (not a JPG, too large for memory, a HEIC of that name already there, unusual JPEG, Samsung edit history or data the
app cannot read, data after the picture nothing explains, location access off, damaged EXIF, unreadable, no gain). "Keep the
JPG" (default) saves `<name>.heic` beside it and touches nothing else. "Move the JPG to Trash" remaps favourites, albums,
People, tags, dates and memory covers to the HEIC (`MediaIdRemap`, now with tags), then asks the system for Trash; a JPG
that Android then did not trash (declined: three seconds after the dialog is answered, `MediaActions.answered`; or no answer in two minutes) gets its stores back and both files stay, and the
line says "The JPG stayed". Undo (the shell's snackbar) restores the JPG, confirms it is out of Trash, reverses the remap, and
only then deletes the HEIC (`SingleUndo`).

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
(`no_backup/heic-convert/single.jsonl`, deleted at the end, recovered at the next start like the bulk run) and its own temp
folders; the bulk journal is never touched. One run at a time (`SingleGate`), never beside a bulk run ("A bulk conversion
is running.").

**For the integrator.**
- `ConvertEngine`'s run lock is private and that file is heicmax's, so a single run only reads the bulk state. The other
  direction needs one line each in `ConvertEngine.start` and `runWork`: refuse while `SingleGate.gate.busy`.
- "A selection of more than about 10 photos uses the bulk worker" is not done: the worker's journal has no "keep the JPG"
  mode and no item list. Selections of any size run in the app's process with progress and Cancel in the sheet.
- `DateOverrideStore.setKeys` got an `estimated` parameter; `BuiltInRemaps` registers tags.

**UNVERIFIED (nothing here was tuned on real photos).** Check each on the S24.
1. Start qualities 70 and 65 and their floors 0.98 and 0.96 were tuned on the emulator's software encoder; the S24's hardware
   encoder maps quality its own way and a single photo has no per-phone ladder. Convert five camera JPGs, read the sizes (the
   emulator gave 0.5 to 0.6) and look at one at 100 %.
2. "At least 10 % smaller" for one photo you chose: it may be too strict for an owner who only wants the HEIC.
3. Compress qualities 80, 65 and 50 and the 2,000 byte allowance for the carried EXIF in the estimate: compare the estimate
   with the saved size on five photos (expect within a few percent).
4. Vivid colours (more than 1 % of the photo outside sRGB by more than 3/255) is a warning here; Samsung edit history and
   other Samsung data are blocks even with the JPG kept: they could be warnings when the JPG stays.
5. Two minutes to answer the system's Trash dialog (a "Deny" is noticed after three seconds); an answer after the two minutes
   leaves the JPG in Trash with its stores on the HEIC reversed (restore it from Trash and nothing is lost).
6. A photo dated only by its file keeps its date through a date set in Photos (shown as an estimate): check where the HEIC sorts.
7. The sizes of 12 MP and larger photos: peak memory is the decoded picture plus the I420 frame plus the encoder's two
   buffers (about 4.5 bytes a pixel); the same budget as the bulk tool decides "too large".
8. The encode runs at background priority on the app's thread; HeifWriter's own handler thread keeps its default priority.
9. On the emulator the MediaStore row of a HEIC made by `HeifWriter` reads a wrong size (for example 24585 x 2055 for a
   2400 x 1800 photo), so Details shows that size; the file's own `ispe` is right and the picture shows correctly. The bulk
   tool publishes the same way. Check on the phone: Details of a converted HEIC.

## Code

`convert/`: `JpegStructure`, `ExifBlock`, `SamsungTrailer`, `SkipRules`, `SpaceEstimate`, `QualityLadder`, `I420`
(and `PlaneCompare`, `HeicBudget`), `ConvertJournal`, `ConvertText`, `MediaIdRemap`, `ConvertPlan` (pure, with JVM
tests); `HeicCodec` (+ `HeicDecode`, `HeicSupport`, `ConvertFiles`), `PhotoConverter`, `HeicLibrary`, `ConvertRun`
(the per-photo loop on a port, crash-tested on the JVM), `ConvertStores`, `ConvertEngine`, `ConvertWorker`.
`ui/cleanup/HeicConvertScreen.kt`: the card and the screen.
