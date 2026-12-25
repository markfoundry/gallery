# Cut out subject

Written 25 Dec 2026 (branch `feat/cutout`). The viewer's More menu has **Cut out subject** for still photos. It lifts the main subject out of its background on the phone, shows it on see-through, white, black or an accent colour, and then shares it as a transparent PNG, saves a new PNG copy, or copies it. The original is never changed.

Nothing here uses the network. The model is 4.5 MB and ships inside the app.

## What the person sees

- Where: viewer > More > **Cut out subject**. Shown for JPEG, PNG, WebP, HEIC, HEIF, AVIF (Android 12+) and BMP photos. Not shown for videos, GIFs, vectors, icons, RAW files, formats the phone cannot decode, or items in the Trash (`CutoutSupport.canCutOut`). An animated WebP, AVIF or HEIF is refused on opening ("Animated pictures can't be cut out").
- A full-screen tool over the viewer, always dark like the editor (the dark scheme of the user's accent, or the Dot dark scheme).
- While it works: the photo, dimmed, with the loader of the current look (the Dot loader under Dot) and "Finding the subject".
- Then the subject settles in over a checkerboard (`Checkerboard`), with these controls:
  - **Background:** see-through, white, black, or the accent colour. Preview only; the files are always see-through (a line under the choices says so).
  - **Sticker:** a white border around the subject (`Sticker`), the canvas grows by the border so it is not cut off.
  - **Soften edge:** a 0 to 100% slider, a box blur of the alpha (`Matte.feather`), up to 0.6% of the long side.
  - **Share** (PNG through the system share sheet), **Save** (a new PNG in `Pictures/Cutouts/`, else `Pictures/`, dated like the original when the original has a real date), **Copy** (the PNG as a clipboard image).
- No subject found, a photo too large for the phone's memory, an unreadable photo, an animated picture and a model that cannot start each have their own empty state (`CutoutText`).
- Back or the close button leaves; work in progress is cancelled and its half-written file removed.

Not done: long-press on the subject in the viewer. The viewer's pager already uses long-press (Motion Photo hold), double-tap, pinch and vertical drags, and a hit test on the subject would need the matte before the tool is open. The menu entry is the one entry point.

## How it works

All pure Kotlin except the four Android classes noted below, unit tested on the JVM.

1. **Decode** the photo for the screen: `ImageDecoder`, software bitmap, sRGB, at most 1600 px along the long side (`CutoutDecoder`, `CutoutSizing.PREVIEW_MAX_SIDE`). EXIF rotation is applied by the decoder.
2. **Model input** (`BoxDownsampler`, `ModelInput`), the way rembg feeds U-2-Net small: area-average to 320 x 320, RGB, divide by the largest value in the picture, subtract the mean (0.485, 0.456, 0.406), divide by the std (0.229, 0.224, 0.225), planar NCHW. The photo is read a band of rows at a time, so no full-size array is ever made.
3. **Model** (`OrtMatteModel`): ONNX Runtime CPU, 2 to 4 threads, only the first output (the fused answer, `d0`) is requested.
4. **Matte** (`Matte`): min-max normalise to 0..1; the 320 x 320 matte is kept. Any size of alpha is one bilinear resize away (half-pixel centres, edges clamped), so the full-size alpha only exists while a file is written.
5. **Verdict** (`CutoutVerdict`): "no subject" when the model's strongest answer is below 0.1 or the subject covers under 0.5% of the picture.
6. **Preview** (`CutoutRender`): alpha at the preview size, soften edge, optional sticker border; drawn into a bitmap off the main thread. A slider drag redraws after a 40 ms pause; redraws run one at a time on a single background thread, and a newer value stops an older one at its next row (the resize, the blur and the distance transform look for cancellation in their loops and before the bitmap is made), so a drag never leaves two sets of working arrays alive. The first picture is not drawn twice.
7. **Files** (`CutoutExport`, `CutoutRender`, `PngWriter`): the photo is decoded again at the size the file needs (at most 12 MP, `CutoutSizing.MAX_OUTPUT_PIXELS`; a sticker at most 2048 px along the long side before its border), the alpha is built at that size, and the PNG is streamed row by row (8-bit RGBA, straight alpha, Up filter, sRGB chunk). Fully transparent pixels are written as (0, 0, 0, 0), not with the photo's colour (see "What the file holds"). Android's PNG encoder is not used: it needs a premultiplied bitmap of the whole picture, and the JVM tests cannot run it.

Memory is bounded: the preview bitmaps are about 8 MB each; a 12 MP export holds one decoded bitmap (48 MB, native), one alpha (12 MB) and, only when Soften edge is above 0, the blur's two working copies (up to 24 MB more; at 0 the alpha is used as it is).

## What the file holds (privacy)

A PNG keeps a colour for every pixel, also under a transparent one, and a viewer or `magick x.png -alpha off` shows those colours. So the background that was cut away must not be in the file:

- A pixel whose alpha is under `Compositing.MIN_ALPHA` (4 of 255) is written as (0, 0, 0, 0): colour and alpha. The model leaves a faint haze (alpha 1 to 3) over the background, which would otherwise carry the old colours across the whole frame.
- `Compositing.withMatte` and `Compositing.over` (so the preview, Share, Save, Copy and Sticker, which all go through `CutoutRender.readRow`) return 0 for such a pixel, and `PngWriter` writes (0, 0, 0, 0) for any alpha-0 pixel it is given, so no path can put a colour under alpha 0.
- A pixel with alpha of 4 or more keeps its colour: that is the subject and its soft edge. Where the model gives the background a weak but not tiny alpha (4 and up), that area keeps its colour too and shows if the alpha channel is dropped. Raising `MIN_ALPHA` hides more, and cuts the soft edge harder.
- Tests: `CutoutRenderTest` scans every pixel of an exported PNG (all four combinations of soften edge and Sticker, haze in the matte, a photo with transparency of its own): alpha 0 is (0, 0, 0, 0) and no alpha from 1 to 3 exists. `PngWriterTest` reads a file with the JDK's own `ImageIO` as an independent check.

A saved cut-out (Save) is a separate, ordinary file in `Pictures/Cutouts/`: any app with photo access can see it, and it stays there when the original later goes to the Vault. Moving a photo to the Vault removes only the temporary share copies of its cut-outs (`cache/share`), not a saved cut-out.

## The model

| | |
|---|---|
| Model | U-2-Net small (`u2netp`), 4.5 MB |
| File | `app/src/main/assets/models/cutout_u2netp.onnx` (the owner's copy of rembg's `u2netp.onnx`), 4,574,861 bytes |
| SHA-256 | `309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8` (`CutoutModelFile`, checked on every load and by `CutoutModelFileTest`) |
| Licence | Apache-2.0, U-2-Net by Xuebin Qin and the authors (https://github.com/xuebinqin/U-2-Net). The LICENSE file there (fetched 25 Dec 2026) is the standard Apache 2.0 text; `licenses/Apache-2.0.txt` has the same terms without the unfilled appendix |
| Hosting | rembg's release assets (https://github.com/danielgatis/rembg), credited in `NOTICE`. The exact download URL was not recorded: the owner supplied the file and it is pinned by its checksum |
| Input | `input.1`, 1 x 3 x 320 x 320 float32 |
| Outputs | `1959` to `1965` (seven, side outputs and the fused one); the first is used |

The file sits in the same folder as People's two models. Its size and checksum are pinned in `ModelFiles` (`CUTOUT_BYTES`, `CUTOUT_SHA256`, tested in `ModelIoTest`) but it is not one of `ModelFiles.pins()`, so People's status checks are unchanged (section 10 of `models.md`). It is stored uncompressed (`noCompress onnx`). Only the model's bytes are read at run time; the session is opened for one cut-out and closed again.

## What is stored on the phone

Only temporary files in `cache/share/<photo id>-<stamp>/<photo>_cutout.png` (already on the Privacy page under `share`, wording extended). A new export removes anything in that folder over a day old, like a normal share (`CutoutExport.cleanOldShares`, the same rule as `SharePreparer.cleanOld`, written out here so the shared `SharePrep.kt` stays as it was). Moving the photo to the Vault removes its cut-out copies at once (`LibraryLeftovers`, which now also removes folders named for the photo). A saved copy is an ordinary library file; it is not tracked by the app.

## Known weak cases (U-2-Net small, not yet seen on real photos)

The model is small (4.5 MB against 176 MB for the full U-2-Net). Expect:

- **Hair, fur, wires, fine fences and glass:** thin or translucent structures come out as a solid or missing blob. The matte is a 320 x 320 answer stretched to the photo, so edges are soft by construction, not detailed.
- **Colour fringe:** the edge keeps some colour of the old background (seen on the emulator's graphic samples as a thin green line around a dark shape). "Soften edge" hides some of it. Colour decontamination or an alpha-matting pass would fix it.
- **Busy or similar-coloured backgrounds:** a subject that looks like what is behind it is cut short or joined to it.
- **Several subjects:** the model picks the most salient one or merges close ones; there is no way to choose.
- **Subjects cut by the frame, tiny subjects, shadows and reflections:** a shadow or reflection under the subject is often kept as part of it.
- **Flat graphics and screenshots:** treated as one object.

If real photos show these too often, the way forward is the larger model as an optional install, like Smart search's files (the user adds the file; nothing is downloaded by the app). Candidates, all for the owner to approve and none downloaded: U-2-Net full (176 MB, Apache-2.0), IS-Net general use (about 170 MB, Apache-2.0), `silueta` (43 MB, a compressed U-2-Net; licence not checked). The code would only need another file name, input size and pin: `CutoutEngine`, `Matte` and the screen do not depend on the model.

## UNVERIFIED until the owner's phone runs real photos

- Preprocessing is rembg's recipe written from memory of `rembg/sessions/u2net.py` (resize 320, divide by the maximum, mean and std, RGB). Check: run rembg on one photo and compare its matte with the app's.
- Which output is the best: the first one declared by the file is used. The emulator log prints the output names (`1959` to `1965`).
- `CutoutVerdict` thresholds (0.1 peak, 0.5% coverage) are guesses. Check: ten photos without a clear subject (a wall, a sky, a pile of leaves) should say "No subject found"; ten with one should not.
- The 0.6% soften-edge maximum and the 2.5% sticker border width are taste, not measured.
- Time and memory on the S24. Measured so far, on the arm64 emulator (a Mac, DEBUG build, 512 x 512 sample, not a phone): decode 48 ms, model open 213 ms, find subject 1,276 ms (`CutoutRunner` log lines). Not yet measured: a 12 MP photo, Save at full size.
- **Release build smoke** (R8 and ONNX Runtime): not run. `assembleRelease` builds (exit 0) but the release APK was never exercised by a person with the emulator lock. Check: install `app-release.apk`, run Cut out subject on a photo, Save, Share, Copy, then `adb logcat -b crash -d` must show nothing for the app.
- **Looks, font size and rotation:** the screen was seen on the emulator in the app's default look at normal font size, portrait (the tool screen itself is always dark). Not seen: the Dot look (light and dark), another look in light, font scale 1.5, landscape. Code checks only: `DotKitGuardTest` (kit components only, none of the plain Material ones it forbids) and `DpLiteralLintTest` (no raw dp literals added).
- **Slider drag on a device** (review round, 25 Dec): redraws now run one at a time and stop when replaced, and the new line under the background choices makes the controls taller (they scroll when short of height). Unit tests cover the cancellation points, not the feel, the memory peak per redraw on the S24, or how the controls look in landscape and at font scale 1.5. Check: drag Soften edge back and forth with Sticker on, watch memory (`adb shell dumpsys meminfo`) and that the picture follows the thumb.
- **Faint haze at alpha 4 and up:** only alpha under 4 is blanked. A model that gives the background a weak alpha of, say, 10 would keep that area's colour. Check: run the photos you care about and drop the alpha (`magick out.png -alpha off x.png`); if a ghost of the background shows, raise `Compositing.MIN_ALPHA` (it hardens the soft edge a little).
- **A 12 MP photo end to end** (time of Save, memory): the size caps are unit tested; the full-size path was not timed on a device.
- The emulator's sample photos are app-icon graphics, so how well it cuts natural photos (people, pets, products) has not been seen.
- Clipboard: pasting the copied PNG into Messages, Gmail and a notes app. The emulator shows Android's own clipboard confirmation with the image.

## Tests

`app/src/test/kotlin/com/markfoundry/gallery/ml/cutout/`: sizing caps, the box downsampler (area average, up and down, bands), rembg input, matte (min-max, bilinear, feather, radius, coverage), compositing and the checkerboard, sticker outline (distance transform), the PNG writer (read back with a small CRC-checking reader in `PngReader`: alpha and colours survive, several IDAT chunks, one pixel and one row), the engine on a fake model (size, coverage, cancel, stages, wrong-size answer), the renderer (colour kept under transparency, sticker border, soften edge, PNG round trip), eligibility and file names, failure kinds, the model pin. Also `ui/viewer/cutout/` (texts, share folder clean-up) and `LibraryLeftoversTest` (cut-out folders go with the photo).

Run on the emulator (debug build): More menu entry, working then ready state, the four backgrounds, Sticker, Soften edge, Save (a 538 x 538 sticker PNG appeared in the grid), Copy (Android's clipboard preview showed the image), Share (the system chooser opened and a second action reused the cached file). The release build was not run: see UNVERIFIED. ONNX Runtime has its keep rule (`-keep class ai.onnxruntime.** { *; }` in `proguard-rules.pro`), the same one People's models rely on.
