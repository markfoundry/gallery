# sealed-bucket

The cloud backup package of the markfoundry gallery apps: a photo backup that is sealed on the device before it leaves, kept in
any S3-compatible bucket of the owner's own, and read back with nothing but the bucket's objects and a recovery code. It holds
the format and its spec, the keys, ids and bucket client, the upload and restore engines, the cloud library and the share core,
in Kotlin, Swift, JavaScript and Rust, all held to one set of known answers. The apps that use it are not here.

## What is where

| Folder | What it holds |
|---|---|
| `spec/` | `FORMAT.md` (the format, version 1, with its threat model and what was checked), `WEB_SHARING.md` (share links), `DEDUP.md` (skipping exact copies), `CLOUD_DELETE.md` (format 2: deleting from the backup) |
| `vectors/` | The known answers every language reads (its README says how each file is used and made) |
| `kotlin/` | A Gradle build of its own: `core` (plain JVM, no socket), `transport-jdk` (the one socket opener and the bucket and share gateways), `rust-bridge` (the UniFFI bindings, and the tasks that build the Rust library), `oracle` (test-only: the old JCA format code the Rust layer is held to) |
| `swift/`, `Package.swift` | The iPhone core, `GalleryCore` (no UIKit, no SwiftUI, no dependency) |
| `js/` | The format in JavaScript for a browser viewer (`js/README.md`) |
| `rust/` | `gcb-core` (the format layer, sans-io) and `gcb-ffi` (its library for the JVM and Android) |
| `service/` | The optional share service on AWS (`service/README.md`) |
| `tools/` | `b2-check` (a real Backblaze B2 bucket checked for what the format needs), `vectors` (the interop matrix), `package-api` (the API page) |
| `PACKAGE_API.md` | What a host may call, made from the Kotlin sources: do not edit it by hand |

## Using it from an app

The app holds this folder as `sealed-bucket/` (a git submodule) and uses it from source, offline, with no registry:

- **Gradle**: `includeBuild("sealed-bucket/kotlin") { name = "sealed-bucket" }` in the app's settings, then
  `implementation("com.markfoundry.sealedbucket:core")` and `implementation("com.markfoundry.sealedbucket:transport-jdk")`, with no
  version: the composite build puts these projects in their place. Test fixtures go by the same coordinates
  (`testFixtures("com.markfoundry.sealedbucket:transport-jdk")`), in tests and debug builds only. The Android library is built
  before the app packs it: `dependsOn(gradle.includedBuild("sealed-bucket").task(":rust-bridge:androidLib"))`, with
  `kotlin/rust-bridge/build/jniLibs` as a `jniLibs` folder. An app module whose tests reach the library applies
  `kotlin/gradle/rust-tests.gradle.kts` by its path.
- **Swift**: a local package at this folder (`GalleryCore`).
- **Web**: the viewer's `lib/` is a link to `js/lib`; a static host gets a copy with the link followed.

Only `transport-jdk` opens a connection (`JdkTransport`); `core` names no socket class (`NoNetworkInCoreTest`), and the host's
consent is a required argument of each gateway.

## Checks

```sh
./check.sh            # everything: names, the API page, node, Kotlin, Swift, Rust and the interop vectors
./check.sh --quick    # the name guard, the API page and the node suites
```

## History

History was regrouped when the project was split on 30 Dec 2026. Each commit holds the final text of its files. A commit's date
is when that area was last worked on before the split. The full history is in the gallery app's repository.

## Licence

PolyForm Strict License 1.0.0 (`LICENSE`). Third-party libraries keep their own licences: `NOTICE` and `licenses/`.
