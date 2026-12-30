# Formats

What the app lists, shows, plays and saves, per file format and Android version (API 30 to 37), and what it does
when Android cannot decode a file. Owner request of 25 Dec 2026 ("all major extensions"), branch `feat/formats`.

One table drives every answer: `domain/FormatSupport.kt` (name, MIME types, extensions, the first API that decodes
it, animation, encode and EXIF-write support). The viewer, the info sheet, the grid badge, the editor's save rules
and the picker read it; `FormatSupportTest` pins it.

## Where files come from

- **Photos tab and every library list** read the same two queries, run side by side (`data/MediaQuery.both`):
  MediaStore rows typed as image or video (`media_type IN (1, 3)`, main's query unchanged), and untyped rows
  (`media_type = 0`) whose MIME type is `image/*` or `video/*`, outside dot folders and dot files. One query with
  both halves was several times slower in MediaStore. When a whole read finds no untyped row (stock Android shows an
  app none but its own), the untyped query is skipped for a minute (`UntypedGate`), so a reload costs what it did on
  main; a new untyped file appears within that minute or at the next start (docs/PERFORMANCE.md). Audio,
  documents and APKs are never listed (checked on the emulator with a PDF, a text file, an APK and an MP3 in
  `Pictures`). An untyped row is classed photo or video by its MIME
  type, then by its extension (`MediaQuery.kind`). `.nomedia` folders (and their sub-folders) stay hidden for
  untyped rows too (`HiddenFolders`); MediaStore already hides typed ones. The library index (schema 2) stores the
  untyped and hidden flags, so a start from the saved index shows the same set.
- On the emulator (API 35) an app holding only the photo and video permissions saw no other rows at all: a
  `media_type NOT IN (1, 3)` query returned 0 rows although the volume held an MP3, a PDF, a text file, an APK, a
  JPEG under `.nomedia` and one in a dot folder. MediaStore typed every image and video fixture (JPEG XL, AVIF, HEIC,
  DNG, TIFF, ICO and BMP included; MOV and 3GP as `video/mp4`). The untyped half
  matters on phones whose MediaStore leaves a new format untyped and on Android versions that relax that rule; where
  there are none it costs one small query a minute.
- **Utilities > Audio** lists `MediaStore.Audio` (music, recordings, voice notes), newest first, after
  `READ_MEDIA_AUDIO` is granted (asked for the first time Audio is opened).
- **Open with** (ACTION_VIEW of `image/*`, `video/*`, `audio/*`, `application/ogg`; `content:` and `file:`) and
  **share-in** (SEND, SEND_MULTIPLE of photos and videos) open what was handed over; **GET_CONTENT and PICK** make
  the app a photo and video picker.

## Photos

"Android" is what the platform decoder (ImageDecoder / BitmapFactory, used through Coil) supports per its
documentation; the app adds no codec. "Emulator 35" is what was seen on the API 35 emulator on 25 Dec 2026, with
files made on the host (JVM, cwebp, img2webp, ffmpeg) or damaged on purpose; there was no real HEIC, AVIF, DNG or
JPEG XL file to try. Where a photo cannot be decoded, the grid shows the tonal placeholder and the viewer says
"<format> can't be shown on this phone" with **Open with another app** and **Share**; a file whose header does not
match says "This <format> file looks damaged or incomplete" with the same buttons. Any decoder exception, Error or
OutOfMemoryError ends in one of those states (`data/SafeDecode.kt`), never a crash.

| Format | Android 30 to 37 | Emulator 35 | Edit: save back |
|---|---|---|---|
| JPEG (`jpg jpeg jpe jfif`) | decodes; tiled zoom | shown | yes |
| PNG | decodes; tiled zoom; APNG shows its first frame | shown; a truncated PNG shows the part that is there | yes |
| WebP still, lossless | decodes; tiled zoom | shown | yes |
| WebP animated | plays | plays | copy only |
| GIF | plays in the viewer; GIF badge on the grid tile | plays (library viewer and Open with); badge shown | copy only |
| BMP, ICO | decode | shown | copy only |
| HEIC / HEIF | decode; tiled zoom; sequences show their first frame | damaged file: damaged state | copy only |
| HEIC 10-bit | decodes from 33; 30 to 32 depend on the phone | not tried | copy only |
| AVIF | decodes from 31; "can't be shown" state on 30 | damaged file: damaged state | copy only |
| DNG | Skia's RAW decode (the embedded preview) | damaged file: damaged state | copy only |
| CR2, CR3, NEF, NRW, ARW, RW2, ORF, PEF, SRW, RAF | the phone's RAW codec, else the can't-show state | not tried | copy only |
| TIFF | no decoder: placeholder and can't-show state | as Android | no |
| JPEG XL | no decoder on 30 to 37: placeholder and can't-show state | as Android (MediaStore types it `image/jxl`) | no |
| SVG, PSD | no decoder: placeholder and can't-show state | not tried | no |
| Ultra HDR (JPEG + gain map) | shown as its SDR JPEG (the window is not switched to HDR) | not tried | yes; what happens to the gain map is not checked |
| Motion Photo (JPEG / HEIC + MP4) | the existing Motion Photo playback | not tried here | as its still |
| Empty, truncated or junk JPEG, WebP, GIF, HEIC, AVIF, DNG | damaged state | damaged state, no crash | |

Rotation and mirroring: JPEG EXIF orientation is applied by the decoder and the editor as before; HEIC `irot` /
`imir` are applied by Android's HEIF decoder (per docs; not tried). "Copy only" means the editor cannot write that
format back: it offers a copy as JPEG, PNG or WebP (`FormatSupport.canSaveBack`, `copyTargets`; the Save flow itself
belongs to the editor's save work). EXIF can be written to JPEG, PNG and WebP only (androidx.exifinterface 1.4.2
supports no other format for saving, read from the jar). The viewer's Rotate button keeps each format (HEIC by its `irot`
property, PNG and WebP as a same-format copy) and makes a JPEG only when asked: see `docs/ROTATE.md`.

