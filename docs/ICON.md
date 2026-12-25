# App icon: Orb

The app icon is **Orb**: a glass ball holding a sunset, standing on its own shadow with a warm spot of focused light under it, on a deep indigo tile. It replaces "Horizon" (two peaks and a sun, flat). The old vector is kept in `docs/brand/old/`.

## How we got here

- **Horizon** (original): a flat white glyph on a persimmon tile. It read as the generic "picture" glyph.
- **Round 1** (25 Dec, never merged): four flat vector concepts (Kaki, Blink, Peel, Dot Kaki). The owner rejected all four: "none icon is good". The ask was for something with the finish of the big phone-maker and platform photo icons: 3D-looking, an image, not a drawn glyph.
- **Round 2** (this one): four objects that are lit and rendered, not drawn. The bar: rich colour, light from one direction, depth, gloss, soft shadows, and an icon that contains an actual picture.

### The distance rule

The three reference icons all use a coloured petal, pinwheel or flower. Round 2 takes their finish, not their mark. Ruled out from the start: petals or pinwheels of any kind, a four-colour arrangement, a rainbow, a flower on pink-red, a camera-lens clip-art, and the plain mountain in a square.

## The four concepts

| Concept | What it is | Weakest point |
| --- | --- | --- |
| **Orb** (chosen) | A glass ball with a sunset inside, a window reflection, a floor shadow and a warm caustic spot | Says "photos" less literally than a print does; could be taken for a weather or wallpaper app without the label |
| **Stack** | Three thick glossy prints, fanned, on a persimmon tile; the top one is a sun over the sea | Stacked prints is the most used idea in the category, so it is the least ownable |
| **Kaki cam** | The persimmon as a glossy fruit with a camera lens for an eye, on a teal tile | Reads as a tomato to some; the leaves look like paper; the lens makes it a camera more than a gallery |
| **Curl** | One print peeling at the corner to show another picture under it, on an amber tile | The flattest of the four, close to a sticker; small sizes lose the curl |

All four were rendered, looked at as images, and reworked over four rounds. What changed along the way: the first prints were washed out by reflections (darker studio, less gloss), the stack had no visible thickness (thicker slabs, more tilt), the orb's land was a pale haze (darker hills, less haze), the fruit's lens was sunk into the skin (moved proud, onto a barrel), the curl was too tight and showed the tile through the gap (looser curl, a second print under it).

## Why Orb

- **It is an object with light in it.** The glow, the window reflection and the caustic spot on the floor are what make it read as a real thing at any size, down to 24 px where it is still a lit ball with a horizon.
- **It holds a picture.** The inside is a rendered scene, so the icon is literally an image inside an object, which is what the owner asked for.
- **It can be named.** "The orb" or "the glass ball" is easy to say and to find on a full home screen.
- **Nobody in the category has it.** No petals, no pinwheel, no flower, no print in a frame. Its colours (indigo with a pink-to-amber sunset) are not the rainbow-on-white, white-on-pink-red or blue that the category uses.
- **It fits a circle.** A ball sits well in every mask, including the round and lobed ones, where square prints leave awkward corners.

Runner-up: **Stack**. It says "photos" fastest and is well finished, but it is the idea everyone has.

## Construction

- Canvas 108 x 108 dp (432 px), safe zone a 66 dp (264 px) circle. One scene unit in the renderer is 10 dp.
- **Ball:** radius 25.6 dp, centre 2 dp above the canvas centre. Traced per pixel with 2 x 2 samples at 1728 px, then scaled down. Inside: a fisheye view of the procedural sunset (sky gradient, sun with two glows, four hill layers with haze). Glass: darker and cooler towards the rim, a bright inner crescent on the side away from the light, Fresnel sky reflection, one soft-box window top left, one small hot spot, one bounce highlight bottom right, a thin rim light.
- **Floor:** an elliptical contact shadow and, inside it, a warm spot where the ball focuses light. Both are in the foreground layer and inside the safe zone.
- **Tile:** indigo, lighter top left, darker bottom right, with a soft violet glow behind the ball's lit side.
- **Monochrome (themed icon):** a ring for the ball, a half disc for the sun, the land as a filled segment with a wavy top, and the floor shadow as a flat ellipse. One colour, no overlaps.

### Files

