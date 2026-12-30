# Build and release

From "bump the version" to "the .aab is in the Play Console's Internal testing track". Everything here is run on your Mac. Nothing in the repository uploads or publishes anything.

The Play Console side (account, declarations, listing) is in the other documents of this folder. This one is the build.

## What is where

| Piece | File | Who runs it |
|---|---|---|
| The version | `gradle.properties` (`appVersionCode`, `appVersionName`) | you, before each upload |
| The app's name | `gradle.properties` (`appName`) | you, once (see Renaming) |
| Create the upload key | `tools/play/make-upload-key.sh` | you, once, in a terminal |
| Signing | `app/build.gradle.kts` reads `keystore.properties` (made by the script, gitignored) | automatic |
| Build and check everything | `tools/play/verify-release.sh` | you, before each upload |
| 16 KB page-size check | `tools/play/check-16kb.py` | `verify-release.sh` runs it |
| The reviewed permission and exported-component list | `tools/play/release-manifest.reviewed.txt` | `verify-release.sh` compares with it |
| bundletool without installing it | `tools/play/bundletool.sh` | `verify-release.sh`, or you |
| Privacy policy address | `PrivacyLinks.POLICY_URL` in `app/src/main/kotlin/.../ui/settings/PrivacyLinks.kt` | you, once the page is published |

## Once: the upload key

1. In a terminal at the repository root run `tools/play/make-upload-key.sh` (in Claude Code: `! tools/play/make-upload-key.sh`). Try `--check` first: it does every test and asks for nothing.
2. Type the password twice. Nothing is shown. The script creates the keystore at `~/.android/markfoundry-upload.jks` (outside the repository) and `keystore.properties` at the repository root (mode 600, gitignored). It prints the certificate's SHA-256 fingerprint. It never prints the password.
3. Back up the keystore file and the password now: one 1Password item, the file attached.
4. Choose Play App Signing at the first upload. Google then keeps the real app signing key and this one stays the upload key. A lost upload key can be reset in the Console (Test and release > App signing); the app signing key is never on your machine. Details: `ACCOUNT-AND-RELEASE.md`.

Without `keystore.properties`: `assembleRelease` still works (signed with the debug key, a warning says so) so the emulator checks keep working, but `bundleRelease` stops before it compiles anything with "bundleRelease needs the Play upload key". `-Pplay.localBundle=true` builds a debug-signed bundle for inspection; Play rejects it. Android Studio's "Generate Signed Bundle" works too: it passes its own key.

## Every release

1. **Bump the version** in `gradle.properties`:
   - `appVersionCode`: a whole number that goes up by at least 1 for every upload, even a rejected one. Play refuses a number it has seen. The maximum is 2100000000.
   - `appVersionName`: what people read. `1.0.0-rc1` for the first candidate, `1.0.0` for the public one, then `1.0.1`, `1.1.0`.
