# Gallery: plan

Working name: the app is called **Photos** for now (decided 24 Dec 2026, final store name later). The repo and package stay `gallery` / `com.markfoundry.gallery` until the real name is chosen. Written 24 Dec 2026 from eight research passes (Google Photos, phone-maker galleries, Apple Photos and others, FOSS galleries, Android media internals, face recognition and on-device ML, customization, private vault). Sources are listed at the end.

## 1. What it is

A fast, private, offline gallery for Android. It takes the best of Google Photos, Samsung Gallery, Apple Photos and the FOSS galleries, with no account, no ads and no analytics. Its only network use is downloading model files the user chose (section 10, 25 Dec 2026).

Principles
1. **Private by construction.** The only connection is a model download the user chose, through one gateway (`net/`), after consent; it never sends photos, data or an identifier (owner decision 25 Dec 2026, section 10). Everything else runs on the device.
2. **Never lose a photo.** An original is changed only when the user picks Replace original or Write to the file, and then only after an exact backup, a verified write and with Undo for an hour; deletes go to trash first, edits save a copy unless told otherwise, the vault has an export.
3. **Fast first.** Grid at 60 fps on 50k items; open a photo in one frame.
4. **Yours to shape.** Every visual and behavioural choice is a setting, with presets ("looks").
5. **Honest claims.** No "military-grade", no "screenshot-proof". Say what is true and checkable.

Test library: the owner's S24, 15,312 items (78.5 GB), 6,306 with no date taken. Dates must fall back sensibly.

## 2. Decisions

| Topic | Decision | Why |
|---|---|---|
| Language, UI | Kotlin, Jetpack Compose (Material 3) | Theming tokens, per-folder looks and fast iteration; LazyVerticalGrid is fine at 50k if keyed (benchmark on device) |
| minSdk, target | 30, 36 | Family rule; gives trash/delete/write requests, generation numbers, loadThumbnail |
| Index | Own SQLite (SQLiteOpenHelper, no Room/KSP) of light rows, synced with `MediaStore.getVersion/getGeneration` plus ContentObserver | Fast incremental sync, no codegen risk with AGP 9 |
| Thumbnails | `ContentResolver.loadThumbnail` behind a Coil 3 fetcher, own disk cache | System cache is fast; Immich lacks a cache and suffers |
| Video | Media3 ExoPlayer | Standard; Motion Photo via XMP |
| Metadata | androidx ExifInterface (JPEG/PNG/WebP write; HEIC/AVIF read-only) | Platform limits, see Risks |
| Settings | One typed settings object, JSON file, `schemaVersion` + migrations, sparse presets | Research: Niagara/Immich pitfalls |
| Vault | Tink streaming AEAD (AES-256-GCM-HKDF-1MB), Keystore-wrapped keys, app PIN (Argon2id) + biometric + recovery code | `security-crypto` is deprecated |
| Dependencies | Only Apache/MIT/BSD libraries; no GPL/AGPL code copied (ideas only) | PolyForm Strict repo, Play distribution |
| Deletes | Ask for `MANAGE_MEDIA` (special access, API 31+) at first run so trash, move and edit do not prompt every time. Declined or Android 11: fall back to `createTrashRequest` / `createWriteRequest` dialogs. Delete means move to trash (30-day own retention); permanent delete only from the trash screen, with a confirm | Owner decision 24 Dec. Silent power needs a safety net: trash first, never delete first |
| Backup client | Standalone first. A backup client for the Vault app comes later as a separate build flavor, because it needs a general network client, and the standalone app's only connection is model downloads (section 10) | Owner decision 24 Dec: works standalone and as the Vault client. See section 10 |

## 3. Features, in tiers

**P0 (v0.1: usable daily)**
- Timeline grid by day/month/year headers, pinch through 5 zoom levels (Years, Months, All, 5-across, 3-across), fast scrubber, drag-select, "hide screenshots" toggle.
- Viewer: swipe, pinch zoom, double-tap, video, info panel (EXIF, path, size), edit date/location, swipe-down to close.
- Albums = device folders, with pinned and hidden folders; favourites; trash with restore and 30-day own retention.
- Share and copy/move; strip location on share (default on).
- Permission flow: full library or partial ("select more"), GPS only with ACCESS_MEDIA_LOCATION.
- Search by filename, date, type, folder, place.
- Theme: system/light/dark/AMOLED, accents, dynamic colour on 31+.

