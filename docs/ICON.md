# App icon: Kaki

The app icon and logo mark is **Kaki**: a squat persimmon with a flat leaf cap and one round camera lens on its front. It replaces "Horizon" (two peaks and a sun), which read as the generic "picture" glyph. The old files are kept in `docs/brand/old/`.

## What the category does

How this was researched: public pages only (web search and page reads on 25 Dec 2026). Those tools return text, not pictures, so only two descriptions below were confirmed from a page in this pass (marked "confirmed"). The rest are written from general familiarity with the icons and were not re-inspected pixel by pixel. Check any of them against the store listing before quoting it.

| App | What its icon is | What it does well |
| --- | --- | --- |
| Google Photos | Four-blade pinwheel in red, yellow, green and blue on white; since Nov 2025 each blade has a gradient (confirmed, 9to5Google) | One shape you can draw from memory; owns "pinwheel" |
| Apple Photos | Eight overlapping translucent petals in a rainbow, on white | Colour mixing where petals overlap; owns "rainbow flower" |
| Samsung Gallery | A white flower outline on a pink-red tile | Single colour pair, very simple |
| Immich | A five-petal swirl in red, yellow, green, blue and pink (confirmed in outline, third-party logo page) | Friendly, but sits right next to the Google pinwheel |
| Ente Photos | Green identity, wordmark-led mark; a duck mascot in its marketing | A character people remember, though not in the icon itself |
| Aves | A stylised colourful bird | An animal instead of a camera part: stands out in the open-source group |
| Fossify Gallery, Simple Gallery | A Material Symbols picture glyph (mountain in a frame) on a flat colour (confirmed: Fossify icons are built on Material Symbols) | Clear meaning, no identity |
| AOSP Gallery, QuickPic, OnePlus and Xiaomi galleries | Mountain-and-sun picture, or stacked prints, on blue or a gradient | Understood at once, interchangeable |
| The dot-matrix phone maker's gallery | A one-colour line glyph in its dot style | Fits its system look; no colour identity |
| Microsoft Photos | A blue picture/landscape tile | Clean, generic |
| Amazon Photos | Brand smile with a multi-colour mark | Carried by the parent brand |
| Piktures, Mylio | Multi-colour pinwheel or loop | More of the rainbow family |
| Focus Go, F-Stop | Aperture blades | Says "camera", not "my photos" |
| Lightroom | The letters "Lr" on a dark tile | Family system, zero picture cliche |
| Flickr | Two dots, blue and pink | The smallest possible mark that is still theirs |
| PhotoPrism | A gradient prism shape | Name made into a shape |

For craft, icons known for character: Duolingo (an owl face that looks at you), Mastodon (an animal hidden in a letter), Bear (one animal silhouette on red), Overcast and Pocket Casts (one bold shape, one colour), Things (a single friendly object), Obsidian (a faceted stone), Firefox (a creature wrapped around a ball), Signal and Threema (one object, one colour). What they share: one object or creature, a name you can say ("the owl", "the bear"), one or two colours, and a face or a gaze more often than not.

### Crowded and free territory

- **Crowded:** multi-colour petals and pinwheels (Google, Apple, Immich, Samsung, Piktures, Mylio); mountain in a frame (Fossify, Simple, Microsoft, QuickPic, most phone makers); aperture blades; stacked prints.
- **Free:** a single named object with a bit of personality. No gallery app uses a fruit, and almost none use a character in the icon itself. A warm orange-red on cream is also unused: the category is rainbow on white, white on pink-red, or blue.

## The four concepts

Six were sketched, four kept. Sources and mask sheets were made in the untracked scratch folder `tmp/icon/` (open `preview.html` there).

1. **Kaki** (chosen): a persimmon with a leaf cap and one lens eye.
2. **Blink:** a tilted print that winks. Open eye is the lens, closed eye is the shutter. Friendly, but a smiling square is a common idea.
3. **Peel:** a print with one corner peeling up. Calm, but it can read as a note or a file.
4. **Dot Kaki:** the persimmon on the Dot look's dot grid. Good with the Dot look, turns to noise at 48 px and below, and its dark tile disappears on dark wallpapers.

Dropped: **Pebble** (a blob with a highlight, no meaning) and **Stack** (three prints; reads as a die, and it is the most used idea in the category).

## Why Kaki

