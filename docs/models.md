# People: face models, data and engine API

Written 24 Dec 2026 with the People engine (branch `feat/people`), updated the same day with the designed
screens and the foreground "Scan now" (branch `feat/people3`). Covers the two model files People needs,
what the code assumes about them, where face data lives, the "Scan now" foreground service, the API the
screens use, and the debug-only fake models used to check the screens.

Smart search (find photos by what is in them, CLIP ViT-B/32) has its own model files, pins, index and tuning:
see [SMART-SEARCH.md](SMART-SEARCH.md). It shares ONNX Runtime and the "Scan now" notice builder with People,
nothing else.

**Status (25 Dec 2026): the two files are approved, pinned and bundled in `assets/models/` (YuNet `2023mar` 232,589 B, SFace `2021dec_int8` 9,896,933 B; sha256 pins in `ModelFiles`). Face detection and recognition have never run on a real photo until the owner turns People on, on the phone.** Older text below: The model files are not in the
repository, the pre- and post-processing is tested only against fake tensors, and the screens were checked
on the emulator with the debug-only fake models of section 8, which invent faces.

## 1. The two files (not in the repository)

Nothing was downloaded. **The owner must approve fetching these files** before anyone adds them. Until
then People shows "Face models are not installed" after consent (a full page: what is missing, that
nothing was scanned, and "Turn off People"), no scan runs, and no face database or key is created: the
engine opens its store only with consent AND models whose status is READY (`PeopleRuntime.engine`).

| | Face detector | Face recognizer |
|---|---|---|
| Model | YuNet, `face_detection_yunet_2023mar.onnx` (fp32, about 230 KB) | SFace, `face_recognition_sface_2021dec_int8.onnx` (int8, about 9.9 MB); the fp32 file `face_recognition_sface_2021dec.onnx` (about 37 MB) also works |
| Source folder | https://github.com/opencv/opencv_zoo/tree/main/models/face_detection_yunet | https://github.com/opencv/opencv_zoo/tree/main/models/face_recognition_sface |
| Direct file | https://github.com/opencv/opencv_zoo/raw/main/models/face_detection_yunet/face_detection_yunet_2023mar.onnx | https://github.com/opencv/opencv_zoo/raw/main/models/face_recognition_sface/face_recognition_sface_2021dec_int8.onnx |
| Licence | MIT (the `LICENSE` file in that folder) | Apache-2.0 (the `LICENSE` file in that folder) |
| Put it at | `app/src/main/assets/models/face_detection_yunet.onnx` | `app/src/main/assets/models/face_recognition_sface.onnx` |

Notes
- The OpenCV Zoo stores weights in Git LFS. A clone without LFS gives a text pointer of about 130 bytes
  instead of the model. The app detects that (`ModelFiles.inspect`) and shows the error state; it does
  not crash. Use `git lfs pull`, or the direct links above (UNVERIFIED: that GitHub's `/raw/` URL serves
  the LFS object rather than the pointer; check the size after fetching).
- The OpenCV organisation also mirrors zoo models on Hugging Face (`huggingface.co/opencv/...`).
  UNVERIFIED: that both files are there with the same names and bytes. Prefer the GitHub source.
- Until both SHA-256 pins are set, any file in `assets/models/` is treated as not installed
  (`ModelFiles.status` returns MISSING without reading it), so dropping files in is not enough. See
  section 9 for what must be checked before the pins go in.
- When the files are approved and added: put their SHA-256 in `ModelFiles.DETECTOR_SHA256` and
  `ModelFiles.RECOGNIZER_SHA256` (the app then refuses any other file), add both licence texts to the
  app's open-source notices, and consider `androidResources { noCompress += "onnx" }` in
  `app/build.gradle.kts` (a shared file: integrator's call; it only saves a decompress at load).
- Changing the recognizer file changes the stored fingerprint (`sface:<sha256>`); the engine then deletes
  all vectors, groups and names and rescans, because vectors from two models cannot be compared.

## 2. Licence and data-provenance caveat

The permissive licences cover the code and the published weights. They do not settle the training data:
- YuNet was trained on WIDER FACE. UNVERIFIED: the dataset's own terms (commonly described as for
  non-commercial research).
