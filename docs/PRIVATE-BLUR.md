# Private blur

**Blur is not security.** It hides pictures from a glance (someone looking over your shoulder, a photo grid shown
to a friend). It does not encrypt, lock or remove anything: the file is untouched, other apps and the share sheet still
see the real photo, and anyone who opens the folder's photo in the viewer can show it with one tap. The Vault is the
secure place; the screens say so in the same words ("Hides pictures from a glance. Not security.").

## What the user can do

- Album options > "Blur thumbnails" / "Unblur thumbnails" on any real folder album. Persisted in `private_folders.json`.
- Library: while any folder is blurred a row "Show blurred folders" appears under the tools; Settings > Privacy has a
  "Blurred folders" card with the same switch and a per-folder "Unblur".
- Settings > Privacy > "Blur also in the viewer until tapped" (default off): a photo of a blurred folder opens as a
  blurred picture with "Blurred. Tap to show"; one tap shows that photo for this viewing. It is an Advanced setting in
  the registry, so in Simple mode the same switch also sits in the "Blurred folders" card once a folder is blurred.
- Settings > Privacy > "Hide app preview in recent apps" (default off): the app switcher shows a blank card
  (FLAG_SECURE through the Vault's own reference-counted `VaultSecureWindow`). Side effect, said in the copy:
  screenshots and screen recording are blocked in the app while it is on. It covers every screen of the app
  (the main window, the picker and Open with).
- "Show blurred folders" (reveal): per session. It ends when the app goes to the background (`MainActivity.onStop`),
  and when the last blurred folder is unblurred. It is never saved. A photo tapped open under "Blur also in the viewer"
  is covered again at the same moment (`PrivateBlur.backgrounds`).
- Unblurring a folder that is blurred now asks the same lock as showing it (`RevealGate.unblur`); a folder already shown
  this session has passed the lock, so it unblurs without asking again.

## Recent apps (always, whatever the setting)

The Recents card is taken as the app leaves, before the screen draws once more, so blur coming back on at `onStop` is
too late for it. The window therefore holds the Vault's secure window (`SecureScreen`, `ui/privacy/SecureScreen.kt`)
while blurred folders are shown, and while a photo of a blurred folder is open sharp in the viewer (the setting
"Blur also in the viewer" off, or the photo tapped open). While it is held, screenshots and screen recording are
blocked, as with "Hide app preview". The hold is released by the next draw after the app returns.

## Reveal gate (reused, nothing invented)

`RevealPolicy.pathFor(vaultState)`:

| Vault | Reveal does |
|---|---|
| none set up, or damaged | shows at once (there is no lock to ask) |
| open (unlocked in this session) | shows at once |
| locked, biometric on | the Vault's own biometric prompt (`showVaultBiometricPrompt`), nothing is unlocked |
| locked, PIN only | a message and the Vault opens, so the PIN is entered where it always is |

## The one rule

`PrivateFolders.isBlurred(folderKey)` (`domain/PrivateFolders.kt`, pure, unit-tested) with the folder key
`Albums.keyOf(item)` (relative path, else bucket). The process state is `PrivateBlur` (`ui/privacy/PrivateBlur.kt`), a
Compose snapshot state, so every composable that asks recomposes the moment a folder is marked, unmarked or revealed.

Every thumbnail request goes through `MediaThumb.of(item, px)`, which asks that rule. A guard test
(`MediaThumbBlurTest`) fails on any direct `MediaThumb(` constructor outside `ui/thumbs/MediaThumb.kt`, on any use of
`MediaThumb.revealed(` outside the viewer, editor and privacy folders, and on a direct `item.uri` image load, so a new
screen cannot forget the rule.

### How a blurred tile is made (a deviation from the brief, on purpose)

Not `RenderEffect` on the tile. The blur is made in the Coil fetcher (`ThumbBlur`): the decoded thumbnail is
area-averaged down to a 24 px long side, box-blurred twice (radius 2) and drawn enlarged with bilinear filtering. So:

- the sharp pixels never reach the memory or disk caches under a blurred key (the cache key has `~blur`);
- it works the same on every API level (the app's minimum is 30; `RenderEffect` is API 31);
- no per-frame GPU work in a 50,000-item grid, and zero extra allocation per tile when nothing is blurred.
- A failure while blurring gives the placeholder, never the sharp bitmap.

### Surfaces (all go through the rule)

Photo grids (`MediaGrid` > `MediaTile`): Photos, album detail, collections (Favorites, Videos, Screenshots, Recently
added), search results, memory detail, Cleanup review lists, a person's page in People, Vault import (the device
photos list), and the Stats photos screen.

Cards and rows (`MediaThumb.of` / `CoverThumb`): album and collection cover cards in the Library, hidden albums, the
folder pickers (`AlbumSheets`), memory cards and the hidden memories list, Trash (grid and rows), Cleanup lists, set
review and the compare pager (the full-size picture there is not loaded for a blurred item), the Look preview in
Settings, and the system picker (`PickActivity`).

Viewer: the preview strip and the scrub preview follow the folder rule (blurred unless revealed). The photo page itself
follows "Blur also in the viewer until tapped" (`ViewerVeil`); with it off, opening a photo is the deliberate act and
shows it (`MediaThumb.revealed`).

Faces: People face crops (`FaceCrop`) of photos in blurred folders are drawn blurred too. A crop is blurred by where its
photo is now, not where it was when the crop was made: People hands the crops the library's current folder for each
photo (`LocalFacePhotos`), so a photo moved into a blurred folder is re-blurred at once and one moved out gets its
sharp crop back. Where the library is not known the folder is read from MediaStore for each crop that is made.

Not covered, by design or by limit:

- The Vault: its items are encrypted copies, not in a blurred folder; the Vault grid has its own tile source.
- Anything outside the app: the share sheet, other apps, the system photo picker's own grid, Android's recents card
  (use the FLAG_SECURE setting for that).
- Names and counts: Stats and the Library still list a blurred folder's name and size.
- A blurred tile is decoded at no more than 96 px (`ThumbBlur.DECODE_PX`): it ends as 24 px, so a full-size thumbnail
  would be wasted work.

## Known limits (documented, not hidden)

- Blur follows the folder's relative path. Renaming or moving the folder in another app lifts the blur (it is a new
  path); the old entry stays in `private_folders.json` and shows in Settings under its old folder name until it is unblurred there.
- A subfolder is its own album, so blurring "Camera" does not blur "Camera/Raw".
- The Coil memory cache can still hold sharp thumbnails made before a folder was marked, until they are evicted
  (process memory only, never on disk under the blurred key). Marking a folder does not evict them.
- Virtual albums (keys starting `v:`) and empty keys cannot be blurred (`PrivateFolders.canBlur`).
- A file from a newer app version is read but never overwritten.

## UNVERIFIED (checks to run)

- Blur strength (24 px long side, radius 2, two passes) on real photographs: is a face or a document still readable in
  a 3-column grid? Compare on the owner's phone; the knobs are `ThumbBlur.LONG_SIDE` and the radius.
- FLAG_SECURE on the owner's phone and launcher: whether the recents card is blank on his OEM (some launchers
  screenshot the task before the flag applies), and that a screen recorder is blocked as the copy says. Also the new
  automatic hold: reveal blurred folders (or open a photo of one in the viewer), press Home, open Recent apps: the card
  must be blank. And that the hold is gone again after coming back (screenshots work, the grid is blurred).
- The biometric reveal path on a real fingerprint sensor (the emulator has none; the policy is unit tested, the prompt
  is the Vault's own).
- Memory-cache leak above: how long a sharp thumbnail survives after marking a folder in a long session.
