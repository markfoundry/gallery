# Brand and icon research: sources

Read on 2026-12-25. Every claim in `PLAYBOOK.md` points here with a tag such as (W1).

## How to read the tags

- **CONFIRMED**: the page or file was opened and read on 2026-12-25. For web pages the fetch tool returns text only, often condensed by a small model. No picture on any web page was seen. The only images viewed in this pass are the four local round-2 renders.
- **FROM MEMORY**: general knowledge, not checked on a page in this pass. Marked "(MEM)" in the playbook.
- **NOT READ**: tried and failed, or only seen as a search-result snippet. Never used as a fact.
- No site was circumvented. A blocked page is listed in section D and skipped.
- Quotes are one short phrase at most.

## A. Skills installed on this Mac (files read)

| ID | File | Status | What it taught |
| --- | --- | --- | --- |
| L1 | `<installed skills>/apple-design/SKILL.md` | CONFIRMED | Two-sided review (platform rules and "does it have a point of view"). Craft lens: name the one thing the design is remembered by; spend boldness in one place; remove one accessory. Lists the three look-alike "template" styles to avoid. |
| L2 | `<installed skills>/apple-design/references/hig/app-icons.md` (Apple page, last change 2026-06-08) | CONFIRMED | Simple, one core idea, minimal shapes, simple background; overlapping filled shapes and varied opacity give depth; no text unless essential; illustrations not photos; no UI replicas; keep features the same in dark and tinted variants. Its "let the system add highlights and shadows" rule applies to Apple only (see PLAYBOOK 1). |
| L3 | `<installed skills>/apple-design/references/hig/branding.md` (last change 2026-09-09) | CONFIRMED | Brand colour used sparingly; a custom font for headlines with system fonts for body; branding defers to content; do not repeat the logo through the app; a launch screen is not a branding moment. |
| L4 | `<plugin marketplace>/frontend-design/skills/frontend-design/SKILL.md` | CONFIRMED | Ground design in the subject; plan 4 to 6 named hex colours first; review the plan against "would I make this for any product"; list of common template tells (warm cream plus serif plus terracotta; dark plus one acid accent; broadsheet; identical rounded cards; all-caps eyebrows); spend boldness in one place; remove one accessory; microcopy rules (active, sentence case, errors do not apologise). |
| L5 | `<installed skills>/emil-design-eng/SKILL.md` | CONFIRMED (little icon content) | Taste is trained by studying great work; unseen details compound; match motion to the mood of the product; review work again the next day. Used only for the motion tone and the "second look" rule. |
| L6 | `<installed skills>/motion-framer/SKILL.md` | CONFIRMED (no icon content) | Animation library reference (React). Nothing for icons or brand. Not used. |
| L7 | `<installed skills>/m3-expressive/SKILL.md` (1,444 of 1,929 lines read; the rest searched for icon words) | CONFIRMED (no icon content) | Compose theme, shape and motion tokens. No launcher-icon, themed-icon or logo guidance found. Only the corner-radius token list is relevant to brand shapes. |

## B. Public skill repos (cloned shallow into a temporary folder, text read only, nothing run)

Owner permission was given in chat on 2026-12-25 for this project only. Each repo sits in its own folder under `~/markLab/gallery-wt/brand/tmp/skills/` (untracked). No script, hook or installer from them was run, sourced or imported. Instructions inside them that tell an agent to download fonts, run `npx`, install ImageMagick or open a URL were ignored.

Folders and total size (including `.git`): about 81 MB. The full commit hash of each clone is `git -C <folder> rev-parse HEAD`. **Delete after the design round**:

```sh
rm -rf ~/markLab/gallery-wt/brand/tmp/skills
```

| ID | Repo and folder | Commit (first 12 characters) | Licence | Clone size | Stars (2026-12-25, GitHub API) |
| --- | --- | --- | --- | --- | --- |
| R1 | https://github.com/anthropics/skills, `tmp/skills/anthropics-skills` | `719bc4d77075` | Apache-2.0 in the `LICENSE.txt` of each of the five skills read (no top-level licence file; other skills in the repo not read and may differ) | 19 MB | about 212,000 |
| R2 | https://github.com/rampstackco/claude-skills, `tmp/skills/rampstackco-claude-skills` | `9d281db6e7a5` | MIT | 36 MB | about 1,200 |
| R3 | https://github.com/jezweb/claude-skills, `tmp/skills/jezweb-claude-skills` | `1260fa7439b3` | MIT | 2.9 MB | about 1,160 |
| R4 | https://github.com/omer-metin/skills-for-antigravity, `tmp/skills/omer-metin-skills-for-antigravity` | `e8dcf4e87379` | Apache-2.0 | 24 MB | about 295 |

