# Brand kit

One mark: the Leaf bloom (five white leaves turning on a Persimmon tile). The decision record is `ROUND5.md`; the icon story is `../ICON.md`.

Everything here is generated. Nothing is drawn by hand and nothing is downloaded.

The kit still draws the Leaf bloom. The app itself ships two launcher icons: the dark Bloom sunrise (Ink / Afterglow, the default) and its light sibling (Day / Daybreak, `tools/icon3d/light.sh`), chosen in Settings > Theme and colour > App icon: see `../ICON.md`, "Light and dark".

```
tools/icon3d/apply.sh 1 round5 Persimmon White   # the app's icon layers, icon-512.png, icon-masks.png
tools/icon3d/round5.sh "Photos"                  # this kit (and site/favicon.png, site/logo.png); the name is live text
python3 tools/icon3d/round5-picker.py            # round5-colour-picker.html
```

The app name is a working name. Pass another name to `round5.sh` and every lockup, the brand sheet and the promotional images are redrawn with it. The type is the system font; no font file is bundled.

| File | What it is |
| --- | --- |
| `icon-512.png` | Store icon: 512 px, RGBA, alpha 255, full square |
| `icon-masks.png` | The icon under seven launcher masks, on three wallpapers, at 192, 96, 48 and 24 px, and themed |
| `mark-512.png`, `mark-256.png`, `mark-64.png`, `mark-32.png`, `mark-16.png` | The mark as a squircle on transparent |
| `mark.svg` | The mark as a vector (tile gradient and leaves) |
| `mark-mono.svg`, `mark-mono-light.png`, `mark-mono-dark.png` | The leaves alone in one colour (same paths as the themed icon) |
| `wordmark-light.png`, `wordmark-dark.png` | The name alone, for light and for dark grounds |
| `lockup-horizontal-*.png`, `lockup-stacked-*.png` | Mark and name: `light`, `dark`, `mono-light`, `mono-dark` |
| `brand-sheet.html`, `brand-sheet.png` | One page: mark, sizes, colour, type, lockups, rules |
| `feature-graphic.png` | Store feature graphic, 1024 x 500, 24-bit PNG without alpha |
| `og-image.png` | Link preview, 1200 x 630 |
| `social-1x1.png` | Square image, 1024 x 1024 |
| `readme-header.png` | Banner, 1280 x 320 |
| `site-hero.png` | 1600 x 900 |
| `round5-bloom-white-black.png` | Trial sheet: icon 6 on white and on black (not applied) |
| `round5-spectrum-pair.png` | Trial sheet: icon 6 with the full-wheel bloom as pinned, and two safer palettes (not applied) |
| `round5-colour-picker.html` | The picker: every tile and glyph for icons 1, 2, 4 and 6, with the picks |
| `round5/1`, `round5/2`, `round5/4`, `round5/6` | The four round-5 icons in their round-5 colours, ready for `apply.sh <n>` |
| `PLAYBOOK.md`, `SOURCES.md` | The rules the rounds were judged by, and where they came from |

Colour: Persimmon `#CC4A1E`; tile gradient `#F58B45`, `#D9531F`, `#AE3610`; text on light `#A83E12`; accent on dark `#FFB599`; ink `#1D1B1A`; paper `#FCFAF8`; night `#141312`.

The pictures inside the drawn screens of the promotional images are generated shapes. No photograph and no third-party mark is used.
