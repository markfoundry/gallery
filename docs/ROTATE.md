# Rotate

Owner report of 25 Dec 2026: "I rotated one HEIC photo; once rotated its size doubled and it became JPG." On the owner's
phone `20261218_134243.heic` (769,659 B) became `20261218_134243_rotated.jpg` (1,694,585 B, 2.2x). Branch `feat/rotatefix`.

## What was wrong

`RotateEngine` handled only JPEG. Every other format went to `Rotating.reencodedCopy`: decode (down-sampled to 8192 px),
`Bitmap.compress(JPEG, 95)`, saved as `<stem>_rotated.jpg`. That changed the format, doubled the size (HEIC compresses
about twice as well as JPEG at the same quality), dropped transparency (PNG), dropped EXIF (date taken, GPS, camera:
`Bitmap.compress` writes none), dropped any HDR gain map and silently shrank photos above 8192 px.

## The rule

A rotate keeps the file's format and its size class. A JPEG copy is made only when the owner asks for it by name.

| File | What Rotate does | Name |
|---|---|---|
| JPEG | EXIF Orientation, 2 bytes in place, checked on a temp copy first (unchanged). Without location access, or no inline Orientation: a lossless copy. | same file, or `<stem>_rotated.jpg` |
| HEIC, HEIF (still) | The container's `irot` property changes, no re-encode. In place when every item that must turn has its own `irot`; else a rebuilt copy. | same file, or `<stem>_rotated` with the file's own extension (`.heic`, `.heif`, `.hif`) |
| HEIC the lossless turn refuses (see "Refused" below) | A dialog "Rotate as a new HEIC copy?" says what the copy loses, and **nothing is encoded until the user says yes**. Then: HEIC re-encode with HeifWriter at a quality that lands near the old size (at most 1.3x), EXIF carried, full resolution. | `<stem>_rotated` with the file's own extension |
| PNG | Decoded, turned, written as PNG. Lossless, transparency kept (see-through pixels move untouched). | `<stem>_rotated.png` |
| WebP (still) | Decoded, turned, written as WebP in the same mode: lossless stays lossless, lossy searches the quality for a size within 1.3x. | `<stem>_rotated.webp` |
| Animated PNG, animated WebP, GIF, HEIC or AVIF sequence | Not rotated. One line says why ("only the first frame would be kept"). Nothing is written. | |
| AVIF, BMP, ICO | The phone cannot write them again: a dialog explains and offers "Save as JPEG copy". Nothing is made unless the user taps it. | `<stem>_rotated.jpg` |
| Camera RAW, TIFF, JPEG XL, anything the phone cannot read | Not rotated, one line says why. | |
| Anything above, when no encoder fits or the copy would pass 1.3x the size | The dialog offers "Save as JPEG copy" (it says transparency turns white for a PNG, and, when the photo is too big to decode whole, the smaller pixel size the copy will have). A "no" to the HEIC dialog never leads to this one; a "yes" that then fails does. | `<stem>_rotated.jpg` |

The format is read from the file's first bytes (`FormatSniffer`), not from the library's type: a HEIC listed as image/jpeg
is a HEIC. Motion Photos and Ultra HDR JPEGs keep the JPEG rule (2 bytes in place; the video and the gain map are
untouched).

Words the user reads (`RotateText`): "Rotated" (JPEG), "Rotated, still HEIC, same size", "Saved a rotated copy" (JPEG),
"Saved a rotated copy as HEIC / PNG / WebP", and for a refusal the reason itself, for example "GIFs can't be rotated here:
only the first frame would be kept." A copy made while the app may not read the photo's location adds "Location could not
be copied: the app is not allowed to read it." (the editor's own note). A tap while another rotate is working says "Still
rotating the last photo".

**The HEIC copy offer.** Every refusal of the lossless turn (not only the unreadable files) ends in a dialog, never in a
silent re-encode, because the re-encoded copy is a weaker file: it loses an HDR gain map or tone map, depth and other
auxiliary images, the embedded thumbnail, colours beyond 8-bit sRGB, XMP (including a Samsung motion-photo pointer),
maker notes and any Exif outside the carried tags, and the location when the app may not read it. It is also a second lossy
encode, and a new photo: favorites, tags, albums and a date the user set stay on the original (only the camera date is
carried). The dialog lists those and the original stays as it is. A HEIC image sequence is the one refusal that offers
nothing.

