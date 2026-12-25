# Save space: JPG to HEIC (plan)

Owner request 25 Dec 2026: "convert JPG photos to HEIC, delete the JPG, to save storage". His camera folder has
1,508 JPGs (6.6 GB, 4.5 MB average; the S24 shoots portraits and some modes as JPG, the rest as HEIC at 1.9 MB
average). Dependency approved: `androidx.heifwriter:heifwriter:1.2.0` (Apache-2.0; pulls only annotation,
kotlin-stdlib and jspecify, all already shipped; its manifest asks for no permission; minSdk 29).

Everything below was read in the 1.2.0 sources (`-sources.jar`, sha256 checked against the Gradle module file) or
measured on the stax_test emulator (API 35, arm64, 2 GB) with a throwaway `app_process` harness and host-made
photo-like JPEGs (gradients, value-noise terrain, hard-edged buildings with window grids, wires, optics blur,
sensor noise sigma 1 to 3; 12 MP at JPEG q95 = 2.2 to 4.2 MB, so close to the owner's files).

## (a) HeifWriter, as it really behaves

- `Builder(path | fd, w, h, mode)`, `setQuality(0..100)` (default 100), `setGridEnabled` (default on),
  `setMaxImages` (1), `setPrimaryIndex` (0), `setRotation(0/90/180/270)`, `setHandler`, `setEncoderPreference`.
  Then `start()`, `addYuvBuffer` / `addBitmap` / draw to the input surface, `addExifData`, `stop(timeout)`,
  `close()`. `stop` takes milliseconds (the javadoc says microseconds; the code waits in ms).
- Encoder choice (`EncoderBase`): first `MediaCodec.createEncoderByType("image/vnd.android.heic")` (the phone's
  HEIC image encoder, usually hardware, tiles internally) if it supports the full size; otherwise the first
  `video/hevc` encoder that does 512 x 512, preferring one with constant-quality (CQ) mode, and the image is cut into
  512 x 512 grid tiles. No encoder at all: `IllegalArgumentException` from `build()`.
- Emulator: no HEIC image encoder; one `video/hevc` encoder, `c2.android.hevc.encoder` (software, 2 to 512 px, CQ
  with quality 0..100, VBR/CBR up to 10 Mb/s). GL_MAX_TEXTURE_SIZE 8192.
- **Bitmap mode is broken on the emulator**: tiles came back as noise (PSNR 6 dB, SSIM 0.1; a gray ramp 0, 128, 255
  came back as 129, 1, 126). Host ffmpeg decoded the same noise, so the encoder input (GL to codec surface) is at
  fault, and `stop()` still reported success. **Buffer mode (YUV 4:2:0) is exact**: the same ramp came back
  0->0, 16->16, 128->128, 255->255. So the converter uses `INPUT_MODE_BUFFER` with its own full-range BT.601 (JFIF)
  RGB to I420, the same colour maths as JPEG, and never trusts a "success" without decoding the file back.
- Buffer mode needs even width and height (`copyOneTileYUV` throws on odd sizes): odd sizes are a skip reason.
- **Thread leak**: `WriterBase` and `EncoderBase` start a `HandlerThread` per writer when no handler is given and
  never quit it (1,508 photos = 1,508 threads). The converter owns one handler thread per run, passes it to every
  writer, and quits it after the last `close()` (close posts to it).
- **Memory is Java heap, about 4.5 bytes a pixel**: `build()` allocates two `allocateDirect(w*h*1.5)` pool buffers
  (on ART these live in the managed heap) and the I420 frame is a `byte[]` of the same size. A 48 MP photo failed
  with OOM at 72 MB under a 192 MB heap after the pool took 144 MB. Budget: `w*h*4.5 <= 0.6 * Runtime.maxMemory()`
  and the existing `DecodeBudget`; above it the photo is skipped ("Too large for this phone"). On a 256 MB heap
  that is about 34 MP: 12 MP camera photos convert, 50 MP ones are skipped. The decoded source bitmap
  (4 B/px, native) is freed before the check decode.
- Detecting HEIC support up front: `MediaCodecList` has an `image/vnd.android.heic` encoder, or a `video/hevc`
  encoder that supports 512 x 512; then a **self-test** at first use: a 1024 x 768 ramp-plus-noise image is encoded
  and decoded back and must reach PSNR >= 35 dB. Fails or no encoder: the tool card is hidden and the screen says
  "This phone can't make HEIC". The result is kept per app version and build fingerprint.

## (b) EXIF

- `addExifData(0, block, off, len)` takes the APP1 payload **with** the `Exif\0\0` prefix. Measured: with the
  prefix, DateTimeOriginal, OffsetTimeOriginal, Make, Model and GPS all read back with ExifInterface; a bare TIFF
  block was accepted silently and every tag was lost.
- A small parser (`ExifBlock`, pure Kotlin, on `ByteSource`) walks the JPEG segments to the first SOS and returns
  the first APP1 that starts with `Exif\0\0` (XMP APP1s, extended XMP, ICC APP2, MPF APP2 are skipped; a truncated
  segment or a length past the end gives "no EXIF" rather than a throw).
- Orientation: ImageDecoder applies all eight EXIF orientations (mirrors too) and the decoded photo is upright, so
  the HEIC is written upright and the copied block is patched in place: Orientation = 1, PixelX/YDimension to the
  upright size, and the IFD1 thumbnail dropped when the photo was turned (it would show sideways). Measured on an
  orientation-6 file: upright + Orientation 1 decodes 3000 x 4000 at 48.6 dB; `setRotation(90)` also works but
  cannot express mirrored orientations, so it is not used.
- Everything else in the block (dates, offsets, GPS, make, model, lens, exposure, MakerNote) is copied byte for byte.
- Location: without ACCESS_MEDIA_LOCATION Android hands out the bytes with GPS zeroed. The JPG would go to Trash
  with its location only in the original. So the file is read with `setRequireOriginal`, and without the
  permission any photo whose EXIF has GPS tags is skipped ("Location access is off").

## (c) Colour

- HeifWriter tags nothing useful (BT.601 SDR, no ICC). A Display P3 JPEG converted as-is would shift colour.
- Decoding with `setTargetColorSpace(SRGB)` converts P3 to sRGB; the HEIC then decodes as sRGB and matches the
  sRGB rendering of the source (mean difference 0.6 of 255 on a 1024 x 768 P3 test image, both halves). Colours
  outside sRGB are clipped: 11 % of that deliberately saturated image was outside by more than 2/255.
- Rule: the header's colour space is read first (`info.colorSpace`). sRGB files convert. Wide-gamut files get a
  small extra decode (1/8 size, EXTENDED_SRGB, F16) and are skipped as "Vivid colours" when more than 1 % of pixels
  fall outside sRGB by more than 3/255; the rest convert. The real S24 must show how many of its JPGs this hits.

## (d) Skip rules (each is a counted reason on the screen)

> Changed 12-25 (owner report on the S24): an odd width or height is trimmed by one pixel instead of skipped, and Ultra HDR
> and extra images are opt-in choices. See HEIC-CONVERT.md, "Skip rules" and "Choices".

Cheap (library row only): not `image/jpeg`; odd width or height; above the pixel budget or 16,384 px a side;
already small (under 100 KB or under 0.1 bytes a pixel: messaging-app copies gain little and lose twice); newer than
7 days (only with that option); a replaced original still kept for Undo (`OriginalBackups`); our own editor outputs
(`_edit`, `_editN`, `_original`, `_rotated` names); a `.heic` of the same name already in the folder; hidden folders
(as Cleanup).
Head and tail read (256 KB + 64 KB a file, at the check): Motion Photo (XMP `MotionPhoto` / `MicroVideo`,
`Semantic="MotionPhoto"`, Samsung `MotionPhoto_Data`); Ultra HDR (`hdrgm`, `Semantic="GainMap"`, ISO 21496-1
APP2); extra images in an MPF index (a second image over 64 KB: gain maps, depth); JPEG kinds the converter does
not trust (CMYK/YCCK, 12-bit, arithmetic or lossless coding); a Samsung trailer (`SEFT` at the end, directory read
by name): `MotionPhoto*` = Motion Photo, `DualShot*` / `*Depth*` = Portrait, `PhotoEditor_Re_Edit_Data` = Samsung
edit history, known small metadata (`Image_UTC_Data`, `MCC_Data`, `Camera_Capture_Mode_Info`,
`Color_Display_P3`, `Photo_HDR_Info`, `Original_Path_Hash_Key`) is fine, anything else = "Other Samsung data".
Portraits convert only with "Include portraits" on (default on: the owner asked for exactly these), with the one-line
warning that the blur can no longer be re-edited.
At run time (full read): anything after the image's end that the head/tail check did not explain ("Extra data
inside"); wide gamut as in (c); location as in (b); a file that does not decode ("Can't read this photo").

## (e) Quality

> Changed 12-25: the quality is the lowest at which 4 of 6 samples look the same, not all six. See HEIC-CONVERT.md, "Why Convert can be off".

Emulator, software HEVC, 6 photo-like 12 MP JPEGs (q95), HEIC compared with the decoded JPEG (PSNR over RGB, SSIM
on luma in 8 x 8 windows):

| quality | size vs JPG (mean) | worst SSIM | worst PSNR | encode ms (12 MP) |
|---|---|---|---|---|
| 50 | 0.13 | 0.874 | 36.4 | 480-760 |
| 60 | 0.28 | 0.947 | 39.4 | 440-1080 |
| 65 | 0.37 | 0.968 | 41.0 | 460-1150 |
| 70 | 0.52 | 0.984 | 43.1 | 540-810 |
| 75 | 0.62 | 0.988 | 43.9 | 520-2120 |
| 80 | 0.74 | 0.993 | 44.8 | 660-860 |
| 85 | 0.91 | 0.995 | 45.7 | 680-920 |
| 90 | 1.04 | 0.996 | 46.2 | 710-900 |
| 95 | 1.21 | 0.997 | 46.8 | 770-940 |

q90 and above make files **bigger** than the JPG. "High (default)" = start at 70 with an SSIM floor of 0.98 (the
lowest tested quality that passes on every photo); "Smaller" = start at 65 with a floor of 0.96. These numbers are
the emulator encoder's; the S24's hardware encoder maps quality its own way. So the quality is chosen on the
phone: the estimate's sample photos are encoded at the start quality and it steps up by 5 (to 90 at most) until
every sample meets the floor and is smaller than its JPG; the run uses that. Each photo is still checked, retried
once 10 higher when it misses the floor, and kept as JPG when it still misses or is not at least 10 % smaller.

## (f) Space estimate

> Changed 12-25: samples come from the middle of the sizes, a run is offered when 2 samples pass, and the saving follows the share
> that passed. See HEIC-CONVERT.md, "Why Convert can be off".

Six eligible photos spread over the size range (sorted by size, evenly spaced picks) are really converted into
the cache folder (deleted at once). ratio = sum(HEIC) / sum(JPG) of those that passed; estimate =
(total eligible bytes) x (1 - ratio), shown as "About 3.4 GB smaller (estimate)" rounded to 0.1 GB. Fewer than
three passing samples: no estimate. The card then shows "About X GB". Free space needed before a run: the HEICs
must fit (estimate ratio x total + 500 MB margin), because the JPGs keep their space while in Trash; it is checked
again before every photo and the run pauses with "Phone storage is almost full".

## (g) The safe flow, per photo (`convert/ConvertRun`)

1. Read the JPG (`setRequireOriginal`), checks of (d), decode upright in sRGB, I420, encode into
   `cache/heic-convert/<id>.heic`.
2. **Check** the temp file: ImageDecoder header size equals the upright size; full decode; luma SSIM against the
   I420 Y plane we encoded (no second source decode) and mean chroma difference (U, V) under 3/255; file at least
   10 % smaller. Fail: retry once (quality + 10), then keep the JPG ("Didn't pass the check").
3. A pending row: same folder, `<base>.heic`, `image/heic`, IS_PENDING = 1, DATE_TAKEN = `fileDateMs` (camera or
   user date only); its id is journalled (`INSERTED`, fsynced) before a byte is written; bytes copied; publish through
   `LibraryCopies.published` (no row changed = failure, the row is deleted). The new row is read back (id, name,
   folder, size, DATE_MODIFIED) and its size must equal the temp file's; IS_FAVORITE copied. Journal `PUBLISHED`.
4. **Remap** ids everywhere (`convert/MediaIdRemap`, below), journal `REMAPPED`.
5. **Trash the JPG**: with media management, a direct IS_TRASHED write in the worker, chunks of 50; without it the
   worker cannot show a dialog, so verified photos wait and the screen asks "Move N JPGs to Trash" with one system
   dialog per chunk of up to 200 (through `MediaActions.trash`). Either way success is only what MediaStore then
   reports as trashed (as the Vault does). Journal `TRASHED`. A photo counts as converted only now.
Crash rules (`ConvertJournal.recover`, run at the next start of the screen or worker): `INSERTED` = delete our
row by its id (pending or not); `PUBLISHED` = reverse any remap, delete the HEIC (it is redone later);
`REMAPPED` = kept, waiting for its trash (the JPG and HEIC both exist, nothing is lost); trash asked but the
journal says nothing after it = read IS_TRASHED and move on. A JPG is never asked to go to Trash before its HEIC
is published, checked and remapped, because the trash step reads only `REMAPPED` entries from the fsynced journal.
Undo all (this run): restore the JPGs from Trash through `MediaActions.restore`, confirm IS_TRASHED = 0, reverse
the remap (new to old, with old name, folder and size), then delete our HEICs (our own files: no dialog; refused:
moved to Trash instead). A HEIC is never deleted while its JPG is not confirmed back. The journal is kept until the
Trash would have emptied (30 days) and then pruned.

Journal: `no_backup/heic-convert/journal.jsonl`, one JSON line per event, fsynced (about 100 bytes, 5 per photo),
folded on read; compacted to one line per photo at the end of a run. The worker gets only the run id.

### MediaIdRemap (hook)

```kotlin
data class IdChange(val oldId: Long, val newId: Long, val old: FileId, val new: FileId)   // FileId = name, folder, size
interface MediaIdStore { val name: String; fun remap(context: Context, changes: List<IdChange>) }  // idempotent
object MediaIdRemap { fun register(store: MediaIdStore); fun apply(context, changes): List<String /* failed */> }
```
Implemented now: dates set in Photos (`date_overrides.json`: the key gets the new id, name, folder and size, or
`SameFile` would drop it), albums of the user's own (`virtual_albums.json`: members and covers), memory covers
(`memories.json`), People (through `PeopleEngine` under its lock: faces and cannot-link rows move to the new id and
the photo marker gets the HEIC's version, so the scanner does not rescan it and wipe names given by hand). Undo
applies the reversed changes. Rebuild themselves, nothing to do: the library index (MediaStore sync), Cleanup
hashes (rescans), places and trips (read from the new file, whose GPS is kept), hidden and pinned albums (keyed by
folder), share and Motion clip caches (named for the old id, expire). Smart search registers its vector index
with one line in its own init: `MediaIdRemap.register(SmartIndexRemap)` (docs/HEIC-CONVERT.md).

## (h) UI

Library > Cleanup overview gets a tool card under the five categories: "Save space: JPG to HEIC" with "1,508 JPGs,
6.6 GB" and, once estimated, "About 3.4 GB". Hidden when the phone can't make HEIC or nothing is eligible.
It opens a screen inside Cleanup's own back stack (Dot kit, Look tokens, `LocalMotion`, 48 dp targets):
- Summary card: eligible count and size, the estimate (with "Estimating..." while the six samples run), and
  "N can't be converted" opening the reasons with counts.
- Options: Quality (High, Smaller: filter chips); Include portraits (switch, on, with "Portrait blur can't be
  re-edited after converting."); Only photos older than 7 days (off); Only while charging (on for runs over 200
  photos, and it says so; off below).
- "Convert N photos" -> dialog: "Each JPG becomes a HEIC in the same folder. The JPG goes to Trash for 30 days, so
  nothing is deleted for good, and the space comes back when Trash empties. Portraits lose their re-editable blur.
  Some apps and older computers can't open HEIC." [Convert] [Cancel]. POST_NOTIFICATIONS is asked here, once.
- Running: a WorkManager foreground worker (dataSync, as People "Scan now"), notification and screen both say
  "Converted 120 of 1,508, 310 MB smaller so far"; Pause (resumes from the journal) and Cancel (stops; what is done
  stays, with Undo). TalkBack hears progress every 10 %. Waiting for the charger and storage-full states.
- Without media management: "120 converted. Move their JPGs to Trash" button and a line saying Android asks once per
  200 photos (and that granting media management in Settings skips the question).
- Done: "2.4 GB smaller once Trash empties. 1,480 converted, 28 skipped: 14 Motion Photos, ..." with Undo all and
  a failures list with reasons. An interrupted run shows a banner with Finish and Undo.
Settings > Privacy lists `no_backup/heic-convert` (journal) and `cache/heic-convert` (temp files and samples).

## (i) Risks and tests

Risks: an encoder that says yes and writes garbage (self-test plus a per-photo decode check); the S24's hardware
encoder quality scale (quality chosen on the device); heap for big photos (budget, skip); Samsung trailer names
not in our list (skipped, counted, visible); Trash dialogs per chunk without media management; DATE_ADDED becomes
the conversion day (DATE_TAKEN kept, the grid sorts by it); XMP from other apps is not carried (HeifWriter writes
EXIF only); the HEIC's file date is the conversion day; Android 15's 6-hour daily dataSync limit (the run resumes).
Failing-first unit tests: EXIF block extraction and patching (multiple APP1, XMP first, truncated, little and big
endian, missing tags, IFD1), JPEG structure (SOF kinds, image end, trailing bytes), Samsung trailer, MPF, skip
rules, estimate maths and sample picks, quality ladder, journal fold and recovery (each crash point), id remap per
store (incl. reverse), space accounting, I420 maths. Emulator: generated JPEGs (12 MP, orientation 6 and a mirror,
P3, Motion Photo, Samsung-trailer portrait, 8000 x 6000) converted through the app; decode back, EXIF re-read,
colour, a crash injected between steps then recovery, cancel, resume, Undo all.