**P1 (v0.2 to v0.4)**
- Virtual albums (one photo, many albums, nothing copied), smart albums (saved filters), pinned Collections shortcuts, Recent Days, ratings and Pick/Reject, swipe-cull triage.
- Editor: crop/rotate/straighten, auto, light and colour, Looks with intensity, sharpen/vignette/markup; non-destructive stack with Revert; Save asks Save as copy (first) or Replace original, keeps EXIF. View on the saved message opens the copy in a viewer of its own, which takes the viewer's one session: Back from it goes to the grid, not to the photo that was edited (`ViewerOwner`; a stack of sessions is U07's separate piece of work).
- Private vault (see section 5), uninstall warning, encrypted export.
- Duplicates and similar (hash + dHash/pHash), blur and screenshot/receipt classification, storage cleanup.
- Customization: 30 settings, Simple/Advanced, Looks presets (Classic, Compact, Minimal, Dot), per-folder looks, gesture map, settings backup/restore.
- Motion Photo playback, Ultra HDR display (API 34+), animated GIF/WebP, HEIC/AVIF display.
- Offline places (GeoNames cities, CC BY 4.0), Trips and "On this day".

**People is in v1 (owner decision 24 Dec).** It ships before the Play release (M8), opt-in and local, see section 6.

**P2 (v0.5 and after)**
- OCR text search (ML Kit bundled or PaddleOCR), labels.
- Hand-over mode, lock-screen shuffle, widgets, slideshow, shortcuts and alternate icons.
- Memories as slideshows from date and place.

**Later or never**
- Later: object eraser (large inpainting model), semantic "dog on beach" search (only if a licence-clean, small model is verified), RAW develop, depth/portrait edits, JPEG XL, offline map.
- Never: cloud, accounts, ads, analytics, shared albums (use the system share sheet), face-based age/gender/emotion.

**Merge albums (owner request 29 Dec 2026).** Album options > "Merge into another album", after Move to Vault, shown only when an album of the same kind exists (`MergeTargets`, `VirtualAlbums.merge`, `AlbumHub.confirmMerge`).
- Kinds never mix. An album of your own merges only into another of yours. A device folder merges only from and into folders a move can go to, one rule for both sides (`MergeTargets.mergeable`): never Download, Documents, the top of storage or anything under Android/ (other apps' folders, such as WhatsApp's), and only where Android takes every type (photos only in DCIM and Pictures, videos also in Movies). A source must be a folder its own files could be moved back into, so Music/, an old WhatsApp/ or Telegram/ at the top of storage and Movies/ holding a photo are never emptied (owner decisions 29 Dec 2026, reviews 1 and 2, P1). A target must also take every type in the source. Hidden albums are offered too. Built-in collections (Favourites, Videos, Screenshots, Recently added, Trash, Memories) and the Vault are not albums, so they are never a source or a target.
- Own into own: every member of the source joins the target once, a photo in both keeping the earlier time it was added, in the order they were added; members in Trash or missing come along, so a photo restored later shows in the target (owner decision 29 Dec 2026). The source goes with its pin, row card, hiding and look; the target keeps its name, cover, look, pin and hiding. Photos never move. Undo (snackbar) puts both albums back exactly; a change made to the target since survives it, and its used time and order come back too. A photo converted to HEIC while the Undo is up comes back as the HEIC (the album id journal, `AlbumIdJournal`, applied run by run, so a conversion rolled back meanwhile cancels out); the same holds for the Undo of Delete album. The journal forgets runs after 10 minutes; an Undo that needed a forgotten one changes nothing and says "That was too long ago to undo. Nothing changed."
- Folder into folder: the source folder's files move into the target by the same path as Move to folder: one system request for all (groups of 500 only when one request cannot be made; owner decision 29 Dec 2026, no merge-only splitting), then file by file with progress and Cancel, the same words, and MediaStore's own handling of a name already taken. A move has no Undo, and the confirm says so. A declined system dialog says "Nothing moved". Files of the source folder in Trash stay behind and are counted. The emptied folder leaves the Library as any empty folder does. While a backup runs, a folder merge is refused ("A backup is running. Try again when it has finished.") and nothing changes. Otherwise the merge holds the backup's run lock (`BackupRunning`) for the whole move, the system dialog and the return from it included, so a backup asked for meanwhile (Back up now, or the automatic one when the app comes back to the front) ends at once and a later one takes the files from their new folder.
- The confirm counts photos and videos ("Merge 24 photos and 3 videos from Goa into Trips?") as they are at the confirm. For albums of your own it counts only the photos new to the target, and each member is counted once: held by the target already, in Trash, or not on this phone now (a memory card that is out) each get a line, and "already has every photo" is said only when nothing else comes along. Then it says what happens in one line, and gives a line each to photos of a hidden album that will show in a visible one, a hidden target, photos of a blurred folder that will not be blurred, and files left in Trash. For a folder merge the second line says what the backup does, matched against the folders it takes as its own plan matches them: "stores the moved files again" only when both folders are taken by a backup that files by folder (the cloud, or a drive "Like on this phone"); "B is not in your backup, so the moved files stop being backed up" when only the source is; nothing when neither is, only the target is (the files are backed up as any new ones are), or both are on a drive "By date" (it finds the same bytes and stores nothing new). Copies already in the cloud stay unblurred when a plain folder goes into a blurred one: said only when the source is backed up to the cloud. Hidden albums have no options sheet today, so a hidden source cannot be picked yet; its line is in place for when one can.
- An album gone between the picker and the confirm: nothing changes, and a snackbar names it (the target first). A picker left with nothing to merge into says so.

