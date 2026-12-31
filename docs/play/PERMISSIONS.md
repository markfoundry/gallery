# Permissions, declarations and demo videos

Every permission and foreground service in the merged manifest, why the app needs it, which Play policy it falls under, the text to paste into the Play Console, and a script for each demo video.

Tags: **CONFIRMED (URL, read 25 Dec 2026)** means the page text said it. **UNVERIFIED** means memory, a summary, or a page I could not read. The Play Console forms are behind a login and were not seen, so field names below come from help pages and may differ from the live form. The owner reads each form and adjusts.

Code state read: main aa92dc7 (manifest; the model catalogue in `ml/ModelCatalog.kt` lists the Smart search, Live Text and Cutout models, all downloaded), plus the branches not merged yet (`feat/livetext`, `feat/usbbackup`, `feat/icon3d`). None of those three adds a permission. `feat/usbbackup` only widens the comment on the WorkManager foreground service (it adds "Back up now"). All three are merged now. Section 5 and the notification row were read again on 28 Dec 2026 from the integration branch (with the cloud backup, Free up space and the selection's Convert to HEIC and Compress).

## 1. Every permission, in one table

"Declaration" means a form in the Play Console. "Prompt" is what the user sees on the phone.

| Permission (in the manifest) | What it does in the app | Where it is asked (code) | Play declaration needed? | Prompt |
|---|---|---|---|---|
| `READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO` | Reads the whole photo and video library for the timeline, albums, search, editing, cleanup | `ui/onboarding/PermissionGate.kt`, at first start after the welcome screen | **Yes**: Photo and video permissions declaration (section 2) | Runtime, Android 13+ |
| `READ_MEDIA_VISUAL_USER_SELECTED` | Lets the user on Android 14+ allow only some photos. The app shows "Showing N selected photos" with Select more and Allow all | Same request as above; `PartialAccessBanner.kt` | Part of the same declaration. No page names it separately (UNVERIFIED) | Part of the same dialog |
| `READ_EXTERNAL_STORAGE` (`maxSdkVersion` 32) | The same library access on Android 11 and 12 | Same gate | No page names it (UNVERIFIED) | Runtime, Android 11 to 12 |
| `READ_MEDIA_AUDIO` | Utilities > Audio lists and plays the phone's music and recordings | `ui/audio/AudioSource.kt`, asked only when the user opens Audio | No page names it (UNVERIFIED), see section 3 | Runtime, Android 13+, lazily |
| `ACCESS_MEDIA_LOCATION` | Without it Android hides the GPS tag in photos. Used for the Map, Trips, and to keep or remove location when saving | `ui/map/MapEntry.kt`, `ui/viewer/InfoSheet.kt`, `ui/cleanup/HeicConvertScreen.kt` | No page names it (UNVERIFIED), see section 3 | Runtime, when the user taps Allow |
| `MANAGE_MEDIA` | Optional "media management": trash, restore, move and edit without a system dialog each time | `ui/onboarding/ManageMediaSheet.kt` (offered once), `Settings > Privacy` | No Play page names it (section 4). **UNVERIFIED** whether the Console flags it | Special access in Android settings, never a dialog |
| `USE_BIOMETRIC` | Fingerprint or face unlock for the Vault, through Android's BiometricPrompt | `vault/android`, `ui/vault/VaultEntry.kt`, `VaultUnlock.kt` | No. A normal permission | None |
| `POST_NOTIFICATIONS` | Progress notification for a scan, a conversion or a compress, a backup, a restore from a cloud backup, a Free up space check, a copy from a drive or a model download (section 5) | `ui/people/PeopleGrid.kt` (People's Scan now, and `rememberScanNow`, which `ui/settings/SmartSearchPage.kt` and `ui/settings/LiveTextPage.kt` use for their Scan now and Resume), `ui/cleanup/HeicConvertScreen.kt` (Convert, after its confirm), `ui/backup/BackupEntry.kt` (Back up now, and `rememberStartBackup`, which `ui/freeup/FreeUpScreen.kt` uses for its Back up now) | No. CONFIRMED (https://developer.android.com/develop/ui/views/notifications/notification-permission, read 25 Dec 2026): "Apps don't need to request the POST_NOTIFICATIONS permission in order to launch a foreground service." If the user denies it, on Android 13+ they "still see notices related to foreground services in the Task Manager but don't see them in the notification drawer" | Runtime, Android 13+, asked only when the user taps Scan now in People, Smart search or Live Text (or Resume in the last two), Convert in Cleanup > Save space, or Back up now. Each of those runs the same if the user says no. Convert to HEIC and Compress on chosen photos (`ui/viewer/convert`), an automatic backup, Back up again, a retry, the Free up space check (`freeup/FreeUpWorker.kt` only reads the permission), a copy from a drive and a model download never ask: their notification shows only if the user has allowed notifications |
| `FOREGROUND_SERVICE` | Required by Android to run a foreground service | none (declared only) | See section 5 | None. CONFIRMED (https://developer.android.com/about/versions/14/changes/fgs-types-required, "Users cannot revoke these permissions") |
| `FOREGROUND_SERVICE_DATA_SYNC` | The type permission for the WorkManager service (`foregroundServiceType="dataSync\|mediaProcessing"`), used by the five transfers | Manifest line for `androidx.work.impl.foreground.SystemForegroundService` | **Yes**: Foreground service declaration for `dataSync` (section 5) | None |
| `FOREGROUND_SERVICE_MEDIA_PROCESSING` | The type permission for the scans and the converters on Android 15 and newer (`ForegroundTypes.media()`): work on photos on the phone itself, so it does not spend the six hours a day Android gives `dataSync` | Manifest line for `androidx.work.impl.foreground.SystemForegroundService` (`dataSync\|mediaProcessing`) | **Yes**: Foreground service declaration for `mediaProcessing` (section 5) | None |
| `RUN_USER_INITIATED_JOBS` | Android 14 and newer: "Back up now" to a bucket runs as a user-initiated data transfer job, which Android accepts only for a press made while the app is on screen. It is not a foreground service: it does not count against the six hours a day of `dataSync` and shows in Android's list of running apps with a Stop. Anything Android refuses runs as use 7 below | `backup/BackupJobs.kt` (`BackupJobService`, not exported, bound by the system only) | No declaration found for it. UNVERIFIED whether the Console asks about it | None (install-time, normal) |
| `WAKE_LOCK` | WorkManager holds a wake lock while a worker runs in the foreground | none (library) | No | None |
| `INTERNET` | To download model files after consent: Smart search (about 150 MB), Live Text OCR (about 15 MB) and Cutout (4.6 MB), all through the same consent flow; and, only if the user sets one up and allows that exact host and bucket, a cloud backup of encrypted copies to a bucket of their own, and reading those copies back (the cloud library, a restore). Nothing else uses it | `net/ModelGateway.kt` (model downloads) and `net/BucketGateway.kt` (the cloud backup); `NetworkOnlyInNetTest` pins that only `net/` opens a connection | No declaration. It must match the Data safety form and the privacy policy | None (install-time, normal) |
| `ACCESS_NETWORK_STATE` | Lets WorkManager wait for an unmetered network (usually Wi-Fi; mobile data only if you allow it for model files or for one restore from a cloud backup, or for newly added items of a cloud backup, and a mobile plan the phone counts as unmetered also qualifies) before a download, a cloud backup or a restore; and lets the cloud library and a restore ask, before every read from the bucket (the list, each thumbnail, a photo, each window of a video), at every Restore, Continue or Try again tap and while a restore runs, whether the phone is offline, on Wi-Fi or on mobile data (a network Android has not validated, such as a sign-in page, counts as offline), so nothing is loaded on mobile data until you allow it; read when asked, with no callback and no polling | WorkManager constraint | No | None |
| `<package>.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION` | Added by an androidx library so the app can talk to itself. Other apps cannot hold it | none | No | None |
| `RECEIVE_BOOT_COMPLETED` | Removed from the merged manifest on purpose (`tools:node="remove"`) | n/a | n/a | n/a |

**Exported components (26 Dec 2026).** The "App icon" setting adds no permission. It splits the launcher entry into two exported `<activity-alias>` components of `MainActivity`, `LauncherDark` (enabled) and `LauncherLight` (disabled until chosen); the app enables one and disables the other (`icon/AppIconSwitcher.kt`). They carry the MAIN and LAUNCHER filter only, which a launcher uses and no other app can use to reach anything the launcher could not. `MainActivity` keeps `exported="true"` (it has no intent filter now). The reviewed list is `tools/play/release-manifest.reviewed.txt`; `verify-release.sh` fails on any difference.

No location permission (`ACCESS_FINE_LOCATION`, `ACCESS_COARSE_LOCATION`), no contacts, no camera, no microphone, no phone, no SMS, no `QUERY_ALL_PACKAGES`, no `MANAGE_EXTERNAL_STORAGE`, no exact alarms, no full-screen intent. The release build has a check (`checkReleaseMergedManifest`) that fails on any permission outside an allow-list, so a library cannot add one by accident. Playtech owns that check.

## 2. Photo and video permissions declaration (`READ_MEDIA_IMAGES`, `READ_MEDIA_VIDEO`)

### What Play says (all read 25 Dec 2026)

- Who may keep the permissions. CONFIRMED (https://support.google.com/googleplay/android-developer/answer/14115180): "Apps whose core functionality revolves around broad access to Photos and Videos may use the permissions above." The same page gives the example "gallery apps" (a page FAQ about apps that manage and maintain all of the user's photos and videos). The words "photo manager" do not appear; "gallery apps" does.
- A declaration is required. CONFIRMED (https://support.google.com/googleplay/android-developer/answer/16558241 and 14115180): the developer must "submit a Play Console declaration to demonstrate access needs for Photos" and explain why the Android photo picker is not enough.
- A custom picker does not qualify on its own. CONFIRMED (14115180 FAQ): "Apps that have custom pickers are not automatically qualified to use the permission".
- Not required to use the system photo picker if the app is not core. CONFIRMED (14115180 FAQ).
- Dates. CONFIRMED (https://support.google.com/googleplay/android-developer/answer/15800983): policy effective 22 Jan 2025, extensions to 28 May 2025. Both are past, so a new app is held to the policy from its first submission.
- The form fields and any demo video limits for this declaration. **UNVERIFIED.** No readable page lists them, and the form is behind the Console login. The generic permissions declaration page (https://support.google.com/googleplay/android-developer/answer/9214102) says CONFIRMED "You must specify your app's core functionality from the list of supported use cases." and "You must provide a video demonstration" with a YouTube link preferred and a cloud-storage link accepted. It gives no length or language limit. Plan for the video (section 6, script A) in case the form asks.
- Other permissions. READ_MEDIA_VISUAL_USER_SELECTED, READ_MEDIA_AUDIO, ACCESS_MEDIA_LOCATION, READ_EXTERNAL_STORAGE and MANAGE_MEDIA are not named on any of the five policy pages read for this. The photo and video policy names only the first two.

### Text to paste

Core functionality (pick "gallery or photo management" in the use-case list if there is one):

> <app name> is a gallery app. Its core function is to show, organise, search, edit and tidy all of the user's photos and videos on the device. It has a timeline of the whole library grouped by day, month and year, albums and folders, favourites, a 30-day Trash, search, an editor, a Vault, and Cleanup tools that look across the whole library (duplicates, large files, screenshots, blurry photos, JPEG to HEIC conversion). It also indexes photos in the background on the phone for search and memories.

Why the Android photo picker is not sufficient:

> The photo picker returns the few items a user picks for one task. A gallery needs standing access to the whole library so that the timeline, albums, Trash and search are complete and stay current as photos are added, and so that tools that compare or scan many photos can run. A picker cannot provide a persistent library view, change notifications, albums, Trash handling, or whole-library cleanup. The app does not collect or share any photo or video, and works on the device. It uploads photos and videos only when the user sets up a cloud backup to a storage bucket of their own, encrypted on the phone first (see the Data safety form and privacy policy). On Android 14 and newer it also works when the user grants only selected photos: it shows "Showing N selected photos" with Select more and Allow all buttons.

When asked how the permission is requested:

> At first start, after a welcome screen that says what the app does and that nothing of the user's is sent unless they ask (a model download they agree to, a backup to a bucket they set up). The system permission dialog follows, then one screen that asks, once, whether to download the files for the smart features on Wi-Fi (Download on Wi-Fi or Not now; nothing downloads before the tap). If the user declines the permission, the app shows a page that explains how to turn access on in Android settings.

## 3. Permissions no Play page names: say why, in case a reviewer asks

None of these has a Console declaration that I could find. Keep the text ready for the review notes.

`READ_MEDIA_AUDIO` (Utilities > Audio):

> Utilities > Audio lists the music, recordings and voice notes stored on the phone and plays them with pause, seek, speed and loop. The permission is requested only when the user opens Audio, never at first start. Audio never appears in the photo grid. Declining it only hides the Audio list.

`ACCESS_MEDIA_LOCATION`:

> Android hides the GPS tag in a photo unless this permission is held. The app reads the place a photo was taken (from the user's own photos, on the device) to show the Map and Trips, and to keep or remove the location when the user saves, copies or shares a photo. Sharing removes the location by default. The places stay in an index file on the phone, and the app sends them nowhere itself. They are also inside each photo's file, so a cloud backup the user sets up carries them, encrypted with the file.

`READ_EXTERNAL_STORAGE` (max SDK 32): the same library access on Android 11 and 12, where the media permissions do not exist.

## 4. `MANAGE_MEDIA`: what Play and Android say

- **Play.** I read seven Play pages and ran two searches. **No Play page mentions MANAGE_MEDIA.** Pages: the "Permissions and APIs that access sensitive information" page (answers 16558241 and 9888170), 14115180, 16935362, 15800983, 9214102, and the all-files-access page 10467955 (which lists media-file access as an invalid use of MANAGE_EXTERNAL_STORAGE and offers MediaStore as the alternative). This is absence of evidence on those pages only. **I cannot say "no declaration is required".** UNVERIFIED whether the Console asks. The real test is uploading the first bundle to the Internal testing track and reading the Policy status and App content pages. The list of declaration items is in ACCOUNT-AND-RELEASE.md.
- **Do not swap it for `MANAGE_EXTERNAL_STORAGE`.** CONFIRMED (10467955): "Media Files access" is listed among invalid uses of all-files access.
- **Android.** CONFIRMED (https://developer.android.com/training/data-storage/shared/media, "Media management permission"): for apps that target Android 12 or higher, the user can grant media management as a special access, and then `createWriteRequest()`, `createTrashRequest()` and `createDeleteRequest()` run "without showing a confirmation dialog". Without it, "you must show a confirmation dialog to the user each time your app attempts to modify or delete a file." The permission is granted from the Media management apps screen opened by `Settings.ACTION_REQUEST_MANAGE_MEDIA`; declaring it is not enough (https://developer.android.com/reference/android/provider/MediaStore, `canManageMedia`).
- **A doc quirk to test.** The permission reference says it needs READ_EXTERNAL_STORAGE or MANAGE_EXTERNAL_STORAGE to take effect, and the same reference says READ_EXTERNAL_STORAGE has no effect from API 33. The pages do not say what satisfies the requirement on Android 13+ (the media permissions?). UNVERIFIED. Test on a real Android 13+ phone that Trash works without a dialog after the user allows media management.

Text to keep ready (if a declaration form or a reviewer asks):

> <app name> is a gallery that moves photos to its Trash, restores them, moves them between folders and saves edits. On Android 12 and newer, without media management, the system shows a confirmation dialog for every one of these operations. Media management is optional: the app offers it once ("Skip the extra confirmations") and the user allows or declines it in Android's own settings. If declined, or on Android 11, the app uses the system dialogs for the same operations and everything still works. Deleted items always go to Trash first and stay 30 days. Permanent delete exists only on the Trash screen, after a confirmation (on by default). The app does not use the permission to read, upload or share anything.

## 5. Foreground service declaration (`dataSync`)

### What Play and Android say (read 25 Dec 2026)

- A declaration per type is required for apps that target Android 14 or higher. CONFIRMED (https://support.google.com/googleplay/android-developer/answer/13392821): "When your apps target Android 14 and above, you'll need to declare any foreground service types that you use." The app targets 36. It is declared on the Console App content page, one entry per type.
- The form asks four things per type. CONFIRMED (13392821): a description of the feature that uses it; the user impact if the system defers or interrupts the task; a link to a demo video; a use case chosen from a preset list. The page gives no enforcement date for this declaration, and does not say what happens if it is missing for a new app. UNVERIFIED.
- `dataSync` use cases on Play. CONFIRMED (13392821): "Network transfer: Backup and restore", "Network transfer: Upload or download", "Local processing: Import or export" (which "Includes migration of files from SD card"), and "Local processing: Other". The last one is described as "for specifically user-initiated work and not for regular system or server-initiated tasks", and its video "must show direct user initiated action, not automatic background tasks". The backup video "cannot show fully automatic or background backup or recovery".
- `mediaProcessing` is also a declarable type. CONFIRMED (13392821): use case "Performing time-consuming operations on media assets, like converting media to different formats", video "Show the user initiating the app converting or transcoding a video or audio file". No analysis or indexing use case is listed.
- Android's own definition of `dataSync`. CONFIRMED (https://developer.android.com/develop/background-work/services/fgs/service-types): it lists upload or download, backup and restore, import or export, fetch data, and "Local file processing".
- **The 6-hour limit.** CONFIRMED (https://developer.android.com/develop/background-work/services/fgs/timeout): for apps targeting Android 15+, `dataSync` and `mediaProcessing` run "for a total of 6 hours in a 24-hour period", counted per type. At the limit the system calls `Service.onTimeout()`, and the service has a few seconds to stop; if it does not, a `RemoteServiceException` follows. The timer resets when the user brings the app to the foreground. After the six hours are used, starting another gives `ForegroundServiceStartNotAllowedException` until the app is foregrounded. The page advises to start these services "as a result of direct user interaction".
- WorkManager. CONFIRMED (https://developer.android.com/develop/background-work/background-tasks/persistent/how-to/long-running): for apps that target Android 14+ "you must specify a foreground service type for all long-running workers", in the manifest (`SystemForegroundService` with `tools:node="merge"`) and when calling `setForeground()`. The app does this.
- **Which type for local analysis or conversion?** No page says. UNVERIFIED. `dataSync` lists "Local file processing" on Android's side and "Local processing: Other" on Play's side, only for user-initiated work. `mediaProcessing` fits conversion only.

### How the app uses it (code read 28 Dec 2026)

There are ten foreground uses. All of them run through WorkManager's one `SystemForegroundService`, declared in the manifest with `foregroundServiceType="dataSync|mediaProcessing"`. The five transfers (6 to 10) ask for the foreground with `dataSync`. The three scans and the two converters (1 to 5) work on photos on the phone itself and ask with `mediaProcessing` on Android 15 and newer (`ForegroundTypes.media()`; `dataSync` before that, where the type does not exist and there is no daily limit), so a scan never spends the six hours a day a backup or a restore may need (`ForegroundTypesTest` holds the list). The three scans (1 to 3) go in the foreground only for a run the user started with Scan now (or Resume); their automatic passes are plain background work with no notification. The other seven ask for the foreground on every run, including runs that start without a tap: an automatic model download, an automatic backup, and the runs WorkManager makes again after the phone or Android stopped one. Android 12 and newer usually refuses the foreground to a run that starts while the app is not on screen; each worker catches that (`goForeground()`) and goes on as plain background work, without the progress notification, except the restore (10): it pauses instead and waits for a tap on Continue, so it never runs as plain background work. A notification shows counts only, never a name or a photo, and only if the user allowed notifications (Android 13 and newer); without them the work runs the same.

| # | Feature | When it starts | Code | In the foreground | What the user sees |
|---|---|---|---|---|---|
| 1 | People: Scan now | A tap on Scan now in Utilities > People; later runs of the same work after a pause (heat, battery, time limit). Automatic passes (charging, idle) also run | `ml/ScanWorker.kt` | Only the Scan now work (`manual && goForeground()` in `ml/WorkerPass.kt`); never an automatic pass | A progress notification with Pause |
| 2 | Smart search: Scan now | A tap on Scan now or Resume in Settings > Smart search; later runs of that work. Automatic passes also run | `ml/smart/SmartScanWorker.kt` | Only the Scan now and Resume work (`manual && goForeground()`) | A progress notification with Pause |
| 3 | Live Text: Scan now | A tap on Scan now or Resume in Settings > Live Text; later runs of that work. Automatic passes (by default while charging) also run | `ml/ocr/LiveTextWorker.kt` (`LiveTextScanWorker`) | Only the Scan now and Resume work (`manual && goForeground()`) | A progress notification with Pause |
| 4 | Save space: JPG to HEIC | A tap on Convert (after its confirm) or Resume in Utilities > Cleanup > Save space. With "Only while charging" it waits for the charger; WorkManager runs it again after the system stopped it | `convert/ConvertWorker.kt` | Every run. One that waited for the charger, or a rerun, usually starts with the app off screen and runs as plain work | A progress notification with Pause, then one that says how it ended |
| 5 | Convert to HEIC or Compress of 3 or more chosen photos | A tap on the sheet's Convert or Compress button for a selection of 3 or more photos (`SingleEngine.WORKER_FROM`); one or two photos run without it | `convert/SingleWorker.kt` (`SingleRunWorker`) | Every run: it keeps the process going while `SingleEngine` works, so leaving the app does not end the run half way | A progress notification with Cancel |
| 6 | Model download | A tap on Download on a model's sheet or Download on Wi-Fi on the first-start step; with Allow model downloads on, without a sheet as soon as a feature asks for its model; then retries after a dropped connection, and a download that waited for Wi-Fi or for the app to be opened again | `ml/ModelDownloadWorker.kt` | Every run (`goForeground` at the start of `doWork`, no condition) | A progress notification with Pause (Cancel is in the app) |
| 7 | Backup | A tap on Back up now (Utilities > Back up photos, or Free up space) or Back up again (Free up space); for a drive, the automatic start "Back up when the drive is there" (off by default; it can be turned on once a drive is chosen and turned off at any time); for a bucket, "Back up automatically while charging on Wi-Fi" (on from setup, a switch turns it off: a run starts by itself while the phone is charging on an unmetered network and there are new photos) and, only after the user allowed it on its own sheet, "Back up new items on mobile data" (off by default: items added after that also go on mobile data, within a daily limit, never while roaming); and runs again by themselves: after the phone or Android stopped one, a bucket's own retries when it could not be reached (up to six in an hour), and a run queued again when "Only while charging" changes | `backup/BackupWorker.kt` | Every run (`goForeground` before the copying, no condition). An automatic start or a rerun usually starts with the app off screen and runs as plain work | A progress notification with Stop |
| 8 | Copy to phone | A tap on Copy to phone for files on a drive (Utilities > Drives and folders); WorkManager runs it again from its list after the system stopped it (Stop in the notification ends it for good) | `ui/drives/DriveCopyWorker.kt` | Every run | A progress notification with Stop |
| 9 | Free up space: Check | A tap on Check on Free up space (Utilities > Cleanup), and WorkManager's retries after the phone or Android paused or stopped it (heat, low battery, a backup running, the time limit). Nothing else starts a check | `freeup/FreeUpWorker.kt` (notifications 4126 for progress and 4127 for the end) | Every run, until it ends or the user stops it | A progress notification with Stop; the end only when no screen of the app shows |
| 10 | Restore from the cloud backup | A tap on Restore in the cloud library, or on Continue or Try again on the restore's card, with the app on screen. Nothing else starts it: when WorkManager runs it again by itself after a stop (Android's time limit, the network gone, the app closed), that run copies nothing, saves the restore as paused and cancels its own work | `backup/cloud/restore/RestoreWorker.kt` (notifications 4128 for progress and 4129 for the end) | Every run (`goForeground` before anything is read). A run Android refuses the foreground pauses at once: it never runs as plain work | A progress notification with Stop; the end only when no screen of the app shows |

If Android refuses the foreground start (the run began while the app was off screen, or the 6-hour budget is used), the worker catches it and carries on as plain background work without the notification, which the system may stop sooner (`goForeground()` in each of the first nine; the restore pauses instead). A test (`PrivacyClaimsTest`) fails when a worker that asks for the foreground is not named in this table.

### Flags for playtech (decide, do not guess)

1. **The scans and the converters now ask for `mediaProcessing`** on Android 15 and newer (31 Dec 2026, `ForegroundTypes`), with `FOREGROUND_SERVICE_MEDIA_PROCESSING` and a manifest type of `dataSync|mediaProcessing`. Conversion is on Play's own use-case list for that type. Whether Play accepts People, Smart search and Live Text scans under it is UNVERIFIED: decide before submitting, and if not, put those three back on `dataSync` in `ForegroundTypes` (one line). The declaration then needs two entries.
2. **The timeout is handled by WorkManager 2.11.2**, not by code of the app: its `SystemForegroundService.onTimeout(int, int)` stops every foreground worker of the type that timed out with the stop reason `STOP_REASON_FOREGROUND_SERVICE_TIMEOUT` (-128). VERIFIED by reading the classes of the 2.11.2 AAR (`javap`), not seen on a phone. The backup names it in its log (`why=time_limit systemStop=foreground_timeout`), tells the user once a day and goes on as plain work (docs/BACKUP_UNATTENDED.md). A first People or Smart search scan of a 60,000-photo library is estimated at 25 minutes to 2 hours in the docs, well inside 6 hours, but several scans in one day add up.
3. **People scanning, Smart search indexing and Live Text indexing also run unattended** (charging, idle) as ordinary background work. That is fine. Do not describe them as foreground services in the declaration.
4. **Uses 6 and 7 also start without a tap** (an automatic model download, an automatic backup to a drive or to a bucket, the reruns). Play's backup video "cannot show fully automatic or background backup" and "Local processing: Other" is "for specifically user-initiated work": film the taps, and say in the description that the other runs are the user's own setting or the same job going on.

### Text to paste, per entry

The form wants one entry for the type `dataSync`. Choose the use case "Local processing: Other" for 1 to 5 and 9, "Network transfer: Upload or download" for 6, "Network transfer: Backup and restore" for 7 (a bucket) with "Local processing: Import or export" for its drive backup, and "Local processing: Import or export" for 8 (it "Includes migration of files from SD card"). If the form allows only one use case per type, add the others in the description and give all videos in one link, in order.

**Description of the feature (use case 1: People, Scan now):**

> The user taps "Scan now" in People. The app then finds and groups faces in the user's photos on the phone, with a progress notification showing counts only. The user can pause it from the notification. Nothing is sent anywhere. Scanning that runs by itself (charging, idle) is ordinary background work, not a foreground service.

**User impact if deferred or interrupted:**

> The scan is resumable: progress is saved every 200 photos. If Android stops it, the user sees the scan paused and it carries on from the same place. Nothing is lost or corrupted, but the user would not see the progress they asked for and the scan would take longer to finish.

**Use case 2: Smart search, Scan now:**

> The user taps "Scan now" (or "Resume") in Smart search. The app looks at each photo on the phone and builds a search index, with a progress notification showing counts only and a Pause action. Resumable from a checkpoint. Nothing is sent anywhere. Indexing that runs by itself while the phone charges is ordinary background work, not a foreground service.

**Use case 3: Live Text, Scan now:**

> The user taps "Scan now" (or "Resume") in Settings > Live Text. The app reads the text in each photo on the phone and builds a search index, with a progress notification showing counts only and a Pause action. Resumable from a checkpoint. Nothing is sent anywhere. Indexing that runs by itself (by default while the phone charges) is ordinary background work, not a foreground service.

**Use case 4: JPG to HEIC conversion:**

> The user opens Cleanup > Save space: JPG to HEIC, checks the estimate and taps Convert. The app converts the JPEG files to smaller HEIC files on the phone, with a progress notification and a Pause action. With "Only while charging" the run waits for the charger. Each original is moved to Trash only after its converted copy is checked, and the user can Undo. If interrupted, the run stops between files, nothing half-written is kept, and it can be continued.

**Use case 5: Convert to HEIC or Compress of chosen photos:**

> The user selects photos, chooses "Convert to HEIC..." or "Compress..." and starts it on the sheet. For 3 or more photos the app keeps the run in the foreground with a progress notification and a Cancel action, so leaving the app does not end it half way; it makes the HEIC or the smaller copies on the phone, one photo at a time. Cancel stops it after the photo it is on. Nothing is sent anywhere.

**Use case 6: model download:**

> After the user taps Download on a sheet that names the files, their sizes and where they come from, or Download on Wi-Fi on the first-start screen that asks about all three together, or, if the user turned on Allow model downloads, as soon as a feature needs its files, the app downloads the AI model files that the feature needs (about 150 MB for Smart search, about 15 MB for Live Text, 4.6 MB for Cutout) on Wi-Fi unless the user allowed mobile data, with a progress notification and a Pause action (Cancel is in the app). The download resumes where it stopped, and each file is checked against a fixed size and SHA-256 before it is used. Only the file is requested; none of the user's data is sent.

**Use case 7: backup:**

> The user chooses where to back up in Utilities > Back up photos: a folder or drive picked in Android's folder picker, or a storage bucket of their own that they set up and allowed. A tap on "Back up now" copies new photos and videos there, with a progress notification showing counts only and a Stop action. A copy on a drive is read back and checked; a copy for a bucket is encrypted on the phone first and is sent on an unmetered network. The backup deletes nothing on the phone. A run also starts in these ways: "Back up again" on Free up space; for a drive, the user's own setting "Back up when the drive is there" (off by default; it starts a backup when the app opens and the drive answers); for a bucket, the setting "Back up automatically while charging on Wi-Fi" (on from setup, the user can turn it off: a backup starts by itself while the phone is charging on an unmetered network and there are new photos); the setting "Back up new items on mobile data" (off until the user allows it on its own sheet: items added after that are also sent over mobile data, within a daily limit the user chooses, never while roaming); and a run that the phone or Android stopped, or that could not reach the bucket, runs again by itself. Separately, Cleanup > Free up space can move photos that are backed up to the app's Trash, but only when the user starts it, only for photos whose copy on the drive was read back and matched, and only after a confirm that says so; Trash keeps them 30 days and they can be put back.

**Use case 8: Copy to phone:**

> The user opens a drive or card under Utilities > Drives and folders, picks photos and videos and taps "Copy to phone". The app copies them into Pictures on the phone (a video into Pictures or Movies) with a progress notification showing counts only and a Stop action. Nothing on the drive is changed. Stop ends the copy; if Android stops it instead, it runs again by itself from its list.

**Use case 9: Free up space, Check:**

> The user taps Check on Free up space (Utilities > Cleanup > Free up space). The app compares each backed-up photo with its copy on the backup drive, one by one, with a progress notification showing counts only and a Stop button. Only the user's tap starts a check. If the phone or Android pauses or stops it, it carries on by itself until it ends or the user stops it (a run that starts again while the app is off screen usually runs without the notification). It moves, deletes and sends nothing: moving photos to Trash is a separate step with its own confirm. Stopping keeps what was checked, and the next check goes on from there.

### Video scripts: see section 6 (videos B to F)

## 6. Demo videos: scripts the owner can record

How to record. Use a phone or the emulator with **test photos only**. Never use private photos. Android's built-in screen recorder or `adb shell screenrecord` both work. Keep each video between 60 and 90 seconds, in landscape or portrait, 1080p or less, with no music. Say what you do aloud or add short captions. Upload as an **unlisted YouTube video** (Play prefers a YouTube link; a cloud-storage link is accepted: CONFIRMED, 9214102) and paste the link into the form. Do not make the video public. Check that the link opens when logged out.

### Script A: Photo and video permissions (about 75 s)

1. 0:00 Start with the app freshly installed, no permission granted. Show the home screen, tap the app icon.
2. 0:05 The welcome screen appears. Read the headline: "Your photos stay with you". Scroll the three facts (nothing sent, Trash first, yours to shape).
3. 0:15 Tap "Allow access to photos". The Android dialog appears. On Android 14+ show both choices: allow all, and select photos. Choose all.
4. 0:25 The timeline fills. Scroll fast with the fast scroller to show the whole library by date. Pinch to change tile size.
5. 0:35 Tap the album button on Photos: show Albums and Collections (Favourites, Videos, Screenshots), and Trash. Open an album.
6. 0:45 Open Search, type a word that matches a file or tag. Show results.
7. 0:50 Open a photo, swipe up for details (date, camera, folder). Edit it: crop, then Save as copy.
8. 1:05 Open Cleanup: show Duplicates and Large files lists, over the whole library.
9. 1:15 Say: "The photo picker cannot give a gallery its timeline, albums, Trash and library-wide tools, so this app needs broad access." End.

Extra take for Android 14+: grant only a few photos and show the "Showing N selected photos" banner with Select more and Allow all (10 s).

### Script B: Media management (`MANAGE_MEDIA`) (about 70 s)

1. 0:00 Open the app with media management off. Select three photos and tap the bin (Move to Trash). Android's confirmation dialog appears. Say: "Without media management Android asks every time." Tap Allow.
2. 0:15 Go to Settings > Privacy (or the first-run sheet). Show the row "Media management".
3. 0:20 Tap Allow on the sheet "Skip the extra confirmations". Android opens the Media management apps screen. Turn the switch on for the app. Press back.
4. 0:35 Select three photos again. Tap Move to Trash. No dialog; they move. Show Trash: items there with the 30-day note.
5. 0:50 Restore one photo. Show it back in the timeline.
6. 1:00 Show that permanent delete is only in Trash and asks for a confirmation. Say: "Deleted items always go to Trash first." End.

### Script C: Foreground service, People Scan now (about 70 s)

1. 0:00 Open Utilities > People. Show it is off. Turn it on: read the consent text (on the phone, encrypted, nothing sent).
2. 0:15 Tap "Scan now". On Android 13+ the notification permission dialog appears: allow it.
3. 0:25 The notification shows progress, counts only. Pull down the shade and show it. Show the stop action.
4. 0:40 Return to the app: the progress bar and people groups appear as the scan runs.
5. 0:55 Stop the scan from the notification. Show it says paused and resumes from the same count when tapped again.
6. 1:05 Say: "This runs only because the user tapped Scan now." End.

### Script D: Foreground service, Smart search Scan now and model download (about 85 s)

1. 0:00 Open Settings > Smart search, off (record this on a fresh install where the first-start question was answered Not now: Download on Wi-Fi there turns Smart search on and starts the downloads). Turn it on. A sheet names the model files, their sizes (about 150 MB), where they come from (huggingface.co) and what is sent (nothing of the user's).
2. 0:20 Tap Download. Show the notification with progress and the Pause and Cancel actions. Pull down the shade.
3. 0:35 Tap Pause, then resume. Say: "The download resumes where it stopped."
4. 0:45 (Live Text and Cutout use the same sheet, the same notification and the same Pause and Cancel, with smaller sizes. Mention it in one sentence; do not film them separately.) When it finishes, tap "Scan now" for the index. Show the notification with the progress count.
5. 1:00 Open Search, type "bike" or another word, show results.
6. 1:15 Say: "Both started by a button the user pressed." End.

### Script E: Foreground service, JPG to HEIC (about 70 s)

1. 0:00 Open Utilities > Cleanup > Save space (JPG to HEIC).
2. 0:10 Show the estimate screen: count, space saved, the reasons some photos are skipped.
3. 0:20 Tap Convert. Allow notifications if asked. Pull down the shade: the progress notification.
4. 0:35 Return to the app: progress, then the result summary. Open Trash and show the originals there with Undo.
5. 0:55 Tap Undo on one: the original is back. Say: "The user starts it and can undo it." End.

### Script F: Foreground service, Back up now (about 70 s)

1. 0:00 Open Utilities > Back up photos. Show the folders chosen and "Choose destination".
2. 0:10 Tap the destination row: Android's folder picker opens. Pick a folder on the phone or a card.
3. 0:25 Tap "Back up now". Show the notification and the progress.
4. 0:45 Show the result: "N photos copied". Open the destination in a file manager and show the files.
5. 1:00 Say: "The user starts it with this button. Two settings start it without a tap: for a drive, 'Back up when the drive is there', off by default; for a bucket, 'Back up automatically while charging on Wi-Fi', on from setup and shown here, which the user can turn off. The backup never deletes anything on the phone. Free up space is a separate screen the user must open, and it moves photos to Trash, never deletes them." End.

### Script G: Biometric for the Vault (only if a reviewer asks; about 45 s)

1. 0:00 Utilities > Vault > set up. Show the PIN step and the recovery code screen.
2. 0:20 Choose "Use fingerprint or face". The Android prompt appears. Authenticate.
3. 0:35 Lock and reopen the Vault with the fingerprint. Say: "The app never sees the fingerprint. Android says yes or no." End.
Note: Vault screenshots come out black by design; a screen recording may too. If it does, narrate over the app list or use screenshots of the setup screens before the Vault opens.

## 7. Things to check before submitting the build (for playtech and the owner)

| Check | Why |
|---|---|
| The release manifest contains exactly the permissions in section 1 (run `./gradlew :app:checkReleaseMergedManifest`) | A stray permission triggers a declaration |
| `FOREGROUND_SERVICE_MEDIA_PROCESSING` is added only if the conversion uses that type | Matches the declaration |
| A privacy policy link or text is inside the app. CONFIRMED (https://support.google.com/googleplay/android-developer/answer/10144311, read 25 Dec 2026): "a privacy policy link or text within the app itself" and "Make your privacy policy accessible from within the app." The app has no link to a web page by design, and a build test forbids web addresses outside the catalogue | **Finding.** Show the policy text inside Settings > Privacy (a raw resource, no network), or add an exception to the build test for one link opened in the browser. Needs a decision before submission |
| The notification channels are named in plain words | Reviewers read them |
| The app starts and shows a designed empty state when the device has no photos | The pre-launch robo test runs on devices with few or no photos |
