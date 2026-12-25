# Review, 25 Dec 2026 (main at 147ff7b)

Read-only review of code and UX against `docs/PLAN.md`, `tmp/design/DESIGN.md` and the non-negotiables.

*Note, 25 Dec 2026, after this review: the owner allowed INTERNET and ACCESS_NETWORK_STATE for model downloads only (docs/models.md, section 10). The manifest line below describes main at 147ff7b.*

**What was checked and how**
- Every finding below was read in the code at 147ff7b. Items marked UNVERIFIED rest on a trigger that was not reproduced.
- Unit tests: 988 pass, 0 fail, 0 skipped (run in a throwaway worktree, now removed).
- Release merged manifest: no INTERNET, no ACCESS_NETWORK_STATE, no RECEIVE_BOOT_COMPLETED. No network API is referenced anywhere in `app/src/main`.
- Not done: no emulator screenshots (the emulator is shared and a font-scale change is global), so 150% font clipping, contrast and TalkBack order are judged from code only.

Paths: `…/` = `app/src/main/kotlin/com/markfoundry/gallery/`.

## P0 (security, data loss, crash)

**1. A cancelled or slow system picker leaves the Vault's "lock right away" off for the rest of the process.**
- Where: `…/vault/AutoLock.kt:23-46`, `…/ui/vault/VaultExport.kt:139-141,150-151,165,252`, `…/ui/vault/RecoveryCodePage.kt:98-99,160`.
- `holdAutoLock()` is released only inside the picker's result callback. `onForeground()` and `lock()` never reset `holds`.
- Scenario: Export, "Choose where to save", stay in the picker over 2 minutes (or leave it). The timer locks the Vault, the export page leaves composition, its launcher is unregistered and the callback never runs. `holds` stays at 1. From then on every time the app is left the Vault stays open 120 s instead of locking at once, until the process dies.
- Fix: reset `holds` in `lock()` and on foreground, or make a hold a token with its own deadline. Add a test: hold, background past the grace, foreground, background again, expect wait 0.

**2. Vault grid crashes when a second task starts while one runs.**
- Where: `…/vault/VaultController.kt:163-166` (`check(!isBusy)`), callers with no busy check at `…/ui/vault/VaultHome.kt:195,202-203,446-452`.
- Scenario: select a large video, "Move out"; while the progress line runs select another item and tap "Move out" or "Export a copy", or tap "Finish adding" on the pending banner. `IllegalStateException` on the main thread. No data is lost (copies are verified first) but the app dies inside the Vault.
- Same family: `Vault.exportTo` and `importFile` call `requireOpen()` outside their `try` (`…/vault/Vault.kt:396,432`), so a lock that lands between the busy check and the task start throws in an unhandled coroutine.
- Fix: return a "busy" result instead of `check`, guard the three callers, move `requireOpen()` inside the `try`.

**3. An empty library read deletes all People data, names included.** Trigger UNVERIFIED.
- Where: `…/data/MediaSource.kt:33` (a null cursor returns an empty list), `…/ml/ScanPlanner.kt:66`, `…/ml/PeopleEngine.kt:80-93`.
- Scenario: MediaProvider is restarting or the volume is not mounted, `query` returns null, the planner sees zero eligible photos under full access and forgets every stored photo: faces, names, merges, cannot-links. No undo.
- Fix: treat a null cursor as an error (no view), and refuse to forget when the view is empty or would drop most markers in one pass. The same empty list also blanks the grid and prunes Cleanup hashes.

## P1 (wrong behaviour, big UX, a11y or perf gaps)

**4. Wrong-PIN lockout is bypassed by moving the phone's clock forward.**
- `…/vault/Throttle.kt:34-44` measures the wait with the wall clock. Only a backward move is handled.
- Someone holding the unlocked phone sets the date ahead in system settings and gets the next try at once, every time. With "Erase after wrong PINs" off there is no limit.
- Fix: count the wait with `elapsedRealtime` plus the boot count; treat a reboot as "wait restarts".

