# App icon

The icon is **Bloom sunrise**, tile Ink, bloom Afterglow: a bloom of five leaves, all turned the same way, in five hues (amber, coral, rose, lilac, sky) rising over a persimmon hill on an ink tile. Persimmon `#CC4A1E` is the app's accent and the hill carries it, so the icon and the UI share one colour.

**Final.** Bloom sunrise, Ink / Afterglow (`tools/icon3d/apply.sh 6 round5 Ink Afterglow`) was a trial from 26 Dec 2026 and is now the icon. The brand kit in `docs/brand/`, the site (its header, its favicon and `logo.png`) and the top of Settings > About draw it. The sections "Why it looks like this" and "The pick and its scores" describe the Leaf bloom, the icon before it, kept as the record of how the grammar was reached; Bloom sunrise uses the same turning-leaf construction, smaller, and adds the hill. To go back to the Leaf bloom: `tools/icon3d/apply.sh 1 round5 Persimmon White`, then set the same three names in `enum Brand` in `tools/icon3d/round5.swift` and run `tools/icon3d/round5.sh`.

Full decision record, with every score and every alternative: `docs/brand/ROUND5.md`. Brand kit: `docs/brand/README.md`.

The app has two launcher icons, the dark one above and a light sibling, and Settings > Theme and colour > App icon chooses (Dark, Light, or Match phone theme): see "Light and dark" below.

## Why it looks like this

Four earlier rounds were rejected. The fifth started from what the large phone makers ship for their gallery and photos apps, and wrote down the grammar those icons share:

1. One metaphor in one to three kinds of shape. No scene, no stack of objects, no texture, no outline, no shadow on the glyph.
2. Two genres: a bloom (equal petals round one centre) or a landscape glyph (hills or peaks and one round sun).
3. A tile in one hue family with a wide, smooth gradient, or a near-white tile with a coloured glyph.
4. Exact geometry: arcs of circles, equal angles.
5. It reads at 48 px and as a one-colour mask.

The Leaf bloom follows that grammar and keeps its own shape:

- Five leaves, 72 degrees apart. Each leaf is two circular arcs of different radius, joined by two small arcs, so one side is fuller than the other and the bloom turns. The tip sits 26 degrees ahead of the root.
- The leaves do not meet. The centre stays open and five-sided. There is no centre dot.
- The tile runs from `#F58B45` at the top left through `#D9531F` to `#AE3610` at the bottom right, with a very faint lift at the top left. The leaves are white with a slightly warm root.
- The themed (one-colour) icon is the same five leaves, written from the same paths.

## The pick and its scores

Round 5 drew six marks, the owner kept four, and each of the four was opened up to 35 tiles and up to 19 glyph colourings (2,555 pairs). Every pair was measured for contrast, checked for distance from known icons, and scored out of 100 on seven criteria (legibility at 24 and 48 px, hold on light and dark wallpaper, themed icon, distance, craft, fit with the app, ownability).

| | |
| --- | --- |
| Pair | icon 1 / tile Persimmon / glyph White |
| Contrast, glyph to tile | 3.6:1 |
| Playbook checklist (round-5 first pass) | 21 of 21 applicable items |
| Score | 86 of 100, 10th of 560 unflagged pairs of icon 1 |
| Glyph reach | 25.5 dp from the centre (limit 33 dp) |
| Weakest point | It is the nearest of the picks to a known icon: another maker's white flower on a warm tile. Shape (five pointed turning leaves, open centre) and colour (orange only, no pink or magenta) differ; motif and layout do not. |

It is not the highest raw score. A solid seven-blade mark scored higher and was passed over because it can read as a shutter or a settings cog. That mark and the other picks stay one command away (see below).

## Files

