# The iPhone app: the design (stage 1)

Written 29 Dec 2026 (branch `feat/ios`). The owner moved from an iPhone to a Samsung and wants the iPhone backed up too, **into the same bucket, with the
same recovery code and the same on-bucket format** as the Android app (`sealed-bucket/spec/FORMAT.md` sections 1 to 7, and section 8 of `CLOUD_BACKUP.md`). This app is the iPhone's **uploader**; a reader
(the cloud library on the iPhone) may come later, and the web viewer (`WEB_SHARING.md`) already covers reading in Safari.

**What "read in Apple's documentation" means here.** No network was used. Every iOS behaviour this document states was read in the documentation that
ships with Xcode 26.5 on this Mac: the doc comments of the iOS 26.5 SDK's headers (`iPhoneOS26.5.sdk/System/Library/Frameworks/<Framework>.framework/Headers/`)
and CryptoKit's Swift interface, plus `man xcodebuild`. Each such claim names its header. **Anything else is marked "unconfirmed, needs the real phone".**
Stage 1 had no iOS simulator runtime, so nothing ran on iOS then. Since W3 and W5 (section 9.1) the app's own tests run on one iOS 26.5 simulator device, and
what was seen there is said where it is used; the simulator is still not the phone, so the rule above stands.

**Owner's open choices** (each is also marked where it is discussed; a default is given so work can go on):

| # | Choice | Default until the owner says |
|---|---|---|
| O1 | Which iOS version the iPhone runs, so the minimum iOS can be set | iOS 17 minimum; iOS 26 features used when present |
| O2 | The bundle id `com.markfoundry.gallery` (fixed for good at the first install) | that id |
| O3 | The name on the home screen: "Photos" (the working name) sits next to Apple's own Photos app | the working name, from `AppInfo.name` |
| O4 | Hidden photos (the Hidden album) | not backed up, and the page says how many were left out |
| O5 | Edited photos: back up the edited version as well as the original | yes, as its own item |
| O6 | Automatic background runs (a backup that goes on when the app is not open) | on, Wi-Fi only |
| O7 | Part uploads in a background session follow redirects (section 4.6) | accepted, with the checks of 4.6 |
| O8 | One folder (prefix) shared by both phones (section 4.8) | the same folder: one library |
| O9 | What to back up: everything, or items added from a day on | **decided: no default.** Setup asks for one of the two (the day picked and seen in a date picker), the Back up page shows which is in force, and no run starts before the choice |

## 1. Layout

```
sealed-bucket/              the package (plan v2): its Swift part is the GalleryCore library, no UIKit or SwiftUI
  Package.swift             at the package's root, so the app names the folder (`../../sealed-bucket`)
  swift/Sources/GalleryCore/  format, crypto, SigV4, index, journal, ledger, engine. `swift test` in sealed-bucket/ on macOS.
  swift/Tests/GalleryCoreTests/
ios/
  App/                      The iPhone app target, kept thin: screens and the adapters (PhotoKit, URLSession, Keychain, BackgroundTasks).
    Gallery.xcodeproj/project.pbxproj   hand-written, minimal
    Gallery.xcconfig        every build setting, in one reviewable text file
    Info.plist              the keys the build cannot generate (background modes, task ids)
    Sources/                one synchronised folder: every Swift file in it is part of the app (AppInfo, the app's name, and SigningProfile too)
    Tests/                  a synchronised folder too: the app's tests, run on the simulator
  tools/
    refresh.sh              re-installs the app from the Mac (section 6); written and dry-run here, never run
    com.markfoundry.gallery.refresh.plist   a launchd template for it
    test/                   refresh.sh on each layout of the Swift core, with a fake xcodebuild and xcrun (node --test)
```

**The core is where every rule lives.** Everything a test can check without a phone (bytes, keys, JSON, the planner, the commit order, the journal, the
ledger) is in `GalleryCore`, over protocols (`PhotoSource`, `Bucket`, `Clock`, `FileStore`). The app target holds only what needs iOS: PhotoKit,
URLSession, the Keychain, BackgroundTasks, notifications and the screens. An adapter that has logic in it is a bug in this layout.

**How the app target is made without the Xcode GUI: a hand-written `.xcodeproj`.** Checked on this Mac (29 Dec, Xcode 26.5) with a throwaway project:

- What builds: a project of object version 77 with **one `PBXFileSystemSynchronizedRootGroup`** (the `Sources` folder: no list of files to keep in step), the
  local package as an `XCLocalSwiftPackageReference`, and the settings in an `.xcconfig`. The command is
  `xcodebuild -project ios/App/Gallery.xcodeproj -target Gallery -sdk iphoneos CODE_SIGNING_ALLOWED=NO SYMROOT=<dir> OBJROOT=<dir> build`.
  It compiles the package for iOS and links it into an arm64 `Gallery.app`.
- What did not build at first: the brief's `-destination 'generic/platform=iOS'` (and any `-scheme` build). xcodebuild refused it with "iOS 26.5 is not installed.
  Please download and install the platform from Xcode > Settings > Components." The iOS **SDK** was installed, the iOS **platform component** was not. Once the
  iOS 26.5 simulator runtime was installed on this Mac (later on 29 Dec, not by this work), the scheme built with
  `-scheme Gallery -destination 'generic/platform=iOS'` and with `'generic/platform=iOS Simulator'` (both unsigned, `CODE_SIGNING_ALLOWED=NO`), each giving a
  `Gallery.app`. **The owner's Mac needs that component** to install on the iPhone and for `refresh.sh`; Xcode offers it the first time a phone is chosen.
- Why not an app product inside the package (`AppleProductTypes`, `.iOSApplication`): that product type is meant for Swift Playgrounds, and xcodebuild builds a
  package only with `-destination`. A hand-written project keeps every setting in plain text.
- Not used: XcodeGen, Tuist or any tool that would have to be downloaded.

