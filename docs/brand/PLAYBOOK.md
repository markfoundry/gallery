# Icon and brand playbook

For the designer who touches pixels next. Read all of it before you draw anything. Written 2026-12-25 from the sources in `SOURCES.md`.

**Tags.** (W1), (L2), (R1) point to a source that was read and is listed in `SOURCES.md`. **(MEM)** means from memory and not checked. **(JUDGEMENT)** means a house number or opinion, built on the cited sources but not stated by any of them. Anything without a tag is a plain description of the files in this repo.

**Names.** The app's name is a working name ("Photos"). Nothing here may depend on it. The sections that name other apps exist so you can stay away from them. Keep those names out of app files, copy and store text.

## The ten rules that matter most (one line each)

1. One idea, one focal point, nameable in three words. If you need a second idea, the first one is not finished.
2. The shape must work before the colour does: the alpha silhouette, in one colour, at 108 px and at 24 px.
3. Richness stays a hard requirement: the owner wants a lit, dimensional, picture-like icon, and flat art was rejected. Add to it what round 2 lacked: a memorable, ownable shape and subject. (JUDGEMENT: the owner did not say why round 2 failed. The renders are well lit and generic, so the likely gap is ownability, not polish. Do not read this as permission to go flat.)
4. On Android the light is baked into the layers. Apple's "let the system add highlights" rule does not carry over (see section 1).
5. One light, from the upper left. Every highlight on the lit side, every shadow on the other.
6. At most three hue families, and the Persimmon family must hold the brightest, most saturated spot.
7. Keep every solid pixel inside a 66 dp circle (radius 33 dp) of the 108 dp canvas, and every soft shadow inside a 72 dp circle.
8. A monochrome layer with character is part of the icon, not an afterthought.
9. None of the crowded motifs (section 7), and a written distance check against the three reference icons.
10. Test with the scripts in Appendix A and B and look at every PNG with the Read tool. A test that ends in "looks good" is not a test.

## 0. Order of work (gates)

Do the steps in order. Do not start a step before the gate before it is passed. Never light a shape that has not passed G2.

| Gate | Do | Pass when |
| --- | --- | --- |
| G0 Concept | Write one sentence of at most 12 words naming one object or idea, and a name of at most 3 words a stranger would use ("the persimmon"). Write one line on why it belongs to a private, local-first photo app. | K1 and K2 can be answered. Concept comes from the app's own world, not from a stock photo-app idea. |
| G1 Distance | Fill the table in section 7 for the three reference icons. Tick every crowded motif. | K3 and K4 pass. Kill the concept here if not. |
| G2 Silhouette | Draw 3 silhouettes as flat single-colour shapes on 108 x 108 and 24 x 24. Check each under 8 masks (Appendix A5). Pick one. | K6, K9, K11, K12 pass on the flat shape. No light, no colour yet. |
| G3 Monochrome | Draw the single-colour layer now, from the chosen silhouette, with one inner cut for character. | K13 passes. |
| G4 Palette | Pick the tile, subject and light colours from section 4. Choose one ground option (4.2) and write one line on why it is not a repeat of the rejected Orb tile. | K21 and K23 can pass on paper (hue families, focal hue). |
| G5 Light plan | Write the light map: key direction, shadow direction, the hero material, the list of highlights (at most 3). | K16, K17, K20 can be answered from the plan. |
| G6 Render | Render at 2048 px, downsample with an area filter, save `-bg`, `-fg`, `-512`. Look at every PNG with the Read tool. Run Appendix A and B. | No test in A or B fails. |
| G7 Score | Score the 25-item list in section 8. | At least 22 of 25 and all nine star items pass. |
| G8 Brand | Build the brand set (section 6) from the same master files. | K24 and K25 pass. |

Loop rules (JUDGEMENT): at most four render rounds per concept. If the same star item fails twice, replace the concept, do not polish it. Look at the work again after a break before you score it (L5). When the last pass comes, refine what is there and do not add (R1, canvas-design).

## 1. What the platform does to your pixels

**Android adaptive icon (W1).**

- Foreground layer and background layer, both 108 x 108 dp; vector or bitmap. An optional single monochrome layer for themed icons (Android 13 and up). From Android 16 QPR 2 the system themes an icon even without one, so supply your own or accept a system guess.
- The launcher maker supplies the mask (circle, squircle and others). The outer 18 dp on each side is for masking and effects such as parallax and pulsing. The logo must be at least 48 dp and no more than 66 dp.
- Layers must not carry their own mask or a shadow around their outline.
- The page does not say that the system adds any highlight or lighting. (JUDGEMENT: so assume none, and bake the light into the layers. Launchers may add a faint shadow of their own. (MEM))

**Apple's rule does not transfer.** The Apple page tells designers to leave highlights, shadows, blurs and glows to the system (L2, W7). That works on Apple because the system draws glass lighting on top. On Android nobody does. If this playbook cited Apple and you drew flat art, you would repeat the round-1 failure. Keep the parts of Apple's advice that do transfer: one core idea, few shapes, a simple background, overlapping filled shapes for depth, no text, illustrations not photos, no UI replicas, and the same features in every variant (L2).

**Google Play hi-res icon (W2, W3).** 512 x 512 px, sRGB, 32-bit PNG, at most 1024 KB, full square. Play adds its own rounded mask (about 30% radius) and its own shadow, so do not bake in rounding or an outer shadow. Light and shadow inside the artwork are allowed. Choose an opaque background. Do not force a logo to full bleed if its shape matters; illustrated art may fill the square. Export it as RGBA with alpha 255 everywhere (the Play help names a 32-bit PNG; the round-2 files were RGB without an alpha channel).

**What a store icon must not carry (W2, W5).** No ranking, deal or programme text or badge, no misleading symbol, no emoji, no ALL CAPS unless part of the brand name. App title at most 30 characters.

**Feature graphic (W3, W6).** 1024 x 500, JPEG or 24-bit PNG with no alpha. Keep key elements central. No device imagery, no store badges, no third-party marks, no "best", "#1", "free". Vibrant colours; avoid pure white, pure black and dark grey. Minimal text. Palette and style match icon and screenshots. Alt text up to 140 characters.

**Screenshots (W3, W28, W29).** 2 to 8 for phones; 320 to 3,840 px a side; the long side at most 2.3 times the short side. For store recommendations at least four at 1,080 px or more, 9:16 or 16:9. A tagline may cover at most 20% of the image. Show the real app, UI in the first three, no calls to action, no ranking, clean status bar, no blurry or rotated images, no people using a device.

**Names and look-alikes (W4, W5, W6, W32).** An icon or title so similar to an existing product that users could be confused is an impersonation violation. Marks can conflict by look, sound, meaning or overall impression when the goods are related. The working name is a generic word that two platform apps also use. This playbook is not legal advice: search the store and the trademark registers before the final name.

## 2. The 12 rules of a great app icon

Each rule has why, test, and the checklist items (K) it feeds. Every test has a command in Appendix A or B.

**R1. One idea, one focal point.**
- Why: Apple, Microsoft and the practitioners all say it: a single object, at most two metaphors, nothing that does not support the idea (L2, W8, W10).
- Test (squint): blur the 512 view (Appendix A1). One blob must dominate; the second brightest area must be under 60% of the first. Then the 8-word test: write what the icon is in 8 words or fewer. If you need "and", it has two ideas. K1, K10.

