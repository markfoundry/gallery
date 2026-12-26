# Round 5: decision record

Written 2026-12-25. Rounds 1 to 4 were rejected; round 4 for looking like glossy stock renders. The owner asked for what the large phone makers ship. Round 5 dropped the scene renders and the round-3 ban on blooms and landscapes, and drew flat, soft-gradient marks from exact geometry.

**Final icon: icon 1, Leaf bloom, tile Persimmon, glyph White.** It is applied to the app. The other picks stay reachable: open `docs/brand/round5-colour-picker.html` and run `tools/icon3d/apply.sh <n> round5 <tile> <glyph>`.

What happened, in order: six marks were drawn (sections 1 to 4); the owner kept icons 1, 2, 4 and 6 and dropped 3 and 5 (numbers were kept); the four were opened up to five colour systems and every pair was scored and checked for distance (section 5); the choice was made (5.5). The files of icons 3 and 5 and of the earlier rounds were removed from the repository; git history has them.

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

Sketch sheet (untracked, rebuilt by `tools/icon3d/round5.sh`): `tmp/r5/ideas.png`.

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

## 5. Colour systems, scores and the picks

After the first pick sheet the owner asked for colour options, then for a much wider range (solids, gradients, multicolour like the big photo apps) and for a decision. Picker: `docs/brand/round5-colour-picker.html`, which opens on the picks.

### 5.1 Five systems

A colour option is a pair: one tile (background layer) and one glyph (foreground layer), and any tile goes with any glyph. The style of a pair follows from the two:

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

### 5.2 Contrast

Mean WCAG-style ratio, pixel by pixel, between the glyph as seen and the tile under it. "Low" is under 3:1 for one-hue glyphs and under 2:1 for multicolour glyphs (a many-coloured glyph is also told apart by hue; a yellow leaf on white is pale in any multicolour icon).

### 5.3 Distance, judged per pair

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

### 5.4 Scoring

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

### 5.5 The decision

**Final: icon 1, tile Persimmon, glyph White.** It was the designer's choice and the coordinator confirmed it on the owner's behalf; the owner may still override with one line. The tile is the app's own accent, so the icon and the UI are one colour. Five turning leaves stay clear at 24 px (3.6:1), the themed icon is the same shape, and the tile holds on light, dark and busy wallpapers. Weakest point: of all the picks it is the nearest to a known icon, the Samsung white flower. Shape and colour differ; motif and layout do not. It is not the highest raw score: the solid alternate is.

Alternates, kept in the picker:
- Solid: icon 2, tile Flat Persimmon, glyph Flat Cream. Flat on flat, the most ownable shape of the four, themed icon identical. Weakest point: it can read as a shutter or a settings cog before it reads as photos.
- Multicolour: icon 1, tile White, glyph Dusk. Five leaves from amber through rose to blue on white. Weakest point: no tile edge on a white wallpaper, and the amber leaf is pale at 24 px.
- Top three per icon. Icon 1: Persimmon / White; White / Dusk; Wine / Sunset. Icon 2: Flat Persimmon / Flat Cream; Cream / Warm; Ink / Glow. Icon 4: Persimmon / White; Forest / Sunset; Black / Warm. Icon 6: Wine / Amber; Ink / Warm; Flat Persimmon / Flat Cream.

### 5.6 Picker