The info sheet's format line is the real format, not the MIME type: `HEIC`, `GIF (animated)`, `MP4 3:42`. When the
header and the listed type disagree it says so, for example `PNG (listed as JPEG)` for a PNG named `.jpg` (seen on
the emulator; `ui/viewer/FileFormatLine.kt`, the header is read once, 64 KB, by `domain/FormatSniffer.kt`).

## Videos

media3 ExoPlayer plays them: the container needs a media3 extractor and the stream a decoder on the phone. When the
phone has no decoder for the video track, or playback fails, the page says "This video can't be played here" with
**Open with...** and **Share**, never a spinner that does not end (`ui/viewer/VideoTracks.kt` checks the tracks as
soon as they are known). Grid thumbnails are Android's own; where it makes none the tile shows the placeholder.

| Container (codec of the test file) | Android 30 to 37 | Emulator 35 |
|---|---|---|
| MP4, M4V (H.264 + AAC) | plays | plays to the end |
| MOV (H.264) | plays | plays (MediaStore types it `video/mp4`) |
| 3GP (H.264 baseline) | plays | plays (typed `video/mp4`) |
| MKV, WebM (VP9 + Opus) | plays where the phone decodes VP9 (most do) | sound and progress run, the picture stays black (it used the emulator's `c2.goldfish.vp9.decoder`; cause not established, no other player tried) |
| MPEG-TS (H.264) | plays | plays; no grid thumbnail |
| AVI (MPEG-4 Part 2 + MP3) | plays where the phone has an MPEG-4 decoder | plays; no grid thumbnail |
| HEVC 8-bit (MP4) | plays where the phone decodes HEVC | plays |
| HEVC 10-bit (MP4) | phones with a Main10 decoder | the decoder fails: "can't be played here" state; no grid thumbnail |
| AV1 (MP4) | plays (Android's software AV1 decoder from 29) | plays |
| FLV, MPEG-PS | where media3 extracts it and the phone decodes the codec | not tried |
| WMV / ASF | no media3 extractor: can't-play state | not tried |
| Junk MP4, MKV | can't-play state | can't-play state, no crash |

## Audio

Never in the Photos grid (an MP3 in `Pictures` stays out of it on the emulator). Utilities > Audio lists every file
MediaStore types as audio and plays it in the app's audio player (media3): play and pause, seek, back and forward
10 s, speed 0.5x to 2x, loop; it stops when the screen closes and pauses when the app goes to the background. Info
shows format, length, bit rate, size, artist and album when known, the file name and its folder. "Open with" of one
audio file opens the same player. Audio access is asked for the first time Audio is opened (Android 13 and later:
READ_MEDIA_AUDIO; before 13 the storage permission the library already holds covers audio, so there is no prompt).

| Format | Android 30 to 37 | Emulator 35 |
|---|---|---|
| MP3, M4A, AAC, FLAC, WAV, Ogg, Opus | plays | all listed with length, size and format; MP3 played in Audio, FLAC through Open with |
| AMR | plays | not tried |
| MIDI, WMA | no: "This audio can't be played here" with Open with another app | not tried |

Emulator 35, the permission: the system prompt appears on first open of Audio, "Don't allow" shows the "Allow
audio" page, its button asks again, and allowing lists the files.

## Open with, share-in and the picker

- Whatever another app opens with the app, a library photo or video too, opens in a standalone viewer that swipes only
  through what was handed over, with Share and Open with another app; one audio file opens the audio player. The screen has
  no task affinity and `documentLaunchMode="always"` (manifest): every start, from the sender's task or a new one (`am start`, a
  notification), is a task of its own, never on top of the app's own task and never on top of an earlier photo's task. Back
  closes it and shows the sender again; `autoRemoveFromRecents` keeps a finished one out of the recent-apps list. While a
  viewer is open it is its own card in recent apps, beside the sender's.
  It never hands the photo to the main screen by itself (until 28 Dec 2026 a library photo did, and that pulled the app's own
  task to the front: audit core-8).
  Seen on an emulator (Android 15, 28 Dec 2026): with the affinity alone, a second `am start` after Home was put on top of the first
  photo's task (two activities in one task) and Back showed the first photo; the finished tasks of earlier runs stayed in recent
  apps with no activity in them. With the two attributes the second photo had a task of its own, Back went to the launcher, no
  card was left, and from the Files app (chooser, Just once) Back returned to Files.
- **Open in <app>.** A photo or video that is also in the library gets this button at the bottom of the standalone viewer, which
  hands it to the app's own viewer (Delete, Edit, Favourite, Info, swiping through the library, in the order of the Photos grid).
  Only for a MediaStore Uri (`content://media/...` or the media documents provider's `image:42`) whose id the library's own
  query returns (not in the Trash, not an untyped file in a hidden folder), with full photo access, and never for a photo of a
  folder marked private; any other Uri (another app's file, the photo picker, the Vault's own files, audio) has no button.
  The user presses it, so the app's own task coming to the front is wanted; the screen then finishes, so Back from the library's
  viewer does not land on it. The extra on the main screen's intent (`AppLaunch.EXTRA_VIEWER_ID`) is checked again there
  (full access, the item is in the library, its folder is not private) because any app can send it.
- The MIME type is the intent's when it is exact, else the provider's, else the file name's, else the file header's.
- The app reads only what the sender granted; it never asks for a persistable grant. A Uri that cannot be read
  shows "This file is no longer available" with Close, without Share and Open with another app. The same page shows for a MediaStore
  row that points into the app's own folders (found only when the screen reads it). A Uri the guard below drops before that
  (a `file:` Uri outside shared storage, the app's own file provider) is not shown at all: with nothing left the screen says
  "Nothing to open".
- The screen is exported and runs with the app's own rights, so it drops what must not be opened or handed on before anything is
  shown (`OwnFiles`, built once off the main thread): a `file:` Uri anywhere but shared storage (`/storage/...`, `/sdcard/...`, and
  the path as the file system resolves it must be there too: `..` resolved, links followed, a link that leads nowhere refused, so
  `/proc/self/fd/3`, the app's private folders under `/data` and a link from shared storage into them all fail), a `content:` Uri of
  the app's own file provider, and a MediaStore row whose file lies in the app's private folders. Whatever grant came with it: Share
  and Open with would pass such a Uri on with a read grant of their own. Case is ignored (shared storage is case-insensitive). A
  `file:` path is checked, then opened by its path: an app cannot make a link in shared storage (a FUSE mount, Android 11 and newer), which is what keeps the gap
  between the two closed. The app's folders under `Android/data` and `Android/obb` are not in the list (the app never uses them).
- GET_CONTENT and PICK list the library items the request accepts (its type and EXTRA_MIME_TYPES; one or several
  with EXTRA_ALLOW_MULTIPLE) and answer with their Uris and a one-time read grant only.
- "Open with another app" from inside the app leaves the app's own entries out of the chooser.

Emulator 35 (before 28 Dec 2026; a library photo then opened in the library viewer, see above): with no library access and a read
grant, a GIF opened in the standalone viewer and played; without a grant the page said "This file is no longer
available"; a SEND of one PNG opened the standalone viewer; `am start -a VIEW -t image/heic` offered the app in the
system chooser, and the same damaged HEIC opened in the standalone viewer showed the damaged state; GET_CONTENT with
`image/*` and EXTRA_ALLOW_MULTIPLE listed photos only, two were selected and Done closed it. That a caller receives
the Uris and can read them was not checked (no client app on the emulator).

## Only a real phone can confirm

HEIC and AVIF from a camera (with 10-bit, rotation and mirroring), Ultra HDR, the phone's RAW codec, DNG, JPEG XL,
VP9 pictures (MKV, WebM), HEVC 10-bit and AV1 on hardware decoders, AMR, and how the phone's MediaStore types new
formats (whether any untyped image or video rows appear at all).