- SFace's paper reports experiments on web-scraped face sets (CASIA-WebFace, VGGFace2, MS-Celeb-1M
  derived sets). UNVERIFIED: which of them the zoo weights were trained on. MS-Celeb-1M was withdrawn by
  its publisher in 2019 and VGGFace2 is no longer distributed by its authors.

Whether weights trained on such data can ship in a Play app is a legal question the plan already lists
as open (PLAN section 6 and Risks). It must be decided before the Play release. People stays opt-in and
on-device either way. Not allowed, as before: InsightFace, AdaFace, EdgeFace weights, MobileCLIP,
YOLO5Face.

## 3. What the code assumes about the models

Code: `ml/Pipeline.kt` (pre and post-processing, pure Kotlin, unit tested with fake tensors) and
`ml/OrtTensorRunner.kt` (ONNX Runtime 1.22.0, CPU, 2 threads). Items marked UNVERIFIED come from how
OpenCV's own classes (`FaceDetectorYN`, `FaceRecognizerSF`) drive these models, written from memory of
that source, and must be checked against real outputs once the files are approved.

YuNet (`YuNetDetector`)
- Input: one tensor, `[1, 3, H, W]` float32, **BGR**, values 0..255, no mean, no scaling.
  UNVERIFIED: BGR (OpenCV passes its native BGR Mat with no channel swap).
- Size: if the model's H and W are fixed, the photo is letterboxed into them (scaled, padded right and
  bottom with black). If they are dynamic (-1), the photo is shrunk so its long side is at most 640 and
  padded to multiples of 32. UNVERIFIED: which of the two the 2023mar file has; the code handles both.
- Outputs: 12 tensors named `cls_8, cls_16, cls_32, obj_8, obj_16, obj_32, bbox_8, bbox_16, bbox_32,
  kps_8, kps_16, kps_32`, `N = (H/s) * (W/s)` rows each, with 1, 1, 4 and 10 values per row.
  UNVERIFIED: the names. A model without them is refused with an error state, never a crash.
- Decoding per stride s and cell (row r, column c): score = sqrt(clamp(cls) * clamp(obj)); centre =
  ((c, r) + bbox[0..1]) * s; size = exp(bbox[2..3]) * s; landmark k = ((c, r) + kps[2k..2k+1]) * s.
  Then NMS at IoU 0.3 over the best 5,000, score threshold 0.6, and the quality gate's 0.9.
- Landmark order: right eye, left eye, nose tip, right mouth corner, left mouth corner (the subject's
  right, so on the image's left).

SFace (`SFaceEmbedder`)
- Input: one tensor `[1, 3, 112, 112]`, **RGB**, 0..255, no mean, no scaling. UNVERIFIED: OpenCV calls
  `blobFromImage(aligned, 1, (112, 112), 0, swapRB = true)` on a BGR crop, which gives RGB; whether the
  network normalises inside (if it expected (x - 127.5) / 128 the vectors would be poor but valid).
- Output: one tensor of 128 floats; the code L2-normalises it.
- Same-person thresholds from the zoo demo: cosine 0.363, L2 1.128 (fp32). UNVERIFIED for int8. The
  clusterer does not use them directly (it is stricter, see section 4).

Alignment (`Alignment`)
- A least-squares similarity transform (rotation, uniform scale, shift; same as Umeyama in 2D) from the
  five landmarks to the 112 x 112 ArcFace template `(38.2946, 51.6963), (73.5318, 51.5014),
  (56.0252, 71.7366), (41.5493, 92.3655), (70.7299, 92.2041)`, then a bilinear warp, black outside.
  UNVERIFIED: the template values are copied from memory of OpenCV's `face_recognize.cpp`.

How to verify once the files exist: run OpenCV's Python `FaceDetectorYN` and `FaceRecognizerSF` on ten
photos and compare with a debug dump from the app: boxes IoU above 0.9, landmarks within 2 px, and
embedding cosine above 0.99 for the same photo. If the channel order is wrong, cosine drops to about 0.8.

## 4. Calibration constants

All of these are guesses until the plan's calibration (about 500 labelled faces from the owner's
library). The synthetic regression tests (`ClusterRegressionTest`) pin today's behaviour so a change is
visible.