**R2. The silhouette works without colour.**
- Why: a balanced, distinctive silhouette scales best and avoids extremes of thick and thin (W8). People see colour before form (W14), so the shape is what you must protect.
- Test (silhouette, grayscale): extract the foreground alpha as white on black at 108 and 24 px (A4); view the grey version (A2). The silhouette must not be a plain disc, square or rounded square (the masks already are those). Subject-to-tile mean luminance contrast at least 2.0:1 (`bt.py` GREY). K6, K7.

**R3. It survives small sizes.**
- Why: icons show in the launcher, settings, search and share sheets (L2). Remove detail until the idea breaks; what is left is the icon (W10).
- Test (48 px and 24 px): area-downsample, enlarge with nearest neighbour (A3). At 48 px the idea is named correctly by a blind viewer (Appendix A8); no meaningful element is thinner than 2 px at 48. At 24 px one shape and one accent colour remain. K8, K9.

**R4. It survives every mask.**
- Why: each launcher maker supplies its own mask, and the outer 18 dp is cut or animated (W1).
- Test (mask): keep all solid pixels within radius 33 dp and soft shadows within 36 dp (`bt.py` SAFE; the 66 dp zone in W1, the stricter circle is (JUDGEMENT) because a circle of 72 dp would clip the corners of a 66 dp square (MEM)). Then the mask sheet (A5): circle, squircle, rounded square, square, teardrop and the lobed shapes. The mark must not echo the mask: a disc in a circle mask, or a rounded square in a squircle, reads as two nested shapes. K11, K12.

**R5. The themed (monochrome) layer is designed, not derived.**
- Why: users with themed icons see only this layer, tinted by the wallpaper (W1). Apple's equivalent advice: make one element prominent and map the rest to greys (W7).
- Test: tint the layer in three colour pairs (light, dark, saturated) at 48 px (A6). It must still read as the same idea, with one inner cut or step for character, not a solid blob. K13.

**R6. One light, from one side.**
- Why: a single direction makes depth believable (W14). The usual default is the top left; the drop shadow falls on the opposite side (W12, W9).
- Test (light audit): draw an arrow for the key light on the render. Every highlight must sit on the lit side; every cast shadow on the other; reflected colour on the shadow side. Any exception is a defect. K16, K18.

**R7. Few, motivated effects.**
- Why: realistic depth comes from stacking several subtle effects, not one loud one (W13). Microsoft and Material both keep effects small (W8, W9).
- Test: count distinct highlights (soft-box reflection, hot spot, rim, bounce). At most three. No glow without something that emits light. One hero material (section 3). K17, K20.

**R8. A disciplined colour logic tied to the app accent.**
- Why: users learn the colour before the shape (W14); the icon and the app should look related (W10: palette and design language match the UI).
- Test: `bt.py` HUE: at most three 30-degree hue families, and the most saturated 5% of pixels sit in the Persimmon band (hue 25 to 55). Wallpaper test (A7). K21, K22, K23.

**R9. Distance from competitors.**
- Why: the store wants an icon "clearly distinct" (W6); look-alikes risk impersonation findings (W4); and the category is crowded (section 7).
- Test (distance): the table in section 7. Each reference icon must differ on at least three of four axes (shape, motif, colour logic, composition). Tick the crowded-motif list. K3, K4, K5.

**R10. Nameable and drawable from memory.**
- Why: the best marks have a name ("the owl", "the bear"). A mark that cannot be named is not remembered.
- Test (memory): after one look, a fresh viewer (a new agent with no brief) draws it in at most ten shapes from a 12-word description (A8). If the redraw is unrecognisable, the icon has too much incidental detail. K2.

**R11. Nothing the platforms forbid.**
- Why: no text unless essential, no photos, no replicas of UI (L2); no rank, price or promo marks (W2, W5); no baked mask or outer shadow (W1, W2).
- Test: layer files (A9 and `bt.py` ALPHA): background full-bleed and opaque; foreground transparent; no pixel of the foreground outside the subject and its own soft shadow; the 512 file is RGBA with alpha 255 and no rounding. K14, K15, K25.

**R12. Clean craft.**
- Why: banding, mud and noisy edges read as cheap at once (section 3).
- Test: `bt.py` BAND (longest identical-colour run on a smooth area at most 12 px at 432 px); view at 400% for fringes and jagged edges; check a gradient midpoint for grey mud (section 3). K19, K24.

## 3. Light and depth recipe for a rendered icon

Everything here is tuned to what the existing renderer can do (the round-2 renderer, `render.swift`; its source was never merged and is not kept, so there is no path to give): SceneKit offscreen on Metal with physically based materials and clear coat, three directional lights, a drawn studio environment map, a 4096 shadow map with 48 samples, screen-space ambient occlusion, 4x multisampling, 2048 px output, plus a CPU ray tracer for glass, plus CoreGraphics for textures, gradients, shadows and noise. Numbers marked (JUDGEMENT) are house numbers drawn from W8, W9, W12, W13, W14 and from what worked in round 2.

### 3.1 Lights

| Light | Direction | Colour | Strength | Notes |
| --- | --- | --- | --- | --- |
| Key | upper left, in front: about 43 degrees down, 30 to 35 degrees left of the camera axis (the renderer used -0.75 and -0.55 rad) | warm white, near #FFF4E6 | 1.0 (900 in SceneKit units) | the only light that casts a shadow; soft: radius 10, 48 samples |
| Fill | right, nearly level | cool, near #CFE0FF | about 0.3 of the key | no shadow; keeps the dark side from going black |
| Rim | behind and above | warm, near #FFE2C8 | about 0.55 of the key | separates the edge on the shadow side; 1 to 2 px at 512 px |

Warm light gives cool shadows (W13). Reflections come from the environment image, not from the lights: draw soft boxes into it with CoreGraphics (the renderer drew one key box, one strip, one faint back box).

### 3.2 Highlights

- One soft-box window reflection: a rounded rectangle about 13% of the subject width and 22% high, at the 10 to 11 o'clock position, soft edge, at most 85% white. (JUDGEMENT)
- One hot spot: radius at most 1.5% of the subject width. At most one.
- Optional bounce: 10 to 15% opacity on the shadow side. A rim light counts as the third.
- No highlight is pure #FFFFFF over more than 2% of the icon (use off-white; W13 says pure white reads overexposed).
- Edge bevels are faint, about 0.25 px lines that pick up nearby colour (W14).

### 3.3 Shadows (W9, W12, W13, W14)

- Contact shadow: tight, radius 3 to 5% of the subject width, 40 to 55% opacity.
- Cast shadow: soft, blur 10 to 14% of the subject width, 18 to 30% opacity, offset down and to the right by 4 to 8% of the subject height. Softer means higher (W12).
- Colour: a dark, still-saturated version of the tile hue (OKLCH lightness 0.12 to 0.20, chroma at least 0.05), never plain black or grey. Black shadows are the first sign of a cheap icon.
- Both shadows stay inside the 72 dp circle (R4).
- One warm bounce or caustic spot on the floor at most, and only if the object really focuses light.

### 3.4 Gradients