Choice of the three community repos: found by web search, permissive licence checked in the repo's `LICENSE` file, stars and last push checked on the API, no account or API key needed to read them. Other candidates seen and not cloned: a one-star single-skill app-icon repo (almost no users), a brand-skill repo with no licence file, a repo with a non-standard licence.

### R1: anthropics/skills (five skills read in full or in large part)

- **canvas-design**: write a named visual philosophy first (4 to 6 paragraphs on form, space, colour, rhythm), deduce one quiet conceptual reference, then build it; final pass is "refine, do not add"; nothing overlaps, everything sits inside margins. *Took:* concept written before pixels (PLAYBOOK step G0); the "refine, do not add" last pass; margin and overlap check. *Left:* repeated "countless hours, top of their field" language (no checkable criterion); the instruction to download fonts; "museum quality" claims.
- **brand-guidelines**: a role-labelled palette (dark, light, two greys, three accents, each with a hex and a job) and a heading and body font with named fallbacks. *Took:* the "hex plus role plus fallback" shape of a palette table. *Left:* no contrast numbers, no logo rules, no spacing; its orange accent is the same family that L4 lists as a template tell.
- **theme-factory**: ten named mood themes, each a 4-colour palette and a header and body font pair, with a rule to show the choice and wait for confirmation, and a contrast check after applying. *Took:* palettes as four named colours with a mood name; contrast check as a required step. *Left:* the themes carry no contrast figures; its font names are generic.
- **frontend-design**: same text as L4 (the plugin copy). *Took:* see L4.
- **algorithmic-art**: philosophy first, then a seeded generator (same seed gives the same picture), parameters as the knobs, curated palettes defined up front. *Took:* make the synthetic scenes seed-driven so a scene can be regenerated or varied on purpose (PLAYBOOK 3 and 5). *Left:* the viewer template loads a script and fonts from public CDNs, mandates its own branding, and the text is mostly hype.

### R2: rampstackco/claude-skills, skill `brand-identity` (SKILL.md and `identity-system-spec.md` read; `contrast-and-accessibility.md` not read)

- Method: five elements (logo system, colour, type, imagery and iconography, motion) that must reinforce each other; audit where the brand appears; design logo and colour before type; stress-test on 3 to 5 mock applications; sign off before rollout.
- *Took:* logo must read at 16 px and in one colour, and have a distinctive silhouette (squint); imagery direction with an explicit reject list; misuse rules capped at about ten; "design the non-primary states" (dark mode, error); stress-test step. *Left:* Pantone and CMYK; the unsourced "10x cost" claim; the folder-output plan; generic motion section.

### R3: jezweb/claude-skills, plugin `design-assets` (`icon-set-generator`, `favicon-gen`, `color-palette` read in part)

- Method: define one style spec (stroke, caps, corner) and enforce it on every icon; favicon from a bold glyph, tested at 16 px; palette tokens always come in background and foreground pairs.
- *Took:* every background colour is documented with its paired text colour; "test at 16 px; if illegible, simplify". *Left:* HSL ramps (lightness is not even across hues; the playbook uses OKLCH, see W24); steps that need ImageMagick or an outside converter; the image-generation skill (needs an API key; not read).

### R4: omer-metin/skills-for-antigravity, skill `icon-design` (SKILL.md, `sharp_edges.md`, `validations.md` and the first 170 lines of `patterns.md` read)

- Method: UI glyph craft: grid and keylines, optical alignment, stroke weight by size, a separate simpler variant for small sizes, one style per family.
- *Took:* "trust the eye over the grid" (optical correction); design the smallest size first; size variants are simplified, not scaled; one set of style attributes per family. *Left:* it is about 24 px stroke icons for UIs, not app icons; persona text; regex checks for SVG and React; suggestions to run `npx svgo` (not run).
- Honest note: none of the four repos teaches lighting or depth for a rendered 3D icon. The light recipe in the playbook comes from W8, W9, W12, W13, W14 and the existing renderer.

## C. Web pages read (CONFIRMED, 2026-12-25)

Platform and policy:

