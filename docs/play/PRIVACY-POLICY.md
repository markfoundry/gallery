# Privacy policy

This is the text to publish at the privacy policy URL. Replace every `<...>` placeholder before it goes live. It is written to match what the app really does (read from the code and from `PRIVACY.md`, `docs/models.md` section 10 and the manifest on main b309490; the cloud backup from `docs/CLOUD_BACKUP.md`, and the notifications and background work from the code, on 28 Dec 2026). If the app changes, change this page first, then `site/privacy.html` (a test compares the two).

Placeholders to fill:

| Placeholder | What goes there |
|---|---|
| `<app name>` | The store name the owner picks (the working name is "Photos") |
| `<developer name>` | The developer name exactly as it shows on the Play listing |
| `<support email>` | A mailbox you read. Play shows it on the listing too |
| `<effective date>` | The day this version goes live |

Text starts below the line. The same text, styled, is in `site/privacy.html`.

---

# Privacy policy for <app name>

Effective <effective date>. App by <developer name>.

## The short version

- <app name> keeps your photos on your phone, and sends copies only to cloud storage of your own if you set up a cloud backup. It has no account, no ads and no analytics.
- <app name> does not collect your data. It has no server of its own, so none of your data comes to us.
- The app can connect to the internet for three reasons, all only when you choose. One is to download model files, so that features like Smart search can run on your phone; it sends none of your photos or data when it does. The other is a cloud backup that you set up yourself: your photos and videos are encrypted on your phone, with a code only you hold, and sent on an unmetered network (usually Wi-Fi), or on mobile data for newly added items only if you allow that, to cloud storage you own at a provider you chose. We never receive them and cannot read them. Each backup request carries the key ID of your cloud's key, because the provider needs it to check the request; the application key itself is never sent. The folder name you give the backup is part of the address of each request, so the provider sees it (the network on the way does not: the connection is encrypted) and the app does not encrypt it. Keep anything private out of the folder name. The same backup is read back from your cloud when you browse it or restore from it; that sends nothing anywhere else. The third is the share links you make from that backup: each adds one more encrypted file to that cloud and gives whoever has the link the original files it holds; only if you also set up a share service of your own and allow it, the app sends that service the link's id, the ids of its items and when it ends.
- What the app makes (indexes, settings, face groups, the Vault) is kept in the app's private storage on your phone, and a log of what it did in the app's own folder on shared storage. Android does not back it up, and uninstalling the app removes it. A cloud backup you set up is the one exception: besides the files it copies, it sends their thumbnails and an index of them (names, folders on the phone, file types, sizes, dates, dimensions, a fingerprint of each file, and whether its folder is one you blur), all encrypted on your phone first, and the cloud's address and the folder name you give it.

## What the app can see on your phone

The app asks Android for these. You can see and change each one in Android Settings > Apps > <app name> > Permissions.

| Permission | What it is used for | When it is asked |
|---|---|---|
| Photos and videos | To show your library. On Android 14 and newer you can allow only some photos | At first start |
| Photo locations | To read where a photo was taken, for the Map and Trips. Places stay in an index on your phone | With photo access |
| Media management (optional) | To move, delete and edit photos without Android asking each time. Deleted items still go to Trash first | Offered once. You allow it in Android settings, or not |
| Fingerprint or face unlock | To open the Vault. The app never sees your fingerprint or face. Android does the check and tells the app yes or no | When you set up the Vault |
| Notifications | To show the progress of a scan, a conversion or a compress, a backup, a restore from a cloud backup, a Free up space check, a copy from a drive or a model download | On Android 13 and newer, when you tap Scan now in People, Smart search or Live Text (or Resume in the last two), Convert in Cleanup > Save space, or Back up now. Each of those runs the same if you say no; only its notification is hidden. Convert to HEIC and Compress on photos you chose, an automatic backup, Back up again, a retry, a restore from a cloud backup, a Free up space check, a copy from a drive and a model download never ask for it; their notification shows only if notifications are allowed |
| Run in the background | To keep a scan, a conversion or a compress, a backup, a restore from a cloud backup, a Free up space check, a copy from a drive or a model download going after you leave the app, with a notification while it runs in the foreground | No prompt |
| Internet | To download the model files described below, and, only if you set it up, for a cloud backup to storage of your own and the share links you make from it | Nothing connects until you allow a download or a cloud backup, or a share service for share links |

