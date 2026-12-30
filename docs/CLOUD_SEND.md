# Send from the Cloud library

Once Free up space has moved a photo to Trash, the phone no longer has it, so another app's own picker cannot find it. Send hands the photo or
video **itself** to another app from the Cloud library. Share link (CLOUD_BACKUP.md 13.13) sends a web link; Restore copies a file back into
Photos. Send does neither: it makes a copy in the app's cache and opens Android's share sheet over it.

## Where it is

- **The Cloud viewer's toolbar**: Send, between Restore and Info, for the page shown. Off exactly where Restore is off: the item is not in the
  bucket, or the page is covered (PRIVATE-BLUR.md). A private page that was shown can be sent.
- **The Cloud library's selection bar**: Send, beside Share link, for the chosen tiles. On when Restore is on (the list of this visit is complete
  and at least one chosen item is in the bucket).

## What a Send takes

- **Not a covered item.** In the viewer the button is off on a covered page, as Restore's is. In the grid a private tile is blurred, so a private
  item chosen there is left out and the user is told to open it, show it and send it from there. This is stricter than the grid's Restore (which
  takes private items by design, CLOUD_BACKUP.md 13.8): a restore puts the file back in its own folder on this phone, a send gives it to another
  app.
- **The Vault is not looked at.** A photo that was backed up and then moved to the Vault is still in the bucket's list: nothing in the Vault
  touches the backup's ledger or the bucket. Unless its folder is a private one it shows sharp in the Cloud library, and the viewer, Restore,
  Share link and now Send all take it with no lock. Send adds one more way out for such an item; it does not change the rule (owner list).
- **Not an item the last backup check found missing** (`lost`): left out, as Restore leaves it out.
- **One limit**, `CLOUD_SEND_LIMIT` (`ui/cloudlib/CloudSend.kt`): up to **30 items and 500 MB** in one send, and **200 MB** stay free on the phone
  after the copies are made. Over it, nothing is fetched and the sheet says what one send takes and what this one would be.

## How it runs

1. **Checking.** For each item the phone is asked whether the same file is on it (`OriginalOpener.onPhone`, no request). Free space is checked
   before anything is fetched: every copy plus the 200 MB reserve. A photo over 32 MiB is not covered by that number: the reader first opens it
   into its own cache (`cache/cloud-open`, which wants 1 GiB left free) and the copy is then made from there, so for a moment it is on the phone
   twice; when that does not fit the reader says so and the send stops with the free space sentence and what is missing.
2. **The network.** Unmetered by default: the send starts without mobile data allowed. The reader refuses a request on mobile data before it is
   made, and only then the sheet asks, with the most that would be fetched (every item that is not this phone's own, since "Send anyway" starts the send again; what Saved
   copies keeps of them is not fetched, so the words are "Up to"). A send of what the phone or Saved copies already holds asks nothing. "Send
   anyway" allows mobile data for this send only and starts it again. Offline, an item that is neither on this phone nor in Saved copies stops
   the send with one sentence. Nothing is queued and nothing waits for a network.
3. **Getting.** Each original is read through the visit's own read-only reader, the one the viewer shows a page with (`CloudLibrary.originals`):
   a photo whole, a video from its first byte to its last through the source the player reads, every chunk checked as it comes. What Saved copies
   keeps is read from there with no request, and what is fetched is kept there as for any open. The same file on this phone is copied from the phone,
   its original bytes as a share from Photos reads them (`ShareOut.readUri`: with photo-location access the platform does not take the location out).
   The sheet shows one line and a bar over the bytes of the whole send, with Cancel. The screen stays on meanwhile (a visit's reader closes when
   the screen goes off).
4. **Location.** With "Remove location when sharing" on, the location is taken out of each copy in place and the copy is read again, by the same
   code as a share from Photos (`SharePreparer.stripCopy`, `LocationStrip`); the same line says what happened ("Location removed from 1 photo",
   "Location kept on 1 item").
5. **The share sheet.** One item is `ACTION_SEND` with its own type; several are `ACTION_SEND_MULTIPLE` with `image/*`, `video/*` or `*/*`. The
   addresses are the app's file provider's; the read grant is the flag over a clip that names every address (`actions/ShareOut.kt`, which the
   share from Photos now goes through too: the same intent as before plus the clip, which the platform would otherwise make itself).

**All or nothing.** A failure on any item, Cancel, closing the sheet or leaving the app stops the send and deletes every copy made so far.
**Leaving the app** (Home, another app, the screen off: the activity stops) ends a send that has not been handed to the share sheet, whatever it
was doing, and the sheet then says "The app left the screen before the share sheet opened. Nothing was sent." This is the model's own stop
(`CloudSendModel.left`), not the reader's: a copy from the phone, and an item whose read already ended, do not go through the reader, and a page
that was shown is covered again by the time the app is back, so nothing made meanwhile may be offered. The share sheet opens only over what the
model hands over at that moment (`handOver`), and only from a resumed activity (`withResumed`: one that is paused on its way out waits, and
finds the send ended when the pause turns into a stop); from then on leaving keeps the copies, since choosing an app stops this activity too. A stop that
lands during the final move deletes the moved copies as well.
Cancel deletes what was written at once, without waiting for the reader: a video's fetch is cut (its thread is interrupted and its connection
closed); a photo's request in flight cannot be cut through the reader's interface, so it ends by itself (one window, 8 MiB at most) and its bytes
are then written nowhere. A progress line or an end that arrives after Cancel changes nothing on the sheet.

