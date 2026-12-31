# Photos

A photo gallery for Android that works on your phone.

*Photos is a working name. The final name is not chosen yet.*

Photos is for people who want to look through, sort and edit their pictures without handing them to anyone. There is no account, no ads and no analytics. Photos can connect to the internet to download model files you choose and, only if you set it up and allow it, to back up to a bucket of your own, encrypted on this phone first. It never sends an identifier, and nothing else leaves the phone. A backup request carries the key ID of your bucket's key, in its signature, because your provider needs it to check the request; the application key itself is never sent. The folder name you give the backup is part of the address of each request: your provider sees it and the network on the way does not (the connection is encrypted), but Photos does not encrypt it, so keep anything private out of it. Each share link you make puts one more file in that bucket, encrypted on this phone, and goes only where you copy or send it. Only if you also set up a share service of your own and allow it, Photos sends that service the link's id, the ids of its items and when it ends, never a file name, a decryption key or a photo; each request carries your owner token, so the service knows it is you.

## Why use it

- **Your photos stay where they are.** Photos reads the same library as your camera and your other apps. It does not move your pictures into a cloud or a hidden store.
- **The internet is for model downloads and a cloud backup you set up.** Photos can connect to the internet to download model files you choose and, only if you set it up and allow it, to back up to a bucket of your own, encrypted on this phone first. It never sends an identifier, and nothing else leaves the phone. A backup request carries the key ID of your bucket's key, in its signature, because your provider needs it to check the request; the application key itself is never sent. The folder name you give the backup is part of the address of each request: your provider sees it and the network on the way does not (the connection is encrypted), but Photos does not encrypt it, so keep anything private out of it. Each share link you make puts one more file in that bucket, encrypted on this phone, and goes only where you copy or send it. Only if you also set up a share service of your own and allow it, Photos sends that service the link's id, the ids of its items and when it ends, never a file name, a decryption key or a photo; each request carries your owner token, so the service knows it is you. Photos asks first, shows the files and where they come from, and works fully offline once they are here. Model downloads are off until you allow one. You can check the permission in App info, and on the app's own Privacy page.
- **No account, no ads, no analytics.** Nothing to sign up for. Nothing counts what you do.
- **Quick to open and scroll.** It keeps a small index of your library on the phone, so it opens straight to your photos. Full images load only when you open one.
- **Careful with originals.** Deleting moves things to Trash first. Edits save as a copy unless you choose otherwise.
- **Yours to shape.** Four looks, seven accent colours, light, dark and pure black, and a setting for most details.

## Contents

