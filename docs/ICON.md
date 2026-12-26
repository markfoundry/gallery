# App icon

The icon is the **Leaf bloom**: five white leaves, all turned the same way, around an open centre, on a Persimmon tile. Persimmon `#CC4A1E` is the app's accent, so the icon and the UI share one colour.

**Trial (26 Dec 2026):** the app currently carries **Bloom sunrise, Ink / Afterglow** (`tools/icon3d/apply.sh 6 round5 Ink Afterglow`): a five-leaf bloom in five hues over a persimmon hill on an ink tile. The Leaf bloom below is the previous icon and the brand kit in `docs/brand/` still draws it until the choice is final. To go back: `tools/icon3d/apply.sh 1 round5 Persimmon White`.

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
tools/icon3d/apply.sh 1 round5 Persimmon White   # icon layers, themed layer, icon-512.png, icon-masks.png
tools/icon3d/round5.sh "Photos"                  # brand kit, site favicon and logo, the round5 layer sets
python3 tools/icon3d/round5-picker.py            # docs/brand/round5-colour-picker.html
tmp/r5/round5 check app/src/main/res/drawable-nodpi tmp/r5/check.png   # the shipped layers under masks at 432 to 24 px
tools/icon3d/light.sh                            # the LIGHT icon's two layers (Day / Daybreak), see "Light and dark"
```

To switch to another pick: open `docs/brand/round5-colour-picker.html`, choose, press "Copy my pick", and run `tools/icon3d/apply.sh <icon> round5 "<tile>" "<glyph>"`. Then set the same three names in `enum Brand` in `tools/icon3d/round5.swift` and run `tools/icon3d/round5.sh` so the kit follows. Pairs with a red "too close" badge in the picker must not be applied; the script does not stop you.

The site's inline mark and favicon are copied from `docs/brand/mark.svg` and `site/favicon.png` by hand (the page's content policy allows only inline images).

Everything is drawn in `tools/icon3d/round5.swift` with CoreGraphics from circular arcs and straight lines, in the 108 dp adaptive canvas. The launcher shows the centre 72 dp. The type on the kit is the system font.

## Light and dark

The app has two launcher icons, and the owner chooses (Settings > Theme and colour > App icon):

| Choice | Icon |
| --- | --- |
| Dark (the default) | Bloom sunrise, tile Ink, bloom Afterglow: the icon above |
| Light | The same bloom and hill on tile Day, bloom Daybreak (`ROUND5.md` section 7, pair B2, the sibling of A2) |
| Match phone theme | Dark while the phone is in dark mode, Light while it is in light mode |

"Match phone theme" follows the PHONE's dark mode (the activity's `uiMode` night bit), not the app's own Theme setting: a phone in dark mode with the app set to Light still gets the dark icon, because the home screen around it is dark. No look or style changes the icon.

**How it works.** Android has no automatic light and dark launcher icon. The manifest has two `<activity-alias>` launcher entries of `MainActivity`, `.LauncherDark` (enabled) and `.LauncherLight` (`enabled="false"`), and `MainActivity` itself has no launcher filter. Exactly one is enabled. `icon/AppIconPolicy` picks the entry for a choice and the phone's theme; `icon/AppIconSwitcher` makes it the enabled one with `PackageManager.setComponentEnabledSetting(..., DONT_KILL_APP)`: it enables the target first and disables the other after it (the app is never without an entry), makes no call when the state is already right, runs on its own worker thread, and never throws (a refusal is logged by class and place, no text).

**When it runs: only when the app leaves the screen.** `MainActivity` writes down the entry the setting and the phone's theme want (from composition; `uiMode` is in `configChanges`, so a theme change reaches it without a restart) and applies it in `onStop`. It cannot be done while the app is in front: on Android 15 (emulator) disabling the entry that started the running task makes Android close that task, `DONT_KILL_APP` or not (the process stays, the screen goes to the home screen). A first version that switched at the start and on every change did exactly that: tapping "Match phone theme" threw the app to the launcher. Not every stop is the user leaving: opening the document picker (Back up settings > Restore from file) or a share sheet stops `MainActivity` too, and the picker sits in the app's own task, so a switch then removed the picker with the task and dropped the user on the home screen (reproduced on the emulator, then fixed). `AppIconPolicy.mayApplyOnStop` allows a switch only when the activity is not just being recreated and either it is finishing (the user backed out) or the screen is on and the activity on top of its task is `MainActivity` itself (`AppIconSwitcher.onActivityStopped` reads `PowerManager.isInteractive` and `ActivityManager.appTasks`); when the task cannot be read it does not switch. A skipped switch stays pending: the next stop that is a real leave applies it. A test (`LauncherManifestTest`) fails if the switcher is called from anywhere but `MainActivity.onStop`, and if that call stops asking the policy. After the first successful switch the process remembers the entry, so the app leaving the screen again makes no package manager call at all; a phone left on Dark reads the two states once per process and writes nothing (unit tests pin both).

**What it costs.** Say these to anyone who turns it on:

- **The app's card leaves the recent-apps list when the icon changes, and the next open starts fresh.** The task that held the screen belonged to the entry that was just disabled, so Android removes it. The photos and settings are untouched; what is lost is the screen the user was on.
- **The icon changes when the app is left, not at once.** Choosing Light in Settings and pressing Home changes it. Opening a picker or share sheet from the app, or the screen turning off, does not count as leaving: the change waits for the next real leave. If the phone's theme flips while the app is closed (at sunset, say), the icon follows the next time the app is opened and left. Android sends no theme-change event an app can receive while it is closed, so nothing can do better.
- **The home-screen icon can go.** The icon the user put on the home screen points at `MainActivity`, which has no launcher filter any more, and at an entry that is later disabled. Launchers handle this differently: the emulator's Pixel Launcher kept the icon where it was, still opened the app after the update that brought the entries, and redrew it with the new icon after every switch (below). Others may remove it; the setting says so, so switching is opt-in: updating from a build before the App icon setting moves the launcher entry once (from `.MainActivity` to `.LauncherDark`, so the home-screen icon may need putting back); after that the entry never changes unless the user opts in. The app cannot put the icon back (that is a launcher feature); the user does it from the app list.
- **Notifications and "Open" taps.** `AppLaunch.intent` names `MainActivity`, not the launcher entry: `getLaunchIntentForPackage` freezes whichever entry is enabled when the notification is posted, and a tap after a switch would aim at a disabled component (`am start -n .../.LauncherDark` with that entry disabled: "Activity class does not exist"). A test fails on any use of `getLaunchIntentForPackage`.
- **The themed icon is a different thing.** With "Themed icons" on (Android 13 and later) the launcher draws the one-colour `monochrome` layer in the wallpaper's colours. Both icons carry the same vector, so the choice does not change it. The setting's helper text says so.
- **Settings > Apps and the recent-apps card** show the application icon, which is always the dark one (`android:icon` on `<application>`).

**To regenerate the light layers:** `tools/icon3d/light.sh` (macOS with `swiftc` and `cwebp`, nothing downloaded; tile and bloom names as optional arguments, icon 6 only). To look at them under the launcher masks, copy the two WebP files into a scratch folder under the dark icon's names (`ic_launcher_background.webp`, `ic_launcher_foreground.webp`) and run `tmp/r5/round5 check <folder> tmp/r5/check-light.png`. The dark icon is still `tools/icon3d/apply.sh 6 round5 Ink Afterglow`. To change the pair for good, change it in both scripts' calls and in `ROUND5.md`; the themed layer is the same file for both.

**Frozen alias names.** The alias names `.LauncherDark` and `.LauncherLight` are FROZEN. The package manager stores each component's enabled or disabled state per package and keeps it across updates, longer than any one manifest: rename or remove an alias and a phone whose stored state said "disabled" for the old name, or whose only enabled entry was the old one, can end with no launcher entry at all. New icons are new aliases added next to these two; these two are never renamed, removed or turned into something else. `LauncherManifestTest` (`theAliasNamesAreFrozen`) pins both names as literals in the manifest, in `Launcher` and in the reviewed list, so a rename that changes all three together still fails it.

**Checked (26 Dec 2026).**

- Both icons under the circle, squircle, rounded, teardrop and cookie masks at 432, 192, 96, 48 and 24 px, on a light and a dark wallpaper (the `check` command above). On a white wallpaper the Day tile has almost no edge of its own: the hill and the shadow the launcher adds carry the shape (the weak point `ROUND5.md` section 7 names for B2).
- Emulator (stax_test, Android 15, Pixel Launcher), release build, `adb install`: the launcher query (`pm query-activities -a MAIN -c LAUNCHER`) shows exactly one entry for the app in every state (before the update, after it, and after each switch). Installed over the previous release, with its icon on the home screen: the icon stayed and opened the app. The default choice wrote nothing (no override of either entry in `dumpsys package`, no switcher log line). With "Match phone theme", the app in front and `cmd uimode night yes`: the app re-themed in place, stayed in front, and the entry did not change; on Home the log said "launcher icon is now DARK", the entry changed, the home-screen icon stayed in place and was redrawn dark, and the app drawer search showed the new icon; `night no`, open, Home: Light again. After a switch the app's card is gone from the recent-apps list. With a change pending and the app started from the launcher entry: opening the Restore-from-file picker did not switch (the picker stayed on top, the enabled entry stayed Dark, no switcher log line), Back returned to the app, the screen turning off and on did not switch and the app was still in front, and Home then switched the entry to Light. (The previous build, which switched on every stop, closed the task with the picker in it.) With the app's own Theme set to Light, the phone in dark mode and "Match phone theme" chosen, Home switched the entry to Dark (the phone's theme decides, not the app's). The row on a dark phone theme shows all three labels on one line. An intent shaped like `AppLaunch.intent` (MAIN, LAUNCHER, `MainActivity`, NEW_TASK + RESET_TASK_IF_NEEDED) started the app from nothing and the second time answered "its current task has been brought to the front" (one task, one `MainActivity`). The settings row fits on one line in the Standard and the Dot look (`SegmentWidths`).

## History

Round 1 was a flat glyph of a sun over two peaks on the accent colour; it was rejected as generic. Round 2 moved to lit, rendered objects (a stack of prints, a glass orb, a persimmon with a lens, a curled print); the orb shipped for a short time and all four were rejected. Round 3 kept the rendering and looked for an ownable subject: a persimmon fruit on an indigo tile shipped, beside a moth, a stamp, a folded-paper fruit and a lifted tile. Round 4 spread six more rendered ideas over three families (glass shapes, single prints, the fruit again) and was rejected as stock-like. Round 5 dropped rendering and the earlier ban on blooms and landscapes, studied the shipped icons of the large makers, drew six flat marks from exact geometry, narrowed them to four, explored colour, and ended with the Leaf bloom on Persimmon. The files of the rejected rounds are not kept in the tree; git history has them.

## Not verified

- Real launcher masks, parallax and the themed icon on a device. The masks were drawn by the renderer; the emulator's launcher showed both icons round, not the themed one.
- One UI on the S24 and any launcher other than the emulator's Pixel Launcher: what they do with the home-screen icon when the enabled entry changes (it may be removed), and whether disabling the entry closes the task there as it did on Android 15. A real notification tap after a switch (the intent shape was run with `am start`; a notification itself needs a scan or a download, which the emulator check did not start).
- A search of the store for look-alikes beyond the reference screenshots used in round 5.