2. **Write "What's new"** in the Console listing (draft in `LISTING.md`).
3. **Run the tests:** `./gradlew --offline :app:testDebugUnitTest` (all green).
4. **Run the check:** `tools/play/verify-release.sh`. It builds the bundle and the APK, then prints one screen:

   | Line | What it checks |
   |---|---|
   | BUILD | `bundleRelease` and `assembleRelease` finished |
   | VERSION | the APK carries the version in `gradle.properties` |
   | DEBUGGABLE | false |
   | MANIFEST | targetSdk at least 36 (Play's minimum), the permissions and the exported components equal `release-manifest.reviewed.txt`, every component says `exported`, no backup, no cleartext, no `<queries>` |
   | APK PERMISSIONS | the same list, read from the APK |
   | 16 KB PAGES | every native library in the APK and the AAB: ELF segments aligned to 16 KB, libraries stored uncompressed on a 16 KB offset |
   | 16 KB SPLITS | the same for the APKs bundletool makes for an arm64 phone (what Play sends) |
   | ARM64 ONLY | no other ABI |
   | SIZE | the AAB, the download for an arm64 phone, each split |
   | MAPPING | `mapping.txt` exists and is inside the AAB |
   | NATIVE SYMBOLS | `native-debug-symbols.zip` made (a warning, not a failure, if not) |
   | NO DEBUG CODE | no harness or fake-model class in the release |
   | SIGNING | the certificate's SHA-256. FAIL when it is the debug key |

   The last line is `RESULT: PASS` or `RESULT: FAIL (n)`. Upload only on PASS.
5. **Compare the fingerprint** on the SIGNING line with the one `make-upload-key.sh` printed (and, after the first upload, with the upload certificate in the Console under Test and release > App signing).
6. **Upload** `app/build/outputs/bundle/release/app-release.aab` to Test and release > Testing > **Internal testing** > Create new release. Read every warning the Console shows before you roll it out to your testers.
7. **The mapping file needs no upload.** The bundle carries `proguard.map` inside it and the Console reads it from there. CONFIRMED from https://support.google.com/googleplay/android-developer/answer/9848633 (read 25 Dec 2026): for bundles built with Android Gradle plugin 4.1 or later "We'll automatically grab the deobfuscation file from the bundle." The same page has the steps for a manual upload if a crash ever shows an unreadable stack trace. Keep `app/build/outputs/mapping/release/mapping.txt` of every released version anyway (it is 118 MB; the Console takes the one in the bundle).
8. **Native crash symbols.** `native-debug-symbols.zip` (same folder family: `app/build/outputs/native-debug-symbols/release/`) is made because `debugSymbolLevel` is `SYMBOL_TABLE`, and the bundle carries the symbol table of ONNX Runtime's JNI library. ONNX Runtime's `libonnxruntime.so` for arm64 ships stripped, so a crash inside it shows as an address, not a function name. That is the library's choice, not something to fix here.
9. **Tag the commit** you uploaded: `git tag play-1.0.0-rc1-1` (name, version code). Nothing in this repository pushes the tag.

## Try the real artefact on a phone

The file Play delivers is not the APK. It is the set of APKs bundletool cuts out of the bundle for one phone:

```sh
tools/play/bundletool.sh build-apks --bundle=app/build/outputs/bundle/release/app-release.aab \
  --output=tmp/app.apks --connected-device
tools/play/bundletool.sh install-apks --apks=tmp/app.apks
```

`--connected-device` needs exactly one phone or emulator attached, and reads its ABI, density and Android version. For a build without a phone use `--device-spec=` with a small JSON (`verify-release.sh` writes one at `tmp/verify/device-arm64.json`) and `tools/play/bundletool.sh get-size total --apks=... --device-spec=...` for the download size. `bundletool.sh` uses `BUNDLETOOL_JAR`, a `bundletool` on the PATH, or the copy the Android Gradle plugin already holds in `~/.gradle`; it downloads nothing.

### Monkey on the release build

```sh
adb shell monkey -p <package> --throttle 300 -s 1225 --ignore-crashes --ignore-timeouts --monitor-native-crashes --pct-syskeys 0 3000
adb logcat -b crash -d      # must show nothing for the app
```

`--pct-syskeys 0` is needed on a phone or emulator with no physical keys: without it monkey prints "SYS_KEYS has no physical keys" and exits (251) before sending one event. Use the release APK, a synthetic library and no network. Monkey also reports "Got IOException performing flip ... /dev/input/event0" on an emulator: that is its flip key, not the app.

## Renaming the app

The name is NOT final. The launcher label, every screen text, the texts the unit tests compare them with, and the start of the Vault file names come from one line. Nothing has been renamed yet.

1. `appName=` in `gradle.properties`, and `appNameIsFinal=true` (that removes the "Working name" row from Settings > About). Letters, digits, spaces, dots, dashes and underscores only. `AppInfo.NAME` and `AppInfo.SLUG` (the lowercase form, `photos`) follow from it, and so does the launcher label: the string `app_name` is generated from the same line, there is no `app_name` in `strings.xml`.
2. Replace the launcher icons: the dark one and its light sibling (`app/src/main/res/mipmap-anydpi/ic_launcher.xml` and `ic_launcher_light.xml`, their layers in `drawable-nodpi/`, and the shared themed layer `drawable/ic_launcher_monochrome.xml`). Recipes: `docs/ICON.md`.
3. Run the tests. `AppInfoTest` fails on a screen text that spells the old name out, so a new text cannot slip in; the texts in the unit tests use `${AppInfo.NAME}` too, so a rename needs no test edit.
4. Do the rows of the table below by hand.

What does NOT follow the name:

| Where | What |
|---|---|
| `README.md` (about 45 places), `PRIVACY.md` (about 26), `site/index.html` and `site/privacy.html`, `NOTICE` (2), `docs/PLAN.md`, `docs/models.md`, `docs/SMART-SEARCH.md`, `docs/FORMATS.md`, `docs/play/*` | Prose. A search for the old name finds them. `PrivacyClaimsTest` compares some of them with the app's own sentences, which follow the name: change both in one commit. |
| `net/ModelGateway.kt` `USER_AGENT` = `Photos-model-download` | The name the model downloads send. Pinned by `ModelGatewayTest` and `ModelDownloaderTest` (literal) and written in README, PRIVACY.md and `docs/models.md`; change all together. It is not routed through `AppInfo` on purpose: it is a fixed identifier on the wire, and the pack's privacy claims quote it. |
| The `.pvault` extension of the Vault export | Format name, not the brand. Keep it. |
| The plural word "photos" ("Photos and videos", the Photos tab and chips, "Motion Photos", "Photos stay") | A common word, not the name. Keep it. These are the remaining literal "Photos" in the app sources (about 50 string literals): none is the name. |
| The Play listing, the privacy policy page, the store icon and feature graphic | The Console. |
| The package name `com.markfoundry.gallery` | Permanent once the app exists in the Console. Do not change it. |

## Decisions taken in the build (25 Dec 2026)

| Question | Decision and why |
|---|---|
| Does JPG to HEIC conversion need the `mediaProcessing` foreground service type? | **No, it stays `dataSync`.** (1) Play lists "Local processing: Import or export" and "Local processing: Other" as `dataSync` use cases for user-started work (https://support.google.com/googleplay/android-developer/answer/13392821, per `PERMISSIONS.md` section 5), and Android lists "Local file processing" under `dataSync`: conversion is declared under a type we already declare. (2) `mediaProcessing` needs Android 15 (API 35) at runtime and a new permission, but the app runs on Android 11 and up: two code paths, one of them untestable on most phones, and a second declaration with a second demo video on the part of the review the pack calls the likeliest stumbling block. (3) A conversion run is minutes to an hour; the separate six-hour budget buys nothing. If a reviewer asks for the other type, the change is the manifest `foregroundServiceType`, one permission and `ConvertWorker.foregroundInfo`. |
| What does WorkManager do when `dataSync` times out (Android 15)? | `SystemForegroundService.onTimeout` is present in work-runtime 2.11.2 (found in the class file), so WorkManager handles the system's timeout call itself. What it does with a running worker was not exercised: UNVERIFIED. The workers already treat a refused foreground start as "carry on in the background and resume from the checkpoint". |
| People in release 1 | Opt-in, off by default. The code-side conditions of `LEGAL.md` section 3.5 are pinned by `PeopleOptInTest`: off by default, the consent screen's button is the only way on, the consent text says it stays on the phone and that turning People off removes all face data, the master switch off asks to delete, "Delete all face data" exists, no screen says the app recognises or identifies a person (the model rows say "Face grouping model"), no log line or notification names a face, a vector or a person. |
| Licence text in the app | About says: "The app is free to use. The source code is under the PolyForm Strict 1.0.0 licence (source available, not open source). Libraries and models keep their own licences." (`LEGAL.md` section 5.3, option A.) Nothing about noncommercial use, nothing the Play agreement overrides. `LICENSE` is unchanged. |
| Names | The app and the documents name the publisher `markfoundry` and no person (`NoPersonalNameTest`). The one exception is the "Required Notice" line in `LICENSE`, which is part of the licence text and is not changed. |
| Privacy policy inside the app | Settings > About has a "Privacy policy" row that opens the page in the browser (ACTION_VIEW). It reads `PrivacyLinks.POLICY_URL` and is hidden while that is blank (it is blank until the policy page has a public address). The user leaves the app; the app opens no connection (`NetworkOnlyInNetTest` allows the address in that one file, and `PrivacyLinksTest` checks it holds only that). |

## When a check fails

| Line | What it means and what to do |
|---|---|
| BUILD | Read `tmp/verify/build.log`. A failure that names `requireUploadKey` means `keystore.properties` is missing or incomplete (the message says which key). |
| VERSION | `gradle.properties` changed after the last build. Run the check again without `--no-build`. |
| DEBUGGABLE | Something set `debuggable` for release. Look in `app/build.gradle.kts` and the manifest. Never upload. |
| MANIFEST, APK PERMISSIONS | The message names the permission or component. If it is a library that added it, remove it in `AndroidManifest.xml` with `tools:node="remove"` (see RECEIVE_BOOT_COMPLETED). If the app needs it, add it to `tools/play/release-manifest.reviewed.txt` in the same commit, and to `PERMISSIONS.md` with its Play declaration text. Never just edit the list to make the line pass. |
| MANIFEST: targetSdk below the minimum | Play raised its minimum. Read https://support.google.com/googleplay/android-developer/answer/11926878 (it changes every August), raise `targetSdk` in `app/build.gradle.kts` and `min_target` in `verify-release.sh`, and read the Android behaviour changes for that level before shipping. |
| 16 KB PAGES / SPLITS | The line names the library and the reason. A segment with `p_align` below `0x4000`: update the library that ships it (check the library's release notes for "16 KB"; do not guess a version). A zip alignment failure: `packaging { jniLibs { useLegacyPackaging = false } }` must stay in `app/build.gradle.kts`, and the Android Gradle plugin must be 8.5.1 or newer. |
| ARM64 ONLY | A library brought another ABI. `abiFilters` in `defaultConfig` removes it. |
| SIZE | Over Play's limit, or the bundle failed to split. Look for a model or asset added to `assets/`. |
| JNA | The Rust format layer is called through JNA, and the build packs `libgcb_ffi.so` without JNA's `libjnidispatch.so` (or R8's mapping does not keep `com.sun.jna.Native`, `com.sun.jna.Structure` and the bindings' `UniffiLib` under their own names): on a phone every cloud backup screen says "not available in this build". Add the JNA aar (decision D1). Until then a build passes only with `--allow-no-jna` (and Gradle with `-Pjna.missing.ok=true`, which the flag passes on), both printed loudly: such a build is NOT INSTALLABLE and never goes on a phone. Gradle fails any `merge*NativeLibs` that packs the one without the other, debug included. |
| MAPPING | R8 did not run: `isMinifyEnabled` must be true for release. |
| NO DEBUG CODE | A class from `app/src/debug` or a harness reached the release. Debug classes must stay in `src/debug`. |
| SIGNING | The bundle is signed with the debug key: `keystore.properties` is missing and `-Pplay.localBundle=true` was used. Run `tools/play/make-upload-key.sh`, build again. If the fingerprint is not the one the script printed, the wrong keystore is named in `keystore.properties`. |

## Facts this document rests on

- Target API: CONFIRMED from https://support.google.com/googleplay/android-developer/answer/11926878 and https://developer.android.com/google/play/requirements/target-sdk, both read 25 Dec 2026: from 31 August 2026 new apps and updates must target Android 16 (API level 36) or higher. The app targets 36. The pages say nothing about a level 37 requirement.
- Deobfuscation file: see step 7.
- 16 KB pages: https://developer.android.com/guide/practices/page-sizes (quoted in `ACCOUNT-AND-RELEASE.md`). The check itself reads ELF program headers and zip offsets; it does not depend on a tool's opinion.
- bundletool 1.18.3 is the version the Android Gradle plugin of this project uses. Play builds the real APKs with its own newer one, so a split bundletool cuts here is a close copy, not byte for byte the same.
