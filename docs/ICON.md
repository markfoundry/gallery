# App icon

The icon is the **Leaf bloom**: five white leaves, all turned the same way, around an open centre, on a Persimmon tile. Persimmon `#CC4A1E` is the app's accent, so the icon and the UI share one colour.

**Trial (26 Dec 2026):** the app currently carries **Bloom sunrise, Ink / Afterglow** (`tools/icon3d/apply.sh 6 round5 Ink Afterglow`): a five-leaf bloom in five hues over a persimmon hill on an ink tile. The Leaf bloom below is the previous icon and the brand kit in `docs/brand/` still draws it until the choice is final. To go back: `tools/icon3d/apply.sh 1 round5 Persimmon White`.

Full decision record, with every score and every alternative: `docs/brand/ROUND5.md`. Brand kit: `docs/brand/README.md`.

## Why it looks like this

Four earlier rounds were rejected. The fifth started from what the large phone makers ship for their gallery and photos apps, and wrote down the grammar those icons share:

1. One metaphor in one to three kinds of shape. No scene, no stack of objects, no texture, no outline, no shadow on the glyph.
2. Two genres: a bloom (equal petals round one centre) or a landscape glyph (hills or peaks and one round sun).
3. A tile in one hue family with a wide, smooth gradient, or a near-white tile with a coloured glyph.
4. Exact geometry: arcs of circles, equal angles.
5. It reads at 48 px and as a one-colour mask.

The Leaf bloom follows that grammar and keeps its own shape:

- Five leaves, 72 degrees apart. Each leaf is two circular arcs of different radius, joined by two small arcs, so one side is fuller than the other and the bloom turns. The tip sits 26 degrees ahead of the root.
- The leaves do not meet. The centre stays open and five-sided. There is no centre dot.
- The tile runs from `#F58B45` at the top left through `#D9531F` to `#AE3610` at the bottom right, with a very faint lift at the top left. The leaves are white with a slightly warm root.
- The themed (one-colour) icon is the same five leaves, written from the same paths.

## The pick and its scores

Round 5 drew six marks, the owner kept four, and each of the four was opened up to 35 tiles and up to 19 glyph colourings (2,555 pairs). Every pair was measured for contrast, checked for distance from known icons, and scored out of 100 on seven criteria (legibility at 24 and 48 px, hold on light and dark wallpaper, themed icon, distance, craft, fit with the app, ownability).

| | |
| --- | --- |
| Pair | icon 1 / tile Persimmon / glyph White |
| Contrast, glyph to tile | 3.6:1 |
| Playbook checklist (round-5 first pass) | 21 of 21 applicable items |
| Score | 86 of 100, 10th of 560 unflagged pairs of icon 1 |
| Glyph reach | 25.5 dp from the centre (limit 33 dp) |
| Weakest point | It is the nearest of the picks to a known icon: another maker's white flower on a warm tile. Shape (five pointed turning leaves, open centre) and colour (orange only, no pink or magenta) differ; motif and layout do not. |

It is not the highest raw score. A solid seven-blade mark scored higher and was passed over because it can read as a shutter or a settings cog. That mark and the other picks stay one command away (see below).

## Files

| File | What it is |
| --- | --- |
| `app/src/main/res/mipmap-anydpi/ic_launcher.xml` | Adaptive icon: background, foreground, monochrome. The only launcher icon; the manifest has `android:icon` and no round icon |
| `app/src/main/res/drawable-nodpi/ic_launcher_background.webp` | The tile, 432 px, lossless WebP, opaque |
| `app/src/main/res/drawable-nodpi/ic_launcher_foreground.webp` | The leaves on transparent, 432 px, lossless WebP |
| `app/src/main/res/drawable/ic_launcher_monochrome.xml` | Themed layer, a generated vector |
| `docs/brand/icon-512.png` | Store image: 512 px, RGBA with alpha 255, full square, no rounding |
| `docs/brand/icon-masks.png` | The icon under seven masks, three wallpapers, four sizes, and themed |
| `docs/brand/` | The brand kit |
| `site/index.html`, `site/favicon.png`, `site/logo.png` | The site draws the mark inline as a vector and carries the favicon inline |

## How to regenerate

Needs macOS with `swiftc` and `cwebp`. Nothing is downloaded. Scratch files go to `tmp/r5` (untracked).

```
tools/icon3d/apply.sh 1 round5 Persimmon White   # icon layers, themed layer, icon-512.png, icon-masks.png
tools/icon3d/round5.sh "Photos"                  # brand kit, site favicon and logo, the round5 layer sets
python3 tools/icon3d/round5-picker.py            # docs/brand/round5-colour-picker.html
tmp/r5/round5 check app/src/main/res/drawable-nodpi tmp/r5/check.png   # the shipped layers under masks at 432 to 24 px
```

To switch to another pick: open `docs/brand/round5-colour-picker.html`, choose, press "Copy my pick", and run `tools/icon3d/apply.sh <icon> round5 "<tile>" "<glyph>"`. Then set the same three names in `enum Brand` in `tools/icon3d/round5.swift` and run `tools/icon3d/round5.sh` so the kit follows. Pairs with a red "too close" badge in the picker must not be applied; the script does not stop you.

The site's inline mark and favicon are copied from `docs/brand/mark.svg` and `site/favicon.png` by hand (the page's content policy allows only inline images).

Everything is drawn in `tools/icon3d/round5.swift` with CoreGraphics from circular arcs and straight lines, in the 108 dp adaptive canvas. The launcher shows the centre 72 dp. The type on the kit is the system font.

## History

Round 1 was a flat glyph of a sun over two peaks on the accent colour; it was rejected as generic. Round 2 moved to lit, rendered objects (a stack of prints, a glass orb, a persimmon with a lens, a curled print); the orb shipped for a short time and all four were rejected. Round 3 kept the rendering and looked for an ownable subject: a persimmon fruit on an indigo tile shipped, beside a moth, a stamp, a folded-paper fruit and a lifted tile. Round 4 spread six more rendered ideas over three families (glass shapes, single prints, the fruit again) and was rejected as stock-like. Round 5 dropped rendering and the earlier ban on blooms and landscapes, studied the shipped icons of the large makers, drew six flat marks from exact geometry, narrowed them to four, explored colour, and ended with the Leaf bloom on Persimmon. The files of the rejected rounds are not kept in the tree; git history has them.

## Not verified

- Real launcher masks, parallax and the themed icon on a device. No phone or emulator was used for this icon; the masks were drawn by the renderer.
- A search of the store for look-alikes beyond the reference screenshots used in round 5.
