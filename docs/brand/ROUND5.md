# Round 5: icons in the grammar of the shipped gallery icons

Written 2026-12-25. Rounds 1 to 4 were rejected; round 4 for looking like glossy stock renders. The owner asked for what the large phone makers ship. This round drops the scene renders and the round-3 ban on blooms and landscapes, and draws six flat, soft-gradient marks from exact geometry.

Pick sheet: `docs/brand/round5-pick-sheet.png`. Sets: `docs/brand/round5/<1-6>/`. Nothing is applied to the app. After the owner picks: `tools/icon3d/apply.sh <n>`.

Update, same day: the owner kept icons 1, 2, 4 and 6 (numbers unchanged) and dropped 3 and 5. Colour options for the four are in section 7, and the picker is `docs/brand/round5-colour-picker.html` (open it by double click; it needs no network).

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

## 7. Colour options for icons 1, 2, 4 and 6

Superseded in part by section 8 (same day): the tile and glyph lists grew, the White and Ink glyphs of icon 2 are now called Tint and Shade, and contrast is now measured pixel by pixel, so the numbers in 7.3 are the earlier ones. The method and the distance notes still hold.

Icons 3 and 5 are dropped. Their files stay in `docs/brand/round5/3` and `/5` but nothing new is built from them.

The adaptive icon is two layers, so a colour option is a pair: one tile (background layer) and one glyph (foreground layer). Any tile goes with any glyph. Each palette was set by hand (gradient stops, glyph ends, overlap blend); none is a hue rotation of another.

Picker: `docs/brand/round5-colour-picker.html`. One file, images embedded, no network. It stacks the two layers under a mask the way a launcher does (centre 72 dp of 108 dp), and shows a home screen, 192 / 96 / 48 / 24 px, the themed layer, the contrast number, distance notes, a compare strip and a "Copy my pick" line such as `icon 1 / tile Amber / glyph Cream`.

Apply a pair after the pick: `tools/icon3d/apply.sh 1 round5 Amber Cream`.

### 7.1 Tiles (nine, shared by all four icons)

Stops are top left, middle, bottom right. Icon 6 also draws its hill on the tile, so each tile carries a hill colour.

| Tile | Stops | Hill on icon 6 | Note |
| --- | --- | --- | --- |
| Persimmon | F58B45, D9531F, AE3610 | dark ember | the accent; round-5 tile of icon 1 |
| Amber | FFC860, F59C26, D87210 | persimmon | light, so pale glyphs fade on it |
| Coral | FF9C7C, EE6248, C53D2C | deep red | red-orange, no pink or magenta stop |
| Wine | 7A2E44, 4C1B2C, 2A1019 | persimmon | round-5 tile of icon 6 |
| Cocoa | 8C5C46, 643C2B, 402319 | apricot | the ninth, a calm brown |
| Forest | 417C58, 25593E, 123524 | amber | the one green |
| Teal | 2FA39A, 127A76, 07524F | pale mint | the one cool tile, see 7.4 |
| Ink | 3C3533, 201C1B, 0F0D0C | persimmon | warm near black |
| Cream | FFFEFB, FBF1E6, F4E1CF | persimmon | round-5 tile of icon 2 |

Left out on purpose: any pink, magenta, blue or violet tile.

### 7.2 Glyphs

- Icons 1, 4 and 6: White, Cream, Amber, Persimmon, Ink, Sunset. The first five are one colour with a deep end and a light end. Sunset is three warm tones: on icons 1 and 6 each leaf runs persimmon, orange, pale gold from root to tip; on icon 4 the peak is cream, the hill amber, the sun gold.
- Icon 2: Warm, Glow, White, Amber, Persimmon, Ink. Warm is the round-5 set of seven warm blades, multiplied, so overlaps go deeper (made for light tiles, holds on dark). Glow uses the same seven hues a step deeper with screen blending, so overlaps go lighter (made for dark tiles). White and Ink are 50% blades that stack. Amber and Persimmon are one hue, multiplied.
- No glyph uses green, blue or violet, so no pair is a rainbow.

### 7.3 Contrast of every pair

WCAG-style ratio between the mean colour of the glyph as seen and the mean colour of the tile under it, inside the visible 72 dp. "low" is under 3:1 and gets a warning in the picker. "x" marks a pair that must not ship (7.4). The number is a guide: for the many-coloured blades of icon 2 a mean colour understates how well the mark reads, so Cream with Warm (2.5) is the round-5 look and reads fine at 48 px.