1. At least three stops; lightness changes in one direction along the light.
2. Total lightness change on one surface (OKLCH) 0.10 to 0.30. More than 0.35 reads as chrome.
3. Shift hue 8 to 20 degrees warmer in the lights and cooler in the shadows.
4. Chroma peaks in the mid-tones; about half in the highlights, about 70% in the shadows.
5. Prefer off-centre radial gradients to straight linear ones (W14), except on the tile.
6. Add 1 to 2 levels of monochrome noise (about 1.5%) to every large smooth gradient (soft light or overlay; W12). Check the run-length test (`bt.py` BAND).
7. Midpoint check: between two near-opposite hues (orange to teal) the middle goes grey. Add a middle stop with chroma at least 0.07, or choose a closer pair.
8. Subject mid-tones OKLCH L 0.50 to 0.80, C 0.10 to 0.19; highlights L 0.92 to 0.97, C at most 0.04; shadows L 0.15 to 0.30, C 0.04 to 0.10. Dark tile L 0.15 to 0.40; light tile L 0.88 to 0.95. Avoid a mid-lightness tile (0.55 to 0.80) under a white subject: the round-2 Curl shows why.

### 3.5 Materials

| Material | Settings (SceneKit physically based) | Use |
| --- | --- | --- |
| Glass | needs a ray tracer (SceneKit has no refraction); darker, cooler edge band 4 to 6% of the radius; Fresnel reflection brighter at the rim; one soft-box window; inner crescent on the shadow side | the round-2 orb did this on the CPU |
| Clay or soft plastic | roughness 0.55 to 0.75, clear coat 0, ambient occlusion on; fake subsurface warmth with 5 to 10% emission at the shadow edge | friendly, objects |
| Paper or print | face roughness 0.35 to 0.5, clear coat 0.3 to 0.5; edge thickness a lighter paper colour at 2 to 4% of the width | photos, sheets |
| Lacquer or ceramic | roughness 0.2 to 0.3, clear coat 1 | one small hero only |

Pick one hero material. Everything else is quieter. Clear coat at 1 on every object makes a plastic toy (the round-2 Kaki used it on fruit, leaf and lens).

### 3.6 What makes it look cheap

- Banding: visible steps in a smooth gradient, most often in dark tiles.
- Muddy gradients: a mid-stop that falls to grey.
- Random glow: halos that nothing emits.
- Too many highlights: more than three, or a white blob over a large area.
- Black or grey shadows; identical shadows under every object.
- Gloss everywhere.
- A centred, symmetric object on a plain gradient tile with no tension: this is clip-art with lighting.
- A stock-photo subject: sunset over water or hills, a lens, a mountain in a frame.
- Neon saturation (chroma above 0.20) and rainbow gradients.
- Detail finer than 2% of the icon width that carries the meaning.

### 3.7 What the renderer cannot do (so plan around it)

- No real glass or refraction in SceneKit. Use the ray tracer (slow, about a minute and a half at 1728 px) or fake it with an environment and an emissive core.
- No subsurface scattering. Fake with a little warm emission.
- Not used so far, so unverified here: camera bloom and depth of field. (MEM: they exist on the camera class.)
- It writes 8-bit PNG, so banding control is yours: noise on gradients, render big, downsample with an area filter.
- Seed any procedural scene (sky, hills, noise) so a good result can be reproduced and varied on purpose (R1, algorithmic-art).

## 4. Colour

### 4.1 Build a palette from one accent