**The bundle id is `com.markfoundry.gallery`** (the Android app's id; the two stores never meet) **and is never changed (O2)**: iOS keeps an app's data and its
Keychain items under it, so a changed id is a new app with nothing in it. If Xcode says the id is not available when the owner first installs (another team
registered it), a new one is chosen **before** that first install, never after.

**Signing team.** The project names no `DEVELOPMENT_TEAM`: the owner picks his team in Xcode once (a free Apple ID's personal team). Moving later from the free
team to a paid one changes the Team ID, which is part of the app's default Keychain access group, so the saved key and code may not be readable by the new build
(unconfirmed, needs the real phone). That is safe by design: the app then asks for the endpoint, key and recovery code again, which is its normal first run
(section 5), and the lost-ledger rules of `sealed-bucket/spec/FORMAT.md` section 7 make sure nothing is uploaded twice.

**Minimum iOS (O1).** The core needs nothing newer than iOS 17. Three things the design uses are iOS 26 only (read in the headers named): `PHAsset.addedDate`
(`PHAsset.h`), `PHAssetResource.contentType` (`PHAssetResource.h`) and `BGContinuedProcessingTask` (`BGTask.h`, `BGTaskRequest.h`). Below iOS 26 each has a
fallback (sections 3, 4 and 7). If the iPhone runs iOS 26, the minimum can simply be 26.

**Tests.** XCTest only (one framework, so the counts are plain). `swift test --scratch-path <dir>` from `sealed-bucket` (SwiftPM's `.build/` is not covered by the
repository's `build/` ignore rule, so builds go to a scratch path outside the tree).

## 2. Which crypto

**CryptoKit, no dependency.** What the Kotlin code uses and what replaces it:

| Spec and Kotlin (JCA) | Swift (CryptoKit) | Notes |
|---|---|---|
| `AES/GCM/NoPadding`, 12-byte nonce, 128-bit tag | `AES.GCM.seal(_:using:nonce:authenticating:)`, `AES.GCM.open` | see below for the byte layout |
| `HmacSHA256` | `HMAC<SHA256>.authenticationCode(for:using:)` | |
| HKDF by hand (RFC 5869, `vault/Crypto.kt`) | `HKDF<SHA256>.deriveKey(inputKeyMaterial:salt:info:outputByteCount:)` | RFC 5869 test case 1 is a test |
| `SHA-256`, `MD5` | `SHA256`, `Insecure.MD5` | MD5 only for the ETag check of section 7 |
| `SecureRandom` | `SecRandomCopyBytes` | a failure throws; there is no fallback generator |

**The GCM byte layout.** The format writes `ciphertext || tag` (section 4) and the journal writes `nonce || ciphertext || tag` (section 8). CryptoKit's
interface (`CryptoKit.swiftmodule/*.swiftinterface`) gives a `SealedBox` with `ciphertext`, `tag` and `nonce` apart, an initialiser
`SealedBox(nonce:ciphertext:tag:)`, and `combined`, which is optional and whose initialiser `init(combined:)` checks for "12 + 16" bytes of overhead. So:

- A chunk or the metadata block is written as `box.ciphertext + box.tag`, and read with `SealedBox(nonce: counterNonce, ciphertext: body.dropLast(16), tag: body.suffix(16))`.
- A journal record is `box.combined` (12-byte nonce first, tag last), and is read with `SealedBox(combined:)`.
- The interface does not spell the order of `combined` out in words: **the tests prove it** against an independent implementation (Node 24's WebCrypto, which writes
  `ciphertext || tag`) and against the published AES-256 test cases with a zero key and zero nonce.

**Where CryptoKit differs from the JCA use in the spec:**

- `AES.GCM.Nonce(data:)` takes the 12 bytes the format builds (three zero bytes, the 64-bit counter, the flag); a nonce of 12 zero bytes (the metadata block) is
  accepted like any other.
- CryptoKit does not refuse a repeated key and nonce either, so the spec's rule stands as it is: a header and its key are made together by one function with a
  fresh salt (on the phone inside the Rust layer, `SealingOutputStream.fresh`), and a fixed salt exists for tests only.
- HKDF with an empty salt is never used by the format (the salts are 32 zero bytes, `"gcb1"`, or an object's 16 random bytes), so the JCA code's "empty salt means
  32 zero bytes" never comes into it.
- **Wiping.** CryptoKit's `SymmetricKey` keeps its bytes in storage of its own and its interface says nothing about zeroing them. The core zeroes the byte arrays
  it owns (the master key's copy, a file's own key, a chunk held back) once it is done, as section 2 lists, but **Swift cannot promise a wipe**: a copy-on-write
  array or a `SymmetricKey` may leave a copy that the program cannot reach. This is the same kind of limit as Kotlin's `String`, said in the same place.
- Errors: a tag that does not verify is `CryptoKitError.authenticationFailure`; the core maps every CryptoKit error to its own `CloudCryptoError` and never puts
  the underlying text into a log.

**JSON text.** Every line is read with the core's own strict reader (`StrictJson`, on UTF-16 code units: Swift's `String` comparison uses canonical equivalence,
which would make `"\u00e9"` and `"e\u0301"` one key) and entries are written as the Android app's `org.json` writes them: keys in its order, no spaces, `/` as `\/`,
U+2028 and U+2029 escaped. That escaping is AOSP's `JSONStringer` as remembered, not checked against a phone's output; every reader accepts either spelling, so it
matters only where a long name is cut in the metadata block. A lone surrogate escape (`"\ud800"`) is refused here and accepted by the Kotlin reader; no writer makes one.

## 3. Photo access

**Permission.** Full library access (`PHPhotoLibrary.requestAuthorization(for: .readWrite)` answering `.authorized`; `.limited` is the partial grant, `PHPhotoLibrary.h`). **Limited access is refused with words**
("Allow access to all photos to back them up"): a backup of a hand-picked subset would leave new photos out without saying so, the same reason the Android app
stops on partial access. The Info.plist carries `NSPhotoLibraryUsageDescription`. Backup only ever reads.

**Enumeration.** `PHAsset.fetchAssets(with:)` with `includeAssetSourceTypes = [.typeUserLibrary]` (the library on this iPhone; shared albums are not backed up),
then `PHAssetResource.assetResources(for:)` per asset. Enumeration is cheap (no bytes are read); **exporting is the expensive call** and is made only for a file
that is to be uploaded. Hidden assets: O4 (default: not fetched, and counted for the page); with "Back up hidden photos" on they go up with `p:true`, so the readers
blur them. **Bursts**: `PHFetchOptions.h` says `includeAllBurstAssets` ("Whether hidden burst assets are included in fetch results") "Defaults to NO", so a listing has
one photo of each burst; the other frames are not backed up and are **counted and said** ("N photos of bursts are not backed up: only the photo each burst shows
is"): the count is a listing with every frame less the normal one, with the same hidden rule. Whether "Recently Deleted" items are ever returned is unconfirmed,
needs the real phone.

**One entry per resource.** The resource types (read in `PhotosTypes.h`) and what becomes of them:

| `PHAssetResourceType` | Backed up as |
|---|---|
| `.photo`, `.video`, `.audio` | the original, an item of its own |
| `.pairedVideo` | the video half of a Live Photo, an item of its own (`DEDUP.md` already counts "a Live Photo's two files, each one on its own") |
| `.alternatePhoto` | the other half of a RAW and JPEG pair, an item of its own |
| `.fullSizePhoto`, `.fullSizeVideo`, `.fullSizePairedVideo` | the edited render (an asset with `hasAdjustments`), an item of its own (O5) |
| `.adjustmentData`, `.adjustmentBasePhoto`, `.adjustmentBaseVideo`, `.adjustmentBasePairedVideo`, `.photoProxy` | not backed up: the edit's recipe, intermediates, and a temporary proxy |

Which resources a real asset carries (a Live Photo, an edited video, a RAW pair, a photo from a messaging app) is unconfirmed, needs the real phone, and is on the
owner's check list (section 9).

**The key** (the ledger's source key, `sealed-bucket/spec/FORMAT.md` section 3) is

`iPhone/` + `originalFilename` + `#` + the first 16 hex characters of `SHA-256(localIdentifier || 0x00 || the resource type as a decimal number)`

on **every** key, not only on a clash. iOS file names wrap around (`IMG_9999` is followed by `IMG_0001`), two resources of one asset can share a name, and the
Android rule ("append `#<library id>` only when two files share a key") would make a key change meaning the day a second file of that name appears. The type is
in the hash so a photo and its paired video never share a key. The key is never written to the bucket (it only feeds the id's HMAC and the local ledger), so
the hash leaks nothing. `localIdentifier` is assumed stable on one iPhone (`PHObject.h` declares it with no word about stability: unconfirmed); whether it
survives a restore to a new iPhone is unconfirmed, needs the real phone (if not, the lost-ledger look finds nothing and the files are uploaded again: never a
loss, and duplicates by hash, `DEDUP.md`, would catch them).

**The entry's fields** (`sealed-bucket/spec/FORMAT.md` section 5):

| Field | Value on the iPhone |
|---|---|
| `n` | `originalFilename`. For an edited render: the photo's own name with " (edited)" before its extension, and the render's extension (`IMG_0001 (edited).jpg`), since the render's own file name is a fixed word (unconfirmed, needs the real phone) |
| `d` | `iPhone/` |
| `m` | the MIME type of `contentType` (iOS 26) or of `uniformTypeIdentifier` below it; empty when there is none |
| `s` | the exported file's length. **`PHAssetResource` has no size** (`PHAssetResource.h` lists none), so the size, and with it the id, is known only after the export |
| `t` | `creationDate` in milliseconds, 0 when there is none |
| `mod` | **0 for an original** and `modificationDate` for an edited render (below) |
| `w`, `h` | the resource's `pixelWidth`, `pixelHeight` (iOS 16), else the asset's |
| `p` | false (the iPhone has no private folders) |
| `h256` | **always** written in the index entry (it is made while the file is sealed), so duplicates by hash (`DEDUP.md`) can match iPhone files |
| `th` | whether a thumbnail was made |
| `at` | the upload time |

**Why `mod` is 0 for an original.** `PHAsset.h` says `modificationDate` is "the date and time of the last modification to this asset **or one of its properties**":
a favourite, an album or a caption may move it, and the id moves with `mod` (`sealed-bucket/spec/FORMAT.md` section 3), so a whole video would be uploaded again under a new id
for a favourite. The bytes of an original never change on iOS (edits are a separate resource), and iOS does not say when an original file was last written, so its
`mod` is 0 ("not known", the spec's own default). This also keeps the id of an original the same forever, so the lost-ledger look of section 7 always finds it.
**An edited render** does change, and must get a new id when it does (or a new render of the same size would overwrite the old one's object), so its `mod` is
`modificationDate`. **The planner's change test** is a `version` the photo source gives with each item, kept in the ledger: an original's never changes; a
render's is the SHA-256 of the asset's `.adjustmentData` resource (a few kilobytes), so a favourite does not upload the render again while an edit does. Whether
every edited asset has that resource is unconfirmed, needs the real phone; without it the version falls back to `modificationDate` (an extra upload, never a loss).

**Originals that live only in iCloud** ("Optimise iPhone Storage"). An export is asked with `PHAssetResourceRequestOptions.isNetworkAccessAllowed = false`
(`PHAssetResourceManager.h`); an original that is not on the iPhone fails with `PHPhotosErrorNetworkAccessRequired` (3164, `PHError.h`: "network access is required").
Such items are **skipped and counted**: "N items are in iCloud, not on this iPhone." A switch, "Download originals from iCloud over Wi-Fi", allows the network for
the export, on Wi-Fi only. iOS 26.4 also offers a download-only job (`PHAssetResourceUploadJobChangeRequest.creationRequestForDownloadJob`) that fetches a resource
from iCloud in the background, but only inside a background-upload extension; it is a later option (section 9), not stage 1.

**Rejected: the system's own background upload (`PHAssetResourceUploadJob`, iOS 26.1).** Read in `PHAssetResourceUploadJob.h`: an app's
`com.apple.photos.background-upload` extension asks the system to send a `PHAssetResource` to an `NSURLRequest`. The system sends the resource's own bytes; nothing
in the API lets the app encrypt them first, so a photo would reach the bucket readable. Encryption on the phone is the owner's fixed decision, so it is not used.

**Thumbnails.** `PHImageManager` at about 320 px on the long side, with network access off, encoded as JPEG (`th` false when it cannot be made; a thumbnail never
fails the file).

## 4. Uploading under iOS rules

### 4.1 One file, step by step

Each step is made durable (section 4.4) before the next one relies on it.

1. **Room.** The free space is read (`NSURLVolumeAvailableCapacityForImportantUsageKey`, `NSURL.h`). A file needs **about twice its size** (the export and its
   sealed parts exist together while it is sealed) plus 64 MiB. A file that does not fit is **left for later and counted**, not failed: "N items need more free
   space on this iPhone (the largest needs X GB)". The run goes on with the files that fit. Built in W3: the size is known only after the export, so the PhotoKit source
   asks twice, 64 MiB free before the export and the size plus 64 MiB still free after it (together, twice the size plus 64 MiB before), and a file that does not
   fit ends as `PhotoSourceError.needsRoom` (the one core change of W3), which the engine counts in `RunResult.needsRoom` with the largest size. **The file is
   noted** (`room.json`: its key and the space it needs), so the next press does not write a 5 GB video out again while the iPhone is as full: it is skipped until
   that much is free, and forgotten once it fits or leaves the library. A disk that fills during the export says nothing of the file's size: what was written is
   noted as the least it needs, and the page then gives no size rather than a made-up one.
2. **Export** the resource to a temporary file (`PHAssetResourceManager.writeData(for:toFile:options:)`). Its length is the size; the id is made now:
   `HMAC(idKey, key, size, mod)`.
3. **Already there?** As `sealed-bucket/spec/FORMAT.md` section 7 (the lost ledger): an `o/<id>` of the right length whose own metadata block opens to this id, size and `mod`
   is the copy. It is recorded and the export is deleted.
4. **Seal** the export into the container, **straight into part files**: part 1 of `max(8 MiB, ceil(length / 9000))` bytes, part 2, and so on (the part rule of
   section 7). `uploadTask(with:fromFile:)` sends a whole file and has no offset or length (`NSURLSession.h`), so each part is a file of its own. The SHA-256 of the
   plaintext (`h256`) and of each part (`x-amz-content-sha256`) are made in the same pass. Then the export is deleted, so the disk holds one copy. In the core
   today a sealed part is handed to the `Bucket` seam from memory, one at a time; the part files belong to the background session (W4).
5. **Thumbnail** `PUT t/<id>`.
6. **The object**: one `PUT` when it is one part, else `CreateMultipartUpload` (the upload id is kept at once), one `UploadPart` per part file (its ETag is kept at
   once, and the part file deleted), `CompleteMultipartUpload`.
7. **`HEAD`** must give exactly the expected length.
8. **The journal entry** (with `h256` and `at`), then the **ledger row**, then the flight record is removed.

This is the commit order of `sealed-bucket/spec/FORMAT.md` sections 5 and 7, unchanged: a kill anywhere leaves at worst an object that no entry names, never an entry whose object
is not there.

### 4.2 Who runs the steps

- **In the app.** "Back up now" runs the engine in the foreground. "Keep the screen on while backing up" (a setting, off by default) sets
  `UIApplication.isIdleTimerDisabled` (`UIApplication.h`) only while a run goes and the app is in front.
- **When the app leaves the front during a pressed run (iOS 26).** The press also submits a `BGContinuedProcessingTaskRequest` (`BGTaskRequest.h`: "a workload
  [begun] immediately, or shortly after submission, which is allowed to continue running even if the app is backgrounded"). `BGTask.h` says such a task "will present
  UI while in progress", must report progress, and "may be forcibly expired" when it appears stalled. This is the closest iOS has to the Android user-initiated job,
  and is the main home of a long first backup. How long iOS lets it run is unconfirmed, needs the real phone.
- **Automatic runs (O6).** A `BGProcessingTaskRequest` with `requiresNetworkConnectivity = true` and `requiresExternalPower` from "Only while charging". `BGTaskRequest.h`:
  the system tries "within the next two days as long as the user has used your app within the past week"; `BGTask.h`: processing tasks "run only when the device is idle"
  and are ended "when the user starts using the device". It is submitted again after every run that left work, and its expiration handler stops the run as a Stop
  does (`BGTask.h` warns that a task with no expiration handler is marked failed, and one that does not call `setTaskCompletedWithSuccess` may be killed). The
  identifiers are listed in `BGTaskSchedulerPermittedIdentifiers` and registered before launch ends (`BGTaskScheduler.h`); `UIBackgroundModes` carries `processing`.
  This differs from Android's rule "no automatic start for the cloud" (`sealed-bucket/spec/FORMAT.md` section 11) on purpose: iOS gives an app no long run of its own unless it is
  open or the system picks the moment.
- **A part in flight when iOS suspends the app** is carried by a background `URLSession` (`backgroundSessionConfigurationWithIdentifier`, `NSURLSession.h`). Only
  the **bodies of parts and single-part objects** go through it; every other request (listings, `HEAD`, ranged reads, `k`, `repo.json`, segments, thumbnails,
  Create, Complete, Abort) goes through an ephemeral session while the app runs (section 4.6 says why).

### 4.3 What happens to a part in flight when iOS ends or relaunches the app

- **The app is suspended** with a part on the wire: the system goes on sending it. `sessionSendsLaunchEvents` (default yes for a background configuration,
  `NSURLSession.h`) lets the system launch the app in the background when the task ends; the app makes the session again under the same identifier, and its
  delegate gets the task's end (`URLSession:task:didCompleteWithError:`) with the response, whose `ETag` is kept in the flight record. After
  `URLSessionDidFinishEventsForBackgroundURLSession` the app calls the completion handler it was given (`NSURLSession.h`). It then goes on with the next step if it
  has time (the next part, or Complete, `HEAD`, the entry): how much time a background launch gives is unconfirmed, needs the real phone.
- **The app is killed** (memory, a crash): the same, the part's end is delivered at the next launch. **The user swiping the app away** may cancel background tasks;
  this is not in the headers and is unconfirmed, needs the real phone.
- **Whatever happened, the flight record decides.** A part with a kept ETag is done; a part without one is sent again **from its part file** (the same sealed bytes:
  nothing is encrypted twice, so no key and counter can serve two plaintexts, which is the condition `sealed-bucket/spec/FORMAT.md` section 11 puts on resuming). S3 keeps the
  last upload of a part number, so a part sent twice is harmless.

### 4.4 The flight record, and which stage a relaunch resumes

**Not built yet (W4).** Until it is, the core does what the Android app does: the next run's preflight aborts the upload ids a kill left, and the file starts again
with a fresh salt.

One small file per file in flight (`flights/<id>.json`, written beside and renamed over, made durable first; it holds the id, the key, the version, the size, the
upload id, the part files and their hashes, the ETags kept, the entry to write, and the stage). Nothing in it is secret (no key, no name: the entry it holds is
sealed with the journal key). What a run that finds one does:

| Stage found | What the run does |
|---|---|
| exported (no seal yet) | deletes the export and starts the file again |
| sealing | deletes the part files and starts again **with a fresh salt** (a partly written seal is never finished) |
| sealed, uploading | sends the parts that have no ETag from their files; **an upload id the bucket no longer knows** (`NoSuchUpload`) means the part files are dropped and the file starts again with a fresh salt |
| part files missing (iOS cleared the temporary folder) | aborts the upload id, starts again with a fresh salt |
| completed (Complete answered, `HEAD` or the entry not done) | `HEAD`, then the entry, as usual |
| journaled | the ledger row, then the clean-up |

**Uploads this iPhone started are not aborted while they can still be finished** (the Kotlin preflight aborts every id it kept, because Android always starts a file
again from zero). An id is aborted when its flight record is gone or unusable, after a user's Stop that is older than 24 hours (a Stop keeps the flight for a day,
so the next press goes on; the disk it holds is said on the page), and by Stop using. **The Android app aborts anyone's upload under `o/` older than 24 hours**
(section 7): an iPhone file that takes more than a day of short runs is aborted under it. The iPhone then sees `NoSuchUpload` and starts that file again with a fresh
salt: slower, never wrong. The iPhone keeps the same 24-hour rule for uploads that are not its own.

### 4.5 The signature's time

Every request is signed with Signature Version 4 and an `x-amz-date`, and S3 refuses a request whose time is more than about 15 minutes from its own
(`sealed-bucket/spec/FORMAT.md` section 7; B2's window is unconfirmed). A background task may start much later than it was made. So:

- A part's task is made only while the app runs, and is expected to start at once (a non-discretionary session, `discretionary = NO`, `NSURLSession.h`).
- Every background task is given `earliestBeginDate` (`NSURLSession.h`: it applies to background sessions only), so iOS asks the delegate
  `willBeginDelayedRequest` "when the system is ready to begin work for a task with a delayed start time set"; the app then **signs the request again** with the
  current time (the body and its hash are the same). Whether iOS launches a suspended app for that call is unconfirmed, needs the real phone.
- A part that still comes back `403` with `RequestTimeTooSkewed` or `RequestExpired` (or a `403` whose `Date` is more than five minutes off, section 7) is
  classified when its end is delivered, signed again with the bucket's time, and queued again at the next run.
- Presigned parts (query signing, valid for hours) would avoid all of this, but the S3 convention for them is `UNSIGNED-PAYLOAD`, which section 7 forbids
  ("never `UNSIGNED-PAYLOAD`"). Not used; listed for the owner only in case the real phone shows the steps above are not enough.

### 4.6 Redirects

Section 7 says "any `3xx` is an error, never followed (the `Authorization` header must not reach another host)". `NSURLSession.h` says that for tasks in background
sessions "redirections will always be followed" and the delegate is not asked. So the rule **cannot be kept for a background task**. What holds instead:

- Only part bodies go through the background session; every other request uses an ephemeral session whose delegate refuses every redirect.
- When a background task ends, its response's URL must have the saved host (and port 443, https); anything else is an error, the part is not recorded, and the run
  ends as "the endpoint is wrong". The bytes that went are ciphertext. Whether URLSession sends the `Authorization` header on to a redirect's host is unconfirmed;
  if it does, that host learns the key ID and a signature good for that one request for a few minutes (a SigV4 signature sends no secret).
- The owner decides (O7) between this and "parts only while the app is in front" (no background session at all: safe, slower, and a long video needs the app open).

**The transport seam** (`Transport` in `GalleryCore`, which the URLSession adapter of W3 implements). The core builds and signs every request (`S3Client`: path style,
the real payload hash, only `Content-Type`, `Range` and `x-amz-meta-*` from a caller, a fixed `User-Agent`), and the transport sends it as it is and answers
**without following a redirect** (a 3xx comes back, and the core ends the run as "the endpoint is wrong"). It keeps at most `limit + 1` bytes of a body, so an answer
over the limit is seen as too large without being held. It throws `NetError.unreachable` for a connection that fails (offline, a time-out, a reset, an untrusted
certificate), `NetError.certificateDates` for a certificate not valid at the phone's date, and `Stopped` when the run's Stop cut the request off.

### 4.7 The guarantees of section 7, when iOS can end the app at any time

- **The entry follows the object** (per file, in one thread), and the ledger row follows the entry: a kill in between leaves an object no entry names. While the
  file is still on the iPhone, the next run's lost-ledger look finds the object by its id and writes the entry (built, and covered by the kill test below); for a file
  that is gone from the iPhone the weekly check adopts the object from its own block (`WeeklyCheckTests`). Never an entry without its object.
- **The journal** is the Kotlin one: records of a 4-byte length and a sealed entry, appended and made durable (`fsync`), read by sliding one byte at a time past
  anything that does not open, put in place whole when it is emptied (written beside, made durable, renamed). A kill mid-append loses at most the cut record.
- **The ledger** is a file of rows, one JSON line each, appended and made durable; a torn last line is ignored; it is compacted by writing it whole beside itself and
  renaming. A kill loses at most the row being written (that file is then found by its id: the lost-ledger look).
- **A killed run resumes**: the next run (foreground, continued, processing, or a background launch for a part's end) aborts the uploads the kill left (the flight
  records of 4.4 will let it finish them instead, W4), uploads the journal, then plans; a file whose object was complete before the kill is found by its id and not sent
  again. `EngineTests` kills a two-file run at every one of its steps and checks this after each.
- **Later, a few at a time** (`CLOUD_BACKUP.md` 13.11): each upload has its own flight record, header and key, and the journal and the index keep one writer at a time.
  Nothing above depends on one file at a time.

### 4.8 Two phones on one folder

Adopting the Android backup means the **same folder**: `k` is under the prefix, and a new folder would be a new repository with a new code. `sealed-bucket/spec/FORMAT.md`
section 11 assumes **one phone per prefix**. What two writers do to it (a finding for the spec, reported with this stage):

- **Segment numbers collide.** Each phone numbers its segments from its own state; Android never looks at the bucket's numbers once it knows its own. Two segments
  with one `seq` are read and merged (section 5), so no entry is lost, but each collision is a "duplicate number" warning for good, and a gap can never be told from
  the other phone's numbers. **The iPhone narrows the race without a format change**: just before each segment upload it lists `x/`, reads each segment it has not
  seen in this run for its number (a whole `GET`: the number is in the segment's first line, under its seal), and numbers from the higher of its own next number and
  the bucket's highest plus one; a folder with no segment numbers from 1. That costs one listing per segment written and one `GET` per segment not seen yet (about 80
  for a library of 20,000, once a run). **What remains:** a segment the other phone writes between that listing and this write gets the same number (a test shows
  it: both are read, the duplicate is counted), and the Android app numbers from its own state only. Closing it needs a format decision (for example a writer id in
  the first line, or a conditional write, which the spec does not use): the owner's.
- **The weekly check adopts the other phone's fresh objects** (an object whose entry is still in that phone's journal): the rebuilt entry loses to the full one
  when it arrives (section 5, `rb`). Harmless.
- **Uploads are aborted across phones after 24 hours** (4.4). Harmless, slower.
- The ids never collide: every iPhone key ends in `#` and 16 hex characters of a hash, which no Android key has. (Android keys can start `iPhone/`: a Samsung
  with a top-level folder of that name, likely after a move, gives keys like `iPhone/IMG_0001.HEIC`; it is the ending that keeps them apart.)

## 5. Secrets

- **The Keychain holds them, never a file, never a log.** One generic password item (`kSecClassGenericPassword`, service `com.markfoundry.gallery.cloud`) holds the
  key ID, the application key, the recovery code's 16 bytes, the master key `M`, and the destination it is for (the ledger's target id, as `cloud-secrets.bin` does
  on Android, section 8). Its accessibility is `kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly`: `SecItem.h` says it is "recommended for items that need to be
  accessible by background applications" and that such items "will never migrate to a new device". Not synchronisable (no iCloud Keychain).
- **"Show the recovery code"** asks for the device's own lock first (Face ID, Touch ID or the passcode) and drops the code from the view as soon as the scene is no
  longer active or the page closes, so the app switcher's snapshot should not hold it (unconfirmed, needs the real phone). The code is never copied to the clipboard by the app.
- **The normal first run adopts the existing backup**: endpoint, bucket, key ID, application key, the folder, then the Android app's recovery code, which opens `k`
  (`sealed-bucket/spec/FORMAT.md` section 6, steps 2, 5 and 9). Nothing is written but a damaged or missing `repo.json` (never one that says it is newer). **A new repository is not made from the iPhone**
  (a decision of W5, for the owner to confirm): an empty folder is answered with words ("This iPhone adds to the backup your other phone makes. Set that one up
  first"), a folder with other files is refused, and a newer format is refused. The iPhone adds to the backup the Android app makes. A folder with the marker and
  no `k` is answered with its own words (the other phone writes `k` again at its next run), never as a wrong code.
- **Before each run**, a `k` that is gone means the folder was wiped or replaced: as `BucketBackupTarget.checkKeyObject` does, the check of the index against the
  bucket is made due **before** `k` is written again (`CloudState.folderWiped`: Kotlin's `clearReconciled` and `restartSequence`), and the engine, made after this
  check, runs it in the same run: every file the bucket lacks is sent again at once instead of being believed "backed up before" for up to a week.
- **Stop using** (and "Forget the saved key", which setup offers when the key of another place is kept and `choices.json` is gone) first cancels the uploads this
  iPhone began and did not finish (one try each, from the state's list, over any network as setup's requests are; one already gone is done, one this key may
  not cancel stays and the next is tried, the first unreachable answer ends the tries), then forgets in the order of `CLOUD_BACKUP.md` section 8. Its words say
  how many were cancelled, or that they stay in the bucket, billed, until the other phone's first backup to this folder clears them a day or more later, or the
  owner deletes them.
- **The real-Keychain test** uses its own service (`com.markfoundry.gallery.cloud.test`) and deletes only that: run on the iPhone it can never touch the saved
  key and code. Swift copies of the master key (in `CloudSecrets`, `CloudKeys` and the engine) are not wiped where Kotlin wipes its arrays: a Swift array is
  copied on write, so a wipe reaches only one copy. The Keychain's own bytes are zeroed after use, and setup's answer no longer carries the master key out of
  the service.
- **Files** the core writes (ledger, journal, state, flight records, temporary exports and parts) use `NSFileProtectionCompleteUntilFirstUserAuthentication`
  (`NSFileManager.h`, `NSURL.h`: readable after the first unlock even when the iPhone is locked, so a background run works) and are excluded from the iPhone's own
  backups with `NSURLIsExcludedFromBackupKey` (`NSURL.h`), as the Android app excludes every domain. Nothing in them is secret.

## 6. Signing expiry

- **A build signed by a free Apple ID stops opening after 7 days** (the brief; Apple's own words were not read here: unconfirmed). The app reads the expiry from the
  provisioning profile Xcode embeds in the app (`embedded.mobileprovision`). The profile is a signed CMS message and the iOS Security headers offer no CMS decoder,
  so the app takes the XML property list between `<?xml` and `</plist>` out of it and reads `ExpirationDate` with `PropertyListSerialization` (the parser is
  `SigningProfile` in the app, tested on a made-up profile). **With no profile** (a build from the App Store or TestFlight has none) the row and the reminder are left out.
- **Settings shows "Signing ends on 5 Jan 2027"**. The reminder is **off until the user turns it on** (the one time notification permission is asked); while on,
  a local notification (`UNUserNotificationCenter`) is set for 10:00 **two days before**, or, with less time left, for the next 10:00 before the end (none when no
  10:00 is left), and set again at every launch (a refreshed build moves it). Its title is "Signing ends soon" and its body names the day.
- **What the owner does each week:** connect the iPhone to the Mac (cable, or the same Wi-Fi once "Connect via network" is on in Xcode's Devices window), open
  `ios/App/Gallery.xcodeproj`, choose the iPhone and press Run. **Install over the top. Never delete the app first**: deleting it removes its data (the ledger, the
  journal) and may remove its Keychain items; the bucket is safe either way, and the next run would find every file by its id.
- **`ios/tools/refresh.sh`** does the same from the Mac, **from one named branch or commit** (`--ref`, required): it refuses a checkout with changes, prints the
  full hash and subject it builds, and builds exactly that commit from `git archive` in a folder of its own. `--dry-run` prints every command, runs none and touches
  no device; `--run` saves `xcrun devicectl list devices --json-output` to a file and goes on only when a device with **exactly** that UDID is listed with a
  transport (an offline paired iPhone has none), builds the **Release** configuration with `xcodebuild -quiet -project ... -scheme Gallery -configuration Release
  -destination id=<udid> -allowProvisioningUpdates build` (`man xcodebuild`: "Allow xcodebuild to communicate with the Apple Developer website ... Requires a
  developer account to have been added in Xcode's Accounts preference pane"), and installs with `xcrun devicectl device install app --device <udid> <Gallery.app>`.
  The JSON field names (`result.devices`, `hardwareProperties.udid`, `connectionProperties.transportType`) and the `devicectl` arguments are unconfirmed: devicectl
  was never run here; the check was run on a made-up listing (`--devices-json`). With no mode flag it prints its usage and does nothing; an option with no value
  says so. It finds the Swift core in the commit itself (`sealed-bucket/` as a folder or a submodule, or `ios/GalleryCore/` in a commit from before
  the package moved) and stops before anything is built, in `--dry-run` as in `--run`, when there is none; `ios/tools/test/refresh.test.mjs` runs it on
  each layout with a fake `xcodebuild` and `xcrun` (`node --test "ios/tools/test/*.test.mjs"`, also run by `tools/split/final-audit.sh`). The scheme's Run action builds Release too, so "press Run" installs the same build (no Debug sample screens, the byte loops optimised): an owner
  choice, since debugging from Xcode then needs the Debug configuration chosen by hand. **`ios/tools/com.markfoundry.gallery.refresh.plist`** is a `launchd`
  template that runs it daily at 21:00 while the Mac is awake (it does nothing when the iPhone is not reachable); its log is under `~/Library/Logs`, readable by
  the owner only (`Umask` 63), and gets only warnings and errors (`-quiet`). The owner fills in the script's path, the ref, the UDID and the log's path and loads
  it himself. Only `bash -n`, dry runs (no ref, a bad ref, a dirty checkout, a missing value, a reachable, an offline and a partly matching device) and
  `plutil -lint` were run here.

## 7. Settings and words

All words UK spelling, no em dashes, the app's name from `AppInfo.name`, and the Android app's other wording rules.

| Row | Words | Notes |
|---|---|---|
| Destination | the bucket and folder, "Change" | as Android |
| What to back up | "Back up everything" / "Every photo and video on this iPhone." or "Only items added from a day on" / "For when your other phone already holds the older ones. Items added before that day are left out.", with "Added from" and a date picker (the start of that day in the iPhone's calendar); none chosen until the user chooses, in setup or here, and Back up now waits | `addedDate` on iOS 26 ("the date and time this asset was added to the photo library", `PHAsset.h`), `creationDate` below it, so below iOS 26 an old photo saved after the day is left out, and so is the edited render of an old photo (O9) |
| Wi-Fi only | "Only on Wi-Fi" / "Backups use Wi-Fi only. Turn this off to use mobile data as well." (the ephemeral session leaves `waitsForConnectivity` at NO, so with only a cellular connection and cellular access off a task fails "immediately ... with an error (such as NSURLErrorNotConnectedToInternet)" rather than waiting, `NSURLSession.h`; the app maps that to "Could not reach the bucket". Unconfirmed, needs the real phone: check list, 18) | `allowsCellularAccess`, `allowsExpensiveNetworkAccess` off (`NSURLSession.h`) |
| Only while charging | "Only while charging" / "For backups iOS starts by itself in the background, when it chooses. This version does not start those yet." | `requiresExternalPower`, from W4; until then the switch is kept and has no effect, and the words say so |
| Keep the screen on | "Keep the screen on while backing up" / "Only while this app is open." | `isIdleTimerDisabled` |
| iCloud originals | "Download originals from iCloud over Wi-Fi" / "N items are in iCloud, not on this iPhone." | section 3 |
| Hidden photos | "Back up hidden photos" / "N hidden items are not backed up." | O4 |
| Skip duplicates | "Skip files already backed up" / "Only files that are exactly the same are skipped." | **hidden until `DEDUP.md` is built** |
| Signing | "Signing ends on 5 Jan 2027" / "Install it again from the Mac before then." | section 6, hidden with no profile |
| Show the recovery code | "Asks for Face ID or your passcode first" | section 5 |
| Stop using this bucket | as Android (`CloudText.FORGET_SUMMARY`), with "iPhone" for "phone" | it cancels this iPhone's unfinished uploads first and then says how that went (section 5) |

Every sentence the app shows is in `ios/App/Sources/Words.swift`; the table quotes it, and the file wins where they differ.

**Colours.** Persimmon #CC4A1E is the accent in light mode (white text on it is 4.6:1). In dark mode the accent is the Android app's dark tone of Persimmon,
#FFB599 (9.98:1 on the dark row colour #1C1C1E, where #CC4A1E is 3.7:1), with #3D1300 text on it (9.5:1). Problems and the Stop using row use the Android app's
error tones, #B3193A light (6.7:1 on white) and #FFB0C4 dark (9.9:1 on #1C1C1E), since the system red is 3.6:1 on white. The owner may want other tones.

## 8. Privacy

- **No analytics, no telemetry, no third-party SDK, script or font.** The only connections the app makes are to the bucket host the owner typed, after a consent that
  names the host and the bucket, as on Android (`CLOUD_BACKUP.md` section 10: https only, port 443, the exact host saved, no IP address, no redirect followed but as
  section 4.6 says). iCloud downloads are Apple's own and happen only with their switch on.
- **The consent sheet** copies the Android sentences (`ui/backup/CloudText.kt`) with "iPhone" for "phone": title "Send encrypted copies to this bucket?", body
  "<name> will connect to <host> and use the bucket <bucket>. Every photo and video is encrypted on this iPhone before it leaves it." followed by
  `WHAT_GOES_WITH_THEM` word for word ("With the copies go three things your provider sees: your key ID in each request's signature, how big each copy is and when it
  arrives, and the folder name you type, which is part of the address of every request. The network on the way does not see the folder name (the connection is
  encrypted), but <name> does not encrypt it, so keep anything private out of it.") and "Nothing is sent or read until you allow this." The sentence about reading
  copies back (`WHAT_READING_SHOWS`) is added when the iPhone gets a reader. Buttons "Allow and test", "Cancel".
- **Logs**: counts and enum names only; never a key, code, id, file name, path or exception text (as `com.markfoundry.gallery.log.Log`). The core has one logging
  function that takes a fixed message and counts.
- **App Store privacy manifest** (`PrivacyInfo.xcprivacy`): needed only for a store build (it declares the disk-space and file-time APIs). Not needed for the owner's
  own installs; listed in section 9.

## 9. Work packages for the rest

| Package | What it needs | Size |
|---|---|---|
| **W1 Core** (this stage) | format, crypto, strict JSON, recovery code, container, SigV4, id and tag, index entries and segments, journal, ledger, planner and engine over protocols, the profile parser; cross-implementation tests | L (done here) |
| **W2 S3 request layer** (in the core) | requests built and signed, answers parsed (listings, uploads, errors, `Content-Range`), retries and back-off, the error classes and the ETag check of section 7, over a `Transport` protocol; the rest of the weekly check (adopting objects no entry names, losses kept on the phone, strays) and the segment race narrowing of 4.8; tests with canned answers | M (done: `Transport`, `S3Client`, `S3Bucket`, `WeeklyCheck`, `LossWords`. The check of `k` and `repo.json` at the start of every run, `sealed-bucket/spec/FORMAT.md` section 6, came with setup in W5: `SetupFlow.beforeRun` in the app) |
| **W3 Adapters** (app target) | PhotoKit source (enumeration, export, version, thumbnail), URLSession transport (ephemeral and background, re-signing, redirect check), Keychain store, file store with protection and backup exclusion, clock; the free-space rule of 4.1 in the engine | M (done, section 9.1. The background session is made and tested but starts nothing until W4) |
| **W4 Background engine hardening** | the flight records of 4.4 and part files, BGContinuedProcessingTask and BGProcessingTask wiring, expiration as Stop, relaunch for a part's end, the time budget of a background launch | M, needs the real phone to tune |
| **W5 Screens** | setup (consent, form, recovery code), the Back up page (status, counts, words), Settings rows of section 7, "Show the recovery code", Stop using | L (done, section 9.1) |
| **W6 Library browsing** (reader) | the cloud library on the iPhone over the same core (index merge, thumbnails, ranged originals) | L, optional while the web viewer exists |
| **W7 Kind 5 reader** | open a share manifest (`WEB_SHARING.md` section 3) in the core | S (done: `ShareLink` reads both link forms, `ShareManifest` reads the plaintext strictly and opens an item's original and thumbnail with its own `K_o` and `K_t`, held to the Android share fixtures. Not in it: fetching through a tier 2 service and any screen, which go with W6) |
| **W8 Duplicates by hash** | `DEDUP.md` on the iPhone: the index's `h256` set, the ledger state | M, after Android's |
| **W9 Store build** | paid account, privacy manifest, App Review words | S |

**The core's test plan (no simulator).** Everything with a rule in it is in the core and runs under `swift test` on macOS: known answers (RFC 5869, AWS SigV4, the AES-GCM
zero-key cases), an independent implementation (Node 24's crypto) for AES-GCM with associated data, the Android app's own fixtures (copied byte for byte from
the repository's `sealed-bucket/vectors/repo` and `sealed-bucket/vectors/share`, and held to them by `FixtureCopyTests`, which fails when `sealed-bucket/vectors/` is missing: decrypt each and match `expected.json`; seal the
same plaintexts with the same master key, salts and ids and match the bytes), strictness cases from the Kotlin tests, and the engine over a fake bucket, a fake
photo source, a fake clock and files in memory (a run, a killed run at every step, a lost
ledger, a missing object, Stop, an iCloud-only item, two phones' segment numbers, the weekly check, a file without room), and the request layer over canned
answers (what is sent and signed, listings, multipart, retries, the clock fix, the ETag check, the failure classes), and the share reader against the Android share fixtures. The app target's own tests (section 9.1) run on one simulator device; what
needs the phone is the check list below.

**The owner's check list on the real iPhone** (each is a line of this document marked unconfirmed):

1. Install from Xcode with the free Apple ID; Settings shows "Signing ends on" a date about 7 days on; the reminder arrives two days before.
2. Install over the top a week later: the ledger and the Keychain item are still there (no question asked, nothing uploaded twice).
3. Full photo access; limited access is refused with its words.
4. On a few assets (a photo, a Live Photo, an edited photo, an edited video, a RAW pair, a screenshot, a photo saved from a messaging app) list the resources and their
   names: confirm the table of section 3 and the edited name.
5. Favourite an already backed-up photo: nothing is uploaded again. Edit it: the edited version is uploaded once.
6. With "Optimise iPhone Storage" on: the count of iCloud items; with the switch on, one is downloaded and backed up on Wi-Fi.
7. A first backup of 50 items with the app open; then press Back up now and leave the app: the system's progress shows (iOS 26) and the run goes on.
8. A 2 GB video: leave the app mid-upload, wait, come back: it goes on from its next part, not from zero.
9. Swipe the app away mid-part: what the next launch finds (section 4.3).
10. Airplane mode mid-run, then back: the run ends as "could not reach the bucket" and goes on later; no part is lost.
11. Leave the iPhone on the charger overnight with work left: a processing task ran (the page's last-run line).
12. The Android app's Cloud library shows the iPhone's items under "iPhone" with their dates; the web viewer opens one.
13. Low free space: a big video is left for later with its words, the small files go on; a second press does not write it out again (no wait, no heat).
14. "What to back up": setup asks it; with "Only items added from a day on", items added before that day are not uploaded.
15. VoiceOver on every page: each control is read with its words, and the recovery code is read as groups.
16. "Show the recovery code" with Face ID and with the passcode; the app switcher's picture of the app does not show the code.
17. Setup on the real bucket from a signed build: the Keychain item is kept (an unsigned simulator build cannot keep it), and a second press of Back up now finds
    everything unchanged.
18. "Only on Wi-Fi" on, Wi-Fi off and mobile data on, press Back up now: which words appear (expected "Could not reach the bucket"), and nothing is sent.
19. A burst of 10 photos: one is backed up and the page says 9 photos of bursts are not.
20. Leave the app mid-upload of a big video, then Stop using: the page says the unfinished upload was cancelled, and the provider's page lists none.
21. On a test folder only: empty it in the provider's page, press Back up now: every file is sent again in that run.

### 9.1 What W3 and W5 built, and what was seen (branch `feat/ios-app`)

**Built.** In `ios/App/Sources`:

- **Adapters**: `PhotoKitSource`, `PhotoRules` and `SystemPhotoLibrary` (full access only; one item per resource with the key rule of section 3; hidden photos left
  out and counted; iCloud-only originals skipped and counted; one export at a time, to a temporary file, under the room rule of 4.1; 320 px JPEG thumbnails; a
  library change watcher). `URLSessionTransport` (an ephemeral session; https on port 443 to the saved host and bucket only; no redirect followed; a capped body;
  Stop; the failure classes). `PartUploads`, the background session (its fixed identifier, launch events on, discretionary off, each part signed again when iOS
  starts it late, an answer from another host refused); it is made and tested and has no caller until W4. `KeychainStore`, `ProtectedFileStore`, `SystemClock`,
  `FreeSpace`, `NetworkWatch`, and `SigningReminder` (the expiry from the embedded profile, the notification at 10:00 two days before, permission asked only
  when the user turns the reminder on).
- **Models**: `CloudForm` (the form's checks, ported from `BucketEndpoint.kt`), `Choices` (what is chosen, with the consent for one host and bucket),
  `SetupFlow` (the look at the folder, the code opening `k`, the check before each run), `BackupService` (the pieces put together), `SetupModel`, `AppModel`, and
  `Words.swift` (every sentence).
- **Screens**: Setup (the form, the consent sheet naming the host and the bucket, the recovery code, the messages), Back up, Settings, Show the recovery code,
  Stop using, Signing, Privacy. Debug builds carry sample screens (`Samples.swift`, launched with `-screen <name>`, and `-bottom` to open scrolled to the end).
- **Tests**: `ios/App/Tests`, hosted in the app, run with `cd ios/App && xcodebuild -scheme Gallery -destination 'platform=iOS Simulator,name=gallery-ios-test'
  test CODE_SIGNING_ALLOWED=NO`: 118 tests, 2 skipped (the real Keychain, the file protection class). The setup, runs, the check before a run and Stop using go
  end to end over a bucket in memory (`MemoryS3`) seeded the way the Android app leaves a folder. The three `SystemPhotoLibraryTests` use the simulator's own
  library and skip on a device with no photos or no full access.

**Found on the simulator** (iOS 26.5, Xcode 26.5):

- `xcrun simctl privacy <udid> grant photos` writes a permission row of version 1, and Photos on iOS 26.5 asks for version 2 first, so the app saw "not asked".
  Setting the row of the test device to version 2 gave full access. This is the simulator's tooling, not the phone.
- An unsigned build has no Keychain entitlement: `SecItemAdd` answers -34018. The store is tested over a fake, and setup on the simulator would end with "Could
  not keep the key on this iPhone". The real Keychain needs a signed build (check list, 17).
- Hiding a photo from code shows a system question that names the app by its home-screen name ("Allow "Photos" to hide this photo?"), so O3 shows in system
  prompts too. An asset created hidden is not returned to the app at all, and creating an asset with a render and a recipe was refused (error 3300). The
  hidden count and the edited render's resources are therefore tested with fakes only.
- The simulator reports no file protection class (that test skips), and a background upload task in the unsigned test host logs "remote session is unavailable"
  (no test starts one).

**Seen** (simulator screenshots, each looked at and then deleted), in light mode, dark mode and the largest accessibility text size: Setup (the form, its
problems, the consent sheet, the code step, a message), Back up (with counts, running, without full access), Settings, Show the recovery code (before and after
the reveal), Stop using, Signing and Privacy. The top of every page was seen in all three, except the form with its problems in dark mode. The end of a page longer than the screen was
seen at the default size for Setup, Back up, Settings, Privacy, the consent sheet, Stop using and Signing in light mode, and for Setup, Back up, Settings, Privacy
and Stop using in dark mode; at the largest size for every page but Back up while running and without access. The middle of the long pages at the largest size
was not seen. The revealed code broke a line before a dash at the largest size; it is now shown in whole groups of four (seen again in all three). Titles and labels wrapped at the largest size with nothing cut off; every button is given at least 44 points in code.

**Not seen**: VoiceOver (the labels are set in code, not heard: check list, 15); the reveal through Face ID or the passcode (the simulator device has no
passcode, so the page would ask for one; the revealed state was seen with a sample: check list, 16); a notification arriving; the signing row with a real profile
(the simulator build has none; seen with a sample date); setup against a real bucket; anything in the background.

**Decisions for the owner** (made so the work could go on):

1. No new repository from the iPhone (section 5).
2. "Only while charging" is kept and has no effect until W4; its words say so (section 7).
3. The dark accent and the error tones (section 7, Colours).
4. The working name "Photos" shows in system prompts as well as on the home screen (O3).
5. `feat/ios` (W2's request layer) was merged into `feat/ios-app`, so the app codes to the real `Transport`.
6. The one change to the core: `PhotoSourceError.needsRoom` and `RunResult.needsRoom`, `needsRoomLargest` (commit f96452e1), so a file without room is left for
   later and counted rather than failed (4.1).
7. The check before each run reads `repo.json` and `k` at every press (two small requests). Stop using cancels this iPhone's unfinished uploads when the bucket
   can be reached and says plainly when it cannot (section 5).

### 9.2 The review of 29 Dec and what changed

A review of `feat/ios-app` at 32c3eab8 found 1 P1, 11 P2s and about 15 P3s; the format held (labels, fixtures byte-identical to Android). The owner decided the
open ones; each fix has a test.

- **Core** (`ios/GalleryCore`, five commits): `CloudState.folderWiped` for a `k` found gone (f202f8e1, P1); a key that may not list unfinished uploads gets none
  and the run goes on, as on Android (d5580534); tests for the HEAD length check before an entry, an undated upload never aborted, a file adopted and found again,
  adoption refusing an object not its block's length (4d699591, the four mutation survivors of the review, each now killed); `PhotoItem.privateFolder`, so a
  hidden photo's entry carries `p:true` (53f81357); `S3Error.refused` made public for Stop using (055df684). Swift's own `restartSequence` (the journal's, when the bucket has no segment) still keeps `damaged` and
  `adoptFrom`: Kotlin's resets them there too, and doing so here broke the resumed adoption of `WeeklyCheckTests`. Not changed on either side; Android's may be worth a look.
- **App**: P1 (the check due before `k` is written, tested with an emptied bucket and with a refused write of `k`); the date rule asked with no default (O9);
  the real-Keychain test under its own service; the choices file read field by field (an old file keeps its destination and consent; its old date switch is not
  carried over, since that date was never chosen); setup can forget another bucket's saved key; burst frames counted and said; a file too big for the room noted
  and not exported again until it fits; Stop using cancels this iPhone's own unfinished uploads first; `refresh.sh` builds a named commit of a clean checkout in
  Release after an exact UDID match. P3s done: setup off the Wi-Fi rule, a missing `k` said as such, hidden items `p:true`, the reminder's fallback, the Privacy
  page's words, the doc's id claim, Keychain bytes zeroed, a Keychain update's accessibility tested, consent withdrawn mid-run tested, the watcher test kept to
  the simulator.
- **P3s not done**: a test feeding iPhone-written bytes to the Kotlin reader (needs the JVM side); the 24-hour abort timed by the bucket's clock rather than the
  phone's (both apps would change); an iCloud download begun on Wi-Fi going on over mobile data (an export's network permission is set when it starts); tests of
  `includeHiddenAssets`, the file protection class and the reveal's lock (simulator limits).
- **Tests**: `swift test` in `ios/GalleryCore`, 188 tests, 1 skipped, 0 failures. The app's tests are now 145 (118 before), **not run on the simulator**: from
  29 Dec about 14:40 this Mac's session could not reach `CoreSimulatorService` ("Unable to lookup ... in the bootstrap"), so `xcodebuild` and `simctl` failed for
  every call. Instead the app's non-screen sources and their tests were copied into a throwaway macOS package and run with `swift test`: 134 run, 1 skipped,
  3 failed, and the 3 are that session's limits, not the code (type lookups answered nil, so two MIME types came back empty, and a package has no app bundle
  for the home-screen name); the free-space query answered 0 there, so it was read as unknown. Not run: `PartUploadsTests`, `SystemPhotoLibraryTests` and the
  real-Keychain test (it would use the Mac's own Keychain). Fourteen mutations of the fixes (the hook not run or run after `k`, a missing field that throws, the
  cancel after the state is gone, consent asked once, a run without a rule, the room note ignored, forget from any page, tries after an unreachable answer, a
  refused cancel ending the tries or counted as done, no rule asked, setup or Stop using held to Wi-Fi) each turned its test red. The app and its tests were type-checked with `swiftc` for the simulator (Swift 6, no warnings) at
  every commit, and the Release device build without `DEBUG`. Run the test command of 9.1 on the simulator before relying on them.
- **Not seen**: the "What to back up" choice in setup and on Back up, "Forget the saved key", the Stop using outcome and the burst line (samples `coderule`,
  `norule`, `another`, `stopped`, and `backup` for the burst line).
