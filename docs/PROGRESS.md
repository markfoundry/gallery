# Progress

## 2026-12-26: QA fixes on the original-replace path
- A second in-place write (Replace original, Remove location) within the hour keeps the camera original as the Undo backup. The write note carries the earlier backup, so an interrupted write (killed app, viewer closed while the system dialog is up) puts it back instead of deleting it; the kept file is replaced only after the new note is on disk. Undo of such a chain says it went back past the edit.
- The hour-of-Undo reason in the save choice names any change in place and no longer offers "Always do this".
- Review rounds 3 and 4 of the same path: every in-place write of a photo (replace, Undo, Remove location, a turn, recovery) takes one per-photo lock (`PhotoWriteLocks`); the kept note moves only by compare-and-set; a write note left by an unfinished write is settled before the photo is written again, or the write is refused (nothing is written when the state is uncertain); the write note carries the earlier backup and whether it makes one; Undo is refused when another app changed the photo; an hour-old original is swept when the app comes to the foreground and an hour after it was made.
- Round 5: a photo an interrupted write left cut short (no media management at the next start, or the old bytes gone) keeps the camera original: the earlier backup follows the photo as it is, so Undo still puts the original over it and the next write chains instead of deleting it. Asking whether Undo is there (`canUndo`) deletes nothing; the sweep does.
- Round 6: a replace or Remove location over a kept backup the photo no longer matches (another app, or a turn whose follow-up never landed) is refused before anything is written (it used to replace the camera original), and the Remove location dialog promises the earlier edit's Undo only when the photo still matches it. Undo of such a backup (the editor's Restore original, Compress Undo, the snackbar Undo) saves the kept original as a copy next to the photo, says so, and frees it. A first replace killed between moving its backup into place and saving its note is finished at the next start, the next write, or Undo (it used to delete the original). Undo, the foreground sweep and a turn settle an unfinished write first; the sweep and the hour timer skip a photo another write holds and no longer keep the Activity alive. The system dialog's answer is one per process and a wait nobody answers ends after ten minutes with a try-again, so a lost answer never holds a photo's lock. A date written into the file locks the photo from its read to its write.

## 2026-12-25: model downloads (owner decision)
- The app now declares INTERNET and ACCESS_NETWORK_STATE, only so it can download model files after the user says yes (docs/models.md, section 10; docs/PLAN.md, section 10). Entries below that say there is no INTERNET were true on the day they were written (24 Dec) and are history.

## 2026-12-24: M0 and the start of M1
- Scaffold: Gradle (AGP 9.1.0, Gradle 9.3.1, Kotlin 2.5.0, compileSdk 37, minSdk 30, targetSdk 36), Compose BOM 2026.12.00, Coil 3.7.0.
- Permission hygiene test: no INTERNET (removed from the merged manifest), no backup, only the five allowed permissions.
- Settings object with JSON file, defaults, clamping and a schema version (21 unit tests in total, all green).
- Library: reads photos and videos from MediaStore (trashed excluded), resolves dates (taken, file name, modified, added), groups by day/month/year with stable keys, shows a pinch-free grid with system thumbnails through a Coil fetcher.
- Checked on the emulator (API 35) with 15 sample photos that have no EXIF date: the permission prompt shows, then the grid groups by month with dates taken from file names (IMG_20240115_..., Screenshot_2025-03-06-..., WhatsApp IMG-2023...), and video badges show durations.
- Not done yet in M1: SQLite index with generation sync, pinch zoom, scrubber, drag-select, viewer, video playback.

## 2026-12-24 (later): owner decisions applied
- App label is now "Photos" (repo and package stay `gallery`). People moved into v1. Vault: standalone first, backup client later as a separate build flavor.
- MANAGE_MEDIA: one-time banner after access is granted ("Allow" opens the system page, "Not now" keeps system dialogs); the choice is saved. 23 unit tests green; banner checked on the emulator.
- Debug build installed on the S24 (not launched, no permissions granted from our side).
