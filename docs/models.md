# People: face models, data and engine API

Written 24 Dec 2026 with the People engine (branch `feat/people`), updated the same day with the designed
screens and the foreground "Scan now" (branch `feat/people3`). Covers the two model files People needs,
what the code assumes about them, where face data lives, the "Scan now" foreground service, the API the
screens use, and the debug-only fake models used to check the screens.

Smart search (find photos by what is in them, CLIP ViT-B/32) has its own model files, pins, index and tuning:
see [SMART-SEARCH.md](SMART-SEARCH.md). It shares ONNX Runtime and the "Scan now" notice builder with People,
nothing else.

Live Text (copy text from a photo, search the text in photos; two PP-OCRv4 files, downloaded on request) is in
[LIVE-TEXT.md](LIVE-TEXT.md). Its files are `ModelCatalog.OCR` (section 10 below) and are not in the APK; they have no
entry in `ModelFiles`, so People's status check never sees them. Cut out subject's one file is downloaded the same way
(`ModelCatalog.CUTOUT`, [CUTOUT.md](CUTOUT.md), section 11 below).

**Status (25 Dec 2026): the two files are approved, pinned and bundled in `assets/models/` (YuNet `2023mar` 232,589 B, SFace `2021dec_int8` 9,896,933 B; sha256 pins in `ModelFiles`). Face detection and recognition have never run on a real photo until the owner turns People on, on the phone.** Older text below: The model files are not in the
repository, the pre- and post-processing is tested only against fake tensors, and the screens were checked
on the emulator with the debug-only fake models of section 8, which invent faces.

## 1. The two files (not in the repository)

The owner approved these two files on 25 Dec 2026 and they are bundled. If one is missing or does not match its pin,
People shows "Face models are not installed" after consent (a full page: what is missing, that nothing was
scanned, and "Turn off People"), no scan runs, and no face database or key is created: the engine opens its
store only with consent AND models whose status is READY (`PeopleRuntime.engine`).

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
- Still removed from the merged manifest: `RECEIVE_BOOT_COMPLETED` (work after a reboot is rescheduled on
  the next app start). `INTERNET` and `ACCESS_NETWORK_STATE` are declared since 25 Dec 2026, only for model
  downloads (section 10); the release-manifest check allows exactly these two beyond the rest and nothing else.