## What the app keeps on your phone

All of this, except the log file, is in the app's private storage. Other apps cannot read any of it. Android's cloud backup and phone-to-phone transfer are turned off for it.

- **Indexes.** A copy of Android's photo list (names, folders, sizes, dates) for a quick start. Fingerprints (hashes) of photos, for finding duplicates and similar shots. The camera make, model and lens read from photos, for Stats. Where photos were taken, for the Map and Trips.
- **Your choices.** Settings, pinned and hidden albums, albums you make, dates you set inside the app only, tags, star ratings and colour labels, recent searches, folders you blur.
- **Smart search (only if you turn it on).** The model files, and an index of 512 numbers per photo that describe what is in it. They are made on your phone.
- **People (only if you turn it on).** See "Faces" below.
- **Vault (only if you set it up).** See "The Vault" below.
- **Share links (only if you make one).** The list of links you made (each whole link, when it was made and ends, how many photos and videos it holds, never a file name), encrypted, and your share site's address and owner token, sealed with a key held in the Android Keystore. Stop using this cloud removes both.
- **A log file (on unless you turn it off).** What the app did, one line each: counts, ids and reasons, never a file, folder or place name, a path, an address or text read from a photo. It keeps the last 2 MB, in the app's own folder on shared storage (Android/data), which a computer connected over USB can read. The app never sends it anywhere: Share log hands a copy to the app you pick, only when you tap it. Clear log, under Settings > Privacy > Log file, deletes it, and turning Keep a log file off stops it.
- **Short-lived working files.** Copies made while you share, edit, convert or move a photo. Backups of originals you replaced, so Undo works. These are deleted after an hour, at the next start, or when the job ends.

Settings > Privacy in the app lists every file with its size.

## What stays on your phone

Your face data, the names you give people, your tags, ratings and searches are never sent anywhere. Your settings stay on the phone too, except what a cloud backup needs to reach your cloud: its address, its name and the folder name you give it. Your photos and videos, with what is inside them such as the place they were taken, leave the phone only in a cloud backup you set up, to cloud storage of your own. It carries, encrypted on your phone first: each photo and video, their thumbnails, and an index of them (names, folders on the phone, file types, sizes, dates, dimensions, a fingerprint of each file, and whether its folder is one you blur). See "Network use: cloud backup" below. The app has no account, no sign-in and no server of ours.

When you use Share, the file you pick goes to the app you pick, as with any Android app. The app removes the photo's location from the shared copy by default. You can change that in Settings. A share link is different: it gives the original files from your cloud, the place they were taken included (see "Network use: share links" below).

## Network use: model downloads

Some features need AI model files that are too big to put inside the app. The app downloads them after you say yes.