**Gestures batch (owner UX audit 29 Dec 2026).** Taps and long presses that used to do nothing now do the obvious thing; every new target has a role and a label.
- Viewer details: the date and time lines open "Change date and time" (U01); a tap on a row copies it when the row has no action of its own (a long press on such a row is the same copy and is announced once), and a long press still copies where a tap does something else, such as Show in folder (U03, `rowTap`). Every copy is marked sensitive (`detailsClip`), so Android 13 and later and keyboards that honour the flag do not show a place or a path in their previews (the clipboard still holds the text); Copied is said by the app only below Android 13 and never queued behind another message. A tap on the viewer's title opens Details, never on a Trash item (U02). `DetailsGates` holds the Trash and offered rules for U01, U02 and U07.
- Album page: the title block opens the album or folder details while the subtitle is still showing (U05). Stats: the Size row opens Large files (U06, `Route.cleanup`); a library with no file over the large limits opens an empty list, which says so.
- Collections row (on the Photos tab since section 11): a long press on a card opens the full album options; the pop-up with one entry is gone (U04). Unpinning from that sheet has no Undo, which the old pop-up had: the owner's call (not changed here). Long presses on a Collections card and on a recent search chip buzz through the Haptics setting (U11); the built-in long press tick is off at those sites and at the album tile, so there is one buzz.
- Details: a person chip opens that person's photos, read as the name (or "Unnamed person") then "Open photos", with a 48 dp target. Only when People is on, never on Trash items. Back from the person's page brings Details back at the height it had; an id that is gone closes the page and says "This person is no longer in People" on the screen Back lands on. A photo opened on the person's page takes the viewer's one session: Back from it returns to the person's page, and Back from there to the grid, not to the first photo, whichever way the photo is left (the arrow, a drag down or a system Back; `ViewerOwner`). A stack of sessions is a separate piece of work (U07).
- Details (awaiting the owner's yes, droppable): a tag chip opens that tag's photos (route `tag/{id}`), the x on it removes the tag with a snackbar and Undo, each with its own label; Trash items keep the old chip. Back from the tag's page brings Details back at the height it had, as for a person (U08, `removeWithUndo`).

**Gestures (owner requests 29 Dec 2026).**
- A long press on an album opens its options half way up (shorter content opens at its own height); a drag up or a scroll of the rows takes it to full height, a drag down, the scrim or Back (from any height, in one press) closes it. With TalkBack or another touch-exploration service on it opens at full height so every row is reachable (`optionsSheetStops`).
- A tap on the location row of a photo's details opens the Map on that place (route `map/at/{lat}/{lon}`, no network, no tiles), its dot ringed, with Back returning to the photo; once a photo is opened from the Map, Back from it returns to the Map and Back from the Map to the grid, as on a person's page. A long press still copies. Hidden albums and blurred folders are left off the map, so for those the row says so in a snackbar instead (`MapFocus.offer`); in Trash the row only copies.

## 4. Architecture

```
app/
  data/      MediaIndex (SQLite), MediaStoreSync, DateResolver, Hashing, TrashStore
  domain/    Grouping (day/month/year), Filters, SmartAlbums, Search
  ui/        theme/ (LookTokens), library/, viewer/, albums/, search/, settings/
  edit/      EditStack, Renderer (GPU), Saver (EXIF carry-over)
  vault/     VaultStore, Crypto (Tink), KeyHierarchy, VaultViewer
  ml/        (later) Faces, Embeddings, Ocr (behind interfaces)
  settings/  AppSettings, Presets, migrations
```

Rules
- UI reads light rows (id, dateTaken, mime, size, flags) from the index; originals load only in the viewer.
- DateResolver order: `DATE_TAKEN`, EXIF `DateTimeOriginal` + offset, date in filename, `DATE_MODIFIED`. Store wall-clock time and offset separately. Units differ (ms vs s).
- Never trust the `DATA` column; use URIs. `setRequireOriginal` only with ACCESS_MEDIA_LOCATION.
- Screens use design tokens only (no hard-coded dp or colours), so a reskin is a new token set.
- ML lives behind interfaces so People/OCR can be dropped without touching the rest.

## 5. Private vault (v1 cut)

- Encrypted vault only. No "hidden but plain" mode.
- Files in `noBackupFilesDir/vault/<uuid>.bin`; names, albums and EXIF in an encrypted index. Per-file streaming AEAD with the UUID as associated data.
- One random data keyset wrapped three ways: biometric (Keystore, `BIOMETRIC_STRONG`), app PIN (Argon2id), recovery code (about 128 bits). No fallback to the phone's own PIN.
- Import: copy, encrypt, fsync, decrypt and hash-check, then move the original to trash (never delete first). Resumable.
- No leaks: encrypted thumbnails, no image disk cache for vault items, `allowBackup=false` plus `fullBackupContent` and `dataExtractionRules`, `FLAG_SECURE`, lock on background timeout, share through a content pipe.
- Uninstall or clear-data destroys the vault: warn loudly, offer an encrypted export file.
- Later: decoy vault, break-in log, stealth icon.

## 6. People and on-device intelligence

- **People is opt-in.** Local only, "Delete all face data", deleting a photo deletes its faces, no export, excluded from the vault/hidden/trash, no age/gender/emotion, face database encrypted and excluded from backup.
- Models: YuNet (MIT, 232 KB) + SFace (Apache-2.0, 9.9 MB int8) on ONNX Runtime Mobile. Residual risk: the permissive licence does not clear the training data (CASIA/VGGFace2/MS-Celeb). Decide before the Play release; ship opt-in either way.
- Not allowed: InsightFace, AdaFace, EdgeFace weights, MobileCLIP (research or non-commercial), YOLO5Face (GPL).
- Clustering: nearest-centroid plus exemplars, strict threshold calibrated on about 500 labelled personal faces, merge pass, cannot-link table for splits, show a person at 3+ faces.
- Background: WorkManager (charging, idle), resumable batches of about 200 photos, "Index now" foreground service only on a visible button.
- ML Kit is proprietary: verify it opens no connection of its own (the manifest has INTERNET for model downloads since 25 Dec 2026, so check the merged manifest for anything beyond that, and that it works in airplane mode) before using it.

## 7. Milestones

| M | Scope | Done when |
|---|---|---|
| M0 | Scaffold: Gradle, Compose, theme tokens, permission flow, index schema, CI-less local build, README, licence | Debug APK installs; empty library screen on emulator |
| M1 | Index sync + timeline grid + viewer + video | 15k-item emulator/S24 library scrolls smoothly; opens any photo/video |
| M2 | Albums, favourites, trash, select/share/move, search v1 | All actions work with system dialogs; unit tests for DateResolver, grouping, sync |
| M3 | Customization core: settings object, Looks, per-folder, backup/restore | Presets switch the whole app live; settings migrate |
| M4 | Editor | Edit, save copy with EXIF intact, original untouched |
| M5 | Vault | Round-trip tests, export/restore, leak checklist passes |
| M6 | Cleanup tools: duplicates, similar, blur, screenshots | Duplicate sets shown with best pre-selected |
| M7 | Places, Trips, Recent Days, smart albums, virtual albums | Offline place names on the test library |
| M8 | People (opt-in, part of v1); OCR only if time allows | Opt-in flow, scan, name, merge/split, delete-all |
| M9 | Play-ready | Console declarations (READ_MEDIA_*), privacy page, listing, icon, closed test |

Each milestone ends with: tests green, `lint` clean, install on the emulator, a note in `docs/PROGRESS.md`. Real-phone checks (S24, moto) happen only with the owner's go.

## 8. Quality bars

- Grid: no dropped frames scrolling 50k items on a mid-range phone (Macrobenchmark on a release build).
- Cold start under 1 s to first grid; open full photo under 150 ms for JPEG.
- Index sync after a new photo: visible within 1 s.
- Memory: no full-size decodes in lists; `inSampleSize`/`setTargetSize` everywhere.
- Tests: DateResolver (6,306 undated cases), grouping boundaries, sync deltas, settings migrations, crypto round-trips and tamper detection, clustering on fixtures.

## 9. Risks

- **HEIC editing.** Android cannot encode HEIC and ExifInterface cannot write it: saved copies are JPEG (or HEIC via heifwriter later); warn when metadata would be lost.
- **Ultra HDR / Motion Photo.** Edits can silently drop the gain map or video: detect and warn, preserve on crop/rotate only.
- **Play review.** READ_MEDIA_* needs a Console declaration; face data needs a clear opt-in and an honest data-safety answer.
- **Face licence.** Training-data provenance unresolved (see section 6). People is now part of v1, so this must be settled before the Play release.
- **MANAGE_MEDIA.** Chosen for deletes and edits without prompts. Play's rule for it is unverified (a search found only the photo/video and all-files declarations): confirm the Console declaration before M9. Fallback to system dialogs must always work (Android 11 has no MANAGE_MEDIA).
- **Vault data loss.** Uninstall destroys it; the export and warnings are required, not optional.
- **Search scope.** Semantic search is cut from the MVP: no small, licence-clean model verified.
- **OEM quirks** (Samsung, Xiaomi): test on the moto and S24 before Play.

## 10. Decisions and open questions

Decided by the owner on 24 Dec 2026
1. Name: "Photos" for now; the real store name is decided later.
2. People: in v1.
3. Deletes: use `MANAGE_MEDIA`, asked at first run.
4. Vault: the app works standalone and can also be the Vault backup client.

Consequence to settle before the backup client exists (written 24 Dec; the promise it names was narrowed on 25 Dec, see below): the standalone app promised never to request INTERNET, and a backup client needs a general network client. Recommendation: one codebase, two build flavors. `standalone` (the Play app) connects only for model downloads, through the gateway. `vault` adds a general network client and the backup screens, and is a separate listing or sideloaded build. Keep the data layer backup-ready now (content hash per item, an upload-state column, a `BackupTarget` interface) so adding the flavor later is cheap. This also means the Vault app's own web side needs no changes to this plan.

Decided by the owner on 25 Dec 2026, model downloads
5. The rule of 24 Dec that the app may not request INTERNET is lifted for one purpose only: so the app can download the model files its features need (Smart search, Live Text, Cutout) after the user says yes, then run them offline. The sentence for every screen and document: "Photos can connect to the internet only to download model files you choose. It never sends your photos, data or any identifier."
   - One gateway. All HTTP is in `net/` (JDK `HttpsURLConnection`, no new library); a test fails if any other code uses a network class or a networking library is added.
   - Off until allowed. Settings > Privacy > Allow model downloads is off; a sheet asks before the first download of each model (files, exact sizes, host, SHA-256 prefix, what is sent); allowing one model allows only that model.
   - https only, a fixed list of hosts (huggingface.co and its download servers, github.com and its release servers), redirects checked and capped, no cookies, a fixed user agent, no other identifying headers. Cleartext is switched off for the whole app.
   - Every file has a pinned size and SHA-256; a mismatch deletes it. Downloads resume, can be cancelled, wait for Wi-Fi (or any non-roaming network when the user allowed mobile data) and a battery that is not low, and survive process death.
   - No analytics, crash reporting, update check or phone-home. The face models of People stay in the app.
6. Decided by the owner on 27 Dec 2026, cloud backup: a backup to an S3-compatible bucket of the user's own (Backblaze B2 first), encrypted on the phone before it is sent (docs/CLOUD_BACKUP.md). It is off until the user sets it up and allows the exact host and bucket; it has its own gateway in `net/` (`BucketGateway`), https only, no redirects, an unmetered network only. The sentence for every screen and document is now: "Photos can connect to the internet to download model files you choose and, only if you set it up and allow it, to back up to cloud storage of your own, encrypted on this phone first. It never sends an identifier, and nothing else leaves the phone." A backup request carries the key ID of your cloud's key, in its signature, because your provider needs it to check the request; the application key itself is never sent. The folder name given to the backup is part of every request's address, so the provider sees it.
   - The manifest declares INTERNET and ACCESS_NETWORK_STATE and nothing else new; the release-manifest check enforces it. Details: docs/models.md.

Still open
1. Compose (chosen) or plain Views for a smaller APK? (Compose stays unless the APK size becomes a problem.)
2. Icon and colour for the family (verdigris org tile stays; the app needs its own tile hue).
3. Play policy for `MANAGE_MEDIA`: check whether a declaration is needed before M9 (unverified).

## 11. Tabs (layout A, owner decision 29 Dec 2026)

Three tabs: Photos | Utilities | Search. The labels come from `TabNames`; the route ids stay `photos`, `albums` and `search`, so a saved start tab still opens the same tab.

- **Photos.** The timeline grid as before. After the oldest photo, in the same lazy grid, comes one more line (`Row.End`). Top-down the grid composes it, and so reads the albums, only when it is scrolled to or the album button is tapped; bottom-up (below) it composes at open, as its top lies under the bar. It holds:
  - the end marker, "End of photos";
  - **Albums**: a row of the first 10 albums, with the same tile, cover, count and long-press options sheet as before. See all opens **All albums** (route `albums/all`, with a back arrow): every album with Sort, New album, merge and the Hidden albums link (it says "Hidden albums" with no count, here and in the Photos block);
  - **Collections**: Memories, Favourites, Videos, Screenshots, Recently added and pinned albums;
  - a short **Utilities** part with two rows. Vault says only whether it is set up ("Locked" or "Not set up", also while it is unlocked), never a count or a thumbnail. Trash shows its item count.

  In a bottom-up grid (Settings > Grid > Bottom to top, owner request 30 Dec 2026: "albums under the photos like iOS") the block is below the newest photos, as in iOS Photos: the grid opens on the newest photos down to the bar, as before, with the block just past the bottom edge of the screen (it starts below the bar's clearance, so nothing of it shows under the bar), and scrolling down from the newest photos brings up Albums, Collections and Utilities. It has no end marker there. The newest end the grid opens on and keeps, the tab tapped again, the viewer's return and a fast scroller let go at the bottom all stop at the newest photos, never in the block; scrolled into the block, it stays there when the block is measured again. Sections with nothing in them are left out, as the Library tab left them out. The top bar's album button (48 dp, "Albums") goes to the block, the Albums heading at the top. With no photos on screen (none yet, partial access with none chosen, or only screenshots while they are hidden; hidden albums do not empty the timeline) there is no block, so it opens All albums, the way to Hidden albums and New album. It jumps with `scrollToItem` when the block is more than two screens away or motion is reduced, and animates when it is near. Let go at the far end of a top-down grid, the fast scroller stays on the block. Back from a screen opened from the block brings the grid back as it was, its last row above the bar: each screen is padded for its own route's bar from its first frame, also while it comes back under another (an edge-swipe Back), so its padding does not change on the way. Nothing moves a top-down grid when its padding changes, and a bottom-up grid keeps its newest end for new photos or a new padding but not for the selection toolbar, so starting a selection never moves the photos under the finger. Drag-select auto-scroll starts only once the finger has moved past the touch slop, and in either direction it stops with the last photo line above the bar, never running on into the block.
- **Utilities.** The old Library tab without its albums: every tool card in the same order (People, Vault, Cleanup, Trash, Tags, Stats, Drives, Back up), the blurred-folders row, Map and Audio, with Settings in the top bar. Vault and Trash are on both tabs on purpose.
- **Search.** Unchanged.

Code: `ui/library/PhotosEnd.kt` (the rules, unit-tested), `PhotosEndContent.kt`, `ui/albums/AllAlbumsScreen.kt` and `UtilitiesTab.kt`. `AlbumTiles.kt` and `AlbumOptionsHost.kt` give every album screen one tile and one options sheet.

## Sources

Android: developer.android.com (shared media storage, partial photo access, motion photo format, Ultra HDR, supported formats, Android 16 behaviour changes, foreground-service timeouts, biometric auth, Auto Backup). Tink streaming AEAD docs. Face/ML: opencv_zoo (YuNet, SFace licences), Apple ML research (recognizing people), Immich, Ente and PhotoPrism docs, Google Photos help. Products: MacRumors iOS 18/26 Photos guides, 9to5Google, TechCrunch, SamMobile, Samsung community, Fossify and Aves issue trackers, Immich sync v2.