| Constant | Where | Value | Meaning |
|---|---|---|---|
| `matchThreshold` | `ClusterConfig` | 0.50 | A face joins a person at this score |
| `centroidFloor` | `ClusterConfig` | 0.35 | ...and at least this close to the centroid (no chaining) |
| `exemplarMargin` | `ClusterConfig` | 0.12 | Best-exemplar similarity counts this much less than the centroid |
| `confidentThreshold` | `ClusterConfig` | 0.58 | Joins below it are review suggestions and never exemplars |
| `suggestThreshold` | `ClusterConfig` | 0.40 | Near faces from small groups offered as "Is this X?" |
| `mergeThreshold` | `ClusterConfig` | 0.45 | Average-linkage merge of two groups |
| `maxExemplars` | `ClusterConfig` | 8 | Diverse exemplars kept per person |
| `minPhotosToShow` | `ClusterConfig` | 3 | Named and user-made people are exempt |
| `minScore` | `QualityRules` | 0.9 | Detector score |
| `minFaceSizePx` | `QualityRules` | 112 | Shorter box side, in the image the crop is warped from |
| `maxYawDegrees` | `QualityRules` | 40 | Head turn estimated from the landmarks |
| `NOSE_DEPTH_RATIO` | `FaceQuality` | 1.0 | Nose depth over half the eye distance (yaw estimate) |
| `ANALYSIS_LONG_SIDE` | `ImageDecoderPhotoDecoder` | 1600 | Photos are decoded at this long side |

Calibration method: embed the labelled set, plot same-person and different-person cosine histograms
(pairwise and face-to-centroid), pick `matchThreshold` for at most 0.1% wrong joins, then rerun the
regression tests and update them on purpose.

## 5. Face data at rest