- **W1** Android Developers, Adaptive icons. https://developer.android.com/develop/ui/views/launch/icon_design_adaptive. Layers are 108 x 108 dp; foreground plus background (vector or bitmap) and an optional single monochrome layer; the OEM supplies the mask. The outer 18 dp per side is for masking and effects such as parallax; logo at least 48 and at most 66 dp; no masks or shadows around the layer outline. Themed icons since Android 13, auto-themed from Android 16 QPR 2 if no monochrome layer.
- **W2** Android Developers, Google Play icon design specifications. https://developer.android.com/google-play/resources/icon-design-specifications. 512 x 512, 32-bit PNG, sRGB, at most 1024 KB, full square; Play applies a rounded mask (radius about 30% of the size) and a shadow, so do not bake those in; light and shadow inside the artwork are allowed; pick an opaque background; illustrated art works full-bleed; no rank, deal, programme or misleading text in the icon.
- **W3** Play Console Help, Add preview assets. https://support.google.com/googleplay/android-developer/answer/9866151. Icon: 32-bit PNG with alpha, 512 px, 1024 KB. Feature graphic: 1024 x 500, JPEG or 24-bit PNG without alpha, key elements central, no device imagery or store badges. Screenshots: 2 to 8 for phones, 320 to 3,840 px a side, tagline at most 20% of the image, show the real app, UI in the first three, no calls to action, no people using the device.
- **W4** Play Console Help, Impersonation policy. https://support.google.com/googleplay/android-developer/answer/9888374. Do not imply a link with another party; icons or titles so similar to an existing product that users could be confused are violations.
- **W5** Play Console Help, Metadata policy. https://support.google.com/googleplay/android-developer/answer/9898842. No misleading symbols, rank or award graphics, price or promo text, emoji or ALL CAPS in icons and graphics (unless part of the brand name); title at most 30 characters.
- **W6** Play Console Help, Best practices for your store listing. https://support.google.com/googleplay/android-developer/answer/13393723. Icon "clearly distinct" from existing products; feature graphic with minimal text and a palette that matches icon and screenshots; screenshots from real experiences with minimal text.
- **W28** Apple, App Store product page. https://developer.apple.com/app-store/product-page/. Keep the icon simple; up to 10 screenshots; the first one to three show in search; each later one covers one benefit; show dark mode if supported; localise.

Icon craft (practitioner and platform):

- **W7** Apple WWDC25 session 361, Create icons with Icon Composer. https://developer.apple.com/videos/play/wwdc2025/361/. Source layers stay flat and simple; separate colours into layers so a dark variant is one fill change; never export the mask; neutral shadows are the safe default; in the mono variant make one element prominent and map the rest to greys.
- **W8** Microsoft Learn, Windows app icon design. https://learn.microsoft.com/windows/apps/design/iconography/app-icon-design. Singular metaphor (at most two); no type; 48 x 48 grid and few shapes; gradients subtle, one or two steps, default angle 120 degrees; monochrome and analogous palette recipes; at least half of the icon passes 3:1 on light and dark themes; shadows to define layers; straight-on perspective unless the subject needs a side.
- **W9** Material Design 1, Product icons (old spec, "no longer maintained"). https://m1.material.io/style/icons.html. Keylines (square 152, circle 176 dp on a 192 dp canvas); a top light with a contact shadow; tint on the top edge and shade on the bottom edge at 20%; drop shadow 20% opacity, Y 4 dp, blur 4 dp on a 48 dp icon; a faint radial "finish" from the top-left; at most two overlaps and two folds.
- **W10** Smashing Magazine, Eye-Catching App Icon Design (2017). https://www.smashingmagazine.com/2017/01/designing-better-app-icons/. Test at every size and on several backgrounds; remove detail until the idea breaks (what survives is the icon); one object; survey competitors and pick a different direction; use colour to reframe a familiar idea; no words; no logo in a square. It does not cover lighting.
- **W11** Adobe Blog, Michael Flarup on app icons (2015). https://blog.adobe.com/en/publish/2015/07/23/flarup-app-icon. An icon is a small raster piece of branding, not a logo; good means beautiful, identifiable, memorable, relevant and distinct; check it in the store, settings, search and home screen.
- **W12** Create with Swift, Giving depth to your app icons. https://createwithswift.com/giving-depth-to-your-app-icons. Same-hue two-point gradient, lighter on top; light from the top-left by default; drop shadow falls opposite the light and softer means higher; noise or texture at about 30% soft light to separate layers.
- **W13** Sketch, Depth tutorial. https://sketch.com/blog/depth-tutorial/. Light from above; off-white instead of pure white; warm light gives cool shadows; stack several subtle effects ("the key to realistic depth is subtleness"); small inner shadows and 0.5 to 1 px edge highlights.
- **W14** Vilinskyy, 7 visual design lessons from Big Sur icons. https://vilinskyy.substack.com/p/7-visual-design-lessons-from-dmitry. One light direction; faint bevels; several tinted shadows per object (contact, bounce, picked-up colour); off-centre radial gradients rather than linear; people notice colour before form.

Case studies of the big three and a photo-app peer:

- **W15** 9to5Google, Google Photos gradient icon (2025-11-24). https://9to5google.com/2025/11/24/google-photos-gradient-icon-redesign/. The rounded pinwheel is unchanged; a gradient now fades from a lighter centre outward; the effect is subtle at home-screen size.
- **W16** 9to5Google, Google Photos logo (2020-06-25). https://9to5google.com/2020/06/25/google-photos-quietly-changes-logo-w-simplified-pinwheel-teases-ios-app-redesign/. Four sections of a pinwheel got a new rounded shape, colours unchanged; called "simplified".
- **W17** 9to5Mac, iOS 26 icons compared (2025-09-01). https://9to5mac.com/2025/09/01/new-ios-26-iphone-apps-icons-compared/. Apple redrew all system icons for the first time since iOS 7; glass layers with edge highlights and blur; platforms unified on one squircle. It says nothing specific about the Photos icon.
- **W18** SamMobile and SamMyGuru, One UI 7 Gallery icon leaks. https://sammobile.com/news/samsung-one-ui-7-0-gallery-app-icon and https://sammyguru.com/leak-reveals-updated-red-dominated-one-ui-7-0-gallery-icon/. Pre-release leaks only: a multicolour version shown at a developer conference drew mixed reactions, a later leak was red-dominated; neither confirms the shipped icon. Treated as UNVERIFIED.
- **W19** Ente, In search of the perfect app icon. https://ente.com/blog/r/the-perfect-icon/. A photo app's icon debate: a brand-colour tile, a camera, a phone and a mascot were weighed and rejected; a plain text mark won; black on white because a black tile looked perceptually smaller than its neighbours; warns that metaphors can mean different things in different cultures.

Brand identity and colour:

- **W20** Obsidian, Brand guidelines. https://obsidian.md/brand. Three lockups (purple mark with black, white or purple text), single-colour use in black or white, a firm "do not edit, recolour or reconfigure". No clear-space or minimum-size numbers.
- **W21** Linear, Brand. https://linear.app/brand. Wordmark, logomark and an icon "chip"; monochrome preferred; plenty of room around assets; do not alter or imply endorsement; the name is one word. (The page also carries a note addressed to software agents asking them to connect to a server; it was ignored.)
- **W22** Immich repo, `design/` folder. https://github.com/immich-app/immich/tree/main/design. A flat set of logo files: mark, inline and stacked lockups, each in light and dark, plus a separate wordmark. No colour or guideline text in the folder.
- **W23** Linear, How we redesigned the UI. https://linear.app/now/how-we-redesigned-the-linear-ui. Themes are generated from three inputs (base colour, accent, contrast) in LCH instead of 98 hand-set variables; same lightness looks equally light; limiting how much accent leaks into the chrome gave a calmer result.
- **W24** Evil Martians, OKLCH in CSS. https://evilmartians.com/chronicles/oklch-in-css-why-quit-rgb-hsl. OKLCH lightness is perceptual; hold hue and step lightness to build an even ramp; not every L-C-H triple fits sRGB, so reduce chroma at the ends; do not rely on predicted lightness alone for contrast.
- **W25** W3C, WCAG 2.2 Understanding 1.4.3. https://www.w3.org/WAI/WCAG22/Understanding/contrast-minimum.html. 4.5:1 normal text, 3:1 large text (18 pt or 14 pt bold); the contrast and luminance formulas; logotype text is exempt.
- **W26** W3C, WCAG 2.2 Understanding 1.4.11. https://www.w3.org/WAI/WCAG22/Understanding/non-text-contrast.html. 3:1 for UI components and graphics needed to understand content; brand-mandated logo colours are exempt, author-chosen low contrast is not.
- **W27** material-color-utilities (GitHub README). https://github.com/material-foundation/material-color-utilities. HCT is hue, chroma, tone; a tonal palette varies tone only. It states no tone-difference contrast guarantee on that page.
- **W30** Shopify, Brand guidelines. https://www.shopify.com/blog/brand-guidelines. Typical sections: logo (variants, clear space, colour options, resizing), colour (hex, hierarchy, approved and banned pairs), type, imagery (saturation, lighting, angle), voice (three adjectives), grammar; misuse is shown, not listed as a standard section.
- **W31** Tubik, Mobile app branding tips. https://blog.tubikstudio.com/mobile-app-branding-tips-strategies-and-examples. Descriptor keywords steer the visual language, tone and even motion timing; choose a logo form that survives shrinking; use the full mark in-app and the simple one as the icon; consistency with flexibility. The last ~9,000 characters were not read.
- **W32** USPTO, Likelihood of confusion. https://www.uspto.gov/trademarks/search/likelihood-confusion. Marks can conflict if they look or sound alike, mean the same, or leave a similar overall impression, and the goods are related. This is a US government explainer, not legal advice.
- **W33** Font licences, raw files in https://github.com/google/fonts (`ofl/figtree/OFL.txt`, `ofl/bricolagegrotesque/OFL.txt`, `ofl/instrumentsans/OFL.txt`, `ofl/instrumentserif/OFL.txt`). Each is the SIL Open Font License 1.1 with a 2022 project-authors copyright line; the Bricolage folder lists one variable file with optical-size, width and weight axes.

