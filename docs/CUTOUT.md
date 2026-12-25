# Cut out subject

Written 25 Dec 2026 (branch `feat/cutout`). The viewer's More menu has **Cut out subject** for still photos. It lifts the main subject out of its background on the phone, shows it on see-through, white, black or an accent colour, and then shares it as a transparent PNG, saves a new PNG copy, or copies it. The original is never changed.

The model is a 4.6 MB file that is **downloaded on request, not shipped in the app** (owner decision 25 Dec 2026, section "The model" below). Nothing else here uses the network; once the file is on the phone the cut-out runs offline.

## What the person sees

- Where: viewer > More > **Cut out subject**. Shown for JPEG, PNG, WebP, HEIC, HEIF, AVIF (Android 12+) and BMP photos. Not shown for videos, GIFs, vectors, icons, RAW files, formats the phone cannot decode, or items in the Trash (`CutoutSupport.canCutOut`). An animated WebP, AVIF or HEIF is refused on opening ("Animated pictures can't be cut out").
- A full-screen tool over the viewer, always dark like the editor (the dark scheme of the user's accent, or the Dot dark scheme).
- **Without the model file** (a fresh install, or after Delete under Settings > Privacy > Downloaded models) the menu entry is still there. Opening it asks for the file: the consent sheet of the other models (the file, its exact size, `github.com` and its release servers, what is sent, what is checked, Download or Not now), or the download at once when Allow model downloads is on. The stage then shows "Cut out needs a model" with its size, and the download's state in the words of the Settings rows: Downloading with a bar and Cancel; "Waiting for Wi-Fi" with "Download now on mobile data" (downloads use Wi-Fi unless mobile data is allowed, and wait while the battery is low); "Waiting for a connection"; and for a failure the plain reason (no connection, no space, the server busy or no longer having the file, a file that did not match its fingerprint) with Try again. On this panel Try again is offered after every failure, also a 404 or a refused address, which Settings only explains: the next request replaces the failed record, so an app update that fixes the address is not held back by the old failure. After "Not now" it does not ask again in that opening: its Download button does. **Delete withdraws the permission too** (`ModelConsent.afterDelete`, for every catalogue model): after Delete, opening Cut out subject asks on the sheet again instead of downloading quietly, as the Delete dialog says ("and Photos asks first"). With Allow model downloads on it does download without asking, by that switch's own words. If the file turns out unusable when the cut-out starts (missing, changed, unreadable) the screen looks at the file again and shows this panel instead of a dead end. Before the first answer about the file the stage shows a plain loader that announces nothing. When the file is ready the cut-out starts by itself; closing the screen leaves the download running, and opening Cut out subject later runs at once (`CutoutModelGate.step`, `CutoutText.modelBody`).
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
3. **Model** (`OrtMatteModel`): ONNX Runtime CPU, 2 to 4 threads, only the first output (the fused answer, `d0`) is requested. Its bytes come from `CutoutModelSource` (the downloaded file, size and SHA-256 checked again at every load).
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
| Model | U-2-Net small (`u2netp`), 4.6 MB (4,574,861 bytes) |
| File | `u2netp.onnx`, 4,574,861 bytes (4.6 MB), **downloaded on request** into the app's `no_backup/models/u2netp/` (`ModelCatalog.CUTOUT`). It is not in the APK, not in `assets/` and not in git |
| SHA-256 | `309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8` (pinned once, in the catalogue; `CutoutModelFile` reads it from there, checks it on every load, and `CutoutModelFileTest` and `ModelCatalogTest` pin the values) |
| Licence | Apache-2.0, U-2-Net by Xuebin Qin and the authors (https://github.com/xuebinqin/U-2-Net). The LICENSE file there (fetched 25 Dec 2026) is the standard Apache 2.0 text; `licenses/Apache-2.0.txt` has the same terms without the unfilled appendix |
| Hosting | rembg's release assets: `https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2netp.onnx` (GitHub answers 302 to `release-assets.githubusercontent.com`, checked with a HEAD request on 25 Dec 2026, nothing downloaded: docs/models.md 10.9, not part of this branch's checks), credited in `NOTICE`. The file is pinned by its checksum, so a changed file on the server only makes a download fail |
| Input | `input.1`, 1 x 3 x 320 x 320 float32 |
| Outputs | `1959` to `1965` (seven, side outputs and the fused one); the first is used |

The file is not People's: it has no entry in `ModelFiles`, so People's status checks never see it (sections 10 and 11 of `models.md`). Only the model's bytes are read at run time; the session is opened for one cut-out and closed again. Where it is listed for the user: Settings > Privacy > Downloaded models always shows "Cutout model" (Cutout has no settings page of its own), with its state and size (4.6 MB), Download (about 5 MB) and Delete; Delete switches Cut out off until the file is downloaded again.

## What is stored on the phone

- The model: `no_backup/models/u2netp/u2netp.onnx` (4,574,861 bytes), after the user downloads it, and its unfinished `.dl` and `.dl.json` while it is being fetched. Settings > Privacy > Downloaded models deletes it.
- The permission: `no_backup/model-consent.json` (which downloads were allowed, shared with the other models; Delete takes this model's entry out).
- Temporary files: `cache/share/<photo id>-<stamp>/<photo>_cutout.png` (already on the Privacy page under `share`, wording extended). A new export removes anything in that folder over a day old, like a normal share (`CutoutExport.cleanOldShares`, the same rule as `SharePreparer.cleanOld`, written out here so the shared `SharePrep.kt` stays as it was). Moving the photo to the Vault removes its cut-out copies at once (`LibraryLeftovers`, which now also removes folders named for the photo). A saved copy is an ordinary library file; it is not tracked by the app.

## Known weak cases (U-2-Net small, not yet seen on real photos)

The model is small (4.6 MB against 176 MB for the full U-2-Net). Expect:

- **Hair, fur, wires, fine fences and glass:** thin or translucent structures come out as a solid or missing blob. The matte is a 320 x 320 answer stretched to the photo, so edges are soft by construction, not detailed.
- **Colour fringe:** the edge keeps some colour of the old background (seen on the emulator's graphic samples as a thin green line around a dark shape). "Soften edge" hides some of it. Colour decontamination or an alpha-matting pass would fix it.
- **Busy or similar-coloured backgrounds:** a subject that looks like what is behind it is cut short or joined to it.
- **Several subjects:** the model picks the most salient one or merges close ones; there is no way to choose.
- **Subjects cut by the frame, tiny subjects, shadows and reflections:** a shadow or reflection under the subject is often kept as part of it.
- **Flat graphics and screenshots:** treated as one object.

If real photos show these too often, the way forward is the larger model as an optional install, like Smart search's files (another catalogue entry, downloaded after the same consent). Candidates, all for the owner to approve and none downloaded: U-2-Net full (176 MB, Apache-2.0), IS-Net general use (about 170 MB, Apache-2.0), `silueta` (43 MB, a compressed U-2-Net; licence not checked). The code would only need another file name, input size and pin: `CutoutEngine`, `Matte` and the screen do not depend on the model.

## UNVERIFIED until the owner's phone runs real photos

- **The real download** (feat/cutoutdl): never run against GitHub, from this app or anywhere in this work. Not seen: the 302 from `github.com` to `release-assets.githubusercontent.com` followed by the gateway, the resume with `Range` and `If-Range` through GitHub's CDN, the WorkManager foreground download on a real phone. Everything else about it is the other models' code (docs/models.md 10.9), which a local fake server exercised on the emulator.
- **The new rows in the Dot look and in dark**: the model panel of the Cut out screen and the Cutout row under Downloaded models use the same components as the Live Text rows (`EmptyState`, `ModelProgress`, `ModelActions`); `DotKitGuardTest` passes, but the Dot look (light and dark) was not seen.

- Preprocessing is rembg's recipe written from memory of `rembg/sessions/u2net.py` (resize 320, divide by the maximum, mean and std, RGB). Check: run rembg on one photo and compare its matte with the app's.
- Which output is the best: the first one declared by the file is used. The emulator log prints the output names (`1959` to `1965`).
- `CutoutVerdict` thresholds (0.1 peak, 0.5% coverage) are guesses. Check: ten photos without a clear subject (a wall, a sky, a pile of leaves) should say "No subject found"; ten with one should not.
- The 0.6% soften-edge maximum and the 2.5% sticker border width are taste, not measured.
- Time and memory on the S24. Measured so far, on the arm64 emulator (a Mac, DEBUG build, 512 x 512 sample, not a phone): decode 48 ms, model open 213 ms, find subject 1,276 ms (`CutoutRunner` log lines). Not yet measured: a 12 MP photo, Save at full size.
- **Release build smoke** (R8 and ONNX Runtime), partly done on `feat/cutoutdl`: on the release build, with the pinned file pushed to the emulator, Cut out subject opened the model, found the subject (model open 139 ms, 1,100 ms for a 1600 x 1200 sample) and showed the result, with nothing in `adb logcat -b crash` for the app. Not run on the release build: Save, Share and Copy. Check: install `app-release.apk`, run Cut out subject on a photo, Save, Share, Copy, then `adb logcat -b crash -d` must show nothing for the app.
- **Looks, font size and rotation:** the screen was seen on the emulator in the app's default look at normal font size, portrait (the tool screen itself is always dark). Not seen: the Dot look (light and dark), another look in light, font scale 1.5, landscape. Code checks only: `DotKitGuardTest` (kit components only, none of the plain Material ones it forbids) and `DpLiteralLintTest` (no raw dp literals added).
- **Slider drag on a device** (review round, 25 Dec): redraws now run one at a time and stop when replaced, and the new line under the background choices makes the controls taller (they scroll when short of height). Unit tests cover the cancellation points, not the feel, the memory peak per redraw on the S24, or how the controls look in landscape and at font scale 1.5. Check: drag Soften edge back and forth with Sticker on, watch memory (`adb shell dumpsys meminfo`) and that the picture follows the thumb.
- **Faint haze at alpha 4 and up:** only alpha under 4 is blanked. A model that gives the background a weak alpha of, say, 10 would keep that area's colour. Check: run the photos you care about and drop the alpha (`magick out.png -alpha off x.png`); if a ghost of the background shows, raise `Compositing.MIN_ALPHA` (it hardens the soft edge a little).
- **A 12 MP photo end to end** (time of Save, memory): the size caps are unit tested; the full-size path was not timed on a device.
- The emulator's sample photos are app-icon graphics, so how well it cuts natural photos (people, pets, products) has not been seen.
- Clipboard: pasting the copied PNG into Messages, Gmail and a notes app. The emulator shows Android's own clipboard confirmation with the image.

## Tests

`app/src/test/kotlin/com/markfoundry/gallery/ml/cutout/`: sizing caps, the box downsampler (area average, up and down, bands), rembg input, matte (min-max, bilinear, feather, radius, coverage), compositing and the checkerboard, sticker outline (distance transform), the PNG writer (read back with a small CRC-checking reader in `PngReader`: alpha and colours survive, several IDAT chunks, one pixel and one row), the engine on a fake model (size, coverage, cancel, stages, wrong-size answer), the renderer (colour kept under transparency, sticker border, soften edge, PNG round trip), eligibility and file names, failure kinds, the model pin (`CutoutModelFileTest`), the download source (`CutoutModelSourceTest`: nothing downloaded, the right file, a wrong file refused, wrong bytes refused wherever they come from, a file swapped after the store trusted it refused at load, an unreadable file a `ModelLoadException`, a half download ignored, delete switches it off), and no cut-out file in `assets/`, not even a renamed copy of the pinned one (`CutoutModelFileTest`). Also `ui/viewer/cutout/` (texts including the model panel's; `CutoutModelGateTest`: what the screen shows and does for every state of the file, and that the screen starts and asks only through that decision; share folder clean-up), the download rows' words and buttons (`ModelsTextTest`) and what Delete does to the permission (`ModelConsentTest`) and `LibraryLeftoversTest` (cut-out folders go with the photo).

Run on the emulator (debug build): More menu entry, working then ready state, the four backgrounds, Sticker, Soften edge, Save (a 538 x 538 sticker PNG appeared in the grid), Copy (Android's clipboard preview showed the image), Share (the system chooser opened and a second action reused the cached file). The release build was not run: see UNVERIFIED. ONNX Runtime has its keep rule (`-keep class ai.onnxruntime.** { *; }` in `proguard-rules.pro`), the same one People's models rely on.

## Moving from bundled to downloaded (what changed, 25 Dec 2026, `feat/cutoutdl`)

1. `assets/models/cutout_u2netp.onnx` removed from the tree (`git rm`); `ModelFiles.CUTOUT`, `CUTOUT_BYTES` and `CUTOUT_SHA256` removed; `CutoutModelFile` reads the catalogue's pin (name `u2netp.onnx`, not the old asset name).
2. `OrtMatteModel.open` reads through `CutoutModelSource` (`BundledOrDownloaded(store) { null }`) and fails with a `ModelLoadException` without the file.
3. `CutoutScreen` follows `ModelRuntime.ui(ModelCatalog.CUTOUT)`: asks once when the file is missing, shows the model panel, starts the cut-out when the file is ready (`CutoutModelGate`). Settings > Privacy > Downloaded models always lists the Cutout model.
4. Words: NOTICE, PRIVACY.md, README (size and a Cut out line), `PrivacyReport`, docs/models.md section 11, docs/play findings F1.

Release build: `app-release.apk` went from **42,264,334** bytes (main, 8d26e3b) to **37,689,332** bytes, and `unzip -l` shows only People's two files under `assets/models/` (no `u2netp`, no `cutout_u2netp`).

Run on `emulator-5556` (the release build of this branch, nothing downloaded: Download was never tapped, no real host was reached): with no model on the phone, viewer > More > Cut out subject opened the screen and raised the consent sheet at once ("Download the Cutout model?", 4.6 MB in 1 file, `u2netp.onnx: 4,574,861 bytes, SHA-256 309c8469258d`, Source github.com with its two release servers, Download / Not now). "Not now" allowed nothing, left no consent file and showed "Cut out needs a model" with its size and "Download (about 5 MB)". With the pinned file pushed into the app's `no_backup/models/u2netp/` by adb (emulator only, from the owner's local copy in `tmp/models/dl`), reopening it ran: `CutoutRunner` logged the model opened in 139 ms and the subject found in 1,100 ms (1600 x 1200 sample), the same screen as before. Settings > Privacy > Downloaded models showed "Cutout model, Downloaded. 4.6 MB on this phone" with Delete; Delete and its confirm removed the folder and the row went back to "Not downloaded. 4.6 MB" with "Download (about 5 MB)". No crash lines for the app in `logcat -b crash`. Not seen in that run: the download bar, a failure, and the Dot look (they need a real download or another look).

Second run after the review fixes (same emulator, release build of the branch, Wi-Fi and mobile data switched off with `svc` first so that nothing could reach a host, and switched on again afterwards): Download on the sheet with the network off showed the panel "Waiting to download" ("Waiting for Wi-Fi. Downloads use Wi-Fi unless you allow mobile data, and wait while the battery is low. The cut-out starts by itself when the file is here.") with "Download now on mobile data" and Cancel. Cancel went back to "Cut out needs a model" with Download, and the screen did not ask again; the work record was CANCELLED, nothing queued. With the pinned file pushed by adb the cut-out ran (model open 72 ms, subject found in 719 ms). Settings > Privacy > Downloaded models > Delete (its dialog: "and Photos asks first") removed the folder **and the model's entry in `model-consent.json`**, and opening Cut out subject again raised the consent sheet instead of queueing a download. Not seen: the download bar and a failure panel. One layout note: in the Waiting panel the Cancel button sits at the left under the centred "Download now on mobile data" (the shared `ModelActions` row wraps from the start), the same as in Settings.