- Folder: `noBackupFilesDir/people/` (excluded from backup and device transfer by Android itself, on top
  of the app's backup rules). Files: `people.json` (consent, "Scan only while charging"), `faces.db`
  (SQLite), `face.key` (the data key, wrapped).
- Encryption: a random 256-bit data key, wrapped by an AES-256-GCM key in the Android Keystore (alias
  `people_face_data`, no user authentication so scans can run while the phone is locked overnight).
  Each embedding (float16, 256 bytes) and each name is sealed with AES-GCM: 12-byte IV, 16-byte tag, and
  associated data naming the row (`face/<id>/template`, `person/<id>/name`), so 284 bytes per face. Photo
  ids, boxes, scores and group flags stay plain so rows can be queried; they are not biometric templates.
- Delete all face data (also the master switch): consent off (written first), scans cancelled, the
  engine refuses late writes (new epoch) and closes the database, `SQLiteDatabase.deleteDatabase` removes
  the file with its journal files, then the wrapped key and the Keystore key are deleted. If the process
  dies half way, the next start finishes the delete (People is off, so any face file is a leftover).
- A photo that is trashed, moved into a hidden album or the Vault loses its faces at once, in any number:
  it is still seen, so this is certain (the screens reconcile on every library change; the worker does
  too). People who lose every photo go, names included.
- A photo that is simply gone (in no list at all) was deleted, or the library did not load (MediaProvider
  restarting, a volume not mounted, a read that failed). Fix of 25 Dec (review P0 3), `ForgetGuard` in
  `ScanPlanner.kt`, shared by the worker and the screens:
  - The worker reads the library with `MediaSource.read`; no cursor or an exception is
    `MediaRead.Failed`, the pass forgets and scans nothing and asks WorkManager to retry
    (`ScanOutcome.LIBRARY_UNREADABLE`).
  - The screens get their list from the shell (`LibraryViewModel`, which still turns a failed read into an
    empty list), so the planner refuses on its own: when the library itself reads as empty it forgets no
    vanished photo, at any library size, even if the Trash list answered (`LibraryView.anyLive`); otherwise a pass may forget any number of vanished photos up to `FLOOR` = 100, and above
    that at most `MAX_FRACTION` = half of the stored photos. 100 covers clearing a folder of screenshots or
    a trip in a normal library; half is far above what one deletion usually removes and far below what a
    bad read removes.
  - Anything over that is held: faces, names, merges and "Not X" stay. The People grid says how many
    photos are missing, with "Forget them" (after a confirm). That is the only way a held photo is
    forgotten, apart from "Delete all face data". The engine logs one line (counts only) when a hold
    starts or ends.
  - Known limit: an SD card that is unmounted for good, or a deletion below the limits while part of the
    library failed to load, is treated as deleted.
- Partial access (Android 14 "selected photos"): the app cannot tell a deleted photo from an unselected
  one (MediaStore shows neither). A stored photo out of sight keeps its faces for
  `PARTIAL_GRACE_MS` = 30 days, counted from the first time it was missed (stored in the `partial_missing`
  meta row, so it survives restarts with no schema change), then goes through the same guard. A photo
  that comes back in that time keeps its faces and its timer is cleared. A failed read (nothing seen)
  starts no timer. So switching from full access to a few selected photos holds the rest (more than half)
  after 30 days and asks, instead of dropping them; deselecting a few photos for 30 days forgets them.
  Before 25 Dec unselected photos kept their faces forever, so a photo deleted in another app never left
  People; that was an owner decision to confirm, and this changes it (owner may still choose otherwise).
- Known gap: when a photo's file changes it is scanned again with new face rows. "Not X" survives (it
  is keyed by photo and box), but positive corrections on that photo (a Yes in review, a move to a
  person) do not, and a user-made person whose only face was there disappears.
- Not scanned, ever: videos, the Trash, hidden albums, Vault items (`ScanRules.isScannable`).

## 6. "Scan now": foreground service and notification (shipped in feat/people3)

Owner decision 10: a scan the user starts runs as a foreground service with a notification. The manifest
now declares (and `ReleaseHygieneTest` pins):

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
<uses-permission android:name="android.permission.WAKE_LOCK" />
<service
    android:name="androidx.work.impl.foreground.SystemForegroundService"
    android:foregroundServiceType="dataSync"
    tools:node="merge" />