1. Measure the accent in OKLCH (computed). Persimmon #CC4A1E is L 0.58, C 0.174, hue 38. The app already uses a darker Persimmon for text and controls: #A83E12 on light (L 0.51), #FFB599 on dark (L 0.84), containers #FFDBCE and #7F2B06.
2. Make the ramp: hold the hue at 38 to 42, step lightness evenly, reduce chroma at the two ends, and clip to the screen gamut (W24, W23). Do not use HSL ramps: their lightness is uneven across hues (W24).
3. Choose the ground (the tile and the dark parts of the brand sheets) from the three options in 4.2: **Dusk** (indigo-violet, hue 290, the cool shadow to the warm light, W13), **Ember** (the Persimmon family itself, deep), or **Light** (Apricot or Persimmon tint). None is the default. Dusk is the closest to the rejected Orb tile (hue 289), so it needs the most justification.
4. Choose one light colour: **Apricot** (hue 68), for glow and sun only. Never for text.
5. Neutrals: the app's warm neutrals already lean toward the accent (chroma under 0.012): #FCFAF8, #1D1B1A, #141312.
6. Semantic colours (error and so on) stay outside the brand palette.
7. **Verdigris** (#1F6A63, hue 186) belongs to the family mark. It is not a tile colour or a dominant colour for this app.
8. In a brand sheet use about 60% neutral, 30% Dusk or Persimmon, 10% accent or glow. In the icon the Persimmon focal area is the brightest, most saturated spot, even if it is under a quarter of the area.

### 4.2 The palette (hex, hue; ratios computed with the formula in W25)

| Name | Hex | OKLCH | Job |
| --- | --- | --- | --- |
| Persimmon 50 | #FEF2EE | 0.97, 0.014, 39 | tint backgrounds |
| Persimmon 100 | #FFDBCE | app container | cards, chips (light) |
| Persimmon 300 | #FFB599 | app primary, dark | controls and text on dark |
| Persimmon 400 | #F2805A | 0.72, 0.150, 39 | glow edge, illustration |
| **Persimmon 500** | **#CC4A1E** | 0.58, 0.174, 38 | brand fill, icon focal colour, large shapes |
| Persimmon 700 | #A83E12 | app primary, light | text and controls on light |
| Persimmon 900 | #380D00 | app on-container | text on Persimmon 100 |
| Dusk 100 | #E7E5FB | 0.93, 0.030, 290 | pale ground |
| Dusk 300 | #B0A6ED | 0.76, 0.100, 290 | light accents on dark |
| Dusk 500 | #6A53BD | 0.52, 0.160, 290 | mid ground |
| Dusk 700 | #422B83 | 0.37, 0.140, 290 | brand sheet ground |
| Dusk 800 | #2F1F60 | 0.30, 0.110, 290 | icon tile, dark |
| Dusk 900 | #1E133F | 0.23, 0.080, 290 | icon tile corners, shadows |
| Dusk 950 | #0E0821 | 0.16, 0.050, 290 | deepest shadow |
| Apricot 200 | #FEDEBD | 0.92, 0.056, 68 | pale glow |
| Apricot 400 | #FFB764 | 0.83, 0.130, 68 | sun, glow |
| Apricot 500 | #F2A548 | 0.78, 0.140, 68 | warm highlight |
| Neutral light | #FCFAF8 | app background | page |
| Neutral dark | #141312 | app dark background | page |

**Ground options (pick one at G4; none is the default).**

| Option | Hex range | What it gives | Risk and how to stay clear of it |
| --- | --- | --- | --- |
| Dusk (cool) | Dusk 800 #2F1F60 to 950 | Cool shadow under a warm subject: the strongest hue contrast with Persimmon (Apricot 400 on Dusk 800 is 8.22:1; Persimmon 500 on Dusk 900 is 3.74:1) | Same hue as the rejected Orb tile (289). Also close to "near-black with one vermilion accent" (L4 tell 2). To stay clear: the ground must keep chroma of at least 0.08 (a coloured dark, not black), Persimmon must be the focal colour, and the subject must not be a violet-to-pink sunset glow. |
| Ember (warm) | Persimmon 800 #812F11, 900 #4E1C0B, 950 #280C04 | One hue family from deep to bright: richest tonal depth, strongest tie to the accent (Apricot 400 on #4E1C0B is 8.17:1) | Persimmon 500 on #4E1C0B is only 3.05:1, so the focal colour must be lighter (Persimmon 400 or Apricot), not 500. Monochrome-orange can look flat: it needs the Dusk counter-note in the shadows. |
| Light (warm) | Apricot 100 #FFEFDE, Persimmon 50 #FEF2EE | Stands out on dark and coloured wallpapers; no near-black tell | Soft edge on light wallpapers (the Curl tile problem): the object needs a dark rim or a defined edge; Persimmon 500 on #FFEFDE is 4.09:1, Persimmon 700 is 5.55:1. Keep away from "white mark on warm red": the subject is dark or saturated, not white. |

### 4.3 Accessible pairs (ratios computed)

| Text or graphic | On | Ratio | Verdict |
| --- | --- | --- | --- |
| #1D1B1A | #FCFAF8 (app light) | 16.48 | AA, AAA |
| #E7E2DF | #141312 (app dark) | 14.44 | AA, AAA |
| Persimmon 700 #A83E12 | #FCFAF8 | 6.00 | AA for text |
| White | Persimmon 700 | 6.24 | AA |
| Persimmon 300 #FFB599 | #141312 | 10.89 | AA, AAA |
| #380D00 | #FFDBCE | 13.28 | AA, AAA |
| #FFDBCE | #7F2B06 | 7.23 | AA |
| White | Dusk 700 #422B83 | 11.02 | AA, AAA |
| Apricot 400 #FFB764 | Dusk 900 #1E133F | 10.01 | AA, AAA |
| **Persimmon 500 #CC4A1E** | white | 4.60 | AA, barely |
| **Persimmon 500** | **#FCFAF8 (app light)** | **4.42** | **fails 4.5:1 for small text** |
| Persimmon 500 | #141312 (app dark) | 4.03 | graphics only (3:1), not small text |
| Persimmon 500 | #000000 | 4.57 | AA, barely |
| Persimmon 500 | Dusk 900 | 3.74 | graphics (3:1, W26), not text |

Consequences: never set small text in Persimmon 500 on the app's own light page (use 700). Large text (18 pt, or 14 pt bold) needs 3:1 only (W25). A logo's colour is exempt from the text rule if the brand mandates it, but low contrast that is merely a design choice is not exempt (W25, W26).

### 4.4 How the icon relates to the in-app accent

- The icon contains Persimmon as its focal, brightest, most saturated colour (`bt.py`: median hue of the top 5% saturated pixels between 25 and 55).
- It does not have to be on a Persimmon tile. A Persimmon-coloured tile with a white mark lands near the "white on warm red" colour logic you must keep away from (section 7).
- The tile is not Verdigris (the family mark; the round-2 Kaki tile sat at hue 181 to 184, next to Verdigris at 186).
- The tile is not a rerun of the rejected Orb: that tile was an indigo gradient (hue 289) with no Persimmon anywhere in the icon. Any Dusk ground must pass the three conditions in 4.2.
- In dark mode the icon does not change (Android does not switch colour icons by theme). Only the monochrome layer is re-tinted by the system. In the app, use Persimmon 300 for controls on dark.
- Avoid the combination that generated designs fall into: warm cream ground, a high-contrast serif and a terracotta accent (L4). For marketing, Persimmon on the chosen ground (4.2) or on a synthetic scene is more specific than Persimmon on cream. Near-black with one vermilion accent is also a listed tell (L4), so keep the ground coloured.

## 5. Type

Two free (SIL Open Font License 1.1) pairings (W33). Both families have OFL files with 2022 authors' copyright lines. Use one for the brand; do not mix.

| Pairing | Display and wordmark | Text | Why | Caution |
| --- | --- | --- | --- | --- |
| **A (default)** | Bricolage Grotesque, variable (optical size, width and weight axes) | Figtree | The optical-size axis gives tight, characterful letters at display size without a custom draw, so a plain word can become a wordmark. Figtree is a quiet, friendly sans for body copy. Clearly different from each other, as one family or two with contrast is the better choice (L4). (JUDGEMENT) | Test the wordmark at 24 px height; Bricolage at heavy weights can clog. |
| **B (editorial)** | Instrument Serif | Instrument Sans | A gallery-wall, photography-book tone. Same designer, so the pair is consistent. | A serif display with a warm accent is a template tell (L4). Use B on the chosen ground or on white, never on cream. |

In the app itself keep the system font for body and controls; a custom face belongs to headlines and brand moments (L3).

**Wordmark rules (independent of the name).**

1. Decide the case once. Lowercase hides ascender collisions and feels friendly; Title case reads more formal. (JUDGEMENT)
2. Weight 600 to 700. Tracking 0 to -2% at 32 px and up; +2 to +4% below 16 px, or use the mark alone.
3. Kern by eye, not by the font's table. Squint at the word (A1): the grey rhythm must be even. Check the usual trouble pairs (Ty, Vo, AV, r-t, f-t, tt).
4. Round letters overshoot flat ones by 1 to 2%.
5. One custom detail at most. Ideas that do not depend on the name: join a double letter with a shared crossbar; replace the dot of an "i" or the counter of an "o" with the icon's lit spot in Apricot; make the first bowl echo the mark's curve. Remove the detail: the plain word must still read. It must survive at 24 px.
6. Never outline, shadow or gradient the wordmark. One colour: #1D1B1A on light, #E7E2DF on dark, or Persimmon 700 on light.
7. Build lockups from live text so renaming is a one-line change. The round-2 lockup set the working name in a generic bold sans: it says nothing and has no relation to the mark.

## 6. Brand image system for a photo app

### 6.1 Visual language

- **Subject matter.** Synthetic scenes only: rendered skies, hills, colour fields, soft objects. Never photos of real people; never stock photos (W29 warns that stock images cause distrust). A rendered "photo" inside the icon or art is allowed because it is an illustration (L2). Seed the scenes so they can be varied on purpose.
- **Light.** The key light is upper left, warm, in every asset. Shadows fall lower right and are tinted.
- **Shape and radius.** Cards in the app are 20 dp (round-2 notes). On marketing tiles use the same ratio to the item: a rounded rectangle of radius about 5% of its width for screenshots at 1,080 px (assuming a phone about 411 dp wide (MEM); check). The Play icon mask is 30% of the size (W2): do not copy it on other assets.
- **Colour.** Section 4. Brand assets use Persimmon as the single hot spot; the ground chosen at G4 (4.2) behind it.
- **Motion tone.** Calm and damped: short ease-out moves, about 200 to 300 ms for responses, no bounce except on one signature moment; always give a reduced-motion alternative (R2, L5: motion must match the mood of the product).
- **Voice.** Three adjectives: quiet, plain, private. Sentence case. Active verbs that say what will happen ("Move to Trash", not "Submit"). An action keeps its name through the flow. Errors say what happened and what to do, and do not apologise (L4). No hype words ("magic", "smart", "powered by") and no exclamation marks. Say what the app does not do in numbers and plain facts (the README already does: no account, no ads, no analytics).

### 6.2 Marks and lockups

| Lockup | Use | Minimum size (JUDGEMENT) |
| --- | --- | --- |
| Mark only | app icon, avatar, favicon, watermark | 16 px |
| Horizontal (mark left, wordmark right) | README, site header, store text | 96 px wide |
| Stacked (mark above wordmark) | square or narrow spaces, social profile | 64 px wide |
| Wordmark only | inline text where the mark already appears | 48 px wide |

Build each in light and dark versions plus one-colour versions (R2, W22: Immich ships exactly this kind of set; W20 and W21 show one-colour use).

**Clear space.** Around any lockup, at least the cap height of the wordmark; around the mark alone, at least 25% of its height. (JUDGEMENT; W30 gives a similar pattern for one other brand.)

**Misuse (ten rules at most, R2).** Do not stretch or rotate. Do not recolour outside the palette. Do not add outlines, glows or drop shadows. Do not place on a busy image without a scrim. Do not change the wordmark's font. Do not put the mark inside another shape. Do not put the mark on a Persimmon background (it vanishes). Do not use Verdigris (the family mark's colour) as a brand colour. Do not combine with another logo without space. Do not animate the mark except in the signature moment. Show each as a small "do not" picture in the brand sheet (W30).

