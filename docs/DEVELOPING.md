# Developing

Notes for building and testing the app. The user-facing overview is the [README](../README.md).

The repository is private and not open to contributions: the licence ([PolyForm Strict 1.0.0](../LICENSE)) does not allow changes or new works by anyone but the copyright holder.

## What you need

- JDK 17 or newer (the one bundled with Android Studio works).
- The Android SDK with platform 37. `local.properties` (not committed) points Gradle at it with `sdk.dir=...`.
- Everything else comes from the Gradle wrapper: Gradle 9.3.1, AGP 9.1.0, Kotlin 2.5.0, Compose BOM 2026.12.00.

Targets: `compileSdk 37`, `targetSdk 36`, `minSdk 30` (Android 11).

## Build, test, install

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

- **arm64 only.** `abiFilters` keeps only `arm64-v8a` (ONNX Runtime ships about 75 MB of native code for four ABIs). Use an arm64 phone or an arm64 emulator image.
- **Release build:** `./gradlew :app:assembleRelease` (R8 and resource shrinking). There is no release key yet: it is signed with the debug key and is for local use only.
- **Permission check.** `checkReleaseMergedManifest` parses the merged release manifest and the merged resources as XML (`buildSrc/.../ManifestPolicy.java`, the same code `ManifestPolicyTest` feeds bad files to) and fails on `RECEIVE_BOOT_COMPLETED`, on any permission not on the allow-list (`INTERNET` and `ACCESS_NETWORK_STATE` are on it, only for model downloads), on `usesCleartextTraffic` other than the literal false, and on a network security config that allows cleartext anywhere, trusts anything but the system certificates, or adds an exception or a debug override. It runs before `assembleRelease`, `bundleRelease` and the package tasks of every release variant (flavors included) and before every unit test task, so neither a build nor a test run can skip it.
- **One network gateway.** All HTTP is in `net/`. `NetworkOnlyInNetTest` fails if anything that opens a connection (the whole `java.net` package, `openStream`, `URL(`, `HttpURLConnection`, `okhttp`, `Socket`, `WebView`, `MediaPlayer`, ExoPlayer's default data source) appears in code anywhere else (comments are ignored, strings are not), if a player is built without `LocalOnlyPlayback`, if the app uses a declaration marked `@TestOnlyNetworkHook`, and on any difference between the release classpath and `app/src/test/resources/shipped-artifacts.txt`. The pure types of `net/` live in the cloud package's module `sealed-bucket/kotlin/core/` (same package), which opens nothing: `NoNetworkInCoreTest` (a package test: `cd sealed-bucket/kotlin && ./gradlew --offline :core:test`) fails if its sources name one of the same classes. The transport, the bucket and share policies and gateways live in `sealed-bucket/kotlin/transport-jdk/` (same package, tests run by `:transport-jdk:test` in `sealed-bucket/kotlin`); its plain-http hooks are internal and reached only through the `LoopbackNet` test fixture. When a dependency changes, run `./gradlew --offline :app:shippedArtifacts`, check each new library cannot open a connection and has a licence entry, then copy `app/build/generated/shipped-artifacts.txt` over that file (and update `shipped-dependency-groups.txt`). `PrivacyClaimsTest` fails if a document or a string still promises "no internet" or says what review found false. Downloader tests use a local fake server on 127.0.0.1 and never reach a real host. Never run the app's downloader against the real hosts from a build agent. The debug harness (`ModelDownloadHarnessActivity`) can only reach `10.0.2.2:18765` and is started from adb (it needs the `DUMP` permission).
- **Tests are JVM unit tests.** The app's (`app/src/test`) run with `./gradlew test` from the root, which runs no test of the package. The package's own (`sealed-bucket/kotlin/*/src/test`, and its Swift, JavaScript and Rust suites) run with `sealed-bucket/check.sh`, or the Kotlin ones alone with `cd sealed-bucket/kotlin && ./gradlew --offline :core:test :transport-jdk:test :rust-bridge:test :oracle:test`. From the root they are `:sealed-bucket:core:test` and so on (the included build); `tools/split/final-audit.sh` runs `:sealed-bucket:core:test` and `:sealed-bucket:transport-jdk:test` together with the app's, and `sealed-bucket/check.sh` all four. There is no `androidTest` source set yet. A change to what the package makes public needs `python3 -I -B sealed-bucket/tools/package-api/package_api.py --write` (it rewrites `sealed-bucket/PACKAGE_API.md`; `python3 -I -B sealed-bucket/tools/package-api/test_package_api.py` fails while the page is out of date).
- Performance measurements use a speed-compiled release build: see [PERFORMANCE.md](PERFORMANCE.md) and `tools/perf/`.

## Working with the package repo

`sealed-bucket/` is a git submodule: the cloud backup package lives in its own repository (`markfoundry/sealed-bucket`), and this
one pins one commit of it. `.gitmodules` names it by the relative URL `../sealed-bucket.git`, next to this repository's remote.

- **Clone:** `git clone --recurse-submodules <url>`. In an existing checkout: `git submodule update --init`. Without the
  submodule Gradle stops at `includeBuild("sealed-bucket/kotlin")`.
- **After a pull or a merge that moved the pointer:** `git submodule update` (`git status` shows `sealed-bucket` as modified
  until then). `git config submodule.recurse true` makes pull and checkout do it.
- **A core change is two commits.** First commit the package files inside `sealed-bucket/`, on a branch of that repository, and
  get it into the package's `main`. Then, here, `git add sealed-bucket` and commit: that commit only moves the pointer. Never
  point at a commit that is not in the package's `main`.
- **Push order:** the package repo first, then this one, so the remote never holds a pointer to a commit it cannot find.
- **The audit** (`tools/split/final-audit.sh`) refuses to run unless `sealed-bucket/` is checked out at exactly the pinned
  commit with nothing changed, and it reads the package's tests and commits from there.

## Model files

**People (bundled).** The YuNet detector and the SFace int8 recognizer are in `app/src/main/assets/models/`, with their SHA-256 pinned in `ModelFiles` (`ml/Models.kt`). The app refuses any other file. `.onnx` files are stored uncompressed (`androidResources { noCompress += "onnx" }`). Debug builds can use fake face models behind a flag file: [models.md](models.md), section 8.

**Smart search (not bundled, never committed).** The five CLIP files are downloaded by the app after the user agrees (models.md, section 10) or installed from a folder. Their sizes and SHA-256 are pinned in `ml/smart/SmartModelFiles.kt` and listed in [SMART-SEARCH.md](SMART-SEARCH.md). Never commit them.

Tests that need the real files are skipped unless `SMART_SEARCH_MODELS` names the folder that holds them:

```sh
SMART_SEARCH_MODELS=/path/to/smartsearch ./gradlew :app:testDebugUnitTest
```

`SmartInstallTest` then checks the pins against the files, and `ClipTokenizerTest` runs against the real vocabulary. Tuning on a device uses the debug-only harness activity (SMART-SEARCH.md, section 7).

## Licences of what ships

Only Apache-2.0, MIT and BSD libraries. A new dependency needs:

1. an entry in `settings/OpenSourceLicences.kt` (unit tests fail when an `implementation` line or a group on the release classpath is not covered, or a licence has no text in `res/raw`);
2. a line in [NOTICE](../NOTICE), and its licence text in [licenses/](../licenses/) if it is a new one.

## Where the docs are

| File | What it covers |
|---|---|
| [PLAN.md](PLAN.md) | What the app is, decisions, tiers, milestones, risks |
| [PROGRESS.md](PROGRESS.md) | Milestone notes |
| [FORMATS.md](FORMATS.md) | Every format: what is listed, shown, played and saved, per Android version |
| [SMART-SEARCH.md](SMART-SEARCH.md) | Smart search: model files and pins, index format, scan, query, tuning |
| [models.md](models.md) | People: face models, face data at rest, "Scan now", engine API |
| [places.md](places.md) | Offline places and Trips, and how to add the GeoNames file |
| [ACCESSIBILITY.md](ACCESSIBILITY.md) | TalkBack, text size, touch, motion: what is covered and checked |
| [DOT-COVERAGE.md](DOT-COVERAGE.md) | Which screens follow the Dot look |
| [PERFORMANCE.md](PERFORMANCE.md) | How the release build is measured, results, open items |
| [DEVICE-CHECKLIST.md](DEVICE-CHECKLIST.md) | What to try first on a real phone |
| [REVIEW-1225.md](REVIEW-1225.md), [REVIEW-1225b.md](REVIEW-1225b.md) | Code review rounds and their fixes |
| [DATA_LOCATIONS.md](DATA_LOCATIONS.md) | Every store the app keeps on the phone, what rebuilds and what is only there |
| [REBUILD_DRILL.md](REBUILD_DRILL.md) | The drill on an emulator: a kill, cleared data, a lost segment, a lost key, with the request counts |
| [USER_DATA_SYNC.md](USER_DATA_SYNC.md) | Design only: tags, albums and choices in the bucket |

User-facing documents: [README](../README.md), [PRIVACY.md](../PRIVACY.md), [NOTICE](../NOTICE), and the local landing page `site/index.html` (one self-contained file, no external requests).