```

- `WAKE_LOCK` is needed, checked rather than assumed: in WorkManager 2.11.2 `Processor.startForeground`
  creates and acquires a wake lock before it starts `SystemForegroundService` (seen with `javap` on the
  AAR's classes). With the old `tools:node="remove"` the first foreground scan would throw.
- Still removed from the merged manifest: `INTERNET`, `ACCESS_NETWORK_STATE`, `RECEIVE_BOOT_COMPLETED`
  (work after a reboot is rescheduled on the next app start). `aapt2 dump permissions` on the debug APK
  lists exactly the six library permissions plus these four (and the internal receiver permission).
- Type `dataSync` (Android's description includes "local file processing"). Android 15 caps it at 6 hours
  a day; past that the system stops the work and the next run resumes from the checkpoint.
  `mediaProcessing` (Android 15+ only) would describe it better and could be declared alongside later.
- **Play declaration (needed before any Play release; checked 25 Dec against developer.android.com
  "Foreground service types" and Play Console Help answer 13392821).** An app targeting Android 14+ must
  declare each foreground service type under Policy > App content: what feature uses it, the user impact
  if it is deferred or interrupted, a video of a user starting it, and a use case. For `dataSync` Play
  lists "Local processing: other (such as encryption or resizing)", whose video must show "direct user
  initiated action, not automatic background tasks". What fits: only "Scan now" uses the foreground
  service, it is started by a tap, and it shows an ongoing notification with Pause. Impact if deferred or
  interrupted: the scan continues later from the last checkpoint, nothing is lost. The risks:
  - A reviewer may read face analysis as outside "data sync". Play lists `mediaProcessing` only for
    transcoding, so it is no safer. `specialUse` would need a manifest `<property>` with a free-form
    reason, and is reviewed too.
  - The background pass must never run as a foreground service. It doesn't today: `ScanWorker` calls
    `setForeground` only for a manual run.
  - UNVERIFIED: how Play's review actually treats this. If it is refused, the fallback is to drop the
    foreground service: "Scan now" becomes plain expedited or background work, with no notification, and
    the system may stop it sooner.
- `POST_NOTIFICATIONS` is asked only when the user taps "Scan now" on Android 13+, and the scan starts
  whatever the answer (without it the notification is not shown; the service still runs).
- `ScanWorker` calls `setForeground` only for a manual run. If Android refuses (the job started after the
  app went to the background because the battery was low, or the daily dataSync time is used up) it logs
  and carries on as plain background work, which the system may stop sooner.
- The notification (`ScanNotifications`, copy in `ScanNotices`): channel "People scan" at low importance,
  title "Looking through your photos", text "4,120 of 15,312 photos" with a determinate bar, updated per
  batch of 200, a "Pause" action (`WorkManager.createCancelPendingIntent`), tap opens the app. Counts only:
  it never names a person or shows a face. It goes when the scan ends.
- All four permissions are on the Privacy page (`settings/PrivacyReport`): "Notifications: Only for a scan
  you start" and "Work in the background: To finish a scan you start, with a notification" (the foreground
  service, its type and the wake lock share that row). None of them touches the network.

## 7. Engine API and the screens

Entry (routed by the shell at `people` and `people/consent`):

```kotlin
// ui/people/PeopleEntry.kt: consent, grid, person, review, settings, hidden people, own back stack.
@Composable fun PeopleEntry(library: LibraryViewModel, settings: AppSettings,
    onOpen: (List<MediaItem>, Int) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier,
    initialPersonId: Long? = null, openReview: Boolean = false)