**5. "Remove location when sharing" strips only JPEG, and says otherwise.**
- `…/actions/MediaActions.kt:83`; copy at `…/settings/SettingsRegistry.kt:499-500` ("Shared copies leave out where the photo was taken").
- HEIC, PNG, WebP and every video go out as the original URI with no notice. The toast counts only stripped items. XMP GPS in a JPEG is not removed (`:145-153`).
- What the system redacts for the receiving app was not tested, so the real exposure is UNVERIFIED. The claim is still wrong.
- Fix: strip the other still formats, warn for video, say "Location kept on N items".

**6. Share and trash run on the UI thread, unbounded.**
- `…/actions/MediaActions.kt:78-102,116-123,132-142`. Share copies every selected JPEG into `cache/share` and rewrites its EXIF in the click handler. Trash with media management is one binder call per item on main.
- Scenario: select a few hundred photos, Share: multi-second freeze, ANR on a large selection. Copies are cleaned only on the next share after 24 h.
- Fix: suspend on IO, chunk, show the design 5.6 progress with Cancel over 50 items.

**7. Viewer "Rotate" rewrites the original JPEG in place, outside `MediaActions`.**
- `…/ui/viewer/ViewerWrites.kt:58-64,99-105`. `ExifInterface.saveAttributes()` on an `rw` descriptor rewrites the file; a kill or full disk mid-write can damage the only copy (not reproduced).
- Design 5.7 allows a lossless rotate, but PLAN principle 2 ("originals are never overwritten") and design question 7 (never write EXIF to the original) say the opposite. `moveTo` and `copyTo` (`:66-80`) bypass `MediaActions` too.
- Needs an owner decision. Recommended: keep rotation in the app's own data or save a copy, and move these writes into `MediaActions`.

**8. System back during "Saving..." silently cancels the edit.**
- `…/ui/editor/EditorScreen.kt:232` (`BackHandler(enabled = !saving)`), `…/ui/editor/EditorSession.kt:142`.
- Back falls through to the NavHost, the session is cleared, `viewModelScope` cancels the save. No copy, no message.
- Fix: keep the handler on and ignore back while saving, or save in an app-scoped job.

**9. Out-of-memory in the editor is not caught.**
- `…/ui/editor/EditorSession.kt:123,145` catch `Exception` and `SaveFailedException` only; HEIC, AVIF and GIF are decoded whole (`…/edit/EditSource.kt:112`, `…/edit/Saver.kt:116`). Whether a 50 MP HEIC actually exhausts memory on the S24 is UNVERIFIED.
- Fix: catch `OutOfMemoryError` and fail the save; refuse above a pixel budget with a clear message.

**10. No library index: every MediaStore change reloads and regroups everything.**
- `…/data/LibraryViewModel.kt:74-101` re-queries live and trashed lists on each observer tick. On main after each reload: `Albums.from` (`:41-43`), filter and sort (`…/ui/library/PhotosTab.kt:119-122`), grouping and `GridGeometry.build` (`…/ui/components/MediaGrid.kt:174-250`).
- At 50k items that is a hitch whenever the camera or a chat app saves a file, and cold start depends on a full query. PLAN sections 2 and 4 specify a SQLite index with generation sync; none exists.

**11. People copy overclaims "encrypted".**
- Copy: `…/ui/people/ConsentScreen.kt:74`, `…/ui/people/PeopleSettings.kt:139`, `…/ui/settings/PrivacyPage.kt:215`.
- `…/ml/FaceStore.kt:58-61` seals embeddings and names only. Photo ids, face boxes, person ids and cannot-links are plain SQLite (`…/ml/SqliteFaceTables.kt:175-187`). The key needs no user authentication.
- Fix: say "face vectors and names are encrypted", or encrypt the database.

