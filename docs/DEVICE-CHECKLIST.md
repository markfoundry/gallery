# First run on the S24: what to try, what each item proves

Build: main 8aa591f+ (release, compiled with `cmd package compile -m speed -f`). Nothing below has run on a real phone yet; the emulator covered the rest.

1. **Open the app twice.** The first start builds the library index (a second or two); the second should draw the grid at once. If the grid is empty for long, Settings > Rebuild library index.
2. **Scroll fast, drag the fast scroller, open and close a photo, swipe up for Info.** This is the lag you reported. Compare with the version before the speed compile.
3. **Edit a photo and Save; Move a photo to the Vault and back out.** Both now refuse to report success unless the library row really appeared. If either always fails, that check is the cause (fix6).
4. **Edit date and time** on one photo (Info > Edit) and on a selection (More > Edit date and time). Reset to original. Rebuild the index and check the date stays.
5. **Add to album / Move to folder / Copy to folder** on two or three photos. Undo works for Add to album.
6. **Settings > App look:** Classic, Compact, Minimal, then **Dot** (there is no Magazine look any more: a phone that had it opens on Classic). Look at the grid, a photo, Settings, the Vault PIN pad in Dot. The shutter plays on pushed screens in Dot.
7. **Fingerprint unlock in the Vault** (never run on a device): set a PIN, lock, unlock with the finger.
8. **Samsung check (optional):** Utilities > Favorites count vs Samsung Gallery's favourites. Samsung's own hearts only show if Samsung mirrored them into MediaStore.
9. **TalkBack once** on Photos and the viewer: reading order and tile actions.
10. **Landscape** on Utilities and Settings: the rail should not double-pad the top bars.

Known not done: People on a real photo (needs the model files), place names (needs GeoNames), Macrobenchmark (needs dependencies), the rail inset root-cause in AppRoot, Settings > App look first-open frame (180 preview tiles, 40-72 ms once).