| File | What it is |
| --- | --- |
| `app/src/main/res/mipmap-anydpi/ic_launcher.xml` | Adaptive icon: background, foreground, monochrome. The dark icon, the default; the manifest has no round icon |
| `app/src/main/res/drawable-nodpi/ic_launcher_background.webp` | The tile, 432 px, lossless WebP, opaque |
| `app/src/main/res/drawable-nodpi/ic_launcher_foreground.webp` | The leaves on transparent, 432 px, lossless WebP |
| `app/src/main/res/drawable/ic_launcher_monochrome.xml` | Themed layer, a generated vector. Shared by the dark and the light icon |
| `app/src/main/res/mipmap-anydpi/ic_launcher_light.xml` | The light icon (section "Light and dark"): its own tile and bloom layers, the shared themed layer |
| `app/src/main/res/drawable-nodpi/ic_launcher_light_background.webp`, `ic_launcher_light_foreground.webp` | The light icon's layers, 432 px, lossless WebP |
| `docs/brand/icon-512.png` | Store image: 512 px, RGBA with alpha 255, full square, no rounding |
| `docs/brand/icon-masks.png` | The icon under seven masks, three wallpapers, four sizes, and themed |
| `docs/brand/` | The brand kit |
| `site/index.html`, `site/favicon.png`, `site/logo.png` | The site draws the mark inline as a vector and carries the favicon inline |

## How to regenerate

Needs macOS with `swiftc` and `cwebp`. Nothing is downloaded. Scratch files go to `tmp/r5` (untracked).

```
tools/icon3d/apply.sh 6 round5 Ink Afterglow     # icon layers, themed layer, icon-512.png, icon-masks.png
tools/icon3d/round5.sh "Photos"                  # brand kit, site favicon and logo, the mark and favicon inside site/index.html, the round5 layer sets
python3 tools/icon3d/round5-picker.py            # docs/brand/round5-colour-picker.html
tmp/r5/round5 check app/src/main/res/drawable-nodpi tmp/r5/check.png   # the shipped layers under masks at 432 to 24 px
tools/icon3d/light.sh                            # the LIGHT icon's two layers (Day / Daybreak), see "Light and dark"
```

To switch to another pick: open `docs/brand/round5-colour-picker.html`, choose, press "Copy my pick", and run `tools/icon3d/apply.sh <icon> round5 "<tile>" "<glyph>"`. Then set the same three names in `enum Brand` in `tools/icon3d/round5.swift` and run `tools/icon3d/round5.sh` so the kit follows. Pairs with a red "too close" badge in the picker must not be applied; the script does not stop you.

The site's inline mark and favicon are copied from `docs/brand/mark.svg` and `site/favicon.png` into `site/index.html` by `tools/icon3d/site_inline.py`, which `round5.sh` runs last (the page's content policy allows only inline images).

Everything is drawn in `tools/icon3d/round5.swift` with CoreGraphics from circular arcs and straight lines, in the 108 dp adaptive canvas. The launcher shows the centre 72 dp. The type on the kit is the system font.

## Light and dark

The app has two launcher icons, and the owner chooses (Settings > Theme and colour > App icon):

| Choice | Icon |
| --- | --- |
| Dark (the default) | Bloom sunrise, tile Ink, bloom Afterglow: the icon above |
| Light | The same bloom and hill on tile Day, bloom Daybreak (`ROUND5.md` section 7, pair B2, the sibling of A2) |
| Match phone theme | Dark while the phone is in dark mode, Light while it is in light mode |

"Match phone theme" follows the PHONE's dark mode (the activity's `uiMode` night bit), not the app's own Theme setting: a phone in dark mode with the app set to Light still gets the dark icon, because the home screen around it is dark. No look or style changes the icon.

**How it works.** Android has no automatic light and dark launcher icon. The manifest has two `<activity-alias>` launcher entries of `MainActivity`, `.LauncherDark` (enabled) and `.LauncherLight` (`enabled="false"`), and `MainActivity` itself has no launcher filter. Exactly one is enabled. `icon/AppIconPolicy` picks the entry for a choice and the phone's theme; `icon/AppIconSwitcher` makes it the enabled one with `PackageManager.setComponentEnabledSetting(..., DONT_KILL_APP)`: it enables the target first and disables the other after it (the app is never without an entry; on Android 13 and later the two writes are ONE call, `setComponentEnabledSettings`, so one change broadcast, and on 11 and 12 two calls with the enable first), says DONT_KILL_APP on every write, makes no call when the state is already right, runs on its own worker thread, and never throws (a refusal is logged by class and place, no text).