Store screenshots (practitioner; vendor blogs, so advice, not measured results):

- **W29** AppTweak, screenshot tips (two pages): https://www.apptweak.com/en/aso-blog/tips-to-create-high-converting-screenshots-for-your-new-app-launch and https://www.apptweak.com/en/aso-blog/how-to-optimize-your-app-screenshots. Tell a story across the first three; short benefit-led captions in a large font; one design style across the set matching the app palette; show dark mode; test one change at a time; avoid stock images and anything not in the real UI.

## D. Not read or not usable (reported, not worked around)

| Page | What happened |
| --- | --- |
| Medium: Designing Adaptive Icons (Google Design) | HTTP 403 for the fetch tool. Skipped. The same facts come from W1. |
| Medium: Iconfinder, 5 tips to make your icon stand out | HTTP 403. Skipped. |
| UX Collective: Making better app icons | HTTP 403. Skipped. |
| Skillselion page for an app-icon skill; icons8 skills page | HTTP 403 or only a listing. Skipped. |
| m2.material.io Product icons; m3.material.io Color roles | Returned only a page title (script-built site). Could not read. W9 (older Material 1 spec) was used instead for the lighting numbers; the tone-40 and tone-80 pattern in PLAYBOOK 4 is FROM MEMORY and is cross-checked only against the app's own `Schemes.kt`. |
| Apple HIG on `developer-rno.apple.com` (macOS lighting wording) | "Page not found". The "light from just above centre" wording seen in a search snippet is NOT used as a fact. |
| Wikipedia: Photos (Apple), Samsung Gallery | Pages exist but say nothing about the icons. |
| Samsung One UI phone icon guidelines | Not found. Only a discontinued watch page and community threads turned up. |
| Apple Photos icon and Samsung Gallery icon descriptions | No page describing them was read. Described FROM MEMORY in PLAYBOOK 7, plus the Apple HIG sentence in L2 and the leaks in W18. |
| Ehrenberg-Bass distinctive-asset research | Only search-result summaries seen (for example that few logos reach "gold" distinctiveness in one study). Not used as a fact. |
| Immich and Ente brand systems | Only a file list (W22) and one blog post (W19). No official brand guideline for either was found. |
| Image content of every web page | Not seen. Descriptions of icons come from text only. |

## E. Internal documents used (second-hand, not re-verified)

- `docs/PLAN.md` on this branch: working name "Photos"; open item 2 says the verdigris org tile stays and the app needs its own tile hue; card corners 20 dp (from the round-2 notes).
- `app/src/main/kotlin/com/markfoundry/gallery/ui/theme/Schemes.kt`: the app's own Persimmon scheme (primary #A83E12 light, #FFB599 dark, containers #FFDBCE and #7F2B06), warm neutrals, and Verdigris (#1F6A63) as tertiary. Read on 2026-12-25.
- Round 1 `docs/ICON.md` (worktree `gallery-wt/icon`): a survey of about 15 gallery-app icons. Only two rows there were confirmed from pages; the rest is the author's memory. Not used as fact.
- Round 2 `docs/ICON.md` and `render.swift` (worktree `gallery-wt/icon3d`, since removed; the renderer's source was not kept): what the renderer really does (physically based materials with clear coat, three directional lights and a drawn studio environment, 4096 shadow map, ambient occlusion, 4x multisampling, a CPU ray tracer for the glass orb). Read 2026-12-25.

## F. Measurements made for this pass (local scripts, untracked, reproducible with Appendix B of the playbook)

- Contrast ratios and the OKLCH ramps in PLAYBOOK 4: computed with the WCAG formula from W25 and the OKLab matrices (Ottosson), in a throwaway script.
- The round-2 renders: safe-zone radius, grey-test contrast, banding run lengths, hue families, plus contact sheets of squint, grey, 48 px and 24 px views, all viewed on 2026-12-25.

## G. Count

CONFIRMED web pages read: 33 sources in section C (some with two pages), 7 local skill files, 5 skills from R1, plus 3 community skills. Pages tried and not read: section D.