Opens on Picks (designer's choice, two runners-up, top three per icon, each with style, contrast, score and distance tags; click one to open it). Explore has the icon tabs, style chips (All, Solid, Gradient, Multicolour, Tonal, Dark) that filter the tile and glyph swatches, masks, wallpapers, home screen, sizes, themed icon, badges, Surprise me (unflagged and not low only), pin and compare, Copy my pick, and the keyboard. A page theme switch (Auto, Light, Dark) was added.

### 5.7 Not verified

- Real launcher masks, parallax and themed icons on a device. No phone or emulator was used in this round.
- No blind-viewer naming test and no `bt.py` measurements; the store listing was not searched for look-alikes beyond the four reference screenshots.
- The picker was rendered in headless Chrome from a file URL with the network blocked: Picks in light and dark, Explore in light and dark, no page errors. A scripted run clicked a pick, Pin, the Solid chip, Surprise me 500 times (never a flagged or low pair), the arrow and number keys, a pin's remove button, mask, wallpaper, theme and Copy. In headless Chrome the clipboard is not reachable, so Copy took its fallback and showed the text; a real clipboard write was not seen. Safari and Firefox were not run.
- Scores: the four judgement criteria were set by one person and not checked by a second viewer.

## 6. Trial: Bloom sunrise on white and on black

After the final icon was applied the owner leaned towards icon 6 and asked to see it once on a white and on a black ground, with the bloom and the hill coloured for each. This is a trial. Nothing is applied; the app's icon is still icon 1.

Sheet: `docs/brand/round5-bloom-white-black.png`. The same eight pairs are a group on the picker's Picks view. To try one: `tools/icon3d/apply.sh 6 round5 "<tile>" "<glyph>"`.

The geometry of icon 6 is unchanged (bloom, hill, the 2.4 dp cut, hill in the background layer). Only colour was designed: eight new tiles that each carry their own hill, and six bloom colourings (Ember, Wine, Rosehip for white grounds; Amber glow, Flame, Rose glow for black). The pair of 7 shares one persimmon hill. The new tiles and glyphs are also available to the other icons in the picker, where the tiles are plain white or black.

| # | Pair | Contrast | Score | Rank in icon 6 | Weakest point |
| --- | --- | ---: | ---: | ---: | --- |
| 1 | Porcelain / Ember | 4.4 | 84.6 | 98 of 1000 | Two hues (wine and persimmon) on white is the busiest of the white set. |
| 2 | Linen / Wine | 8.0 | 76.4 | 406 of 1000 | The pale hill gives the tile the weakest edge on a white wallpaper. |
| 3 | Chalk / Rosehip | 3.3 | 85.7 | 78 of 1000 | The ink hill is heavy and the bloom has the lowest contrast of the set. |
| 4 | Onyx / Amber glow | 13.1 | 78.6 | 304 of 1000 | The dark hill fades on a black wallpaper, so only the bloom is left. |
| 5 | Jet / Flame | 11.2 | 76.3 | 418 of 1000 | On a black wallpaper the tile has no edge at all; the hill carries the shape. |
| 6 | Coal / Rose glow | 9.5 | 78.1 | 331 of 1000 | No Persimmon anywhere, so it is the furthest from the app's accent. |
| 7 light | Day / Ember | 4.4 | 80.1 | 234 of 1000 | Hill and bloom share one hue, so it leans on lightness alone. |
| 7 dark | Night / Amber glow | 13.2 | 84.0 | 114 of 1000 | The bloom changes colour between the halves; the hill is what ties them. |

All blooms are warm and in one hue family, so none of the eight carries a distance flag: a white tile with a many-coloured flower would be near the big photo apps, and these are not that.

By eye: for white, 7 light (Day / Ember); for black, 7 dark (Night / Amber glow). The pair reads as one icon in two modes because the hill is the same shape and the same colour in both. Android has no separate light and dark launcher icon, so a pair can only ship as one of the two, or as a user-selectable alternate icon, which the app does not have.

Pairs in the picker after this trial: 3,913, of which 360 are flagged too close. The earlier counts in section 5 are from before the trial tiles were added.

## 7. Trial: the two pinned full-wheel pairs and a safer sibling of each

The owner pinned icon 6 / Ink / Spectrum and icon 6 / Day / Spectrum in the picker and asked to try them. Both carry the "too close" flag. This is a trial. Nothing is applied; the app's icon is still icon 1.

Sheet: `docs/brand/round5-spectrum-pair.png` (A and B as pinned, then A2 and B2). The four are also a group on the picker's Picks view. To try one: `tools/icon3d/apply.sh 6 round5 "<tile>" "<glyph>"`.

| # | Pair | Contrast | Score | Flag | Weakest point |
| --- | --- | ---: | ---: | --- | --- |
| A, as pinned | Ink / Spectrum | 6.2 | 75.9 | too close | Flagged: red, yellow, green, blue, violet in wheel order round a centre is the colour logic of the big photo apps. |
| B, as pinned | Day / Spectrum | 2.5 | 67.4 | too close | Flagged, and the nearest of the four: full wheel on a white tile is exactly where the two biggest photo icons sit. |
| A2, safer | Ink / Afterglow | 7.6 | 83.3 | note | The tile has little edge on a black wallpaper; the hill and bloom carry it. |
| B2, safer | Day / Daybreak | 3.2 | 77.1 | note | The amber leaf is the palest part on white, and a white tile has no edge on a white wallpaper. |

**What the flag means.** Spectrum puts red, amber, green, blue and violet on the five leaves in wheel order. Known icons that do the same: Google Photos (four-colour pinwheel on white), Apple Photos (eight overlapping petals over the whole wheel on white) and the rainbow variant of Samsung Gallery (a many-coloured flower). Against them, on four axes:

- Shape: differs (five separate turning leaves, not half discs or overlapping ovals).
- Motif: the same (petals round an open centre). The hill adds something, but the bloom is what is read at 48 px.
- Colour logic: the same (one hue per petal, the full wheel in order, with the red, yellow, green and blue of the best known one).
- Composition: differs (bloom off centre above a hill, not centred alone). On Day the white ground is the same as theirs; on Ink it is not.

So A (Ink) differs on 2 of 4 with a different ground, and B (Day) on 2 of 4 with the same ground: B is the nearest thing in the picker to those icons. The risk is not that it is a copy, since no shape is taken. The risk is a first glance on a store listing or a home screen: a many-coloured flower on white says "the photos app from the phone maker", which can read as imitation in a store review, bring user confusion, and makes the icon hard to own. This is a design judgement, not legal advice.

**The safer siblings.** Same tile, same geometry, five hues over about 205 degrees of the wheel (amber round through red and violet to blue), uneven steps, no green and no pure yellow, and no leaf in the hill's persimmon. Afterglow is tuned light for black tiles, Daybreak deep for white tiles. Both are icon 6 only. They differ on 3 of 4 axes (shape, colour logic, composition) and carry a note, not a flag.

By eye: A2 (Ink / Afterglow). It keeps the many-coloured look the owner pinned, has the highest contrast and score of the four, and the dark ground is one more step away from the white-tile photo icons. B2 is the pick if the tile must be white.

**26 Dec 2026:** A2 (Ink / Afterglow) is the app's icon, and B2 (Day / Daybreak) shipped as its light sibling: the app now has a user-selectable alternate launcher icon (`docs/ICON.md`, "Light and dark"), which section 6 said it did not have.

Scoring change made here: a pair flagged too close now gets 0.25 on the distance criterion (before, the flag only kept it out of the ranking), so flagged scores in the picker are lower than in section 5. Pairs after this trial: 3,999, of which 360 are flagged.
