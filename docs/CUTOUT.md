# Cut out subject

Written 25 Dec 2026 (branch `feat/cutout`). The viewer's More menu has **Cut out subject** for still photos. It lifts the main subject out of its background on the phone, shows it on see-through, white, black or an accent colour, and then shares it as a transparent PNG, saves a new PNG copy, or copies it. The original is never changed.

Since 26 Dec 2026 (branch `feat/subjectpick`) the same cut-out is also reachable from the photo itself: **press and hold on a subject lifts it** (section "Press and hold on the photo" below), and the edge of every cut-out is sharper than before (section "How the edge is made precise").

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

## Press and hold on the photo (lift)

Owner request (26 Dec 2026): "cut out subject or smart selection, this need to work on tap and hold on image/subject and then it selects, like it works in ios/samsung gallery, make it more precise as well."

What the person does and sees (`ui/viewer/lift/`):

- **Press and hold** (the system long-press, 400 ms) on a still photo in the viewer. The phone gives the long-press tick at once. If the finger is on a subject, or within 24 dp of one, that subject **lifts**: the rest of the photo dims by 35%, the subject rises 3% with a soft shadow, a thin white outline with a slow light running round it (2.8 s a lap) appears, and a confirm tick follows. Nothing near the finger: a reject tick and nothing else.
- A small row next to the subject offers **Copy, Share, Save, Edit**. They make the same PNG as the Cut out screen (`CutoutOutputs`, `CutoutExport`, `CutoutRender`, `PngWriter`), for the pressed subject only, with the screen's words. **Edit** opens the Cut out screen on the same photo with the same subject picked. The row sits under the subject when there is room, else above it, else over its lower part (a subject that fills the screen), always inside the screen and clear of the top bar and the toolbar. The action being made shows a small progress ring on its button.
- A tap outside the subject, Back, a swipe to another photo, a pinch or a drag, opening the info sheet, Live Text or the Cut out screen, and the app being left (the photo's page is covered) all put it back. The row's actions are one at a time; while one runs its button shows it.
- **At any zoom:** the lift is drawn in the zoomed photo's own layer (like Live Text), so it follows pan and zoom; zooming or panning dismisses it. The press is mapped to the photo through the zoom and pan (`LiftGeometry`, tested).
- **While the model works** (the first lift of a photo): a ring of twelve soft dots pulses at the finger. No spinner box.
- **Reduce motion** (the app's own setting, `LocalMotion.current.reduced`): no shimmer, no rise, no pulse: the dim and a plain outline only.
- **TalkBack:** the photo has the custom action "Lift subject" (lifts the biggest subject, the ring in the middle) and the row's four buttons are labelled and described.
- **Not for:** videos, GIFs and other animated pictures, vectors, RAW, Trash and any format the Cut out menu refuses (`LiftGate`, the same `CutoutSupport.canCutOut`). Motion Photos keep hold-to-play (the lift is off for them). A photo that turns out to be animated only when it is decoded (animated WebP, AVIF, HEIF) ends with the reject tick. **A covered page (a blurred private folder) is never read and the model never runs: a press is ignored** (`SubjectLifter` asks the veil before the decode, after it, before the second model pass and before it returns; `SubjectLifterTest` uses fake collaborators to show nothing is called). Live Text only reacts to taps, so a press still lifts on a photo with text.
- **Without the model file:** the first press raises the same consent sheet as the menu entry (or starts the download when Allow model downloads is on). "Not now", Back and a tap outside the sheet are remembered as a decline in one private flag (`liftAskDeclined` in the app's private `grid_hints` preferences file, next to the scroller's hint; nothing about the photo, no new store, no Settings switch): a press never raises the sheet again, it is ignored without a tick. The More menu's Cut out subject keeps asking as before. While the model is downloading or failed, a press is ignored.
- **Speed** (design targets, measured numbers below): the first lift of a photo should come in under about 600 ms after the 400 ms hold on the S24. The first pass of the model starts when the finger has been down 200 ms (half the long-press time) and is dropped if the finger moves or lifts (`SubjectLift.warm`), so most of it is done by the time the press registers. A second lift of the same photo (or another subject in it) comes from the cache and is immediate. The model is kept open for 60 s after its last use (`CutoutModelSession`, a `LazySession`; it closes by itself, and at once on low memory). The answers are kept for the viewer's life only: the last 3 photos, up to 3 picked subjects each, keyed by item id, date modified and size (`SubjectCache`), and all freed when the viewer closes.

Not done: an automatic precompute of the matte when a photo settles (the brief's optional step 9). The 200 ms warm-up gives most of the benefit for no background work and no battery cost; a settle-time pass would have to go through `ScanGate` and `Perf.gated`.

## How it works

All pure Kotlin except the four Android classes noted below, unit tested on the JVM.

1. **Decode** the photo for the screen: `ImageDecoder`, software bitmap, sRGB, at most 1600 px along the long side (`CutoutDecoder`, `CutoutSizing.PREVIEW_MAX_SIDE`). EXIF rotation is applied by the decoder.
2. **Model input** (`BoxDownsampler`, `ModelInput`), the way rembg feeds U-2-Net small: area-average to 320 x 320, RGB, divide by the largest value in the picture, subtract the mean (0.485, 0.456, 0.406), divide by the std (0.229, 0.224, 0.225), planar NCHW. The photo is read a band of rows at a time, so no full-size array is ever made.
3. **Model** (`OrtMatteModel`): ONNX Runtime CPU, 2 to 4 threads, only the first output (the fused answer, `d0`) is requested. Its bytes come from `CutoutModelSource` (the downloaded file, size and SHA-256 checked again at every load).
4. **Matte** (`Matte`): min-max normalise to 0..1; the 320 x 320 matte is kept. Any size of alpha is one bilinear resize away (half-pixel centres, edges clamped), so the full-size alpha only exists while a file is written.
5. **Verdict** (`CutoutVerdict`): "no subject" when the model's strongest answer is below 0.1 or the subject covers under 0.5% of the picture.
6. **Preview** (`CutoutRender`): alpha at the preview size, soften edge, optional sticker border; drawn into a bitmap off the main thread. A slider drag redraws after a 40 ms pause; redraws run one at a time on a single background thread, and a newer value stops an older one at its next row (the resize, the blur and the distance transform look for cancellation in their loops and before the bitmap is made), so a drag never leaves two sets of working arrays alive. The first picture is not drawn twice.
7. **Files** (`CutoutExport`, `CutoutRender`, `PngWriter`): the photo is decoded again at the size the file needs (at most 12 MP, `CutoutSizing.MAX_OUTPUT_PIXELS`; a sticker at most 2048 px along the long side before its border), the alpha is built at that size, and the PNG is streamed row by row (8-bit RGBA, straight alpha, Up filter, sRGB chunk). Fully transparent pixels are written as (0, 0, 0, 0), not with the photo's colour (see "What the file holds"). Android's PNG encoder is not used: it needs a premultiplied bitmap of the whole picture, and the JVM tests cannot run it.

### How the edge is made precise (`ml/cutout/`, pure Kotlin, JVM tested on synthetic scenes)

U-2-Net small only answers at 320 x 320, so on its own a subject's edge is a stretched blur. Since 26 Dec 2026 the answer goes through these steps (`SubjectEngine`, `EdgeRefiner`, `Decontaminator`); the model and its download are unchanged and nothing new is downloaded.

1. **Pass 1:** the whole photo at 320 x 320, as before (the matte is kept at 320 x 320).
2. **Pick** (`ConnectedComponents`, `SubjectPicker`): threshold the matte at 0.5, label the 4-connected parts (two-pass union-find), drop specks under 0.3% of the picture. The part under the press is the subject; if the press is not on one, the nearest part within the finger's slop (24 dp, measured in the photo's own cells, not in matte cells which are not square); else none. The Cut out screen without a press takes every part that is not a speck (the "whole" subject), not only the largest.
3. **Pass 2 on a crop** (`CropPlan`, `Pass2Gate`): the picked part's box plus a 12% margin on every side, at least 15% of the photo's side, moved (not shrunk) to stay inside the photo, is run through the model again, so the subject gets the full 320 x 320 instead of a share of it. Skipped when the crop is 80% or more of the photo (nothing gained). A crop under 320 px is enlarged with a bilinear read first. **The second answer is accepted only if it agrees with the first**: the part of pass 2 that sits under the pass-1 pick must have an IoU of 0.6 or more with it, else pass 1's pick is kept (so a second pass that wandered onto the background or the next object cannot replace the subject). Only the matching part of pass 2 is kept; the pass-1 pick's rim (2 matte cells) is cleared of other parts.
4. **Edge refine** (`Trimap`, `GuidedFilter`, `EdgeRefiner`): a trimap from the matte (sure foreground at 0.95 or more, eroded; sure background at 0.05 or less, eroded; an unknown band of about 1.5% of the long side). In the band only, a colour guided filter (He et al.: radius 0.4% of the long side, eps 1e-3, the photo's own colours as the guide, computed in 192 px tiles with a halo so a 12 MP export never holds a second full-size copy) pulls the alpha onto the photo's real edge, then a smoothstep from 0.3 to 0.7 sharpens it. Sure background is forced to alpha 0 (this also removes the model's faint haze, alpha 12 of 255 and under, that would otherwise be left in the file); sure foreground is left exactly as the model gave it. `Compositing.MIN_ALPHA` (the privacy rule below) is unchanged.
5. **Hole fill** (`HoleFill`): background pockets inside the subject that do not touch the frame and are under 0.2% of the subject's area (a gap between an arm and a body is a real hole and is larger) are closed.
6. **Colour decontamination** (`Decontaminator`): the edge pixels (alpha 4 to 250) take a foreground colour F = blur(I * alpha) / blur(alpha), a window of 0.5% of the long side (plus the soften-edge radius) around them, so the old background is not in the colour of the edge, and **nothing of the background under alpha 0 is used or written**. The weights are the matte before the soften-edge blur, so feathered background pixels cannot weigh in.
7. **Soften edge and Sticker** work on the refined alpha; the lift's preview and the Cut out screen's preview use up to 1600 px, files up to 12 MP (`CutoutSizing`), the refine of a file runs at the file's size in tiles.
8. **Cache** (`SubjectCache`): the last 3 photos, pass 1 plus up to 3 picked subjects each (a pass 2 per pick), keyed by (item id, date modified, size); freed when the viewer closes. The model's session stays open for 60 s after its last use.

What the edge refine measured, on a **synthetic** 1280 x 960 scene with a known true alpha (`GuidedFilterTest`; the "model" is the true alpha blurred twice with a box of radius 6 and shifted 3 px right and 2 px down, so it stands in for a soft, slightly wrong 320 x 320 answer, not for U-2-Net). The error is the mean absolute alpha error (0 to 1) over the pixels within 16 px of the true edge: textured subject 0.112 to 0.028 (the test requires under 40% of the before value); subject and background 0.07 apart in colour 0.100 to 0.0098; 0.03 apart 0.100 to 0.0179. The share of the picture that was background but is now subject (leak) went from 0.0041 to 0.0003 and 0.0006, and the share lost from 0.0042 to 0.0004 and 0.0007. Pass 2 is accepted when its answer matches pass 1 and refused when it does not (both directions tested, `Pass2GateTest`, `SubjectEngineTest`). The decontaminated edge colour is the subject's, not the background's, in both the plain and the Sticker path (`DecontaminatorTest`). **None of this was measured on a natural photo.**

Memory is bounded: the preview bitmaps are about 8 MB each; a 12 MP export holds one decoded bitmap (48 MB, native), one alpha (12 MB) and, only when Soften edge is above 0, the blur's two working copies (up to 24 MB more; at 0 the alpha is used as it is).

### Constants of the lift and the edge (taste or measured)

"Taste" means chosen by eye or by reasoning and not tuned on photos; "owner" means given in the request; "measured" means a number from a test or the emulator, named in the row. **None was tuned on natural photos.**

| Constant | Value | Where | Kind |
|---|---|---|---|
| Hold before a press | 400 ms (the system's `longPressTimeoutMillis`) | `SubjectLiftOverlay` | owner |
| Early read and pass 1 | at half the hold, dropped on move or release | `SubjectLiftOverlay`, `SubjectLift.warm` | taste (the point: pass 1 is most of the cost) |
| Finger slop to a subject | 24 dp (`Spacing.touchTarget / 2`), in photo units through the zoom | `LiftGeometry.slopOfLong` | owner |
| Subject threshold | matte 0.5 | `SubjectPicker.THRESHOLD` | taste |
| Speck | under 0.3% of the picture | `SubjectPicker.MIN_SHARE` | taste |
| Crop margin | 12% of the part's box per side | `CropPlan.MARGIN` | owner |
| Smallest crop | 15% of the photo's side | `CropPlan.MIN_SIDE_SHARE` | taste |
| Skip pass 2 | crop is 80% or more of the photo | `CropPlan.SKIP_AREA_SHARE` | taste |
| Pass 2 accepted at | IoU 0.6 or more with pass 1's pick | `Pass2Gate.MIN_IOU` | owner |
| Sure foreground / background | 0.95 / 0.05, each eroded | `Trimap` | owner |
| Unknown band | 1.5% of the long side (erosion radius 0.75%) | `Trimap.BAND_SHARE` | owner |
| Guided filter | radius 0.4% of the long side, eps 1e-3 | `EdgeRefiner.RADIUS_SHARE`, `EPS` | owner |
| Edge curve | smoothstep from 0.3 to 0.7 | `EdgeCurve` | owner |
| Refine tile | 192 px plus a halo of 2r + 1 | `EdgeRefiner.TILE` | measured: keeps the working arrays small; `tilingChangesNothing` shows the result equals the untiled one |
| Hole fill | pockets not touching the frame, under 0.2% of the subject's area | `HoleFill.MAX_SHARE` | taste |
| Edge pixels that get a foreground colour | alpha 4 to 250 | `Decontaminator.EDGE_MAX`, `Compositing.MIN_ALPHA` | taste |
| Decontamination window | 0.5% of the long side plus the soften radius | `Decontaminator.RADIUS_SHARE` | taste |
| Cache | 3 photos, 3 picked subjects each | `SubjectCache.CAPACITY`, `PICKS` | taste |
| Model kept open | 60 s | `CutoutModelSession.KEEP_MS` | owner |
| Dim of the rest | 35% | `LiftLook.DIM` | owner |
| Rise of the subject | 3% | `LiftLook.RISE` | taste ("a few percent") |
| Outline shimmer | 2.8 s a lap, a bright stretch of 14% of the outline | `LiftLook.SHIMMER_MS`, `SHIMMER_SHARE` | taste ("slow") |
| Working ring | 12 dots, 0.9 s a breath | `RING_DOTS`, `LiftLook.PULSE_MS` | taste |
| Shadow | half-resolution blur, 0.6% of the photo down, 1.2% margin, 50% dark | `LiftArt` | taste |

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

The file is not People's: it has no entry in `ModelFiles`, so People's status checks never see it (sections 10 and 11 of `models.md`). Only the model's bytes are read at run time; the session stays open for 60 s after its last use and then closes (`CutoutModelSession`), so a lift and the Cut out screen opened after it share one load. Where it is listed for the user: Settings > Privacy > Downloaded models always shows "Cutout model" (Cutout has no settings page of its own), with its state and size (4.6 MB), Download (about 5 MB) and Delete; Delete switches Cut out off until the file is downloaded again.

## What is stored on the phone

- The model: `no_backup/models/u2netp/u2netp.onnx` (4,574,861 bytes), after the user downloads it, and its unfinished `.dl` and `.dl.json` while it is being fetched. Settings > Privacy > Downloaded models deletes it.
- The permission: `no_backup/model-consent.json` (which downloads were allowed, shared with the other models; Delete takes this model's entry out).
- One flag: `liftAskDeclined` in the app's private `grid_hints` preferences file (the fast scroller's hint is in the same file): true once "Not now" (or Back, or a tap outside) was said to the sheet a press raised. It holds no photo, name or path and has no Settings switch; clearing the app's data resets it.
- In memory only, for the viewer's life: the last 3 photos' model answers and picked subjects (`SubjectCache`) and the lifted subject's bitmaps. Nothing of it is written to disk.
- Temporary files: `cache/share/<photo id>-<stamp>/<photo>_cutout.png` (already on the Privacy page under `share`, wording extended). A new export removes anything in that folder over a day old, like a normal share (`CutoutExport.cleanOldShares`, the same rule as `SharePreparer.cleanOld`, written out here so the shared `SharePrep.kt` stays as it was). Moving the photo to the Vault removes its cut-out copies at once (`LibraryLeftovers`, which now also removes folders named for the photo). A saved copy is an ordinary library file; it is not tracked by the app.

## Known weak cases (U-2-Net small, not yet seen on real photos)

The model is small (4.6 MB against 176 MB for the full U-2-Net). Expect:

- **Hair, fur, wires, fine fences and glass:** thin or translucent structures come out as a solid or missing blob. Pass 2 and the edge refine help where the model found the structure at all; a strand it did not find cannot be brought back, and a wire thinner than the refine band (about 1.5% of the long side) is not detailed.
- **Colour fringe:** the edge colour is decontaminated now (step 6 above); a fringe may remain where the subject and its old background are the same colour, or on glass and smoke. Not seen on natural photos.
- **Busy or similar-coloured backgrounds:** a subject that looks like what is behind it is cut short or joined to it.
- **Several subjects:** the press picks the part under the finger (nearest within 24 dp). Two subjects that touch, or that the model merged into one part, are still one subject; the model's own separation is the limit.
- **Subjects cut by the frame, tiny subjects, shadows and reflections:** a shadow or reflection under the subject is often kept as part of it.
- **Flat graphics and screenshots:** treated as one object.

If real photos show these too often, the way forward is the larger model as an optional install, like Smart search's files (another catalogue entry, downloaded after the same consent). Candidates, all for the owner to approve and none downloaded: U-2-Net full (176 MB, Apache-2.0), IS-Net general use (about 170 MB, Apache-2.0), `silueta` (43 MB, a compressed U-2-Net; licence not checked). The code would only need another file name, input size and pin: `CutoutEngine`, `Matte` and the screen do not depend on the model.

## UNVERIFIED until the owner's phone runs real photos

### The lift (26 Dec 2026, `feat/subjectpick`): what was run and what was not

Run on `emulator-5556` (arm64 emulator on a Mac, API 35, 1080 x 2400; **not a phone**), debug and release builds of the branch, with synthetic photos made for the test (a striped "animal" shape on a textured green field, a red and a blue ellipse on a table, a plain wall, and a 12 MP copy of the first), the pinned model file put into the app's `no_backup/models/u2netp/` with `run-as` on the debug build (the release build then used the file already there; `run-as` does not work on release). Nothing was downloaded.

- **No model:** the first press raised the consent sheet (the same one as the menu entry); "Not now" wrote `liftAskDeclined` and a second press raised nothing.
- **Times, from the press registering to the subject being on screen** (log lines `SubjectLift: press: ... lifted in N ms`; the 400 ms hold and the 200 ms warm-up are before this): release build, new process (model not loaded), 1600 x 1200 preview: 1,122 and 1,114 ms (pass 1 485 ms, started 200 ms into the hold and still running when the press came; pass 2 on the crop 469 to 488 ms; drawing the lift 250 to 290 ms). Same photo, model already open, other subject: debug 1,268 ms (pass 2 927 ms). **Same subject again (cache): release 126 and 162 ms, debug 249 to 264 ms** (the rest is making the lift's pictures). Debug first lift 1,683 ms. A 12 MP photo lifts as fast as a 1600 px one (the lift works on the 1600 px preview). **This is slower than the target of about 600 ms; the S24 is expected to be several times faster than this emulator, which was not measured.**
- **A first lift shows:** ring of dots at the finger while the model works (seen in code, not caught in a screenshot), then the subject lifted with its outline, shadow, 35% dim of the rest and the row. The second subject of the same photo lifted on its own (the first one dimmed).
- **The outcome of the Save from the lift, read back with a small PNG reader** (`tmp/pngstat.py` in the work tree, not committed): a PNG holding the pressed subject only, its bounding box within 1 px of the drawn shape (blue ellipse 480 px wide, true width 480; 12 MP animal 1,764 px wide, true 1,760); every alpha 0 pixel is (0, 0, 0, 0); no alpha of 1 to 3; the edge pixels (alpha 4 to 250) are about 1,150 for the 1600 px ellipse and 18,400 for the 12 MP animal, with mean colour (48, 75, 184) against the ellipse's (40, 70, 190) and (138, 98, 55) against the animal's (150, 99, 55): the edge carries the subject's colour, not the table's or the grass's.
- **Save of the 12 MP subject:** about 1.3 s release, about 1.7 s debug (tap to the file written, decode, refine at 4000 x 3000 in tiles, PNG); no memory trouble seen (native heap of the whole process 467 MB after it on debug). A synthetic 12 MP scene's refine alone, on the Mac's JVM (not the phone): 0.20 to 0.32 s; at 1600 x 1200 about 0.05 s.
- **Edit** opened the Cut out screen on the same photo with only that subject picked, from the cache (no second model pass); Back returned to the viewer.
- **Wall (nothing to lift):** pass 1 gave a peak of 0.0017 and coverage of 0.003%: no lift, nothing on screen.
- **Zoomed in** (double tap): the lift drew in the zoomed layer, the outline kept its width on screen, the row sat under the subject.
- **Dismiss:** a tap outside, and a swipe to the next photo, both put it back (and the swipe paged). Back and pinch were not exercised on the device (Back is a `BackHandler`, the rest is the gesture code).
- **Reduce motion:** with the system animation scale at 0 the outline came without the light running round it (one screenshot).
- **Viewer swipe smoothness**, `dumpsys gfxinfo` over 12 swipes through the strip, twice each, release builds on the emulator's software renderer (so the absolute numbers are poor): this branch 436 and 442 frames, janky 18.8% and 19.2%, median 32 and 31 ms, 99th percentile 53 and 48 ms; the build that was on the emulator before (main) 444 and 440 frames, janky 19.8% and 20.0%, median 31 and 32 ms, 99th percentile 61 and 57 ms. No new jank.

Not run, not seen: **any natural photo** (a person, a pet, hair, glass), **the S24** (its feel, its times, its haptics), the Dot look and dark, font scale 1.5, landscape, TalkBack, a Motion Photo (hold-to-play stays), a covered page on a device (only `SubjectLifterTest`, with fakes), an animated WebP or AVIF, a photo with a different colour space. **The check for the owner:** hold on a person, a pet, a product shot, a plant, a head of hair, two subjects close together, and a wall, on the S24; read the lift time; Save the PNG and look at its edge on a dark and a light background (`magick x.png -background black -flatten`); the edge colours, the gaps (an arm held away from a body), and a wire or a strand are what to look at.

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
