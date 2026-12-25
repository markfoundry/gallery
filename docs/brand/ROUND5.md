# Round 5: icons in the grammar of the shipped gallery icons

Written 2026-12-25. Rounds 1 to 4 were rejected; round 4 for looking like glossy stock renders. The owner asked for what the large phone makers ship. This round drops the scene renders and the round-3 ban on blooms and landscapes, and draws six flat, soft-gradient marks from exact geometry.

Pick sheet: `docs/brand/round5-pick-sheet.png`. Sets: `docs/brand/round5/<1-6>/`. Nothing is applied to the app. After the owner picks: `tools/icon3d/apply.sh <n>`.

The names of other products appear in this file only as references. They must not appear in app files or store text.

## 1. The shared grammar (from the four reference screenshots)

Seen in the references (Samsung Gallery, Apple Photos, Xiaomi, OnePlus, OPPO, Google Photos, and the store search for "gallery photos"):

1. One metaphor in 1 to 3 kinds of shape. No scene, no stack of objects, no texture, no outline strokes, no drop shadow on the glyph.
2. Two genres.
   - Bloom: a rosette of equal petals around one centre.
   - Landscape glyph: hills or peaks plus one round sun.
3. The tile is one hue family with a wide, smooth gradient, or it is near white. Nothing glassy.
4. Geometry is exact: arcs of circles, equal angles, one corner radius per mark.
5. It reads at 48 px and as a one-colour mask.

Corrections to the first read of the references:

- The glyph is not always white on colour. About half the references put a multi-colour glyph on a near-white tile (Apple, the Samsung rainbow variant, Google Photos, the Xiaomi editor swirl). So there are two colour logics, not one: white glyph on a saturated tile, or coloured glyph on a white tile. A third, rarer one is a coloured glyph on a black tile (Apple's dark variant).
- Samsung's petals are not plain ovals. They are wider at the outer end and they do not touch; the centre is a dot in the tile colour, not a hole. Its tile runs through three stops (magenta, red-orange, violet at one corner), and there is also a flat crimson variant.
- Apple's petals are capsules, 8 of them, radial, blended by multiply on white. The overlaps carry the design.
- The Google Photos pinwheel is four half circles (not quarter circles), flat, no gradient at all.
- Xiaomi is not a two-peak glyph. It is two soft, rounded dunes that bleed off the tile, one of them translucent, with a pale disc at the top left. OPPO's peaks are tone on tone (lighter blue on blue) with rounded tips and an orange sun as the only second colour.
- OnePlus has no hills: a sky over a flat darker band, with the sun cut by the horizon.
- Soft gradients live inside the glyph too (Samsung's petals fade towards the centre). "Flat" means no light source and no shadow, not no gradient.
- Size: the bloom glyphs fill 60 to 70% of the tile width; the contained landscape glyphs about 70 to 75%; the dunes bleed.

## 2. Ten ideas, four killed

Sketch sheet (untracked): `tmp/r5/ideas.png`, written by the renderer.

| # | Idea | Genre | Kept | Why |
| --- | --- | --- | --- | --- |
| 1 | Leaf bloom: five pointed leaves, all turned the same way, white on persimmon | A | yes | simplest mark, strongest at 24 px |
| 2 | Aperture bloom: seven overlapping blades leave a seven-sided opening, warm colours on cream | A | yes | a petal that is also a shutter blade |
| 3 | Three lobes: three fat petals of light on a dark tile, colours add where they overlap | A | yes | the only dark tile, fewest shapes |
| 4 | Peak and hill: one big peak, one round hill held off by a cut, a sun; white on amber | B | yes | the clearest "pictures" sign |
| 5 | Split sunrise: a big sun held off two dunes by a cut, on a pale peach sky | B | yes | coloured glyph on a light tile |
| 6 | Bloom sunrise: the leaf bloom rises as the sun behind one hill, on wine | hybrid | yes | joins the two genres |
| 7 | Four-leaf calyx (a persimmon seen from above) | A | killed | four parts read as a pinwheel count; the leaves crowd into four blobs |
| 8 | Petal fan on a horizon line | hybrid | killed | too near a well-known telecom fan mark; the line is a fourth kind of shape |
| 9 | Striped sun (half disc over thinning bars) | B | killed | bars under 2 px at 48 px; reads as weather, not pictures |
| 10 | Rosette of six rounded prints | A | killed | six round petals on a warm tile sits too near the Samsung flower |

## 3. The six finalists

All: Persimmon #CC4A1E family is the hero hue, warm colours only (amber, apricot, persimmon, ember, rose, wine). No cool note was needed.

| # | Name | Tile | Glyph | Signature |
| --- | --- | --- | --- | --- |
| 1 | Leaf bloom | apricot to persimmon to ember | 5 white leaves, each two circular arcs of different radius, tips turned 26 degrees | the one-way turn and the open five-sided centre |
| 2 | Aperture bloom | white to cream | 7 lens blades tilted 52 degrees off the radius, multiply blend | the seven-sided opening |
| 3 | Three lobes | wine to near black | 3 fat petals, amber, persimmon, rose, screen blend | the bright core where all three meet |
| 4 | Peak and hill | amber to persimmon | rounded peak, round hill at 80% white, sun disc | the 2.5 dp cut that holds the hill off the peak |
| 5 | Split sunrise | pale peach | persimmon sun, apricot back dune, ember front dune (dunes bleed) | the cut that splits the sun from the dunes |
| 6 | Bloom sunrise | wine | amber leaf bloom, persimmon hill | the bloom stands in for the sun and is cut by the hill |

### Scores (playbook section 8, 25 items)

- OWNER-OVERRIDDEN: K3 (no flower, pinwheel or landscape) and K4 (three of four axes from each reference). The owner asked for this genre. The honest axis count is in the distance table.
- Not applicable this round: K18 (contact and cast shadows; the brief bans a shadow on the glyph) and K24 (brand kit, not rebuilt before the pick).
- That leaves 21 items. K16, K17, K20 are read for a flat mark: one gradient direction (light at the top left), no highlights, one material.
- Not measured: K7, K19, K21 were judged by eye (`bt.py` was not run). K2 and K8 had no blind viewer.

| # | Score of 21 | Failed | Weakest point |
| --- | --- | --- | --- |
| 1 Leaf bloom | 21 | none | Nearest of the six to a known icon: a white bloom on a warm tile. Held apart only by petal count, petal shape and hue. |
| 2 Aperture bloom | 19 | K22 (cream tile on a white wallpaper has no edge of its own), K21 (four 30 degree hue families by eye: amber, orange, red, rose) | The colour order has one jump (rose back to amber). Below 36 px the opening closes and it reads as a warm blob. |
| 3 Three lobes | 19 | K22 (dark tile on a black wallpaper), K2 (may be named "tulip" or "flame", not "bloom") | Says "colour" more than "photos". Its themed layer is three separate drops, plainer than the colour icon. |
| 4 Peak and hill | 21 | none | The least ownable: it is the common "image" sign, saved only by colour and the cut. |
| 5 Split sunrise | 20 | K22 (pale tile on white) | The sun is in the foreground layer and the dunes in the background, so launcher parallax can open or close the cut by about 1 dp. |
| 6 Bloom sunrise | 19 | K1 and K10 (two ideas, two focal blobs: bloom and hill) | Busiest of the six. At 24 px the bloom is a star-like dot. |

Measured by the renderer: farthest solid foreground pixel from the centre is 25.5, 23.0, 23.5, 32.1, 20.0 and 26.8 dp (limit 33). The dunes and the hill of 5 and 6 bleed on purpose and sit in the background layer.

## 4. Distance table

Axes: shape, motif, colour logic, composition. "n of 4" counts the axes that differ.

| # | Nearest reference | Shape | Colour | Construction | n of 4 | Why it cannot be mistaken |
| --- | --- | --- | --- | --- | --- | --- |
| 1 | Samsung Gallery (white flower) | 5 pointed leaves, asymmetric, turning; theirs 6 round-ended, symmetric, straight | orange family only; theirs magenta to orange with violet | no centre dot, open centre; theirs a dot | 2 (shape, colour) | Five turning points against six round lobes is visible at 24 px; no magenta anywhere. |
| 2 | Apple Photos | 7 lens blades tilted off the radius; theirs 8 radial capsules | warm half of the wheel only; theirs full rainbow | blades miss the centre and leave an opening; theirs meet at the centre | 2 (shape, colour) | No green, blue or violet, and it spins. Also apart from the Xiaomi editor swirl (8 rainbow blades, white dot). |
| 3 | Apple Photos, dark variant | 3 fat petals; theirs 8 | amber, persimmon, rose on wine; theirs rainbow on black | screen blend (overlaps get lighter); theirs darker | 3 (shape, colour, composition) | Three parts against eight. |
| 4 | OPPO Photos, and the common white-peaks sign | one peak plus a cut round hill; theirs two peaks | white on amber to persimmon; theirs blue with an orange sun | the hill is held off by a cut and is 80% white | 2 (shape, colour) | No blue or violet. Peak plus dome, not two triangles. |
| 5 | OnePlus Gallery | two curved dunes; theirs one flat band | peach, persimmon, ember; theirs two blues and a yellow sun | sun three quarters up and split off by a cut; theirs half sunk with no gap | 3 (shape, colour, composition) | Warm on pale, curved ground, visible gap. |
| 6 | Xiaomi Gallery | one hill and a five-leaf bloom; theirs two dunes and a disc | wine, persimmon, amber; theirs periwinkle and white | bloom cut by the hill | 3 (shape, motif, colour) | The sun is a flower; nothing is blue or white. |

Not used anywhere: a magenta to orange tile with a white six-petal flower, an eight-petal rainbow multiply bloom, a four-colour pinwheel or its colours, a blue or violet tile with white mountains and a dot, a blue sun on a horizon.

## 5. Files and pipeline

- `tools/icon3d/round5.swift`: the renderer. CoreGraphics only, system font only (the numbers on the pick sheet). Every glyph is built from circular arcs and straight lines in the 108 dp canvas; the themed layer is written from the same paths as an Android vector, not traced from pixels.
- `tools/icon3d/round5.sh`: compiles, renders into `tmp/r5/` (untracked) and builds `docs/brand/round5/<n>/` and the pick sheet. Needs `swiftc` and `cwebp`.
- `tools/icon3d/apply.sh <n> [round]`: copies a set into the app. Round defaults to `round5`; `round4` still works.
- Each set: `background.webp` and `foreground.webp` (432 px, lossless), `monochrome.xml`, `icon-512.png` (RGBA, alpha 255, no rounding), `masks.png`, `concept.txt`.
- `masks.png`: seven masks (circle, squircle, rounded square, square, teardrop, flower, cookie) on white, black and a busy wallpaper; then 192, 96, 48 and 24 px; then the themed layer in three tint pairs.
- Pick sheet: the six, numbered; each on a light home screen (squircle mask) and a dark one (circle mask) among eight neutral placeholders.

## 6. Not verified

- Real launcher masks, parallax and themed icons on a device. No phone or emulator was used.
- No blind-viewer naming test and no `bt.py` measurements.
- The store listing was not searched for look-alikes beyond the four reference screenshots.
