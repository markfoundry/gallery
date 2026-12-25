# Brand kit

Everything here is generated from the icon layers by `tools/icon3d/render.swift kit <layersDir> docs/brand "<name>" [fontPostScriptName]`. The app name is live text: pass another name and every lockup and image is redrawn. Default name: "Photos". Rules and reasons are in `PLAYBOOK.md`; how the icon was chosen is in `../ICON.md`.

## Files

| File | Use |
| --- | --- |
| `icon-512.png` | Store icon (512 px, RGBA, alpha 255) |
| `mark-512.png`, `-256`, `-64`, `-32`, `-16` | The mark alone, transparent |
| `mark-mono.svg`, `mark-mono-light.png`, `mark-mono-dark.png` | One-colour mark (same shape as the themed icon) |
| `wordmark-light.png`, `wordmark-dark.png` | Wordmark only |
| `lockup-horizontal-*.png`, `lockup-stacked-*.png` | Lockups, transparent. `light` is for light pages (dark ink), `dark` for dark pages; `mono` is the one-colour version |
| `brand-sheet.html`, `brand-sheet.png` | One-page brand sheet (1920 x 1080). The PNG is a local headless-browser screenshot of the HTML |
| `feature-graphic.png` | Store feature graphic, 1024 x 500, 24-bit, no alpha |
| `readme-header.png` | 1280 x 320 |
| `site-hero.png` | 1600 x 900 |
| `og-image.png`, `repo-preview.png` | Share images, 1200 x 630 and 1280 x 640 |
| `social-1x1.png` | 1024 x 1024 |
| `onboarding/` | Art for the welcome screen, see below |
| `icon-masks.png` | The icon under eight masks, at small sizes and as a themed icon |
| `old/` | Earlier icons |

## Rules

- **Colour.** The playbook palette (section 4.2). Persimmon 500 `#CC4A1E` is for fills and large shapes; on the light page it is 4.42:1, so text and controls use Persimmon 700 `#A83E12` (6.0:1). On dark use Persimmon 300 `#FFB599`. Apricot is light only, never text. The ground behind the mark is Dusk (`#4C3A9E` to `#2F1F60`). The olive of the calyx lives in the mark only.
- **Type.** The wordmark is set in Avenir Next Demi Bold because it is on this Mac. The planned pairing is Bricolage Grotesque (wordmark, headlines) with Figtree (text), both under the SIL Open Font License; they are not installed and were not downloaded. Once approved, pass the font's PostScript name as the last argument of the kit command. Weight 600 to 700, tracking -1.5% at 32 px and up and +3% below 16 px, one colour, no outline, shadow or gradient.
- **Wordmark colour.** `#1D1B1A` on light, `#E7E2DF` on dark, `#FCFAF8` on Dusk.
- **Clear space.** One cap height of the wordmark around a lockup (the lockup files already include it). A quarter of the mark's height around the mark alone.
- **Smallest sizes.** Mark 16 px; stacked lockup 64 px wide; horizontal lockup 96 px wide; wordmark alone 48 px wide.
- **Do not** stretch or rotate, recolour, add outlines or glows, place on Persimmon or on a busy picture, change the font, put the mark inside another shape, or use Verdigris.
- **Light.** Upper left and warm in every picture; shadows fall lower right and are tinted.
- **Pictures.** Synthetic only. Every "photo" in these files is drawn by the generator.

## Onboarding art (for the builder)

`WelcomeArt.kt` still draws the old peaks and sun in four cards. Replacements:

- `onboarding/card-1.png` to `card-4.png`: the four cards at 3x of the mockup units, in the order of `WelcomeArtSpec.cards` (150 x 190, 140 x 140, 170 x 150, 104 x 104). Card 1 is the mark on Dusk; cards 2 to 4 are synthetic colour fields and one drawn scene.
- `onboarding/welcome-preview-light.png` and `-dark.png`: how they sit together (preview only).

To use them: convert each card to WebP into `res/drawable-nodpi`, and in `WelcomeArt.kt` draw the image clipped to the card's rounded shape in place of the `ArtScene` drawing. Positions, sizes, rotations and the fly-out motion stay as they are. The preview uses the positions and rotations from `WelcomeArtSpec.cards`. No app code was changed for this.

## Still open

- The two mock screens in `feature-graphic.png` are drawn stand-ins. Replace them with real screenshots that show synthetic photos before the store listing goes up.
- `site/index.html` still draws the old mark inline.
- Fonts need the owner's approval before download.
