# Getting the app on Google Play: the non-code work

Written 25 Dec 2026 on branch `feat/playdocs`. These documents are the checklist for everything a Play submission needs that is not code. They were written from the code on main b309490 (in-app model downloads merged) and from the Google pages named in each file.

## How to read the tags

- **CONFIRMED (URL, read 25 Dec 2026)**: the page text said it. Quotes are one short phrase.
- **UNVERIFIED**: from memory, from a search summary, from a page I could not read, or my own estimate. Every one of these needs a check by the owner before it is relied on.
- Pages were read through a tool that summarises and trims quotes. Quotes in these files are as that tool returned them, one short phrase each, and may be cut short.
- The Play Console itself is behind a login and was not seen. Where a file says "the form asks", it comes from a Help page, and the live form may differ. The owner reads each form and compares.
- Google's Help pages show no "last updated" date, only "(c) 2026 Google". The numbers here are as of the day read.

## The files

| File | What it is | When you use it |
|---|---|---|
| `README.md` | This index, the order of steps, what to re-check after merges, findings | First |
| `ACCOUNT-AND-RELEASE.md` | The account, the testing gate (12 testers, 14 days), signing, tracks, dates, the timeline, rejection risks | Before paying the fee, and at release |
| `PRIVACY-POLICY.md` and `../../site/privacy.html` | The public privacy policy, as Markdown and as a styled local page | Host it, then paste the URL in the Console |
| `DATA-SAFETY.md` | The Data safety form, answered from the code | App content > Data safety |
| `PERMISSIONS.md` | Every permission, the declaration texts to paste, and seven demo-video scripts | App content > permissions and foreground service forms |
| `CONTENT-RATING.md` | The IARC questionnaire answers | App content > Content rating |
| `TARGET-AUDIENCE.md` | Why the app is not for children, what to select | App content > Target audience |
| `LISTING.md` | Name rules, short and full description, What's new, screenshot list, feature graphic brief | Store listing |
| `LEGAL.md` | Licences of everything inside the app, the face-model training data question, trademarks and names | Decisions on People and the name |

## Who does what

| Owner (only you can) | Us |
|---|---|
| Choose the store name, the account type, the public support email, where the policy is hosted | Options, risks and a recommendation in each file |
| Pay the fee, verify identity, install the Play Console app on a phone | Nothing |
| Type the upload-key password and back up the keystore | `tools/play/make-upload-key.sh` (playtech) |
| Record the demo videos and upload them as unlisted | Scripts in `PERMISSIONS.md` |
| Fill every form and press Publish | Texts to paste |
| Recruit 12 testers and keep them opted in for 14 days in a row | Nothing |
| Answer Google's emails | Facts for the answer |

## The order of steps

Steps that can happen at the same time are on one line.

1. **Decide five things now** (Decisions, below). Nothing else can finish without them.
2. Read `ACCOUNT-AND-RELEASE.md`. Create the developer account. Install the Play Console app on an Android phone for the device check.
3. In parallel: the integrator merges the remaining branches; playtech merges signing and the checks; the owner creates the upload key; the owner decides People (`LEGAL.md` section 3).
4. Host the privacy policy. Fill the placeholders in `PRIVACY-POLICY.md` and `site/privacy.html` (app name, developer name, support email, effective date). Put the page online. Check that it opens logged out.
5. Make the store name final, then the screenshots and the feature graphic (a later step; shot list in `LISTING.md`), using synthetic photos only.
6. Record the demo videos from the scripts in `PERMISSIONS.md`. Upload as unlisted YouTube videos.
7. Build the signed `.aab`. Run the 16 KB check (`tools/play/check-16kb.py`, playtech). Upload to **Internal testing** first. Read every warning in the Console.
8. Fill App content: privacy policy, ads, app access, content rating, target audience, Data safety, government, financial, health, photo and video permissions, foreground services. See `ACCOUNT-AND-RELEASE.md` section 10.
9. Start the **Closed test** with 15 to 20 testers. The clock is 14 days in a row with at least 12 opted in.
10. Apply for production when the clock is done. Wait for Google. Publish.
11. After launch: plan the first update around the April and August 2027 dates (`ACCOUNT-AND-RELEASE.md` section 7b).

## Timeline

Estimated five to seven weeks from paying the fee to production (UNVERIFIED estimate: built from the CONFIRMED 12 testers, 14 days, up to seven days for the production-access review, and up to seven days or longer for app review). The 14-day clock cannot be shortened. Details in `ACCOUNT-AND-RELEASE.md` section 8.

## The five facts the owner must know

