# Account and release: what only the owner can do, and the order of it

Tags: **CONFIRMED (URL, read 25 Dec 2026)** means the page text said it. **UNVERIFIED** means memory, a summary, a page that was blocked or unreadable, or my own estimate. Help pages show no "last updated" date unless noted, so numbers are as of the read date. The Play Console is behind a login and was not seen.

## 1. Who does what

| Step | Owner | Us (builders) |
|---|---|---|
| Decide account type, legal name shown on the listing, support email, store name | Yes | Options and risks in this folder |
| Pay the fee, verify identity, verify a phone, add 2-step verification | Yes. Cannot be done for you | Nothing |
| Create the upload key (a password only you type) and back it up | Yes | `tools/play/make-upload-key.sh` (playtech) |
| Build the signed app bundle | Run the command | playtech sets up signing and checks |
| Host the privacy policy at a public URL | Yes | The text and the page (`PRIVACY-POLICY.md`, `site/privacy.html`) |
| Fill every form in the Console (App content, store listing) | Yes. Copy from this folder | The texts |
| Record the demo videos and put them on YouTube as unlisted | Yes | The scripts (`PERMISSIONS.md`) |
| Screenshots and the feature graphic | Approve | A later step makes them (`LISTING.md`) |
| Recruit 12 testers for 14 days | Yes | The plan in section 3b |
| Press "Apply for production", press "Publish" | Yes | Nothing |
| Answer Google's emails and appeals | Yes | Facts for the answer |

## 2. The account

### 2.1 Facts (all read 25 Dec 2026)