- **It has a name and a gaze.** "The persimmon" can be drawn from memory in three strokes: fruit, cap, ring. The ring with a glint is a lens and also one curious eye.
- **It comes from the app.** The accent colour has been Persimmon (#CC4A1E) from the start; the icon is that fruit.
- **It says photos without a cliche.** The lens carries the meaning, so no mountain, sun, frame or flower is needed.
- **It survives one colour.** As a themed icon it is still a fruit with a lid and a lens, not a blob.

### Distance from the big three

- **Google Photos:** theirs is four coloured blades with rotation and no object; Kaki is one object, one warm colour, left-right symmetric, no rotation.
- **Apple Photos:** theirs is a rainbow of translucent petals on white; Kaki has no petals, no rainbow and no overlap effects.
- **Samsung Gallery:** theirs is a white flower outline on pink-red. This was the nearest risk, so two things were ruled out during design: a top-down persimmon (its four-lobed calyx reads as a flower) and a cream mark on a Persimmon tile (too close to white on red). Kaki is a side view, filled not outlined, orange-red on cream, with an olive cap.
- Early rounds looked like a tomato (thin starry leaves, tall stem) and then a strawberry (tapered body). The final shape is wider than tall with a flat bottom, and the cap is a broad flat collar with a stub stem, which is what separates a persimmon from both.

## Construction

- Canvas 108 x 108 dp, safe zone 66 dp (Android adaptive icon rule). The mark is 52.6 dp wide and 46 dp tall, centred on (54, 54).
- The shapes are drawn on a slightly larger grid and placed with one group transform (scale 0.94 about the centre, then 4.23 dp up), so the numbers below are before that transform.
  - **Fruit:** one closed path of four cubic curves, mirrored on x = 54; 56 wide (26 to 82), 40 tall (43 to 83).
  - **Cap:** one mirrored path from 28 to 80: two side lobes with slightly raised tips and one short front lobe; plus a 5.2 wide stub stem from 34 to 41.
  - **Lens:** a ring centred on (54, 68), outer radius 11, inner radius 7.4 (stroke 3.6), and a glint dot of radius 2.3 at (56.6, 65.4).
- Five paths in the foreground, three in the monochrome layer. No gradients, no strokes, no clip paths, so there is no flat fallback to maintain.
- Colours: tile `ic_background` #FFF3E4 (cream), fruit `ic_kaki_fruit` #CC4A1E (Persimmon), cap `ic_kaki_cap` #4E5527 (olive), lens `ic_kaki_lens` #FFF3E4. The same colours are used in light and dark; there is no night variant.
- **Monochrome (themed icon):** the fruit's top edge is redrawn 2.8 dp below the cap so the cap floats as a lid; the lens ring and the glint are cut out with an even-odd fill. One colour, no overlaps.

### Files

| File | What |
| --- | --- |
| `app/src/main/res/mipmap-anydpi/ic_launcher.xml` | Adaptive icon: colour background, foreground, monochrome |
| `app/src/main/res/drawable/ic_launcher_foreground.xml` | Colour foreground |
| `app/src/main/res/drawable/ic_launcher_monochrome.xml` | Themed icon layer |
| `app/src/main/res/values/colors.xml` | The four icon colours |
| `docs/brand/icon-512.png` | 512 px full-bleed store image |
| `docs/brand/kaki-tile.svg`, `kaki-foreground.svg`, `kaki-monochrome.svg` | SVG sources |
| `docs/brand/kaki-glyph-24.svg` | 24 dp one-colour glyph (no glint). Not wired into the app: the three notification icons each show their own task (search, people, convert), which is more useful in the status bar than the logo |
| `docs/brand/kaki-lockup.svg`, `kaki-lockup-dark.svg` | Mark plus the wordmark "Photos" for light and dark pages. The wordmark is live text in the system font, not outlines |
| `site/favicon.svg`, `site/logo.svg` | The same mark and lockup for the site. `site/index.html` keeps its no-external-files rule, so it carries the mark inline and the favicon as a data URI |
| `docs/brand/old/` | Horizon: the old foreground vector and its 512 tile |

The README has no header image, so none was added.

## Mask test results

Each concept was rendered to PNG and looked at under nine masks (circle, squircle, soft squircle, rounded square, square, teardrop, four-leaf clover, six-lobe flower, twelve-lobe cookie), on a light, a dark and a blue wallpaper, as a themed icon in light and dark, and at 192, 96, 48 and 24 px.

Kaki:

- All nine masks: the whole mark stays inside, with even space around it. The clover used in the test cuts deeper than the 66 dp rule allows; the first draft touched its side notches, so the mark was scaled to 94%.
- Light, dark and blue wallpapers: the cream tile holds on all three. On a very light wallpaper the tile edge is soft, as with any light icon.
- Themed light and dark: reads as fruit, lid and lens. An early draft had the lens ring merging into the gap under the cap; the front lobe was shortened and the lens moved down to fix it.
- 48 px: fruit, cap and ring are all clear. 24 px: an orange fruit with a ring; the glint is gone, which is fine. 16 px favicon: an orange dot with a ring on cream.

## Not verified

- Real launcher masks on a device (Pixel, Samsung, OnePlus, Xiaomi) and their themed-icon tints. The masks above are drawn from the public rule, not taken from those launchers. To check: install a debug build, look at the home screen and app drawer, switch the icon shape where the launcher allows it, and turn themed icons on.
- How the cream tile sits next to other icons on the owner's own wallpaper.
- The category table, apart from the rows marked confirmed.