**Where a copy goes.** Next to the original: same folder, and the same storage volume (a photo on an SD card gets its copy
there; when that volume refuses it, or the volume cannot be told, the phone's own storage). Its name is
`<stem>_rotated.<ext>`; a `.heif` or `.hif` original keeps that extension and gets `image/heif`, a `.heic` one `image/heic`
(the type follows the extension, so MediaStore does not append a second one).
## HEIC: how the lossless turn works

`irot` is a 1-byte item property: the low 2 bits are the angle, anticlockwise, in units of 90 degrees. A clockwise quarter
turn adds 3 (mod 4), a left turn adds 1. Android's full-size decoder applies it (and `imir`) and ignores the Exif Orientation value,
but the system thumbnail does the opposite for a file that has an embedded `thmb` thumbnail: it follows the Exif value and
ignores `irot` (see "Measured" below). So the turn is `irot` and the Exif Orientation together.

Files are read by `Isobmff` (boxes: sizes checked against the container, 64-bit sizes, size 0, padding) and `IsobmffHeif`
(`meta` > `pitm`, `iinf`, `iref`, `iprp` > `ipco` and `ipma`, `iloc` v0 to v2 with offset, length and base sizes of 0, 4 or 8,
`idat`). The `meta` box (at most 8 MiB) is read whole; item data is never loaded. Anything not understood throws
`HeifUnsupported`, caught at the entry points, and the file is left alone ("fail safe").

**The family.** The primary item, its thumbnails (`thmb` references) and its auxiliary images (`auxl`: gain map, depth,
alpha), and their thumbnails. They all turn together, so a thumbnail never disagrees with its picture. Other images in the
file, and the tiles of a grid (`dimg`), do not turn. A family item must already turn like the primary (same angle, or both
without `irot`): the code never invents an angle for an item that disagrees.

**Case A, in place.** Every family item already has an `irot`, and no `irot` property is used by an item outside the family
(writers share equal properties, so the primary and its thumbnail usually share one). One byte of each such property
changes (the reserved bits are kept), thumbnails and auxiliary images first, the primary last, then the Exif Orientation.
Nothing moves. The protocol is the JPEG one: copy to the cache, patch the copy, check it, write the original, read it back,
put the old bytes back if it does not match.

The write itself is `PatchWrite` (the same code for JPEG and HEIC): the file must still have the size of the snapshot, every
patched range is read back whole and must hold the old bytes (a short read, or a file that ends early, refuses: it could
otherwise pass as an `irot` of angle 0), each patch is written inside its own try, and when one throws, writes short or the
sync fails, every patch already written (the failing one included) is undone, newest first. The engine then compares the file
to the snapshot after any result but DONE and puts back what is still different (`putBack`); if that fails too the message is
"Could not rotate, and the photo may be half turned. Open it and check it." There is no journal: if the process is killed
between two patches nothing can repair it (a patch is a few bytes, so the window is tiny). Any other I/O error or
OutOfMemoryError in the rotate path ends as "could not rotate", never a crash, and a second tap on Rotate while one is
running is ignored (`SingleFlight`), so a double tap is one turn.

**Case B, a rotated copy.** A family item has no `irot` yet, or its `irot` is shared with an item that must not turn. The
`meta` box is rebuilt: an `irot` for each new angle is added at the end of `ipco` (so every old property index keeps its
meaning), the family's `ipma` entries point at it (a new association is essential, as libheif writes it), and the `iloc`
offsets of items stored after `meta` move by the growth (base offset when the item has one, else each extent's offset; items
before `meta` and items in `idat` do not move). The rest of the file is copied byte for byte. The copy goes through the normal
copy path as `<stem>_rotated.heic`.

**Refused (then the HEIC copy offer above).** Any group (`grpl`) box (a group may tie a family item to pictures that would
not turn with it), any `tmap` item (an HDR tone-map
derived image) wherever it points, any item that derives from a family item (`dimg` into the family: `tmap`, `iden`, `iovl`; they would end
half turned and still pass the checks), a family item turned differently from the primary, a mirror (`imir`) on a family item, a crop (`clap`) after the turn, two `irot`
on one item, an item without properties, a property index above what the `ipma` can hold (127, or 32767 with the wide flag),
data in another file or by construction method 2, an item with data on both sides of `meta`, an Exif Orientation that is a
mirror, an Orientation value outside 1 to 8 next to a thumbnail (not measured), more than one Exif item, a cut or damaged box, an `iloc` with no length field or more extents than its box can hold, an `ipma` that lists one item
twice, an `infe` cut before its item id, a `moov` box (an image sequence: nothing is written and nothing is
offered). Bytes after the last box (some files end in data of their own) are tolerated and copied.

**The Exif item.** If it has an Orientation of 1, 3, 6 or 8, the value is set to the one that matches the new `irot` (angle
0 is 1, 1 is 8, 2 is 3, 3 is 6), the way phones write them, so a reader that looks only at Exif and one that looks only at
`irot` agree. Value 1 is set too: the system thumbnail of a file with a `thmb` item follows Exif alone, so leaving 1 would
leave the grid showing the photo unturned (this was found on the emulator, not guessed). A mirrored Orientation (2, 4, 5, 7)
refuses the file. With no Exif item, or an Exif item without an Orientation tag, there is nothing to set and the system follows `irot`
for the thumbnail too (measured, see "Measured" below), so `irot` alone turns the file, in place or in a rebuilt copy.
(The first version refused a file with a thumbnail and no Orientation to set, which sent it to the lossy re-encode; the
measurement showed the refusal was not needed.) A tag that holds a value outside 1 to 8 next to a thumbnail is not a
measured case and still refuses the file. An Orientation that **exists but cannot be read** (a LONG type, a count other than
1, an IFD past the item, a damaged header: `JpegOrientation.readTiff` says `Unreadable`, not `Absent`) is never taken for
"none": next to a thumbnail it refuses the file, since the grid thumbnail follows that value and an unreadable one cannot be
turned. A patched Exif Orientation must also read back through the phone's own Exif reader (ExifInterface) on the checked
copy before the original is written, as the JPEG path does.

**Checks before anything is published** (`HeifRotate.verify`, then the decoder):
the result reads; the items, their types and references are the same; every family item has the planned angle and its other
properties (`colr`, `clli`, essential flags, order) are the same as before, and no other item's properties changed; every item's bytes are identical (SHA-256 per item, the Exif item only at its orientation bytes);
nothing else in the file moved (in place: only the patched bytes differ; copy: the head and the tail are the original's, the
tail `shift` bytes later). Then the phone's own decoder must show the original turned the way asked: `DecodeProbe` is a 12 x
12 grid of brightness averages of a small decode; the probe of the new file must agree (mean difference at most 14 of 255)
with the original's probe turned by the same angle. A wrong turn differs by far more. A phone that cannot decode the original
cannot check, so nothing is written.

## The write into the original (JPEG and HEIC alike)

One path (`RotateEngine.commit`), after every check above has passed on a temp copy:

1. **A note first.** `RotateJournal` keeps the Uri, the checked file's length and every patch (offset, old bytes, new bytes)
   in `no_backup/rotate-journal/`, written to a temp file, synced and renamed, before the first byte of the photo changes.
   If the note cannot be kept, nothing is written.
2. **The write** (`PatchWrite`): the file must still be the checked length, every patch must read back its old bytes whole,
   each patch is written in its own try, and when one fails (or the sync does) every patch already written is undone,
   newest first. The JPEG's 2 Orientation bytes are one patch of this kind.
3. **Read back**: the original must now equal the checked copy. If anything is not as planned (the write broke, a read
   threw, even an out-of-memory), the engine looks at the patched ranges and puts back what landed; a put-back that fails
   says "Could not rotate, and the photo may be half turned. Open it and check it." and the viewer reloads the photo (the
   picture on screen would be stale). The note stays in that case.
4. **The note goes** when the write finished or was put back.

**A rotate the app was killed in.** Nothing runs when a process is killed, so the note is what is left: at the next Rotate
of that photo (any rotate of it, before it plans anything) `RotateEngine.repairInterrupted` reads the patched ranges.
Every range old: nothing started, the note goes. Every range new: the write had finished, it is **never undone**, the note
goes. A mix of old and new (the thumbnail's `irot` byte written, the picture's not yet) goes back to the old bytes, then the
rotate goes on from a whole file. Bytes that are neither are somebody else's change and are left alone; a note for a file of
another length is dropped. The simpler alternative, re-syncing a thumbnail whose angle differs from the picture's, was
rejected: a file can legitimately store its thumbnail pixels upright and the picture sideways, and the file alone cannot tell
that from a half-written turn. The repair happens at the next rotate of that photo, not at app start, because without media
management it would need the system's write dialog for a photo the user is not looking at; until then the file looks as it
did before the turn (the picture and the Exif value are still the old ones).

**Leaving the viewer mid-rotate.** The rotate runs on the app's own scope (`RotateFlight`, `MediaActions.SCOPE`), not the
viewer's: closing the viewer cancels only the wait for the result, the write is finished (or put back) and the flight
stays taken until then. Cancelling a caller is rethrown by `WriteAccess` instead of being turned into a failed write, and an
engine that is cancelled after bytes landed puts them back (`NonCancellable`) before letting go. (The viewer's in-memory
image cache for that photo is not cleared when the viewer is already gone; it is when the viewer is there.)

**The system's write dialog.** The write is tried first (`WriteAccess`, `direct`) and the dialog is raised only when the
system answers with a SecurityException, so the put-back after a failed write uses the grant the user gave a moment ago and
never raises a second dialog. Without media management the first rotate of a photo still asks once.

**The photo's date.** A turn in place changes the file's last-change time, which dates a photo that has no other date, and it
would jump to "today". After a turn in place such a photo keeps its date in Photos (`RotateRules.dateToKeep`,
`ReplaceRules.keepDate` and `DateOverrideStore`, as the editor's Replace does). Photos dated by the camera, the file name, a
date the user set or the day they were added are untouched by a write.

## The encoders (PNG, WebP, HEIC fallback, JPEG on request)

`RotateEncoders`: decode once with `ImageDecoder` (software, never down-sampled: a photo above half the decode budget
`DecodeBudget`, or above what HeifWriter can hold in the heap, gets no encoder and the dialog offers the JPEG copy; the rule
is `RotateRules.decodePlan`, a pure function with tests), turn,
encode per quality. PNG and WebP are decoded un-premultiplied and turned pixel by pixel when they are plain sRGB, so
see-through pixels keep their exact colours; other colour spaces go through Skia's matrix (no loss for opaque pixels).

- EXIF: read from the original with ExifInterface (`ExifCarry.READ`: date taken and offsets, camera, lens, exposure, GPS), written
  with `ExifCarry.plan` (Orientation 1, the new size). The copy keeps the original's file date only when the camera or the
  user set it (`fileDateMs`), never an estimate. A file with no EXIF gets none. JPEG, PNG and WebP are written with
  ExifInterface; HEIC through HeifWriter: the tags are written into a one-pixel JPEG and its APP1 block (`Exif\0\0` + TIFF, the
  form HeifWriter keeps; a bare TIFF block loses every tag) is passed to `addExifData`.
- JPEG on request (`ReencodeFormat.JPEG`): the photo is decoded with a sample size so that the long edge is at most 8192 and
  the pixels fit the heap (`RotateRules.jpegSampleSize`). A 50 MP photo that HeifWriter cannot hold can still be saved as a
  JPEG copy; the other formats still refuse a photo above the budget instead of shrinking it.
- HEIC: HeifWriter buffer input (I420, full-range BT.601), grid on, one handler thread. 8-bit sRGB only: a 10-bit or wide-gamut
  HEIC is converted to 8-bit sRGB by the fallback (the lossless turn above does not touch it). Odd sizes are not encoded.
- Quality: `SizeSearch` finds the highest quality at most 1.1x the source size, from a first try at 80, in at most 6 encodes,
  predicting each next quality from the sizes so far; a result between 0.9x and 1.1x stops it. Nothing above 1.3x is ever
  accepted. Lossless PNG and WebP encode once and must also be within 1.3x.
- The same decoder check applies to every encode (mean difference at most 24 of 255 for lossy, 14 for lossless).

## Where things are

`actions/Isobmff.kt`, `IsobmffHeif.kt`, `HeifRotate.kt` (lossless HEIC), `RotateRules.kt` (format decision table),
`SizeSearch.kt`, `DecodeProbe.kt`, `RotateText.kt`, `RotateEncoders.kt` (Android: decode, turn, encode, probe), `ExifPayload.kt`,
`Yuv420.kt`, `RotateEngine.kt` (the story and the `RotatePort` it needs); `MediaActions.Rotating` is the port on the phone.
`ui/viewer/RotateOffer.kt` is the dialog; `ViewerScreen` shows the outcome. Dependency: `androidx.heifwriter:heifwriter:1.2.0`
(Apache-2.0), the same line as the JPG to HEIC work.

## Measured

On the emulator (AVD stax_test, Android 15 / API 35, arm64, software codecs), debug build, with synthetic 640 x 400 test
pictures (an asymmetric "F" on a gradient; nothing of the owner's). HEIC fixtures: real HEVC data from macOS `sips`, boxes
written by the test builder.

**What Android's decoders do with `irot` and Exif** (grid and strip thumbnails come from `ContentResolver.loadThumbnail`,
the viewer from a full decode):

| File | Full-size decode (viewer) | System thumbnail (grid, strip) | MediaStore orientation |
|---|---|---|---|
| `irot` 1, no Exif, no thumbnail | turned | turned (by `irot`) | from `irot` |
| `irot` 0, Exif 6, no thumbnail | not turned | not turned (Exif ignored) | 90 (from Exif) |
| `irot` 3, Exif 6, no thumbnail | turned once | turned once | 90 |
| `irot` 3, Exif 1, with a `thmb` thumbnail | turned (by `irot`) | **not turned** | 0 (from Exif) |
| `irot` 0 / 1 / 2, Exif 1, with a thumbnail | | **not turned** (all three) | 0 |
| `irot` 0, Exif 6, with a thumbnail | | **turned right** (by Exif) | 90 |
| `irot` 0, Exif 3, with a thumbnail | | **upside down** (by Exif) | 180 |
| `irot` 3, Exif 6, with a thumbnail | | turned once (not twice) | 90 |
| `irot` 0 / 1 / 2 / 3, **no Exif item**, with a `thmb` thumbnail | | turned by `irot` (all four angles) | 0 / 270 / 180 / 90 (from `irot`) |
| `irot` 0 / 1 / 2 / 3, an **Exif item without an Orientation tag**, with a thumbnail | | turned by `irot` (all four angles, the same as the row above) | 0 / 270 / 180 / 90 |

So with an embedded thumbnail the grid follows the Exif Orientation when the file has one, and `irot` when it has none. The first version of this work left Exif at 1 and the rotated
copy of such a file was right in the viewer and wrong in the grid; the rule in "The Exif item" above is the fix.

**Rotations run from the viewer (before the Exif change above; the rows that say "re-encode" predate the HEIC copy dialog: a refusal now asks first):**

| Source | Result |
|---|---|
| HEIC, own `irot`, no thumbnail, 3,781 B | in place, still 3,781 B, "Rotated, still HEIC, same size", picture turned right, grid thumbnail turned |
| HEIC with thumbnail, no `irot`, 7,387 B | copy `_rotated.heic` 7,398 B (+11: one 9-byte `irot`, two 1-byte associations), "Saved a rotated copy as HEIC" |
| HEIC, `irot` shared with another picture, 7,269 B | copy 7,278 B (+9: the new `irot`, the associations only re-pointed) |
| HEIC, thumbnail sharing the `irot`, Exif 8, 7,398 B | in place, same size, Exif 8 became 1 (MediaStore orientation 270 to 0) |
| HEIC with a mirror (`imir`), 3,906 B | refused, HEIC re-encode could not stay within 1.3x of 3.9 KB: the dialog "Rotate as a JPEG copy?" with "Save as JPEG copy" and "Cancel", nothing written |
| PNG with transparency and EXIF, 640 x 400, 92,321 B | `_rotated.png`, 400 x 640, 4,677 B (the fixture was written without compression), 0 of 256,000 pixels differ from the source turned (alpha included), all 11,810 see-through pixels kept, EXIF kept (make, date taken, GPS, Orientation 1) |
| Lossy WebP with EXIF, 3,618 B | `_rotated.webp`, 400 x 640, 4,046 B (1.12x), EXIF kept |
| Lossless WebP (`cwebp -z 9`), 1,620 B | the encoder's lossless output passes 1.3x: the dialog offers the JPEG copy |

**Release build smoke** (`assembleRelease`, R8 and resource shrinking on, installed with `adb install -r`, after the Exif
change; the native codecs and HeifWriter run through the shrunk app). `adb logcat -b crash -d` showed nothing for the app.

| Source | Result |
|---|---|
| HEIC from macOS `sips`, 2400 x 1600, a grid of 20 tiles, 1,430,669 B | in place, still 1,430,669 B, 3 s, "Rotated, still HEIC, same size", viewer and grid show it turned (the one `irot` of the grid item changed, the 20 tiles did not) |
| HEIC with thumbnail, no `irot`, Exif 1 (7,387 B) | copy `_rotated.heic` 7,398 B with `irot` 3 and Exif **6**; the grid thumbnail is now turned too (before the fix it was not); MediaStore orientation 90 |
| the same 2400 x 1600 grid file with its `irot` renamed `imir` (a mirrored HEIC, refused by the lossless turn) | the HeifWriter re-encode: `_rotated.heic` 1,517,385 B (1.06x), 1600 x 2400, 3 s, "Saved a rotated copy as HEIC", shown turned |
| PNG with transparency, 92,107 B | `_rotated.png` 4,402 B, 400 x 640 |

**Release smoke of the review fixes** (`assembleRelease` at the commit "a thumbnail with no Exif Orientation tag turns by irot
alone", installed over the earlier build; synthetic pictures only). `adb logcat -b crash -d` showed nothing for the app.

| Source | Result |
|---|---|
| JPEG 640 x 400, Exif Orientation 1, 34,390 B | right: Exif 1 to 6, one byte differs, size unchanged, "Rotated"; left: 1 to 8, same |
| HEIC grid 2400 x 1600, 1,430,669 B | in place, size unchanged, orientation 0 to 90, "Rotated, still HEIC, same size" |
| HEIC, thumbnail, `irot` 0, **no Exif item**, 7,295 B | in place, size unchanged, "Rotated, still HEIC, same size", MediaStore orientation 90, the grid thumbnail turned right |
| HEIC, thumbnail, `irot` 1, Exif item **without an Orientation tag**, 7,398 B | left: in place, size unchanged, orientation 270 to 180, the grid thumbnail upside down as the angle says |
| the same file with its `irot` renamed to an unknown property (so no `irot` at all) | copy `_rotated.heic` 7,306 B (+11), "Saved a rotated copy as HEIC", orientation 90, the grid thumbnail of the copy turned and the original's not |
| the 2400 x 1600 grid with `irot` renamed `imir` | HeifWriter copy 1,488,623 B (1.04x), 1600 x 2400, "Saved a rotated copy as HEIC" |
| a 7000 x 5000 (35 MP) HEIC with `imir` | too big for the HEIC encoder: the dialog "Rotate as a JPEG copy?"; "Save as JPEG copy" gave `_rotated.jpg` 2500 x 3500 (decoded at sample size 2), 490,728 B, "Saved a rotated copy" (the code before the fix applied the no-down-sample limit to the JPEG copy too and would have refused; not re-run on the old build) |
| three Rotate taps in about one second on the 1.4 MB grid file | one turn (orientation 90, not 270) |
| PNG 640 x 400, 373,023 B | `_rotated.png` 400 x 640, 13,695 B |

**Release smoke of the second review round** (`assembleRelease` at dfdd1c4, installed with `adb install -r`, app data cleared,
media management **not** granted so the system's write dialog is in play; synthetic pictures: an "F" with coloured corner
blocks, HEICs made by macOS `sips`, boxes edited by renaming one property). `adb logcat -b crash -d` showed nothing for the app.

| Source | Result |
|---|---|
| JPEG 640 x 400, Exif Orientation 1 | first Rotate: one system dialog "Allow Photos to modify this photo?", Orientation 1 to 6, "Rotated". Second Rotate of the same photo in the same session: **no dialog** (the write is tried first and the grant is reused), 6 to 1 |
| HEIC from a JPEG with an Exif Orientation 1 (`sips`, 4,375 B, `irot` and an Exif item, no thumbnail) | in place, size unchanged, exactly two bytes differ (`irot` 0 to 3, Exif 1 to 6), "Rotated, still HEIC, same size", MediaStore orientation 90: ExifInterface read the patched copy, so the new platform check passed |
| the same file with its `irot` renamed (no `irot`: a rebuilt copy) | `_rotated.heic` 4,385 B (+10), orientation 90, "Saved a rotated copy as HEIC": the check passed on the rebuilt copy too |
| 2400 x 1600 HEIC grid with `irot` renamed `imir` (refused) | the dialog "Rotate as a new HEIC copy?" with the list of losses; nothing is made. **Cancel**: nothing created. **Save as HEIC copy**: `_rotated.heic` 85,464 B (0.97x), 1600 x 2400 |
| the same refused file named `.heif` and `.hif` | `mir_rotated.heif` and `mir_rotated.hif`, both `image/heif` (no `.heif.heic`) |
| 7000 x 5000 HEIC with `imir` | HEIC dialog, yes: too big for HeifWriter, the JPEG dialog says "about 3500 x 2500 pixels instead of 7000 x 5000", yes: `_rotated.jpg` 2500 x 3500, 356,486 B |
| the 7000 x 5000 HEIC (with `irot`), **BACK once** 0.5 s after tapping Rotate (viewer left, app still open) | the rotate carried on: the dialog came up on the grid, after Allow the file was turned (orientation 90), no crash; the next Rotate ran at once (the flight was free) |
| the same, **BACK twice** (app left) before the dialog | nothing was written, no crash |
| a second Rotate tap while that 35 MP file was still being checked | "Still rotating the last photo", one turn only |
| JPEG dated only by its file time (Dec 23), turned in place | MediaStore's date_modified became "now", the tile stayed in its Dec 23 group (it did not jump to Today) |
| JPEG, ACCESS_MEDIA_LOCATION revoked | a copy, "Saved a rotated copy. Location could not be copied: the app is not allowed to read it." (permission granted again after) |

The HeifWriter run had no EXIF in its source, so the Exif block going through `addExifData` was only checked by unit
tests (the APP1 form) and not on a phone: see the UNVERIFIED list.


## UNVERIFIED (only the owner's phone can tell)

Each line: what is assumed, then the check to run on the phone (use a copy of a photo, never the original).

1. **A real Samsung, Pixel or iPhone HEIC takes the lossless path.** No real camera HEIC was available to the second review round
   (none may be pulled from a phone), so **real Samsung, Pixel and iPhone files are still unmeasured**: every refusal rule
   below (any `grpl`, any `tmap`, a family item turned differently, a mirror, an unreadable Exif Orientation) was written from
   the specification and hand-built files, and each one now ends in the "Rotate as a new HEIC copy?" dialog. If a common camera
   file turns out to carry a `grpl` or `tmap` that a rotation could handle, every rotate of it becomes that dialog: loosen the
   rule with the file in hand. The unit tests use hand-built files and HEICs from macOS `sips`. The
   owner's camera files are untested: grid layout, a gain map or `tmap` item, shared properties, Exif orientation values.
   Check: rotate a camera HEIC; the snackbar must say "Rotated, still HEIC, same size" (or "Saved a rotated copy as HEIC"
   for a file that needs the rebuilt `meta`), the size must be the same or a few bytes more, the photo must show turned.
   If it asks "Rotate as a new HEIC copy?" instead, the file's layout was not understood (or hit a refusal rule).
2. **Which of case A or case B a camera file hits** is not known. Both are tested on fixtures. The same goes for the Exif
   Orientation: a camera file is assumed to carry an Exif item with an Orientation tag next to its thumbnail (Samsung and
   Apple files do, as far as is known). A file with a thumbnail and no tag is turned by `irot` alone (measured on the
   emulator's decoders, not on a camera file). Check: rotate a camera HEIC, go back to the grid: the thumbnail must be
   turned like the viewer; the Details sheet must still say HEIC at about the same size.
3. **Auxiliary images turn with the picture** (gain map, depth). The decoder is assumed to apply an `irot` on an `auxl` item
   the same way as on the primary. Check: rotate a HEIC with a gain map, view it in HDR; the gain must line up.
4. **The decoder probe tolerances** (mean difference 14 of 255 lossless, 24 lossy, 12 x 12 grid, 96 px decode) were set from
   synthetic patterns and the emulator. A real photo with a very flat or very noisy look could trip the check and give a false
   "could not be changed" (nothing is written then). Check: rotate five different photos, one dark, one night, one a
   screenshot; none may fail.
5. **EXIF through HeifWriter.** The re-encode passes the original's tags as an APP1 block to `addExifData`. Not run on any
   device with a source that has EXIF. Check: force the re-encode on a camera HEIC (a copy with its `irot` renamed `imir`
   does it), then read the copy's Details: date taken, place and camera must be there.
6. **Hardware HeifWriter size and quality** differ from the emulator's software encoder. The size search starts at quality 80,
   slope 0.05, window 0.9x to 1.1x, hard cap 1.3x; on a phone with a hardware HEVC encoder the size-for-quality curve is
   different. Check: force the re-encode (a HEIC with an `imir` mirror is one) and read the size in the info sheet: at most
   1.3x of the old size, mostly 0.9x to 1.1x. If it often falls back to the dialog, the start quality or the slope needs a
   change in `RotateEngine` (`HEIC_QUALITY`).
7. **10-bit and wide-gamut HEIC** (HDR video stills, Display P3) is converted to 8-bit sRGB by the re-encode only. The lossless
   turn keeps everything. Check: rotate a 10-bit HEIC; if the lossless path is refused the dialog asks first, and after a yes
   the colours must look the same in the viewer.
8. **The zoomed (tiled) viewer on a rotated HEIC**: `DetailLayer` uses `BitmapRegionDecoder` and the Exif orientation to place
   tiles. Whether `BitmapRegionDecoder` applies `irot` was not measured. A rotated HEIC has `irot` and Exif in step, as every
   phone file has, so it should behave like an untouched phone HEIC; if that is wrong the detail layer is wrong for those too.
   It could show a turned or mis-placed detail layer when zoomed far in. Check: rotate a HEIC, pinch to maximum zoom, compare with the fit view. If it is wrong the
   fix is in the viewer (`DetailLayer`), which this branch does not own.
9. **A PNG that was written by an optimising tool** (zopfli, pngcrush) is much smaller than what `Bitmap.compress` makes, so the
   rotated copy can pass 1.3x and the dialog offers a JPEG copy instead. Check: rotate such a PNG. A deflate level 9 writer
   of our own would close the gap; not built.
   The same holds for a lossless WebP written by `cwebp -z 9` (the 1.6 KB test file was rejected as too big: Skia's lossless
   encoder is less thorough), so the dialog offers the JPEG copy.

10. **The viewer refreshes** the rotated photo from the cache after an in-place rotate, and the copy shows up in the grid.
   The grid thumbnail of an in-place HEIC rotation is regenerated by the system; how fast depends on the phone's media
   provider. Check: rotate, go back to the grid, watch the thumbnail turn.
11. **The editor** (`edit/Saver.kt`, `SaveRules.kt`) was not changed: a rotate done inside the editor of a PNG, WebP or HEIC is
    still saved as a JPEG copy with the existing note "The copy is saved as JPEG." (`SaveRules.OUTPUT_MIME`).
    Routing a pure rotate in the editor to this engine is a follow-up for the owner to decide.
12. **Samsung and other camera files with an HDR tone-map (`tmap`) or a group (`grpl`)** are now refused by the lossless turn
    (rotating only the base image would leave the derived HDR image half turned, and the checks would still pass) and ask for
    the HEIC copy, which drops the gain information. Not measured on a real file: the fixtures are hand-built. Check: rotate
    an HDR camera HEIC; if the dialog "Rotate as a new HEIC copy?" comes, this refusal is what ran.
    Whether the refusal is too wide (a `tmap` that does not depend on the family) needs a real file to decide.
13. **An auxiliary image without its own `irot`**, next to a primary that has one (or the other way round), is refused now
    instead of being given an angle. Real writers are assumed to give every family item the same `irot`; the unit tests only
    cover the refusal. Check: rotate a HEIC with a gain map; if the HEIC copy dialog comes, this is why.
14. **The JPEG copy of a photo above the HeifWriter budget** (50 MP and more) is decoded with a sample size, so the copy has
    fewer pixels than the original (long edge at most 8192, heap budget). This is deliberate (a JPEG copy of something is better
    than "could not rotate") and measured on a 35 MP fixture on the emulator only. The real budget (`DecodeBudget`) depends on
    the phone's heap.
15. **Process death between two patches of an in-place write** leaves the file half turned: the rollback is in memory, there is
    no journal. The patches are 1 to 3 bytes each. Nothing was done about it; it would need a journal file next to the photo.
16. **An Exif item that cannot be read, or an Orientation value outside 1 to 8**, next to a thumbnail. A damaged or cut Exif
    item is treated like "no Orientation tag" (the file turns by `irot`; what the grid thumbnail does with a damaged Exif block
    was not measured), a value of 0 or 9 and above is refused. Check: only a real broken file can tell; both are rare.
17. **ExifInterface on a real phone's HEIC.** A patched Exif Orientation must read back through the platform's Exif reader on
    the checked copy before the original is written. That passed on the emulator for `sips` files (in place and rebuilt). A
    phone whose ExifInterface cannot read an Exif item of its own camera files would fail this check on every such file: the
    rotate would stop with "Could not rotate" and write nothing (safe, but no rotation). Check: rotate a camera HEIC that has
    an Exif Orientation; it must say "Rotated, still HEIC, same size".
18. **The journal repair after a real kill.** A rotate the app was killed in is repaired at the next Rotate of that photo.
    Tested with a put-back that cannot write (the file stays half turned and the note stays) and then a second run of the
    engine; no real process kill was done on a device. Until the next Rotate the file keeps its old picture and Exif value but
    one thumbnail's `irot` may already be new (the grid and the viewer look unchanged).
19. **One dialog only.** The write is tried before the system dialog, so a grant the user gave a moment ago is reused (measured:
    a second rotate of the same photo asks nothing; the grant did not survive a force-stop). That the put-back after a failed
    write reuses it was not exercised on a device, because a write cannot be made to fail there. With media management no
    dialog is ever asked.
20. **A copy of a photo on an SD card** is saved on that card (same volume, MediaStore's `VOLUME_NAME`), falling back to the
    phone's storage. The emulator has no card: untested.
21. **Leaving the viewer mid-rotate.** The rotate carries on in the app's scope, so the write dialog may come up over the grid
    for a photo the user just left (measured), and no snackbar says "Rotated" because the viewer that would show it is gone.
    The grid's in-memory image of that photo may stay stale until it is evicted. If the whole app is left before the dialog,
    the dialog cannot be raised and nothing is written (measured).
22. **The kept date** is stored right after a turn in place. If the app is killed between the write and that store, the photo
    jumps to "today" once. The user can set its date again in the date editor.
23. **The wording of the HEIC copy dialog** is long (a list of what the copy loses). Its layout and words are the owner's call.
