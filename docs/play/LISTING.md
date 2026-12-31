# Store listing

Everything that goes into Play Console > Grow > Store presence > Main store listing, plus the screenshot shot list and the feature graphic brief. Tags: **CONFIRMED (URL, read 25 Dec 2026)** or **UNVERIFIED**. The store name is not decided (see LEGAL.md section 5); this file writes `<app name>` where it goes. Replace it everywhere at once.

## 1. Limits and rules this text was checked against

All CONFIRMED, read 25 Dec 2026.

| Field | Limit or rule | Source |
|---|---|---|
| App name (title) | 30 characters or less, full-width and half-width count the same | https://support.google.com/googleplay/android-developer/answer/9859152 and https://support.google.com/googleplay/android-developer/answer/9898842 ("Your app title must be 30 characters or less.") |
| Short description | 80 characters or less | 9859152 |
| Full description | 4,000 characters | 9859152 |
| Emojis, emoticons, repeated special characters | Not allowed in name, short or full description ("Don't use emojis, emoticons, or repeated special characters in these metadata elements.") | 9898842 |
| ALL CAPS | "Avoid ALL CAPS unless it is part of your brand name." | 9898842 |
| Ranking, store performance, price, promotions | Not allowed in the title, icon or developer name ("#1", "Best of Play", "Popular", "10% off" are the page's examples; the examples are UNVERIFIED as exact text) | 9898842 |
| Testimonials | "We also don't allow unattributed or anonymous user testimonials in the app's description." | 9898842 |
| Keyword stuffing | "Avoid using repetitive or unrelated keywords or references." | 9898842 |
| Misleading claims | "We don't allow apps that contain false or misleading information or claims", including in the description, title, icon and screenshots (wording partly paraphrased by the page-reading tool) | https://support.google.com/googleplay/android-developer/answer/18977446 |
| Brand names and logos | "Don't use a celebrity's name or a brand's logo without permission." (9898842, in the "Don't" column) | 9898842 |
| Impersonation | App titles and icons "so similar to those of existing products or services that users may be misled" are not allowed; do not "imply that your app is related to or authorized by someone that it isn't" | https://support.google.com/googleplay/android-developer/answer/9888374 |
| Trademarks | "We don't allow apps that infringe on others' trademarks." An app that uses another party's trademark "in a way that is likely to cause confusion" "may be suspended". Owners report through a complaint form | https://support.google.com/googleplay/android-developer/answer/9888072 |
| App icon | 32-bit PNG with alpha, 512 by 512 px, at most 1024 KB, no badges or text that suggest ranking, price, categories or mislead | https://support.google.com/googleplay/android-developer/answer/9866151 |
| Feature graphic | JPEG or 24-bit PNG (no alpha), 1024 by 500 px | 9866151 |
| Phone screenshots | 2 to 8; JPEG or 24-bit PNG (no alpha); each side 320 to 3840 px; the longer side no more than 2.3 times the shorter; up to 8 MB each. At least 2 across device types are needed to publish. At least 4 at 1080 px or more is recommended for promotion | 9866151 |
| Tablet and Chromebook screenshots | At least 4 if you provide them (optional) | 9866151 |
| Foldable screenshots | Required from April 2027 for new apps and updates: 3, in addition to 2 phone screenshots (section 6) | https://developer.android.com/blog/posts/google-play-adaptive-quality-standards, a blog post |
| Promo video | One YouTube URL, public or unlisted, not age-restricted, embeddable, ads off | 9866151 |
| Contact email | Required. Phone and website are optional | 9859152 |
| Rules about private photos or real people in screenshots | No rule found on the assets page (UNVERIFIED beyond the general misleading-claims and impersonation policies) | 9866151 |

Never write in the listing: the name of a competitor's app or brand, "better than", "the best", "number one", "fastest", "free forever", any price, "Editor's choice" or other Play program names, a phone maker's name, or a claim you cannot show ("military-grade", "100% private", "unhackable", "no internet needed"). The last one is now false: the app declares INTERNET for model downloads. Use the sentence in the description's last block.

## 2. Store name candidates

Not final. The owner chooses. Collision results, risks and the manual searches still to do are in `LEGAL.md` section 6. In short: none of the six is clear, Shoebox and Keepsake have direct photo-app collisions, and "Photos" alone cannot be used.

| Candidate | Characters | Fits the 30-character limit | One line from LEGAL.md |
|---|---|---|---|
| Kaki | 4 | Yes | A candidate, not a recommendation. No photo app of that name found; .com and .app taken; a childish word for faeces in Hungarian |
| Kaki Gallery | 12 | Yes | No app of that name; kakigallery.com and .app not registered at this moment; inherits Kaki's issues |
| Shoebox | 7 | Yes | Two iOS photo apps with the name; a possible pending US filing |
| Keepsake | 8 | Yes | Several Play gallery, album and vault apps with the name |
| Loupe | 5 | Yes | GNOME's image viewer has the same name; several class 9 and 42 marks |
| Folio | 5 | Yes | Crowded; an iOS photo camera named Folio Cam |

Whatever is chosen: 30 characters or less (CONFIRMED, answer/9859152), no emoji, no ranking or price words, no "Photos" alone, no Google, Apple or Microsoft product words. Check the exact string in a Play search the day before paying for anything.

## 3. Short description (80 characters or less)

Options, with counts:

| Text | Characters |
|---|---|
| A private photo gallery. No account, no ads, no analytics. Yours alone. | 71 |
| Photo gallery with no account, no ads, no analytics. Photos stay with you. | 74 |

Recommended: the first. "Private" here means what the privacy policy says (nothing leaves the phone except model downloads you choose and a cloud backup you set up, encrypted first); do not write "secure" or "safe".

## 4. Full description (4,000 characters or less; this text is 2,444 with its line breaks, each `<app name>` counted as its 10 characters)

Plain text. Play's full description allows only some formatting; which tags are accepted is UNVERIFIED (not read), so this uses short lines and hyphens only. No emoji. No capitals except at sentence starts. Replace `<app name>`.

```
<app name> is a photo and video gallery for Android that keeps your library on your phone. There is no account, no ads and no analytics. Nothing is uploaded unless you set up a cloud backup to storage of your own, encrypted on your phone first.

It reads the same library as your camera and your other apps, so your pictures are not moved into a hidden store. Open it and your photos are there.

Browse
- A timeline grouped by day, month or year, with a fast scroller. Pinch to change the tile size.
- Albums, favourites, videos and screenshots. Memories such as On this day and Trips.
- A dot-matrix world map of where your photos were taken, drawn on the phone. No map tiles are downloaded.
- Trash first: deleted items wait 30 days before they go.

Find
- Search by name, date and tags.
- Smart search is optional. Turn it on to find photos by what is in them, such as "bike" or "christmas tree". It uses a model that runs on your phone.

Edit
- Crop, adjust, filters and markup.
- Save as a copy, or replace the original. Replacing keeps an exact backup first and lets you undo for an hour.
- Cut out a subject and share it as a PNG sticker.

Keep it private
- The Vault holds photos and videos encrypted on the phone. Open it with a PIN, or your fingerprint or face.
- Blur the thumbnails of any folder.
- Sharing removes the photo's location by default.
- People is optional and off until you turn it on. It groups faces on the phone and never sends them anywhere.

Tidy up
- Cleanup finds duplicates, similar shots, screenshots, large files and blurry photos. You decide what goes, and it goes to Trash.
- Convert JPEG photos to smaller HEIC files. Originals go to Trash with Undo.

Make it yours
- Four looks, including an optional dot-matrix look. Seven accent colours. Light, dark and pure black.
- Large text, TalkBack support and reduced motion.

About the internet
<app name> connects to the internet to download model files you choose (Smart search, Live Text and Cutout use them) and, only if you set it up, to back up to cloud storage of your own, encrypted on your phone first, and to read that backup back when you browse it or restore from it. It asks first, names the files and where they come from, and sends none of your photos or data in a model download. Nothing else in the app uses the internet.

Needs Android 11 or newer. Photo access is asked for at first start. On Android 14 and newer you can allow only some photos.
```

Add these lines only after the branch is merged and checked in the build you submit (each is in a branch that was not merged when this was written):

- Live Text (only once its feature code is merged; its model is downloaded on request, about 15 MB), under Find: `- Live Text reads the words in a photo on the phone, so you can copy them and search them.`
- Drives and Back up (merged from `feat/usbbackup`), under Tidy up: `- Browse a USB drive or card and copy photos from it. Back up new photos to a folder or drive you choose, or, only if you set it up, to cloud storage of your own, encrypted on your phone first. It is always a copy, and the backup never deletes anything from the phone. Taking backed-up photos off the phone is a separate step, Free up space in Cleanup, that you start yourself.`

Claims in the text, and what backs each (code read on main b309490, 25 Dec 2026): no account, ads or analytics (shipped-artifacts list, no such library); timeline, fast scroller, albums, memories, Map (README and code); Trash 30 days (`PRIVACY.md`); editor, Replace original with backup and one hour Undo (README); Cut out (`ml/cutout`); Vault with PIN and biometric; blur (`PRIVATE-BLUR.md`); sharing removes location by default (`PRIVACY.md`); Cleanup and JPG to HEIC with Undo (`HEIC-CONVERT.md`); four looks, seven accents (README); Android 11 minimum (`minSdk = 30`). "Smart search ... uses a model that runs on your phone" is true; its results are not tuned on real photos yet (docs/SMART-SEARCH.md), so the text makes no claim about accuracy. Same for People.

## 5. Other listing fields

| Field | Value |
|---|---|
| Category | Photography. "Photography" is a Play category for apps (UNVERIFIED: category list not read). Photo gallery apps usually sit there. Do not pick Tools to look generic |
| Tags | Up to five from Play's list. Candidates: Photo gallery, Photo editor, Photo manager, Photography. Tag list not read: UNVERIFIED |
| Contact email | `<support email>` |
| Website | `<policy site URL>` (optional; use the page that hosts the policy, or leave empty) |
| Phone | Leave empty (optional, CONFIRMED 9859152) |
| Privacy policy | `<policy URL>` |
| Default language | English (United States) |
| App type, free or paid | App, free. A paid app or in-app purchases would show your full address on the profile (CONFIRMED, 13628312) |

### What's new (version 1.0; 500 characters or less is the usual Play limit, UNVERIFIED)

```
First release. Browse and search your photos and videos, edit them, keep private ones in an encrypted Vault, and tidy up duplicates and large files. No account, no ads, no analytics. Smart search, People and other model features are optional and off until you turn them on.
```

(273 characters.)

### Localisation plan

1. **English** (United States) at launch. The in-app text is English only.
2. **Hindi** next. It needs: the store text, screenshots in Hindi if the app is translated, a Hindi privacy policy or a note that the English one governs. The app itself is not translated, so a Hindi listing for an English app can mislead; wait until the app has Hindi strings or say "Interface in English" in the Hindi text. Play shows the store text in the user's language when you add one, and falls back to the default language otherwise (UNVERIFIED, not read).
3. Later, by install share, once it shows in the Console.

## 6. Screenshot shot list (8 phone screenshots)

Rules: **synthetic photos only.** Never use real photos or any private content. The later step that makes them seeds an emulator library with generated pictures (landscapes, objects, food, architecture, abstract colour fields; no faces, no children, no readable personal text, no real places that identify a person). Take them from the release build. Phone size, portrait, PNG or JPEG without alpha, 1080 px or more on the short side, aspect ratio not wider than 2.3 to 1 (CONFIRMED limit). No device frames, no added captions that make claims. Do not show the status bar with real notifications.

Why not the Vault: Vault screens come out black in screenshots by design (`PRIVACY.md`). Show the Privacy page instead.

| # | Screen and state | Look and mode | What it shows |
|---|---|---|---|
| 1 | Photos tab: memories strip at the top, then the timeline under Today and Yesterday, floating bar | Classic, light | The first thing a user sees. A full, colourful grid of synthetic photos |
| 2 | Viewer with the details sheet raised (date, camera, folder, file format) | Classic, dark | A landscape photo, details open, no GPS place text that names a real person's town: use a generic place |
| 3 | Cut out subject: subject lifted from a synthetic scene, white sticker border, preview on a see-through background | Classic, light | The "sticker" feature with an ordinary object (a teapot, a houseplant), not a character |
| 4 | Utilities: Map open, dot-matrix world, a few bright clusters | Dot, dark | The most distinctive screen and the Dot look |
| 5 | Search with a word typed ("beach") and results from tags and Smart search | Classic, light | A grid of synthetic beach and coast pictures |
| 6 | Editor: crop with the ratio chips, or Adjust with sliders | Minimal, light | A synthetic photo being edited, with the toolbar |
| 7 | Cleanup overview: Duplicates, Similar shots, Large files, Save space JPG to HEIC with the estimate | Compact, light | Counts and sizes; all synthetic |
| 8 | Settings > Privacy: the permission list read from Android, the file list with sizes, Internet row "Downloads off" | Classic, dark | The trust screen: what the app can and cannot do |

### Foldable screenshots (required from April 2027)

CONFIRMED (https://developer.android.com/blog/posts/google-play-adaptive-quality-standards, 18 Nov 2026): from April 2027 new apps and updates must include 3 foldable screenshots as well as the 2 phone screenshots. Take them in the foldable Android emulators (1:1 inner display, 4:3 inner display) after playtech checks the layout on them. Use shots 1, 4 and 5 above. They are not needed for a first release before April 2027, but add them early: Play Console accepts them now. Whether the app's layout is acceptable on a foldable is UNVERIFIED.

Extras if a ninth is wanted for the promo set (Play allows 8 per device type, so only if one above is dropped): Stats (a calendar of dots); a collage of the four looks.

Font scale and accessibility: take shot 1 once at 1.0 scale. Do not publish screenshots at 1.5 scale.

Review each screenshot before upload: no real name, no email, no home address, no real photo thumbnails, no notification text, no private folder names. Keep the owner's phone out of it: use the emulator.

## 7. Feature graphic (1024 by 500)

Generic brief (the icon is being redrawn, so nothing here depends on it):

- Size 1024 by 500, JPEG or 24-bit PNG with no alpha (CONFIRMED, 9866151).
- Content: the final app icon on one side, two phone screenshots (shots 1 and 4 above, synthetic photos) angled or side by side, and one short line of text.
- The line: pick one and keep it true. Examples: "Your photos stay with you." or "A gallery with no account." (Not "stay on your phone": a cloud backup can copy them, encrypted, to the user's own bucket.) No ranking, price, "free", "best", awards or Play program words (CONFIRMED rule for assets).
- Keep the important parts away from the edges. Play may crop the graphic in some views (UNVERIFIED, no page read), so keep text and icon at least 80 px inside every edge and the centre 800 by 300 free of anything that matters.
- Colour: use the app's own palette (the orange-red accent on a cream or near-black background). No gradients that look like another brand's. No rainbow wheel or pinwheel (a Google Photos and Apple Photos mark).
- Tone for the audience rule: calm and adult. No mascot, no cartoon face, no toy-like art (TARGET-AUDIENCE.md section 4).
- Do not show any real person, real photo or logo of another company.
- Do not write the name of a phone maker or another app.
- Text must be live in a font with a licence that allows use in images, or drawn as outlines from the app's own dot font (`DotFont.kt`, our own glyphs). No downloaded font without a licence check.

## 8. Checklist before pressing Save in the listing

1. Title 30 characters or less, no emoji, no ranking words.
2. Short description 80 or less. Full description 4,000 or less.
3. The listing never says "no internet" or "works without internet" in absolute terms.
4. The privacy policy URL opens without a login and matches the app's behaviour.
5. Icon and feature graphic meet the limits in section 1.
6. Eight screenshots, all synthetic, all reviewed.
7. The developer name on the listing appears in the privacy policy (CONFIRMED rule, 10144311).