**Icon 1, Leaf bloom** (glyph across, tile down)

| Tile | White | Cream | Amber | Persimmon | Ink | Sunset |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Persimmon | 3.6 | 3.3 | 2.4 low | 1.1 low | 4.1 | 1.7 low |
| Amber | 2.0 low | 1.8 low | 1.3 low | 1.6 low | 7.2 | 1.1 low |
| Coral | x 3.0 low | x 2.7 low | 1.9 low | 1.1 low | 5.0 | 1.4 low |
| Wine | 12.2 | 11.0 | 7.9 | 3.7 | 1.2 low | 5.6 |
| Cocoa | 8.2 | 7.5 | 5.4 | 2.5 low | 1.8 low | 3.8 |
| Forest | 7.2 | 6.5 | 4.7 | 2.2 low | 2.0 low | 3.3 |
| Teal | 4.6 | 4.2 | 3.0 | 1.4 low | 3.2 | 2.1 low |
| Ink | 14.8 | 13.4 | 9.7 | 4.5 | 1.0 low | 6.8 |
| Cream | 1.1 low | 1.0 low | 1.4 low | 3.0 | 13.6 | 2.0 low |

**Icon 2, Aperture bloom** (glyph across, tile down)

| Tile | Warm | Glow | White | Amber | Persimmon | Ink |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Persimmon | 1.3 low | 1.8 low | 2.4 low | 2.3 low | 1.4 low | 2.7 low |
| Amber | 1.3 low | 1.0 low | 1.6 low | 1.3 low | 1.3 low | 3.6 |
| Coral | 1.1 low | 1.5 low | 2.1 low | 1.9 low | 1.1 low | 3.0 low |
| Wine | 4.5 | 6.0 | 6.1 | 7.8 | 4.7 | 1.2 low |
| Cocoa | 3.1 | 4.1 | 4.6 | 5.3 | 3.1 | 1.6 low |
| Forest | 2.7 low | 3.6 | 4.2 | 4.6 | 2.7 low | 1.8 low |
| Teal | 1.7 low | 2.3 low | 2.9 low | 2.9 low | 1.8 low | 2.4 low |
| Ink | 5.5 | 7.4 | 7.2 | 9.5 | 5.7 | 1.1 low |
| Cream | 2.5 low | 1.9 low | 1.1 low | 1.5 low | 2.5 low | 4.8 |

**Icon 4, Peak and hill** (glyph across, tile down)

| Tile | White | Cream | Amber | Persimmon | Ink | Sunset |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Persimmon | 3.5 | 3.2 | 2.3 low | 1.1 low | 3.8 | 2.9 low |
| Amber | 2.0 low | 1.8 low | 1.3 low | 1.5 low | 6.5 | 1.6 low |
| Coral | 2.9 low | 2.6 low | 1.9 low | 1.1 low | 4.6 | 2.4 low |
| Wine | 11.5 | 10.5 | 7.6 | 3.6 | 1.2 low | 9.6 |
| Cocoa | 7.9 | 7.2 | 5.2 | 2.5 low | 1.7 low | 6.6 |
| Forest | 7.0 | 6.3 | 4.6 | 2.2 low | 1.9 low | 5.7 |
| Teal | 4.5 | 4.1 | 3.0 low | 1.4 low | 3.0 | 3.7 |
| Ink | 13.9 | 12.6 | 9.1 | 4.3 | 1.0 low | 11.6 |
| Cream | 1.1 low | 1.0 low | 1.4 low | 2.9 low | 12.0 | 1.2 low |

**Icon 6, Bloom sunrise** (glyph across, tile down)

| Tile | White | Cream | Amber | Persimmon | Ink | Sunset |
| --- | ---: | ---: | ---: | ---: | ---: | ---: |
| Persimmon | 3.6 | 3.2 | 2.3 low | 1.1 low | 4.1 | 1.6 low |
| Amber | 2.0 low | 1.8 low | 1.3 low | 1.6 low | 7.2 | 1.1 low |
| Coral | 2.9 low | 2.7 low | 1.9 low | 1.1 low | 5.0 | 1.3 low |
| Wine | 12.1 | 10.9 | 7.8 | 3.7 | 1.2 low | 5.5 |
| Cocoa | 8.2 | 7.4 | 5.3 | 2.5 low | 1.8 low | 3.7 |
| Forest | 7.1 | 6.5 | 4.6 | 2.2 low | 2.0 low | 3.2 |
| Teal | 4.6 | 4.1 | 3.0 low | 1.4 low | 3.2 | 2.1 low |
| Ink | 14.7 | 13.3 | 9.5 | 4.5 | 1.0 low | 6.7 |
| Cream | 1.1 low | 1.0 low | 1.4 low | 3.0 | 13.6 | 2.0 low |