- **Fee.** CONFIRMED (https://support.google.com/googleplay/android-developer/answer/6112435): "There is a US$25 one-time registration fee." Cards: Mastercard, Visa, American Express, Discover (US only), Visa Electron (non-US). "Google Play does not accept prepaid cards."
- **Types.** CONFIRMED (same page): personal and organization. The registrant needs "an active Google Account" and must be "at least 18 years of age".
- **Identity.** CONFIRMED (same page): "Google may require a valid government ID and a credit card, both issued under your legal name." The payments profile must match: CONFIRMED (https://support.google.com/googleplay/android-developer/answer/10841920) "All submitted documents must exactly match the information in your payment profile." Verification "may take a few days" (https://support.google.com/googleplay/android-developer/answer/14177239); payment-method verification "can take up to five days" (13628312). Both vague. Do not plan to the day.
- **Phone, email, one-time passwords.** CONFIRMED (https://support.google.com/googleplay/android-developer/answer/13628312): the contact email, contact phone and developer email are verified with a one-time password and must stay working for as long as the account exists.
- **Android device check.** CONFIRMED (6112435): "personal account owners must verify access to an Android device using the Play Console mobile app before publishing apps."
- **2-step verification.** The Help pages I read do not mention it (UNVERIFIED as a current rule). A 2021 blog post (https://android-developers.googleblog.com/2021/06/play-dev-id-requirements-2-step.html, dated 28 June 2021) says it becomes a requirement for new accounts. Turn it on anyway.
- **Public details for a personal account.** CONFIRMED (13628312): "Google displays your legal name, your country (based on your legal address), and your developer email address". If you monetise, Google displays your full address. For a free app with no purchases, the address stays private. The contact phone is for Google only unless you have trader status (UNVERIFIED how that works in your country). Your developer name can differ from your legal name, but **the legal name is shown too**. If the owner does not want a legal name on a public page, the choice is an organization account (needs a registered organization and a D-U-N-S number: CONFIRMED in https://support.google.com/googleplay/android-developer/answer/10840893). The GitHub organization `markfoundry` is not a legal entity by itself (UNVERIFIED for the owner's case).
- **Dormant accounts.** CONFIRMED (https://support.google.com/googleplay/android-developer/answer/11605267): an account can be closed if it is over a year old with no app submitted for review, or its apps total under 1,000 installs and the account has not been used for 180 days and its phone and email are not verified. The registration fee "will not be refunded".

### 2.2 Recommendation

**Decided (owner, 25 Dec 2026): a personal account**, because the owner is an individual and `markfoundry` is not a company. The cost is that the legal name and country are public. It also means the testing gate in section 3 applies, and section 3b is the plan for it.

## 3. The testing gate for new personal accounts (the biggest time cost)

- **Rule.** CONFIRMED (https://support.google.com/googleplay/android-developer/answer/14151465, "App testing requirements for new personal developer accounts", read 25 Dec 2026, no page date): "Developers with personal accounts created after November 13, 2023, must run a closed test", "with a minimum of 12 testers who have been opted in continuously for at least 14 days". The testers must "remain opted in" for the whole 14 days. Production and Pre-registration "remain disabled until developers meet these testing requirements". Another page (https://support.google.com/googleplay/android-developer/answer/9859454) says open testing is gated too (CONFIRMED on that page only).
- **Earlier numbers.** The Google blog of 9 November 2023 said 20 testers for two weeks (https://android-developers.googleblog.com/2023/11/ensuring-high-quality-apps-on-google-play.html). An update note in that post dated 11 December 2024 says "12 instead of 20 testers". The current page says 12. No page I read says 20 now.
- **Applying.** CONFIRMED (14151465): on the Dashboard, "Apply for production". The form has three parts: about your closed test (how you found testers, how they engaged, a summary of feedback and how you collected it), about the app (target audience, value proposition, estimated first-year installs), and production readiness ("Describe any changes made to your app or game based on what you learned from your closed test."). Review "usually takes seven days or less, but can occasionally take longer."
- **If Google wants more.** CONFIRMED (14151465): you "may need to continue running your closed test", for example with fewer than 12 opted-in testers. The page does not say how long before you can re-apply (UNVERIFIED).
- **The 14 days must be consecutive** (a second Play page read for this, answer/9859152 via the page-reading tool; the first page says "continuously"). **Internal testing** is optional (CONFIRMED, 14151465) and does not count toward the 12.
- **Does this apply to an organization account?** The page only describes personal accounts. UNVERIFIED for organizations.
- **Practical tip (UNVERIFIED, community only):** testers who leave do not count. Recruit 15 to 20 to be safe.
- **How to add testers.** CONFIRMED (https://support.google.com/googleplay/android-developer/answer/9845334): email lists or Google Groups. Up to 200 lists per account, 50 per track, 2,000 testers per list. The opt-in link "can take several hours to become available". The opt-in link appears only when the app status is Published (on the test track).

## 3b. The closed test plan (personal account)

Facts below are CONFIRMED from https://support.google.com/googleplay/android-developer/answer/14151465 and https://support.google.com/googleplay/android-developer/answer/9845334, read again on 25 Dec 2026, unless marked UNVERIFIED. The plan itself is mine.

### 3b.1 What the pages say that shapes the plan

- At least 12 testers, opted in continuously for 14 days. A tester who opts in, leaves before 14 days and comes back must make the 14 days consecutive. Testers who leave early do not count. The page does not say whether the clock restarts for the whole group if the count dips below 12, or whether the count must stay at 12 on every day. It says only that 12 must have the 14 days when you apply. Plan as if every day matters.
- The page does not say testers must install or use the app. The application form still asks whether testers used the features and how well their use matched real use, so engagement matters.
- Testers need a Google account. The opt-in link appears only when the app's status is "Published" on the test track, and for the first publication it can take several hours. The app cannot be found by searching Play, so you must send the link.
- Testers cannot write public reviews of a test build. Give a feedback email or URL; testers can also send private feedback through Play. The Console has a Testing feedback page. You must summarise the feedback in the application.
- Adding people: an email list (a CSV upload **overwrites** earlier addresses on that list) or a Google Group (no size limit; people join the group first). How to remove one tester: the page does not say (UNVERIFIED).
- The application asks: how easy recruiting was, whether testers used all the features, how their use differed from real use, the feedback and how you collected it, your audience, your value proposition, a first-year install range, what you changed because of the test, and why you think the app is ready. Review "usually takes seven days or less".
- If Google is not satisfied you must keep the test running, for example because fewer than 12 are opted in or engagement is low. The page gives no re-apply wait (UNVERIFIED).

### 3b.2 Recruit

- **Target: 20 people who say yes, to keep at least 12.** Add all 20 to the track from the start. Keep 10 more addresses ready for the same-day top-up (section 3b.4).
- **Who** (Google's own list): friends, family, colleagues, classmates, people in communities where gallery users are. Ask for a mix: at least three phone makers, at least two on Android 11 or 12, at least two on Android 15 or newer, one small-screen phone.
- **Each tester needs**: an Android phone on Android 11 or newer (`minSdk = 30`), a 64-bit ARM chip (the build ships `arm64-v8a` only; most phones from about 2017 on have one: UNVERIFIED), a Google account, and the Play Store. A tablet, an emulator or a Chromebook is not a safe bet.
- **What to collect** (before Day 0 of the clock): the Google-account email each person will use. A work or school address that is not a Google account will not work. Keep a private sheet: name, email, phone model, Android version, date opted in, last contact.
- **Use a Google Group** for the list. It can grow without touching the track and avoids the CSV overwrite trap. The group must not be public (set it so only members see members).
- **The ask** (copy and adjust): "I am about to publish a photo gallery app on Google Play. Google needs 12 people to try it for 14 days in a row. Please send me the Google email on your Android phone. You will get a link, tap Opt in, install, and keep it opted in and installed for two weeks. Use it a few times. Tell me what breaks. Do not remove yourself from the test before the date I give you."
- **Warn every tester**: the app can change files (rotate, JPG to HEIC, dates written into photos). Use it on a few copies of photos first, never your only copy. This protects them and the owner.

### 3b.3 Run the closed track

1. Complete the app's required forms first (App content, listing draft). Upload the signed bundle to **Internal testing** (not counted) and read every warning.
2. Create the closed track (Test and release > Testing > Closed testing > Manage track). Upload the same bundle. Add the Google Group as the tester list. Add the feedback email. Save. Send the release for review.
3. The first review decides when the opt-in link shows. When it shows, send it to the 20 with the tasks card below.
4. **Day 1 of the clock is the day the 12th tester has opted in**, not the day the link went out. Write the date down. Count 14 full days from there.
5. Fix bugs by uploading a new bundle with a higher `versionCode` to the same track. Testers update within minutes once they have installed. An update should not need a new opt-in (UNVERIFIED).
6. Keep a feedback log (date, who, what, fix, build). The application needs a summary of it.
7. Do not apply on Day 13. Apply on Day 15 or later, after checking the count.

**Tasks card for testers** (send with the link): (1) Open the app, allow photo access, scroll your library. (2) Open five photos and a video. (3) Search by a word. (4) Make an album. (5) Optional: turn on Smart search or People on Wi-Fi and say what happened. (6) Turn the phone sideways. (7) Tell me anything confusing, slow or wrong. Two lines are enough.

### 3b.4 If a tester drops

Check the count on Day 3, 7, 10 and 13 of the clock. The Console page that shows the live opted-in count: UNVERIFIED (look under Testing > Closed testing > Testers).

| Situation | Action |
|---|---|
| A tester asks to leave | Ask once whether they can stay until the date. Never press. Do not ask anyone to opt out and in again |
| A tester disappears | Message after 2 days of silence. Replace after 4 |
| The count of testers with 14 full days will still be 12 or more on the day you want to apply | Nothing. The reserve exists for this |
| It will fall below 12 | Add replacements the same day from the reserve of 10. Their own 14 days start when they opt in. Move the apply date to the day 12 testers each have 14 full days |
| Google asks for more testing | Keep the track running. Recruit 5 more, fix what testers reported, write down what changed. Re-apply when you have 12 with 14 days and a better feedback log |

### 3b.5 Week by week

"Day 0" is the day the developer account is created and the identity check has passed. The days of the identity check itself ("a few days", section 2.1) come before it. All review times are Google's and are not promises (CONFIRMED only as "up to seven days or longer").

| Week | Days | Owner | Builders | Gate |
|---|---|---|---|---|
| 0 | 0 to 7 | Create the app in the Console, confirm the package name, declare free and no ads. Host the privacy policy. Create the upload key. Ask the 20 testers and collect their Google emails. Book the lawyer check for People. Start the demo videos | Playtech's signing and checks merged. Final store name chosen and applied to the app and docs (README, "When the name is decided") | Policy URL works logged out. Signed `.aab` builds. Name final |
| 1 | 7 to 14 | Upload to Internal testing. Fill App content (Data safety, rating, audience, photo and video, foreground service with the videos). Fill the listing. Create the Google Group and the closed track. Send the release for review | Fix anything the Console warns about. Screenshots (synthetic photos) | The closed release is in review. The first review can take up to seven days or longer |
| 2 | 14 to 21 | When the link shows: send it with the tasks card. Day 1 of the clock is the day the 12th tester opts in. Answer testers daily | Triage feedback. Ship fix builds to the same track | 12 or more opted in. Clock running |
| 3 | 21 to 28 | Check the count on clock days 3 and 7. Top up from the reserve if needed. Draft the production application answers while waiting | Fix builds | Count is 12 or more |
| 4 | 28 to 35 | Check the count on clock day 10 and 13. Apply on clock day 15 or later. Send a thank-you to testers; ask them to stay until Google answers | Final fixes. Update the release notes | Application sent |
| 5 | 35 to 42 | Google reviews the application ("seven days or less", can be longer). Prepare the production release: final text, screenshots, the foldable screenshots if the release lands in April 2027 or later (section 7b) | Final build | Production access granted |
| 6 | 42 to 49 | Create the production release (first release cannot be a staged rollout). Send it. Google reviews it once more (up to seven days or longer). Publish | Nothing | Live |
| 7 to 8 | 49 to 63 | Buffer for a rejection, an appeal, or more closed testing | Fix what was found | |

**Best case about six weeks from Day 0; plan for eight** (UNVERIFIED estimate). If Day 0 falls in mid-February 2027 or later, the April 2027 rules (section 7b) apply to this first release.

## 4. Tracks, rollout, reports

All read 25 Dec 2026.

- **Internal testing.** CONFIRMED (https://support.google.com/googleplay/android-developer/answer/9845334): up to 100 testers per app. "Internal tests might not be subject to standard Play policy or security reviews." Use it first to upload the bundle and read what the Console says.
- **Closed testing.** The 12 testers, 14 days above.
- **Open testing.** Public beta. Not needed.
- **Production.** After the testing gate. A first release cannot be a staged rollout: CONFIRMED (https://support.google.com/googleplay/android-developer/answer/6346149) "Staged rollouts can only be used for app updates, not when publishing an app for the first time." (also 9859348: "Rollout percentage options are unavailable for a first release."). For later updates use a staged rollout, with the percentages the Console offers (the page gives none: UNVERIFIED).
- **Managed publishing.** CONFIRMED (https://support.google.com/googleplay/android-developer/answer/9859654): lets you "decide when to publish approved changes". Not for internal tracks.
- **Pre-launch report.** CONFIRMED (https://support.google.com/googleplay/android-developer/answer/9842757): installs the app on "a set of Android devices in our test lab" and crawls it for "several minutes". It checks stability, compatibility, performance and accessibility. Results usually arrive within an hour. It can use login credentials you set under Settings. A way to turn it off: UNVERIFIED (none found). Findings are errors (crashes, ANRs, defective libraries, restricted APIs), warnings and minor issues (https://support.google.com/googleplay/android-developer/answer/9844487).
- **Review time.** CONFIRMED (https://support.google.com/googleplay/android-developer/answer/9859751): "review times of up to seven days or longer in exceptional cases", and "For certain developer accounts, we'll take more time to thoroughly review your app". No page gives a specific time for new accounts (UNVERIFIED). Do not treat seven days as a promise.
- **Rejected.** CONFIRMED (9859751): "App rejected only applies to apps in Draft that you're attempting to publish for the first time." You "can fix the issue and resubmit, or you can submit an appeal." Do not resubmit before fixing: CONFIRMED (https://support.google.com/googleplay/android-developer/answer/9899234) "Do not attempt to resubmit a rejected app until you've fixed all the policy violations." Appeals: use the link in the enforcement email (https://support.google.com/googleplay/android-developer/answer/9899142).

## 5. Signing

- **Play App Signing is required for a new app.** CONFIRMED (https://developer.android.com/studio/publish/app-signing): "When publishing your app to Google Play for the first time, you must also configure Play App Signing." Google keeps the app signing key; you keep an **upload key** that proves an upload is yours. The key used for the first upload becomes the upload key if Google generates the signing key.
- **A lost upload key can be reset.** CONFIRMED (https://support.google.com/googleplay/android-developer/answer/7384423): create a new upload key, export its certificate as PEM, then in Play Console > Play app signing > Upload key certificate > Request upload key reset. How long it takes: UNVERIFIED.
- **Create the upload key.** Use `tools/play/make-upload-key.sh` when playtech has merged it (read in the playtech worktree on 25 Dec 2026, not merged then). It asks you to type the password, writes the keystore outside the repo, writes `keystore.properties` (gitignored), and prints only the certificate fingerprint. Google's own command shape is CONFIRMED (https://developer.android.com/build/building-cmdline): `keytool -genkey -v -keystore <your-keystore>.jks -keyalg RSA -keysize 2048 -validity 10000 -alias <your-key-alias>`; the tool prompts for passwords, so never put one on the command line. The validity must end after 22 October 2033 (CONFIRMED, app-signing page).
- **Back up** the `.jks` file, the store password, the key password and the alias, in a password manager, as separate items from the repo. Never commit them. No Google page lists what to back up (UNVERIFIED as Google guidance; this is my list).
- **The fingerprints differ.** The APK Play delivers is re-signed with Google's key (CONFIRMED, app-signing page: fingerprints of both certificates are on the Play Console app signing page). A direct APK signed with the upload key will not match what Play installs. A phone with the Play version cannot update from the direct APK, or the other way round, without uninstalling (the standard Android signature rule; no Google page read for this, so UNVERIFIED).
- **Today the release build is signed with the debug key** (`app/build.gradle.kts`: "No release key yet: signed with the debug key, local use only"). That cannot be uploaded. playtech changes it.

## 6. Technical requirements for the build (playtech checks; owner needs to know)

| Item | Fact | Our state |
|---|---|---|
| Target API | CONFIRMED (https://support.google.com/googleplay/android-developer/answer/11926878, via the page-reading tool): "New apps and app updates must target Android 16 (API level 36) or higher to be submitted to Google Play" from 31 August 2026. Check the live page again before each release: the number changes every August | `targetSdk = 36`, `compileSdk = 37`. Meets it |
| App bundle | CONFIRMED (https://support.google.com/googleplay/android-developer/answer/9859348): releases are Android App Bundles (APKs only for apps created before August 2021) | Must upload an `.aab` (`bundleRelease`) |
| 16 KB memory pages | CONFIRMED (https://developer.android.com/guide/practices/page-sizes): "all apps targeting Android 15 (API level 35) and higher must support 16 KB memory page sizes on 64-bit devices on Google Play." "Starting February 1, 2027, if your app updates don't support 16 KB memory page sizes, you won't be able to release these updates." The page does not say what happens to a first release; treat the new app as in scope now. AGP 8.5.1 or higher and uncompressed native libs are needed (we have AGP 9.1.0) | In the unpacked ONNX Runtime 1.22.0 AAR from the Gradle cache, the arm64-v8a and x86_64 libraries have load-segment alignment 2**14 (my read-only check with the Android NDK tools on 25 Dec 2026, not from a web page). The 32-bit libraries are 4 KB aligned, which the rule does not cover. Still to check on the final file: `python3 tools/play/check-16kb.py <apk-or-aab>` (playtech), or `zipalign -c -P 16 -v 4 <apk>` (CONFIRMED command, page-sizes page) |
| 64-bit | The app ships only `arm64-v8a` (`abiFilters`). Phones that cannot run arm64 will not see the app | Fine for Android 11+ phones. Tell testers |
| Package name | `com.markfoundry.gallery`. CONFIRMED (https://support.google.com/googleplay/android-developer/answer/9859152, read 25 Dec 2026): "Package names for app files are unique and permanent, so name them carefully." and "Package names can't be deleted or re-used." Settle it before creating the app in the Console | Owner decision with the final name. The package can stay `gallery` while the store name is something else; it is never shown to most users |
| Version | `versionCode = 1`, `versionName = "0.1.0"` | CONFIRMED (9859152): "you must increase the versionCode for every update", maximum 2100000000. Pick a first public `versionName` (for example 1.0.0) |
| Size | CONFIRMED (https://support.google.com/googleplay/android-developer/answer/9859372): base module 500 MB compressed download, 4 GB total. (A search summary said 200 MB; no page I read says so, so UNVERIFIED and probably old.) | The app is far under it |

## 7. Android developer verification (2026)

All read 25 Dec 2026 on developer.android.com unless named.

- **What it is.** CONFIRMED (https://developer.android.com/developer-verification/guides): "Android requires all apps to be registered by verified developers for users to install them on certified Android devices." It applies on Android 8 and higher (FAQ, last updated 10 Nov 2026).
- **Dates.** CONFIRMED (guides page): starting 30 September 2026 for users in Brazil, Indonesia, Singapore and Thailand (past). CONFIRMED (https://developer.android.com/blog/posts/android-developer-verification-2027, 19 Nov 2026): "Our global rollout will begin in January 2027", expanding "to all countries to cover all installation sources" over several months. No single global date is stated.
- **Apps on Google Play.** CONFIRMED (https://developer.android.com/developer-verification/guides/google-play-console): "For most Play developers, no new action is required for identity verification." Package names are registered when you create the app in the Console, and apps that use Play App Signing are claimed automatically (FAQ, last updated 3 Sept 2025: "we have the necessary information to securely identify your ownership").
- **Apps outside Play (direct APK).** CONFIRMED (FAQ, last updated 15 July 2026): the 30 September 2026 deadline applied to the participating stores; users who sideload "won't" be covered "yet". The November post says all installation sources are coming in 2027. adb installs stay allowed: "you are free to install apps without verification with ADB" (FAQ, 3 Sept 2025).
- **If the owner shares direct APKs to friends after January 2027.** Register the package in the Android Developer Console. CONFIRMED (https://developer.android.com/developer-verification/guides/limited-distribution): a free limited distribution account is for up to 50 devices with no government ID, and needs a Google account with 2-step verification and a payments profile. (Older posts say 20 devices; the pages read today say 50.) Or the full distribution account: CONFIRMED, a $25 fee (FAQ, 25 Mar 2026) and a government ID plus proof of address. A Play developer account may already satisfy identity (UNVERIFIED whether the $25 is waived). Whether a limited-distribution app can also be on Play: UNVERIFIED.
- **Lost signing key.** CONFIRMED (FAQ, 23 Mar 2026): "If you lose your signing key you won't be able to register your packages."
- **What an unverified app looks like to the user.** CONFIRMED (FAQ, 23 Mar 2026 and the user help page https://support.google.com/android/answer/17588095): an "advanced flow" with developer mode, a wait ("This will include a 24-hour security delay"), and a warning that the app is from an unverified developer.

## 7b. Dates after launch that will bite the first update

All CONFIRMED from one source: the Android Developers Blog post "Elevating apps: New adaptive quality standards on Google Play" (https://developer.android.com/blog/posts/google-play-adaptive-quality-standards, dated 18 Nov 2026, read 25 Dec 2026). It is a blog post, not a Play Help page, and gives months, not days.

- **April 2027.** "New apps and updates are required to include dedicated foldable screenshots at submission." The page says to provide "3 foldable screenshots in addition to the standard 2 phone screenshots": at least one unfolded inner screen at 1:1 or at 4:3 (and with 4:3, also one 10:16 portrait outer screen). Emulator screenshots from the foldable emulators count. See LISTING.md section 6.
- **April 2027.** "Baseline Tier 3 adaptive quality support takes effect for standard applications": the app must "fill the available display area without letterboxing or compatibility modes" and keep scroll position, text input and playback across rotation, folding and resizing. "Apps that do not meet this quality bar will no longer be able to publish or update on Google Play" (for foldables). "Existing un-updated apps will remain downloadable." Whether this app meets Tier 3 is **UNVERIFIED**: nobody has tested it on a foldable or large screen emulator. The manifest sets `configChanges` on the activities (the app handles size changes itself), which is not proof either way. Ask playtech to check on the foldable emulators before the first release if the release lands near April, and for sure before the first update.
- **August 2027.** "New and updated apps are required to target API level 37 (Android 17)." Month only, not on a Play Help page yet. This app targets 36 today.
- The blog also says Play will remove "developer opt-outs for orientation and resizability restrictions on large screens" for API 37 targets. Check `android:screenOrientation` and `resizeableActivity` before targeting 37 (the manifest sets neither today).

## 8. The order of work and a realistic timeline

Estimates are mine, built from the CONFIRMED figures above. Nothing here is a Google promise. The week-by-week plan in section 3b is the one to follow once the account is verified; this table is the earlier, coarser version.

| Day | What | Notes |
|---|---|---|
| 0 | Decide: store name, account type, legal name shown, support email, privacy policy hosting | Section 11 |
| 0 to 5 | Register ($25), verify identity, phone, email, install the Console app on an Android phone | "A few days" to "five days" (vague) |
| 0 to 5 in parallel | Playtech merges signing and checks; integrator merges the features; create the upload key | Owner types the password |
| 5 to 7 | Create the app, fill App content (Data safety, rating, audience, permissions, FGS), upload the bundle to Internal testing, read the Console warnings | See DATA-SAFETY, PERMISSIONS, CONTENT-RATING, TARGET-AUDIENCE |
| 7 | Start the Closed test with 15 to 20 testers; send the opt-in link | Link "can take several hours" |
| 7 to 21 and a little more | Testers stay opted in for 14 days in a row. Fix crashes, answer feedback | Count from the day the 12th tester has opted in, not from day 7 |
| about 22 to 25 | Apply for production | Needs the answers in section 3 |
| about 25 to 32 | Google reviews the application | "Seven days or less, but can occasionally take longer" |
| about 32 to 40 | Production release, reviewed once more | Up to seven days or longer |

**Realistic total: five to seven weeks from paying the fee** (UNVERIFIED estimate). It can be shorter if testers join fast and reviews are quick, and it can be longer with a rejection. The 14-day clock cannot be shortened. Recruiting 12 testers is the part the owner controls.

## 9. What usually gets a first submission rejected, for a gallery app

My list, from the policy text above. It is a checklist, not Google statistics. I did not find a page that publishes statistics.

| Risk | Why it matters | What to do |
|---|---|---|
| Photo and video permission declaration not accepted | Google decides whether "gallery" is core use. CONFIRMED: gallery apps are the named example (14115180). A custom picker alone does not qualify | Use the text in PERMISSIONS.md section 2 and the video |
| Foreground service declaration or video missing | Required for apps targeting 14+ (CONFIRMED, 13392821). The video must show a user action, not background work | One video per use case; keep the foreground use user-started |
| `MANAGE_MEDIA` | No Play page mentions it. UNVERIFIED whether review asks | Text in PERMISSIONS.md section 4. It is optional in the app |
| Privacy policy not in the app | CONFIRMED (10144311): "a privacy policy link or text within the app itself" | See PERMISSIONS.md section 7. The app has no web link by design |
| Privacy policy does not name the developer or app | CONFIRMED (10144311): the entity named on the listing, or the app itself, must appear in the policy | The policy does both with the placeholders filled |
| Privacy policy or Data safety does not match the app | Google can act on a mismatch (CONFIRMED, developer.android.com declare-data-use). The app has INTERNET | The policy and DATA-SAFETY.md say the same thing: downloads only, no data sent |
| Name or icon too like another app | "Photos" is the name of apps by Google, Apple and Microsoft. See LEGAL.md and the impersonation and metadata policies in LISTING.md | Pick a distinct name; no pinwheel, no rainbow flower |
| Metadata | Title 30 characters or less; no ranking, price or promo words (CONFIRMED limits, 13393723) | LISTING.md |
| Crash on the pre-launch robo test | Errors are reported (CONFIRMED, 9844487). The test starts with no login and maybe no photos | Test an empty library and a denied permission. Run the release build, not debug: ONNX Runtime classes were once broken by shrinking (BUILDERS5 note) |
| 16 KB alignment | Required for apps targeting 15+ (CONFIRMED) | Run the check on the bundle |
| Features that fail offline | The Smart search download needs internet; if it fails the app must say so | Already designed, test with airplane mode |
| Target audience mismatch | Google reviews listing imagery for child appeal (CONFIRMED, 9867159) | TARGET-AUDIENCE.md |
| Missing content rating or declarations | An app without them is not published (CONFIRMED, 9898843 for ratings; 14807773 pre-review checks) | The App content checklist in section 10 |
| Claims in the listing that are not true | "Works fully offline" is now false (INTERNET is declared). "Best", "No. 1", price claims are banned (CONFIRMED metadata policy) | LISTING.md uses the honest sentence |

## 10. The App content checklist the Console expects

Assembled from several Help pages (there is no single page that lists them), read 25 Dec 2026. Each line says whether it applies.

| Item | Applies? | Answer | Source |
|---|---|---|---|
| Privacy policy | Yes | The public URL | CONFIRMED, https://support.google.com/googleplay/android-developer/answer/9859455 |
| Ads | Yes | No ads | same |
| App access | Yes | All functionality is available without a login. Note: the Vault needs a PIN the reviewer sets; People and Smart search are opt-in | same |
| Content rating | Yes | CONTENT-RATING.md | CONFIRMED, answer/9859655 |
| Target audience and content | Yes | TARGET-AUDIENCE.md | CONFIRMED, answer/9867159 |
| Data safety | Yes | DATA-SAFETY.md | CONFIRMED, answer/10787469 |
| Government apps | Yes | Not a government app | CONFIRMED, https://support.google.com/googleplay/android-developer/answer/9514050 |
| Financial features | Yes | None | CONFIRMED, https://support.google.com/googleplay/android-developer/answer/13849271 ("My app doesn't provide any financial features") |
| Health apps | Yes | None | CONFIRMED, https://support.google.com/googleplay/android-developer/answer/14738291 |
| News and magazine apps | Only if in scope | Not in scope | CONFIRMED, https://support.google.com/googleplay/android-developer/answer/16189314 |
| Photo and video permissions | Yes (READ_MEDIA_*) | PERMISSIONS.md section 2 | CONFIRMED, answer/14115180. Where it sits in the Console: UNVERIFIED |
| Foreground service types | Yes (targets 14+) | PERMISSIONS.md section 5 | CONFIRMED, answer/13392821 |
| Advertising ID | Not used | The app has no ads SDK | UNVERIFIED whether it is an App content item |
| Local network permission declaration | No | The app does not target API 37 or use local network | The announcements page lists it for apps targeting 37 (summary only, UNVERIFIED) |
| App creation declarations | Yes | Developer Program Policies, US export laws, Play App Signing terms | CONFIRMED, https://support.google.com/googleplay/android-developer/answer/9859152 |

Sources of other 2026 policy dates I saw but did not read in full: a sensitive-permissions announcement page lists dates in 2027 for location, contacts, geofencing and local-network items. None of them concerns photos.

## 11. Decisions the owner must make now

1. **Store name** (see LEGAL.md): the package name `com.markfoundry.gallery` is fixed with it.
2. **Account type: DECIDED, personal** (25 Dec 2026). The legal name and country are public; the testing gate in section 3 applies; the plan is section 3b.
3. **Public hosting for the privacy policy.** It must be an active, public, non-geofenced URL, not a PDF, and not editable by users (CONFIRMED, 10144311). The repository is private. Options: a small public repository or site that holds only `site/privacy.html` (GitHub Pages: the two docs pages I read on 25 Dec 2026, https://docs.github.com/en/pages/getting-started-with-github-pages/about-github-pages and .../what-is-github-pages, do not say which repository types or plans can use it, so whether a private repository works is UNVERIFIED and I do not rely on it), or any static host. This is a choice for the owner; nothing has been published.
4. **Support email** that is safe to show publicly.
5. **People: DECIDED, ship in release 1 as opt-in** with seven conditions (LEGAL.md sections 3.5 and 3.6).
6. **Cutout and Live Text models: DECIDED, downloaded on request** through the catalogue with the same consent flow (25 Dec 2026). The bundled Cutout file is gone (`feat/cutoutdl`, README finding F1); the builders still have to unbundle Live Text (README finding F2). The Data safety answer does not change.