**When it runs: only when the user has left the app, and nothing would be lost.** `MainActivity` writes down the entry the setting and the phone's theme want (from composition; `uiMode` is in `configChanges`, so a theme change reaches it without a restart) and applies it in `onStop`. It cannot be done while the app is in front: on Android 15 (emulator) disabling the entry that started the running task makes Android remove that whole task, `DONT_KILL_APP` or not (the process stays, the screen goes to the home screen, and anything the app opened in that task goes with it). A first version that switched at the start and on every change did exactly that: tapping "Match phone theme" threw the app to the launcher. And a stop is not always the user leaving. So `AppIconPolicy.mayApplyOnStop` asks, cheapest first, and any "no" leaves the switch pending (the next stop that is a real leave applies it):

1. Is the activity only being recreated? No.
2. Is work running that dies with the task (`IconSwitchHold`, below)? No.
3. Did the app hand the user to another activity (`MainActivity` overrides `startActivityForResult` and `startIntentSenderForResult`, which every `startActivity`, Compose result launcher and system dialog goes through, and sets `handedOff`; cleared when the activity RESUMES, and never when it starts)? No. Not on start because `onStart` also runs when the user comes back to the task while the share sheet or chooser the app opened is still on top (a translucent chooser leaves the activity started and never resumed): a flag cleared there let a later pick of a target that opens its own task stop the activity with the flag clear and switch, which removed the gallery's task. This holds even when that activity is in a task of its own, where `MainActivity` is the top of its own task and a look at the task would pass it. The three chooser calls (share, cut-out share, share text) used to start a new task, which is exactly that case: sharing a photo with a change pending removed the gallery's task. They no longer do, and a test fails on `FLAG_ACTIVITY_NEW_TASK` anywhere but `AppLaunch`.
4. Is the activity finishing (the user backed out)? Yes: the task ends anyway.
5. Is the screen off (`PowerManager.isInteractive`)? No. Is a call ringing or going (`AudioManager.mode` is not NORMAL; no permission needed)? No.
6. Is the activity on top of its own task `MainActivity` itself (`ActivityManager.appTasks`)? Then yes. A picker or share sheet in the task is on top: no. When the task cannot be read: no.
7. A yes does not switch yet: it schedules the switch for `GRACE_MS` (3 s) later. ANY activity of the app starting drops it: `GalleryApp` registers one `ActivityLifecycleCallbacks` whose `onActivityStarted` cancels the pending switch, so it is not only `MainActivity` coming back (a photo opened from another app starts `OpenWithActivity`, in a task of its own, and the timer would otherwise run under it). When the time is up it is made only if nothing started and no hold was taken and no call is going in the meantime, and the write asks the same question again on the switch thread, inside the lock, right before it calls the package manager (the app coming back, a hold or a call can land while the write waits in the queue behind other work). A write cancelled there writes nothing and settles nothing, so the next real leave asks again. Why: on Android 15 the task is removed about a second AFTER the write, not with it (emulator, `logcat -b events`: stop at 46.23, "launcher icon is now DARK" at 46.27, `wm_finish_activity ... disabled-package` at 47.26, task removed at 48.24). Pressing Home and coming straight back in that second used to throw the user out of the app a second after they returned. With the grace, a return within 3 s of leaving changes nothing at all.

Steps 1 to 6 are read in that order, each fact only when asked, so the three system calls (screen, audio, task) come last and not at all when an earlier fact already decided. After the first successful switch the process remembers the entry: a stop on a phone already on the wished entry returns before any fact is read, so the default Dark makes no system call at a stop once it is settled (the first stop of a process reads the two entry states once, writes nothing, and settles). Unit tests pin the order, the counts and every one of these (`AppIconPolicyTest`, `AppIconSwitcherTest`, `LauncherGlueTest`); a test fails if the switcher is called from anywhere but `MainActivity.onStop` (the one switch) and `GalleryApp.onCreate` (the one registration that drops a pending one).