## A backup running beside it

Send only reads the bucket (GET and HEAD). It goes through the library visit's reader, which holds no lock of the backup's engine: it does not ask
`BackupRunning` (the flag a backup holds and a restore waits for), it starts and stops no worker, and it does not touch the upload lanes. The only
thing it shares with a running backup is the network. `CloudSendReadOnlyTest` sends while the flag is held, and checks that the send's code names
none of the engine, the scheduler or the restore queue.

## Files, and when they go

- `cache/cloud-send/cloud-<time>-<n>/<i>/<name>`: a copy while it is written. The file provider does not expose this folder. Deleted when the send
  is ready (it moves), on Cancel, on a failure, and at the next app start (`CloudSendFiles.sweepLeft`): a process that ends mid-way leaves only
  this, in the app's private cache, never offered to another app.
- `cache/share/cloud-<time>-<n>/<i>/<name>`: the whole copies, moved in one step once every one is ready. The other app reads them from here.
  They go by the share folder's day rule (`SharePreparer.cleanOld`: a file over a day old, at any depth, and the folders left empty), which runs
  **each time the app is opened** and at each new send. It is not left to "the next share": a share from Photos runs the rule only with Remove
  location on, and the cut-out's and the log's own clean-up (`CutoutExport.cleanOldShares`) goes one folder deep, which does not reach a send's
  files. A share sheet that is dismissed leaves the copies to the same rule. Android may also clear the cache when the phone is short of space.
- A send never fills the phone: the free space check comes first, and the write itself says "not enough free space" if the phone filled meanwhile.

## For the owner

- **The Vault**: an item backed up before it went into the Vault is reachable with no lock through the Cloud viewer, Restore, Share link and Send.
- **The share sheet's preview**: Android's share sheet draws a preview of what is sent. For a private item that was shown and then sent, that
  preview is another app's window: it is in Recents and can be captured in a screenshot, which the page itself (a secure window) cannot.
- **Location**: with "Remove location when sharing" off, a send keeps the location, from the bucket's copy and from the phone's own alike. That
  is what the setting says; it is listed because a send from the phone's copy read without the original would have dropped it.
- The grid leaves private tiles out of a send (stricter than the grid's Restore). The limit is 30 items, 500 MB, 200 MB left free.
- Cancel cannot cut a photo's request in flight (8 MiB at most); its bytes are discarded.
- Stop using does not delete a send's copies in `cache/share`; they go by the day rule.
- The share sheet lists this app itself as a target, as the share from Photos does.

## What the tests check

- `CloudSendModelTest` (fakes): what a choice takes (private, missing, unknown ids), the mobile data question and its Yes, what Saved copies holds
  left out of it, offline, leaving the app (during a copy from the phone, during a read, ready but not handed over, handed over, at the
  question), a stop during the final move, the limit and its edge, free space and its edge, the phone's own copy used first and its fallback, Cancel mid-video,
  a failure on a later item, a process that ended, the day rule, a share sheet that could not open, location removal.
- `CloudSendReadOnlyTest` (the real `LibraryVisit` over a fake bucket): only GET and HEAD, originals byte for byte, Saved copies not fetched again
  and sent offline, a backup running, and the sentences for a damaged object, a missing one and a bucket that does not answer.
- `CloudSendTextTest`: every sentence, and that each constant is on the list below.

## What was seen on an emulator

`stax_test` (emulator-5556, Android 15), the debug build over the integration harness's bucket (CLOUD_BACKUP.md 13.6: sealed on the phone, the
real reader above a transport that refuses every write), "Remove location when sharing" on.

- **One photo** from the viewer: the toolbar shows Restore, Send, Info, Share link. Send opened Android's sheet ("Sharing image", with its
  preview); Print read the copy and drew it. A read of the same address from adb's shell, which has no grant, was refused.