- **You decide first.** Nothing downloads until you tap Download on a sheet that names the files, their sizes, where they come from and what is sent, or on the one first-start screen that asks about all three sets of files together (with the same facts one tap away under Details), or you turn on Allow model downloads in Settings > Privacy. Turning that off again withdraws your permission and stops anything running.
- **Where from.** `huggingface.co` and the download servers it hands over to (under `hf.co` and `huggingface.co`), and `github.com` with its release servers `objects.githubusercontent.com` and `release-assets.githubusercontent.com`. Any other address is refused.
- **What is downloaded.** The Smart search model (OpenAI CLIP ViT-B/32, about 150 MB, MIT licence). The Live Text model (PP-OCRv4 by RapidOCR, about 15 MB, Apache 2.0). The Cutout model (u2netp, 4.6 MB, Apache 2.0). All three come the same way, after you say yes: on the first-start screen that asks about all three, or when you turn on or use the feature that needs them. The two face models for People are inside the app and are not downloaded.
- **What is sent.** A plain request for the file, over an encrypted https connection. It carries the file name in the address, a fixed user agent (`Photos-model-download`), and, when a download is resumed, a range of the file and the file's own version tag. It carries no cookie, no account, no identifier of you or your phone, and nothing about your photos.
- **What the host can see.** Like any website, Hugging Face and GitHub can see your phone's IP address and which file you asked for. Their own privacy policies apply to that: <https://huggingface.co/privacy> and <https://docs.github.com/en/site-policy/privacy-policies/github-general-privacy-statement>. <developer name> does not receive that information.
- **What is checked.** Each file must match an exact size and SHA-256 fingerprint built into the app. Any other file is deleted and nothing is installed.
- **When.** On Wi-Fi unless you allow mobile data, and not while the battery is low. A download shows a notification and you can pause or cancel it.
- **After that.** The model runs on your phone with no connection.

## Network use: cloud backup

Utilities > Back up photos can copy your photos and videos to cloud storage of your own, at Backblaze B2, Cloudflare R2, Amazon S3 or another S3-compatible service. It is off until you set it up.

- **You decide first.** Nothing is sent until you fill in your cloud's details and allow that exact address and bucket name on a sheet that says what is sent. A changed address or bucket name asks again.
- **When.** A backup to the cloud starts by itself while the phone is charging on an unmetered network (usually Wi-Fi) and there are new photos or videos: the app looks about every six hours and soon after new ones arrive. If you turn on "Back up new items on mobile data", which is off until you allow it on its own sheet, photos and videos added after that are also sent over mobile data when there is no Wi-Fi, up to a limit a day that you choose and never while roaming. This is on from the moment you set the cloud backup up, and the switch "Back up automatically while charging on Wi-Fi" in Back up photos turns it off; then a backup starts only when you tap Back up now, or Back up on photos you selected. A run goes on by itself after Android or the phone stopped it (a lost network or charger, a time limit), and when the cloud could not be reached it tries again up to six times within an hour. A run you start with Back up now waits for an unmetered network and, unless you turn that off, for the charger. After you tap Stop the app does not start a backup by itself for a day.
- **Where to.** Only the address and bucket name you allowed, over an encrypted https connection. Any other address, plain http and redirects are refused.
- **What is sent, encrypted on your phone first.** Each photo and video, with what is inside the file such as the place it was taken; a thumbnail of each when Android can make one (about 320 pixels; a frame for a video); and an index of them: names, folders on the phone, file types, sizes, dates, dimensions, a fingerprint (SHA-256) of each file, and whether its folder is one you blur. They are locked with the backup's own key, which the phone keeps sealed and the cloud gets only locked by your recovery code. The code is shown to you when you set the backup up (and again under Show the recovery code, after your screen lock) and never leaves the phone. Your cloud also gets one small file in plain text with the backup's format version and a check value made from the code, which cannot be turned back into it.
- **What your provider can see.** The key ID and the folder name (see the short version above), how many files there are, the exact size of each and when each was written, and, like any server, your phone's IP address. It cannot read the photos, the thumbnails or the index. The application key and the recovery code are never sent.
- **Reading it back.** Utilities > Back up photos > Cloud library shows what is in your cloud and can put photos back on your phone. It reads from the cloud you allowed (the encrypted list, a thumbnail for each tile on screen, a photo or video you open, and the files of a restore you start) and uses mobile data only when you allow it. It writes there only when you ask: one encrypted file for each share link you make, and, when you confirm Delete from cloud, a small marker file and lines in the cloud's list of deleted items, and it erases the stored versions of the items you chose once they are due. What you open is kept on this phone, still encrypted as it came from the cloud, so it opens again without downloading, offline too: it goes by the next time you open the app once 24 hours have passed since you last opened it (7 days for photos and videos taken in the last week), the copies take at most the size you choose (2 GB unless you change it) and never so much that the phone has less than 1 GB free, and Clear saved copies removes them. A file that is on your phone already is shown from the phone's own copy. A restored file is checked against the fingerprint the backup recorded before it shows in your library (an entry the index had to rebuild has none: it is checked by the tag of each encrypted part and by its length only), and nothing on the phone is overwritten. Your provider can see which files are read and when, so which ones you view or restore, and for a video which parts, so roughly which part you watched.
- **Who holds it.** The provider you chose keeps what is in your cloud, under its own terms and privacy policy. <developer name> does not receive it and cannot read it.
- **Stopping.** Utilities > Back up photos > Stop using this cloud makes the app forget the cloud, its key, the recovery code, its notes of what was copied, the cloud library's saved list, thumbnails and saved copies, and the list of share links with the share site, on this phone, and stops a restore that has not finished (what it put back stays; the hidden files it had not finished writing are deleted). Stopping deletes nothing in the cloud, and deleting a photo on the phone deletes nothing there either. The app erases files in your cloud only when you ask for it: you choose items in the Cloud library and confirm Delete from cloud. They are then kept for 30 days, and you can put them back in that time. Nothing is erased before the 30 days are over unless you choose Erase now for an item. To remove everything, use your provider's own tools.