**What holds the switch.** `IconSwitchHold` is a set of tokens: each `take` is its own hold, released once (a double release can never free someone else's). While any is taken the switch stays pending. Taken by: the whole editor route (`HoldIconSwitch("editor")`: the edit history, a slider or markup stroke in progress, a save, a replace and "Restore original" all live in it; held for the route, not only for a save, because the unsaved parts have no single flag to read), the whole cut-out screen (the model run, the PNG write and the share), the share's preparing step (`MediaActions.share`, until its job ends), `copyTo`, `moveTo` and `transferAll` to a folder, the date write (`DateEditDialog`: several photos, with progress and Cancel), removing a photo's location (`removeLocationAndSay`: the write and each of its two Undo writes, not the snackbar between them), the Undo of a replace from the snackbar once the editor is closed (`ReplaceMessages`: the editor's own hold ended with the editor) the whole Undo of a conversion or a compress (`SingleEngine.undo`: held because it can need the system's Restore dialog, to take the JPGs out of Trash, and its write dialog, to put back an original a compress replaced, and only the activity can show them. A compress and the replace inside it are not held, by the process-wide rule below, although that replace can ask for the same dialog; that exposure is open), and any Vault task (`VaultController.launchTask`). Work in a process-wide scope or in WorkManager is not held, because the process outlives the task: bulk trash, restore, delete and favourite (`MediaActions.SCOPE`), rotate (`ROTATE_FLIGHT`), backup, convert and compress (their workers), scans and model downloads (workers), drive copies. The editor's `replace` also had a bug found on the way: when the screen went away mid-replace its `finally` threw before deleting the render folder; it now cleans up under `NonCancellable` (`finishReplace`), and that without a dispatcher change: `NonCancellable + Dispatchers.IO` switches dispatchers, and switching back from a cancelled coroutine throws, so the progress was never cleared. A test cancels a real coroutine and checks both the delete and the clear.

**What it costs.** Say these to anyone who turns it on:

- **The app's card leaves the recent-apps list when the icon changes, and the next open starts fresh.** The task that held the screen belonged to the entry that was just disabled, so Android removes it, and the app's activities with it. What is LOST: the screen the user was on and the route behind it, scroll positions, a search being typed, a viewer's zoom, a sheet or dialog that was open, a tag or date being typed that was not saved yet, and the Vault's unlocked state (it locks when the app is left anyway). What is NOT lost: every photo and every setting, anything already saved, and everything that runs outside the activity (bulk trash, restore, delete and favourite, rotate, backup, convert and compress, scans, model downloads and drive copies keep running, because the process stays). What the app WAITS for instead of losing: an editor open (its edits, a save, a replace, "Restore original"), the cut-out screen (run, write, share), a share being prepared, a copy or move to a folder, a date write, a Vault task, an Undo of a replace, an Undo of a conversion or a compress. These hold the switch (section "What holds the switch"): it stays pending and goes through at the next leave that has no hold.
- **The icon changes 3 seconds after the app is left, not at once, and sometimes later still.** Choosing Light in Settings, pressing Home and staying away changes it. Coming back inside those 3 seconds cancels it, and so does any other activity of the app starting (it is asked again at the next leave). One narrow case is left: coming back in the second AFTER the 3 s, between the write and the task removal, still ends at the home screen. Opening a picker, share sheet or system dialog from the app, the screen turning off, a call ringing or going, or work that is held does not count as leaving: the change waits for the next real leave. An editor left open with a change pending keeps the icon as it is for as long as the editor stays open (close it, then leave the app). If the phone's theme flips while the app is closed (at sunset, say), the icon follows the next time the app is opened and left. Android sends no theme-change event an app can receive while it is closed, so nothing can do better. The screen saver (dream) and a full-screen alarm are NOT detected: `isInteractive` stays true while dreaming and no permission-free call says a dream is up, so a dream or alarm that takes the screen while the app is in front with a change pending looks like the user leaving (not tried on the emulator).
- **The home-screen icon can go.** The icon the user put on the home screen points at `MainActivity`, which has no launcher filter any more, and at an entry that is later disabled. Launchers handle this differently: the emulator's Pixel Launcher kept the icon where it was, still opened the app after the update that brought the entries, and redrew it with the new icon after every switch (below). Others may remove it; the setting says so, so switching is opt-in: updating from a build before the App icon setting moves the launcher entry once (from `.MainActivity` to `.LauncherDark`, so the home-screen icon may need putting back); after that the entry never changes unless the user opts in. The app cannot put the icon back (that is a launcher feature); the user does it from the app list.
- **Notifications and "Open" taps.** `AppLaunch.intent` names `MainActivity`, not the launcher entry: `getLaunchIntentForPackage` freezes whichever entry is enabled when the notification is posted, and a tap after a switch would aim at a disabled component (`am start -n .../.LauncherDark` with that entry disabled: "Activity class does not exist"). A test fails on any use of `getLaunchIntentForPackage`.
- **The themed icon is a different thing.** With "Themed icons" on (Android 13 and later) the launcher draws the one-colour `monochrome` layer in the wallpaper's colours. Both icons carry the same vector, so the choice does not change it. The setting's helper text says so.
- **Settings > Apps and the recent-apps card** show the application icon, which is always the dark one (`android:icon` on `<application>`).

**To regenerate the light layers:** `tools/icon3d/light.sh` (macOS with `swiftc` and `cwebp`, nothing downloaded; tile and bloom names as optional arguments, icon 6 only). To look at them under the launcher masks, copy the two WebP files into a scratch folder under the dark icon's names (`ic_launcher_background.webp`, `ic_launcher_foreground.webp`) and run `tmp/r5/round5 check <folder> tmp/r5/check-light.png`. The dark icon is still `tools/icon3d/apply.sh 6 round5 Ink Afterglow`. To change the pair for good, change it in both scripts' calls and in `ROUND5.md`; the themed layer is the same file for both.

**Frozen alias names.** The alias names `.LauncherDark` and `.LauncherLight` are FROZEN. The package manager stores each component's enabled or disabled state per package and keeps it across updates, longer than any one manifest: rename or remove an alias and a phone whose stored state said "disabled" for the old name, or whose only enabled entry was the old one, can end with no launcher entry at all. New icons are new aliases added next to these two; these two are never renamed, removed or turned into something else. `LauncherManifestTest` (`theAliasNamesAreFrozen`) pins both names as literals in the manifest, in `Launcher` and in the reviewed list, so a rename that changes all three together still fails it.

**Checked (26 Dec 2026).**

- Both icons under the circle, squircle, rounded, teardrop and cookie masks at 432, 192, 96, 48 and 24 px, on a light and a dark wallpaper (the `check` command above). On a white wallpaper the Day tile has almost no edge of its own: the hill and the shadow the launcher adds carry the shape (the weak point `ROUND5.md` section 7 names for B2).
- Emulator (stax_test, Android 15, Pixel Launcher), release build, `adb install`: the launcher query (`pm query-activities -a MAIN -c LAUNCHER`) shows exactly one entry for the app in every state (before the update, after it, and after each switch). Installed over the previous release, with its icon on the home screen: the icon stayed and opened the app. The default choice wrote nothing (no override of either entry in `dumpsys package`, no switcher log line). With "Match phone theme", the app in front and `cmd uimode night yes`: the app re-themed in place, stayed in front, and the entry did not change; on Home the log said "launcher icon is now DARK", the entry changed, the home-screen icon stayed in place and was redrawn dark, and the app drawer search showed the new icon; `night no`, open, Home: Light again. After a switch the app's card is gone from the recent-apps list. With a change pending and the app started from the launcher entry: opening the Restore-from-file picker did not switch (the picker stayed on top, the enabled entry stayed Dark, no switcher log line), Back returned to the app, the screen turning off and on did not switch and the app was still in front, and Home then switched the entry to Light. (The previous build, which switched on every stop, closed the task with the picker in it.) With the app's own Theme set to Light, the phone in dark mode and "Match phone theme" chosen, Home switched the entry to Dark (the phone's theme decides, not the app's). The row on a dark phone theme shows all three labels on one line. An intent shaped like `AppLaunch.intent` (MAIN, LAUNCHER, `MainActivity`, NEW_TASK + RESET_TASK_IF_NEEDED) started the app from nothing and the second time answered "its current task has been brought to the front" (one task, one `MainActivity`). The settings row fits on one line in the Standard and the Dot look (`SegmentWidths`).

**Checked again (26 Dec 2026, second pass, release build of this branch, same emulator).**

- **Home and straight back.** With the first version of the stop rule (switch at the stop), a pending change, Home, and `am start` of the app 1.0 s later: the entry flipped at the stop, the task was "brought to the front", and one second later `wm_finish_activity ... disabled-package` put the user on the launcher (timeline above). With the 3 s grace, the same sequence (Home, back after 1.0 s) kept the app in front for the 4 s watched, no switcher log line, entry unchanged. Home and staying away: the entry changed 3.06 s after the stop, the task went about 1.0 s later.
- **Share with a pending change.** A photo shared from the viewer: the system chooser is now in the app's own task (it used to start a task of its own), and the entry did not change over 6 s with the chooser up. Picking Quick Share opened its `SendActivity` in a task of its own (the app's task then held `MainActivity` alone, so a look at the task by itself would have let the switch through); 6 s later the entry had not changed, and Back returned to the app (same task, one launcher entry in `pm query-activities`). With a build that had `FLAG_ACTIVITY_NEW_TASK` put back on the share chooser, the hand-off flag alone kept the task alive the same way.
- **Editor with a pending change.** In the editor with a brightness edit made, Home: 6.4 s later the entry had not changed, the task was there, and coming back showed the editor with the edit (Brightness -38) in place. "Save as copy" followed by Home in the same command: the copy was written (a new photo appeared; deleted afterwards), the entry did not change and the app was still there on return.
- **After the third review** (the hand-off flag cleared on resume only, the start callback on every activity, the second check right before the write, the hold around removing a location) the checks are unit tests and mutation checks, not a new emulator pass: a photo opened from another app during the grace was not driven on the emulator (since 28 Dec 2026 `OpenWithActivity` runs in a task of its own on every start, never in the gallery's task and never on top of an earlier photo's; "Open in" is the one path that starts the gallery's own task from it, and it is the user's button).
- **Not exercised on the emulator.** An incoming or running call: the emulator's simulated call (`emu gsm call` and `accept`) neither stops the app nor changes the audio mode (it stayed NORMAL), so the `AudioManager.mode` check is unit-tested only. The screen saver: the emulator has none configured (`Somnambulator` starts nothing). The replace path of the editor and the Vault, folder and date holds were pinned by tests and read in code, not driven.