- [A tour of the app](#a-tour-of-the-app)
- [Formats](#formats)
- [Accessibility](#accessibility)
- [Coming next](#coming-next)
- [Requirements](#requirements)
- [Privacy in plain words](#privacy-in-plain-words)
- [Getting started](#getting-started)
- [FAQ](#faq)
- [Status](#status)
- [Licence](#licence)

## A tour of the app

### Photos timeline

- Every photo and video in one grid, grouped by day, month or year.
- Pinch to change the tile size, from 2 to 8 across on an upright phone.
- Drag the fast scroller to jump through the years.
- Long-press, then drag, to select a run of photos.
- Pick the scroll direction: newest at the top, or newest at the bottom like on an iPhone.
- A strip of memories sits at the top. Screenshots can be hidden from the timeline.

### Albums, after the last photo

Scroll past the oldest photo, or tap the album button at the top of Photos, for your albums, as on an iPhone.

- **Albums:** your phone's folders, with pinning, sorting and hidden albums: a row of the first ten, and See all for every album. You can also make your own albums. One photo can sit in several, and nothing is copied.
- **Collections:** Favourites, Videos, Screenshots and Recently added.
- **Memories:** Recent days, On this day and Trips.
- **Vault and Trash:** two rows at the very end, the same as their cards in Utilities.

### Utilities

The tools have a tab of their own, Utilities.

- **Map:** a dot-matrix world map of where your photos were taken, drawn on the phone with no map tiles and nothing downloaded. Pinch to zoom, tap a dot to see its photos. Photos with no place stay one tap away under "No location".
- **Trash:** deleted items wait here for 30 days, then Android removes them. Restore them or delete them for good.
- **Tools:** People, Vault and Cleanup.
- **Tags:** put tags, stars and a colour label on photos, then open them from Utilities > Tags or type `#beach` in Search. They stay in Photos only: the files are not changed.
- **Stats and blur:** Utilities > Stats shows your library in numbers (years, a calendar of dots, busiest day, streaks, folders, formats, cameras). Blur the thumbnails of any folder so a glance sees nothing; it hides, it does not lock, the Vault does that.
- **Drives and back up:** browse a USB drive or card, and copy new photos to one.

You can also move or copy photos to another folder.

### Four looks

Settings > App look changes the whole app in one tap.

- **Classic:** rounded tiles and a floating bar. The default.
- **Compact:** more photos per screen, square tiles, a docked bar.
- **Minimal:** almost no chrome.
- **Dot:** black, white and one red, with dot-matrix dates and counters the app draws itself.

Change one of a look's settings and it becomes Custom, so your tweaks are kept. The theme can follow the system or stay light, dark or pure black. The app opens in its own accent, Persimmon. Pick one of seven accent colours, or switch on your wallpaper's colours on Android 12 and newer (Settings > Theme and colour > Use wallpaper colours). The launcher icon can stay dark (the default), be light, or follow the phone's theme; it changes when you leave the app (Settings > Theme and colour > App icon).

### Photo viewer

- Swipe between photos. Pinch or double-tap to zoom. Swipe down to close.
- Swipe up for details: date, camera, size, folder, the real file format, where it was taken (if you allow it) and who is in it (if People is on).
- A strip of thumbnails above the toolbar lets you jump along. You can turn it off.
- Videos start muted. Choose Off, Muted or With sound.
- GIFs and animated WebP play. Motion Photos play their moving part.
- **Lift a subject** (press and hold on a photo): hold your finger on a person, pet or object and it lifts out of the photo, with Copy, Share, Save and Edit for it. It uses the same model file as Cut out subject, on the phone, and asks the first time. Not for videos, GIFs, Motion Photos or photos in a blurred folder.
- **Cut out subject** (More menu): lifts the person, pet or object out of the background on the phone. Preview it on see-through, white, black or colour, soften the edge, add a white sticker border, then share it as a PNG, save it as a new PNG copy or copy it. The original is never changed. It needs a 4.6 MB model file, downloaded once: the first time you open it, a sheet names the file and where it comes from, and nothing downloads until you say Download. After that it works offline.
- **Convert to HEIC** and **Compress** (More menu, and the selection menu for several photos): turn a JPG into a smaller HEIC, or shrink a JPG, PNG or WebP by quality and size, and see the new size before you save. The JPG is kept unless you choose to move it to Trash; a compressed photo is saved as a copy or replaces the original, as you set for edits. Both have Undo.
- Rotate left or right keeps the file's format and size: a JPEG changes only its orientation, a HEIC changes only its rotation flag and stays a HEIC of the same size. PNG and WebP are saved as a rotated copy in the same format. A JPEG copy is made only if you ask for it, and animated pictures are not rotated.

### Editing

- **Crop** with set ratios, rotate and flip.
- **Adjust:** brightness, contrast, highlights, shadows, saturation, vibrance, warmth, tint, sharpen and vignette, or Auto.
- **Filters:** Vivid, Warm, Cool, Fade, Film, Mono, Noir, Sepia and more.
- **Markup:** pen, highlighter, text and eraser.

When you save, you choose:

- **Save as copy:** a new file next to the original. The original is not touched.
- **Replace original:** the edit is written over the photo, same name and folder. Photos keeps an exact backup first, checks the result, and lets you undo for an hour.

Replace works for JPEG, PNG and WebP. HEIC, AVIF, GIF, Motion Photos, Ultra HDR photos and pictures with see-through areas always save as a copy, because writing them back would lose something. You can tick "Always do this", or set it in Settings.

### Dates and location

Wrong date on a scan or a downloaded picture? Open the details and tap Edit, or select several photos and use More > Edit date and time. You can set one date for all of them or shift them by days and hours. Then choose where the new date goes:

- **In Photos only:** the file is not changed. Photos remembers the date, and copies you make in Photos take it.
- **Write to the file:** the date goes into the photo itself, so other apps see it too. Undo puts the old one back.
- **Save a copy with this date:** a new copy carries the date. The original is not changed.

To take the location out of a photo, use Remove location. You choose **Remove from the file** (undo works for an hour) or **Save a copy without it**. Sharing removes the location from the shared copy by default.

### Smart search

Type "bike", "juice" or "christmas tree" in Search and find photos that look like it, even if nothing is named that way.

- **Off by default.** Turn it on in Settings > Smart search. The one exception is your own yes: Download on Wi-Fi on the first-run question turns it on.
- **The model files are downloaded once, after you say yes.** They are not inside the app. Smart search uses OpenAI's CLIP ViT-B/32 model, in the int8 ONNX export by Xenova on Hugging Face (huggingface.co). That is five files, about 150 MB. Tap Download (about 150 MB), read the sheet that names every file, its size and where it comes from, and say Download. Or pick files you already have with Choose folder or Choose files. Photos checks each file's size and fingerprint (SHA-256) and refuses any other file.
- **Searching never sends your photos.** The index it builds lives in the app's own storage, about 0.6 MB per 1,000 photos. Searching uses no connection.
- **The first scan takes a while.** It looks at every photo once. For a very large library (60,000 photos) the app estimates about 50 minutes to 6 hours: a scan that runs by itself keeps to a small share of the processor so the phone stays cool, so the time on the clock can be longer, and Scan now is faster. By default it waits until the phone is charging. After that it keeps up with new photos on its own.
- **It stays out of the way.** One scan runs at a time. A scan slows down while you use the app, and pauses when the phone is warm, the battery is low or the phone is short of memory; Settings says why in one line.
- **English only.** It finds objects, scenes and colours. It is weak at counting and small details, and it does not read text in photos or know people, places or artworks by name.

### Model downloads

A few features need a model file that is too big to ship inside the app. Photos downloads it once, only after you say yes, and then runs it offline.

- **You decide.** Settings > Privacy > Allow model downloads is off. The first time a feature needs a file, a sheet names the files, their exact sizes, the host they come from (huggingface.co or github.com, and the download servers they hand the file to), what is sent and what is checked. Download allows that one model. Not now allows nothing. The first-run question about the smart features is the same ask for the three models at once: Download on Wi-Fi allows those three (and turns Smart search on), Not now allows nothing, and neither changes the Allow model downloads switch.
- **What is sent.** Plain GET requests with the fixed name Photos-model-download: at least one for each file, and more when the source passes the download on to another server or when a download resumes (it then sends back the ETag or date the server gave for that file). No account, no cookies, no identifier, nothing about your photos. The server sees your phone's IP address, as any website does.
- **Wi-Fi first.** Downloads wait for Wi-Fi and for the battery not to be low. Mobile data is a setting, or one tap for one download, and never while roaming. They carry on after the app is closed, resume where they stopped and can be cancelled.
- **Checked and kept private.** Each file is kept only if its size and SHA-256 are exactly the listed ones. Models are stored in the app's own storage. Settings > Privacy > Downloaded models shows each one with its size and Delete.

### Live Text

Open a photo with writing in it and a small Text button appears (once the model files below are on the phone). Tap it, pick the lines you want, then copy or share them. Search finds photos by the words in them.

- **On by default.** Settings > Live Text turns it off, and turns off the search side separately.
- **Two model files, downloaded once.** Live Text reads with PP-OCRv4 from PaddleOCR, in the ONNX files by RapidOCR, about 16 MB. They are not inside the app: the first time you want Live Text, a sheet names the files and where they come from, and nothing downloads until you say Download. After that it works offline, and your photos and the words found never leave the phone.
- **Searching text needs an index.** Photos reads each photo once, while the phone is charging by default, and keeps the text it finds in its own storage as plain text (not encrypted). Settings > Live Text shows the progress and deletes the index.
- **Printed Chinese and English only.** No handwriting, no upside-down text, and no Hindi or other scripts yet. It is new and is being tuned on real photos.

### People

- **Off until you turn it on.** When you do, Photos finds faces in your photos on the phone and groups them. Name a group to find that person in Search.
- The face models (YuNet and SFace) are inside the app. People downloads nothing.
- Face data and names are encrypted on the phone. They are never backed up and never leave it.
- Merge, split and hide people, and answer "Is this the same person?" suggestions.
- Videos, Trash, hidden albums and the Vault are never scanned.
- No guessing of age, gender or mood.
- Delete all face data in one step, any time.

### Vault

A locked place for photos you want out of the main library.

- Photos you move in are encrypted on the phone and leave your library. The original goes to Trash only after the encrypted copy has been checked.
- Open it with a 6-digit PIN, or your fingerprint or face. The PIN always works too. It is separate from your phone's PIN.
- When you set it up, you get a recovery code. If you forget your PIN, that code is the only way in. A new code takes over only after you type its last 4 characters; until then the old code and your PIN work, and if the Vault locks (or the app is closed) first, you are told after the next unlock, until you tap OK, that the new one was not saved. If it was saved but the Vault locked before you saw the message, you are told that instead.
- **Export** makes one encrypted file of the whole Vault. It opens with your recovery code, or a passphrase you add. Keep it somewhere other than this phone.
- It locks as soon as you leave the app, or after 30 seconds, 1 or 5 minutes if you prefer. Screenshots of the Vault come out black.

Honest limits:

- There is no recovery without your PIN or the recovery code. Nobody can reset it, the maker of the app included.
- Uninstalling Photos, clearing its data or resetting the phone deletes the Vault. Android does not back it up. An export file is the only copy you control.
- "Erase after wrong PINs" can delete the Vault after 10, 15 or 20 wrong PINs in a row. It is off unless you turn it on.
- When the phone has no free space the Vault cannot note a PIN try, so it refuses the try ("Free up space to try your PIN, or use your recovery code") instead of letting tries go uncounted; if the note fails for another reason it says "Could not record this try. Try again." The recovery code is not counted and still opens it.

### Cleanup

Find what takes up space: **Duplicates**, **Similar shots**, **Screenshots**, **Large files** and **Blurry** photos. Each list suggests what to remove and you decide. Anything you remove goes to Trash.

### Open with, share and audio

- Other apps can open photos, videos and audio files in Photos, and share photos and videos into it. Photos reads only what the other app allowed.
- Photos can be the picker when another app asks you to choose a photo or video.
- **Utilities > Audio** lists music, recordings and voice notes and plays them: pause, seek, skip 10 seconds, speed from 0.5x to 2x, and loop. It asks for audio access the first time you open it. Audio never shows up in the Photos grid.

### Drives and back up

- **Utilities > Drives and folders** adds a USB drive, memory card or any folder with Android's folder picker. Photos lists the photos and videos in it, opens them in the viewer, and copies the ones you select to this phone (Pictures, in a folder named like the one they came from). It reads only the folders you added and never changes anything on a drive.
- **Utilities > Back up photos** copies new photos and videos to a folder or drive you choose. It takes the Camera folder unless you pick others, arranges files by year and month or like on the phone, copies one file at a time into a "Photos backup" folder, reads every copy back to check it and goes on from where it stopped. It never deletes anything from the phone, never writes over a file already there (a clash gets a number), leaves out the Vault and Trash, and waits while photos you chose for the Vault are still being added. It shows "Not backed up yet" and the date of the last backup, and can start when you open the app with the drive in (off until you turn it on).
- **Utilities > Cleanup > Free up space** is the one place Photos takes photos off the phone because they are backed up, and only when you start it. It reads each photo's copy on your USB drive or memory card back in full, compares it with the photo, and offers to move only the photos whose copy matches. Nothing moves until you tap Move and confirm. They go to Trash first, where they wait 30 days and you can put them back; the space comes back when Trash is emptied, and then the copy on the drive is the only copy. Favourites and private folders stay unless you switch that off; photos in your own albums, with tags or with a date you set always stay, and so does anything newer than the age you pick (30 days to start with). Freed up lists what left the phone and where its copy is. Checking never moves anything, and Free up space never runs by itself.
- **Utilities > Back up photos > Cloud library**, with a bucket set up, shows what is in the bucket and puts photos back on the phone. It only reads from your bucket and writes nothing there but one encrypted file for each share link you make, uses mobile data only when you allow it, keeps what you open on the phone, still encrypted, so it opens again without downloading, offline too (it goes by the next time you open the app once a day has passed since you last opened it, a week for photos and videos taken in the last week; at most the size you choose under Saved copies, 2 GB unless you change it; Clear saved copies removes it), shows a file that is on the phone already from the phone's own copy, checks each restored file against the fingerprint the backup recorded before it shows (an entry the index had to rebuild has none: it is checked by the tag of each encrypted part and its length only), and never overwrites a file on the phone (a name that is taken gets a new one). Your provider sees which files are read and when, so which ones you view or restore, and for a video roughly which part you watched.
- **Utilities > Back up photos > Share links**, and Share link in the Cloud library: a link to photos and videos of your bucket that opens on a site of your own (sealed-bucket/spec/WEB_SHARING.md). Choose how long it works (an hour to 7 days, or with a share service of your own up to a year or no end), see the exact moment it stops, then Copy or Share it. Your links are listed with when they end; one made with your share service can be cancelled. The link gives whoever has it the original files, with their names, dates and the place a photo was taken.
- A backup goes only where you point it. Nothing is sent anywhere else. To a bucket, every file and its small preview are encrypted on the phone first, and the recovery code that opens them is shown once and kept only by you (docs/CLOUD_BACKUP.md).

## Formats

Photos uses Android's own decoders and adds none. What a phone can show depends partly on the phone. When a file cannot be shown, Photos says so and offers **Open with another app** and **Share**.

**Photos**

| Format | In Photos |
|---|---|
| JPEG (.jpg, .jpeg), PNG, WebP | Shown. Edits can replace the original |
| Animated WebP, GIF | Play. GIFs get a badge in the grid |
| Animated PNG | First frame only |
| HEIC / HEIF | Shown. 10-bit HEIC from Android 13; on Android 11 and 12 it depends on the phone |
| AVIF | Android 12 and newer |
| BMP, ICO | Shown |
| DNG (RAW) | Shows the preview stored in the file |
| Other RAW (CR2, CR3, NEF, NRW, ARW, RW2, ORF, PEF, SRW, RAF) | Depends on the phone |
| Ultra HDR | Shown as a standard photo, not in HDR |
| Motion Photos | The still, and the moving part plays |
| TIFF, JPEG XL, SVG, PSD | Listed, but Android has no decoder for them: open them with another app |

**Videos**

| Format | In Photos |
|---|---|
| MP4, M4V, MOV, 3GP | Play |
| MPEG-TS, AV1 | Play |
| MKV, WebM (VP9) | Where the phone can decode VP9 (most can) |
| HEVC (H.265) | Where the phone can decode it. 10-bit HEVC needs a phone with a Main10 decoder |
| AVI | Where the phone has an MPEG-4 decoder |
| FLV, MPEG-PS | Depends on the phone |
| WMV / ASF | Not supported |

**Audio** (Utilities > Audio): MP3, M4A, AAC, FLAC, WAV, Ogg, Opus and AMR play. MIDI and WMA do not.

Most of this comes from Android's documentation and tests on the Android emulator. Camera HEIC and AVIF, RAW, JPEG XL, VP9 and 10-bit HEVC still need checks on real phones. The full table is in [docs/FORMATS.md](docs/FORMATS.md).

## Accessibility

- **TalkBack:** every icon button has a name. Each grid tile has actions (select, select a range, share, move to Trash, favourite), so pinch, drag and long-press all have alternatives. A full TalkBack pass on a real phone is still to come.
- **Large text:** Photos follows your phone's text size and has its own on top, up to 200% combined. Text wraps instead of overlapping.
- **Reduced motion:** follows Android's "Remove animations", or set Motion in the app. Movement then snaps and fades stay short.
- **Touch and contrast:** every control is at least 48 dp. Tests check the contrast of every colour scheme.

## Coming next

Not in the app yet:

- **Save space:** turn JPEG photos into smaller HEIC files. In progress.
- **Place names for Trips.** This needs an offline file of place names, which is not included yet. Until then a trip is named after its folder, or called something like "Weekend away".
- **Better People, Smart search and Live Text results.** All three are new and are being tuned on real photos.
- **Checks on real phones:** fingerprint unlock, People on real faces, Smart search speed, Live Text on real photos, TalkBack, camera formats, and Drives and Back up photos with a real USB drive and memory card.
- **A final name** and a store listing.

## Requirements

- Android 11 or newer.
- A phone with a 64-bit ARM processor (arm64), which most recent phones have.
- About 38 MB of space for the app.
- Smart search: about 150 MB more for its model files, plus the small index. Downloading them needs an internet connection once; searching never does.
- Live Text: about 16 MB more for its two model files, downloaded once when you ask, plus the small text index.
- Cut out subject: about 5 MB more for its model file, downloaded once when you ask.

Some parts need a newer Android: media management and AVIF need Android 12, choosing only some photos needs Android 14.

## Privacy in plain words

**What Photos asks for, and why**

| Permission | Why | When |
|---|---|---|
| Photos and videos | To show your library | At first start. On Android 14 and newer you can allow only some photos |
| Photo locations | To show where a photo was taken and to group trips. Places stay in a local index | With photo access |
| Music and audio | Only for Utilities > Audio | The first time you open Audio |
| Media management (optional) | To move, delete and edit without a prompt each time | Offered once. You allow it in Android's settings |
| Fingerprint or face | To open the Vault | No prompt |
| Notifications | To show the progress of a scan, a conversion or a compress, a backup, a restore from a cloud backup, a Free up space check, a copy from a drive or a model download | On Android 13 and newer, when you tap Scan now in People, Smart search or Live Text (or Resume in the last two), Convert in Cleanup > Save space, or Back up now. Each of those runs the same if you say no; only its notification is hidden. Convert to HEIC and Compress on photos you chose, an automatic backup, Back up again, a retry, a restore from a cloud backup, a Free up space check, a copy from a drive and a model download never ask for it; their notification shows only if notifications are allowed |
| Work in the background | To keep a scan, a conversion or a compress, a backup, a restore from a cloud backup, a Free up space check, a copy from a drive or a model download going after you leave the app, with a notification while it runs in the foreground | No prompt |
| Internet | For model downloads you allow, which wait for Wi-Fi unless you allow mobile data, and for a cloud backup you set up and allow, encrypted on this phone first: a backup waits for an unmetered network, or uses mobile data for new items only after you allow it, and reading it back (the cloud library, a restore) uses mobile data only after you allow it, and for the share links you make, through that bucket and, only if you set one up and allow it, a share service of your own | Nothing connects until you tap Download on a sheet, turn on Allow model downloads, or allow a cloud backup bucket or a share service |

**What Photos keeps on the phone**

- A copy of Android's photo list (names, folders, sizes, dates), for a quick start.
- Photo fingerprints (hashes) for Cleanup, and photo locations for Trips.
- Your settings, albums you made, hidden albums, dates you set in Photos only, and recent searches.
- Live Text's index of the text in your photos (plain text, on by default; you can turn it off or delete it).
- The drives and folders you added, where your backup goes (a bucket's address and your key for it, sealed on the phone), and a list of what was already copied (names, sizes and dates, never the photos). The share links you made (sealed, never a file name) and your share site with its owner token (sealed).
- If you turn them on: People's face data (encrypted), the Vault (encrypted), Smart search's model files and index, and any model files you downloaded, with a note of which downloads you allowed.
- Short-lived working copies while something is saved or shared. Backups of originals you replaced are deleted after an hour.

None of it is backed up by Android. Uninstalling Photos removes all of it. The full list is in [PRIVACY.md](PRIVACY.md).

**Share links**

A share link you make in the Cloud library gives whoever has it, and any service that carries it (mail, chat, a keyboard that syncs its clipboard), the original files it holds, with their names and dates and, if a photo or a video holds one, the place it was taken: they can keep them and send the link on. Opening a link shows your bucket's address, name and folder, and your provider sees which shared files are read, when, and from which internet address. Your share service, if you set one up, learns each link's id, the ids of its items and when it ends, and, when a link is opened, which of its items are fetched, when, and the internet addresses of the people who open it; never a file name, a decryption key or a photo. It holds a read-only key of your bucket that can read every encrypted file under the backup's folder but decrypt none of them, and opening a link made with it shows that key's ID. A link made without the service shows your backup key's ID instead (never the application key) and cannot be cancelled early: it works until its end, at most 7 days. Cancelling a link cannot take back a file someone already saved.

**What never happens**

- No connection except a model download you chose, a cloud backup you set up and a share service you set up for share links. No account, no server of ours.
- No cookies in any request. A model download sends no identifier and no photo data. A cloud backup sends your photos and videos with their thumbnails and an index of them, all encrypted on this phone first, and its requests carry the key ID and the folder name (see the top of this page).
- No ads, analytics or crash reports.
- Your faces, the names you give people, your tags and your searches are never sent anywhere. Your photos and videos leave the phone only in a cloud backup you set up, encrypted on this phone first; a share link you make gives whoever has it the originals of what it holds, from that bucket.

Inside the app, **Settings > Privacy** lists every permission (read from Android, not typed in) and every file the app keeps, with its size.

## Getting started

1. **Open Photos.** The welcome screen sums up what it does. Tap to go on.
2. **Allow photo access.** Android asks next. Allow all photos, or on Android 14 and newer, only some. You can change this later in App info.
3. **One question about the smart features.** Smart search, Live Text and Cut out subject use model files that are not inside the app, about 175 MB in all. Photos asks once, on one screen: Download on Wi-Fi, or Not now. Details lists every file, its size, the start of its fingerprint and where it comes from. Nothing downloads before you tap Download on Wi-Fi, and with Not now nothing ever downloads unless you ask for a feature later. A small row at the top of the Photos grid shows the progress. Photos also offers a short tour of a few tips there, once; you can replay it in Settings > About > Take the tour.
4. **Media management (optional, Android 12 and newer).** Android normally asks you to confirm every time an app moves or deletes a photo. Photos offers once to skip that. Choose Allow to open Android's settings, or Not now to keep Android's dialogs. Deleted items go to Trash for 30 days either way. On Android 11 Photos always uses Android's dialogs.
5. **Wait a moment the first time.** Photos reads your library once. Later starts open from its saved index.
6. **Make it yours.** Try a look in Settings > App look. Turn on People in Utilities > People, or Smart search in Settings > Smart search, if you want them (Smart search is already on if you chose Download on Wi-Fi in step 3).

## FAQ

**Does it upload my photos?**
Only if you set up a cloud backup, and then only encrypted copies (and the folder name you type, which your provider can see), to a bucket of your own that you allowed. Photos can connect to the internet to download model files you choose and, only if you set it up and allow it, to back up to a bucket of your own, encrypted on this phone first. It never sends an identifier, and nothing else leaves the phone. A backup request carries the key ID of your bucket's key, in its signature, because your provider needs it to check the request; the application key itself is never sent. The folder name you give the backup is part of the address of each request: your provider sees it and the network on the way does not (the connection is encrypted), but Photos does not encrypt it, so keep anything private out of it. Each share link you make puts one more file in that bucket, encrypted on this phone, and goes only where you copy or send it. Only if you also set up a share service of your own and allow it, Photos sends that service the link's id, the ids of its items and when it ends, never a file name, a decryption key or a photo; each request carries your owner token, so the service knows it is you. There is no account and no server of ours. The other requests are for model files you chose, to huggingface.co or github.com and the download servers they hand the files to. Check App info > Permissions on your phone, and Settings > Privacy in the app.

**Does it back up my photos?**
Only if you set it up. Utilities > Back up photos copies new photos to a USB drive, memory card or folder you choose, or, if you set it up, to a bucket of your own in the cloud (Backblaze B2, Cloudflare R2, Amazon S3 or any S3-compatible service). A cloud backup is encrypted on the phone before it is sent, goes over an unmetered network (usually Wi-Fi), or over mobile data for newly added items only if you allow that, and is off until you allow the exact bucket. Once it is set up it also starts by itself while the phone is charging on Wi-Fi and there are new photos; a switch in Back up photos turns that off. A drive or folder backup sends nothing to the internet. Neither backup deletes anything from the phone. Taking backed-up photos off the phone is a separate step, Utilities > Cleanup > Free up space: it runs only when you start it, moves only photos whose copy on the drive was read back and matched, and moves them to Trash first, where they wait 30 days. Once Trash is emptied the copy on the drive is the only copy, so keep your own second copy of anything that matters.

**Why does it ask for media management (MANAGE_MEDIA)?**
Without it, Android shows a confirmation each time an app moves, deletes or edits a photo. With it, Photos can do that in one tap. It is optional. Deleted items still go to Trash for 30 days.

**Will it delete or change my originals?**
Not unless you ask. Delete moves things to Trash, where they wait 30 days. Edits save as a copy unless you pick Replace original. Replace original, Write to the file and Remove location keep an exact backup first, check the result, and let you undo. Change a photo in place a second time within the hour and Undo still goes back to the original from before the first change. If something else changed the photo in between, the next change of it is written without a new backup (the kept original stays, and that step says it has no Undo), and Undo saves the kept original as a copy next to the photo, so nothing is thrown away; the copy is the original as it was, with any location it holds. A kept original is deleted an hour after the edit was written and checked (an hour after it began, if the app had to finish it at a later start): a timer does it while the app runs and a background job when it does not, so it can be late on a phone that is asleep, and at the next start of the app if the phone was restarted or the app was force stopped. Each further replace of the same photo inside the hour starts the hour again for the original, so an original can be kept longer than an hour after the first edit (an hour after the last replace); a turn or a date written into the file does not restart it. If a change is interrupted (the app is killed, the power goes, the disk is full, the photo cannot be written back), the original is kept until the app can put it back, and so is the new version the change was writing; what the photo holds then is looked at. A start of either, with zeros where a power cut lost part of it, is the app's own write cut short: the original is written back and nothing is saved while the app can still write the photo (after the app alone was stopped); after the phone restarts (a power cut) the app may not write it without asking, media management or not, so the cut-short photo stays and the original is saved next to it as a copy. Anything else is another app's save: it is left as it is and a copy of the photo as it was before the change is saved next to it, with its location. A change an earlier version of the app left unfinished has no copy of the new version to compare with: unless the photo is a start of the original, it is left as it is and the original is saved next to it as a copy. An Undo that is interrupted is finished at the next start: the original from before the edit goes over the photo, or, when the app may not write it without asking (always so after the phone restarts, media management or not) or another app saved the photo since, it is saved next to it as a copy; the kept original goes only after that. A change that cannot be settled keeps the original it holds until it can; when the photo stays unreadable for 30 days a copy of the original is saved and the change is given up. On a phone whose clock was set back, Undo ends at once and the original is deleted at the next start of the app or when it is opened. Moving a photo to the Vault sends the original to Trash only after the encrypted copy is checked.

**What happens if I forget the Vault code?**
If you forget your PIN, use the recovery code you saved when you set up the Vault. If you lose both, nobody can open the Vault, the maker of the app included. There is no reset and no back door. An export file opens with the recovery code or its passphrase.

**Why is the first Smart search scan so long?**
It looks at every photo once and works out what is in it, all on the phone's own processor. By default it only runs while charging. After the first scan, only new photos are looked at.

**Does it work offline?**
Yes. After the model files for Smart search are on the phone, nothing in the app needs a connection. People never does. You can also skip the download and add the files from a folder.

**Can I use it alongside Samsung Gallery?**
Yes. Both read Android's shared photo library, so your folders and photos show up in both. Favourites made in Samsung Gallery appear only if Samsung also saves them to that shared library. Samsung keeps some things inside its own app, such as Secure Folder, its recycle bin and its edit history, and other apps cannot read those.

## Status

- **Early access**, version 0.1.
- The code is in a private repository for now.
- "Photos" is a working name.
- Not on any app store. There is no public download yet.
- Most checks so far ran on the Android emulator. Checks on real phones come next.

## Licence

Photos is under the [PolyForm Strict License 1.0.0](LICENSE). In plain English:

You may:

- use the app and read the code for personal and other noncommercial purposes;
- use it in a charity, school, public research body or government institution.

You may not:

- share copies of the app or the code with others;
- change it, or make new works based on it;
- use it for commercial purposes.

Only the copyright holder, markfoundry, can do those things or give permission. The app comes as is, without warranty. The text in [LICENSE](LICENSE) is what counts; this summary is not a substitute.

### Third-party credits

Photos is built with open-source libraries such as AndroidX and Jetpack Compose, Media3, Coil, Tink, ONNX Runtime and Bouncy Castle. People uses the YuNet and SFace face models from the OpenCV Zoo, Live Text uses PaddleOCR's PP-OCRv4 text models (as ONNX files by RapidOCR), Cut out subject uses U-2-Net small (downloaded on request), and Smart search uses OpenAI's CLIP. They keep their own licences, listed in [NOTICE](NOTICE) with full texts in [licenses/](licenses/). The same list is in the app under Settings > About > Licences.

### Contributing

Not accepting contributions for now. The licence does not allow changes or new works based on the code, so pull requests cannot be taken.

### Contact

Questions or feedback: find markfoundry on GitHub at [github.com/markfoundry](https://github.com/markfoundry).

---

### For developers

Build steps, tests and where the design docs live: [docs/DEVELOPING.md](docs/DEVELOPING.md).