### 7.4 Distance, per tile

| Tile | Icon 1 | Icon 2 | Icon 4 | Icon 6 |
| --- | --- | --- | --- | --- |
| Persimmon, Amber | With White or Cream: nearest is the Samsung flower. Apart by five turning leaves, open centre, no magenta. Note in the picker. | clear | clear | clear |
| Coral | With White or Cream: FLAGGED, do not ship. A pale flower on a red to orange tile is the Samsung flower's look (its flat red variant most of all). Other glyphs are clear but low in contrast. | clear | clear (red tile, not blue) | clear |
| Wine, Cocoa, Forest, Ink | clear | clear; on Ink it is a warm bloom on black, three hues short of the Apple dark icon and with an open centre | clear | clear |
| Teal | clear of the references. Same hue family as the Verdigris family mark (K5). | same K5 note | With White or Cream: pale peaks on a cool tile. Teal (hue about 177) is about 50 degrees from the OPPO and Xiaomi blues and violets, and the mark is one peak and a cut hill. Note in the picker, not flagged. Same K5 note. | same K5 note |
| Cream | clear | With Warm or Glow: nearest is Apple Photos. Apart by seven tilted blades, open centre, warm colours only. Note in the picker. | clear | clear |

Flagged pairs (do not ship): icon 1 on Coral with White, and icon 1 on Coral with Cream. The picker shows them with a red badge and adds "(flagged: too close)" to the copied text.

### 7.5 Weakest pairs

- Same-family pairs vanish: Persimmon or Sunset glyphs on Persimmon, Amber and Coral tiles (1.1 to 1.7), Ink on Ink or Wine (1.0 to 1.2), White or Cream on Cream (1.0 to 1.1).
- Amber tile: only the Ink glyph passes 3:1.
- Icon 2 on the warm tiles (Persimmon, Amber, Coral): every blade set is under 3:1 except Ink.
- Teal with Persimmon or Sunset glyphs: red-orange on blue-green of the same lightness vibrates (1.4 to 2.1).

### 7.6 Files

- `tools/icon3d/round5.swift`: `combos [px] <outDir>` writes every tile and glyph layer, `combos.json` (contrast of every pair) and one look sheet per icon; `pair <n> <tile> <glyph> <outDir>` writes one pair.
- `tools/icon3d/round5-picker.py` and `round5-picker.template.html`: build the picker. `python3 tools/icon3d/round5-picker.py`.
- `tools/icon3d/apply.sh <n> round5 <tile> <glyph>`: renders the pair and copies it into the app. Names are not case sensitive. The themed layer does not change with colour.

### 7.7 Not verified

- Real launcher masks and parallax. With parallax the two layers shift against each other; on icon 6 the cut between bloom and hill can open or close by about 1 dp.
- The picker was rendered in headless Chrome from a file URL with the network blocked (two states, no console errors). Its dark page theme, Safari and Firefox were not rendered. The clipboard button was not clicked in a real browser; the pick text is always shown on screen as well.

## 8. Colour systems, scores and the picks

The owner asked for a much wider colour range (solids, gradients, multicolour like the big photo apps) and for a decision. Picker: `docs/brand/round5-colour-picker.html`, which now opens on the picks.

### 8.1 Five systems

A pair is still one tile (background layer) and one glyph (foreground layer), and any tile goes with any glyph. The style of a pair follows from the two:

| Style | Tile | Glyph |
| --- | --- | --- |
| Solid | one flat colour (10 hues, plus White, Paper, Mist, Black) | one flat colour (Flat White, Flat Cream, Flat Amber, Flat Persimmon, Flat Ink). No gradient anywhere. |
| Gradient | 2 to 3 stops, light top left to deep bottom right | one hue with a soft gradient (White, Cream, Amber, Persimmon, Ink, Sunset), or a flat one |
| Multicolour | white, cream, light grey or near black; or a three-hue tile | each part its own hue (six named palettes); or a pale glyph on a three-hue tile |
| Tonal | any coloured tile | Tint (white at part strength) or Shade (ink at part strength), so the glyph is a lighter or darker tone of the tile's own hue |
| Dark | Ink, Black, Midnight | any light or luminous glyph |