1. **A new personal account cannot publish until a closed test has run.** 12 testers, opted in for 14 days in a row, then an application that Google reviews (CONFIRMED, https://support.google.com/googleplay/android-developer/answer/14151465). This is the long pole.
2. **"No internet" is no longer true, and the answers must say so.** The app declares INTERNET for optional model downloads. The privacy policy, Data safety form and listing say "downloads only; nothing of yours is sent". The Data safety answer I recommend is "no data collected", with one judgement call that the owner must confirm in the live form (`DATA-SAFETY.md` section 4).
3. **The foreground service declaration is the likeliest review stumbling block.** Play wants a user-started action and a video per use case, and no Play page lists "analyse or index photos" as a use case (CONFIRMED, answer/13392821). The app only goes foreground when the user taps a button. Whether conversion should be `mediaProcessing` instead of `dataSync` is a decision for playtech (`PERMISSIONS.md` section 5).
4. **The in-app privacy policy and the April 2027 rules.** Play requires the policy "link or text within the app itself" (CONFIRMED, answer/10144311) but the app has no web link by design, and a test forbids one. From April 2027, new apps and updates need 3 foldable screenshots and Tier 3 adaptive quality (CONFIRMED, a blog post, 18 Nov 2026); nobody has tested the app on a foldable.
5. **Two choices need the owner:** the store name ("Photos" collides with Google, Apple and Microsoft apps; none of six candidates is clear) and whether People ships. The face model's training data is not stated anywhere I could read, and no court or regulator has ruled on the weights. Two US court rulings (Barnett v. Apple, G.T. v. Samsung) side with on-device face grouping where the maker never holds the data, but they are early-stage rulings and the other laws are unsettled. I recommend shipping opt-in with seven conditions after a lawyer's check, or leaving People out of release one. See `LEGAL.md` sections 3 and 6.

## Decisions needed from the owner

1. **Store name** (`LEGAL.md` section 6). The package `com.markfoundry.gallery` is permanent once the app exists in the Console (CONFIRMED, answer/9859152), but it can stay as it is.
2. **People:** A, ship opt-in with seven conditions and a lawyer check (recommended), B, leave it out of release one, or C, swap the model (not possible today) (`LEGAL.md` section 3.5).
3. **Where the privacy policy lives** (a public URL, not a PDF, not editable: CONFIRMED, answer/10144311). The repository is private and nothing has been published.
4. **Public support email.**
5. **Account type:** a personal account shows the legal name and country publicly (CONFIRMED, answer/13628312); an organization needs a registered organization and a D-U-N-S number.
6. **What users read about our licence** in the Play build: A (change the About text, keep PolyForm for the code), B (add an end-user agreement) or C (change the repository licence) (`LEGAL.md` section 5.3).
7. **Which legal owner publishes** (a person or an organisation): the licence line and the grant to Google follow from it (`LEGAL.md` section 5.4).
8. For the integrator, not the owner: whether Cutout and Live Text models are bundled or downloaded (see findings), and which OCR dictionary file ships.

## Re-check after the merges

The docs were written against main b309490. Three branches were not merged. After each merge, re-read the line named here.

| Change | What to re-check |
|---|---|
| `feat/livetext` merged | `PRIVACY-POLICY.md` and `PRIVACY.md` model list (bundled or downloaded). `LISTING.md` section 4 (add the Live Text line). `LEGAL.md`: PaddleOCR and RapidOCR licence texts (the branch adds `res/raw/licence_apache_2_paddleocr.txt`, `licence_apache_2_rapidocr.txt`). Does it store recognised text in a file? If so add it to the policy |
| `feat/usbbackup` merged | `PRIVACY-POLICY.md` and `site/privacy.html` (the permission table says "a backup" in the background row: remove the word if the branch is not in the build). `PERMISSIONS.md` section 5 use case 5 and script F. `LISTING.md` section 4 (add the drive line). `DATA-SAFETY.md` section 6 (user-initiated copies). It adds no permission; only the foreground service comment changes |
| `feat/icon3d` merged | `LISTING.md` section 7 (feature graphic uses the final icon). `TARGET-AUDIENCE.md` section 4 (the icon must not look child-directed). The listing icon is a 512 by 512 32-bit PNG up to 1024 KB (CONFIRMED) |
| `feat/playtech` merged | `ACCOUNT-AND-RELEASE.md` sections 5 and 6 (script names, the check). The merged-manifest allow-list must still equal the table in `PERMISSIONS.md` section 1. Whether conversion uses `mediaProcessing` |
| Any change to the model downloads, the hosts or the headers | `PRIVACY-POLICY.md` section "The one network use", `DATA-SAFETY.md` sections 4 and 5, the in-app consent sheet |
| Store name chosen | Replace `<app name>` in every file; re-run the Play search, domain and trademark checks on the exact string |

## Findings: documents and code that disagree (25 Dec 2026, main b309490)

| # | Where | What | Effect |
|---|---|---|---|
| F1 | `PRIVACY.md` (Model downloads table, Third parties) and `docs/models.md` section 10 | Say the Cutout model is downloaded. On main it is bundled (`app/src/main/assets/models/cutout_u2netp.onnx`, read by `ml/cutout/CutoutModelFile.kt`) and nothing asks to download it | Integrator decides. The Play policy text is written to survive either |
| F2 | `PRIVACY.md` and `docs/models.md` section 10 vs `feat/livetext` | The catalogue lists Live Text (PP-OCRv4) as downloaded. The Live Text branch bundles the two files in the APK (its `NOTICE` says "bundled in the app") | Same |
| F3 | `app/build.gradle.kts` line 198 | Comment says "Models are not bundled", but three ONNX files are in `assets/models/` | Comment only |
| F4 | `ui/onboarding/OnboardingCopy.kt` | The welcome says "Four Looks"; README and site say five | Check which is right before screenshots |
| F5 | `settings/OpenSourceLicences.kt` vs `NOTICE` | ONNX Runtime is "(People, on the phone)" in the app and "(People and Smart search, on the phone)" in NOTICE | Wording only |
| F6 | `NOTICE` (CLIP block) | Says the CLIP licence text "has not yet been compared with the LICENSE file in the CLIP repository". I compared it on 25 Dec 2026: the app's text matches upstream | Update the `NOTICE` sentence (`LEGAL.md` section 2) |
| F7 | Natural Earth | The map's land mask comes from Natural Earth. No credit appears in `NOTICE` or the app | Not legally needed (public domain); see `LEGAL.md` |
| F8 | `README.md` line 205 ("Coming next") | Lists "Save space: JPG to HEIC" as "In progress", but it is merged (`convert/ConvertWorker.kt`, Cleanup > Save space) | README is stale on one line |
| F9 | `ui/settings/AboutPage.kt` | Shows "Copyright (c) 2026" and the owner's legal name. For a personal Play account the legal name is public anyway | Only a note |
| F10 | `tools/play/` | Does not exist on main yet. `make-upload-key.sh` and `check-16kb.py` were seen only in the playtech worktree, uncommitted | These docs name them; confirm after the merge |
| F11 | Play requires a privacy policy link or text inside the app | The app has no web link by design (`NetworkOnlyInNetTest` forbids web addresses outside the catalogue) | See `PERMISSIONS.md` section 7. Decision for playtech and the owner |
| F12 | `NOTICE` and `OpenSourceLicences.kt` for JSR 305 | They say Apache-2.0 (as the Maven POM does). The licence file in the JSR 305 reference-implementation mirrors reads as New BSD, with no copyright line found | Pick one and say why (`LEGAL.md` section 2, gap 5) |
| F13 | ONNX Runtime | The app ships the MIT text only. ONNX Runtime's own `ThirdPartyNotices.txt` (BSD-3, Apache-2.0, MPL-2.0 and others) is not shipped, and whether it must be is UNVERIFIED | Biggest licensing gap. Add it to the licence page (`LEGAL.md` section 2, gap 1) |
| F14 | SFace credit line in `NOTICE` and the app | Credits "OpenCV Zoo" as the author. No file names the Zoo as the copyright holder of SFace, and the upstream SFace repository states no licence | Reword (`LEGAL.md` section 2, gap 2) |
| F15 | `ui/settings/AboutPage.kt` and `README.md` licence section | The About text says "Free for personal and other noncommercial use". The Play agreement lets users "use the Product" and says it wins over a conflicting end-user licence (s5.3) | Owner decides the wording for the Play build (`LEGAL.md` section 5) |
| F16 | CLIP base model card (huggingface.co/openai/clip-vit-base-patch32) | Says any deployed use is "out of scope" and that surveillance and facial recognition are "always out-of-scope". That is intended-use text, not a licence term. The app uses CLIP for text-to-image search on the phone | Know it exists; see `LEGAL.md` section 4 |

## Everything marked UNVERIFIED, in one place

The full list, file by file, is in the "UNVERIFIED" tags. The ones that matter most:

- The Play Console form fields and demo-video limits for the photo and video declaration (login wall).
- Whether `MANAGE_MEDIA` triggers any Console question (no Play page mentions it).
- Whether a plain download from huggingface.co or github.com makes the phone's IP address "collected" (the Data safety page does not address it).
- Whether the Data safety form's security questions are shown to an app that answers "no data".
- The typical content rating for a gallery app, and the right audience choice for a tool app.
- What happens at the 6-hour `dataSync` limit with WorkManager 2.11.2 (no `onTimeout` in the app).
- Whether the app meets the April 2027 Tier 3 adaptive quality rule.
- Review times for a new account (no page gives one).
- Whether an organization account is exempt from the closed-testing gate (the page covers personal accounts only).
- 2-step verification as a current requirement (only a 2021 blog post says it).
- Whether ONNX Runtime's `ThirdPartyNotices.txt` must ship with the app, whether the Apache NOTICE files of Kotlin libraries must, and which licence JSR 305 is under (`LEGAL.md` section 2).
- Who holds the copyright on the SFace weights, and the training data of the zoo's YuNet and SFace files (`LEGAL.md` section 3.1).
- Anything about the Illinois, Texas, California and India statutes from the official text (the official sites did not load; secondary copies were used), and the Seventh Circuit opinion in G.T. v. Samsung (read only through quotations).
- Whether Play has any rule on face or biometric data in photo apps (the User Data page read had none), and any rule on repository licences beyond the IP policy.
- Trademark status of all six name candidates (the registers were blocked or JavaScript-only; the owner must search).
- Everything else in `LEGAL.md` marked UNVERIFIED (see there).