| File | What |
| --- | --- |
| `app/src/main/res/mipmap-anydpi/ic_launcher.xml` | Adaptive icon: background, foreground, monochrome |
| `app/src/main/res/drawable-nodpi/ic_launcher_background.webp` | 432 x 432 tile gradient, lossless WebP (about 127 KB) |
| `app/src/main/res/drawable-nodpi/ic_launcher_foreground.webp` | 432 x 432 ball and shadow on transparent, lossless WebP (about 33 KB) |
| `app/src/main/res/drawable/ic_launcher_monochrome.xml` | Themed icon layer (vector) |
| `docs/brand/icon-512.png` | 512 px full-bleed store image: no alpha channel, no rounded mask, no outer shadow |
| `docs/brand/orb-foreground.png` | The foreground layer as PNG |
| `docs/brand/orb-mark-256.png` | The bare ball, no tile |
| `docs/brand/orb-lockup.png`, `orb-lockup-dark.png` | Ball plus the working name "Photos" for light and dark pages |
| `docs/brand/orb-monochrome.svg` | Source of the themed layer |
| `site/favicon.png`, `site/logo.png` | The bare ball at 64 px and the light lockup. Not wired into `site/index.html` yet: that page is one self-contained file and still draws the old mark inline in three places |
| `docs/brand/old/horizon-foreground.xml` | Horizon, the old vector |
| `tools/icon3d/render.swift` | The renderer |

The two colours `ic_background` and `ic_foreground` were removed from `colors.xml`; only the old icon used them. The whole icon is about 160 KB in the APK.

## Render pipeline

One Swift file, no dependencies beyond the macOS SDK, no downloads, no network. It needs a Mac with Xcode's Swift.

- **Stack, Kaki cam, Curl** are SceneKit scenes rendered off screen (`SCNRenderer` on Metal, 2048 px, 4x MSAA): physically based materials with clear coat, a drawn studio environment map for reflections, a shadow-casting key light plus fill and rim lights, custom meshes for the fruit, the leaves and the curled sheet.
- **Orb** is traced per pixel on the CPU in the same file, because SceneKit has no real glass.
- The "photos" inside the prints and the ball, the tile gradients, the drop shadows and the mask sheets are drawn with CoreGraphics.

```sh
# layers, tile and store image for one concept: orb | stack | kaki | curl
swift tools/icon3d/render.swift orb tmp/icon
# mask sheets, then the bare mark, favicons and lockups
swift tools/icon3d/render.swift sheet tmp/icon orb stack kaki curl
swift tools/icon3d/render.swift brand tmp/icon orb

# into the app (cwebp is from the webp package; plain PNG works too, just larger)
cwebp -lossless -z 9 -exact tmp/icon/orb-bg.png -o app/src/main/res/drawable-nodpi/ic_launcher_background.webp
cwebp -lossless -z 9 tmp/icon/orb-fg.png -o app/src/main/res/drawable-nodpi/ic_launcher_foreground.webp
cp tmp/icon/orb-512.png docs/brand/icon-512.png
```

Run as a script the orb takes about a minute and a half. Compiled first it takes a few seconds: `swiftc -O tools/icon3d/render.swift -o tmp/icon/render`, then `tmp/icon/render orb tmp/icon`. Both give byte-identical layers (checked once). `tmp/icon/preview.html` (untracked scratch) shows all four concepts under every mask.

To switch to another concept: render it, convert its `-bg.png` and `-fg.png` the same way, and draw a monochrome layer for it (only Orb has one).

## Mask test results

Checked by eye on the rendered sheets (`tmp/icon/<concept>-masks.png`) and on the preview page: eight masks (circle, squircle, rounded square, square, teardrop, four-lobe clover, six-lobe flower, twelve-lobe cookie) on a light, a dark and a colourful wallpaper, and at 96, 72, 48, 36 and 24 px.

Orb:

- All eight masks: the ball, its shadow and the caustic spot stay inside, with tile visible all round. The first size (radius 27.2 dp) came close to the clover's notches, so the ball was reduced to 25.6 dp.
- Light and colourful wallpapers: the indigo tile stands out clearly. Dark wallpaper: the tile edge is soft against black, but the ball carries the icon on its own.
- 48 px: ball, sun, horizon and window reflection are all there. 24 px: a glowing ball with a horizon line; the reflection is a dot.
- Themed light and dark: ring, sun, land and shadow read as a ball with a sunset, not a blob.

The other three also hold under every mask; their sheets are in the scratch folder.

## Not verified

- Real launcher masks on a device (Pixel, Samsung, OnePlus, Xiaomi) and their themed-icon tints. The masks above are drawn from the public rule, not taken from those launchers. To check: install a debug build, look at the home screen and the app drawer, switch the icon shape where the launcher allows it, and turn themed icons on.
- How the indigo tile sits next to other icons on the owner's own wallpaper.
- The icon was not installed on the emulator or on a phone in this round; it was built into the debug APK only.
- A trademark search was not done. The distance from the three reference icons is a design judgement.