**12. People has never run on a real photo.**
- `…/ml/Models.kt:14-15` hash pins are null, models are not bundled, thresholds in `…/ml/Clusterer.kt:12-33` are documented guesses (`docs/models.md`). `OrtTensorRunner`, `SqliteFaceTables` and `KeystoreKeyWrapper` have no test. A wrong merge of two people is a privacy-visible failure.

**13. A stale duplicate set can trash a changed file.**
- `…/data/CleanupScanner.kt:114-133` (`live()`) swaps in the current item by id without comparing size or modified time to what was hashed. A copy edited elsewhere stays pre-selected as "byte-identical". Recoverable from Trash, but the claim is false.
- Fix: drop members whose size or modified time changed.

**14. Risky write paths have no tests.**
- No `androidTest`, no Robolectric. Untested: `MediaActions`, `ViewerWrites`, `Saver` (original unchanged, pending row removed), `MediaSource`, `MediaStoreTrasher`, `MediaStoreWriter`, Keystore keys.
- `ReleaseHygieneTest` and `PrivacyReportTest` parse the source manifest, not the merged one their names claim. Add a Gradle check on the merged manifest.

## P2 (polish)

- **Damaged `keys.json` is a crash loop.** `…/vault/KeyHierarchy.kt:74` throws from the `Vault` constructor (`…/vault/Vault.kt:149,505-510`) and from every unlock. Show "Vault damaged, import your export file".
- **Crafted export file can exhaust memory.** `…/vault/ExportFile.kt:289` takes Argon2 memory from the header with no upper bound; an `Error` is not caught by `Vault.importFile`.
- **Recovery code on the clipboard is never cleared.** `…/ui/vault/VaultUi.kt:226-230` sets the sensitive flag only; keyboard clipboard history can keep it.
- **Long imports and exports stop when the screen sleeps.** Default lock is "right away" and no vault task keeps the screen on. Resumable, but a 5 GB video may never finish in one go.
- **Plain leftovers after "Move to Vault":** `cache/share` copies (24 h), Motion Photo clips in the cache (`…/ui/viewer/MotionPhoto.kt:212-216`), `places/locations.bin` rows and face rows until the next reconcile. The done screen is honest about Trash; these are not mentioned or purged.
- **"Remove from library" deletes for good without a confirm** after one `FileNotFoundException` probe (`…/ui/viewer/ZoomableImage.kt:315-318`, `…/ui/viewer/ViewerScreen.kt:532`).
- **Settings durability.** `…/settings/SettingsStore.kt:19,31-33`: a corrupt file silently becomes defaults; no fsync before rename; a newer-schema file is downgraded on first write (`…/settings/AppSettings.kt:212-213`). Same pattern in `…/data/OrganizeStores.kt:21-38`, which holds hidden albums.
- **Dead settings travel in the backup.** `peopleEnabled`, `vaultLockAfterSec`, `vaultBiometric`, `trashRetentionDays` are read by nothing; the restore preview can show a Vault lock change that changes nothing.
- **Trash retention is hard-coded** (`…/domain/Trash.kt:17`); PLAN promises own 30-day retention.
- **Edit is offered on videos** (`…/ui/viewer/ViewerScreen.kt:692`); the editor is photo-only. Result on screen UNVERIFIED.
- **Thumbnail loads cannot be cancelled** (`…/ui/thumbs/MediaThumb.kt:30`, null signal).
- **Consistency.** Dead `SelectionBar`/`SelectionActions` (`…/ui/components/SelectionBar.kt:81-196`), two selection top bars with different actions, a second full viewer in `…/ui/vault/VaultViewer.kt` (640 lines), three stub routes nobody opens (`…/ui/AppRoot.kt:184-188`), "Move to Vault, Not available yet" (`…/ui/albums/AlbumOptionsSheet.kt:131`), "Coming soon" (`SelectionBar.kt:346`), "favourites" vs "Favorites" (`ViewerScreen.kt:688`). `DpLiteralLintTest` skips `ui/viewer` and `ui/components`; raw colours are densest in `VaultViewer.kt`, `ComparePager.kt`, `ViewerChrome.kt`.
- **Accessibility.** Markup colour dots 40 dp (`…/ui/editor/MarkupTool.kt:547`); "Add name" about 28 dp (`…/ui/people/PeopleGrid.kt:349`); person name target under 48 dp with no role (`…/ui/people/PersonScreen.kt:327`); app text scale multiplies the system scale with no cap, up to 3.0 (`…/ui/theme/Theme.kt:92-96`).
- **Cleanup.** The headline total counts every screenshot, large video and blurry photo (`…/ui/cleanup/OverviewScreen.kt:207`), not the default selection the design asks for; "byte-identical" is not true without ACCESS_MEDIA_LOCATION (`…/data/HashIndex.kt:152-162`); blur thresholds are uncalibrated (`…/domain/BlurScore.kt:17-21`).
- **People.** Consent copy says "when charging" but the worker also needs idle (`…/ml/ScanStatus.kt:29`); partial access never forgets a deleted photo; `PeopleController.kt:207` launches with no error handler; foreground service type `dataSync` is a Play declaration risk.
- **Privacy page** omits `places/locations.bin`, the hash index, `search_prefs.json` and `memories.json` from "read on device"; About shows licence names without the licence text.
- **Tests.** `JpegEncoderTest.encodesTwelveMegapixelsQuickly` is a timing test; `JsonFileStateTest` polls with `Thread.sleep`.

