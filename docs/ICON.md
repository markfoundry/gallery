# App icon: Persimmon (round 3, applied) and the round-4 pick

The app icon is **the persimmon**: one fruit, leaning to the right on its own shadow, with one calyx leaf lifted, on a Dusk (indigo) tile. Lit from the upper left. It replaces "Orb" (round 2), whose files are kept in `docs/brand/old/`.

Concept sentence (playbook gate G0): "A persimmon leaning on its shadow, one calyx leaf lifted." Name a stranger uses: "the persimmon". Why it belongs here: the app's accent colour is Persimmon, so the fruit is the app's own object, not a stock photo-app idea.

## Round 4: six finalists to pick from (the persimmon was rejected)

The owner asked for another round after round 3 and gave no reason. Round 4 is a wide spread in three families, not one recommendation. **The app still carries the round-3 persimmon; nothing below is applied yet.** Pick sheet: `docs/brand/round4-pick-sheet.png` (six numbered icons, 48 and 24 px on light and dark, circle, squircle and teardrop masks).

The playbook's "crowded motif" rule (K3) was relaxed for this round on the coordinator's instruction, because it pushed the work towards literal objects: prints, a framed picture and a sunset image are allowed again. The distance rule stays: no petal pinwheel or flower, no four-colour arrangement, no lens, no flat sun-over-hills glyph. K3 is still scored by the playbook's letter below, so every concept that shows a print or a sunset loses that point and, strictly, a star item.

| # | Family | Concept | Ground | What it tries | Score |
| --- | --- | --- | --- | --- | --- |
| 1 | A glass abstract | Glass fan: three panes of coloured glass fanned from one corner, a disc of light in the front one | pearl (light) | The luminous, colourful, abstract look of the reference icons with a different construction; colours mix where panes overlap | 20 |
| 2 | A glass abstract | Prism frame: a clear glass frame, white light in, a fan of colour out | ink (dark navy) | "Light becomes a picture" as an abstract mark | 19 |
| 3 | B imaged object | Notched print: a thick glossy print with a bite out of its corner, the small persimmon sitting in the bite | apricot cream (light) | Says photos at once; the bite and the fruit make it ownable | 20 |
| 4 | B imaged object | Peeled print: a print peeling at one corner, persimmon underside, a second picture beneath | dusk (violet) | The plainest "photos" read, with the brand colour on the peel | 20 |
| 5 | C persimmon, photo first | Persimmon print: a thick print cut in the fruit's shape, calyx as a clip on its top edge | ember (dark warm) | Photo first, fruit second | 21 |
| 6 | C persimmon, photo first | Glass persimmon: the round-3 fruit as glass with the picture inside it | peach (warm light) | Keeps the 3D character, adds the picture | 21 |

Points lost (0 on these items, 1 elsewhere):

- **1 Glass fan:** K3 (a fan of cards is close to stacked prints), K7 (grey contrast 1.93), K22 (a pale tile is soft on a light wallpaper), K23 (rose is not in the palette), K24 (the kit is not rebuilt for it).
- **2 Prism frame:** K2 (reads as a crop or edit tool), K3 (a fan of four colours), K9 (mush at 24 px), K22, K23, K24.
- **3 Notched print:** K1 (two objects: print and fruit), K3 (a sunset in a frame), K22, K24, K12 (a rounded square inside a squircle mask).
- **4 Peeled print:** K3, K6 (the silhouette is a rounded square with one corner turned: a star item), K12, K22, K24.
- **5 Persimmon print:** K3, K12 (a blob that nearly fills the round mask), K22, K24.
- **6 Glass persimmon:** K3, K7 (grey contrast 1.64 on the peach ground), K22, K24.

None reaches 22. That is the honest result of scoring a photo-literal round with a list that was written to push away from photo-literal icons; the owner decides by eye.

