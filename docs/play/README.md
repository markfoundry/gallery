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
| Recruit 12 testers and keep them opted in for 14 days in a row | The plan: `ACCOUNT-AND-RELEASE.md` section 3b |
| Answer Google's emails | Facts for the answer |

## The order of steps

Steps that can happen at the same time are on one line.

1. **Settle what is still open** (Decisions, below): the store name, where the policy lives, the support email.
2. Read `ACCOUNT-AND-RELEASE.md`. Create the developer account. Install the Play Console app on an Android phone for the device check.
3. In parallel: the integrator merges the remaining branches; playtech merges signing and the checks; the owner creates the upload key and books the lawyer check for People (`LEGAL.md` section 3.6, condition 6); the builders do the People copy fixes and the model-download changes.
4. Host the privacy policy. Fill the placeholders in `PRIVACY-POLICY.md` and `site/privacy.html` (app name, developer name, support email, effective date). Put the page online. Check that it opens logged out.
5. Make the store name final, then the screenshots and the feature graphic (a later step; shot list in `LISTING.md`), using synthetic photos only.
6. Record the demo videos from the scripts in `PERMISSIONS.md`. Upload as unlisted YouTube videos.
7. Build the signed `.aab`. Run the 16 KB check (`tools/play/check-16kb.py`, playtech). Upload to **Internal testing** first. Read every warning in the Console.
8. Fill App content: privacy policy, ads, app access, content rating, target audience, Data safety, government, financial, health, photo and video permissions, foreground services. See `ACCOUNT-AND-RELEASE.md` section 10.
9. Start the **Closed test** with 20 testers, following `ACCOUNT-AND-RELEASE.md` section 3b (recruit, run, top up, week by week). The clock is 14 days in a row with at least 12 opted in.
10. Apply for production when the clock is done. Wait for Google. Publish.
11. After launch: plan the first update around the April and August 2027 dates (`ACCOUNT-AND-RELEASE.md` section 7b).

## Timeline

Best case about six weeks from the day the account is created and verified, and plan for eight, week by week in `ACCOUNT-AND-RELEASE.md` section 3b.5. Earlier estimate: five to seven weeks from paying the fee to production (UNVERIFIED estimate: built from the CONFIRMED 12 testers, 14 days, up to seven days for the production-access review, and up to seven days or longer for app review). The 14-day clock cannot be shortened. Details in `ACCOUNT-AND-RELEASE.md` section 8.

## The five facts the owner must know

