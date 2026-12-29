# First run: the smart features question, the status row and the tour

Owner decision (26 Dec 2026): one clubbed yes or no for the three downloadable features in first-run setup, a status row at the
top of the Photos grid while they download, and a short app tour that is offered, never forced. The design is
`tmp/design/onboarding-v2.html`. This page is how it is built and how to test it. The numbers (sizes, file names, hosts) are
never typed in the screens: they are read from `ml/ModelCatalog.kt`.

## The flow

First run, in order:

1. **Welcome** (`PermissionGate`, `WelcomeScreen`). Fact 1 is "Nothing of yours is sent unless you ask": the app goes online to download model files
   you agree to and to back up, encrypted first, to a bucket the user set up, nothing else (`OnboardingCopy`); the button asks Android for photo access.
2. **The smart features step** (`SmartFeaturesStep`), right after the permission result, before anything else. The library is read
   behind it. Headline "One download for the smart features", three lines (search by what is in a photo, Live Text from photos,
   lift a subject), the size ("About 175 MB", `SmartSetup.sizeLine` over `ModelCatalog.all`), how it goes (Wi-Fi, in the
   background), where it comes from (the hosts in the catalogue, and that they hand the files to servers of their own), "No photo
   or data is ever sent". Buttons: the primary **Download on Wi-Fi** (just **Download** when Settings allows mobile data), a text
   button **Not now**, and a **Details** link. Helper lines say when the download will wait (mobile data, low battery); the
   button never changes.
3. **Media management sheet** (once, Android 12 and newer): only after the step is settled, and never while the tour is on.
4. **Photos grid.** The **status row** shows at the top while a download exists. Below it, once, a small **Take the tour** card.

Answers to the step:

| Answer | What is written | What happens |
|---|---|---|
| **Download on Wi-Fi** | `smartFeaturesAsked` = true, `smartSearchEnabled` = true; the consent of each of the three models (the same `accept` as the consent sheet, per-model key) | The three downloads are queued, smallest first (Cutout, OCR, then CLIP); they then run side by side, each as its own work |
| **Not now**, or system Back | `smartFeaturesAsked` = true, nothing else | Nothing is allowed or queued. The features still work as before: each asks on its own sheet when used |
| Details | nothing | A read-only sheet: each model, its files with their sizes and the start of each SHA-256 (the first 12 characters, as on the consent sheet), the hosts, what is sent and what is checked |

"Allow model downloads" (`ModelConsent.allowAll`) is never changed by this step. Live Text stays on as it was.

**Skipping the step.** It is not shown when every model is already on the phone or already allowed. Then `smartFeaturesAsked` is
written quietly so the question is not asked later. Nothing is downloaded without the tap.

**People** is not part of the step and downloads nothing (its two face models are inside the app).

### Someone who already has the app (upgraders)

`onboardingDone` was already true before this step existed. They see the step **once, at the next launch**, if some model is
neither on the phone nor allowed. Answering it either way ends the question for good.

Known gap, decided here and open to the owner: the brief says "and none was declined". A "Not now" on a single model's consent
sheet writes nothing, so a declined model cannot be told from one never asked. The rule is therefore "some model is missing",
and a person who once declined one model sees the combined question once.

## What is stored

| Where | What |
|---|---|
| `files/settings.json` | `smartFeaturesAsked`, `tourOfferDismissed`, `tourSeen` (booleans, default false), next to the other settings. Additive: they were added at schema 4 without a bump |
| `no_backup/model-consent.json` | the per-model consent keys the step adds (nothing new in format) |
| `no_backup/smartsearch/models` and `no_backup/models` | the downloaded files, as before |
| WorkManager's own list | the three queued downloads (`model-dl-<id>`) |

The three keys are bookkeeping, like `onboardingDone`: listed in `SettingsRegistry.internalKeys`, kept when settings are reset
(`SettingsBackup.keepBookkeeping`), never exported to a settings file and never restored from one. No new file, no new
permission, no new host.

## The status row