Measured (`tmp/bt.py`): all six pass the safe zone (solid 27.3 to 32.0 dp, shadow 29.4 to 33.0 dp), all have at most 3 hue families, all have their most saturated pixels in the Persimmon band (hue 32 to 42). Grey contrast: 1.93, 7.20, 2.04, 4.30, 4.85, 1.64. The first render of the notched print and the persimmon print overran the safe zone (35.3 and 33.7 dp) and both were scaled down; the first prism had its saturated pixels at hue 281 and its bands were re-coloured.

**Ranking by "would a normal person say photos?"** (the designer's own look at the 48 px row, not an outside test): 4, 3, 5, 1, 6, 2.
**Ranking by score:** 5 and 6 (21), then 1, 3 and 4 (20), then 2 (19).

The "photograph" in sets 3 to 6 is drawn by the renderer (`richPhoto`: last light over water with clouds, far ridges, a glitter path, reeds; and out-of-focus lights), seeded, never a real photo.

To apply one: `tools/icon3d/apply.sh <n>` copies `docs/brand/round4/<n>/` (background.webp, foreground.webp, monochrome.xml, icon-512.png, masks.png) into the app's icon layers, the themed layer and `docs/brand/icon-512.png`. The brand kit, favicon and site logo are still the persimmon's and would need rebuilding for the chosen set (the kit generator is tied to the persimmon layers today).

To regenerate: `tmp/icon/render <glassfan|prism|notch|peel|diecut|glasskaki> tmp/icon`, then `mono`, `sheet`, and `tmp/icon/render pick tmp/icon docs/brand/round4-pick-sheet.png`.

Not verified for round 4: real launcher masks, the monochrome layers beyond a look at full size, any outside blind test.

## How we got here

- **Horizon glyph, round 1 (flat), round 2 (rendered Stack, Orb, Kaki cam, Curl):** all rejected by the owner. `docs/brand/PLAYBOOK.md` section 9 scored round 2 at 17, 17, 15 and 14 of 25: good craft, but stock subjects (sun over hills, a lens), mask-shaped silhouettes, and no Persimmon at the focal point in Orb.
- **Round 3 (this one)** follows the playbook gate by gate: concept, distance, silhouette, monochrome, palette, light plan, render, score. Pass mark: 22 of 25 and all nine star items.

## Round 3: the ideas and their scores

Fourteen ideas. Twelve were drawn as flat one-colour silhouettes at 108 px and 24 px (`tmp/sketch.swift`, scratch), two in words only. Scores at this stage are projected from the silhouette and the concept; the five rendered ones were scored again on the renders.

| # | Idea | Projected | Outcome |
| --- | --- | --- | --- |
| 1 | Persimmon, leaning, one leaf lifted | 23 | rendered |
| 2 | Persimmon with a wedge cut out | 16 | killed: the silhouette is a Pac-Man (K6, K8) |
| 3 | Dried persimmon hanging on a string | 17 | killed: reads as an ornament or a light bulb (K2, K8) |
| 4 | Postage stamp showing the persimmon | 21 | rendered |
| 5 | Wall of tiles with one lifted and lit | 19 | rendered, killed after two looks |
| 6 | Persimmon folded from paper | 20 | rendered |
| 7 | Die-cut print in the fruit's shape | 17 | killed: a sticker, no depth (the round-2 Curl problem) |
| 8 | Ember pebble (the Orb without a scene) | 15 | killed: a blob with no name (K2, K6, K8) |
| 9 | Sheet of dots with a lit group | 13 | killed: noise at 24 px (K8, K9) |
| 10 | Persimmon-shaped paper lantern | 16 | killed: reads as a festival lantern, the wrong object (K1) |
| 11 | Persimmon leaf | 18 | killed: a generic nature mark |
| 12 | Print folded into a bird | 14 | killed: the silhouette is a four-point sparkle |
| 13 | Accordion-fold album (words only) | 17 | killed: a zigzag reads as the letter W or M |
| 14 | Moth whose wings are two prints (from the name shortlist) | 21 | rendered |

### The rendered concepts (scored on the final renders)

| Concept | Score | Star items failed | Verdict |
| --- | --- | --- | --- |
| **Persimmon** | **24** | none | **ships** |
| Moth | 21 | K8 | reject |
| Stamp | 21 | K3 | reject |
| Paper | 19 | K11 | reject |
| Lift (tiles) | 16 | K6, K21 | reject |

- **Persimmon, 24.** Fails K22 only: the lower right corner of the tile is about 1.3:1 against a black wallpaper (the rest of the tile is above 1.5:1). Blind test (a fresh viewer given only the 48 px and blurred views): named it "orange persimmon on purple", guessed a food app first and a photo app second, and said it could be taken for a tomato or a small pumpkin.
- **Moth, 21.** The most ownable silhouette of the round, and the blind viewer guessed "photo gallery" first. Fails K2 (named "card butterfly", also "bow tie"), K8 (body and antennae are about 1 px at 48 px and vanish), K10 (two equal blobs, no single focal point), K22.
- **Stamp, 21.** Fails K3 (the blind viewer said it could be a polaroid or photo print, which is a crowded motif), K2 ("tomato stamp card"), K9 (the perforation is gone at 24 px), K10.
- **Paper, 19.** Reads as a low-poly tomato; its shadow reaches 36.7 dp (K11); the folds vanish at 48 px.
- **Lift, 16.** Looked like a chocolate bar in persimmon tones and like colour swatches in three hues; the most saturated pixels sit at hue 292 (K21).

Scores are the designer's own (judgement), backed by the numbers below and one blind naming test per finalist. No second reviewer scored them.

### Measured (playbook Appendix B, `tmp/bt.py`)

| | Persimmon | Moth | Stamp | Paper |
| --- | --- | --- | --- | --- |
| Solid pixels reach (dp, pass at most 33) | 32.0 | 29.5 | 31.2 | 29.7 |
| Shadow reaches (dp, pass at most 36) | 33.0 | 32.9 | 31.6 | 36.7 |
| Subject-to-tile grey contrast (pass at least 2.0) | 3.22 | 5.51 | 7.14 | 2.60 |
| Longest banding run, px (pass at most 12) | 3 | 3 | 3 | 3 |
| Hue families (pass at most 3) | 2 | 2 | 2 | 2 |
| Median hue of the most saturated 5% (pass 25 to 55) | 45 | 41 | 41 | 39 |
| 512 file | RGBA, alpha 255 | RGBA | RGBA | RGBA |

### Distance from the three reference icons (playbook 7.5)

| Axis | Four-colour pinwheel | Translucent petals | Flower on a warm tile (unverified) |
| --- | --- | --- | --- |
| Shape | differs: one squat leaning body, no rotational repeat | differs | differs |
| Motif | differs: a fruit | differs | differs |
| Colour logic | differs: one warm family on a cool ground, no mixing by overlap | differs | differs: orange object on indigo, not petals on red |
| Composition | differs: off-centre lean, floor shadow answers it | differs | differs |

Crowded motifs ticked off: no pinwheel, flower, rainbow, landscape, sun, lens, stacked prints, polaroid, frame, heart, star or lens-eyed character.

### Which name each concept suits

The owner keeps the working name "Photos" for now. Persimmon works with it and would suit "Hachiya" best (a persimmon cultivar). Moth is the picture of "Printmoth" and has little meaning without that name. Stamp and Paper would also suit "Hachiya". None of them is built on "Amberola".

## Construction

- Canvas 108 x 108 dp (432 px); one scene unit is 10 dp. Solid pixels within radius 33 dp, shadow within 36 dp.
- **Fruit:** a boxy, four-lobed body (2.42 x 1.78 units, scaled 0.93), tilted 27 degrees towards the viewer, turned 24 degrees and leaning 9 degrees to the right. Skin: orange at the shoulder to deep red-orange at the base, satin (roughness 0.46, half clear coat), with a warm rim on the shadow side that stands in for light through the flesh.
- **Calyx:** four broad matte leaves; the right one is lifted. This is the asymmetric feature that replaces the round-2 lens.
- **Light:** key upper left (warm), cool fill from the right, warm rim from behind. Highlights: one soft-box spot, one rim glint, the rim glow. Contact and cast shadow on the floor, tinted Dusk 900 to 950, down and to the right.
- **Ground:** Dusk, #4C3A9E to #2F1F60 with grain. Why this is not the rejected Orb tile again: Orb had no Persimmon anywhere; here the indigo is the cool shadow under a Persimmon subject, it keeps its chroma, and it was lightened so the tile edge shows on dark wallpapers.
- **Monochrome:** body, calyx and lifted leaf as one colour, with a gap between calyx and body as the inner cut. The PNG, the SVG and the Android vector are traced from one definition (`monoField` in the renderer).

### Files

| File | What |
| --- | --- |
| `app/src/main/res/mipmap-anydpi/ic_launcher.xml` | Adaptive icon: background, foreground, monochrome |
| `app/src/main/res/drawable-nodpi/ic_launcher_background.webp` | 432 px tile, lossless WebP |
| `app/src/main/res/drawable-nodpi/ic_launcher_foreground.webp` | 432 px fruit and shadow on transparent, lossless WebP |
| `app/src/main/res/drawable/ic_launcher_monochrome.xml` | Themed layer (generated vector) |
| `docs/brand/icon-512.png` | Store image: 512 px, RGBA with alpha 255, full square |
| `docs/brand/icon-masks.png` | Mask sheet of the shipped icon |
| `docs/brand/` | The brand kit, see `docs/brand/README.md` |
| `site/favicon.png`, `site/logo.png` | The mark at 64 px and the horizontal lockup. `site/index.html` still draws the old mark inline and is not rewired |
| `docs/brand/old/` | Horizon and Orb files |
| `tools/icon3d/render.swift` | The renderer and the kit generator |

## Pipeline

One Swift file, macOS SDK only, no downloads. `ffmpeg`, `cwebp` and `python3` are used for tests and conversion.

```sh
swiftc -O tools/icon3d/render.swift -o tmp/icon/render          # or run it with `swift`, slower
tmp/icon/render persimmon tmp/icon                              # -bg, -fg, -fg@3x, -tile, -512; also: moth | stamp | paper | lift, and persimmon:ember | persimmon:light for another ground
tmp/icon/render mono tmp/icon persimmon                         # -mono.png, -mono.svg, -mono.xml
tmp/icon/render sheet tmp/icon persimmon                        # -masks.png: 8 masks x 3 wallpapers, small sizes, themed tints
python3 tmp/bt.py tmp/icon persimmon                            # the numbers (script text is in the playbook, Appendix B)
tmp/icon/render kit tmp/icon docs/brand "Photos"                # brand kit; the name is an argument, a font name can follow it

cwebp -lossless -z 9 -exact tmp/icon/persimmon-bg.png -o app/src/main/res/drawable-nodpi/ic_launcher_background.webp
cwebp -lossless -z 9 tmp/icon/persimmon-fg.png -o app/src/main/res/drawable-nodpi/ic_launcher_foreground.webp
cp tmp/icon/persimmon-mono.xml app/src/main/res/drawable/ic_launcher_monochrome.xml
cp tmp/icon/persimmon-512.png docs/brand/icon-512.png
```

Each concept went through three or four render-and-look rounds (Lift two, then killed). Appendix A views (blur, grey, 48 px, 24 px, silhouette) were made with ffmpeg and looked at for all four finalists.

## Weakest point

It says "fruit" before it says "photos": the blind viewer's first guess was a food app. Some will read a tomato. The lower right corner of the tile is soft on a black wallpaper.

## Not verified

- Real launcher masks, themed-icon tints and icon animations on a device. Every mask here is drawn from the public rule. The icon was built into the debug APK, not installed anywhere.
- The monochrome layer was judged by eye at 48 px, not blind-tested.
- The mock screens in the feature graphic are drawn, not real screenshots.
- No trademark or store look-alike search was done for the icon.