## History

Round 1 was a flat glyph of a sun over two peaks on the accent colour; it was rejected as generic. Round 2 moved to lit, rendered objects (a stack of prints, a glass orb, a persimmon with a lens, a curled print); the orb shipped for a short time and all four were rejected. Round 3 kept the rendering and looked for an ownable subject: a persimmon fruit on an indigo tile shipped, beside a moth, a stamp, a folded-paper fruit and a lifted tile. Round 4 spread six more rendered ideas over three families (glass shapes, single prints, the fruit again) and was rejected as stock-like. Round 5 dropped rendering and the earlier ban on blooms and landscapes, studied the shipped icons of the large makers, drew six flat marks from exact geometry, narrowed them to four, explored colour, and ended with the Leaf bloom on Persimmon. The files of the rejected rounds are not kept in the tree; git history has them.

## Not verified

- Real launcher masks, parallax and the themed icon on a device. The masks were drawn by the renderer; the emulator's launcher showed both icons round, not the themed one.
- A call ringing or going and the screen saver, as above (the call check is the audio mode, which a real call sets; the screen saver is not detected at all).
- One UI on the S24 and any launcher other than the emulator's Pixel Launcher: what they do with the home-screen icon when the enabled entry changes (it may be removed), and whether disabling the entry closes the task there as it did on Android 15. A real notification tap after a switch (the intent shape was run with `am start`; a notification itself needs a scan or a download, which the emulator check did not start).
- A search of the store for look-alikes beyond the reference screenshots used in round 5.