`SmartFeaturesRow`, the first thing in the Photos grid's scroll, above the partial-access banner. It exists only while one of
the three downloads is queued, running or failed, or for four seconds after they finish.

| State | Words |
|---|---|
| Queued, phone on mobile data or offline, mobile data not allowed | "Smart features wait for Wi-Fi" |
| Queued, mobile data allowed, no network at all | "Smart features wait for a connection" |
| Queued, a usable network is there (just asked for, Doze, between retries) | "Smart features wait to start" (the row never blames the network when the phone reads Wi-Fi, or any network with mobile data allowed) |
| Downloading | "Getting smart features", a thin progress line and the percent |
| Paused (battery low) | "Paused while the battery is low" |
| Done | "Smart features are ready", fades after about four seconds (with TalkBack on it stays until Hide) |
| Failed | "Could not get smart features" with **Try again** |

Tapping it opens Settings > Privacy (Downloaded models). The X (Hide) hides it until the state changes. Progress is redrawn at
most four times a second; nothing runs while there is no download. It reads the same state as Settings (`ModelUi` and the
work state), so there is one truth. Calm colours, never the error colour.

The three downloads are queued together, smallest first in the order they are enqueued, and then run side by side: each model
keeps its own unique work (so the per-model rows in Settings still work) and the row adds them up. Only models that have or had
work in this download count (after **Not now**, a later download of Cutout alone shows Cutout's own percent and reaches ready). A
model that is cancelled drops out of the sum; one that fails stays in it (the row says so, with **Try again**, also after a
relaunch); one that is stopped for Wi-Fi or battery keeps its place.

## The tour

Four stops, with a spotlight or a stage and one sentence each, a Skip at every step, step dots, and Next (Done on the last):

| Stop | Shows | Needs |
|---|---|---|
| Lift | press and hold a person, pet or object; plays on a sample picture drawn in the app, never on the person's photo | the Cutout model on the phone (allowed and still downloading is not enough: the gesture would do nothing) |
| Zoom | pinch or double-tap to zoom, swipe down to close (the swipe is left out while "Swipe down to close" is off) | nothing |
| Search | a spotlight on the Search tab | Smart search on and the CLIP model allowed or on the phone |
| Vault | a spotlight on the Vault tool in Utilities | nothing |

The plan is worked out from what is true when the tour starts, not from the stored answer (`TourPlan.stopsNow`, read on a
background thread when Take the tour is tapped and for the About line; nothing at app start). For the search tip consent is read
first: a model that is allowed is never looked for on disk, because that hashes its files (155 MB for Smart search). The Cutout
model is small and is looked for on disk. After **Not now** it is the two plain tips (zoom, Vault); asking later or deleting a
model changes it the next time.

- **Offered, never started by itself:** a small card on the first Photos grid (`TourOfferRow`): **Take the tour** or **Close**.
  Close sets `tourOfferDismissed`. Any end of the tour (Done, Skip, Back) sets `tourSeen` and `tourOfferDismissed`.
- **Replay:** Settings > About > Take the tour (`SettingsRegistry.Cards.takeTour`, found by search too). It goes to Photos and
  starts there.
- **Targets:** the Search tab (floating bar, docked bar and rail) and the Vault tool (both Utilities layouts) report their bounds
  with `Modifier.tourTarget`. A target that is not on screen shows the card in the middle, without a spotlight.
- **The lift stop describes press-and-hold, which lives on the unmerged branch `feat/subjectpick`.** Until that merges, the
  stop describes something this build does not do; keep `TourCopy.LIFT` and the branch in step. **`setupdl` therefore merges
  after `subjectpick`.**
- Back is Skip. Nothing under the tour can be touched or read by TalkBack while it is up.

## Both looks, motion, accessibility

Everything uses the kit (`ui/components/dot` for the sheet and the progress line, `Banner`, `Surface`), so it is right in the
default look and Dot, light and dark (`DotKitGuardTest`, `DpLiteralLintTest`; sizes are in `ui/theme/PartSizes.kt`). With reduced
motion the demos stand on their end frame (the zoom tip adds two labels), the spotlight snaps, and fades are 100 ms. Targets are
48 dp; text wraps at font scale 1.5; landscape puts the demo beside the card. TalkBack: the step and the card are panes that
take focus, the status row is one focus group with Hide and Try again as actions.

## Testing it

Reset to a first run:

```sh
adb shell pm clear com.markfoundry.gallery                       # everything, including the three keys and the models
adb shell pm revoke com.markfoundry.gallery android.permission.READ_MEDIA_IMAGES   # then the welcome asks again
adb shell pm revoke com.markfoundry.gallery android.permission.READ_MEDIA_VIDEO
```

To see only the question again (a debug build): `adb shell run-as com.markfoundry.gallery` and remove `smartFeaturesAsked` from
`files/settings.json`, and the three model ids from `no_backup/model-consent.json`, then restart the app. To see only the tour
card again, remove `tourOfferDismissed` and `tourSeen`.

To look at the waiting and paused states without a download: turn Wi-Fi and mobile data off before tapping Download on Wi-Fi
(`svc wifi disable`, `svc data disable`), and for paused use `dumpsys battery unplug` then `dumpsys battery set level 5`, and
`dumpsys battery reset` after. Queued work survives in JobScheduler: cancel it (or `pm clear`) before the network comes back, or
it downloads from the real host.

## Tests

`SmartSetupTest`, `SmartSetupCopyTest`, `SmartFeaturesStepTest`, `OnboardingStateTest`, `OnboardingCopyTest`, `SmartRowStateTest`,
`TourPlanTest`, `TourCopyTest`, `TourTimelineTest`, and the settings tests for the three keys (`AppSettingsTest`,
`SettingsBackupTest`, `SettingsRegistryTest`). `MlPurityTest` keeps `ml/` free of Android classes; `PrivacyClaimsTest` keeps the
words true (a line that names the two hosts must also say the download servers they hand over to).

## Checked and not checked

Seen on the emulator (arm64, Android 15, 26 Dec 2026) with Wi-Fi and mobile data off, so nothing could download: the first run
from a cleared app (welcome, permission, the step with its Details sheet, Download on Wi-Fi, the media management sheet, the grid
with the status row waiting for Wi-Fi and then paused on a low battery, the group line under Settings > Privacy > Downloaded
models), the upgrader launch (flags reset, step shown once), Not now, all four tour stops, the replay from Settings > About
(and from the settings search), the Dot look in dark, landscape, a large font (1.5), reduced motion (the app started with animations off), and a rotation in
the middle of the tour. The Live Text and Cutout files were copied into the app's model folder to see a model that is already here.

Seen again after the review fixes (same emulator, Wi-Fi and mobile data off): Download on Wi-Fi after the entrance writes the three
consents and sets `smartFeaturesAsked` and `smartSearchEnabled`; the status row says "wait for Wi-Fi" while the phone is offline;
system Back on the step is Not now (asked, no consent file, Smart search off); with Cutout allowed but not on the phone the tour
has three tips (Zoom, Search, Vault) and Back at the Vault tip ends it and leaves the Photos grid in place.

Not checked: a real download from the real hosts, the status row while it is downloading with a moving percent and when all
three are ready (the four-second hold) or one failed (the logic is unit tested, and the order in which WorkManager's work state
and the models' own state arrive when the last file lands is not: if the work goes quiet first, the row can clear from
"getting" without showing "ready"), the "wait to start" and "wait for a connection" wordings (they need a network to be on or
off while work is queued, and nothing may download), a stray tap while the step is still coming in (the unit tests cover the
rule, not a finger), TalkBack on a phone, the default look in dark, the Dot look in light, the demo clock resting when the
phone's animation scale drops to 0 while the app is open (`rememberClock`), and any real phone. The connection the row reads is a
snapshot taken whenever the models or the battery report, with no callback: if Wi-Fi drops while work sits queued, the row can
keep saying "wait to start" until the next report.