Tiles (35):
- Gradient (15): Persimmon, Amber, Coral, Ember, Dusk, Blush, Orchid, Plum, Sky, Ocean, Teal, Meadow, Forest, Cocoa, Wine. Dusk (persimmon to violet), Ember (amber to crimson) and Ocean (cyan to indigo) are the two-hue diagonals.
- Solid (10): Flat Persimmon (the accent itself, CC4A1E), Flat Amber, Flat Coral, Flat Rose, Flat Violet, Flat Blue, Flat Sky, Flat Teal, Flat Green, Flat Wine.
- Multi (3): Aurora (green, blue, violet), Sorbet (amber, coral, magenta), Nebula (blue, violet, pink).
- Neutral (4): White, Paper, Mist (flat), Cream (gradient).
- Dark (3): Ink (gradient), Black (flat), Midnight (navy gradient).

Glyphs: 19 for icons 1, 4 and 6; 16 for icon 2.
- Multicolour palettes: Warm (amber to rose, the round-5 set), Citrus (yellow, orange, lime), Garden (green through yellow to pink), Dusk (amber through rose to blue), Candy (pastel full wheel), Spectrum (full wheel). On icons 1 and 6 each leaf has its own hue; on icon 4 the peak, hill and sun; on icon 2 the seven translucent blades multiply where they cross. Icon 2 also has Glow (warm, lighter where blades cross, for dark tiles).
- Icon 2 flat glyphs use its themed shape (seven separate blades round the opening), because stacked blades in one flat colour would merge into a blob.
- Icon 6 puts its hill on the tile: a darker shade of the tile on coloured tiles, persimmon on neutral and dark ones.

Every palette was set by hand. Nothing is a hue rotation.

### 8.2 Contrast

Mean WCAG-style ratio, pixel by pixel, between the glyph as seen and the tile under it. "Low" is under 3:1 for one-hue glyphs and under 2:1 for multicolour glyphs (a many-coloured glyph is also told apart by hue; a yellow leaf on white is pale in any multicolour icon).

### 8.3 Distance, judged per pair

Rule for this round: a pair may ship if at least 2 of the 4 axes (shape, motif, colour logic, composition) differ from the nearest known icon. Pairs that fail are flagged "too close": they stay selectable in the picker with a red badge, they are never in the picks, and "Surprise me" never lands on them.

| Icon | Too close | Why |
| --- | --- | --- |
| 1 | pale glyph (White, Cream, Flat White, Flat Cream, Tint) on Coral, Flat Coral, Blush, Flat Rose, Sorbet, Dusk, Ember | a pale flower on a pink or red to orange tile is the Samsung flower |
| 1 | Spectrum or Candy on any tile | the whole colour wheel split over petals is the Samsung rainbow variant and Google Photos territory |
| 2 | Spectrum, Candy or Dusk on any tile | overlapping petals across (nearly) the whole wheel is Apple Photos |
| 4 | pale glyph on Sky, Ocean, Orchid, Flat Blue, Flat Sky, Flat Violet, Nebula | pale or tone-on-tone peaks on blue or violet is Xiaomi and OPPO |
| 6 | Amber, Flat Amber, Sunset, Citrus, Cream, Flat Cream on Sky, Ocean, Flat Blue, Flat Sky | a yellow sun on a blue horizon is OnePlus |
| 6 | Spectrum on any tile | red, yellow, green and blue parts lean on Google Photos |

Notes (allowed, shown as a grey badge): icon 1 pale on the persimmon and amber tiles (nearest Samsung); icon 1 and icon 2 part-wheel palettes on neutral or dark tiles (nearest Samsung rainbow, Google, Apple); icon 4 pale on Midnight, Plum, Aurora, Teal; icon 6 other glyphs on blue tiles; Candy on icon 6; anything on Teal or Flat Teal (the Verdigris family mark, K5).

`apply.sh` does not block a flagged pair. Do not apply one.

### 8.4 Scoring

Every pair gets 0 to 100 from seven criteria (weights in `tools/icon3d/round5-picker.py`):

