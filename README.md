# Photos

A fast, private, offline gallery for Android. No account, no ads, no analytics, and no internet permission: everything stays on the phone.

Working name "Photos" (repo `gallery`); the store name is not decided. Status: early (v0.1 in progress). The plan is in [docs/PLAN.md](docs/PLAN.md) and progress in [docs/PROGRESS.md](docs/PROGRESS.md).

## Build

Needs JDK 17+ (Android Studio's works) and the Android SDK (platform 37).

```sh
./gradlew :app:testDebugUnitTest :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

## Licence

PolyForm Strict 1.0.0: see [LICENSE](LICENSE). Personal and other noncommercial use is fine; sharing or changing the code needs the owner's OK.