- **Three photos** from the grid (one the harness's large PNG): "Sharing 3 images"; after choosing Quick Share, `dumpsys activity permissions` listed a
  read grant for each of the three addresses to the receiving app.
- **A private tile chosen with others** was left out ("Send 3 photos" for 4 chosen); chosen alone: "This item is private. Show it first, then
  send it." **A covered page** in the viewer (swiped to): Restore, Send, Info and Share link all off; on the page before it all on.
- **The damaged file** of the harness in a send of three: "One of these does not pass its check..." and no copy left.
- **Cancel mid-way** (the harness's reads slowed): "Getting 2 of 3: 18.3 KB of 52.8 KB" with the bar and Cancel; the first copy was under
  `cache/cloud-send`; right after Cancel the folder was empty, the selection kept, `cache/share` unchanged.
- **Offline** (aeroplane mode): "The phone is offline. Connect to the internet to send these. Nothing was sent." **The bucket down**
  (the harness's switch): "Could not reach the bucket. Nothing was sent." Nothing left in the cache either time.
- **The share sheet dismissed**: the copies stayed in `cache/share`. With their time set two days back, leaving the app and coming back
  removed every one and their folders.
- **The process killed mid-send**: the one whole copy made so far was still under `cache/cloud-send` and `cache/share` was empty; the next
  start removed the folder.
- **Leaving the app** (the review round, the same harness with its reads slowed): Home during "Getting 1 of 2" of two bucket photos, then 14
  seconds away: nothing under `cache/cloud-send` or `cache/share`; back in the app the sheet said "The app left the screen before this was
  ready. Nothing was sent." and no share sheet opened. The same with the first item copied from the phone (its copy was under
  `cache/cloud-send` before Home, gone right after). A send of the phone's own file alone was ready at once, its share sheet opened, and Home
  then left its copy in `cache/share` (handed over). Not seen: Home in the instant a phone copy is being written (too quick to hit by hand:
  JVM test), and a covered page's own case (the same code path).
- **Not seen**: the mobile data question (the emulator is unmetered: JVM tests only), TalkBack itself (its words were read from the
  accessibility tree, and the progress line's spoken words were shortened after this walk: JVM test only), Dot and dark looks, large font, a video longer than one window, a real receiving app such as a messenger.

## What only a phone can confirm

The share sheet itself, the receiving app reading every address of a multiple send, TalkBack's reading of the progress line, and the screen
staying on during a long video.

## Words for sign-off

Buttons and titles:

- Send
- Send 1 photo / Send 1 video / Send 3 photos / Send 2 videos / Send 3 items
- Checking
- Send anyway
- Cancel
- Close

The mobile data question:

- Up to 120 MB over mobile data. Send anyway?

While it runs:

- Getting this photo: 2.1 MB of 4.2 MB
- Getting this video: 48.0 MB of 120 MB
- Getting 2 of 3: 6.0 MB of 12.0 MB
- Keep the app open until the share sheet shows.
- TalkBack: Getting this photo / Getting this video / Getting 2 of 3 (said once for each item; the bar carries the percent)

Refused before anything is fetched:

- One send takes up to 30 items and 500 MB. This one would be 42 items, 1.2 GB. Choose fewer and send again.
- One send takes up to 500 MB, and this video is 600 MB. Restore it to this phone and share it from there. (one item over the size; "this photo" for a photo)
- One send takes up to 500 MB, and this video is 600 MB. It is on this phone: share it from Photos. (the same, when the file is on this phone)
- Not enough free space on this phone to get this ready (needs about 120 MB more). Nothing was sent.
- Not enough free space on this phone to get these ready. Nothing was sent.
- This item is private. Show it first, then send it. (the viewer)
- This item is private. Open it and show it, then send it from there. (the grid)
- These items are private. Open one and show it, then send it from there.
- None of these can be sent.
- This file is not in the bucket any more. (the viewer's existing sentence)

Said with the share sheet (a toast):

- 1 private item was left out. Open it and show it to send it.
- 2 private items were left out. Open one and show it to send it.
- Location removed from 1 photo / Location kept on 1 item (the existing lines of a share from Photos)

A send that stopped:

- The phone is offline. Connect to the internet to send this. Nothing was sent.
- The phone is offline. Connect to the internet to send these. Nothing was sent.
- Could not reach the bucket. Nothing was sent.
- The app left the screen before the share sheet opened. Nothing was sent.
- The bucket cannot be used now. Open Back up to see why. Nothing was sent.
- This does not open with the recovery code on this phone: the bucket holds another backup. Nothing was sent.
- This copy does not pass its check. It may be damaged, or not from this backup. Nothing was sent.
- One of these does not pass its check. It may be damaged, or not from this backup. Nothing was sent.
- This file is not in the bucket any more. Nothing was sent.
- One of these is not in the bucket any more. Nothing was sent.
- This bucket's answers cannot be used to open files. Nothing was sent.
- The share sheet could not be opened. Nothing was sent.
- For the key, connections turned off and the other reasons the bucket refuses: the backup's own title for the reason, then "Nothing was sent."

Settings > Privacy, the Temporary copies summary (one clause changed):

- Some stay longer, such as a shared copy until the next time you open the app once it is a day old, ...

Settings > Privacy > what is stored, and the same two rows of PRIVACY.md:

- share: Copies made to share without location, or a cut-out PNG, or the log file, or what Send from the cloud backup got ready, decrypted; any
  over a day old is removed the next time you open the app, and Clear log removes the log's
- cloud-send: A photo or video while Send from the cloud backup gets it ready, decrypted; deleted when it is ready, on Cancel, on a failure and at
  the next start
