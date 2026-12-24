# People: face models, data and engine API

Written 24 Dec 2026 with the People engine (branch `feat/people`). Covers the two model files People
needs, what the code assumes about them, where face data lives, what a foreground "Scan now" would need
in the manifest, and the public API the designed screens will call.

## 1. The two files (not in the repository)

Nothing was downloaded. **The owner must approve fetching these files** before anyone adds them. Until
then People shows "Face models are not installed" after consent, and no scan runs.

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
- A photo that is deleted, trashed, moved into a hidden album or the Vault loses its faces at once (the
  screens reconcile on every library change; the worker does too). People who lose every photo go,
  names included.
- Partial access (Android 14 "selected photos"), an owner decision to confirm: unselected photos KEEP
  their faces (they may just be unselected; principle 5, nothing lost by surprise), but are not shown;
  counts can then include photos the app cannot show. The alternative is to forget them (stricter
  privacy, but switching back to full access starts from zero). One line in `ScanPlanner.plan`.
- Known gap: when a photo's file changes it is scanned again with new face rows. "Not X" survives (it
  is keyed by photo and box), but positive corrections on that photo (a Yes in review, a move to a
  person) do not, and a user-made person whose only face was there disappears.
- Not scanned, ever: videos, the Trash, hidden albums, Vault items (`ScanRules.isScannable`).

## 6. Manifest: what WorkManager adds, and a foreground "Scan now"

Found while adding WorkManager 2.11.2 (checked with `aapt2 dump permissions` on the debug APK): its
library manifest merges four permissions. The app manifest already removes two. **The other two are in
the merged manifest now:** `RECEIVE_BOOT_COMPLETED` and `FOREGROUND_SERVICE`. People does not use either
in this round (no foreground service; work is rescheduled on the next app start after a reboot). The
manifest is a shared file, so these lines are for the integrator to add next to the existing removals
(or to keep the permissions and list them on the Privacy page):

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" tools:node="remove" />
<uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" tools:node="remove" />
```

`ReleaseHygieneTest` reads only the source manifest, so it does not catch merged permissions.

"Scan now" today is a plain WorkManager job with no charging or idle constraint (battery not low only),
not expedited (on Android 11, the minimum SDK, expedited work runs as a foreground service). The system
may stop a plain job after about 10 minutes; the worker then resumes from its last checkpoint. To make
"Scan now" a real foreground scan with a notification (owner decision 10 says yes; DESIGN decides the
notification), add:

```xml
<uses-permission android:name="android.permission.FOREGROUND_SERVICE" />
<uses-permission android:name="android.permission.FOREGROUND_SERVICE_DATA_SYNC" />
<uses-permission android:name="android.permission.POST_NOTIFICATIONS" />
<service
    android:name="androidx.work.impl.foreground.SystemForegroundService"
    android:foregroundServiceType="dataSync"
    tools:node="merge" />
```

and, in code: a notification channel ("People scan"), a runtime request for POST_NOTIFICATIONS on
Android 13+, `getForegroundInfo()` in `ScanWorker` returning `ForegroundInfo(id, notification,
ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)`, and `setForeground(...)` at the start of a manual run.
Also drop the `WAKE_LOCK` removal from the manifest: UNVERIFIED but likely, WorkManager takes a wake lock
for foreground work and would fail without it. Type choice, UNVERIFIED for Play review: `dataSync`
works on every supported version but Android 15 caps it at 6 hours a day; `mediaProcessing` (Android 15+,
`FOREGROUND_SERVICE_MEDIA_PROCESSING`) describes the work better and could be declared alongside it.
Every permission added must be listed on the Privacy page (`settings/PrivacyReport`); none of them
touches the network.

## 7. Engine API (what the designed screens call)

Entry (not wired into `AppRoot` yet):

```kotlin
// ui/people/PeopleEntry.kt: consent, grid, person, review, settings, hidden people, own back stack.
@Composable fun PeopleEntry(library: LibraryViewModel, settings: AppSettings,
    onOpen: (List<MediaItem>, Int) -> Unit, onBack: () -> Unit, modifier: Modifier = Modifier)
// AppRoot, when wired: composable("people") { PeopleEntry(vm, settings, ::open, onBack = { nav.popBackStack() }) }
```

State holder: `ui/people/PeopleController` (an AndroidViewModel). `state: StateFlow<PeopleState>`
(prefs, model status, visible and hidden people, banner, storage), `notice: StateFlow<PeopleNotice?>`
(snackbar text plus undo), and actions `turnOn, notNow, scanNow, pause, setOnlyWhileCharging,
deleteAll, rename, merge, notThisPerson, moveToPerson, answer, setHidden, setCover, removePerson, undo`.

Process-wide: `ml/PeopleRuntime.get(context)`
- `prefs: PeoplePrefsFile` (`flow`, `value.enabled`): the Library tile reads "Off" from here.
- `engine: PeopleEngine`, shared by the worker and the screens:
  - read: `people()`, `hiddenPeople()`, `namedPeople()`, `findByName(name, excluding)`, `person(id)`,
    `suggestions(id)`, `face(faceId)`, `photosOfPerson(id)` (Search), `peopleInPhoto(photoId)` (info
    sheet), `markers()`, `version: StateFlow<Long>` (bumps on every change), `progress: StateFlow<ScanProgress>`.
  - act (each returns an `UndoToken?`; null while People is off): `rename`, `merge(target, sources)`,
    `notThisPerson(id, photoIds)`, `moveToPerson(id, photoIds, to /* null = New person */)`,
    `accept(id, faceId)`, `reject(id, faceId)`, `setHidden`, `setCover`, `removePerson`; `undo(token)`.
- `turnOn()`, `notNow()`, `scanNow()`, `pause()`, `setOnlyWhileCharging(on)`, `deleteAll()`, `storageBytes()`.

Pure pieces worth knowing: `Clusterer` (all grouping rules), `ScanRules.isScannable`, `ScanPlanner.plan`,
`ScanBanner.of` (banner copy), `Consent` (opt-in state machine), `ScanPolicy` (constraints).

Every read returns an empty result and opens nothing while People is off, so no face database exists
before consent.