| Criterion | Weight | How it is set |
| --- | ---: | --- |
| Contrast and 24 / 48 px legibility | 25 | measured contrast (full marks from 3.5:1), times a per-icon factor for how the shape survives small sizes |
| Holds on light and dark wallpaper | 15 | measured: tile mean luminance against white and against black |
| Themed icon | 10 | per icon, by eye |
| Distance | 15 | axes that differ from the nearest known icon, less for a pair with a note |
| Craft and finish | 15 | by eye, per tile kind and glyph kind, and per palette |
| Fit with the app | 10 | a Persimmon touch in the tile, the glyph or the hill |
| Ownability | 10 | per icon, by eye |

Three criteria are measured or rule-based and four are judgement, so the score orders the field; it does not decide. The picks were chosen by eye among high scorers, one style each where that shows a real alternative. Where a pick ranks low, the table says so: the multicolour picks on white tiles lose the whole wallpaper criterion (a white tile has no edge on a white wallpaper) and carry a distance note.

Pairs: 2555 in all (icon 1: 665, icon 2: 560, icon 4: 665, icon 6: 665). Flagged too close: 304. With a distance note: 309. Low contrast: 1456. Neither flagged nor low: 963.

| Style | Pairs | Too close | Low contrast | Best score |
| --- | ---: | ---: | ---: | ---: |
| Solid | 260 | 14 | 141 | 89.5 |
| Gradient | 900 | 54 | 513 | 90.0 |
| Multicolour | 1019 | 224 | 593 | 88.5 |
| Tonal | 256 | 12 | 188 | 87.0 |
| Dark | 120 | 0 | 21 | 87.8 |

**Picks, with score and rank among the unflagged pairs of the same icon**

| Pick | Pair | Style | Contrast | Score | Rank in icon | Rank in icon and style |
| --- | --- | --- | ---: | ---: | ---: | ---: |
| Designer's choice | icon 1 / Persimmon / White | Gradient | 3.6 | 85.5 | 10 of 560 | 9 of 234 |
| Runner-up, solid | icon 2 / Flat Persimmon / Flat Cream | Solid | 4.1 | 89.5 | 2 of 455 | 2 of 65 |
| Runner-up, multicolour | icon 1 / White / Dusk | Multicolour | 3.1 | 67.5 | 342 of 560 | 90 of 174 |
| Icon 1, top 1 | icon 1 / Persimmon / White | Gradient | 3.6 | 85.5 | 10 of 560 | 9 of 234 |
| Icon 1, top 2 | icon 1 / White / Dusk | Multicolour | 3.1 | 67.5 | 342 of 560 | 90 of 174 |
| Icon 1, top 3 | icon 1 / Wine / Sunset | Gradient | 5.8 | 84.0 | 19 of 560 | 13 of 234 |
| Icon 2, top 1 | icon 2 / Flat Persimmon / Flat Cream | Solid | 4.1 | 89.5 | 2 of 455 | 2 of 65 |
| Icon 2, top 2 | icon 2 / Cream / Warm | Multicolour | 2.6 | 65.7 | 294 of 455 | 82 of 167 |
| Icon 2, top 3 | icon 2 / Ink / Glow | Multicolour | 7.7 | 69.5 | 198 of 455 | 43 of 167 |
| Icon 4, top 1 | icon 4 / Persimmon / White | Gradient | 3.5 | 88.0 | 1 of 630 | 1 of 236 |
| Icon 4, top 2 | icon 4 / Forest / Sunset | Gradient | 5.8 | 88.0 | 4 of 630 | 4 of 236 |
| Icon 4, top 3 | icon 4 / Black / Warm | Multicolour | 7.4 | 74.0 | 163 of 630 | 27 of 244 |
| Icon 6, top 1 | icon 6 / Wine / Amber | Gradient | 7.9 | 89.2 | 6 of 606 | 6 of 238 |
| Icon 6, top 2 | icon 6 / Ink / Warm | Multicolour | 7.1 | 88.5 | 14 of 606 | 1 of 210 |
| Icon 6, top 3 | icon 6 / Flat Persimmon / Flat Cream | Solid | 4.0 | 88.5 | 10 of 606 | 2 of 61 |

**Ten highest scores per icon (unflagged)**