1. **A new personal account cannot publish until a closed test has run.** 12 testers, opted in for 14 days in a row, then an application that Google reviews (CONFIRMED, https://support.google.com/googleplay/android-developer/answer/14151465). This is the long pole.
2. **"No internet" is no longer true, and the answers must say so.** The app declares INTERNET for optional model downloads. The privacy policy, Data safety form and listing say "downloads only; nothing of yours is sent". The Data safety answer I recommend is "no data collected", with one judgement call that the owner must confirm in the live form (`DATA-SAFETY.md` section 4).
3. **The foreground service declaration is the likeliest review stumbling block.** Play wants a user-started action and a video per use case, and no Play page lists "analyse or index photos" as a use case (CONFIRMED, answer/13392821). The app only goes foreground when the user taps a button. Whether conversion should be `mediaProcessing` instead of `dataSync` is a decision for playtech (`PERMISSIONS.md` section 5).
4. **The in-app privacy policy and the April 2027 rules.** Play requires the policy "link or text within the app itself" (CONFIRMED, answer/10144311) but the app has no web link by design, and a test forbids one. From April 2027, new apps and updates need 3 foldable screenshots and Tier 3 adaptive quality (CONFIRMED, a blog post, 18 Nov 2026); nobody has tested the app on a foldable.
5. **People and the name.** People is decided: it ships opt-in in release 1, with seven conditions (`LEGAL.md` section 3.6). The face model's training data is still not stated anywhere I could read, and no court or regulator has ruled on the weights. Two US court rulings (Barnett v. Apple, G.T. v. Samsung) side with on-device face grouping where the maker never holds the data, but they are early-stage rulings and the other laws are unsettled, so the lawyer check stays. The store name is still open: none of six candidates is clear, and "Photos" collides with Google, Apple and Microsoft apps.

## Decisions

### Taken by the owner on 25 Dec 2026

| # | Decision | What follows | Where |
|---|---|---|---|
| 1 | **People ships in release 1, opt-in** | Seven conditions, each with a type (code, copy, owner) and its state today | `LEGAL.md` section 3.6 |
| 2 | **Licence: option A.** Reword About, keep PolyForm Strict for the code | Exact replacement sentences for the About rows | `LEGAL.md` section 5.3 |
| 3 | **Account type: personal** | The 12 testers for 14 days gate applies. Recruit, run, top-up and week-by-week plan | `ACCOUNT-AND-RELEASE.md` section 3b |
| 4 | **Store name: not yet.** A names agent is choosing (`docs/brand/NAMES.md` will land on main) | Placeholder `<app name>` stays. The exact files to change are listed below | "When the name is decided", below |
| 5 | **Cutout and Live Text models are downloaded on request** through the catalogue, same consent flow as Smart search. Only the two People face models are inside the APK | Docs updated: `DATA-SAFETY.md`, `PERMISSIONS.md`, `PRIVACY-POLICY.md`, `site/privacy.html`, `LEGAL.md`, `LISTING.md`. The app code follows: Cutout on `feat/cutoutdl` (finding F1 fixed); the other findings below are not part of that branch | Findings |

### Still open (owner)

1. **Store name** (waiting for `NAMES.md`). The package `com.markfoundry.gallery` is permanent once the app exists in the Console (CONFIRMED, answer/9859152), but it can stay as it is.
2. **Where the privacy policy lives:** a public URL, not a PDF, not editable (CONFIRMED, answer/10144311). The repository is private and nothing has been published.
3. **Public support email.**
4. **When to book the lawyer check for People** (condition 6): before the production release at the latest.
5. For the builders: make Live Text read the downloaded files, and name the OCR dictionary file (finding F2; `LEGAL.md` section 2, gap 8). The Cutout file is already out of the APK (`feat/cutoutdl`, finding F1).

## When the name is decided: exactly what changes

The working name "Photos" is written by hand in many places, so the change is more than one string. Search with `grep -rn '\bPhotos\b'` and read each hit: many mean the photos themselves ("Photos tab"), not the app. The package name `com.markfoundry.gallery` and `rootProject.name = "gallery"` do **not** change.

| Where | Exactly what | Who |
|---|---|---|
| `app/src/main/res/values/strings.xml` line 3 | `app_name`. The launcher label (`AndroidManifest.xml` `android:label`) and the screens that read `R.string.app_name` follow | builders |
| `ui/settings/AboutPage.kt` | Delete the "Working name" row. Licence and Network rows: new text in `LEGAL.md` section 5.3 | builders |
| `net/ModelGateway.kt` line 47 | `USER_AGENT = "Photos-model-download"`. If it changes, also `net/ModelGatewayTest.kt` (line 139), `net/ModelDownloaderTest.kt` (line 97), `docs/models.md` (lines 418, 503, 510), `PRIVACY.md` (line 116), `docs/play/PRIVACY-POLICY.md` (section "Network use") and `site/privacy.html` | builders |
| About 111 files under `app/src/main` and 35 under `app/src/test` | Hard-coded "Photos" in user-visible text (for example `ui/models/ModelsText.kt`, `ui/dates/DateEditText.kt`, `ui/vault/VaultCopy.kt`, `convert/ConvertText.kt`) and the tests that assert it. Use `stringResource(R.string.app_name)` or one shared constant for the ones that mean the app, so the next rename is one line | builders (one pass, one owner) |
| `NOTICE` lines 1 and 163 | "Photos (working name)" and "Photos runs it the way rembg does" | builders |
| `README.md` (about 40 mentions), `PRIVACY.md` (18), `site/index.html` (22) | The name, the title and the "A final name" line under "Coming next" | builders |
| `docs/play/PRIVACY-POLICY.md` (7 placeholders), `site/privacy.html` (8) | Replace `<app name>` (shown as `&lt;app name&gt;` in the page). Re-read the user-agent line | us |
| `docs/play/LISTING.md` | Section 2: the final title (30 characters or less). Sections 3 and 4: the descriptions use `<app name>` (4 places); recount characters. Section 7: the feature graphic line | us |
| `docs/play/PERMISSIONS.md` (2 placeholders), `docs/play/LEGAL.md` section 6, and this file | Replace the placeholder; re-run the checks below on the final string | us |
| Other `docs/*.md` | About 20 files say "Photos" (`docs/PLAN.md`, `docs/models.md`, `docs/SMART-SEARCH.md` and others). Low priority | builders |
| Play Console | Store name, short and full description, the screenshots if they show the title, the feature graphic text, support email, privacy policy URL (its path must not carry the old name) | owner |
| Before paying anything on the final name | Play search, App Store search, `.com` and `.app` lookups, and the trademark registers (`LEGAL.md` section 6.3) | owner |

## Re-check after the merges

The docs were written against main b309490 and updated for aa92dc7 (the pack merged, then the owner's decisions of 25 Dec 2026). Some branches are still not merged. After each merge, re-read the line named here.

| Change | What to re-check |
|---|---|
| `feat/livetext` merged | The OCR files must be downloaded through the catalogue, not bundled (decision 25 Dec 2026): check `app/src/main/assets/models/` has no OCR file. `PRIVACY-POLICY.md` and `PRIVACY.md` model list (already say downloaded). `LISTING.md` section 4 (add the Live Text line). `LEGAL.md`: PaddleOCR and RapidOCR licence texts (the branch adds `res/raw/licence_apache_2_paddleocr.txt`, `licence_apache_2_rapidocr.txt`). Does it store recognised text in a file? If so add it to the policy |
| `feat/usbbackup` merged | `PRIVACY-POLICY.md` and `site/privacy.html` (the permission table says "a backup" in the background row: remove the word if the branch is not in the build). `PERMISSIONS.md` section 5 use case 5 and script F. `LISTING.md` section 4 (add the drive line). `DATA-SAFETY.md` section 6 (user-initiated copies). It adds no permission; only the foreground service comment changes |
| `feat/icon3d` merged | `LISTING.md` section 7 (feature graphic uses the final icon). `TARGET-AUDIENCE.md` section 4 (the icon must not look child-directed). The listing icon is a 512 by 512 32-bit PNG up to 1024 KB (CONFIRMED) |
| `feat/playtech` merged | `ACCOUNT-AND-RELEASE.md` sections 5 and 6 (script names, the check). The merged-manifest allow-list must still equal the table in `PERMISSIONS.md` section 1. Whether conversion uses `mediaProcessing` |
| Cutout reads the downloaded file (finding F1 fixed on `feat/cutoutdl`) | `assets/models/cutout_u2netp.onnx` is gone, `ml/cutout/CutoutAndroid.kt` reads the download through `CutoutModelSource`, the first use shows the consent sheet. `DATA-SAFETY.md` section 9 F1 can be removed once merged |
| Any change to the model downloads, the hosts or the headers | `PRIVACY-POLICY.md` section "Network use", `DATA-SAFETY.md` sections 4 and 5, the in-app consent sheet |
| Store name chosen | Replace `<app name>` in every file; re-run the Play search, domain and trademark checks on the exact string |

## Findings: documents and code that disagree (25 Dec 2026, main aa92dc7)

| # | Where | What | Effect |
|---|---|---|---|
| F1 | `PRIVACY.md` and `docs/models.md` section 10 vs the code | Say Cutout is downloaded, and since 25 Dec 2026 that is the decision | **Fixed on `feat/cutoutdl`:** the file is out of `app/src/main/assets/models/`, `ml/cutout/CutoutAndroid.kt` reads the download and `CutoutModelFile.kt` says so. The Play docs already said "downloaded" |
| F2 | `PRIVACY.md` and `docs/models.md` section 10 vs `feat/livetext` | Say Live Text is downloaded (the decision). The branch bundles the two OCR files in the APK and its `NOTICE` says "bundled in the app" | Builders: change the branch to read the files from the catalogue before it merges |
| F3 | `app/build.gradle.kts` line 198 | Comment says "Models are not bundled". The two People models are bundled | Comment only: "the two People models are bundled, the others are downloaded" |
| F4 | `ui/onboarding/OnboardingCopy.kt` | The welcome said "Four Looks" while README and site said five | Resolved 29 Dec 2026: Magazine was removed, so the welcome, README, site and listing all say four |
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
| F15 | `ui/settings/AboutPage.kt` and `README.md` licence section | The About text says "Free for personal and other noncommercial use". The Play agreement lets users use the product and says it wins over a conflicting end-user licence (s5.3) | Decided (option A): new text in `LEGAL.md` section 5.3 |
| F16 | CLIP base model card (huggingface.co/openai/clip-vit-base-patch32) | Says any deployed use is "out of scope" and that surveillance and facial recognition are "always out-of-scope". That is intended-use text, not a licence term. The app uses CLIP for text-to-image search on the phone | Know it exists; see `LEGAL.md` section 4 |
| F17 | `ui/people/PeopleStates.kt` line 73, `settings/OpenSourceLicences.kt` line 66 | They say "Face recognizer" and "SFace face recognizer (People)". The People decision (condition 5) says never to call it face recognition | Builders: "face grouping model" (`LEGAL.md` section 3.6) |
| F18 | `ui/settings/AboutPage.kt` | A "Working name" row says the name is a working name | Delete it when the name is final (`LEGAL.md` section 5.3) |
| F19 | The whole app | "Photos" is typed by hand in about 111 source files and 35 test files, so a rename is a project, not a string | See "When the name is decided" |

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