### 6.3 One-page brand sheet (landscape, 1920 x 1080)

```
+------------------------------------------------------------------+
| mark 256 px, lit           | lockups: horizontal / stacked         |
| (light and dark tiles)     | (light, dark, one colour)             |
|----------------------------+---------------------------------------|
| palette: 3 rows of swatches (Persimmon, Dusk, Apricot) with hex    |
| and the contrast pair written under each                           |
|--------------------------------------------------------------------|
| type: wordmark at 96 px, headline sample, text sample, fonts named |
|--------------------------------------------------------------------|
| icon under 8 masks | 48 px / 24 px | monochrome on 3 tints          |
|--------------------------------------------------------------------|
| four "do not" pictures | clear space diagram | voice: 3 words        |
+------------------------------------------------------------------+
```

### 6.4 Applications

- **README header.** Horizontal lockup on the chosen ground with one rendered scene at the right; about 1,280 x 320. No text beyond the lockup and a tagline of 8 words or fewer. (JUDGEMENT)
- **Repository preview and site share image.** 1,280 x 640 and 1,200 x 630 (MEM: the usual sizes; check the host). Same art with the mark larger. Keep key elements in the central 80%.
- **Site hero.** One signature thing: the rendered mark or a live scene, not a big-number-over-small-label gradient (L4).
- **Play feature graphic (1,024 x 500, no alpha; W3, W6).**

```
+------------------------------------------------------------------------+
|  chosen ground (4.2), upper-left key light                              |
|                                                                        |
|   [mark 200 px]  wordmark                      [floating UI crop:      |
|   tagline, 4 words at most                      rounded corners,       |
|                                                 no device frame]       |
|   quiet centre: keep the middle clear (a play button can sit there      |
|   when a preview video is attached (MEM))                               |
+------------------------------------------------------------------------+
   all key elements inside the central 820 x 380 (JUDGEMENT); no badges;
   no "best", "free" or rank; palette identical to the icon.
```

- **Screenshots (1,080 x 1,920).** Caption band at the top, at most 20% of the height (W3). Two to five words, a benefit not a label (W29), at least 64 px tall type, Pairing A or B. Below it, the real screen with 5% radius corners and a soft tinted shadow, no device frame (W3 bans device imagery in the feature graphic and people using devices in screenshots; a frame adds nothing). Show UI in the first three. Show dark mode in at least one (W28, W29). Synthetic photos only. Clean status bar: full battery and signal, no notifications (W3). Safe area: keep text inside 64 px side margins.
- **Social.** Mark on the chosen ground, 1:1, with the key light visible.

## 7. Distinctiveness

### 7.1 What the three reference icons do

| Icon | What it is | Source |
| --- | --- | --- |
| Google Photos | A four-section pinwheel in Google's four colours; rounded shapes since 2020 (W16); since late 2025 a gradient that fades from a lighter centre (W15), subtle at home-screen size | CONFIRMED |
| Apple Photos | Layered, overlapping, translucent coloured petals; Apple's own HIG says the centrepiece is split into several layers with translucent pieces (L2); all system icons were redrawn with glass layers in iOS 26 (W17). The "rainbow of eight petals on white" is (MEM) | partly confirmed |
| Samsung Gallery | A flower on a warm-coloured tile (MEM). Leaks about the One UI 7 version describe multicolour petals, then a red-dominated version (W18); the shipped icon is unverified | UNVERIFIED |

What gives them polish (JUDGEMENT from the above): one memorable motif you can draw from memory; colour made where things overlap or fade, not painted on; a light centre or gradient that gives the mark an inner glow; a calm ground (white or one colour); very few elements; layers with real translucency.

### 7.2 Five ways to take the polish without the look

1. **Shape: break the radial symmetry.** The three are radial (petals, pinwheel, flower). Use a form with one clear axis, a lean, or a long side. Test: draw the silhouette; it must not contain a rotational pattern of three or more repeats.
2. **Motif: come from the app's world.** The persimmon, the dot-matrix map, a gallery grid with one lifted tile, a colour tag. Not a flower, a lens, a mountain.
3. **Colour logic: tonal depth, not overlap mixing.** The big three make new colours where shapes overlap. Instead use one warm family from deep to light (Persimmon to Apricot) and one cool counter-note (Dusk): "light through glass", not "rainbow".
4. **Composition: asymmetric balance.** Put the lit focal point on a third, not dead centre; let the mass lean and the shadow answer. Centred and symmetric is the clip-art look (section 3.6).
5. **Material: one tactile hero.** One real material with thickness and a reason (glass over paper, lacquer, clay) on a flat colour ground. Apple layers glass; Google uses a flat gradient. Do not render the tile as a second object.

### 7.3 Crowded motifs: do not use