## Network use: share links

From the cloud library you can make a link to photos and videos in your cloud. It opens on a site of your own, the viewer you deploy, and the app makes one only when you ask.

- **What a link gives, and to whom.** A share link you make in the Cloud library gives whoever has it, and any service that carries it (mail, chat, a keyboard that syncs its clipboard), the original files it holds, with their names and dates and, if a photo or a video holds one, the place it was taken: they can keep them and send the link on. Opening a link shows your cloud's address, name and folder, and your provider sees which shared files are read, when, and from which internet address. Your share service, if you set one up, learns each link's id, the ids of its items and when it ends, and, when a link is opened, which of its items are fetched, when, and the internet addresses of the people who open it; never a file name, a decryption key or a photo. It holds a read-only key of your cloud that can read every encrypted file under the backup's folder but decrypt none of them, and opening a link made with it shows that key's ID. A link made without the service shows your backup key's ID instead (never the application key) and cannot be cancelled early: it works until its end, at most 7 days. Cancelling a link cannot take back a file someone already saved.
- **What the app sends.** Making a link reads the headers of the chosen files from your cloud and writes one file there, encrypted with a key that is only in the link and in the phone's sealed list of links. A link made without a share service is signed on your phone with your cloud's key and makes no request to your site. Only if you set up a share service of your own and allow its exact address, on a sheet that says what is sent, the app sends it the link's id, the ids of its items and when it ends, with your owner token, over an encrypted https connection to that address only; never a file name, a decryption key or a photo. Turning it off stops the next request, and a changed address asks again.
- **Who holds it.** Your share service runs in a cloud account of your own, under that provider's terms. <developer name> does not receive any of it.
- **Stopping.** Utilities > Back up photos > Share links > Cancel link stops a link made with your share service from working for anyone who opens it from now on, and Cancel all links does the same for every link it made; a page that is already open may keep working for a few minutes. A link made without it cannot be cancelled early and works until its end, at most 7 days. Stop using this cloud deletes the list of links and the share site from your phone, but does not end the links. After it, this phone can no longer cancel the links made with your share service one by one; Cancel all links still ends them once you set up the cloud and its share site again, and until then they work until they end.

Apart from these downloads, the cloud backup and its share links, nothing in the app uses the network: no analytics, no crash reports, no update checks, no ads, no links that load web pages inside the app.

One note about something the app does not control. Android's emoji library may ask the phone's own font provider (on most phones, Google Play services) for a current emoji font. That request is made by Android and the font provider, not by this app, and it hands over nothing of yours.

## Faces (People)

People is **off until you turn it on**. When it is on:

- The app finds faces in your photos and groups similar ones. This happens on your phone with two small models that are inside the app.
- For each face it stores a list of numbers (a "face vector") and the position of the face, in the app's private storage. Each face vector and each name you give is encrypted with a key held in the Android Keystore.
- Nothing about faces is sent anywhere. <developer name> cannot see it.
- Videos, Trash, hidden albums and the Vault are not scanned. The app does not guess age, gender or mood.
- You can delete all face data in one step: People settings > Delete all face data. Turning People off does the same. Uninstalling the app or clearing its storage also removes it.
- Face data is kept until you delete it or remove the app.

Some places have laws about face and biometric data. The face data in this app stays on your own phone and is never given to <developer name> or anyone else, but if you live where such a law applies and you are not comfortable, leave People off. It is off by default.

## The Vault

The Vault is a locked place for photos and videos you want out of the main library.

- Items you move in are encrypted on your phone and leave your library. The original goes to Trash only after the encrypted copy has been checked.
- You open it with a 6-digit PIN or, if you choose, your fingerprint or face. A recovery code is shown once when you set it up.
- There is no way to recover the Vault without your PIN or recovery code. <developer name> cannot reset it.
- If you uninstall the app, clear its data or reset the phone, the Vault is deleted. An export file you make is the only copy you control. Export files are encrypted. You choose where they are saved, and they stay there if you uninstall the app.

## Location data

Photos can carry the place they were taken. With the photo-location permission the app reads that place from your own photos, keeps it in an index on your phone, and uses it for the Map and Trips. The app sends it nowhere itself. It is inside each photo's file, so a cloud backup you set up carries it, encrypted with the file. Sharing removes it from the shared copy by default; a share link does not, since it gives the original file.

## Children

<app name> is a general tool for everyone. It is not made for children, and it does not knowingly collect any data from anyone, children included, because it collects no data.

## Your choices and how to delete everything

| What | Where |
|---|---|
| Face data and names | People settings > Delete all face data |
| Smart search index | Settings > Smart search > Delete the index |
| Downloaded model files | Settings > Privacy > Downloaded models > Delete, or Settings > Smart search > Remove model files |
| Permission to download models | Settings > Privacy > Allow model downloads: off |
| Recent searches | Settings > Privacy > Clear recent searches |
| The log file | Settings > Privacy > Log file > Clear log |
| The Vault | Vault settings > Delete Vault |
| A cloud backup | Utilities > Back up photos > Stop using this cloud: the app forgets the cloud, its key and the recovery code on this phone. Stopping deletes nothing in the cloud, and after it the app erases nothing there: a delete that was not sent yet is dropped, and items you deleted that are not erased yet stay stored unless another phone or computer that uses this cloud erases them. To have the app erase items, use Delete from cloud in the Cloud library and keep using the cloud until they are erased (30 days or more, with a key that can delete files). After you stop, remove what is left with your provider's own tools |
| A share link | Utilities > Back up photos > Share links > Cancel link, for a live link made with your share service (Cancel all links ends every link it made). A link made without it cannot be cancelled early and works until its end, at most 7 days. Remove from list takes a link off this phone only |
| Everything the app keeps | Android Settings > Apps > <app name> > Storage > Clear storage, or uninstall the app |

Clearing storage or uninstalling does not touch your photos in the shared library, export and backup files you saved elsewhere, or the copies in a cloud backup. It does remove that backup's key and recovery code from the phone: only the code you wrote down opens the backup then.

Because <developer name> holds none of your data, there is nothing to look up, correct or send back on request. If you still want to ask, write to <support email>.

## Third parties

The app has no analytics, ads or crash reporting, and the libraries inside it run on your phone; their licences are listed in the app under Settings > About > Licences. Your phone talks to outside parties in three cases only: the file hosts above, when you download a model, the storage provider you chose, when a cloud backup you set up runs, and a share service of your own, only if you set one up for share links. That provider receives your backup encrypted (see "Network use: cloud backup"), and the share service learns what "Network use: share links" says. The people you give a share link to get the original files it holds.

## Changes

If this policy changes, the new version goes on this page with a new effective date, before the app version that needs it is released. Earlier versions are available on request at <support email>.

## Contact

<support email>
