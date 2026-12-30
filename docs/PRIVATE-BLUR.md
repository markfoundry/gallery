# Private blur

**Blur is not security.** It hides pictures from a glance (someone looking over your shoulder, a photo grid shown
to a friend). It does not encrypt, lock or remove anything: the file is untouched, other apps and the share sheet still
see the real photo, and anyone who opens the folder's photo in the viewer can show it with one tap. The Vault is the
secure place; the screens say so in the same words ("Hides pictures from a glance. Not security.").

## What the user can do

- Album options > "Blur thumbnails" / "Unblur thumbnails" on any real folder album. Persisted in `private_folders.json`.
- Utilities: while any folder is blurred a row "Show blurred folders" appears under the tools; Settings > Privacy has a
  "Blurred folders" card with the same switch and a per-folder "Unblur".
- The viewer covers pages of blurred folders (the page-cover rule, `ViewerVeil`): a page shows as a blurred picture with
  "Blurred. Tap to show", and one tap shows that page for this viewing. The photo you OPENED by tapping it in a grid is
  the one exception: opening it was the deliberate act, so it is shown sharp. Every page you reach by SWIPING is covered
  and asks the same lock as "Show blurred folders" (`RevealGate`: the Vault's fingerprint or face prompt, the Vault's own
  screen for a PIN-only Vault, nothing when no Vault is set up or it is open; for a page the prompt and its "unlock the Vault
  first" message say "Show this photo" or "Show this video", `RevealWords.one`), because a friend who swipes on from an
  unblurred photo must not see the blurred folder's photos or get them with a bare tap.
- Settings > Privacy > "Blur also in the viewer until tapped" (default off): turns the exception off. The photo you
  opened is covered too, and a tap shows it (a plain tap, no lock: you just opened it yourself). It is an Advanced
  setting in the registry, so in Simple mode the same switch also sits in the "Blurred folders" card once a folder is blurred.

  | Page | setting off | setting on |
  |---|---|---|
  | the photo opened by tap | shown | covered, plain tap shows it |
  | a page reached by swiping | covered, tap asks the lock | covered, tap asks the lock |
  | any page of a folder that is not blurred, or after "Show blurred folders" | shown | shown |

  A page shown by a tap is covered again when the app leaves the screen, except the opened photo with the setting off
  (it stays as it always was). "The opened photo" is pinned once, when the viewer opens (kept across a rotation). It is not
  re-derived from the session: a trashed photo shifts the next one into its index, and Undo opens a new session on the
  restored photo, and neither may turn a page reached by swiping into an opened one.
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
while blurred folders are shown, and while any page on screen in the viewer is a sharp photo of a blurred folder (the
opened photo, or a page the user showed). A half-visible page during a swipe counts too. The editor and Cut out hold it
for as long as the photo they show is in a blurred folder. While it is held, screenshots and screen recording are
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

Cards and rows (`MediaThumb.of` / `CoverThumb`): album and collection cover cards (Albums, Collections, All albums), hidden albums, the
folder pickers (`AlbumSheets`), memory cards and the hidden memories list, Trash (grid and rows), Cleanup lists, set
review and the compare pager (the full-size picture there is not loaded for a blurred item), the Look preview in
Settings, and the system picker (`PickActivity`).

Viewer: the preview strip and the scrub preview follow the folder rule (blurred unless revealed). The photo page itself
follows the page-cover rule above (`ViewerVeil`): the photo opened by tap is shown (`MediaThumb.revealed`) unless
"Blur also in the viewer until tapped" is on; pages reached by swiping are covered.

Faces: People face crops (`FaceCrop`) of photos in blurred folders are drawn blurred too, never for one frame sharp after a
folder is marked (a value made for other keys does not draw), and a photo whose folder cannot be read is blurred while
any folder is marked (failing open would show it). A crop is blurred by where its
photo is now, not where it was when the crop was made: People hands the crops the library's current folder for each
photo (`LocalFacePhotos`), so a photo moved into a blurred folder is re-blurred at once and one moved out gets its
sharp crop back. Where the library is not known the folder is read from MediaStore for each crop that is made.

Copies the app makes (blurfix2): a rotated copy, an edited copy, a cut-out, the still or clip of a Motion Photo. A copy
of a photo from a blurred folder tries that folder first (`BlurredCopies.folders`: rotate, Motion Photo and now Cut out).
The system only takes some folders per media type (photos: DCIM/ and Pictures/), so a photo from `Download/` or
WhatsApp Images cannot get its copy next to it: the copy goes to `Pictures/` or `Pictures/Edited/` as before, and the
screen says "The copy is in <folder> and is not blurred" with a one-tap "Blur that folder too" (`BlurredCopies.note`,
read from the RELATIVE_PATH MediaStore stored, not from the folder asked for). Not covered: "Copy to folder" (the user
picks the folder), and the copies a date or location edit makes with "keep the original" (they sit next to the original,
and only fall back to `Pictures/` or `Movies/` when its folder will not take them; no note there yet).

Not covered, by design or by limit:

- The Vault: its items are encrypted copies, not in a blurred folder; the Vault grid has its own tile source.
- Anything outside the app: the share sheet, other apps, the system photo picker's own grid, Android's recents card
  (use the FLAG_SECURE setting for that).
- Names and counts: Stats and Albums still list a blurred folder's name and size.
- The Map leaves out the dots, places and dates of blurred folders while they are blurred (they are treated like hidden
  albums, `MapHub.hiddenFor`); "Show blurred folders" brings them back, so the "N photos on the map" count drops too.
- Open with and share-in (the standalone viewer, `OpenWithScreen`): a handed-over photo whose Uri says its folder (a
  MediaStore Uri, or the system files provider's document id) follows the viewer's rule above: the first file is the
  one opened, every other page is covered and asks the Vault's lock (a PIN-only Vault cannot be opened from there, so
  those pages stay covered), and the secure window is held while one is sharp. A Uri that does not say where the file
  is (a chat app, a browser) is not in a blurred folder as far as the app can tell, and is shown. A drive's folder
  opened from Settings > Drives uses the same standalone viewer and the same rule (the photo tapped is the opened one).
- The Cloud library (Back up photos > Cloud library, docs/CLOUD_BACKUP.md 13): an entry is private when the backup recorded its folder as
  blurred, or its folder is marked on this phone now: the list's rows keep each entry's folder and ask the marks each time they are asked (a
  viewer that came back after the process ended, before any list was read, asks the folders too). What is on screen follows a mark made during
  a visit from the next page or tile drawn, not at once: the viewer keeps an entry's facts per list and id (`rememberFacts`), the settled page
  reads whether it is private once per settle, a grid tile keeps its request for its source (`MediaTile`), and the rows' answer is not
  Compose state, so nothing redraws on a mark. A page or tile on screen when its folder is marked changes when it is drawn again (a swipe, a
  scroll, coming back).
  Its tiles are always the blurred ones. A tile's TalkBack Info opens the Info sheet over the grid, and is not offered for a private entry
  while "Blur also in the viewer" is on: opening the tile goes to its cover instead. The sheet holds the secure window while it shows when the
  entry was private when Info opened or is private now (also when the list is read again without it), and the sheet's own window is secure
  too (a sheet is a window of its own, so it does not take a flag set after it opened). Its viewer follows the page-cover rule above with the
  bucket's ids (`CloudVeil`, one rule with `ViewerVeil`'s three parts: the item opened by a tap, the setting, a tap that lasts until the app
  is left): a page reached by swiping shows the blurred thumbnail with "Blurred. Tap to show", asks the Vault's lock, and until then opens no
  original, plays no video and offers no Info or Restore (Info is not drawn over a covered page, and closes when its page is covered again; a
  restore of a covered page would write it sharp into Photos with no lock). The opened item is pinned when the viewer opens; after the process
  ended there is none. A private entry's page holds the secure window while it is on screen, covered or not. "Show blurred folders" lifts
  neither the tiles' blur nor a page's cover there (its entries need not be folders of this phone).
  The same holds whatever the picture comes from: a tile or page shown from the phone's own file (an entry that is also on this phone) or
  from the saved copy is blurred and covered exactly as one read from the bucket (CLOUD_BACKUP.md 13.10).
  The grid's Restore (a selection, Select all included, or a tile's TalkBack Restore) takes private entries too, as "Copy to folder" from a
  phone grid does (above): choosing the tiles is the deliberate act, and a tile shows only its blurred thumbnail. Each goes back to the folder
  it came from: blurred on this phone only when that folder is marked here; one that lands in Pictures/Restored (a folder Android does not let
  an app write), or on a phone where its folder is not marked, is sharp in Photos. Marking the folder a restore writes is not done.
- A covered page shows no name, folder, place, people or tags (the Details sheet is closed and cannot be opened), and
  offers no Edit, Cut out, Print, Set as, Share, Open with, Motion Photo copies, Copy/Move to folder or Rotate (`CoveredPage`,
  one table: a move takes the photo out of the blurred folder, a copy or the rotated copy of a PNG puts a sharp one in
  another, all without the Vault's lock); Cut out closes when its page is covered again. Favourite, Move to Vault,
  Trash and Add to album stay: none of them draws the photo or makes it sharp. The date in the top bar stays.
- The preview strip and the scrub preview are blurred by the folder rule, as before.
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