Petal pinwheel; flower; rainbow or four-colour arrangement; mountain-in-a-frame or any landscape glyph; sun over hills or water (all four round-2 renders and the original icon contain one, so treat it as stock); camera lens, aperture or viewfinder; stack of prints; polaroid frame; a plain picture frame; a heart or star as "favourite"; a lens-eyed character (clip-art; the owner's brief also banned it).

### 7.4 Free territory (hypotheses to test, not decisions)

- An object with character from the app (the persimmon, without the lens), if it can be drawn with a silhouette that is not a tomato. Watch out: a top-down persimmon looks like a flower (round-1 note) and a persimmon with no cut looks like a tomato.
- The dot grid as a lit physical object (the app's own Dot look and world map): a sheet of rounded dots with a lifted, glowing group.
- A gallery wall or a contact sheet as a tonal Persimmon mosaic with one tile lit. Risk: reads as "apps grid". Needs the silhouette test.
- An abstract rendered "photograph" (a colour field with grain and light) as a physical object, with no scene at all. Risk: ambiguous; needs the blind-name test (A8).

### 7.5 Distance table (fill in at G1)

| Axis | Google Photos | Apple Photos | Samsung Gallery |
| --- | --- | --- | --- |
| Shape (silhouette) | (differs? yes/no) | | |
| Motif | | | |
| Colour logic | | | |
| Composition | | | |

Pass: at least three "differs" in each column (K4).

## 8. The 25-item review list (art director: 0 or 1 each)

Star items (9) must all pass. **Pass mark: at least 22 of 25 and every star item.** Failing a star item is a reject whatever the total.

| # | Item | Rule | How to check |
| --- | --- | --- | --- |
| K1 star | The concept is one sentence of at most 12 words naming one object, and the render shows exactly that | R1 | G0 sentence versus the PNG |
| K2 | A blind viewer gives it a name of at most 3 words close to the intended one | R10 | A8 |
| K3 star | No crowded motif (section 7.3): no landscape or sunset glyph, lens, flower, pinwheel, rainbow, stacked prints | R9 | tick the list |
| K4 star | Differs from each reference on at least 3 of 4 axes | R9 | table 7.5 |
| K5 | No collision with the family mark (Verdigris, hue 186 plus or minus 30) or a platform app in a six-icon lineup | R9 | hue check, written lineup |
| K6 star | The silhouette is not a plain disc, square or rounded square, and is recognisable in one colour | R2 | A4 |
| K7 | Subject-to-tile mean luminance contrast at least 2.0:1 and the grey view still reads | R2 | `bt.py` GREY, A2 |
| K8 star | At 48 px the idea is named correctly and nothing meaningful is thinner than 2 px | R3 | A3, A8 |
| K9 | At 24 px one shape and one accent colour remain | R3 | A3 |
| K10 | One focal blob at the blur view: second area under 60% of the first | R1 | A1 |
| K11 star | Solid pixels within radius 33 dp; soft shadow within 36 dp | R4 | `bt.py` SAFE |
| K12 | Eight masks: nothing cut, margin visible, no nested echo of the mask | R4 | A5 |
| K13 star | A monochrome layer exists, in one colour, and reads as the same idea on three tints at 48 px | R5 | A6 |
| K14 | Layers: background full-bleed and opaque; foreground transparent; no baked mask or outer shadow; 432 px | R11 | A9 |
| K15 | Play file: 512 x 512, RGBA with alpha 255, sRGB, at most 1024 KB, no rounding or outer shadow, no badge | R11 | A9 |
| K16 star | One key light; every highlight on the lit side; every shadow opposite | R6 | arrow audit |
| K17 | At most 3 highlights, none pure white over 2% of the area, no glow without an emitter | R7 | count |
| K18 | Contact and cast shadows present, tinted not black, inside the safe circle | R6 | view, `bt.py` SAFE |
| K19 | No banding (longest run at most 12 px), no grey mud at a gradient midpoint | R12 | `bt.py` BAND, view at 400% |
| K20 | One hero material; no uniform full gloss | R7 | material list |
| K21 star | At most 3 hue families, and the top 5% saturated pixels in hue 25 to 55 | R8 | `bt.py` HUE |
| K22 | Wallpaper test: tile edge visible on black, light and saturated wallpapers (about 1.5:1 or its own rim) | R8 | A7 |
| K23 | Colours come from section 4; any text in a lockup meets 4.5:1 (3:1 if large) | R8 | section 4.3 |
| K24 | Icon, favicon, lockup, feature graphic and screenshots share light, palette and material | R12 | lineup sheet |
| K25 | No text, photo, UI replica, device mockup, rank or promo mark, third-party mark; wordmark independent of the working name | R11 | view |

## 9. What the owner already rejected, and why

**Round 1 (four flat concepts: Kaki flat persimmon with a lens eye, Blink, Peel, Dot Kaki).** Owner verdict, 25 Dec: "none icon is good", and the wish for the finish of the big three: three-dimensional, an image, not a drawn glyph. Why they failed against this playbook (JUDGEMENT, from the round-1 notes and the owner's words): single flat colour with no light (R6, R7 absent); read as UI glyphs, not as an object; Kaki carried a lens (crowded, K3) and was read as a tomato or a strawberry in early drafts; Blink was a smiling square (a common idea); Peel read as a note or a file; Dot Kaki turned to noise at 48 px and its dark tile disappeared on dark wallpapers (K3, K8, K22).

**Round 2 (four rendered concepts; the layers were in a scratch folder of a worktree that is gone, and the Orb files that were checked in were removed in commit `829935a4`, so `git show 829935a4^:docs/brand/old/<file>` reads them).** Rendered, looked at, and measured on 25 Dec 2026. The owner rejected this round too and, as far as the notes show, did not say why. The honest reading (JUDGEMENT, not the owner's words): the craft is good (no banding in any layer: longest identical-colour run 5 to 11 px; clean edges; consistent upper-left light). What fails is concept and ownability: all four contain a sun over water or hills, or a lens; all four are a single centred object on a plain gradient tile; the silhouettes are the masks themselves (square, disc) in three of four.

Measured (script in Appendix B, run on the round-2 layers). Disclosure: the shadow cut (alpha above 10%) and the radius-based safe-zone rule were set after I had looked at the round-2 layers; an earlier cut at 3% flagged faint shadow tails on three of the four. No verdict below depends on K11, because every concept is rejected on other star items. I viewed every `-512.png`, the mask sheets for all four concepts, and my own contact sheets.

| | Stack | Orb | Curl | Kaki |
| --- | --- | --- | --- | --- |
| Solid pixels reach (dp, pass at most 33) | 28.7 | 27.5 | 29.2 | 27.9 |
| Shadow reaches (dp, pass at most 36) | 34.4 | 34.3 | 35.0 | 33.2 |
| Subject-to-tile grey contrast (pass at least 2.0) | 1.40 | 3.93 | 1.40 | 1.90 |
| Longest banding run, px (pass at most 12) | 5 | 5 | 11 | 10 |
| Hue families (pass at most 3) | 3 | 4 | 3 | 2 |
| Median hue of top 5% saturated (pass 25 to 55) | 35 | 290 | 65 | 37 |
| Tile hue (Persimmon is 38; Verdigris is 186) | 33 to 63 | 289 | 60 to 87 | 181 to 184 |
| 512 file | RGB, no alpha | RGB, no alpha | RGB, no alpha | RGB, no alpha |

Rule by rule (P pass, F fail, ~ partial):

| Rule | Stack | Orb | Curl | Kaki |
| --- | --- | --- | --- | --- |
| R1 one idea, one focal point | P | P (best focal glow) | ~ (picture plus curl) | ~ (fruit plus a lens that pulls the eye) |
| R2 silhouette and grey | F (rounded rectangles; 1.40) | F (a disc; grey passes at 3.93) | F (a square; 1.40) | ~ (distinctive shape; 1.90, leaf vanishes in grey) |
| R3 small sizes | P | P (best at 24 px) | F (the curl is lost at 48) | ~ (the lens ring clogs at 24) |
| R4 masks and safe zone | P (inside; the tilt breaks any echo of the mask) | ~ (inside; the disc runs concentric with the circle mask) | P (inside; tilted; pale tile is soft on a light wallpaper) | P |
| R5 themed layer | F (not built) | P (ring, half disc, land, shadow; reads like a bowl with a sunrise) | F (not built) | F (not built) |
| R6 one light | P | P | P | P |
| R7 few effects, one material | ~ (everything glossy) | F (soft box, hot spot, bounce, inner crescent, rim, floor glow) | P | F (many glints, clear coat 1 on fruit, leaf and lens) |
| R8 colour logic | ~ (orange tile is in the accent family; blue picture; white rims near "white on warm red") | F (4 families; saturated spot at 290, no Persimmon; purple and pink gradient is a common trend look) | F (purple, pink, green, amber, blue; saturated spot at 65) | ~ (2 families, focal hue 37 is right; teal tile is the family mark's hue; orange on teal is a film cliche) |
| R9 distance | F (stacked prints, sun over sea) | F (sunset in a ball; a crystal ball) | F (landscape glyph in a frame) | F (lens clip-art) |
| R10 nameable | P but not ownable | P ("the orb"; the round-2 notes admit it can be mistaken for a weather or wallpaper app) | ~ (reads as a sticker or a file) | ~ (some read a tomato) |
| R11 hygiene | ~ (RGB 512 file) | ~ (RGB 512 file; lockup text is the generic working name) | ~ | ~ |
| R12 craft | P | P | P | P |

Scored on the 25-item list (my scoring, JUDGEMENT; the pass mark is 22 plus every star):

| | Stack | Orb | Curl | Kaki |
| --- | --- | --- | --- | --- |
| Total of 25 | 17 | 17 | 14 | 15 |
| Star items failed | K3, K6, K13 | K3, K6, K21 | K3, K6, K8, K13, K21 | K3, K13 |
| Verdict | reject | reject | reject | reject |

What to change, per concept (so nothing here is a vague "make it better"):

- **Stack.** The finish is good. Change the idea, not the lighting: stacked prints are the most used idea in the category and the silhouette is rounded rectangles. Do not use.
- **Orb.** The strongest light, focal point and 24 px read; it is the best craft base. Its faults are the subject (a sunset scene inside a ball is both a landscape glyph and stock), the disc silhouette (disc in a circle mask), colour with no Persimmon in it (the saturated spot is violet) and too many highlights. If any of it survives: lose the scene, tilt or offset the form so the silhouette is not a disc, cut highlights to three, move the saturated focal colour to Persimmon, and keep the greyscale strength.
- **Curl.** Reject. Light tile plus white rim fails the grey test (1.40:1); the curl vanishes at 48 px; five hue families; a square.
- **Kaki.** Right instinct (the app's own fruit, the only distinctive silhouette, Persimmon focal colour). Faults: the lens eye (clip-art, banned by the brief, and it makes a tomato with a camera), teal tile at the family mark's hue, glints and full clear coat everywhere, no monochrome layer, grey contrast 1.90. Keep: fruit, hue 37 focal, clay-like body. Change: remove the lens, give the fruit an asymmetric, character-bearing feature that is not a face, change the tile to Dusk or a warm ground, drop the clear coat on leaf and body (clay, roughness about 0.6), build the monochrome layer.

None of these concepts should be shipped as is. The next round starts at G0.

## 10. Methods taken from skills (kept apart from the articles)

These came from the public skill repos in `SOURCES.md` section B, read as text only. None of their scripts was run.

| Skill | Method | Where it is used |
| --- | --- | --- |
| canvas-design (R1) | Write the concept before drawing; one quiet conceptual thread; finish by refining, not adding; margin and no-overlap check | G0; the loop rules; the last pass |
| frontend-design (R1, L4) | Plan 4 to 6 named colours and the type first; ask "would I make this for any product?"; list of template tells; remove one accessory; spend boldness in one place | section 4.4, section 6; G7 |
| brand-guidelines (R1) | Palette as role, hex and fallback | section 4.2 |
| theme-factory (R1) | Named-mood palettes; contrast check as a required step | section 4.3 |
| algorithmic-art (R1) | Seeded generation and curated palettes | section 3.7, section 6.1 |
| brand-identity (R2) | Stress-test the mark on 3 to 5 mock applications; reject list for imagery; 16 px and one-colour checks; ten misuse rules; design dark mode and error states | section 6; G8 |
| favicon and color-palette (R3) | Every background colour has a paired text colour; test at 16 px | section 4.3, section 6.2 |
| icon-design (R4) | Optical correction; design the smallest size first; simplified variants per size | R3, R5 |

Weak or unsafe, ignored: hype wording ("top of their field", "museum quality", "countless hours") has no test; an instruction to download fonts; instructions to run `npx` or install converters; a viewer template that loads scripts from public CDNs. Honest limit: none of these skills teaches lighting for a rendered icon.

## Appendix A. Test commands (macOS, ffmpeg and python3 only)

All commands except A8 (a procedure) were run on 2026-12-25 against the round-2 files (since removed, see section 9; the variables below point at the round-5 files that `tools/icon3d/round5.sh` writes). Set the variables first. Work in `tmp/` (untracked). `-frames:v 1` is needed when a colour source is an input.

```sh
D=tmp/r5; N=bloomsunrise; O=tmp/t; mkdir -p $O   # D: the folder `tools/icon3d/round5.sh` fills (NAME-512.png, NAME-bg.png, NAME-fg.png, NAME-mono.png)
# A1 squint: one blob must dominate
ffmpeg -v error -y -i $D/$N-512.png -vf "scale=256:256:flags=area,gblur=sigma=9" $O/blur.png
# A2 grayscale
ffmpeg -v error -y -i $D/$N-512.png -vf "scale=256:256:flags=area,format=gray,format=rgb24" $O/gray.png
# A3 48 px and 24 px, enlarged with nearest-neighbour so you see the real pixels
ffmpeg -v error -y -i $D/$N-512.png -vf "scale=48:48:flags=area,scale=256:256:flags=neighbor" $O/s48.png
ffmpeg -v error -y -i $D/$N-512.png -vf "scale=24:24:flags=area,scale=256:256:flags=neighbor" $O/s24.png
# A4 silhouette: foreground alpha as white on black, 108 px
ffmpeg -v error -y -i $D/$N-fg.png -vf "alphaextract,scale=108:108:flags=area" $O/sil.png
# A5 mask: composite, cut a circle of the 72 dp window, place on a wallpaper (change the geq for other shapes:
#    squircle: lte(pow(abs(X-W/2)/(W/3),4)+pow(abs(Y-H/2)/(H/3),4),1))
#    the full mask sheet of a round-5 icon is `$D/$N-masks.png`, written by `tools/icon3d/round5.sh`
ffmpeg -v error -y -f lavfi -i "color=c=0x0B0D10:s=200x200" -i $D/$N-bg.png -i $D/$N-fg.png \
  -filter_complex "[1][2]overlay=format=auto,format=rgba,geq=r='r(X,Y)':g='g(X,Y)':b='b(X,Y)':a='if(lte(hypot(X-W/2,Y-H/2),W/3),255,0)',scale=96:96:flags=area[i];[0][i]overlay=52:52" \
  -frames:v 1 $O/mask-circle-dark.png
# A6 monochrome on three colour pairs (layer file MONO.png with alpha), 96 px each
for P in E8DEF8:381E72 3A3A3C:F2F2F7 FFDBCE:380D00; do
  ffmpeg -v error -y -f lavfi -i "color=c=0x${P%%:*}:s=96x96" -f lavfi -i "color=c=0x${P##*:}:s=96x96,format=rgba" -i MONO.png \
    -filter_complex "[2]format=rgba,scale=96:96:flags=area,format=rgba,alphaextract[a];[1][a]alphamerge[t];[0][t]overlay" -frames:v 1 $O/mono-${P%%:*}.png
done
# A7 wallpaper test: repeat A5 with c=0xEDEDED (light) and c=0x1FA89A (saturated)
# A8 blind name and blind redraw: give a fresh agent only $O/s48.png and $O/blur.png; ask "what is this icon, in 5 words, and what is the app for?";
#    then give it only the 12-word description and ask it to draw the icon in at most ten SVG shapes. Compare the two silhouettes by eye.
# A9 layer hygiene: file -b $D/$N-512.png   (expect 512 x 512, RGBA); ffmpeg ... -pix_fmt rgba out.png fixes the type
ffmpeg -v error -y -i $D/$N-512.png -pix_fmt rgba $O/play-512.png
```

Run `python3 tmp/bt.py $D $N` for the numbers (Appendix B). Look at every PNG with the Read tool; a contact sheet is `ffmpeg -i a.png -i b.png -i c.png -i d.png -filter_complex hstack=inputs=4 sheet.png` (all inputs the same size).

## Appendix B. `bt.py`: the numeric tests (standard library only)

Save as `tmp/bt.py`. It needs `NAME-fg.png`, `NAME-bg.png` (432 px, RGBA) and `NAME-512.png` in one folder, 8-bit non-interlaced PNG. It was run on all four round-2 concepts. Thresholds are (JUDGEMENT) except 4.5 and 3 which come from W25 and W26. The shadow cut and the radius rule were set after looking at the round-2 layers (see section 9), so treat them as calibrated on that set, not as independent standards. The GREY number is a coarse mean-luminance measure, not an edge test: always also look at the grey picture.

```python
#!/usr/bin/env python3
import sys, zlib, struct, math
def png(p):
    d = open(p, 'rb').read(); i = 8; idat = b''
    while i < len(d):
        n, = struct.unpack('>I', d[i:i+4]); t = d[i+4:i+8]; c = d[i+8:i+8+n]; i += 12 + n
        if t == b'IHDR': w, h, bd, ct, _, _, il = struct.unpack('>IIBBBBB', c); assert bd == 8 and il == 0 and ct in (2, 6)
        if t == b'IDAT': idat += c
    ch = 3 if ct == 2 else 4; raw = zlib.decompress(idat); st = w * ch; rows = []; prev = bytearray(st); q = 0
    for _ in range(h):
        f = raw[q]; ln = bytearray(raw[q+1:q+1+st]); q += 1 + st
        for k in range(st):
            a = ln[k-ch] if k >= ch else 0; b = prev[k]; c = prev[k-ch] if k >= ch else 0
            if f == 1: ln[k] = (ln[k] + a) & 255
            elif f == 2: ln[k] = (ln[k] + b) & 255
            elif f == 3: ln[k] = (ln[k] + ((a + b) >> 1)) & 255
            elif f == 4:
                pa, pb, pc = abs(b-c), abs(a-c), abs(a+b-2*c); ln[k] = (ln[k] + (a if pa <= pb and pa <= pc else b if pb <= pc else c)) & 255
        rows.append(ln); prev = ln
    return w, h, ch, rows
L = [((v/255)/12.92 if v/255 <= .04045 else ((v/255 + .055)/1.055)**2.4) for v in range(256)]
def Y(r, g, b): return .2126*L[r] + .7152*L[g] + .0722*L[b]
def oklch(r, g, b):
    r, g, b = L[r], L[g], L[b]
    l = (.4122214708*r + .5363325363*g + .0514459929*b)**(1/3); m = (.2119034982*r + .6806995451*g + .1073969566*b)**(1/3); s = (.0883024619*r + .2817188376*g + .6299787005*b)**(1/3)
    A = 1.9779984951*l - 2.4285922050*m + .4505937099*s; B = .0259040371*l + .7827717662*m - .8086757660*s
    return .2104542553*l + .7936177850*m - .0040720468*s, math.hypot(A, B), math.degrees(math.atan2(B, A)) % 360
d, n = sys.argv[1], sys.argv[2]
w, h, ch, fg = png(f'{d}/{n}-fg.png'); _, _, _, bg = png(f'{d}/{n}-bg.png'); W, H, C5, ic = png(f'{d}/{n}-512.png')
k = w / 108  # px per dp
x0 = y0 = 10**9; x1 = y1 = -1; ob = []; tl = []; rs = rf = 0
for y in range(h):
    for x in range(w):
        a = fg[y][x*4+3]
        if a > 24: x0 = min(x0, x); x1 = max(x1, x); y0 = min(y0, y); y1 = max(y1, y); rf = max(rf, math.hypot(x+.5-w/2, y+.5-h/2))
        if a > 200: rs = max(rs, math.hypot(x+.5-w/2, y+.5-h/2))
        if a > 200:
            f = a/255; ob.append(Y(*[int(fg[y][x*4+j]*f + bg[y][x*4+j]*(1-f)) for j in range(3)]))
        elif a == 0: tl.append(Y(bg[y][x*4], bg[y][x*4+1], bg[y][x*4+2]))
mo, mt = sum(ob)/len(ob), sum(tl)/len(tl); hi, lo = max(mo, mt), min(mo, mt)
print(f'SAFE  solid pixels reach r = {rs/k:.1f} dp (pass <= 33), shadow (alpha > 10%) reaches r = {rf/k:.1f} dp (pass <= 36); bbox dp x {x0/k:.1f}-{x1/k:.1f} y {y0/k:.1f}-{y1/k:.1f}: {"PASS" if rs <= 33*k and rf <= 36*k else "FAIL"}')
print(f'GREY  subject/tile mean luminance contrast {(hi+.05)/(lo+.05):.2f}:1 (coarse; pass >= 2.0)')
row = bg[h//2]; runs = []; c = 1
for x in range(1, w):
    if row[x*4:x*4+3] == row[(x-1)*4:(x-1)*4+3]: c += 1
    else: runs.append(c); c = 1
runs.append(c); print(f'BAND  bg centre row: mean run {sum(runs)/len(runs):.1f} px, longest {max(runs)} px (fail if longest > 12 on a smooth area)')
hs = []
for y in range(0, H, 2):
    for x in range(0, W, 2):
        l, c_, hh = oklch(ic[y][x*C5], ic[y][x*C5+1], ic[y][x*C5+2])
        if c_ > .03: hs.append((c_, hh, l))
hs.sort(reverse=True); top = hs[:max(1, len(hs)//20)]
bins = {}
for c_, hh, l in hs: bins[int(hh//30)*30] = bins.get(int(hh//30)*30, 0) + 1
tot = sum(bins.values()); fam = sorted([(v/tot, b) for b, v in bins.items() if v/tot >= .08], reverse=True)
print('HUE   hue families >= 8% of coloured pixels (30-degree bins): ' + ', '.join(f'{b}-{b+30}: {p*100:.0f}%' for p, b in fam) + f'  -> {len(fam)} families (pass <= 3)')
hv = sorted(t[1] for t in top); print(f'HUE   most saturated 5% of pixels: median hue {hv[len(hv)//2]:.0f} (accent focal pass: 25-55)')
print(f'ALPHA 512 file: {"RGB, no alpha channel (Play help asks 32-bit PNG: export RGBA, alpha 255)" if C5 == 3 else "RGBA; min alpha " + str(min(ic[y][x*4+3] for y in range(H) for x in range(W)))}')
```

## Appendix C. Not verified

- How any concept looks under real launcher masks, themed-icon tints and animations on a device. All masks here are drawn from the public rule, not taken from a launcher.
- Whether a circle mask clips the corners of the 66 dp square (the stricter radius-33 rule is used because the geometry suggests it does).
- The exact wording of Samsung's and Apple's current Photos icons (memory and leaks only).
- Any trademark or store-impersonation search for a name or an icon.
- Material 3 tone guidance and Material 3 product-icon guidance (the pages did not load); the lighting numbers come from the older Material 1 page.
- No image on any web page was seen; the four renders and my contact sheets are the only pictures viewed.