## What is good

- Vault engine: Tink streaming AEAD with per-item associated data, PIN wrap bound to a Keystore key, 128-bit recovery code with checksum, atomic fsynced writes, journaled import that trashes only after decrypt-and-hash plus a recheck of the original, export verified by read-back. Well tested, including fault injection.
- No plaintext vault bytes on disk: images decode from memory, video streams through a decrypting data source, the image cache is purged on lock, FLAG_SECURE is reference-counted.
- Vault copy is honest: no PIN for export files, originals "in Trash for 30 days", uninstall warning.
- Backup rules exclude every domain for cloud and device transfer; the FileProvider exposes only `cache/share`.
- People consent gate is real and delete-all is ordered and crash-safe; nothing is created while People is off.
- Editor save path never opens the original for writing; pending rows are removed on failure. Cleanup keeper protection is layered.
- TalkBack has real alternatives for pinch, drag-select, the scroller, crop and markup.
- Only one tile registers `sharedBounds`; search runs off main.

## Design and plan items NOT built

- **Index (PLAN 2, 4; design 5.4):** SQLite index, generation sync, cached rows at launch, "Reading x of n", "Rebuild library index" (5.44). EXIF `DateTimeOriginal` step in `DateResolver`.
- **Albums (5.6, 5.7, 5.10, 5.18):** virtual albums and "Add to album" (disabled in four places), smart albums, album-level Move to Vault.
- **Selection (5.6):** "Move to folder", "Copy to folder", "Edit date and time", progress with Cancel over 50 items.
- **Viewer (5.7, 5.8, 5.10):** HDR, Burst and Edited chips; video trim; date and location edit with "Saved in Photos only"; albums chips; edit history row; People chips are display-only.
- **Editor (5.11 to 5.13):** Ultra HDR gain map kept on crop or rotate; "Open original" snackbar action; GPU preview.
- **Vault (5.31):** share from the Vault (design defers it); routes `vault/import`, `vault/export`, `onboarding` are stubs.
- **Cleanup (5.34):** background analysis; default-selection total.
- **Memories (5.37):** bundled city table (trips are named by folder), "Add all to album", video locations.
- **People (5.24 to 5.26):** unreachable in a release build until models are bundled; 500-face calibration.
- **Settings (5.38, PLAN P1):** "Source code and licence", "Report a problem", per-folder looks, gesture map, own trash retention.
- **Adaptive (4.5):** two-pane Library, Search, Settings and the viewer side panel (owner deferred).
- **Quality bars (PLAN 8):** no macrobenchmark, no instrumented tests.