- Icon 1: Plum / Sunset 90; Cocoa / Sunset 90; Forest / Sunset 90; Persimmon / Ink 87; Flat Persimmon / Flat Ink 86; Ember / Ink 86; Plum / Amber 86; Forest / Amber 86; Cocoa / Amber 86; Persimmon / White 86
- Icon 2: Flat Persimmon / Flat White 90; Flat Persimmon / Flat Cream 90; Persimmon / Flat White 88; Persimmon / Flat Cream 87; Flat Persimmon / Flat Ink 87; Ember / Flat White 86; Persimmon / Flat Ink 86; Ember / Flat Ink 85; Dusk / Flat White 84; Dusk / Flat Cream 84
- Icon 4: Persimmon / White 88; Dusk / Sunset 88; Plum / Sunset 88; Forest / Sunset 88; Cocoa / Sunset 88; Flat Persimmon / Flat White 87; Flat Persimmon / Flat Cream 87; Orchid / Sunset 87; Persimmon / Flat White 86; Persimmon / Ink 85
- Icon 6: Persimmon / White 89; Plum / Sunset 89; Cocoa / Sunset 89; Wine / White 89; Wine / Cream 89; Wine / Amber 89; Wine / Persimmon 89; Wine / Sunset 89; Flat Persimmon / Flat White 88; Flat Persimmon / Flat Cream 88

**Too close, by rule**

- 35 pairs: Too close to a known icon: Samsung Gallery (a pale flower on a pink or red to orange tile). Not in the picks.
- 105 pairs: Too close to known icons: a full colour wheel split over the petals is the Samsung Gallery rainbow variant and Google Photos territory. Not in the picks.
- 105 pairs: Too close to a known icon: Apple Photos (overlapping petals across the whole colour wheel). Not in the picks.
- 35 pairs: Too close to known icons: Xiaomi Gallery and OPPO Photos (pale or tone-on-tone peaks on a blue or violet tile). Not in the picks.
- 24 pairs: Too close to a known icon: OnePlus Gallery (a yellow sun on a blue horizon). Not in the picks.

### 8.5 The decision

**Designer's choice: icon 1, tile Persimmon, glyph White.** The tile is the app's own accent, so the icon and the UI are one colour. Five turning leaves stay clear at 24 px (3.6:1), the themed icon is the same shape, and the tile holds on light, dark and busy wallpapers. Weakest point: of all the picks it is the nearest to a known icon, the Samsung white flower. Shape and colour differ; motif and layout do not. It is not the highest raw score: the solid runner-up is.

**Runner-up, solid: icon 2, tile Flat Persimmon, glyph Flat Cream.** Flat on flat, the most ownable shape of the four, themed icon identical. Weakest point: it can read as a shutter or a settings cog before it reads as photos.

**Runner-up, multicolour: icon 1, tile White, glyph Dusk.** Five leaves from amber through rose to blue on white. Weakest point: no tile edge on a white wallpaper, and the amber leaf is pale at 24 px. It scores low for those reasons and is still the truest answer to "multicolour like the big photo apps".

Top three per icon:
- Icon 1: Persimmon / White; White / Dusk; Wine / Sunset.
- Icon 2: Flat Persimmon / Flat Cream; Cream / Warm; Ink / Glow.
- Icon 4: Persimmon / White; Forest / Sunset; Black / Warm.
- Icon 6: Wine / Amber; Ink / Warm; Flat Persimmon / Flat Cream.

### 8.6 Picker

Opens on Picks (designer's choice, two runners-up, top three per icon, each with style, contrast, score and distance tags; click one to open it). Explore has the icon tabs, style chips (All, Solid, Gradient, Multicolour, Tonal, Dark) that filter the tile and glyph swatches, masks, wallpapers, home screen, sizes, themed icon, badges, Surprise me (unflagged and not low only), pin and compare, Copy my pick, and the keyboard. A page theme switch (Auto, Light, Dark) was added.

### 8.7 Not verified

- Real launcher masks and parallax.
- The picker was rendered in headless Chrome from a file URL with the network blocked: Picks in light and dark, Explore in light and dark, no page errors. A scripted run clicked a pick, Pin, the Solid chip, Surprise me 500 times (never a flagged or low pair), the arrow and number keys, a pin's remove button, mask, wallpaper, theme and Copy. In headless Chrome the clipboard is not reachable, so Copy took its fallback and showed the text; a real clipboard write was not seen. Safari and Firefox were not run.
- Scores: the four judgement criteria were set by one person and not checked by a second viewer.
