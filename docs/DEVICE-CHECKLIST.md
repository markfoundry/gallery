# First run on the S24: what to try, what each item proves

Build: main 8aa591f+ (release, compiled with `cmd package compile -m speed -f`). Nothing below has run on a real phone yet; the emulator covered the rest.

1. **Open the app twice.** The first start builds the library index (a second or two); the second should draw the grid at once. If the grid is empty for long, Settings > Rebuild library index.
2. **Scroll fast, drag the fast scroller, open and close a photo, swipe up for Info.** This is the lag you reported. Compare with the version before the speed compile.
3. **Edit a photo and Save; Move a photo to the Vault and back out.** Both now refuse to report success unless the library row really appeared. If either always fails, that check is the cause (fix6).
4. **Edit date and time** on one photo (Info > Edit) and on a selection (More > Edit date and time). Reset to original. Rebuild the index and check the date stays.
5. **Add to album / Move to folder / Copy to folder** on two or three photos. Undo works for Add to album.
6. **Settings > App look:** Classic, Compact, Minimal, then **Dot** (there is no Magazine look any more: a phone that had it opens on Classic). Look at the grid, a photo, Settings, the Vault PIN pad in Dot. The shutter plays on pushed screens in Dot.
7. **Fingerprint unlock in the Vault** (never run on a device): set a PIN, lock, unlock with the finger.
8. **Samsung check (optional):** Photos > Collections (after the last photo) > Favourites count vs Samsung Gallery's favourites. Samsung's own hearts only show if Samsung mirrored them into MediaStore.
9. **TalkBack once** on Photos and the viewer: reading order and tile actions.
10. **Landscape** on Utilities and Settings: the rail should not double-pad the top bars.
11. **A photo opened from a person's page** (People on): a photo > Details > a person chip > a photo on the person's page > Back (the person's page) > Back (the grid, never the first photo with the person's photos). Then open a person from a chip and remove their last photo from them, or merge them into someone else: the page closes and says "This person is no longer in People" once, on the screen Back lands on.
12. **Edge-swipe Back** (predictive back) on the same path from the Map: a photo > Details > location row > the ringed dot > a photo > swipe Back three times (the Map's sheet takes one) and end on the grid. Each swipe should commit like the Back key (on the emulator the swipe started a peek that never committed).
13. **Back to the end of Photos:** the album button > an album > Back, once with the arrow, once with the Back key and once with an edge swipe. Each time the Trash row should be the last thing above the bar, with no scroll needed.
14. **Albums under the newest photos (Bottom to top):** Settings > Grid > Bottom to top, back to Photos. It opens on the newest photos down to the bar, nothing of the Albums under the bar. Scroll down: Albums, Collections, then Vault and Trash come up from the bottom edge. Tap Photos again: back on the newest photos, not the Albums. Long-press a newest photo and drag: nothing moves under the finger. Drag on down into the bar and hold: the grid stops with the newest photos above the bar, no Albums. The same with the memory strip off. Top to bottom, the same drag at the oldest photos stops with the oldest line right above the bar; the end marker and the Albums heading may show under and below the bar, as at any rest there, but Collections and Trash never come up. With the floating bar and with the docked bar.

Known not done: People on a real photo (needs the model files), place names (needs GeoNames), Macrobenchmark (needs dependencies), the rail inset root-cause in AppRoot, Settings > App look first-open frame (180 preview tiles, 40-72 ms once).