- Type `dataSync` (Android's description includes "local file processing"). Android 15 caps it at 6 hours
  a day; past that the system stops the work and the next run resumes from the checkpoint.
  `mediaProcessing` (Android 15+ only) would describe it better and could be declared alongside later.
- **Play declaration (needed before any Play release; checked 25 Dec against developer.android.com
  "Foreground service types" and Play Console Help answer 13392821).** An app targeting Android 14+ must
  declare each foreground service type under Policy > App content: what feature uses it, the user impact
  if it is deferred or interrupted, a video of a user starting it, and a use case. For `dataSync` Play
  lists "Local processing: other (such as encryption or resizing)", whose video must show "direct user
  initiated action, not automatic background tasks". What fits: only "Scan now" and a model download the user started use the foreground
  service (section 10), each is started by a tap, and it shows an ongoing notification with Pause. Impact if deferred or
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
- All four permissions are on the Privacy page (`settings/PrivacyReport`): "Notifications: To show the progress of a scan,
  a conversion or a compress, a backup, a restore from a cloud backup, a Free up space check, a copy from a drive or a model download" and "Work in the
  background: To keep a scan, a conversion or a compress, a backup, a restore from a cloud backup, a Free up space check, a copy from a drive or a model
  download going after you leave the app, with a notification while it runs in the foreground" (the foreground service, its
  type and the wake lock share that row; the same service, notification and wake lock serve all ten foreground uses,
  docs/play/PERMISSIONS.md section 5). The scan itself uses no network; a download does,
  through `net/ModelGateway` only.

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
- `prefs: PeoplePrefsFile` (`flow`, `value.enabled`): the Utilities card reads "Off" from here. Consent stays in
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
results by name), `PeopleInPhotoRow(photoId, onOpenPerson)` (info sheet: with `onOpenPerson` each chip opens that person's page; without it, as for a photo in Trash, the row is display only), `rememberPeopleToolStatus()`
(Utilities card line: "8 people", "Scanning 26%", "Models not installed"; wire it as
`UtilitiesTab(..., toolStatus = UtilityToolStatus(people = rememberPeopleToolStatus()))`).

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

## 9. Unverified until the real models run on a phone (review 25 Dec, P1 12)

The two face models are bundled in `assets/models/` and pinned by SHA-256 (`ModelFiles.DETECTOR_SHA256` and
`RECOGNIZER_SHA256`, approved by the owner on 25 Dec 2026; `ModelIoTest` fails the build when a bundled file differs from
its pin), so a release build reaches READY and People can run. What nobody has checked is how well: until every box
below is ticked on a phone, the shapes, the colour order and every threshold are guesses.
- `ModelFiles.status` reads a file only when its pin is set and the file matches it; a swapped or damaged file is BROKEN,
  not trusted (review 25 Dec, P1 12).
- The engine opens no face database unless the status is READY, and People is off until the user turns it on, so nothing is
  scanned or stored before that.
- The debug fake models of section 8 are the only other way in: debug builds only, behind a flag file. A release APK has no
  `DebugFaceModels` class (`tools/play/verify-release.sh` fails when a debug-only class is in the release mapping).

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

## 10. Downloadable models (owner decision 25 Dec 2026)

The owner lifted the rule that the app may never request INTERNET, for one purpose: the app downloads the model files its
features need, after the user says yes, then runs them offline. The sentence for every screen and
document was: "Photos can connect to the internet only to download model files you choose. It never sends your
photos, data or any identifier." (On 27 Dec 2026 it was widened for the owner's cloud backup: see README.md and docs/CLOUD_BACKUP.md.)
The face models above stay inside the app and are not downloaded.

### 10.1 Layout

| Code | Role |
|---|---|
| `net/HostPolicy`, `net/NetError` | The host allow-list and the typed errors. Pure Kotlin, no Android imports |
| `net/HttpTransport`, `net/JdkTransport` | One HTTP GET. `JdkTransport` is the only file that opens a connection (JDK `HttpURLConnection` over https). No library was added |
| `net/ModelGateway` | The gateway: asks the consent first, checks the host policy on every hop, follows at most 5 redirects, sends only the fixed headers |
| `net/ModelDownloader` | Download to a `.dl` file, resume, size and SHA-256 check, atomic rename, free-space check |
| `ml/ModelCatalog`, `ml/ModelStore`, `ml/ModelConsent`, `ml/ModelUiState` | Pure: the pinned catalogue, what is on disk (READY, MISSING, CORRUPT), the consent, the screen states |
| `ml/ModelRuntime`, `ml/ModelDownloadWorker` | The Android side: the one place a gateway is built, and the WorkManager worker (listed as adapters in `MlPurityTest`) |
| `ui/models/*` | The consent sheet (`ModelConsentSheet`), the download buttons and bar (`ModelControls`), the Settings rows (`ModelSettingsRows`), all the words (`ModelsText`) |

Guards (tests): `NetworkOnlyInNetTest` fails if `java.net.URL`, `HttpURLConnection`, `HttpsURLConnection`, `okhttp`,
`Socket`, `WebView` or any other network class appears outside `net/` (debug sources included), if anything but
`JdkTransport` opens a connection, if a web address appears outside the catalogue and `net/`, or if a networking or
analytics library is added to Gradle or the shipped-dependency list. `PrivacyClaimsTest` fails if any user-facing
document or source still promises "no internet", lacks the honest sentence, or leaves out a host, a file name, the user
agent or a rule listed below. `ReleaseHygieneTest` and `checkReleaseMergedManifest` check the manifest.

### 10.2 The catalogue (`ModelCatalog`)

Sizes and SHA-256 are the files the owner approved. A file that differs in either is deleted and nothing is
installed. The addresses are `main` URLs, so the server may change a file; that can only make a download fail.

| Model (id) | Folder under `no_backup` | File | Bytes | SHA-256 | Address |
|---|---|---|---|---|---|
| Smart search, CLIP ViT-B/32 int8 (`clip-vit-b32`), MIT | `smartsearch/models` (shared with the sideload) | `vision_model_quantized.onnx` | 89,117,001 | `583fd1110a514667812fee7d684952aaf82a99b959760c8d7dca7e0ab9839299` | `https://huggingface.co/Xenova/clip-vit-base-patch32/resolve/main/onnx/vision_model_quantized.onnx` |
| | | `text_model_quantized.onnx` | 64,504,507 | `73baab855d406190da9faa498cfedf65f15cf309f4cc7385b7b032e6d08e5c3a` | `.../onnx/text_model_quantized.onnx` |
| | | `vocab.json` | 862,328 | `5047b556ce86ccaf6aa22b3ffccfc52d391ea4accdab9c2f2407da5b742d4363` | `https://huggingface.co/Xenova/clip-vit-base-patch32/resolve/main/vocab.json` |
| | | `merges.txt` | 524,619 | `9fd691f7c8039210e0fced15865466c65820d09b63988b0174bfe25de299051a` | `.../merges.txt` |
| | | `preprocessor_config.json` | 520 | `6f638fb9401a6d6296feff533ee7efe657b787c49f954f82f5906b36ef2a1b1f` | `.../preprocessor_config.json` |
| Live Text, PP-OCRv4 (`ppocr-v4`), Apache 2.0 | `models/ppocr-v4` | `ocr_det.onnx` | 4,745,517 | `d2a7720d45a54257208b1e13e36a8479894cb74155a5efe29462512d42f49da9` | `https://huggingface.co/SWHL/RapidOCR/resolve/main/PP-OCRv4/ch_PP-OCRv4_det_infer.onnx` |
| | | `ocr_rec.onnx` | 10,857,958 | `48fc40f24f6d2a207a2b1091d3437eb3cc3eb6b676dc3ef9c37384005483683b` | `https://huggingface.co/SWHL/RapidOCR/resolve/main/PP-OCRv4/ch_PP-OCRv4_rec_infer.onnx` |
| Cutout, u2netp (`u2netp`), Apache 2.0 | `models/u2netp` | `u2netp.onnx` | 4,574,861 | `309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8` | `https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2netp.onnx` |

CLIP totals 155,008,975 bytes. `ModelCatalogTest` checks the sizes and pins, that every address is https on an allowed host, and that
the CLIP pins are the ones `SmartModelFiles` already checks. It runs a real pin against a real file on every build:
`preprocessor_config.json` (520 bytes, the owner-approved file) is checked in under `src/test/resources/model-pins/` and must match
its pinned size and SHA-256. The big files are not in the repository; the check of every pin against them is MANUAL (set
`MODEL_FILES_DIR` to the folders that hold the approved files; without it that one test is skipped and says so).

### 10.3 What the gateway allows

- **Consent first.** `ModelGateway.get` asks the consent before it makes any request and before every redirect hop. Off, it throws
  `NetError.ConsentRequired` and no socket exists (`ModelGatewayTest` counts zero transport calls).
- **https only**, default port 443 only, no user info in the address. The manifest has `usesCleartextTraffic="false"` and a
  network security config with cleartext off, system trust anchors only, no `debug-overrides`, no domain exceptions.
- **Host list, exact suffix:** `huggingface.co`, `*.huggingface.co`, `*.hf.co`, `github.com`,
  `objects.githubusercontent.com`, `release-assets.githubusercontent.com`. `evilhuggingface.co` and
  `huggingface.co.evil.example` are refused. A redirect to any other host stops the download.
- **Redirects:** at most 5, each target checked again, relative `Location` values resolved against the current address
  (Hugging Face answers small files with one).
- **No cookies, no cache, no referrer.** Headers: `User-Agent: Photos-model-download`, `Accept: application/octet-stream`,
  `Accept-Encoding: identity`, and `Range` and `If-Range` when resuming. The platform adds `Host` and `Connection`. `useCaches` is
  off; the JDK then adds a fixed `Cache-Control: no-cache` and `Pragma: no-cache` (the unit test sees them), but Android's own stack sent
  neither (10.9).
  `If-Range` is the ETag or Last-Modified the server itself gave for that file, sent back unchanged so the server can tell the
  file has not changed; a value that is not printable ASCII (or longer than 256 characters) is never stored for resuming.
- **More than one request per file.** Each redirect hop and each resume or retry is another GET (at most 5 hops per attempt).
- **Failures are typed** (`NetError`: ConsentRequired, BadUrl, InsecureUrl, HostNotAllowed, TooManyRedirects, HttpStatus,
  Unreachable, BadRequestHeader, BadAnswer), and each is worded on screen (`ModelsText.failureLine`). 408, 429 and 5xx and a dropped connection
  are retried; the others are final.

### 10.4 What the downloader does

- Each file goes to `<name>.dl` next to its place, with `<name>.dl.json` (address, ETag, Last-Modified). Not `.part`: "Choose
  folder" and "Choose files" copy through `<name>.part`, so the two can never count or delete each other's file, and
  Settings > Privacy shows no Download for Smart search's model while a folder copy runs (`ModelDownloadGuard`).
- **Resume** asks `Range: bytes=N-` with `If-Range` (a strong ETag, else Last-Modified; a weak ETag is not used). A `200`
  answer starts again from 0, a `206` is accepted only if its `Content-Range` is well formed (numbers that fit a Long, the end not before the start, the total
  equal to the pinned size when given) and starts at N; one that cannot be read is a final failure (`NetError.BadAnswer`, the part is
  deleted, no automatic retry), a readable one that starts elsewhere starts again once; a `416` starts again once. A
  changed validator or address discards the part.
- The file is kept only when its size and SHA-256 match; it is then renamed into place (atomic move). A mismatch deletes it
  and fails with a designed error. A file already at its final name is hashed first: one with the pinned SHA-256 is not fetched again, any other is deleted and fetched. `ModelStore.file` and `diskState` hand a file out only after the same hash check (once per process for each path, size and modification time, then remembered), and `ModelStore.verify` always hashes and deletes what does not match.
- Free space is checked first (the remaining bytes plus a margin of 5% or 8 MiB, whichever is bigger), with a clear message.
- Cancel in the app (`ModelRuntime.cancel`) deletes the unfinished `.dl` files and their records; files of the model that were
  already finished and checked stay (Delete removes those). Pause in the notification (WorkManager's cancel intent) keeps the parts.

### 10.5 Background work

- Unique work `model-dl-<id>`, one at a time per model. Constraints: unmetered network (Wi-Fi) unless the user switched on
  Download on mobile data or tapped Download now on mobile data for this one (`NetworkType.NOT_ROAMING`: mobile data, never roaming), and battery not low.
  Turning Download on mobile data off replaces the running work (`ModelEnqueue`), so a download on mobile data stops and resumes on Wi-Fi.
  Backoff is exponential from 30 s; after 5 runs a transient failure becomes final.
- It starts as a `dataSync` foreground service (already in the manifest) with the channel `model_downloads`, id 4121, a
  progress bar and a Pause action. If Android refuses (notifications off, background start) it runs as plain work.
- The consent is read again when the worker starts and before every request, so withdrawing it stops a running download.
- After a restart of the phone a queued download continues the next time the app starts (`RECEIVE_BOOT_COMPLETED` stays removed).

### 10.6 Consent

`no_backup/model-consent.json`, its own file (a settings backup restore cannot turn a download on; `ModelConsentTest` feeds
`SettingsBackup.parse` a file with the consent keys and shows they are ignored): `allowAll`, `models` (the consent keys allowed on a
sheet) and `mobileData`. A consent key is `CatalogModel.consentKey`: the id plus 16 hex characters of a SHA-256 over every file's name, size,
fingerprint and address, so a catalogue change (another address, another pin, a file added) asks again. The gateway allows a model
when `allowAll` or its key is in `models`. Settings >
Privacy > Allow model downloads is `allowAll` (default off); turning it off also clears `models`, which the screen says. Tapping
Download on a sheet adds that one id; so does the first-run step, for all three catalogue models at once (`SmartSetup.plan`: the same `accept` per model, and `allowAll` is never touched; see `docs/ONBOARDING.md`). **Delete withdraws it again** (`ModelConsent.afterDelete`, called from `ModelRuntime.delete` for every catalogue
model, and so by Delete all models): the permission was given for fetching the files, so with the files gone the next use asks on the sheet again
instead of quietly downloading them (the Delete dialog says "and Photos asks first"; `ModelConsentTest`). The master switch is not touched: with Allow
model downloads on, a model downloads without asking, by that switch's own words, and the dialog leaves the sentence out. A damaged file, and a file from a newer app version (this version cannot tell what that one granted),
is moved to `.bak` and means no consent; writes then work as usual, so turning a switch off sticks after a restart. Only a file that
can neither be read nor moved aside leaves consent in memory for that run. "Allow model downloads" is one master switch, said so on
screen: on, every model may be fetched without a sheet; off withdraws it and every sheet permission.

### 10.7 Screens

- **Consent sheet** (`ModelConsentSheet`): the first time a feature asks for a model that is not allowed. Names the files with
  exact bytes and the first 12 characters of each SHA-256, the total, the source host and the hosts it may hand over to, what
  is sent, what is checked, the network rule, the licence, and Download / Not now. Dot-styled and right in every Look.
- **First-run step** (`ui/onboarding/SmartFeaturesStep`, `docs/ONBOARDING.md`): one yes or no for the three models together, after the photo permission result; the files come on Wi-Fi, and on mobile data only when Settings allows it. The size line is `SizeFormat.bytes` over `ModelCatalog.all` (about 175 MB), never typed; Details lists each file as the consent sheet does. Yes records the three per-model consents, turns Smart search on and queues the downloads smallest first (Cutout, OCR, CLIP), which then run side by side like any other three downloads; Not now records only that the question was asked.
- **Photos grid status row** (`ui/models/SmartFeaturesRow`): waiting (for Wi-Fi, for a connection, or just to start, by what `DeviceConditions.connection` reads), getting them with a thin progress line, paused while the battery is low, ready, or failed with Try again, while any of the three downloads exists. It reads the same `ModelUi` and work state as Settings; with no download it draws nothing and runs nothing.
- **Settings > Privacy:** the statement card (the honest sentence), Allow model downloads, Download on mobile data,
  Downloaded models (each model that is here, with its size, state and Delete after a confirm, which also withdraws the model's permission; Delete all models; Ask first
  again), the permission rows, and a Downloaded models row under On this phone only. Smart search's model and the cut-out model
  are always listed, so each has Download (about 150 MB, about 5 MB) there; Live Text is listed once it is asked for, and has its
  own Model files row on its page. Cutout has no settings page of its own, so this list is where it is downloaded and deleted
  outside the viewer.
- **Cut out subject** (viewer > More, `ui/viewer/cutout/CutoutScreen`): the entry is always there. With no model on the phone,
  opening it asks once (`ModelDownloads.request(ModelCatalog.CUTOUT)`: the consent sheet, or the download at once when allowed),
  and the stage shows the model panel in place of the photo: what is needed and its size, then the download's state and the
  buttons of Settings (Download, Download now on mobile data, Cancel, Try again), with plain reasons for Waiting for Wi-Fi and
  for each failure. Unlike Settings, the panel offers Try again after every failure, also a 404, a 403 or a refused address, because
  nothing else is left to press (no file on disk, so no Delete): the next request replaces the failed work record, so an app update
  that fixes the address is not held back by the old failure. When the file is ready the cut-out starts by itself (`CutoutModelGate`). Closing the screen leaves a
  download running.
- **Settings > Smart search > Model files:** a primary Download (about 150 MB) with progress, Cancel, Download now on mobile data
  and Try again, next to Choose folder and Choose files, which still work.

### 10.8 For the Live Text and Cutout builders (both done)

- Ask for a model with `ModelDownloads.request(ModelCatalog.OCR)` (from `rememberModelDownloads()`): it shows the sheet when the
  user has not allowed it and queues the download when they have. State: `rememberModelUi(model)`.
- Read the files with `ModelRuntime.get(context).store.file(model, name)` (null unless the file has its pinned size and SHA-256: the first call for a file hashes it, so call from a background thread).
- To ship a model inside the app later, use `BundledOrDownloaded(store) { name -> bundledBytes(name) }`: it prefers the downloaded
  file and falls back to the bundled one, and the feature does not change.
- The OCR row appears under Downloaded models once its files or a download exist; the Cutout row is always there.
- Their licence texts and NOTICE entries belong with the feature that uses the model.

### 10.9 Checked and not checked

Checked on 25 Dec 2026 with HEAD requests only (nothing was downloaded): every size above equals the server's
`Content-Length`; the Hugging Face addresses answer 302 to `us.aws.cdn.hf.co` (small files with a relative `Location`); the
GitHub address answers 302 to `release-assets.githubusercontent.com` with an ETag, a Last-Modified and `Accept-Ranges: bytes`.
Hugging Face revisions at the time: `Xenova/clip-vit-base-patch32` `6b7c523703ae26e39be4b03774966f8571c7f523`, `SWHL/RapidOCR`
`1cfba2e90fc938db55889873735088de210cc173` (informational: the addresses use `main`).

Checked on the emulator on 25 Dec 2026 (the debug-only `ModelDownloadHarnessActivity`, a local fake server on
`10.0.2.2`, a debug-only network config for that one address that the release build does not have): with consent off no
request reached the server; the production gateway refused the plain-http address without a request; a connection
dropped after 1 MiB left a 1 MiB part; the second run sent `Range: bytes=1048576-` and `If-Range: "v1"`, got a `206`
and ended with the right size and SHA-256; a same-size file with other bytes was deleted as a hash mismatch. The headers
Android's own `HttpURLConnection` really sent, read from the server: `User-Agent: Photos-model-download`,
`Accept: application/octet-stream`, `Accept-Encoding: identity`, `Host`, `Connection: Keep-Alive`, and `Range` and
`If-Range` when resuming. Nothing else (no cookie, no referer, no language header). The same screens were checked on a
release (shrunk) build with an empty crash log; the downloader itself is not started there (it would reach a real host).

Checked again on the emulator after the review fixes (25 Dec, harness started from adb, the same local server): the same five steps,
now with `.dl` files (the part was 1,048,576 bytes after the dropped connection, none was left after the second run), the same
request headers (`Accept`, `Accept-Encoding: identity`, `Connection: Keep-Alive`, `Host`, `User-Agent: Photos-model-download`, and
`Range: bytes=1048576-` with `If-Range: "v1"` on the resume), and, with `useCaches` off, no `Cache-Control` and no `Pragma` from Android.
On the release build: a 3 second MP4 played through the file/content-only media source (position and frames advancing), its details
sheet read the frame rate and codec through the scheme-checked reader, and Settings > Privacy showed the new Internet row ("Downloads
off"), the reworded notification and background rows, the master-switch text on the Allow dialog (cancelled, nothing allowed) and the
Smart search page, all in the Dot look. Not done on the device: the audio player (same media source, guard test only), the Standard
look, and anything with a real host.

UNVERIFIED (nothing was downloaded from a real host by the app):
- Resume against the real Hugging Face and GitHub servers (`Range` and `If-Range` through their CDNs, including a `206`
  from `us.aws.cdn.hf.co`).
- That the `main` addresses keep serving the same bytes (a change only makes a download fail).
- The foreground-service start from the background on Android 14 and newer, and Play's view of `dataSync` for a download (the
  declaration paragraph in section 6 applies).
- `ModelDownloadWorker` (WorkManager, the foreground notification, the unmetered constraint) did not run on the emulator,
  neither on the debug build nor on the release build: it only runs from a real Download tap. R8 keeps WorkManager's
  `ListenableWorker` subclasses by the library's own rules (UNVERIFIED on a release build).
- That WorkManager's unmetered constraint behaves on a real phone with Wi-Fi, Wi-Fi with a metered setting and mobile data.
- A download continuing after the phone restarts (it waits for the next app start, by design).
- That 155 MB over a poor connection ends well: the part is kept and resumed, but this was not tried at that size.

### 10.10 Review fixes of 25 Dec 2026

An independent security review found no blocker. What it asked for, and where it is:

- **Mobile data off stops a running download:** the running work is replaced (the part is kept), see 10.5.
- **A file is trusted only after its SHA-256:** `ModelStore.file` and `diskState` hash a file once per process for each path, size and
  modification time before handing it out; the downloader hashes a file at its final name before skipping it (10.4, 10.8).
- **The debug harness cannot be aimed or started by another app:** it needs the `DUMP` permission (which only adb's shell has), takes no
  input from the intent, and its test policy (`HostPolicy.forTests`, marked `@TestOnlyNetworkHook`) allows `10.0.2.2` on port 18765
  only. Its production-gateway probe uses a fixed address, and every response is closed.
- **The release privacy check cannot be skipped or fooled:** it parses the merged manifest and merged resources as XML and runs before
  `assembleRelease`, `bundleRelease` and the package tasks (DEVELOPING.md).
- **Consent:** a file from a newer app means no consent and does not stick; grants are keyed by id plus a digest of the files and
  addresses; the Privacy page's Internet row shows the real state (10.6).
- **Downloader:** `.dl` instead of `.part` (10.4), `NOT_ROAMING` (10.5), an unreadable `Content-Range` or an unsendable validator is
  a clean final failure, no HTTP cache (`useCaches = false`).
- **Players and readers take local files only:** `LocalOnlyPlayback` (a media source that knows `file` and `content` and nothing else)
  for the video and audio players, and `LocalUris.isLocal` before every platform reader that is handed an outside address.
- **Guards:** `NetworkOnlyInNetTest` strips comments (not strings), forbids the whole `java.net` package, `openStream`, `URL(`, `URI(`,
  `MediaPlayer`, ExoPlayer's default sources, finds test-only hooks by their `@TestOnlyNetworkHook` marker, and compares the release
  classpath, library by library (`:app:shippedArtifacts` against `src/test/resources/shipped-artifacts.txt`), failing on any difference and
  on any network library. `PrivacyClaimsTest` scans pages and sources for the wording the review found false.
- **Wording:** every claim the review found too strong is fixed in the app, the manifest comments, README, PRIVACY, the landing page and these docs.

## 11. The cut-out model (downloaded, not People's)

"Cut out subject" (viewer > More, [CUTOUT.md](CUTOUT.md)) reads one file, `u2netp.onnx`: U-2-Net small as the rembg project
hosts it (Apache-2.0, approved by the owner on 25 Dec 2026). Owner decision of 25 Dec 2026: it is **downloaded on request, not
bundled** (the release APK went from 42,264,334 to 37,689,332 bytes, 4.6 MB smaller; the file is not in git, not in `assets/`, and `CutoutModelFileTest.noCutoutFileIsInTheApp`
fails if one comes back).

| | |
|---|---|
| Catalogue entry | `ModelCatalog.CUTOUT` (id `u2netp`, folder `models/u2netp` under `no_backup`) |
| File | `u2netp.onnx`, 4,574,861 bytes (4.6 MB) |
| SHA-256 | `309c8469258dda742793dce0ebea8e6dd393174f89934733ecc8b14c76f4ddd8` |
| From | `https://github.com/danielgatis/rembg/releases/download/v0.0.0/u2netp.onnx`, which GitHub hands on to `release-assets.githubusercontent.com` (10.9); both hosts and `objects.githubusercontent.com` are on the host list (10.3), which this change did not widen |
| Consent | the same sheet as the other models (10.7), then Download; or Settings > Privacy > Allow model downloads. Delete withdraws it again (10.6) |

- **One pin.** The name, size and SHA-256 live in the catalogue only; `CutoutModelFile` reads them from it (`ModelFiles` has no
  cut-out constants any more, and the cut-out is still not in `ModelFiles.pins()`, so People's status is unchanged).
- **How it is read.** `CutoutModelSource` (pure) sits on `BundledOrDownloaded(store) { null }`, like `OcrModelSource`: the store's
  copy (size and SHA-256 checked when it is first looked at), then `CutoutModelFile.matches` again on the bytes before ONNX Runtime
  gets them. A missing or changed file is a `ModelLoadException`, never a crash (`CutoutModelSourceTest`).
- **Without the file** the menu entry stays and opening it asks for the download (10.7). Deleting the model (Settings > Privacy >
  Downloaded models) switches Cut out off until it is downloaded again.
- Where it comes from, its licence and what it gets wrong: CUTOUT.md, `NOTICE` and the open-source licences page.