// Wanted in AppRoot (integrator): person/{id} -> PeopleEntry(..., initialPersonId = id),
// person/{id}/review -> PeopleEntry(..., initialPersonId = id, openReview = true). Search opens person/{id}.
```

State holder: `ui/people/PeopleController` (an AndroidViewModel). `state: StateFlow<PeopleState>`
(prefs, model status, visible and hidden people sorted by `PeopleOrder`, banner, storage),
`notice: StateFlow<PeopleNotice?>` (snackbar text plus undo; `more` holds extra tokens when several people
are hidden at once), and actions `turnOn, notNow, scanNow, pause, setOnlyWhileCharging, deleteAll(message),
rename, merge, notThisPerson, moveToPerson, answer, setHidden (one or many), setCover, removePerson, undo`.

Process-wide: `ml/PeopleRuntime.get(context)`
- `prefs: PeoplePrefsFile` (`flow`, `value.enabled`): the Library tile reads "Off" from here. Consent stays in
  `people.json` (no-backup folder); `AppSettings.peopleEnabled` remains a hidden, unread registry entry so a
  restored settings file can never turn People on without the consent screen (owner may decide otherwise).
- `engine: PeopleEngine`, shared by the worker and the screens:
  - read: `people()`, `hiddenPeople()`, `namedPeople()`, `findByName(name, excluding)`, `person(id)`,
    `suggestions(id)`, `face(faceId)`, `photosOfPerson(id)` (Search), `peopleInPhoto(photoId)` (info
    sheet), `markers()`, `version: StateFlow<Long>` (bumps on every change), `progress: StateFlow<ScanProgress>`.
  - act (each returns an `UndoToken?`; null while People is off): `rename`, `merge(target, sources)`,
    `notThisPerson(id, photoIds)`, `moveToPerson(id, photoIds, to /* null = New person */)`,
    `accept(id, faceId)`, `reject(id, faceId)`, `setHidden`, `setCover`, `removePerson`; `undo(token)`.
- `turnOn()`, `notNow()`, `scanNow()`, `pause()`, `setOnlyWhileCharging(on)`, `deleteAll()`, `storageBytes()`.

Used by other areas (all empty while People is off or its models are missing, and re-read on every change):
`rememberVisiblePeople()`, `PeopleSearchRow(...)` and `PeopleInSearch.run(...)` (Search start row and
results by name), `PeopleInPhotoRow(photoId)` (info sheet, display only), `rememberPeopleToolStatus()`
(Library card line: "8 people", "Scanning 26%", "Models not installed"; wire it as
`AlbumsTab(..., toolStatus = LibraryToolStatus(people = rememberPeopleToolStatus()))`).

Pure pieces worth knowing: `Clusterer` (all grouping rules), `ScanRules.isScannable`, `ScanPlanner.plan`,
`ScanBanner.of` (banner copy, including a queued "Scan now"), `ScanNotices.of` (notification copy),
`Consent` (opt-in state machine), `ScanPolicy` (constraints), and in `ui/people/PeopleLogic.kt` the screen
rules (`PeopleOrder`, `PeopleText`, `NameMatch`, `ReviewSwipe`, `PeopleStack`, `PeopleToolStatus`,
`PeopleSearch`, `PeopleInSearch`).

Every read returns an empty result and opens nothing while People is off (or its models are not READY), so
no face database exists before consent.

## 8. Debug-only fake models (emulator checks; never shipped)

`app/src/debug/kotlin/com/markfoundry/gallery/ml/DebugFaceModels.kt` exists only in debug builds.
`PeopleRuntime` looks for it by name, and only when the app is debuggable; a release APK has no such class.
It is off until a flag file exists:

```
adb -s emulator-5556 shell run-as com.markfoundry.gallery touch files/people-debug-fake-models
adb -s emulator-5556 shell am force-stop com.markfoundry.gallery
```

The fake models do not detect anything: every photo gets one or two invented "faces" at fixed places, with
synthetic vectors for five made-up people chosen from a hash of the photo's pixels (in about one photo in
three the first face is a weak match, so review suggestions exist). They sleep 1.2 s per photo so a scan's progress and
notification can be seen. The real pipeline around them runs: decoding, quality gate, alignment, the
clusterer, the encrypted store, the worker and its notification. Remove the flag (or `pm clear`) to get
back to the real "models not installed" state.

## 9. Unverified until the real models run (review 25 Dec, P1 12)

People has never seen a real face. Until every box below is ticked on a phone with the approved files,
the only state a release build can reach is "Face models are not installed":
- `ModelFiles.DETECTOR_SHA256` and `RECOGNIZER_SHA256` are null, so `ModelFiles.approved` is false and
  `ModelFiles.status` returns MISSING without reading any file, even one dropped into assets
  (pinned by `ModelIoTest.thisBuildHasNoApprovedModelsSoNotInstalledIsTheOnlyState`).
- The engine opens no face database unless the status is READY, so nothing is scanned or stored.
- The only other way in is the debug fake models of section 8: debug builds only, behind a flag file.
  A release APK has no `DebugFaceModels` class (check with `apkanalyzer dex packages` on the release APK
  before each release).

Checklist, in order. Each item is something no test on this machine can show.

Files and runtime
- [ ] The two files are the real weights, not LFS pointers: sizes about 230 KB and 9.9 MB. Their
      SHA-256 is recorded and pinned in `ModelFiles`, and both licence texts are in the app's notices.
- [ ] ONNX Runtime 1.22.0 loads both files on the S24 (arm64) and on the emulator (x86_64).
      `OrtTensorRunner.create` has never run with a real model: JVM tests cannot load the runtime's
      native library (the AAR ships Android libraries only), so they only cover how its failures map.
- [ ] `OrtTensorRunner` input and output shapes as read from the files match section 3.

YuNet (detector)
- [ ] The input is BGR, 0..255, with no normalisation. A wrong order shows as many missed faces.
- [ ] Whether the input size is fixed or dynamic. The code handles both, but only fakes have run it.
- [ ] The 12 output names and row counts match `cls_8` ... `kps_32`. A model without them is refused,
      which would show as "People is not working".
- [ ] Box and landmark decoding matches OpenCV's `FaceDetectorYN` on ten photos: IoU above 0.9,
      landmarks within 2 px (section 3, "How to verify").
- [ ] Landmark order (right eye, left eye, nose, right mouth, left mouth) and the score threshold 0.6
      and NMS 0.3.

SFace (recognizer) and alignment
- [ ] The input is RGB, 0..255, with no normalisation. Check: embedding cosine above 0.99 against OpenCV
      `FaceRecognizerSF` for the same photo (about 0.8 means the channel order is wrong).
- [ ] The 112 x 112 ArcFace template values in `Alignment` (copied from memory).
- [ ] The int8 file's same-person cosine range against the zoo's fp32 0.363.

Quality gate and grouping (calibration, about 500 labelled faces from the owner's library)
- [ ] `QualityRules`: score 0.9, shorter side 112 px at 1600 px analysis size, yaw 40 degrees,
      `NOSE_DEPTH_RATIO` 1.0.
- [ ] `ClusterConfig` (section 4), at most 0.1% wrong joins. A wrong merge of two people is a
      privacy-visible failure: it shows one person's photos under another's name.
- [ ] Update `ClusterRegressionTest` on purpose after calibration.

On the phone
- [ ] Time, memory and battery per photo on the S24 (decode plus detect plus embed), and whether a
      15,000-photo library fits in Android 15's 6 hours a day of `dataSync` for "Scan now".
- [ ] Checkpoints every 200 photos survive being killed, unplugged and rebooted mid-scan.
- [ ] The Keystore key (`KeystoreKeyWrapper`, no user authentication) is created, survives a reboot, and
      what happens when the lock screen is removed or changed (expected: nothing, since it needs no
      authentication; UNVERIFIED). Delete all removes it.
- [ ] `SqliteFaceTables` against real SQLite: every table round-trips, the 500-id chunked deletes work
      with more than 500 ids, a failed transaction rolls back.
- [ ] Changing the recognizer file resets vectors, groups and names (fingerprint) and rescans.
- [ ] The screens with real people: 3-face minimum, review suggestions, merge, "Not X", hidden people,
      the info sheet chips and Search by name.

Instrumented tests do not exist yet (no `androidTest` source set, and no Robolectric). The last three
"On the phone" items are the first ones to automate when they are added.

## 10. The cut-out model (not People's)

"Cut out subject" (viewer > More, [CUTOUT.md](CUTOUT.md)) bundles a third file in the same folder:
`cutout_u2netp.onnx`, U-2-Net small from rembg's release (4,574,861 bytes, Apache-2.0, approved by the owner
25 Dec 2026). Its size and SHA-256 are pinned in `ModelFiles` (`CUTOUT_BYTES`, `CUTOUT_SHA256`) and checked at
every load (`CutoutModelFile.matches`) and by `ModelIoTest`. It is deliberately not in `ModelFiles.pins()`:
that list is People's, and a damaged cut-out file must not turn People's status BROKEN. Where it comes from,
its licence and what it gets wrong: CUTOUT.md, `NOTICE` and the open-source licences page.
