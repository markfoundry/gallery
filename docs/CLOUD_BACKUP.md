# Cloud backup on the phone

The format itself is the package's spec, [`sealed-bucket/spec/FORMAT.md`](../sealed-bucket/spec/FORMAT.md): what is in the
bucket (1), the keys (2), the object id (3), the container (4), the metadata and the index (5), setup (6), uploading (7),
the threat model (9), the limits of version 1 (11) and what was checked (12). This page keeps the same numbers for what is
the Android app's: what is on the phone (8), where the network code is (10) and phase 2, the cloud library and restore (13).
A section number 1 to 7, 9, 11 or 12 on this page is one of the spec's.

## 8. On the phone

| File | Holds |
|---|---|
| `files/cloud.json` | Provider, endpoint host, region, bucket, prefix, path style, the consent (host and bucket it was given for), "charging only", and `codeConfirmed` (a yes or no: the user typed the recovery code back from their own copy, section 8.1) |
| `no_backup/cloud-secrets.bin` | Key id, application key, the recovery code **and the master key `M`**, sealed by an Android Keystore AES-256-GCM key (no authentication needed, so a background run can open it). `M` is kept so a run needs no code typed: whoever can open this file can open every object of the bucket. **It also holds the destination it is for** (the ledger's target id: endpoint, bucket and prefix), and **a run whose saved destination is another one is refused** ("the saved key cannot be used"), so a process death between keeping the key and writing `cloud.json` and `backup.json` (separate files, written later) can never pair the old destination with the new key. A file without it (an earlier build) is refused the same way |
| `no_backup/cloud-index.journal` | Index entries not yet uploaded, each sealed (below) |
| `no_backup/cloud-state.json` | Multipart upload ids this phone started and has not finished, when the index was last checked against the objects, what that check found lost (ids and a count), the damaged segments, the next segment number, and the stamp (below). Nothing in it is a secret |
| `no_backup/backup-ledger.db` | As for a drive: one row per file (target id from endpoint, bucket and prefix) |

- **The journal.** A record is a 4-byte big-endian length and then an AES-256-GCM seal (a random 12-byte nonce first, the tag
  last) of one entry's JSON line under `journalKey = HKDF(M, salt = 32 zero bytes, info = "gcb1/journal", 32)`, with the
  authenticated data `"gcb1/journal/" || stamp`. The file is read from its start, **one position at a
  time: a position is a record only when its seal opens**, and where none does the reading moves on one byte. So a record that does
  not open (another bucket's, another key's, a changed byte), bytes that are no record at all, and a record cut short by a kill (whose
  length would swallow the records written after it) are all passed over, and **every record after them is still read**. A journal
  that was appended to after a kill loses only the cut record.
- **The stamp** is the first 16 bytes, in hex (32 characters), of `HMAC-SHA256(stampKey, "gcb1/stamp" || target id)`, with
  `stampKey = HKDF(M, salt = 32 zero bytes, info = "gcb1/stamp", 32)` and the target id made from endpoint, bucket and
  prefix. It is in `cloud-state.json` and in every journal record's authentication, so a state or a journal written for
  another bucket, another folder or another master key is never taken for this one's (it cannot be turned back into `M`).

**Keeping a new destination** (the end of setup) does its steps in this order, so a failing one loses nothing the next needed: the run that is going ends; the ledger's rows of the place are cleared **when the key is not the one the phone held**; the new secrets are sealed and written; and **only then** are the old journal and state deleted, **and only when they belong to another key or another place** (the same repository at the same place, set up again, keeps its pending entries and its open upload ids). **A secrets file an earlier build wrote names no place** (no target id): set up again with the same key it counts as the same place, so the pending index entries are kept (only another key, or another named place, clears them); a key of zeros never gets that far. **A key object that wraps zeros** ("This backup cannot be used") is worded as what it is: the files already uploaded under it are readable by anyone who can read the bucket, so the words say to delete those objects with the provider's tools (or choose another, empty folder) and set up a new backup. A run that cannot make its client (a saved host that is not a destination) wipes the key and the code it loaded before it ends. A phone with no room for the ledger, or a Keystore that fails (`ProviderException`), ends in words ("Could not keep the key on this phone", which also say that the backup that was running was stopped and "Back up now" starts it again) with the old secrets, journal and state untouched; none of it is an uncaught exception. "Only while charging" is the user's rule for the phone and is not turned back on by setting up another bucket.

**A key file that is there and does not open is never "no key"** (a key store that does not answer for a moment reads the same as a broken one). Test connection looks at it before the first request, the confirm looks again before anything is written to the bucket, and the commit looks once more right before it clears anything: each time the setup stops in words ("The key on this phone cannot be opened now") with the key file, the ledger, the journal and the state as they were, and nothing is ever written over that file. The words say to try again or restart the phone first. The way out of one that never opens is "Stop using": the Back up page's while a destination is saved, and the setup page's own when none is (`CloudSetupFlow.stopUsing`, after a question that says the backup then opens only with its recovery code); it looks again first, and once more right before the key goes (`CloudStores.forgetLeftKey`: the waits before it can take a minute), and leaves a key that opens by then. Back waits while it runs.

**A key that opens, of another backup or another place, while no destination is saved** (the choices were lost, or the phone was cut off between the key and the choices) is asked about like another cloud in use: the setup stops before anything is written ("This phone keeps the key of another backup"), and the setup page's own "Stop using" is the way on. The same key at the same place, or in a file that names no place, goes on without a question.

**Choosing a drive while a bucket is the destination is refused** (`BackupConfig.needsStopUsingBeforeADrive`): leaving a bucket removes its key and the only copy of its recovery code, which only "Stop using" does, after its confirmation. **No screen offers a drive while a bucket is chosen** (the drive choice is on the card only when there is no destination), so this is a guard and not a path; an earlier build forgot the bucket without asking in that case. **Setting up another bucket over the one in use is refused for the same reason** (the "Destination" row's "Change" leads to a setup that stops with the words of "Stop using first", section 6, step 10); new keys for the same bucket are not.

**Forgetting a bucket** ("Stop using this bucket") removes from the phone: `cloud-secrets.bin` (key ID, application key, code **and master key**), the journal, the state, the choices in
`cloud.json`, **and the backup ledger's rows for that bucket** (what was copied there; a later backup to the same bucket looks at it again). The bucket is left as it is. **The ledger's rows go first**: a phone with no room to clear them forgets nothing at all (the key, the code and the choices stay) and says so, never a bucket whose key is gone and whose rows are not. **Nothing else forgets a bucket**: choosing a drive over it, or setting up another bucket over it, is refused until Stop using has been confirmed; setting a forgotten bucket up again takes its key and the recovery code. A new repository
made for a target, and a master key that differs from the one stored on the phone, also clear the ledger's rows of that target (section 7, lost ledger), since those rows describe other files.

The app already excludes every domain from cloud backup and device transfer (`allowBackup="false"`,
`data_extraction_rules.xml`, `backup_rules.xml`); a test pins it, and that `no_backup/` is not a backed-up domain. The
secret is a password field with a show toggle, never in a log (`LogHygieneTest`) and never in a notification.

### 8.1 Looking after the recovery code

The code is the only way to open the backup on a new phone, and the phone's own copy of it (inside `cloud-secrets.bin`) goes with the app's data or with the Keystore key. Local photo copies may be deleted once they are in the bucket, so the app does these things about the code. All of it is in the app module; the package is unchanged.

- **A reminder until the copy is checked.** Back up photos shows a card (`RecoveryCodeCard`) for a bucket whose code was not checked (`CodeAccess.reminderShown`: a bucket, its key on the phone, `codeConfirmed` off). "I wrote it down" asks for the screen lock (the same confirmation as "Show the recovery code": `createConfirmDeviceCredentialIntent`), then for the last 4 characters of the code or all of it (`CheckCodeDialog`). The typed text is compared with the code read from the sealed file at that moment (`SavedCode.check`): `MessageDigest.isEqual` on byte arrays, both comparisons always run, the bytes and the master key read with it zeroed in a `finally`. Neither the code nor its last four is stored anywhere new. A right answer sets `codeConfirmed` in `cloud.json` for that destination (`CloudConfig.withCodeConfirmedFor(target)`: a config that is for another place by then takes nothing).
- **Decisions.** (1) A phone with no screen lock: showing the code stays refused (`NEEDS_LOCK`), but the check opens straight at the box, because typing the code proves the user holds a copy and the box shows nothing (`CodeAccess.onAsk`). (2) A new repository is kept unconfirmed (`CloudSetupFlow.finishNew`): the last four typed during setup were read off the screen, not from the user's own copy. (3) A setup of another bucket starts from the setup's own config, so it is unconfirmed too (`CloudConfig.withRulesOf` carries over only the three rules of the phone), and Stop using resets it with the rest of `cloud.json`. (4) An existing repository opened by typing its whole code is confirmed (`finishExisting`): the user has just typed all of it. (5) A phone updated from a build without the field shows the card once, which is wanted. (6) Known gap: a process death between sealing the new keys and writing `cloud.json` (two writes, the second asynchronous) could leave an old yes next to new keys; the destination check on every run ("the saved key cannot be used") already covers the same window, and the next check by the user fixes it.
- **Showing the code again.** What was checked: `showCode` is set in one place, the answer of the lock launcher, and only when `CodeAccess.onLockResult` says the ask that launched it came back `RESULT_OK` (a test counts the assignments); the state is plain `remember`, never `rememberSaveable`, so a rebuilt screen opens nothing; the exported activities (`MainActivity`, `OpenWithActivity`, `PickActivity`) can at most open a page (`AppLaunch.routeIn` names a route, never a dialog), so none reaches it; the code is in no snackbar, toast, notification or log (`RecoveryCodeFlowsLeakNothingTest` scans every file of these flows). One weakness was found and fixed: the dialog stayed open after the app was left, so coming back showed the code with no new confirmation. It now closes when the app leaves the front (`CodeViewGuard`, the activity's stop and start), except for up to three minutes after the user pressed Save as a file or Print. The setup's own code step is not closed this way: the code is shown once and not saved yet, and the user may need to leave the app to write it down.
- **FLAG_SECURE** (the Vault's reference-counted `VaultSecureWindow`, plus `SecureFlagPolicy.SecureOn` on each dialog) is on the setup's code step, the typed-code step, the re-show dialog and the check dialog. Not covered, and said on the screen: Android's own print screen and the file picker are windows of other apps.
- **Save as a file and Print** (`RecoverySheetActions`) are offered under a code that is on the screen already: the setup's code step and the re-show dialog, never on the card. The sheet (`RecoverySheet`: the code, endpoint, region, bucket and folder, the date, how to use it, and no bucket key) is made when the button is pressed. Save uses `CreateDocument("text/plain")` and writes straight to the Uri the user chose (`openOutputStream(uri, "wt")`): no temporary file, no `FileProvider`, nothing in the app's folders, nothing sent to the bucket. If the write fails, or the screen that asked was rebuilt while the picker was open, the empty document the picker made is deleted again (`RecoverySheetFile.save`), so it does not look like a saved sheet; if Android ends the app's process while the picker is open nothing can be done, and the empty file stays. Print goes through `PrintManager` and writes the page to the descriptor the print service gives. The file name and the print job name say nothing about what it is (`photos-backup-sheet`). The words warn that anyone with the sheet and a key for the bucket can open the backup and that a cloud drive is a copy on someone else's computer.
- **Clipboard.** Copy uses `SensitiveClip`: the clip carries `android.content.extra.IS_SENSITIVE` (the literal, as minSdk 30 is below the constant's API 33; Android 11 and 12 ignore it), and it is cleared after a minute while it is still the app's clip. There is no automatic copy anywhere.
- **The device key (G13).** `KeystoreDeviceKey.seal` made a new key whenever `getKey` returned nothing, and a new key under the same alias orphans the file that holds the only copy of the code. `DeviceKeyChoice.forSealing` makes one only when `containsAlias` is false, under one lock; an alias that is there but reads as nothing, or a Keystore that throws, is `KeyUnavailableException`, which `CloudSecrets.save` turns into the existing "Could not keep the key on this phone" (the old file and key stay).
- **Known limits.** (a) A phone whose Keystore key is gone still has the file: the card shows (the file exists) and the check answers that the code cannot be read, so it can never be cleared there; the old copy on paper is then the only way in. (b) "Stop using" leaves the device key in place, so with G13 an alias that is there but unreadable makes every new setup end in "Could not keep the key on this phone" (its words talk about free space); only clearing the app's data frees it. The Vault's reset deletes its own alias first, so it is not stuck.
- **Not verifiable on a JVM:** the real screen-lock prompt, `FLAG_SECURE` on a device, the picker and the print screen (both are started from inside a dialog, whose context should resolve to the activity), and the sensitive-clip preview. The pure rules and the scans above are the tests.

## 10. Where the network code is

Only `net/` opens a connection (`NetworkOnlyInNetTest`). `HostPolicy` (the model downloads) is untouched, and so is
`ModelGateway`. The bucket has its own `BucketGateway`: https only, port 443 only, no user name, the host must be a
DNS name with at least one dot (no IP address, no `localhost`), and it connects **only to the exact host saved with the
destination**, after the user's consent for that host and that bucket. A changed host or bucket asks again; withdrawing
the consent stops the very next request. It signs with AWS Signature Version 4 (`SigV4`), path style
(`host/bucket/key`, which works with dotted bucket names), with the real payload hash. Share links' service has its own
`ShareGateway`, with the same rules for the share site's host (13.13).

The pure part of `net/` (`SigV4` with `BucketCredentials`, `NetError`, `BucketEndpoint`, `ShareAddress`, the transport and door
interfaces) is built in the package module `sealed-bucket/kotlin/core/` (package `com.markfoundry.sealedbucket.net`, `sealed-bucket/kotlin/core/src/main/kotlin/com/markfoundry/sealedbucket/net/`),
with its tests. So is the format layer (`CloudFormat`, `CloudEntry`, `CloudCode`, `ContentIds`, `StrictJson`, `Utf8`, the cloud copy
of AES-GCM, HKDF and random bytes, `Fingerprint`, `SecretWrap`, `CoreLog`, in `backup/cloud/`) and the Vault's `RecoveryCode` (`vault/`).
So are the upload engine and what it runs against (`BackupEngine`, `BackupTarget` with the ledger and source contracts, `KeyedUploads`,
`UploadSlots`, `BackupOutcome`, in `backup/`; `BackupLayout`, `BackupPlan`, in `domain/`) and the bucket client with the state around it
(`S3Client`, `BucketBackupTarget`, `CloudIndex`, `CloudState`, `CloudSecrets`, `CloudSetup`, `CloudFailures`, in `backup/cloud/`), and the
cloud library (every file of `backup/cloud/library/` but `CloudCaches` and `DeviceLink`, which need a `Context`) with the three restore
contracts it reads (`RestoreList`, `PhoneSide`, `LocalMatch`, in `backup/cloud/restore/`), and the restore engine with its queue file
(`RestoreEngine`, `RestoreQueue`, same folder; the restore's worker, phone port and notices stay); the workers, the stores, the caches and the
setup flow stay in the app. Its test fixtures (`CoreKit`, `HarnessKit`, `RecordingLog`, the plain backup fakes of `BackupFixtures`,
`FakeDeviceWrap`, the library's `LibraryKit` and `OriginalKit`, the restore's `FakeRestorePhone`) reach debug builds and tests only, never
a release: `CoreFixturesGuardTest` keeps them out of the app's main code. That module opens no socket: `NoNetworkInCoreTest` fails if its sources or fixtures name a class
`NetworkOnlyInNetTest` forbids, and the app's guards that read every source (network, brand, privacy claims, log, spelling) read it too.
Only the transport opens a connection: `JdkTransport`, `BucketPolicy`, `BucketGateway`, `SharePolicy`, `ShareGateway` and the
`@TestOnlyNetworkHook` marker are built in the second package module `sealed-bucket/kotlin/transport-jdk/` (package `com.markfoundry.sealedbucket.net`,
`sealed-bucket/kotlin/transport-jdk/src/main/kotlin/com/markfoundry/sealedbucket/net/`), with their tests; `NetworkOnlyInNetTest` fails if anything but its
`JdkTransport` opens a connection. The plain-http hooks for a local test server stay `internal` to that module: tests and the model download
harness reach them only through `LoopbackNet` in its test fixtures (with the fake bucket and share service, and `CloudRig`, `NoBucket` and
`LibraryBucket`, which wire the core to them), and `NetworkOnlyInNetTest` keeps
those fixtures out of the app's main code and allows `LoopbackNet` in debug code only in `ml/ModelDownloadHarnessActivity.kt`.

The share links' code (every file of `backup/cloud/share/`: the creator and its header reads, the manifest and its seal, the link, the
list, the site and the share service's registrar) is built in `sealed-bucket/kotlin/core/` too, with `ShareLinks` over them; the app's `ShareStores` (a
`Context` and the gateway) is its doors and its links over the phone's repository. The share code's tests run in `sealed-bucket/kotlin/core/`, and in
`sealed-bucket/kotlin/transport-jdk/` where they need the fake bucket or the fake share service. What they read of
its internals goes through `ShareCoreKit` (core fixtures); `ShareKit` (jdk fixtures) puts sealed items in the fake bucket and opens a
share as the viewer does. The same two guards keep both out of the app's main code.

What a host app may call is what the two modules make public without `@SealedBucketInternal`: [PACKAGE_API.md](../sealed-bucket/PACKAGE_API.md) lists it,
made from the sources by `sealed-bucket/tools/package-api/package_api.py`. The marker holds back what only the package uses across its own modules: the
cloud copy of AES-GCM and HKDF, `CloudSeal`, the metadata block's seal, the chunk primitives, a reader's keys, the strict UTF-8 and JSON
readers, the `Content-Range` checks; since step 8 stage F also the bucket client (`S3Client` and its results and errors), a run's target
(`BucketBackupTarget`, `CloudDestination`), the failure classes, the opening stream, ranged answers, the index read and the content ids; a
visit's parts (the `LibraryVisit` constructor, `LibraryParts`, `LibraryOpen`, `Repository.reader` and `libraryParts`, the index, its saved
list and rows, the thumbnails, the saved copies and what is open (`ThumbStore`, `SealedStore`, `ChunkCache`), the originals, the
chunk fetches, the phone's copies, the duplicate reader, `CloudReader`'s constructor and `withMaster`);
the repository's key object and `repo.json` (`CloudRepo`), the index (`CloudIndex`), the keys (`CloudKeys`) and the sealing stream
(`SealingOutputStream`), which the two debug harnesses seed through `HarnessKit`; the restore's list, matching and bucket reads (`RestoreList`, `LibraryRestoreList`, `LocalMatch`, `ChunkBucket`); and the making of a link
(`ShareCreator`, `ShareSigning`, `ShareTools`, the item headers, a `ShareList`'s constructor and `add`, `ServiceRegistrar`'s constructor).
Using it is a compile error unless a source set opts in, and only the package's own do, with the app's unit tests file by file (a test opt-in
ships nothing; `OptInGuardTest` keeps the app's main and debug code and its build files from naming it, and the debug harnesses reach what
they need through `HarnessKit`). What has no user outside `sealed-bucket/kotlin/core/` is plain `internal` (`Repository.whyNot`, the constructors of
`RestoreSession` and `RestoreOpen.Ready`, `PhoneCopies`, `QueueGone`, `HeadMayBeOld`, `ShareListUnreadable`).

**What a host may call**, in short: the facades `BucketSetup` (with `SetupAttempt` and `SetupKeys`), `Repository` (`cannotStart`, `stamp`,
`backup`, `library`, `restore`, `links`, the cache calls, `clearSaved`, `forgetKeys`, `forgetLocal`), `LibraryVisit` (made by
`Repository.library`), `RestoreJob` (by `Repository.restore`) and `ShareLinks` (by `Repository.links`); what it gives them (`Host`,
`Destination`, `BucketDoors`, `ShareDoors`, `LibraryHost`, `BackupParts`, `BackupOptions`, and the ports `BucketDoor`, `ShareDoor`,
`BucketConsent`, `ShareConsent`, `SourceReader`, `BackupLedger`, `SecretWrap`, `CoreLog`, `PhoneSide`, `ThumbnailMaker`); one run to the bucket (`CloudBackup`, by
`Repository.backup`, with `BackupControl`); the engine a run to a drive uses (`BackupEngine`); and the data types that cross (design 2.7: setup results and `CloudWhy`,
the backup's records and ends, the library's state, rows, thumbnails and originals, the restore's state and checks, the share list's records
and the site). The consent rule is one per facade: a setup's attempt asks `Host.consent` before every request itself; a run and every
session a `Repository` opens read `Host.consent` when made (`cannotStart`, `stamp` and `savedCopies` too), and every bucket request is
left to the door, which must ask it again (`BucketGateway` does). The share service has a consent of its own, the share site's:
`ShareLinks` hands it to the `ShareDoors`, and `ShareGateway` asks it before every request. Still public for the app or its debug harnesses, and held back in a later step: `CloudSecrets` (the Back up page reads
the recovery code and the key's presence), `CloudState` (the backup status's lost ids), `ShareManifest`'s limits, `ShareSiteStore.FILE`, `UploadSlots.SMALL_BELOW`,
and what the restore harness builds its own engine from (`BucketReader`, `RestoreEngine`, `RestoreQueueFile` and its data, `LedgerOf`,
`ChunkedObject`, `CloudChunks`). The package keeps its rules in its
own tests too, with no app file read: `PackageLogTest` (a `CoreLog` line carries counts, ids and reasons, read whole, past any comma),
`PackageTextTest` (no em or en dash, UK spelling, no part of the phone maker's brand, no person's name) and, in `sealed-bucket/kotlin/transport-jdk/`,
`JdkNetworkGuardTest` (only `JdkTransport` opens a connection, the plain-http hooks stay `internal` and only `LoopbackNet` reaches them).

**A second host** (a desktop tool, a test) makes a run's target the way the app does, through three types in `backup/cloud/Host.kt` and
`Repository.kt`. `Host` is what the device gives: `keep`, a folder outside every device backup (the secrets, the index journal, the state,
the saved list, the restore queue, the share files); `cache`, a folder the system may clear (thumbnails, open originals, saved copies);
`wrap`, the `SecretWrap` that seals the secrets file; `doors`, a `BucketDoors` that makes a new `BucketDoor` for each client, so that a
cancel closes only that client's connections; `consent`, read when a run is made, which a host's door must ask again before every
request (the app's `BucketGateway` does; the package cannot make a second host's door do it); and
`log`. `Destination` is the place (host, bucket, folder, region); its `targetId`, `cloud:host/bucket/folder`, is the ledger's id and the
input of the stamp, and never changes. `Repository(host) { destination }` holds no key: `cannotStart()` says why nothing can start from
what is saved (no destination, no consent, a folder with one of the backup's own names, then secrets that are missing, kept for another
place or a master key of zeros, in that order), `stamp()` is what the device's records of this key and place are stamped with, and
`backup(parts, options, stop)` makes one run (`CloudBackup`) or says why there is none; each loads the secrets, copies what it needs and
wipes the rest. The run is the Rust engine's and needs `Host.transports`, plain ones, as the engine signs itself: `run(sources, control,
ledger, reader)` (null when another run holds the process's flag), then `unreachable`, `isThere` and `listed`, and `release` however it
ended. The host saves the run's ending itself (docs/RUST_WIRING.md, sections 4 and 5). `backupTarget` is the same run in Kotlin, kept for the
tests that compare the two. The names under `keep` and `cache` are fixed (`RepoFiles`, each
pinned by `RepoFilesTest`): a renamed one would leave a phone's key, journal or queue behind without a word. The app's doors are
`CloudSession.doors` (the policy of the saved host and bucket, a `BucketGateway`, a `JdkTransport`); a host without `transport-jdk`
implements `BucketDoor.send` itself and signs with `SigV4.sign`.

**Setting up a bucket** (section 6) goes through `BucketSetup(host)` in `backup/cloud/BucketSetup.kt`; the words, the order of the steps
and the commit (`CloudSetupFlow` and its `Cancel` in the app) stay the host's. A setup has no saved destination yet, so its `Host`
carries the consent the user gave for exactly the place on the form: the app makes one per Test connection (`CloudSession.setup(context,
consent)`, over `CloudSession.doors(consent)`). `attempt(to, credentials, stop)` gives a `SetupAttempt` over a new door of its own, so
`cancel()` closes only that attempt's connections; it gives null when the host may not reach `to` or its door is for another host or
bucket, and every request of an attempt asks `Host.consent` for its place first, whatever the door does. The attempt keeps no key:
`probe()`, `create(keys)`, `open(code)` and `writeMarker(keys)` are `CloudSetup`'s steps with the same results, `newKeys()` makes a new
recovery code and master key (the only way a host gets a new code), and the keys are a `SetupKeys`, whose master key a host cannot read:
`copy()` gives a step keys of its own (null once discarded), `discard()` zeroes the code and the key. `heldBefore(keys)` says what the
device holds before a keep (`NONE`, `OTHER_KEY`, `SAME_KEY_OTHER_PLACE`, `SAME_KEY_SAME_PLACE`; a saved file that names no place counts
as this place): the ledger's rows go for the first two, the local records for all but the last. `UNREADABLE`, a file that does not open
now, stops the setup: ask before `create` or `writeMarker` and again right before the ledger is cleared. It wipes what it loaded. `keep(keys)`
writes the key id, the application key, the code, the master key and the place to the secrets file, over what was there, and throws an
`IOException` when it cannot (`SetupKeepFailed` says why); it never writes over a file that does not open. **A `Host` with `transports` has the
Rust engine's setup** (`engine/EngineSetupOf.kt`: no door is asked, and the master key never leaves the engine); one without has Kotlin's, which
the same tests hold beside it. The attempt's client tries each request up to 5 times and writes to `Host.log`, as a run's does.

**Share links for a second host.** `Repository.links(doors)` gives a `ShareLinks` (`backup/cloud/ShareLinks.kt`): the list of links this
device made and the share site, both in `keep` under fixed names (`cloud-shares.json`, sealed with a key made from the master key and
stamped for the destination; `share-site.bin`, sealed by `wrap`). It holds no key. `list(block)` makes the list's keys from the saved
secrets for one call and wipes them after the block, a throw from it too (what it loaded is wiped before the block runs); it is null when there is no destination or
its key cannot be opened here (none, another place's, a master key of zeros). The bucket's consent is not asked: the list is on the
device, and cancelling a link needs only the share service. `liveCount(nowMs)` is Stop using's count (0 without a list, null when it is
there and cannot be read); `site()` and `saveSite(site)` read and write the site of the destination now; `forget()` removes both files and
their temp files and needs no key. `service()` makes a new `ServiceRegistrar` for one operation over a new door from the host's
`ShareDoors` (`open(host, consent, token)`, null for an address the host may not use), or is null without a site or a token; the consent
and the token it hands the door read the sealed site again each time they are asked. **Asking that consent before every request and
reading the token for each one is the door's duty**: the package cannot see what a second host's door sends, so a door that asked once
would let a withdrawn consent through. The app's doors are `ShareStores.doors` (`SharePolicy.forSite`, a `ShareGateway`, a `JdkTransport`
and the app's user agent), which ask both on every request. The package does not check that a door goes to the host it was opened for (a
test's door to the fake service on 127.0.0.1 is opened for the site's host): that is the door's duty too. `ShareLinksTest` (7, in
`sealed-bucket/kotlin/transport-jdk/`) holds all of this against the fake share service.

**Forget (Stop using, a new destination) for a second host.** The host stops its own restore first and clears its own ledger rows of the
destination (the step that can fail on a full device goes first), then calls `Repository.forgetKeys()`, which removes the secrets file and
leaves the device key behind `wrap`, and `forgetLocal(phone)`, which removes, in this order, the library's saved list, the restore's queue
(the hidden rows it names through `phone`, which must delete only a hidden row of the host's own, then the file), the caches (thumbnails,
saved copies, what is open), the links and the share site, then the index journal and the state. Neither reads a key. A queue file that will
not go is logged and the rest goes all the same: it is bound to this destination's stamp. `RepositoryForgetTest` holds the order and the
names; the app's `CloudStores.forgetNow` and `clearLocal` are this sequence over `CloudSession.phoneRepository`.

**A second host's restore** goes through `Repository.restore(parts)` (`backup/cloud/restore/RestoreJob.kt`), where `parts` is a
`LibraryHost` (the network now, the phone's media library as a `PhoneSide`, the backup ledger). The job is the queue file
(`cloud-restore.json` in `keep`, its stored names unchanged, with its step log `cloud-restore.json.log` beside it while it runs, 13.19) and one engine run; scheduling, notices and any gate of the host's
own stay the host's. Its queue operations need no key and no network (`state`, `stop`, `continueNow`, `retryFailed`, `pause`, and `clear`,
which deletes the hidden rows the queue names before the file). A host with no gates of its own calls `begin(items, allowMetered, phone)`
(false: the destination cannot be read now, or a queue of it has not ended; a queue another destination left is forgotten first; an
`IOException` when a file cannot be written or removed) and `run(scope, stop, onState)`, which opens a read-only session in a child of
`scope`, runs the engine over it and ends it before it returns, whichever way it ends (`Run.Ended`, `Run.Cannot(why)`, `Run.NoQueue`); its
keys are wiped a moment after, on the session's close thread. On `Run.Cannot` a queue still going is saved as the app's run saves it:
refused with the reason, or paused by the system when there is none, so it waits for Continue. One run at a time is the host's to keep: a
second run while one goes finds the flag taken and saves the queue as paused for a backup. The app has gates between opening and running (a
run of an older tap never enters; a run still ending is waited for), so it uses the steps those two are made of: `open(scope)` (through
`RestoreWiring.open`, which the debug harnesses replace), `queueOf(session)` (its `allowMetered` goes into the stop), `runIn(session, stop,
onState)` and `beginIn(session, items, allowMetered, phone)` inside the scheduler's restart. A run never goes while a backup does: the job
gives the engine `BackupRunning.global` itself and takes no other flag (owner decision 8: the queue is paused for the backup). On mobile data
a run reads the list only when its queue allowed mobile data, as it reads the files. The sheet's `check(chosen, backupActive,
restoreWorkActive)` reads the phone's access and free space, then the two lambdas, on an IO thread; `RestoreFacts.chosen` makes `chosen`
from the rows the screen shows. The list a run names files from is the library's index over the run's session, with the saved list in
`keep/cloud-library` (`RestoreJobRunTest`).

**The library of a second host** (step 8 stage C). `Repository.library(LibraryHost)` is one visit of the cloud library and its viewer, a
`LibraryVisit` (`backup/cloud/library/LibraryVisit.kt`, the app's `BucketLibrary` until step 8, its logic unchanged): the real `CloudLibrary`
(`state`, `read`, `details`, `olderCopies`, `phonePlace`, `thumbs`, `originals`, `clearSaved`) and the share sheet's `ShareMaker`, with
`screenStarted`, `screenStopped` and `end` for its session's life. `LibraryHost` (`backup/cloud/LibraryHost.kt`) is what a visit needs of the
device besides `Host`: `link` (the network now), `phone` (its media library, a `PhoneSide`), `ledger` (what was backed up), `uriOf` (where a
phone's file opens), `privateFolder` and `savedCap`, each read again when it is needed. Under it the package makes, from the host's folders,
the session (`Repository.reader`: the run's reasons not to start in the run's order, a new door for each client, two tries a request, closed
with its scope and wiped on a reason, on no door and on a throw), the saved list in `keep/cloud-library`, the thumbnails, saved copies and
open originals under `cache` (`LibraryCaches`, the one place that makes them, so each measures the volume its files go to) and one look at
the phone a session. The visit writes to `Host.log` under the tag `CloudLibrary`, as it did in the app. The caches have four calls of their
own, for screens with no visit: `savedCopies(cap)` (the counts of the destination in use, `SavedCopies`; another key's copies go),
`sweepSaved(cap)` after a new cap, `sweepOpen(cap)` at start and when the host comes back to the front (the host runs it on a thread of its
own, one at a time), and `clearSavedCopies()`. All of it blocks or suspends as `CloudLibrary` says; nothing is a platform type.
`Repository.libraryParts(LibraryHost)` and `Repository.reader` are held back (`@SealedBucketInternal`, for the package's tests); the
`Repository.clearSaved()` call is the Back up page's Clear with no visit open (the saved list, the thumbnails, then the kept originals). The
app makes its visit through `CloudLibraryWiring.visit` (the debug harness gives a repository whose doors reach its own bucket) and gives `phoneLibraryHost` (`ui/cloudlib/PhoneLibrary.kt`; a screen makes its visit on the main thread, so the
ledger it gives is asked for at its first question, `BackupStores.ledgerOnUse`) and keeps the cap setting (`CloudCaches.setCapBytes`,
which writes `cloud.json`), the foreground sweep trigger and Stop using.

## 13. Phase 2: the cloud library and restore

Phase 2 reads the bucket of section 1 and writes **only to this phone**. Nothing here writes, deletes or repairs anything in the bucket (only a
backup run does, section 7). This section says what was built, what was checked and what only a real bucket or phone can
confirm.

### 13.1 What was built

- **A read-only session** (`library/CloudReader.kt`, made by `Repository.reader` for the screens' visit and the restore (`Repository.library` and `restore` open it) and by `Repository`'s `contentsFor` for a backup
  run's list of what the bucket holds (13.14), both through the app's `CloudSession.doors`, the one place that builds a `BucketGateway`): the saved choices,
  secrets and the v1 reasons not to start, the consent read again before every request, **two tries per request** (`INTERACTIVE_TRIES`: one wait of
  a second or the bucket's `Retry-After`), the repository check once a session (`repo.json` newer than 1 refuses; `k` must open to this phone's
  master key; a missing `k` is a note, never a write), and a close that ends every request and wipes the keys when the screen's (or the run's)
  scope ends.
- **Originals in chunks** (`library/CloudChunks.kt`): the 2,088-byte head once per file (its authenticated size must be the list's), then windows of
  whole chunks per ranged `GET`, each opened with its own counter and the last flag; only a `206` with exactly the `Content-Range` asked is read.
- **Caches** (the package's `LibraryCaches.kt` under `Host.cache` since step 8; the app's `library/CloudCaches.kt` keeps the cap, the sweep trigger and Stop using): sealed thumbnails in `cache/cloud-thumbs` (those seen in the library and the previews of photos Free up space moved; 256 MB since 13.9, 64 MB at this step, least recently seen out first, nothing new under 1 GB
  free), what is open now decrypted in `cache/cloud-open` (deleted on close, swept on a thread at app start, removed by Stop using). Both are
  measured against the free space of the cache folder's volume. The library's saved list is `no_backup/cloud-library` (the index's segment cache).
- **The restore** (`restore/`): a durable queue (`no_backup/cloud-restore.json`: object ids, steps, the hidden row's address and the bytes written,
  never a name; a going restore adds one line a step to `cloud-restore.json.log` instead of writing the list again, 13.19), the engine (`RestoreEngine`: match, room, a hidden row whose address is saved before a byte is written, fetch in windows, verify,
  the file's own date, publish, record the ledger row), the phone port (`AndroidRestorePhone`) and the worker (`RestoreWorker`).
- **The phone port** writes only into **a new hidden (`IS_PENDING`) row of this app**: in the folder the file came from, else under
  `Pictures/Restored/<folder>`, else `Pictures/Restored/` (a folder with a `.` or `..` part only ever goes there). Open, publish and delete look at
  the row first and refuse anything that is not this app's own hidden row, **and** the update and delete themselves carry the selection
  `is_pending = 1 AND owner_package_name = ?`, so MediaStore itself refuses a shown row or another app's. A publish must change exactly one row and is
  read back after (the backup's key of the new file, through the same `BackupSelection.sources` rule, and `DATE_MODIFIED`). Just before the publish
  the hidden file is given **the photo's own date** (when it was taken, else when it was last changed) through the file layer, by the path
  MediaStore gives for that row only under the same selection, and read back; the publish scan then dates the file by it. A phone that refuses
  publishes the file all the same with the time it has, and the restore counts it (`RestoreState.datesNotKept`, "the original date of N could not
  be kept"); it never fails a file for it. A name that is taken
  gets MediaStore's own new name; nothing is ever overwritten. Files are written with `pread`/`pwrite`/`ftruncate`/`fsync` on an `rw` descriptor; a
  full disk is "no room", never a failed file. At the start of a run the port removes hidden rows a kill left between a create and the save of its
  address, but only provable ones: this app's, hidden, untracked, made before this process, empty, and in a folder and name a waiting item would get.
- **The worker** is a `dataSync` foreground job, unique `cloud-restore`, channel `cloud_restore`, notifications 4128 (progress, counts only, Stop) and
  4129 (the end, only when no screen of the app shows, never for the user's own Stop). Wi-Fi (`UNMETERED`) unless mobile data was allowed for this
  restore (`CONNECTED`); never the charger. **After any stop it waits for a tap**: WorkManager's own rerun (`runAttemptCount` above 0) transfers
  nothing, saves the queue as paused by Android and cancels its own work; a foreground Android refuses pauses the same way, so a restore never runs
  as plain background work; a stop while running ends the run at that step, saved inside `NonCancellable`, and cancels the work. Stop is counted
  before its cancel (`RestoreStopReceiver`, not exported), so the end is the user's Stop and never a pause. Continue, Try again and Restore queue
  fresh work with `REPLACE` (attempt 0) after the run before has left; nothing else queues it, and nothing ever retries. A rerun that finds the
  progress notice a killed run left (Android starts WorkManager's foreground service again with it) takes the foreground for a moment under the
  same id, with a paused notice, so WorkManager lets its service and the notice go when the rerun ends; it still transfers nothing.
- **Statuses**: `PAUSED_BACKUP` (a backup got in first; the two never run together through `BackupRunning.global`) and `CANNOT_TELL` (photo access
  became partial, photo location access was turned off, or MediaStore did not answer: nothing is skipped or restored on a guess).
- **Stop using** (and a new destination) stops the restore through its counted gate and waits for it **before** the ledger rows of the bucket go
  (a restore writes them), then removes the library's saved list, the queue (its hidden rows through the port, then the file) and both cache
  folders, then the v1 files. Restored files stay in the library.

### 13.2 Rules worth knowing

- **Two tries per request** apply to the restore too: a burst of `503` answers longer than one wait pauses the restore ("the network"), and Continue
  goes on from the last synced chunk. Kept on purpose (one client rule for every reader).
- **A size mismatch after a publish.** An item whose published row reads back with another size than the list's counts as not restored (not
  written), and **the engine does not ask to delete it** (the port would refuse too: the row is shown). The file stays in the library (it passed
  every check before it was shown) and gets no ledger row, so the next backup takes it as a new file; a Try again may make a second copy, never a
  loss.
- **The date of a restored file.** MediaStore drops a `DATE_TAKEN` given to a hidden row when the row is published, and its scan dates a photo by
  its EXIF date only with a time zone, or near the file's own time; a PNG has no date inside. So the restore sets the hidden file's time to the
  photo's date before the publish: a JPEG then gets its `DATE_TAKEN` back from its EXIF, and every file's `DATE_MODIFIED` is that date (what a
  gallery falls back to). A video keeps the date its own container says. The ledger row is written from `DATE_MODIFIED` read after the publish,
  so the next backup uploads nothing either way. Measured on an emulator only (13.4); One UI's file layer may differ (13.5).
- **Clear and Stop using read the queue without a key** (the keyless view keeps the file's own stamp and never begins a queue). They delete only
  hidden rows; a file published just before a kill whose ledger row was not written yet is backed up again by the next backup (a second copy in the
  bucket, never a loss). A queue another destination left is removed at the next Restore.
- **Names come only from the list.** A run reads entries through the session's list: the library's index, made by `Repository.restore` with the
  session (the debug harness's sessions too: its repository's doors reach its own bucket). The list must answer null only when a complete list lacks the id (the item then fails as missing) and throw when it cannot
  be read whole.

### 13.3 What the JVM tests check

The real engine over the real phone port, with MediaStore behind a fake that applies the same selection rules (`FakeRestoreStore`): a kill at every
change of a restore (nothing unverified is ever shown, no hidden row is left, the ledger rows are the ones `BackupSelection` gives); every refusal of
the port (a shown row, another app's row, a publish that changes 0 or 2 rows, an insert Android refuses, a short write, a full disk); the worker's
gate, stop reasons, constraints and the order of its calls (read from the source, as `BackupSchedulerTest` does: WorkManager does not run on the JVM);
the queue's keyless view and its one lock per file (a card's Stop waits for the worker's save); the sheet's refusals; the Stop using order. Every
safety rule was mutation-checked (the code edited, a test seen red, the file restored from a copy): 23 mutants for the port, 33 for the worker,
notices, queue and engine statuses, 14 for the caches, the forget order and the network mapping, 3 for an overwrite on a clash and the
ledger's clear, 2 for the publish guard and the card's first look, and 21 for the file's date (where it comes from, that it is set on the hidden
file before the publish and only there, that a refusal fails nothing and is counted), a shown file never deleted on a size mismatch, and the
rerun that lets go of a killed run's notice, all killed.

### 13.4 What was seen on an emulator

An emulator of its own (Android 15, API 35), the debug APK, photo, video and photo-location access granted, **no network**: the debug
`RestoreHarnessActivity` seals synthetic files with the real format into files of the app's own and reads them back with the primitives `CloudChunks`
uses (no client, no gateway; `CloudChunks` itself is checked on the JVM only), then runs the **real** engine and phone port into the emulator's
MediaStore. Every row it made was this app's own and named `rh_`, and all were deleted after.

- **Photo, PNG, video:** each was published with exactly the backed-up bytes (SHA-256 read back), in its own folder.
- **`DATE_TAKEN` does not survive the publish** by itself. The value given to the hidden row is kept while it is hidden and replaced by the
  publish scan: a JPEG whose EXIF has a `DateTimeOriginal` but no `OffsetTimeOriginal`, and a PNG, came out with **no `DATE_TAKEN` at all** (also
  after a later rescan), and an update of `DATE_TAKEN` on the shown row changed nothing; so, without more, a gallery that falls back to
  `DATE_MODIFIED` would show them on the restore day.
- **With the file's own date set before the publish (built, 13.1), through the real port:** the JPEG without an offset came out with its EXIF date
  as `DATE_TAKEN` (2021-06-15 10:20:30 local, the list's date) and that time as `DATE_MODIFIED`; the photo whose name was taken (`rh_clash (1).jpg`)
  the same; the PNG with no `DATE_TAKEN` (none is inside it) and the list's date as `DATE_MODIFIED`; a JPEG with no EXIF and no date taken in the
  list, the list's modified time; the MP4 its container's date as `DATE_TAKEN` and the list's date as `DATE_MODIFIED`. A rescan moved none of them,
  the ledger rows equalled them, no date was counted as not kept, and the photo already on the phone was still found by its bytes. **Emulator only**:
  One UI's file layer may treat a file's time differently (13.5); a phone that refuses publishes the file with today's time and says so.
- **`DATE_MODIFIED`** read back at the publish equalled the ledger row's modified time for every restored file, and a rescan did not move it.
- **A name clash** gave `rh_clash (1).jpg`; the file that had the name kept its bytes. **A folder Android refuses** (`Android/data/...`) went to
  `Pictures/Restored/Android/data/...`.
- **The same photo already on the phone** (another folder, with location tags) was found by its bytes and left out: no new row, and a ledger row for
  it. With photo-location access, a plain read and `setRequireOriginal` both gave the original bytes; `MediaStore.getRedactedUri` gave other bytes of
  the same size, so the port's redacted view is a real one.
- **Item 4 on the device:** the real backup engine over the real library (the harness's files only, through `BackupSelection`), with a target that
  behaves as the bucket's (by id, the ledger believed) and counts uploads: of 7 files it would upload 1, the photo that was on the phone before under
  the clashing name. The restored files and the one found by its bytes: nothing. The same again with the dates kept.
- **A kill mid-file** (`kill -9` with 6 MiB synced, 7 MiB written): after the restart the hidden row was still hidden and this app's, its file 7 MiB
  long (its `SIZE` column said 0), and it **opened `rw` in the new process**. The resume cut it to 6 MiB, hashed that part again, fetched the rest,
  passed the hash and published that same row: no second row.
- **No room:** an item larger than the free space ended "no room" with the space it needs, before any read and with no row made.
- **The worker:** its notification (4128, channel `cloud_restore`) said "Restoring photos" and "0 of 1, 0 B of 14.9 MB", ongoing, with one action;
  a run that ended with no screen of the app showing left 4129 "Restore done", "Restored 1."; Stop (the call the receiver makes) ended it as stopped,
  work cancelled, no end notice. After a `kill -9` mid-run, **WorkManager started the process again by itself about 24 seconds later and ran the work
  with attempt 1: the gate paused the queue, cancelled the work and read nothing.**
- **Found, then fixed:** after that rerun, WorkManager's restarted foreground service kept the old "Restoring photos" notification (still there a
  minute and a half later) until the next restore took the foreground. With the fix (13.1: the rerun that finds it takes the foreground for a
  moment under the same id), a `kill -9` mid-file was followed by WorkManager's rerun about 30 seconds later: the gate paused the queue, the rerun
  took the foreground, WorkManager stopped its service when the work ended, and **no notification of the app was left** (none a minute later
  either); the queue was paused by Android, the work cancelled, nothing read.
- **Not seen:** a tap on the notification's own Stop (the receiver is not exported, so adb cannot send it), a foreground refused to a start from the
  background, Android 15's `dataSync` limit.

### 13.5 What only a real bucket or phone can confirm

B2's ranged `GET` answers (`206` and an exact `Content-Range`, section 12: if B2 answers `200`, opening and restoring refuse loudly); video seeking
and a 4 GiB restore over real latency; Android 15's `dataSync` limit ending a restore on a device, and whether `onTimeout` reaches the worker
cleanly; a foreground start refused on a real Samsung; One UI's MediaStore (its renames, `DATE_TAKEN` after the publish scan, a pending row reopened
after a kill, and **the file's date set through its file layer**: whether it takes, and whether its scan dates a JPEG without an offset by it);
whether the stale notification after a rerun happens on a phone, and whether the rerun may take the foreground there to let it go; how long a
30-second wait for a run that will not leave is in practice.

### 13.6 The integration: the real engine behind the screens

What wave 4 added on top of 13.1 to 13.5, and what it checked.

- **The real library** (`backup/cloud/library/LibraryVisit.kt` in the package since step 8; the app's `BucketLibrary` before): one visit of the Cloud library (its list and its viewer) over a session of
  `Repository.reader`, with the index (`LibraryIndex` over the segment cache in `no_backup/cloud-library`, private folders read now), the
  thumbnails (`ThumbStore`) and the originals (`CloudOriginals`). The session is closed when no screen of the visit is started (its keys are
  wiped) and opened again at the next need; the visit ends with the library's back stack entry. Photos holds a visit of its own, with no network,
  while it shows photos that are only in your bucket (docs/CLOUD_GRID.md): their kept thumbnails are opened with it, and its keys are wiped when Photos stops. A second visit shows the saved list at once and
  then checks the bucket; a list checked less than a minute ago is not listed again when a screen comes back. The index's states map as the index
  builder wrote: no answer from the bucket is "Refused, no connection" with the saved rows, a refusal is its reason. Network state comes only
  from `DeviceConditions` (through `DeviceLink`).
- **Mobile data** (decision 1): nothing goes over mobile data until the tap, and the tap holds for that visit's list and thumbnails only; an
  original asks for its own tap every time. A new visit asks again.
- **"On this phone" marks**: `PackedRows.withOnPhone` from `LocalMatch` tiers A and B, one match a visit off the main thread, with the phone's
  library read once (a phone that cannot be asked marks nothing, and Info asks it again later).
- **The restore's list** (`backup/cloud/library/LibraryRestoreList.kt`, made with each run's session by `Repository.restore`): one visit a run
  over the run's own session, mobile data only when that restore allowed it; null only from a whole list, a part that cannot be read or a bucket
  that does not answer pauses the run (never "missing").
- **One seam in an engine file** (`LibraryIndex.kt`, additive): the last 4 parsed segments are kept for name look-ups, so a selection of
  thousands opens each segment once instead of once per name.
- **Routes** `cloud-library` and `cloud-viewer` (`ui/cloudlib/CloudRoutes.kt`): the visit is a view model of the library's entry, shared by the
  viewer; only object ids go into saved state (the viewer's current id; after the process ended it comes back on that one id). The library
  route checks for itself that a bucket is the destination and its key is on this phone, and goes back at once otherwise (any app can ask the
  main screen for a launch route). The Dot shutter does not play into or out of the cloud viewer, as for the Photos viewer.
- **The Back up page**: a Cloud library row under the bucket's Destination ("See what is in your cloud and put photos back on this phone"),
  only with the key on this phone; the restore card under the status card (no Open Back up there; Show them opens the library on Not restored);
  **Back up now off** while a restore goes, with "Restoring from the cloud. Back up when it ends." The start handle Free up space shares
  (`rememberStartBackup`, now a `StartBackup`) starts nothing then and says so (a backup started under a restore would find the flag taken and
  do nothing), also after the notification question.
- **Stop order**: Stop using and a new setup stop the restore before the backup (`RestoreScheduler.stopAndWait`, then
  `BackupScheduler.stopAndWait`): a restore holds the flag the backup's stop waits for, 30 s for nothing otherwise. The Stop using dialog names
  the library's saved list and thumbnails and an unfinished restore.
- **Launch route** `cloud-library` (`AppLaunch.ROUTES`), opened over the Back up page. **Not done here:** the restore's notification
  (`RestoreNotifier`, in `restore/RestoreWorker.kt`) still opens the app as it was; it needs `AppLaunch.intent(context, AppLaunch.ROUTE_CLOUD_LIBRARY)`
  (done in 13.7).
- **Privacy rows**: every place that says what notifications and background work are for (the Privacy page, `PRIVACY.md`, the README, the
  policy, both site pages, `docs/play/PERMISSIONS.md`) names a restore from a cloud backup, and `PrivacyClaimsTest` holds them to it.
- **Shared files changed**: `GalleryApp.kt`, `AppLaunch.kt`, `ui/AppRoot.kt`, `ui/backup/BackupEntry.kt`, `ui/backup/BackupPageText.kt`,
  `ui/backup/CloudSetupPage.kt`, `ui/backup/CloudText.kt`, `ui/components/dot/DotShutter.kt`, `settings/PrivacyReport.kt`, and in the screens
  builder's files small additive parameters (`CloudViewerScreen.onShown`, `CloudLibraryScreen.startFilter`, `RestoreCard.onOpenBackup` nullable).
- **Checked on the JVM**: `BucketLibraryTest` (13), `LibraryRestoreListTest` (6), `CloudRoutesTest`, `BackupRestoreGuardTest`, and new cases in
  `BackupPageTextTest`, `RestoreCardPageTest`, `RouteTest`, `AppLaunchTest`, `DotVariantsTest`, `CloudTextTest`. Mutation-checked, all killed: 14
  for the library (the metered tap in each place, the session's close, the recheck window, the saved-list prime, the marks, a phone asked per
  row, the worker's list) and 16 for the integration (Back up now off in each place, the stop order in both places, the gate of the row, the
  card's queue and the route, the viewer's saved id, the launch route, the shutter).

**What was seen on an emulator (the merged build).** emulator-5556 (Android 15, API 35), the debug APK, photo, video and location access
granted, **no network**: the debug `CloudIntegHarnessActivity` seals 66 synthetic files on the phone with the real format (`IntegHarness`: 60
photos over months, a large PNG, a 10-second video, one already on the phone, one whose original is missing, one whose last chunk is damaged, one
from a blurred folder; 4 index segments, thumbnails, `repo.json`, `k`) into files of the app's own, keeps a destination as setup keeps one (host
`s3.harness.invalid`, which never resolves; a key made at run time), and while it is seeded the visit (`CloudLibraryWiring.visit`) and the
restore's session (`RestoreWiring.open`), both the package's over a repository whose doors the harness gives, read those files through `MemBucket`, a `BucketTransport` that answers `ListObjectsV2`, ranged `GET` and
`HEAD` and refuses every write. Everything above the transport is the real code: gateway, client, reader, index, caches, screens, scheduler,
worker, engine, phone port. All rows it made were deleted after.

- **The Back up page** showed the Cloud library row under Destination; the library opened from it with the real reads (`repo.json`, `k`, one
  listing, 4 segments, then thumbnails only for tiles on screen; scrolling read 32 more). The blurred folder's tile was blurred and read "in a
  private folder"; the photo already on the phone was marked ("on this phone"). Footer: "66 items, 10.1 MB in the bucket. List as of 16:45".
- **A photo** opened with two ranged reads and was drawn at full size. **After a kill in the background** the viewer came back on the photo it had
  been swiped to (one page), and Back showed the saved list at once (one listing to check it, no segment or thumbnail read).
- **The video** played and a seek to three quarters went to 0:09 of 0:10 (the whole video was inside the chunks already read).
- **Select all and Restore** (66): the card at the top of the library and on the Back up page; there, "Restoring from the bucket. Back up when it
  ends." above a greyed Back up now, and a tap on it started nothing. Stop: "Stopped. Restored 11 of 66." with Continue and Clear, and Back up now
  on again. **A kill -9 mid-restore:** WorkManager started the process again by itself and ran the work with attempt 1; the gate paused it and
  read nothing. The card then said "Paused: Android allows long transfers about 6 hours a day, or the app was closed. 51 left."; Continue finished
  it: "Restored 62, 2 already on this phone. 2 could not be restored: 1 is damaged in the bucket, 1 is missing.", no hidden row left. Show them on
  the Back up page opened the library on Not restored with those two. (The blurred folder's photo had the same bytes as another synthetic photo,
  so the restore found it on the phone by content while its tile, marked by the cheap tiers only, stayed under Not on this phone.)
- **Dot dark** (the Back up page with the card, the library) and **font 2.0** (the card's words and buttons wrap, the row wraps). Seen, not
  changed (not this work): the status card cuts the bucket's name to one line, and Change squeezes the Destination row at font 2.0.
- **Stop using**: the dialog names the saved list, thumbnails and an unfinished restore; after it no destination and no Cloud library row, and
  the saved list, thumbnails, open files and queue were gone; the restored files stayed.
- **The launch route**: without a cloud it went back at once (Back up page; Back went to Settings); with one, and the notification's flags, the
  app opened on the library over the Back up page.
- **Not seen:** Classic dark and Dot light; the mobile-data ask on a phone (the emulator was unmetered: JVM tests only); TalkBack itself (its
  words were read from the accessibility tree); a video longer than one window; the restore notification's tap (not changed, above).

**What only a real bucket or phone can confirm (added by the integration):** the library's and the restore's reads against B2 or R2 (listing
pages, ranged reads and their latency, the `INTERACTIVE_TRIES` rule under real 503s); the mobile-data ask and the visit's tap on a phone that
switches between Wi-Fi and mobile data; thumbnails and Select all with thousands of items over real latency; Stop using while a real restore holds
the flag (the 30 s wait the stop order avoids).

### 13.7 The fix round: engine and restore

What three reviews found in the engine and the restore, and what changed. Every change has a JVM test that fails without it (mutation-checked:
104 mutants, all killed). Nothing here was seen on a phone or an emulator: the restore notification's tap, the late-start pause and the
Continue that lands while the run before is still ending are checked in code only.

- **Names only from a list read whole** (`LibraryIndex.entryOrThrow`): a part that cannot be opened, or a list that was not read, throws; the
  screens' `entry()` still answers null. The restore's list (`LibraryRestoreList`) stops a run with the bucket's reason (`CloudUnavailable`), and
  a list the network withholds pauses it for the network (`ListUnreachable`: offline, mobile data not allowed, no answer), also for an id the
  saved list does not name. The paused notice says "the connection" when mobile data was allowed.
- **The listing**: cut at a token it gave before, at 20 pages or at 10,000 segments (the list is then not whole and the saved copies stay); a size
  no sealed segment can have is not fetched; a body over the limit is remembered (manifest `big`) and not fetched again at that size; a saved
  copy is read only at its listed size; the manifest and the sweep come after the fetches, so an interrupted visit is not read as damage later.
- **The segment cache**: a `stamp` file beside `list.json` (a damaged `list.json` under the same stamp keeps the copies); every write beside a
  file has a name of its own (`<name>.<process>-<n>.tmp`), and a sweep removes only another process's.
- **The network rule before every request**: before every photo window and video window (a photo opened on Wi-Fi does not go on over mobile
  data); before the restore's repository check; and the repository check (`CloudReader.checkRefusal`) before the first thumbnail or original
  of a session, so another backup or a newer format says so instead of "damaged". A thumbnail asks it inside its lane (a tile that
  scrolled away asks nothing); a video asks it outside its lock (a close never waits).
- **Closing**: a scope's end closes the reader at once and wipes its keys on a thread of its own; a far seek's abandoned client stops at its
  next look, even inside a `Retry-After` wait.
- **Thumbnails**: a trim goes down to 90% of the cap, each file read once.
- **Private folders marked during a visit**: a row keeps its folder as a number into the list's distinct folders (about 4 bytes a row), and
  `isPrivate` asks the marks as they are now; the backup's own mark (v1's `p`) stays a reason. The store of the marks is one per process
  (`PrivateFoldersStore.of`), so the cloud library sees a mark made during a visit from the next page or tile it draws (what is already on screen is not redrawn: the rows are not Compose state; section 13.8). Given the set of marks (`LibraryIndex(privateMarks = ...)`)
  each folder is looked up once per change; without it, once per look (one set look-up). 100,000 rows in 5,000 folders stay under 16 MB.
- **Setup and a restore that did not stop**: "The restore did not stop. Try again." (`RestoreDidNotStop`), not the words about free space.
- **The listing, bounded by what is kept** (after a second review): strays are counted, not kept; segment names stop at 10,000 and the listing
  with them; a page's entries past the 1,000 asked for are not read; a continuation token over 1 KiB ends the listing; the cap is 20,000 objects
  (and 1,000 pages for a listing of empty pages), so a provider of small pages still lists a long bucket whole. Each of these makes the list not
  whole. Segments a full phone cannot save stay in memory up to 64 MiB a visit; the rest count as unreadable.
- **The restore, after the second review**: a start held back past a minute while the network is fine pauses as Android's (not "the Wi-Fi went
  away"); the stop wait marks only the run that was inside when it began; Clear (`RestoreQueue.clearNow`) refuses when the run did not stop and
  keeps a queue a tap made meanwhile; a run whose end was not told lets the card read the queue again. The tap check does not ask for a validated
  network yet: that is one line in `ui/models/DeviceConditions.kt`.
- **The marks' store** is healthy again once the marks are written whole after a damaged file was put aside (a newer version's file never is).
- **Restore, the ledger row**: saved with the row as published (`shown`: media id, size, modified time); a resume records it only when the row
  is still exactly that, and a kill between the publish and its save gives no row (the next backup uploads that file once more, never an
  edit left out). The cross-run hash set is gone: a restored file deleted since does not make a later entry of the same bytes "on this phone".
- **Restore, the sheet**: the counts come from the library's rows (on this phone or not, sizes), so a selection of thousands needs no look-up
  per id; the screens pass the rows (`PhoneRestoreQueue(context, details, rows)`).
- **Restore, the tap**: Restore, Continue and Try again refuse on a network the restore may not use (`RestoreQueue.networkNow`), and the work
  carries the tap's time: work that starts more than a minute after it with no screen showing pauses for the network and transfers nothing.
- **Restore, the queue file**: only `content://media/` Uris, and a Uri for every row being written or shown, or it is no queue; a save never
  makes a removed queue again (`QueueGone`, a quiet end with nothing said); a hidden row whose Uri could not be saved goes at once.
- **Stop using**: `RestoreScheduler.stopAndWait` answers whether the run left, and a run that did not leave is not waited for twice.
  `CloudStores.forgetNow` stops once and answers `DONE`, `NO_ROOM` or `RESTORE_RUNNING` (nothing forgotten but on `DONE`; `forget` keeps its
  Boolean); `forgetLedger` throws when the run did not stop, so a setup keeps nothing; `forgetLocal` goes on (it runs after the setup's point
  of no return, and a stopped run writes no ledger row and saves no removed queue). A run tells the card its state only while no newer tap,
  Clear or Stop using owns the queue.
- **The worker**: no foreground update for stopped work; a new run clears the "Restore done" line; a Continue that lands while the run before
  is still ending starts nothing and leaves the queue as what is true (a stop stays a stop, a run being stopped is paused); the notification's
  tap opens the Cloud library (`AppLaunch.ROUTE_CLOUD_LIBRARY`, request code 5).
- **Not changed**: Free up space cannot show its backup words during a restore (a restore exists only for a cloud destination, which Free up
  space refuses first). A list that is not whole still pauses a run as `PAUSED_SYSTEM`; no status fits it better without a new one.

### 13.8 The fix round: screens, privacy and words

What the same reviews found in the screens, and what changed. Every change has a JVM test that fails without it (mutation-checked: 124
mutants, all killed but one equivalent one, whose redundant line was removed). Seen on emulator-5556 (Android 15) with the integration harness unless marked "code".

- **The viewer's cover** (`CloudVeil`, docs/PRIVATE-BLUR.md): the item opened by a tap is pinned when the viewer opens (none after the process
  ended); a private page reached by swiping shows the blurred thumbnail with "Blurred. Tap to show", opens no original, plays no video and offers
  no Info until shown. Seen: swiping from a normal photo onto a private photo and a private video (both covered, no decoder started until the tap;
  this emulator has no Vault, so the tap showed at once and the lock was not seen). An entry whose list is not read yet asks the folders marked
  now. Seen after a kill: the restored viewer covered a photo of a folder marked since.
- **Screen off**: a video holds (the player lets go of its source and keeps its place; seen: the decoder released, nothing read while off), no
  new session opens while no screen of the visit is on, the player's buffer is 4 to 10 s; seen on a normal video: back at its place (0:03),
  paused, and Play went on from there. A photo whose open was cut short opens again on return (seen).
- **The grid**: tiles are made again only when the list, the chip or the failed items change (code); the screen made again after the viewer
  starts on the tiles and the chip it was left on (seen: no "Nothing here" frame, the Videos chip kept); tiles not made yet draw nothing; a
  "not now" tile is never kept in the loader's memory and is asked again after the screen comes back (code); a list read again keeps the chosen
  tiles it still has (code).
- **TalkBack on a tile** (code): Restore only while the bar's Restore is on; Info opens the Info sheet over the grid and is not offered for a
  private entry while "Blur also in the viewer" is on. The sheet holds the secure window while it shows when the entry was private when Info
  opened or is private now (also when the list is read again without it), and its own window is `SecureFlagPolicy.SecureOn` (a sheet is a
  window of its own and does not take a flag set after it opened; the shared sheet passes its properties on in Classic and Dot).
- **Restore** (`RestoreQueue.networkNow`): the sheet queues nothing offline or on mobile data without its switch, nor when the destination does
  not open as the run opens it, and says why above its button (at font 2.0 the words were first at the end of the scrolled facts, off screen;
  after the move seen offline in Classic and Dot at font 2.0). Continue and Try again say why instead of changing nothing (seen offline, Classic
  1.0 and 2.0, Dot 2.0, where the words now take the card's mono face). Every card that is not going has Clear (pauses, Cannot tell, No room),
  and a refusal has Continue (seen: a pause for the network). Clear saved copies is off with its reason while a restore is on its card (seen,
  Classic 1.0 and Dot 2.0). The visit's queue counts from the rows shown.
- **Stop using** (code): a restore that did not stop ends it with "The restore did not stop. Try again." before the backup's stop, and so does
  `forgetNow`'s `RESTORE_RUNNING`.
- **A new setup over a running restore** (code): `stopRun` stops the restore first and throws `RestoreDidNotStop` when it did not stop, before
  the backup's stop and before `forgetLedger`; `CloudSetupFlow` answers `RESTORE_DID_NOT_STOP` ("The restore did not stop. Try again. Nothing
  was set up yet, and nothing else was stopped."), never `COULD_NOT_KEEP`'s "Free up some space". When the run's stop got past the restore
  (so the backup was stopped too) and `forgetLedger` then refuses, the answer is `RESTORE_DID_NOT_STOP_BACKUP_STOPPED`, which says the backup
  was stopped and that Back up now starts it again. The order stays: the restore stops first, so a refusal there stops nothing.
- **The viewer's words**: a page refused for the recovery code or for a newer format says which (code). The newer format offers nothing (Open
  Back up cannot help with "Update the app", and the app has no update path of its own); the recovery code keeps Open Back up.
- **A covered page** (PRIVATE-BLUR.md): Restore is off as Info is (a restore of a covered entry wrote it sharp into Photos with no lock; seen:
  on a private photo reached by swiping both buttons are off and a tap on Restore opens nothing, on the normal photo before it both are on),
  and the Info sheet is not drawn over a covered page even for the frame before its effect closes it (code). The lock's prompt and its "unlock the
  Vault first" message say "Show this photo" or "Show this video" for a page (`RevealWords.one`), also in the Photos viewer and Open with.
- **The grid's Restore of private entries** (by design, PRIVATE-BLUR.md): a selection, Select all included, takes them, as Copy to folder from
  a phone grid does; each goes back to its folder and is blurred on this phone only when that folder is marked here (Pictures/Restored, or a
  phone where the folder is not marked, shows it sharp).
- **The restore card's Clear**: a card whose restore did not finish (every card with Clear but a clean or failed end) asks first, "Clear
  this restore?", as Clear deletes the files not finished yet; the card reads `RestoreQueue.clearNow`'s answer and says "The restore did not
  stop. Try again." when the run did not stop, on the card it was said on (its answer comes after the card's own change; code). Clear saved
  copies' reason says "On its card, stop the restore if it is going, then clear it." (Stop alone leaves it on its card) and is drawn at full
  secondary contrast, not the disabled item's alpha. Seen: the question on a stopped card in Classic (light, 1.0) and Dot (dark, 2.0), Cancel
  keeping the card and Clear clearing it; a clean end and an end with a damaged file cleared with no question; the reason line in Classic
  light and dark at 1.0 and Dot dark at 2.0.
- **The network** (code, `DeviceConditions.connectionOf`): a network Android has not validated (a captive portal's sign-in page) counts as
  none, for the bucket's reads, the restore's taps and its run, and the model download lines (which then say "a connection" or "Wi-Fi", not
  that the work has simply not started). A network that works but that Android could not validate is offline to the app too. Seen: on the
  emulator's validated Wi-Fi the list, the thumbnails and two restores went as before; a captive portal: code.
- **The consent words**: the provider also sees which thumbnails are fetched for the tiles you scroll past, and the previews of photos Free up space moved off this phone, fetched on Wi-Fi so that the Photos tab can show them (a tile of the Photos grid opens the thumbnail kept on this phone; those not kept yet are fetched on Wi-Fi while Photos shows them, docs/CLOUD_GRID.md) (the sheet and the page's privacy
  line; seen on the page in Dot, dark, 2.0). docs/play/PERMISSIONS.md says the network is asked before every read, every restore tap and while a restore runs.
- **The launch route**: with no bucket set up it opens nothing, not even the Back up page (code). With one, seen at a cold start and on the
  running app with the notification's flags (`AppLaunch.FLAGS`).
- **The harness** (debug): a normal photo and a private video beside the private photo, and a `blur` probe (`--ez on false` to unmark; `clean`
  unmarks too).
- **A mark made during a visit** (13.7's live marks): the rows ask the marks each time, but what is on screen changes only at the next page or
  tile drawn, not at once: the viewer keeps an entry's facts per list and id (`rememberFacts`), the settled page reads whether it is private
  once per settle, a grid tile keeps its request for its source (`MediaTile`), and the rows' answer is not Compose state, so a mark redraws
  nothing. A page or tile on screen when its folder is marked follows it when drawn again (a swipe, a scroll, coming back).
- **Design note, the launch route** (no code): with a bucket set up, any app can ask the exported main screen for the Cloud library
  (`AppLaunch.opens`, `AppRoot`). It opens the library the user allowed, in front and visible, and reads what opening it by hand reads (the list
  and the thumbnails of the tiles on screen, mobile data only after the visit's own question); it starts no restore, and private entries stay
  blurred and covered. Left open: it shows nothing that the app's icon and two taps would not.
- **Not seen**: the lock on a reveal and its words for a page (no Vault), the mobile-data words (no cellular data on this emulator), TalkBack
  itself and so the tile's Info sheet and its secure window, a tile asked while the screen went off (thumbnails came from the saved copies at
  once), the card's "did not stop" line, the newer-format notice, a captive portal.

### 13.9 Saved copies: what was opened opens again, offline too

What the owner asked for (28 Dec): the cloud library as close as it can be to a phone's own photos app with its cloud. Anything opened or played
stays on the phone for a while; the last week's photos stay longer, so scrolling them again (after a trip) reads nothing from the bucket; a
photo or video that was downloaded once opens again **offline**, with no request at all; and a file that is on this phone already is shown from
the phone.

**What is kept, where, and in what form**

| Data | Where | Form | Removed |
|---|---|---|---|
| Originals opened (a photo whole, the parts of a video played) | `cache/cloud-media/<stamp>/<id>` (sparse), `<id>.map`, `index` | **sealed**: the bucket's own bytes at their own offsets (the 2,088-byte head, then chunks of 1 MiB + 16); the map says which chunks; the index holds ids, dates and byte counts only | the rules below; `LibraryParts.clearSavedCopies` (the screens' Clear saved copies); Stop using; Android may take any of it back (a missing file is only a miss) |
| Thumbnails | `cache/cloud-thumbs/<stamp>/<id>` and `recent` | sealed, as before (13.1), and the previews of photos Free up space moved (fetched on Wi-Fi while Photos shows them, and again if the cap dropped them, docs/CLOUD_GRID.md); `recent` holds the ids and dates taken of the last week's copies | 256 MB, least recently used first, the last week's last; the library's own clear (13.1); Stop using |
| A photo over 32 MB being shown | `cache/cloud-open/<random>/original` | plain, as before | when it is closed; app start; Stop using |
| A video's decrypted chunks | memory only (the last 8 chunks) | plain | when the video is closed |

Nothing kept is ever decrypted on the disk: every open decrypts in memory and **checks every chunk's tag again**, so a changed, cut, moved or
torn chunk on the phone is a miss (fetched again), never a wrong byte. A chunk is kept only after its tag passed; the data is written first,
then the map and the index beside and renamed, so a kill costs a request, never a wrong byte. Bytes are counted from the map, never from a file's
length (the file is sparse: one chunk at 4 GiB reads as a 4 GiB file). The decrypted video chunks that 13.1 kept in `cache/cloud-open` are gone:
a video plays from memory and from the sealed copies, and needs no free space to play.

**How long, and how much** (`library/CachePolicy.kt`, pure, on a fake clock)

- An original is kept until it was last opened plus **24 hours**; one **taken in the last 7 days** until it was last opened plus **7 days**.
  "Of the last week" is judged at each look, not when it was opened: one that ages out falls back to its 24 hours. A date of 0 (not known) is
  never of the last week; a date in the future is, and is still bounded by the last open.
- The store holds at most **the owner's cap** (1, 2, 5 or 10 GB, in decimal units as Android's storage settings count them; 2 GB to start) and never so much that the phone keeps less than **1 GB free**.
  What the store holds counts as room it may keep (`min(cap, saved + free - 1 GB)`): a bare `free - 1 GB` would shrink as the store fills and
  make it evict itself.
- Over the cap: the expired go first, then the earliest to expire, then the least recently opened. **An object open now never goes.**
- A write is asked against the cap and the free space **at every write**, not only at a sweep, and one that does not fit even with everything
  else gone is **not kept** (it is served from memory and fetched again another time): so one open 4 GiB video never holds more than the cap or
  takes the last gigabyte.
- Thumbnails have no time limit: least recently used first, and those **taken in the last 7 days last**. A thumbnail object has no date, so the
  date comes from the list's rows (`ThumbStore(takenOf = ...)`) and is kept beside the copy (`recent`), so a later process that trims before its
  list is read keeps them too.
- Sweeps: at app start (`CloudCaches.sweepAtStart`), when the app comes back to the front (`CloudCaches.sweepNow`, for the screens to call),
  after a write, when a library is opened, when an open ends and before the counts. Nothing periodic, nothing in the background, nothing that
  wakes the phone.

**Reading through the store** (`CloudChunks.head` / `window` with a `SealedStore`, `CloudOriginals(store = ...)`)

- What the phone keeps opens with **no request at all**: the network rule (`gate`) and the repository check (`repo.json`, `k`) are asked
  before each request and only then, so a kept photo, and the kept part of a video, open offline and on mobile data without the tap. A part not
  kept says why at once ("Offline", "needs your OK for mobile data"): never a wait.
- Only the **runs of chunks not kept** are fetched, one ranged GET each, under the same rules as every window (a `206`, exactly that
  `Content-Range`, exactly that many bytes), and kept once their tag passed. A kept head is checked as a fetched one is (this key, this id, this
  size); one that does not open drops everything kept of that object.
- **An object uploaded again.** Version 1 uploads an id again, with a new salt, when it could not tell the object was there (a bucket that did
  not answer, a lost ledger). A head kept from before and a chunk fetched now then do not belong together: a fetched chunk that does not open
  under a kept head reads the head again. The same header: the chunk is damaged ("does not pass its check"). Another one: what was kept of it
  goes and the file is read again under the new head, never called damaged.
- The restore does not read through the store (its `ChunkBucket` passes none): a restore of thousands of files would push out what the owner
  opened, and it reads every byte from the bucket as before.

**On this phone first** (`library/PhoneCopies.kt`, the port `LocalCopies`)

- The file of an object is found by the two cheap tiers of 3.4, which name the very file: a ledger row of this destination names `o/<id>` and
  its file is in the library with the row's size and modified time (a restored file, whose own id is another), or the id a backup would give a
  library file now is `<id>`. Then its row is read again: gone, edited (another size or time) or in Trash, and it is not the object. A test
  holds these tiers equal to `LocalMatch.isHereCheaply` on random libraries and ledgers. The library and the ledger are read together, and read
  again in the background once that look is 20 seconds old (below).
- `ThumbSource.onPhone(id)` and `OriginalOpener.onPhone(id)` answer the file's content address (no request); see "Not done here" for the
  variants the screens use.
- A private folder's file is its own copy like any other: the screens keep a private tile and page covered whatever the source, and the engine
  hands over only an address, never a picture.

**Wiring** (the package's `LibraryCaches.kt` behind `Repository.libraryParts` since step 8; the app's `library/CloudCaches.kt` and `CloudStores` before)

- A visit's `originals(reader, sizeOf)` hands the session's `CloudOriginals` the store of its stamp
  (`SealedStore.of`: one per stamp per process, so every screen and video shares what is open and what is kept) and the phone's copies;
  `thumbs(reader, takenOf)` the same phone's copies and the rows' dates (none until the screens pass them). One `SessionPhone` a session,
  made at the first question and holding the session only weakly, for the copies and, through the parts' `match`, for the library's marks and
  Info: one look at the ledger and then the library (a broken ledger fails before the library is read), every file's id and the copies' and marks'
  maps made on the reading thread. Only the very first look is waited for, and one that failed is not asked again for 20 seconds: the questions
  meanwhile answer at once, not known. Once it is 20 seconds old (`SessionPhone.FRESH_MS`, on a clock that only goes forward) a question still
  answers from it at once and starts one read again on a low-priority daemon thread, which replaces it when done, so a restore that finished while
  the library stays open is seen; a read again that fails, even out of memory, keeps the look in use and is tried once due again, and one whose
  thread cannot start lets the next due question start another. The marks and Info read a due look again themselves, unless a read is going on,
  which they never wait for. Each file's id is made once a session (it is of the file's key, size and modified time, so it stays true). Nothing of
  it throws for a phone, a ledger or a session that cannot answer now (a closed session's `InterruptedIOException`): it is not on the phone.
- **Sweeps.** A library visit (each `originals`) drops the copies of other stamps (another key or place: a Stop using cut short) and sweeps, on a
  thread of its own. App start sweeps each stamp's folder on its own: no key is at hand there, so none is known to be in use, and none removes
  another's (the store's first use no longer drops other stamps; a visit does).
- **Stop using** and a new destination (`Repository.forgetLocal`, from `CloudStores.clearLocal`) wipe `cache/cloud-media` and make every store of it
  keep and write nothing more: a video still playing whose lease closes after it would otherwise sweep and write the forgotten destination's
  index back. **Clear saved copies** (`clearSavedCopies`) empties every store, which keeps again from the next open.
- **The cap** is the owner's choice for this phone: `savedCapBytes` in `files/cloud.json` (0, or a value not offered: 2 GB), read again at every
  write and sweep. `setCapBytes` takes only 1, 2, 5 or 10 GB and sweeps at once; Change keeps it (`keepNewDestination`); Stop using resets
  `cloud.json`, so the cap goes back to 2 GB with it, as "Only while charging" goes back on. `savedCopies` gives the counts ("N items, X MB") of the destination in use only: it reads the
  sealed key once to know its stamp, the copies of any other key or place go then, and so does a copy past its time (never one open now).
- A ledger that cannot be read (`LedgerFull`) means nothing is on this phone, never a failure of the screen.

**Privacy.** The kept files are ciphertext (useless without the key the app holds), in the cache folder (never backed up), stamped per key and
place (another destination's copies go at the next visit), gone with Stop using. Logs carry counts and enum names only (`LogHygieneTest`). The
provider learns less than before: what was opened once is not read again while it is kept. The words are in `PrivacyReport` (`cloud-media`;
`cloud-thumbs` at 256 MB with its note; `cloud-open` now a big photo only; `cloud.json` names the cap), `PRIVACY.md`, the policy (docs/play and
the site) and the README. They say "at most 2 GB" and "gone with Stop using" only, until the Settings row exists.

**What the JVM tests check.** `CachePolicyTest` (9: retention, the week judged when asked, unknown and future dates, the cap and the free space,
the eviction order, open objects, the write that cannot fit), `SealedStoreTest` (17: exact offsets, 4 GiB offsets, bytes from the map, a new
head, torn writes, a cut or vanished file, a damaged map or index, files no index names, sweeps, the cap at every write, the last gigabyte,
readers and a writer at once; and across stamps: the start sweep of each on its own, a visit's claim, one clear and the clear of all, Stop using
with an object still open), `SavedCopiesTest` (10, with a bucket that fails the test on any call: a photo and a big photo offline and on mobile
data, a video's kept part offline and online with no request, the missing runs only, a changed, moved or cut kept chunk and a changed kept head,
an object uploaded again for a photo and a video in play, real damage never kept, an object in use never let go, a new session offline asking
nothing, a file on this phone, a 4 GiB video within the cap), `ThumbStoreTest` (the 256 MB cap, the last week's last even for a process with no
list, a date learned on a hit, offline with no request, a file on this phone), `PhoneCopiesTest` (7: each tier, a file gone, edited or in Trash,
a phone or a ledger that cannot be asked, the parity with `LocalMatch`), `CloudCachesTest` (7: a photo opened through the screens' originals is
kept and the next visit opens it offline with no request, until it is cleared; a visit drops other stamps and what expired; the start sweep of
the saved copies; Stop using with a video still open; the cap in `cloud.json`, read at every use, a new one sweeping at once), `CloudConfigTest`
(the cap's round trip, a missing or nonsense value), `CloudSessionWiringTest` (Change keeps the cap), `PrivacyReportTest` and
`PrivacyStoredTextTest` (the words). Mutation-checked (code edited, a test seen red, the file restored from a copy): the policy 20 (one survivor at first, killed by a
new test), the store 23 (three at first, each killed by a new assertion or test), reading through the store 33 (four at first: three killed by
new tests, one redundant line removed; two mutants that did not compile redone; one equivalent left: the read-ahead over kept chunks only
decrypts them, with no request), the thumbnails 9, the phone's copies 11, the wiring 30 (the store across stamps, `CloudCaches`, the ledger
failure, `cloud.json`, Change keeping the cap): all killed but that one.

**Found in the design, and handled.** (1) The open-object exemption with whole-object eviction let one open video pass the cap and the last
gigabyte: hence the write that is not kept. (2) A cap of `free - 1 GB` evicts the store's own contents as it fills: hence `saved + free - 1 GB`.
(3) Version 1's second upload of an id with a new salt would have made a kept head and a fetched chunk "damaged": hence the head asked again.
(4) Thumbnails have no date taken: the rows give it, and it is kept beside the copy. (5) New subtypes of the sealed `ThumbResult` and
`OpenResult` are not additive: the screens' `when`s are exhaustive and stop compiling, hence `onPhone(id)` beside them. (6) Stop using while a
video plays: the lease's last sweep would have written the forgotten index back; a forgotten store writes nothing. (7) App start has no key, so
it cannot tell which stamp is in use: a store that dropped the other stamps at its first use would have let the start sweep delete the copies
in use; a visit drops them instead.

**Not done here (needs the screens).** `LibraryVisit`'s session (`Session(r, ..., parts.thumbs(r), parts.originals(r, ::sizeOf))`) and any
wrapper must ask `onPhone(id)` first and show the phone's own file (a private row covered as any other), or add the sealed `OnPhone` variants
with the three `when` branches in `ui/cloudlib`; the parts' `thumbs` (`LibraryCaches`) passes the rows' dates (`takenOf`); the placeholders for what is
not kept while offline (a tile: `ThumbResult.Unavailable(OFFLINE)`; a part of a video: `ChunkSourceException` with `OFFLINE` or
`NEEDS_METERED`); the library's own "Clear saved copies" (it clears the list and the thumbnails only: it must call `clearSavedCopies` too,
and say so), and Stop using's dialog (its list of what goes lacks the saved copies, then says nothing else is deleted); the first `onPhone`
of a session reads the whole library and the ledger, so warm it off the main thread when the session opens; the "Saved copies" row in Settings (`CachePolicy.CAP_CHOICES`, `CloudCaches.capBytes` and `setCapBytes`, `savedCopies`,
`clearSavedCopies`, all off the main thread); and, with the row, its words: "the size you choose (2 GB unless you change it)" and "Clear saved
copies" in `cloud-media`, `PRIVACY.md` and the policy, the Privacy page's sentence for temporary copies (`ui/settings/PrivacyPage.kt`), and
`docs/play/DATA-SAFETY.md`'s player line (a video's parts come from the bucket or from the phone's saved copy of them).

**Seen on an emulator** (emulator-5556, Android 15, the integration harness of 13.6 with a new `down` probe: every request of its bucket
fails as an unreachable bucket's does, and is counted). A photo opened once (`repo.json`, `k`, two ranged reads) was kept as
`cache/cloud-media/<stamp>/<id>`, `<id>.map` and `index` (20,558 bytes, one item). With the bucket down and the app killed and started again,
the saved list and thumbnails showed under "Could not reach the cloud" (one refused request, the list's refresh) and **the photo opened with no
request at all**. On a photo never opened, one refused request came in that window (the repository check) and the page's hierarchy said
"Could not reach the cloud. / Try again" (the emulator's screenshots of the viewer were black from there on, so its rendering was not
judged). The 8-second video, with the bucket up, read two ranges; its page's hierarchy then showed 0:08 of 0:08 and a Play button. With the
bucket down and the app started again, the same page reached 0:08 of 0:08 again **with no request**, and the saved copies were two items,
122,184 bytes. The `down` probe leaves Wi-Fi up, so the network rule would have let a request through: none was made. The harness's `clean`, which forgets the destination through
`CloudStores.forget`, left no `cache/cloud-media` and no `cache/cloud-thumbs`. Not seen: the cap and the counts on a screen (no row yet), a
sweep at start or after a day (the clock), Android taking the cache back, the phone's own copy shown (no screen asks `onPhone` yet).

**The review round** (an independent review of 8c0b5564 found no wrong-byte path; these are its small fixes, each with a test that goes red
without it).

- **A clock set back.** A last open after now (opened while the clock ran ahead) counts as now, in the policy and written back by the store at
  load and at every sweep: a copy is never kept for as long as the clock was wrong.
- **Decimal sizes.** The caps, the 1 GB the store leaves free and the 256 MB of thumbnails are 10^9 and 10^6 bytes, so "2 GB" is what the phone's
  storage settings call 2 GB (a cap an earlier build saved in binary units is the same choice: see the second round).
- **A video's close.** A window that finishes during the close never leaves a decrypted chunk in memory (`ended` is asked under the lock the close
  clears under), and the close (on the main thread) never waits for the store: an open waits for the store's lock (its first load, a sweep)
  without holding the lock the close takes, and a lease taken after the close is let go on a thread of its own.
- **Deletes outside the registry's lock.** A library session asks for its store under the library's own lock, which the screens take on the main
  thread: forgetting, clearing and dropping other stamps now only rename folders aside (`cloud-media/.gone-*`) under the registry's lock and
  delete them after it; what a kill left aside goes at the next start sweep and is never taken for a stamp.
- **An older head.** A reader still holding a head the object was read again past (`headAgain`) fails on the new head's chunks, which are good: a
  chunk is dropped only while the head it failed under is the one kept. A sweep that changed nothing (a lease closed on an object the store
  does not keep) writes no index.
- **One look at the phone** (above), which `LibraryVisit`'s marks and Info share through `LibraryParts.match`.
- **The counts** are the destination in use only, and the copies of another key or place (left by a kill between keeping a new key and the clear,
  for one) go when counted or at the next visit.
- **Tests added:** the clock set back (policy, this process and the next), decimal sizes, an index written only when something changed and written
  again after a clock set right, an eviction and a map Android took, an older head's reader, folders set aside and deleted after the lock, leftovers
  of a kill, the counts of the destination in use, one look at the phone a session and a failure asked again, a window that finishes during the
  close, a close that never waits for the store and lets go a late lease, one object's bytes under another id's name (a chunk, then the whole file
  and map: a miss offline, the right photo online), and the library's Clear with the saved copies (the thumbnails' clear alone leaves them;
  `clearSavedCopies` empties them). 29 mutants of these fixes, 28 red; the one left (the start sweep's list taking a folder set aside for a stamp)
  shows only when a visit sets one aside between that sweep's delete and its list, and then sweeps an empty store.

**The second review round** (a review of the merged branch at 3bdf8857).

- **A session closed during its first look** (a crash). Home pressed while the first look made the files' ids closes the reader, whose
  `InterruptedIOException` left `SessionPhone.match` (it caught only `LedgerFull`) for a coroutine with no handler. The match and the copies now
  answer null, not on the phone, for an `IOException`, a `SecurityException` or `LedgerFull`; the `LocalMatch` it gives has every id made already,
  so the marks and Info it answers later make none.
- **A look that ages.** The library and the ledger were read once a session, so a restore that finished while the library stayed open never got its
  marks, and its files' tiles and pages went to the bucket. A look now answers for 20 seconds, then is read again (in the background since, below; a
  clock, not a `refresh()`: nothing in the screens has to call it); the ids stay. The screens keep the `LocalMatch` of a visit, so the marks follow
  at the next read of the list.
- **A failed look is not kept.** `PhoneCopies` kept "nothing on the phone" for the session after one failure (MediaStore busy a moment): only a look
  that succeeded is kept now.
- **The counts sweep first.** A copy past its time was counted, and shown, by a process that lived past its day: `savedOf` sweeps first (never an
  open copy, whose close counts as an open). `CloudCaches.sweepNow` is the start sweep on a thread of its own, one at a time, for the screens to
  call when the app comes back to the front.
- **The registry's lock, renames only.** A clear, a forget or a visit waited, under the registry's lock, for the lock of each store it emptied (held
  through a first load or a sweep), and deleted under it a folder that would not move. Under the lock now: the stores to empty are taken (a
  forgotten one stops writing at once, by a flag) and folders are renamed aside; after it, each store is emptied under its own lock (a write that
  came meanwhile goes too) and everything is deleted. What is set aside carries this process's mark (`.gone-<run>-<n>`): a call deletes what it set
  aside and what another, killed, process left, never what another call of this process is still filling.
- **Binary caps.** A cap an earlier build saved as n << 30 bytes is n GB.
- **Tests added:** a session closed during its first look (marks first and copies first) and a refusing phone; a restored file seen once the look is
  20 seconds old and not before, its id made once; a failed look asked again; the counts sweeping what is past its time but never an open copy;
  `sweepNow` on its own thread, one at a time, and again after; a store busy during a clear, a forget and a visit (the registry free, a forgotten
  store taking no write, a cleared one emptied of it); a folder that would not move deleted after the lock; another call's folder set aside left to
  it, another process's deleted; binary caps. 37 mutants, all red: 29 of these fixes, and 8 earlier ones whose only red test changed (two of them,
  which named the removed `savedAll`, written again).
- **A rescan that held the tiles** (after the second round). The per-file look-up (`onPhone`, for tiles and pages) waited, past 20 seconds, for a
  whole read of the library and the ledger: on a library of 9,000, every 20 seconds while scrolling. A look that aged now answers at once while one
  read again, on a low-priority daemon thread, replaces it (a failed one keeps it); only the very first look waits. The marks and Info read a due
  look again themselves, never behind one they did not start. Tests: a due look answering at once with one read again, also past another 20 seconds,
  and the restored file seen once that read is done; the marks' own read, shared by the copies; a failed read again keeping the look and tried once
  due; a read again stuck in the phone holding no question and no mark; a ledger or phone that throws on the read again; two first questions reading
  once; the read again's thread. 19 mutants of it, 18 red; the one left made the copies' maps on the reading thread too, which only moves a few
  milliseconds of work (the ids are made there already), so that line went.
- **A forgotten store deletes nothing** (a review of 3bdf8857 to 82886cca). After Stop using and the same bucket and code set up again (the same
  stamp), an old viewer's forgotten store could delete by path the new store's copy of an id: its head read again, a chunk dropped, a forget, a
  sweep, or a first load or emptying of it that came late. A forgotten store now reads, moves and deletes nothing. Tests: an old viewer going on
  after the new store kept the same id; a store forgotten while busy, loading and emptied after the new store wrote. 4 mutants, 3 red; the fourth
  (the flag set before the move) changed nothing, as every store emptied for good was marked under the registry's lock already, so that flag went
  (its two mutants run again, red).
- **The last engine round** (a review of cc1a7ef5 and 9767d2e9). A first look that failed was asked again by every tile, one after another, behind
  the same lock (a tile waited about as many reads as tiles before it): it is now not asked again for 20 seconds, and the ledger is read before the
  library, so a broken one fails at once. Nothing thrown on the read again's own thread leaves it (an OutOfMemoryError there would end the app), and
  a thread that cannot start lets the session read again. The copies' maps are made with the look again, so the tiles never wait behind one question
  that makes them after a swap. A write in flight at Stop using, which passed its check before the store was forgotten, made the folder again and
  left a sealed file in it: it now deletes the file it made and that folder when nothing else is in it (a file it did not make, a new store's of the
  same stamp, stays). Tests: a failed first look and a broken ledger; out of memory on the read again's thread and a thread that cannot start; the
  maps of a new look never made on a question's thread; a head, a head over a new store's copy and a chunk in flight at Stop using. 12 mutants, all
  red, and the one earlier mutant whose only red test changed, run again, red.

**Only a phone can confirm.** A sparse file on One UI's file system (the bytes counted are the map's either way); Android taking back cache
files under storage pressure while a video plays (a miss, fetched again); how much the last week's thumbnails save over real latency.

### 13.10 Saved copies on the screens

This is the screens' half of 13.9: what 13.9 lists under "Not done here" is done below, and its line "They say 'at most 2 GB' and 'gone with
Stop using' only, until the Settings row exists" no longer holds (the words are in "Privacy words" below). The control is on the Back up page
and in the Cloud library's menu, not in Settings.

**The phone's own file first** (`ui/cloudlib`)

- The visit (`LibraryVisit`) hands the thumbnails the list's dates taken (`parts.thumbs(reader, ::takenOf)`: a row's `takenMs`, none when
  it is 0), so the last week's thumbnails are evicted last; and both wrappers the screens hold (`thumbs`, `originals`) forward `onPhone(id)`
  to the session, off the main thread. When a session opens, its first `onPhone` (which reads the whole library and the ledger once, under a
  lock) is asked at once on an IO thread with a well-formed id that is no object's (`Session.looked`); every later `onPhone` of the wrappers
  waits for that job (`join`, which holds no thread and can be cancelled) before it asks.
- **Marks not known yet.** Until the session's look at the phone is back, the rows a visit draws (the saved list at once, a first visit's
  parts, the list after Clear) are `MarksPending`: `CloudThumbs.phoneOf` says null for each row, and its tile asks the phone first, waiting up
  to `MARKS_WAIT_MS` (3 s) for that look, and only then the bucket. So no thumbnail of a file on this phone is fetched while the marks are
  coming, as long as that look ends within the 3 s (it was, before this round: every tile went to the bucket until the marks landed); on a
  phone whose look takes longer, a tile still waiting then goes to the bucket. A row known to be on the phone asks it; one known
  not to be asks nothing of it. Only `true` is part of the tile's key (`~p`), so a row that turns out not to be on the phone keeps its tile,
  and one that turns out to be is drawn again from the phone. The viewer's posters follow the same three states (`ViewerFacts.onPhone`; an
  item named only by its entry is not known).
- **A look that fails.** When the visit's first look at the phone fails, the match is none and the list read with it stays `MarksPending`
  (`marked(rows, null)`), never "not on this phone": its tiles still ask the phone first, until a look succeeds. A row not known yet has no
  badge and a neutral label (`MarksPending.onPhone` is false), and the "Not on this phone" chip lists nothing while the marks are not
  known; its empty page says "Not checked yet" and "Which items are on this phone is not known yet." (`CloudTiles.phoneNotKnown`). The
  session's first look runs in a guard: any failure but a cancel is logged by its class name only and ends neither the app nor the session.
- Info asks the phone as it is now (`parts.match` at each Info: looks within 20 s are shared, so it is cheap), so a file restored after the
  list was read is "on this phone" in Info at once; the grid's mark still changes only at the next read of the list.
- A tile on the phone is the phone's own thumbnail (`loadThumbnail`, on IO), blurred for a private row as one from the bucket is. A phone file
  that fails in any way (`CloudThumbs.guarded`: any exception but a cancel, or running out of memory) gives no picture, and the tile goes on to
  the bucket, or to its calm tile when the bucket cannot be read.
- A photo page asks `onPhone` before `photo(id)` and decodes the content address (`decodedOffMain`, on an IO thread); a video page asks it
  before binding the player, which plays the address with `ContentDataSource`. Only a **format** error is the file's own
  (`CloudVideoErrors.isFormat`: Media3's parsing codes 3001 to 3004, and decoding failed, exceeds the device and format not supported,
  4003 to 4005), so the page says "This phone cannot play this video's format." and asks the bucket nothing. Any other error of the phone's
  file (a read, a decoder that could not start or was taken back, an audio track, anything else) plays the bucket's copy from the same
  place, and if that copy fails too its notice names the phone's copy (`VideoFlags.after` returns the whole next state, which the
  fallback's bind keeps). From the bucket, a format error of a copy that decrypted and passed its checks is "cannot play", never
  "damaged"; any other error says the source's reason. The bucket's source gives one for every failure of its own, damage included, so an
  error with none and no format code is a failure inside the player (a decoder or audio track the phone could not give it then, the 1000
  codes): "This video could not be played just now." with Try again, which prepares the player again; the words for damage are said only
  when the source says damage. A covered (private) page opens
  nothing either way: `CloudVeil` is unchanged, the address is asked only for the page that is shown, and a cover that comes while it is
  asked cancels that ask before anything is bound (`bindEach`, which collects the latest page only), so a private video never starts.
- No `OnPhone` variant was added to `ThumbResult` or `OpenResult` (13.9, point 5).

**What is not saved, said calmly**

- A tile that is not saved while the bucket cannot be read (`ThumbResult.Unavailable` with `OFFLINE`, `NEEDS_METERED` or `UNREACHABLE`) is
  a dimmed picture glyph with a small crossed cloud: no spinner and no error. The banner says it once at the top: "Offline: showing what is
  saved on this phone (the list as of ...)." and, when the bucket did not answer, "Could not reach the cloud. Showing what is saved on this
  phone ...".
- A page not saved while offline: "This photo is not saved on this phone, and the phone is offline. Connect to the internet to open it." (and
  "This video ... to play it."), with Try again. A file that **is** on this phone but whose copy there could not be shown says so instead: "The
  copy of this photo on this phone cannot be shown, and the phone is offline. Connect to the internet to open the backup's copy." (and "The copy
  of this video on this phone cannot be played ..."), never "not saved on this phone".
- A part of a video that is not saved: the player's load error policy fails a load at once when its cause is `OFFLINE` or `NEEDS_METERED`
  (no retries, so no spinner), and the page says "Needs a connection to play this part." with Try again, or "Needs your OK for mobile data
  to play this part." with Open on mobile data. Both go on from where it stopped (`prepare()` again, or the same position after the tap). A
  saved photo, a saved video and the saved part of a video open with no request.

**The control** (`SavedCopies.kt`, `BackupEntry`, `CloudLibraryScreen`)

- One sheet from both places: "N items, X saved on this phone" (or "Nothing saved on this phone"), the sentence "Kept encrypted for 24 hours
  after you last opened them (7 days for photos and videos taken in the last week), and removed by the next time you open the app after that.", "Keep
  at most" with one choice per `CachePolicy.CAP_CHOICES` and Clear saved copies. Its labels are built from the bytes with the engine's
  `CachePolicy.GB` (a whole number of gigabytes reads "2 GB", anything else the app's usual size), never from literals: 1, 2, 5 and 10 GB.
- The count is the engine's own, of the destination set up now (`CloudCaches.savedCopies`, which sweeps what is past its time first); the
  screens make no stamp of their own. Until it is read, the line says "Reading saved copies" (the sheet's live region and the Back up page's
  row are never empty).
- Every read and write (the count, `capBytes`, `setCapBytes`, the clear) runs on IO; the count is read again after a change or a clear and
  when the page comes back. The Back up page's row ("Saved copies", with the count) sits under Cloud library.
- **Clear saved copies** has one meaning everywhere: the list, the thumbnails and the copies of what was opened (`clearSavedCopies`), from
  the library's menu (with or without a session open) and from the sheet on either page. It always asks first, with words that name the saved
  copies, and it is off while a restore is on its card, with the reason under it.
- Classic and Dot, font 2.0 (the choices wrap two by two, each row 48 dp), TalkBack (the choices are radio buttons under "Keep at most"; the
  count is a polite live region), UK spelling, no dashes.

**When a copy goes.** Nothing runs in the background. The saved copies are swept at app start, at a visit of the library, after a write, at
the end of an open, and **when the app comes to the front** (`ForegroundSweep`: one `ActivityLifecycleCallbacks` hook that `GalleryApp`
registers, so the start of any of the app's activities sweeps, Open with and the picker other apps ask for included; the engine's
`CloudCaches.sweepNow`, asked off the main thread, which runs one sweep at a time and drops a call that overlaps one). There is no throttle,
so a copy whose time has passed is gone by the next time the app is opened even a few seconds later, and a process that lives for days
removes it then, not at its next library visit.

**Privacy words.** No page promises removal at 24 hours: `PrivacyReport` (`cloud-media`), `PRIVACY.md`,
the policy (docs/play and the site), the README and the Privacy page's sentence for temporary copies say a copy goes by the next time you open
the app once 24 hours (7 days for the last week's) have passed since it was last opened, the cap is "the size you choose (2 GB unless you change it)", and the list,
the thumbnails and the copies are "Gone with Clear saved copies and Stop using". Stop using's question names the Cloud library's saved list,
thumbnails and copies before "Nothing else is deleted". `docs/play/DATA-SAFETY.md`'s player line adds the phone's saved copy and a
`content://media/` address for a video on this phone.

**What the JVM tests check.** `BucketLibraryTest` (the wrappers forward `onPhone`, the warm question, the dates passed, the clear with and
without a session), `CloudThumbsTest` (a tile on this phone made from the phone's file with no request and no lane, its key, the calm tile
for a bucket that cannot be read, the private blur), `CloudPlayerTest` (a part not saved fails at once and Try again goes on from where it
stopped; a file on this phone played from its address), `CloudViewerModelTest` (the offline and part words), `CloudVeilTest` (the entry points
a covered page never calls), `SavedCopiesScreenTest` (the words, the labels from the choices, the count of the current stamp only with two
stamps saved, every call off the main thread, both entry points), `CloudTextTest`, `PrivacyReportTest`, `PrivacyStoredTextTest` and
`PrivacyClaimsTest` (the words on every page). Mutation-checked as before: m20 (26: wiring, tiles, player, viewer), m21 (18: control,
banners, words) and m22 (5: the remaining privacy words; two survived at first, `PRIVACY.md`'s rows and its browsing paragraph, and were killed by new
assertions in `PrivacyClaimsTest`). All 49 killed.

**Review round (29 Dec).** New behaviour tests: `BucketLibraryTest` (a tile of a file on this phone, drawn from the saved list while the look
at the phone is held back, gets the phone's address and the bucket gets no `t/` request, while one that is not on it asks the bucket once;
the marks then say true and false; a first visit's parts drawn while the look is out are not known yet either, and a file on the phone among
them asks the bucket nothing; a tile waits for a slow look only its time limit), `CloudThumbsTest` (the time limit with a phone that
never answers, a row known not to be on it never asks it, the keys of the three states, the viewer's facts, the grid's tiles made from the
state through the page and every chip still not known, a phone file failing in any way),
`CloudPlayerTest` (`CloudVideoErrors.after` for every I/O, parsing, decoding and audio code, from the phone and from the bucket; the phone's
photo decoded on an IO thread, a failure of any kind no picture), `CloudViewerModelTest` (the phone copy's words, "cannot play"),
`SavedCopiesScreenTest` ("Reading saved copies", the engine's gigabyte) and `ForegroundSweepTest` (once a minute at most, off the caller's
thread, the app root's wiring). Still read from the source, as a JVM test cannot run ExoPlayer or Compose: `retry()` preparing again rather
than loading again, the player and pages calling these rules, the grid and posters passing `phoneOf`. Mutation-checked: m23 (24: the
pending marks, the wait, the guard, the keys, the player's fallback, the format notice, the phone copy's words, the decode thread, the saved
line, the gigabyte), m24 (12: the foreground sweep and every page's new words) and m25 (4: a first visit's parts, the sweep from Open with
and from the picker, Info's fresh look), all killed. One mutant, the wrappers not waiting for the
look, first hung its test (the tile blocked on the slow phone for good); the test now ends the slow look by itself after 5 s and the mutant
fails it.

**Second review round (29 Dec).** The once-a-minute limit of the sweep above is gone, and its three resume calls (the app root, Open with,
the picker) are replaced by the one hook in `GalleryApp` (no new library: `ProcessLifecycleOwner` would have needed one). New behaviour
tests: `BucketLibraryTest` (a first look that fails leaves the marks not known, and the tiles still asking the phone, until a later look
succeeds; a first look that throws something other than an I/O error leaves the session open, and the next read uses it), `CloudThumbsTest` (a row not
known yet has no "on this phone" or "not on this phone" label, and the "Not on this phone" chip lists nothing and says "Not checked yet"
while the marks are not known, but lists the rows once they are), `CloudPlayerTest` (every Media3 code sorted into a format error or not,
from the phone and from the bucket; the phone's failure kept through the fallback's bind and named by the notice; a page covered while its
phone file is asked is never bound to it) and `ForegroundSweepTest` (only an activity's start sweeps, every call runs, off the caller's
thread). The scan of `SavedCopiesScreenTest` for `1_000_000_000` is gone (the label tests cover it). Mutation-checked: m26 (20: a failed
look read as "not on the phone", the guard, the pending marks, the chip and its words, collecting every page rather than the latest, the
format codes either way, the fallback's flags, the sweep hook, a throttle put back), all killed. Then a stop with no reason of the
source's and no format code became "could not be played just now" with Try again, never damage (`CloudPlayerTest` through `VideoFlags`,
from the bucket and after a phone file fell back; `CloudViewerModelTest`); m27 (7: the damage words back, no Try again, its order before
"cannot play", its words, its tone, every such stop read as the format, Try again preparing nothing), all killed.

**Seen on emulator-5556** (debug build, the harness of 13.6 with its `down` probe; requests counted by clearing logcat before each step and
counting the harness bucket's `send: request N` lines, which it writes for every request, refused or not).

- Bucket down, app killed and started again: the banner "Could not reach the cloud. Showing what is saved on this phone (the list as of 28 Dec,
  23:41)." with Try again (one refused request, the list's refresh). The photo opened once before: shown, **0 requests**. The 10-second video
  played once before: played to 0:10, **0 requests**.
- The 4 June photo, which is on this phone and was never opened from the library (so nothing of it was saved), with the bucket down: shown
  whole, **0 requests**: it came from the phone's own file. Its tile carries the "on this phone" mark.
- Tiles never fetched, bucket down: the calm tile (dimmed glyph, crossed cloud, no spinner); each tried the bucket once (28 refused).
- Wi-Fi and mobile data off, bucket up: "Offline: showing what is saved on this phone (the list as of 28 Dec, 23:41)."; the visit, the saved
  photo and the saved video (playing) made **0 requests**. A photo not saved: its thumbnail under "This photo is not saved on this phone, and
  the phone is offline. Connect to the internet to open it." with Try again, 0 requests. The private video not saved: the same words for a video
  in the page's hierarchy (its screenshots are black: the page holds the secure window); its tile stayed blurred.
- The sheet from the library's menu: "2 items, 147 KB saved on this phone", the sentence, 1.1 / 2.1 / 5.4 / 10.7 GB with 2.1 checked (the engine's binary units then; they read 1, 2, 5 and 10 GB since); 5.4
  picked was still checked when the sheet opened again, then 2.1 again. The Back up page's row read "Saved copies / 2 items, 147 KB saved on
  this phone". Its Clear asked "Clear the saved copies?" with the words above; after it, `cache/cloud-media`, `cache/cloud-thumbs` and
  `no_backup/cloud-library` were gone and the row read "Nothing saved on this phone". The library menu's Clear, after a photo was opened
  again, removed `cache/cloud-media` and `cache/cloud-thumbs` (the open screen then read the list again, as it always has).
- Font 2.0 in Classic and in Dot: the sheet opens half way, drags up whole, the choices wrap two by two and Clear is shown and enabled.
- Stop using: its question named the saved list, thumbnails and copies before "Nothing else is deleted"; after it, no `cloud-media`,
  `cloud-thumbs`, `cloud-library` or `cloud-secrets.bin`.
- Not seen (code and JVM tests only): the part notices of a video (the harness's videos are one chunk), "Needs your OK for mobile data" (no
  metered network on the emulator), a tile made from the phone's own thumbnail at its moment of drawing (the on-phone tile had been fetched
  before), TalkBack speaking, dark theme, the labels in decimal GB. The review round of 29 Dec (the pending marks, the player's fallback, the
  phone copy's words, the foreground sweep) was not run on the emulator.

### 13.11 Parallel uploads

Until now a run uploaded **one file at a time**: one request in flight, and each small photo a chain of three requests (thumbnail `PUT`, object
`PUT`, `HEAD`), each on a connection of its own (the transport disconnects after every answer). A first backup of 50 to 100 GB took 8 to 24 hours, and Android 15 cuts a `dataSync` job after
6 hours a day. A run to a bucket now uploads **up to N files at once**. Nothing of the format changes: the objects, the ids, the container, the
index, the journal and the order of a commit are those of sections 4, 5 and 7. A drive still copies one file at a time (docs/BACKUP.md); the one change it shares is that a try a Stop or a
Vault import cut short is not made again (5).

**N.** 3 (`BucketBackupTarget.DEFAULT_UPLOADS`), never more than 4 (`UploadSlots.MAX`, whatever a target asks), and 1 runs the same code one
file at a time. It is given to the target when a run starts (`CloudSession.target`, through `Repository.backup`), and a run keeps the N it started with. **No "Upload speed"
row is built** (Gentle 1, Balanced 3, Fast 4 were asked for only if small): such a choice belongs with "Only while charging" among the rules a
new setup keeps, and the line that keeps them is pinned word for word by `CloudSessionWiringTest`, which this change leaves as it was; and a new
row on the page could not be seen on a phone or an emulator in this round. Either is a small change once the owner wants the row.

**What runs at once, and what does not**

| At once, one thread per upload | One at a time, on the run's own thread |
|---|---|
| The look for a file already in the bucket (`alreadyHas`: `HEAD`, the ranged read of its block) | The plan, the preflight, the check of the index against the bucket, the listing of `o/` |
| With "Skip files already backed up", the file's hash and the look for an object with its bytes (13.14) | The read of the bucket's list for that (once a run), and a file that waits for its twin |
| The thumbnail, the encryption and the hashes, the parts, Complete or the single `PUT`, the `HEAD` (threads named `backup-upload`, made for the run and ended with it) | Every ledger write (a row, a file left alone for its size) |
| The journal entry and the segment every 200 files (both behind the index's own lock: one writer at a time) | The counts, the progress, the pacer between files, the words at the end |
| | The segment at the end of the run (after every upload has ended) |

The pacer (docs/EFFICIENCY.md) is asked after each file but the last, as before. While it sleeps the uploads in flight go on and no new one
starts. When it says to leave the phone alone for the battery (battery saver, a low battery, unplugged with "Only while charging"), **no file
starts after it and the uploads in flight finish**, as a started file always did one at a time: cut, a long video would start again from its
first byte on the next run, and the same pause could come back before it ever finished. When the phone is hot or short of memory, the uploads
in flight **end at once** (a hot or starved phone is not left with up to N long uploads running), as for a Stop or the Vault hold (5). The
pacer says which: the engine is told only the kind of the pause (`BackupControl.pausedFor`, a `PauseKind`: `LET_UPLOADS_FINISH` or
`END_UPLOADS`), which the app maps from the pacer's `deferredFor` (`PacerPause`, a table test); the log line still says the pacer's own
reason (13.15). Every backup run is unattended, so a pause always ends it. **Memory is judged for light work** (docs/EFFICIENCY.md): a pause for memory
is only the system's own signals (its low-memory flag, less than the critical line available, a trim of RUNNING_LOW or worse), and it ends at 1.5 times the
line twice in a row, whatever the swap is. A phone that sits at 90 to 99% swap all day (RAM Plus) is not paused for it, and a run is not deferred for
it: while swap is over 90% with less than twice the line available (1,560 MB on the S24: its line is 780 MB; over 85% with less than three times the line until 30 Dec, which held that phone at one upload for most of a run, 1.35 MB/s against 2.0 to 2.2, with nothing short, docs/EFFICIENCY.md), **one upload at a time** runs (`BackupControl.uploadsAllowed`: the files in
flight finish, none starts above the limit). The limit goes down at once and goes up only where the pacer was asked, at the start and right after a
file's end for which it said to go on, so a rise starts a file only after a pause check, except a twin's give-back (13.14: a file that waited for the twin with its hash frees its slot with no file end and no check), and the approval at the start is the deferral check taken before the library was read, not a check at the moment of the first start; the usual count is back at the end of the next file
after the swap pressure ends. A memory that cannot be read keeps the narrowing. A real shortage (memory only) is not left until a file ends: the engine
asks the host about once a second while a file waits (`BackupControl.urgentPause`), and answers it as a false pacer check (no file starts; the uploads
in flight end, as `END_UPLOADS` says). It asks while a battery pause lets the uploads in flight finish, too: memory that then runs short ends them, and a repeated "let them finish" is no new pause. What it
measures is the process's CPU time while files are worked on, and the CPU the uploads use while it sleeps falls between two of its windows:
above one upload the budget is looser than it says (little at 10 Mbit/s up; on fast Wi-Fi the automatic 0.4 of a core can be passed). The
pacer is shared with the scans, so it is left as it is.

**Which file goes next.** Files leave the plan in its order (newest first). A file under **32 MiB** is *small*: every photo a phone camera
writes as JPEG or HEIC (a 200 MP JPEG is 20 to 30 MB) and clips of a few seconds, at most four parts, so it holds a slot for under half a
minute at 10 Mbit/s up. With N of 2 or more and a small file waiting, **big files hold at most N - 1 slots**: the last slot is the small files'
lane, so a long video (or three) never holds up the photos behind it. When no small file is left, big files take every slot. With N = 1
there is no lane: one file at a time, in the plan's order, as before.

**Memory.** An upload holds one part (section 7: **8 MiB for every file under about 75 GB**, `ceil(length / 9000)` above, up to 64 MiB),
the sealing stream's two 1 MiB chunk buffers and a 256 KiB read buffer: about **10.3 MiB per upload**. The parts in flight stay within
**N x 8 MiB**: a file whose part does not fit waits, except that a file always starts when nothing else runs and a small file always starts
when no other small file runs. So the worst case is **N x 10.3 MiB** (31 MiB at 3, 41 MiB at 4; one upload at a time held about 10.3 MiB),
and with a file over 75 GB, its part of up to 64 MiB beside one small file's 8 MiB and the spare buffers the files before it gave back, about
**93 MiB** at 3 (about 100 MiB at 4). Between files the target keeps the 8 MiB part buffers given back for the next ones; one is made only
when none is spare, so held and spare they never come to more than N (`ParallelUploadsTest` counts them). A larger part is dropped with its
file. Such a file's part is over the budget, so it starts only when no file runs at all: small files keep starting while it waits, those
behind it in the plan too, and the big files behind it wait for it. Files that size are rare on a phone. A thumbnail is tens of kilobytes (its bitmap about 400 KB
while it is made).

**Invariants** (each has a test that fails when it is broken: `ParallelUploadsTest` and `ParallelSharedStateTest` against the fake bucket,
`KeyedUploadsTest` with a scripted destination, `UploadSlotsTest` and `ThrottleGateTest` pure; 6 and 8 also lean on the existing
`BackupNoticesTest` and `BackupRunningTest`)

1. **The entry follows the object, per file.** One thread does a file's whole commit in the order of section 5 (thumbnail, object, `HEAD` of its
   length, entry) and its ledger row is written by the run's thread only after that thread is done. Concurrency only interleaves files.
2. **One writer at a time.** The journal is appended and rewritten under the index's lock (a record is written whole, then made durable); the
   segment upload holds the same lock, so an entry that arrives meanwhile waits and is never lost by the journal being put in place. The ledger is
   written by the run's thread alone. A segment may hold up to N - 1 entries more than 200 (the uploads that finished while it was asked for):
   at most 203, under the 256 a segment holds.
3. **A key and a counter never serve two uploads.** Each upload makes its own header and key (`SealingOutputStream.fresh`, a fresh 16-byte salt), its
   own sealing stream and its own part buffer; nothing of them is shared.
4. **A throttle slows every upload.** A `429` or a `503` that is to be tried again pushes one shared "not before" time (its `Retry-After`, else 1,
   2, 4 ... 64 s by that request's tries) and **every request waits for it** (in slices that look for Stop) before it is sent, the told one
   included; a request already on the wire finishes. The last such answer to a request that then gives up holds the others back too. An abort
   does not wait (as before), but its own `503` or `429` (in a preflight, or a halted run's discard) holds every other request for what it asked,
   at most 64 s (1 s when it asks nothing). "Three requests in a row that kept failing" now counts
   across the uploads: any answer resets it.
5. **Every end ends every upload.** Stop, a lost network, the system's time limit (`onTimeout`) and a cancelled worker reach each upload
   through the run's stop test (the worker's `isStopped`), as before; an interrupt of the run's thread halts the uploads the same way and is
   passed on once they have all ended. Whatever ends the run, and so an end the run decides itself too (the Vault hold, a pause for heat or
   memory, a run-ending answer to one upload, a ledger that is full; not a pause for the battery, above), **halts the client**: each request ends at its next 64 KiB slice of a body or its next wait (one
   that waits for an answer ends with the answer or the 60 s read timeout, as for a Stop), and each upload is discarded (its multipart upload
   aborted, which asks once and does not wait, or left for the next run's preflight). The first end decides the words: what the halt makes of
   the other uploads (a stop, a request cut short) does not replace it, and a fault that is no end of a run (a bug) is passed on whatever came
   first. `run` returns only after every upload thread has ended; the halt is then lifted, so the segment at the end is still written. An upload
   that finished meanwhile is counted and recorded. A try that the halt or a Stop cut short is not made again (no second read and thumbnail
   of the photo) and the file is not counted as failed. A file whose thread cannot be made (a phone out of memory) is not waited for: the run
   ends with that fault instead of hanging.
6. **Counts are exact.** Files done, copied, failed, found and left alone are counted on the run's thread only, and progress is reported from
   it alone; each upload keeps its bytes so far in a counter of its own, which the run's thread adds in when it reports (after each file, and once a
   second while uploads run and their bytes move). The notification stays counts only.
7. **A file that fails fails alone.** Its two tries and its failure kinds are those of one file at a time; the others go on. The words at the end
   are made from the same result.
8. **One run per destination.** The single-run rule is untouched, and nothing of a run outlives `run`, so the rule covers every upload.
9. **Segments.** A segment is still uploaded once the journal holds 200 entries and at the end of the run, and the journal is emptied only after
   the upload (section 5).

**What was checked.** JVM tests only: no phone, no emulator, no real bucket. The test rig uploads three at once, as the app does (the default of
`CloudRig.target` is `DEFAULT_UPLOADS`), so the cloud suite (901 tests) runs at the N that ships. Nine of its tests count what one
file at a time does, not an invariant, and are pinned to one upload, each with a comment that says why: six failed at least once in seven runs
of the suite at three, and three more count the same things.

- **Segments** (six tests, with a small `flushEvery`): one file at a time writes exactly that many entries per segment; entries that
  finish together go into the same one. At three, `ParallelUploadsTest` asserts what does not depend on it, for a phone that lost its state
  and for a wiped folder: the numbers run from 1 with no gap and none twice, and the entries are every file's.
- **Consent withdrawn at the second file:** a third file in flight may finish meanwhile. Run 40 times at three, it ended as not allowed every
  time, no request asked for consent after the withdrawal, and in 5 runs one that had asked just before it (the next file's thumbnail) reached
  the bucket after it, as a request already on the wire does. The aborts after the withdrawal are refused too, so up to N unfinished uploads
  wait in the state file for the next run's preflight. At three, `ParallelUploadsTest` asserts that the run ends as not allowed and that no
  request that asked after the withdrawal was let through.
- **A provider whose ETags tell nothing:** each file in flight makes its own five tries before the run ends, up to N files' worth instead of
  one (`ParallelUploadsTest` bounds it). It is still never every file of the library.
- **A bucket that fills at the second file's thumbnail:** the first file may still be in flight. At three, the run still ends as full.

With those pinned, the suite at three passed 11 runs in a row. Thirty-four mutations are each caught by a test: a shared part
buffer, no gate, no lane, no budget, a halt ignored or never lifted, the entry or the ledger row early, one disputed ETag, the journal unlocked,
progress from an upload's thread, no wait for the uploads, the first end overwritten, a bug swallowed, a late file not recorded, one salt, the
pacer after the last file, a bigger file tried, a throttle that holds nobody, a halted run still starting files, an interrupt swallowed, the
last slow-down holding nobody, a cut try made again, a file with no thread waited for, a battery pause that halts, a pause that still starts
files, a pause that hides a Stop, a hot phone's uploads let finish, a charger pause that ends them, a part buffer never given back, no memory
asked for a file, the target's budget unbounded, a lost state numbering from 1, and a wiped folder whose numbers are not restarted (in both of
the two places that restart them: either alone is covered by the other). One more, spare buffers kept with no cap, was not caught: the cap
could never bind, so it was removed.

**What is not claimed.** No speed-up was measured: the fake bucket answers on the same machine. The gain on a phone depends on the uplink, the
provider and the round-trip time, and only a run against a real bucket on the owner's connection can say it. A half-done file still restarts from
zero after a cut (section 11).

### 13.12 Share core

The phone's half of web sharing, without screens. The design is `sealed-bucket/spec/WEB_SHARING.md` (sections 3, 4 and 7 for this part); this section records what
was built and checked. The code is `backup/cloud/share/` and two files in `net/`; nothing in the app calls it yet (the sheet, the links page, the
share site setting, its gateway and consent are P5's).

**What was built**

- **Kind 5 and `s`** (sections 1 and 4): `CloudFormat.KIND_SHARE`, exponent 16; `chunkLog2` names every kind and throws for one it does not know (it
  gave 16 to any kind but 1 before). `s` is in `TOP_NAMES`: the prefix rule refuses it at setup and on load, with
  the same words as `o`, `t`, `x`, `k`. `s/` objects are not listed by the library and are not strays. `ShareSeal` seals and opens `s/<shareId>` with
  the link's `S` through `CloudSeal`; it refuses an `S` that is not 32 bytes and an object longer than the biggest manifest (8 MiB) before it opens it.
- **Header salts and keys** (`ShareHeaders`): one ranged read of bytes 0 to 23 of `o/<id>` and of `t/<id>` (when the entry has a thumbnail), six at
  a time, each answer checked by `CloudChunks.check` (made `internal` for this): a `206` with exactly the asked `Content-Range`, and for an original
  the total its entry implies. `K_o` and `K_t` are `CloudKeys.objectKey` of kinds 1 and 2, made inside the session's key lock, and the manifest
  that holds them is wiped once it is sealed. An original that is missing stops the share (`MISSING`, with the ids), one that is not ours too
  (`DAMAGED`); a thumbnail that is missing or not ours leaves the item without one (no `tk`, no `u.th`).
- **`SigV4.presign`** (`net/`): path style, `host` the only signed header, `UNSIGNED-PAYLOAD`, `X-Amz-Expires` 1 to 604,800 seconds (anything else
  is refused); the header signer and the query signer share one core, which wipes every intermediate key.
- **`ShareManifest`** (written by hand in one fixed key order, read with `StrictJson` and then with exact types), **`ShareLink`** (both forms,
  strict), **`net/ShareAddress`** (the viewer address: https, a DNS name, no path; the link's form; a presigned object address, checked by the
  Rust core since stage 1b), `ShareExpiry`,
  `ShareId`, `ShareTier`.
- **`ShareCreator`**: the whole run for tier 1 and tier 2, with one signing moment (to the second) for every address and for the manifest's
  times; tier 2 through `ShareRegistrar` (`register`, `cancel`, `cancelAll`; P5 implements it) and `fallBack` for a registration that fails. It
  keeps the library's rules: the session's repository check, the mobile data tap, a closed session, the library's failure words.
- **`ShareList`** (`no_backup/cloud-shares.json`): sealed with `HKDF(M, 32 zero bytes, "gcb1/shares")`, the destination's stamp in the
  authenticated data, written beside, made durable and renamed over, as the journal is. Per link: the whole link text, the service host (tier 2),
  the id, `S`, the tier, the times, the counts of photos and videos, the cancelled flag; never a file name.
- **The fake bucket checks presigned requests** on its own (its own encoder and signer): a changed address, a life outside 1 second to 7 days,
  a header and a query signature together, and a request past `X-Amz-Date` plus `X-Amz-Expires` on its `presignClockMs` are refused.
- **Share vectors** (`sealed-bucket/vectors/share/`, by `WebShareFixturesTest`): an original of 2,448 bytes (one chunk) and its thumbnail as the bucket
  holds them, both manifests (tier 1 on the host `fixture.invalid`, tier 2 without `u`), both link texts and `expected.json` (the plaintext hashes, the
  keys, the salts, the manifests' exact plaintext). They are made by the real creator from a fixed master key, salts, ids, `S` and clock, and the
  test fails with how to make them again when a file differs. The manifests are kept in `expected.json` as base64url, because a presigned address
  in plain text trips the repository's secret scanner.

**Known-answer vectors.** The AWS documentation's presigned GET (bucket `examplebucket`, `test.txt`, `20130524T000000Z`, 86,400 seconds, us-east-1)
is in the virtual-host form, so it is reproduced through `presignPath`, the lower-level function that signs a given path on a given host (`/test.txt`
on `examplebucket.s3.amazonaws.com`): it gives the documented signature. The path-style vector (host `s3.us-west-004.backblazeb2.com`, bucket
`my.bucket`, a key with a space and a share name, 7 days) was computed independently with Python's `hmac` and `hashlib`, which first reproduced the
AWS example; the Kotlin gives the same signature. Both use the documentation's example key pair, joined from parts at runtime (the secret
scanner refuses it whole).

**Rules worth knowing**

- A tier 1 address is always `https://` plus the bucket's host; the JVM tests swap it to `http` for the local fake (the signature does not cover
  the scheme).
- The salt is read from the 24 bytes alone, as the design says. It is not authenticated there: a wrong salt only makes keys that fail at the
  viewer's first tag.
- The manifest holds exactly the documented keys and its required fields are `sv`, `c`, `e`, `i` and, per item, `id`, `n`, `s`, `k`; tier 1 needs
  `u.o` on every item and `u.th` exactly when `tk`; tier 2 has no `u`; an id listed twice is refused. The phone writes the index's `m` as it is: the
  type allow-list is the viewer's.
- A stop (or a closed session) before the `PUT` writes nothing; after it, at worst a stray `s/` object that no shown link names; after a
  registration, a best-effort cancel. `S` is wiped when the creator ends, made or not; the link and the record keep their own copies.

**What the JVM tests check.** `ShareSealTest` (10: round trip at every size, the key worked out by hand, a fresh salt, every refusal: kind,
exponent, name, `S`, cut, reordered, changed, flag, length), `ShareManifestTest` (12: the fixed order, the exact key set, both tiers, strict JSON
and UTF-8, types, duplicates, the addresses of each tier, caps, `sv`), `ShareLinkTest` (6), `ShareAddressTest` (3), `ShareExpiryTest` (3),
`ShareHeadersTest` (3: the keys against HKDF by hand, no thumbnail, a stop), `ShareListTest` (6: read back, cancel and remove, ended, no `S` and no
name in the file, another place's list, an interrupted write), `ShareCreatorTest` (11: tier 1 end to end with the fake checking every presigned
request, ranged reads, a seek and the end; tier 2's registered keys; a missing thumbnail; a missing or damaged original; bad answers and a refused
key; six at a time; a stop at every step; a failed registration and the fallback; refusals before any request; the repository checks; the link
given back byte for byte), `SigV4PresignTest` (5), `FakeS3ServerPresignTest` (5), `WebShareFixturesTest` (2), and the reserved name in
`CloudSetupFlowTest`, `CloudSessionStartTest`, `BackupMessagesTest` and `CloudReaderChecksTest`. Mutation-checked: 30 mutants across the
package, kind 5, the reserved name, the presigner and the fake. Two survived at first (the creator's `S` not wiped after a link was made or a
stop; the header reads going on after a stop) and were killed by new assertions in `ShareCreatorTest` and a new test in `ShareHeadersTest`. All 30
killed.

**Not done here.** No screen, string, setting, gateway, consent or privacy text (P5). `ShareList` is not wired yet: P5 adds its file, its
`PrivacyReport` row and its delete on Stop using together. Nothing was tried on a real bucket: B2's presigned reads and limits are section 11 of
`WEB_SHARING.md`.

**Review round (29 Dec).** An independent review found no P1 (no key, `S` or id leaks; both vectors reproduced on its own). What changed:

- **Every check before any request** (`ShareCreator.checked`): the items, the time for the tier, a registrar for tier 2, the viewer's address in the
  form `ShareAddress.viewer` gives, a title of at most `ShareManifest.MAX_TITLE` (200) characters, and signing facts that presign an address of an
  object (a probe name, signed and checked as a link's would be). Before, a typed viewer address failed only after the `PUT` and the registration.
- **Progress**: `create(request, progress, stop)` and `fallBack(failed, request, progress, stop)` tell `progress(done, total)` once per item whose
  headers are read, from the reading threads (the same signature as P5's branch).
- **Header reads**: the wait for each item polls the stop every 200 ms, and `ShareHeaders.read` cancels its own client when it ends, so a stop or a
  failure lets go of a read in flight at once (a read that hung held the sheet for the transport's timeouts before). A failure that clears up by
  itself (`CloudErrors.isTransient`: a 503, a dropped connection) is read again, 250 and 500 ms later, three reads in all, each of the client's two
  tries; a refusal is asked once. A read that fails as the stop lands is the stop. A thumbnail shorter than a header, or of a length no thumbnail
  has, goes without its key; one whose `Content-Range` total is too long for a number is an answer that cannot be used (the share fails in those
  words, never with a crash). **Not closed**: a thumbnail cut inside its one chunk keeps a length a thumbnail can have (every length from 40 to
  65,576 bytes is one), so its `K_t` is still given; the viewer's tag check finds it, and the viewer should then show no thumbnail rather than fail.
- **The fallback** sends the cancel of the failed id on a thread of its own while the tier 1 link is made, checks the stop before any request, and
  waits at most `ShareCreator.CANCEL_WAIT_MS` (2 s, a stop ends it) once the link is made; the cancel's answer never changes the outcome. A failed
  registration keeps the items' header salts (never a key: a salt is in every object's header) and the destination's stamp; the fallback reads
  only the items they do not cover, and reads them all for another destination.
- **Tier 2 custom times start at 2 minutes** (`ShareExpiry.minMinutes`): a 1 minute end, counted from the second the link is made, falls before the
  service's "now + 60 s".
- **Wipes**: `ShareSeal.sealManifest` wipes the manifest's keys and its UTF-8 text once sealed, or once that failed; a manifest made part way
  wipes the keys it has; the list wipes the copies of `S` it encodes and decodes.
- **The list** (`ShareList`): a file that cannot be read is never written over. `liveCount` is null (not known, never 0, so Stop using cannot say no
  link works), `add` throws `ShareListUnreadable` (an IOException), and only `startOver()`, the owner's choice, removes it. No `.bad` copy is
  kept, so there is no other file to list. P5 keeps one instance a file, and gives it keys that stay whole while it is used (it asks for the master key at each read and write).
- **Nulls**: a field that is `null` is damage, never absent (`WEB_SHARING.md` section 3); the viewer's reader must agree.
- **The fake bucket** now signs a presigned path from the key, each part decoded and encoded again as S3 does, so a signer that spells a letter its
  own way in both places fails; a third vector (a folder with `+`, `~`, spaces and accents) was computed with Python's `hmac` and its own encoder.

New tests: the refusals before any request (viewer, title, prefix), progress, a stop while a read hangs (headers and creator, which also counts
the reads asked), the client let go, the retries and the refusal asked once, the stop as a read fails, short thumbnails, the fallback (bounded,
stop, salts reused or not), the tier 2 minimum, the manifest's wipe, the list's key worked out by hand and its exact fields, the unreadable list,
nulls, the path from the key and the new vector, a total that is no number. The timing bounds leave room for a loaded machine (5 s for a stop,
7 s for the fallback); the mutants they catch take 20 s. Counts now: `ShareSealTest` 11, `ShareManifestTest` 13, `ShareHeadersTest` 8, `ShareListTest` 7,
`ShareCreatorTest` 14, `SigV4PresignTest` 6, `FakeS3ServerPresignTest` 6; the rest as above. Mutation-checked: 26 mutants of these fixes, 25 killed.
The one left removes the creator's stop check after the header reads: the check before the `PUT` catches the same stop, so nothing differs but
the work done.

### 13.13 Share on the phone

P5 of `sealed-bucket/spec/WEB_SHARING.md` (sections 6 and 7): the share service client, the share site, the sheet, the links page and the privacy words. This
section records what was built, what the JVM tests check and what was not seen. (A link is not the file: handing the photo or video itself to
another app is Send, [CLOUD_SEND.md](CLOUD_SEND.md).)

**What was built**

- **`net/SharePolicy` and `net/ShareGateway`**: the rules of `BucketGateway` for the share service. https only, port 443, no user name, a DNS
  name with a dot (no IP address, no `localhost`), **exactly** the host saved with the share site (it answers on the viewer's host), and only the
  four owner calls (`GET /api/owner/ping`, `PUT` and `DELETE /api/owner/shares/<32 hex>`, `DELETE /api/owner/shares`). Consent for that host and
  the owner token are read from the sealed site file **for every request**, so turning the service off, removing the token or changing the host
  stops the next one. The token goes only in `X-Gallery-Owner` and must have the service's shape (`[A-Za-z0-9_-]{43}`). Fixed headers (a user
  agent of its own, `Accept: application/json`, a type only with a body), no redirect followed (a 3xx is a failure), answers capped at 4 KiB,
  bodies at 256 KiB, the transport's timeouts and a 30 s deadline for the whole request (an answer that comes after it is refused: the JDK may
  send a GET again on a new connection). `backup/cloud/ShareStores` is the one place that builds a `ShareGateway` (`NetworkOnlyInNetTest`), a
  new one for each operation (`ShareStores.doors`, the app's `ShareDoors`), and it gives the gateway its user agent (`ShareStores.USER_AGENT`, the app's name plus `-share-links`). The core sees the gateway only as a
  `ShareDoor` (`ServiceRegistrar`), and a bucket's as a `BucketDoor` (`S3Client`): the doors are the interfaces the cloud package asks the host for.
- **`ServiceRegistrar`** (the `ShareRegistrar` of the core): exact statuses (ping 200 with exactly `{"ok":true,"v":2}`, register 201, cancel
  204), every other answer a plain `ServiceWhy` (not allowed, no token, unreachable, not a share service, token refused, id exists, invalid,
  service error, stopped, retry). **The registrar tries nothing again**: a lost answer to a `PUT` would come back as "exists". Only the exact
  `503 {"error":"retry"}` (the service's clock at or behind the last Cancel all) is "retry", and the sheet then makes the link again with a
  **new** id and `S`, at most twice, after 0.7 s and 1.4 s, before it offers tier 1. Logs say the call and the status only.
- **The share site** (`ShareSite`, `ShareSiteStore`, `no_backup/share-site.bin`): the viewer's origin, the optional owner token, the host the user
  allowed and the destination's id, in one file sealed by the bucket key's Keystore key with its own authenticated data. A site of another
  destination reads as none; Stop using deletes it with the list of links (`cloud-shares.json`), and both are rows of Settings > Privacy.
- **The sheet** (`ShareSheetModel`, `ShareWords`, `ShareSheet`): Share link in the Cloud library's selection bar and in the viewer's toolbar (a
  lost or blurred page has none). The choices of section 7 (tier 2 only with a token and consent for the site's own host), the exact end in the
  phone's time zone, the section 7 sentence on what the recipient gets, an optional title, private folders asked first with a count, more than
  500 items said plainly, progress of the header reads with Stop, then the link with Copy (marked sensitive on the clipboard, the compat extra
  before Android 13) and Share (`ACTION_SEND`). A failed registration **offers** a tier 1 link of at most 7 days that says it cannot be cancelled
  early and what its addresses show, with a new id and `S`; the failed one is wiped and cancelled once, best effort, on the creator's own
  thread, through a registrar that neither the run's end, a Stop nor closing the sheet stops. A registration that a Stop or closing the sheet cut
  off is cancelled through a registrar of its own, on the IO thread. The title holds at most `ShareManifest.MAX_TITLE` (200) characters, with a
  count, never half a character; Custom says its range (1 hour to 7 or 365 days). Try again leaves out the items the bucket no longer has or that
  failed their check. Progress after the run ended never puts the sheet back on Working. The sheet is a secure window.
- **Share links** (`ShareLinksModel`, `ShareLinksPage`, Back up photos > Share links, beside Saved copies): newest first, each with its kinds of
  items, state, when it was made and ends; Copy link (the stored text), Cancel link only for a live tier 2 link of the service allowed now at its
  own host (marked cancelled only after the 204), "Cannot be cancelled early, ends on ..." for tier 1, Remove from list (it says the link keeps
  working), Cancel all links with a question that says how many still work. A cancel says the link stops working for anyone who opens it from
  now on and that a page already open may keep working for a few minutes (the service's URLs live 10 minutes). Stop, and leaving the page,
  end a call that waits; a cancel the service took but the list could not save says so; every failure ends in words, never a busy page. A
  list that cannot be read says so and offers Start a new list, after a question (earlier links are no longer listed and keep working until
  they end). Stop using this bucket first says how many links still work (read off the main thread before its question opens; not known for a
  list that cannot be read), that it does not end them, and that afterwards only Cancel all links, once the share site is set up again, ends
  those of the service. The list opens with the bucket switch off (it needs only the destination's own usable key).
- **The share site page** (`ShareSiteModel`, `ShareSitePage`): the address and the token (Show and Hide, never in saved state, a secure window);
  a token saved for a host not allowed yet opens the consent sheet, which names the exact host and says what is sent, and Test connection comes
  after it (and asks first when the service is off). The switch turns the service off at once.
- **Privacy words**: the owner's sentence is kept word for word, with a clause next to it, as the key ID is: each share link puts one more
  encrypted file in the bucket and goes only where the user sends it, and only with a share service of the user's own, the link's id, its items'
  ids and its end go to that service, never a file name, a decryption key or a photo, each request with the owner token. One paragraph
  (`PrivacyReport.SHARE_PARAGRAPH`) says what a link gives and to whom, what the provider and the service
  learn (the service's read-only key, which reads every encrypted file under the folder and decrypts none, and whose ID a tier 2 link shows),
  that a photo or a video may hold the place it was taken, and that a tier 1 link cannot be cancelled early, on the Privacy page and in
  `PRIVACY.md`, the README, both policies and `DATA-SAFETY.md`. The statements say three reasons for the internet, one file for each link,
  `S` in the link and the phone's sealed list, a cancel from now on, and what Stop using leaves to Cancel all links. About's Network row (and
  the model download sheets) name the share service as a connection, and the row says "No web links". The bucket's consent sheet says the same
  switch lets the phone write a share link's file.

**Core changes (additive).** `ShareCreator.create` and `fallBack` take a `progress(done, total)` before `stop`, fed by `ShareHeaders.read`'s
count; `ShareTools` (the session's manifest writer and signing) is made by `Repository.reader` from the same secrets, so a link never reads
the key again. `feat/share-core` (13.12's review round) is merged in: its `ShareCreator` and `ShareHeaders` whole, `ShareList.liveCount` null
for a list that cannot be read, `add` refusing one, `startOver`, and the creator checking every argument first.

**What the JVM tests check.** `ShareGatewayTest` (11: every header exactly, consent and token per request, no socket without either, redirects not
followed, the answer cap and an endless answer, only the four calls, the policy's refusals, a stop, the deadline for a slow or dripping service),
`ServiceRegistrarTest` (6: the exact body and a 409 not retried, the exact retry answer,
every status, a dropped connection and a `PUT` not sent twice, logs with the call and the status only, tier 2 end to end with the creator and the
fallback's cancel), `ShareSiteTest` (5), `ShareSheetModelTest` (17), `ShareWordsTest` (7), `ShareMakerTest` (1), `ShareLinksTextTest` (12),
`ShareLinksModelTest` (10), `ShareSiteModelTest` (9, the phone's parts give the site and the service of the destination asked only), `ShareStoresTest` (5: the list with the switch off, Stop using's count, consent and token
read per request by the very lambdas the door is opened with, the user agent, the app's doors), `ShareLinksTest` (7: the package's links), the forget test in `CloudStoresForgetTest`, the one-place test in `NetworkOnlyInNetTest`, the
progress test in `ShareCreatorTest`, and the words in `PrivacyClaimsTest` (the clause on every line that makes the promise, the paragraph on
every statement, the files, the delete row, the stale wordings of 29 Dec), `PrivacyReportTest`, `CloudTextTest`, `PrivacyLinksTest` and
`ModelsTextTest`. The fake service (`FakeShareService`) is a `ServerSocket` on the loopback that checks every header of every request. Mutation-
checked: 15 mutants (consent skipped, the token's shape, another host, 409 read as an error, Cancel link with the service off, marked before the
204, Cancel all for another host, consent kept for another host or given to one the sheet did not name, a silent fallback, Stop using keeping
the files or dropping its count, the clause and the paragraph gone), and 7 in the review round (consent always yes, the list needing the
switch, the deadline never firing, a cancel the list could not save said as done, a retry answer never retried, Start a new list for a list
that reads, the quiet cancel left where a closed sheet skips it); all killed.

**Not seen.** No screen was run on an emulator or a phone in this round: the sheet in light and dark, the links page and the share site page at
font scale 1.3, TalkBack's order and the 48 dp targets are checked only by reading the source: the source tests are **wiring pins** (they say a
call is made where it must be, not that a screen looks or behaves right). Nothing was sent to a real
share service or bucket. What only a real AWS account, bucket and browser can confirm is section 11 of `WEB_SHARING.md`.

**Left open after the review round.** For the core: a Stop that lands after the service's 201 makes the creator cancel through the run's own
registrar, which the Stop has just stopped, so that cancel is never sent (harmless, `S` is wiped; the fix is to throw
`ShareRegistrationFailed(id, ServiceFailed(STOPPED))` there, which the sheet already cancels through a registrar of its own). `ShareList` locks
its instance, not its file: a make that finishes while the links page saves a change can lose one of the two (one lock per path would end it).
For the owner: tier 1 is signed with the phone's own clock, not the gateway's corrected one (the creator's doc says otherwise); `BucketGateway`
and `ModelGateway` still name the app in their user agents with a fixed word (the share gateway now uses `AppInfo.NAME`).

### 13.14 Duplicates by content hash

The design is `sealed-bucket/spec/DEDUP.md`; this is what was built, how it was checked, and what was not seen. A file whose exact bytes the bucket holds
already (the same photo copied to a new phone, or in two folders of one phone) has another id (section 3), so until now it was uploaded again. A
run to a bucket now **hashes each file before it is uploaded and, when the bucket's list names an object with those bytes, records the file as
held by that object and sends nothing of it**. Nothing of the format changes: no new object kind, no new field, the ids, the container and the
index rules are those of sections 3 to 5. A drive is not touched.

**The switch.** "Skip files already backed up" on the cloud destination page, under "Only while charging": **on by default** (`CloudConfig.skipDuplicates`, `true` when the saved settings have no such key), with one line, "Only identical files are
skipped: one whose exact bytes are in the bucket already is not sent again." While it is on and the app does not have the Photo locations
permission, a second line says "Without Photo locations, photos are compared with their place left out, so a photo whose copy in the cloud keeps its place is uploaded again."
(`CloudText.duplicatesSummary`). "Change" keeps it with the other rules a new setup keeps. Off, a run reads no list and hashes nothing: every
file goes as before.

**The list of what the bucket holds.** Read once a run, after the preflight and the check of section 5, only when the switch is on and there is
something to upload. It is the cloud library's own reader (13.1): `LibraryIndex` over the
saved segments in `no_backup/cloud-library`, which the screens share, so only segments it has not seen are fetched (a `ListObjectsV2` of `x/`
and the new ones), over a read-only session of its own (`CloudReader`, two tries a request, its own copy of the keys, wiped when it is closed),
closed once the list is read and again when the run ends. From the merged entries (`CloudEntry.merge`: the latest wins, so a hash written later
is kept) it keeps, packed and sorted, each object's hash, id and size (`ContentIds`, 72 bytes an object: about 7 MB for 100,000). **A list that
is not read whole now** (offline, on mobile data, a bucket that does not answer or refuses, a segment that cannot be fetched, a Stop) gives no
map, and the run uploads every file as before: it is read before the first upload starts, so the run waits for that read alone (two tries a
request, ended by a Stop), never for a list it cannot get, and never fails for it. An entry with no hash (rebuilt from an object's
own block, section 5) is never added, so it never matches.

**Where the hashing runs.** On the upload's own thread, in its slot (13.11), after the look for the file by its id (`alreadyHas`) and before
anything of it is made or sent (no thumbnail, no part, no `PUT`): a duplicate costs one read of the file and, when the run has no listing, a
`HEAD` of the object that holds its bytes, besides the look for its own id that every file has. SHA-256 is
streamed through a 1 MiB buffer of that slot's (made when it is first needed and kept for the run, so **at most N MiB more**: 3 MiB at three
uploads, the worst case of 13.11 becomes about N x 11.3 MiB). Stop, the system's time limit and the Vault hold are looked at before each 1 MiB
read: the file is closed and nothing of it is kept or recorded, and the run ends as for a stop during an upload. The pacer is asked after each
file, a duplicate included, as for any other file. A file that is uploaded is read twice (once for its hash, once for the upload); how long the
hash takes on a phone was not measured.

**When a hash is trusted.** Only for the file as the plan has it: the bytes read must be exactly the plan's size, and the library
(`SourceReader.stat`: MediaStore's size, `DATE_MODIFIED` and `GENERATION_MODIFIED`) must give the plan's size and time once the bytes are read,
**with the generation it gave before the read**, which moves on once MediaStore sees a write: a file touched after the plan was made, or written over in
place with the same size and time while it is read, is not trusted, and goes as before. **A hash is kept for the run only**, by the file's key (the keys of one run are its own), so a file that
waits for its twin is not read again, and it is used again only while the library still gives that size, time and generation. **The ledger keeps
no hash.** A first build kept one between runs (by key, size and time); the review found three ways it could answer for other bytes (a file
written over in place after an upload cut short, a file queued again after its object was lost, a key another file of the same name takes
over), and the rules that make a kept hash safe (none from an upload that did not finish, none for a file queued again) leave no case where one
would be read. So the table and the schema change were removed: a file pending again is read again. A file the library cannot say the size,
time and generation of, or that cannot be read, goes as before. **What is hashed is what the upload sends**: with the Photo locations permission
the file's own bytes, without it the copy with the location blanked (the owner's decision). An index `h256` is always the hash of what was sent,
so a match still means the bucket holds exactly what the upload would store: copies on this phone and in one run are skipped either way, and an
photo whose copy in the bucket keeps its place (stored while the permission was given, on any phone) is not matched by a run without it; a photo
with no place gives the same bytes either way and still matches (the switch's second line).

**A match.** The hash's objects (the smallest id first) are taken only if the size is the file's, the object is not one the check of section 5
found lost, and **it is seen whole now**: the length the `o/` listing gives when the run has one (a first use, the weekly check), else a `HEAD`
of the exact length, as an upload's own row waits for its `HEAD` (section 7). A `HEAD` that fails or is refused means no match and the file is
uploaded; a bucket that cannot be used at all ends the run as an upload's request would. The file's ledger row is then
`BackupRecord(key, size, modified, "o/<that id>")`: **the shape the restore already writes for a photo it found on the phone by its bytes**
(13.4), so no new ledger state. Every reader of the ledger takes it as backed up by that object: the next run's plan (`isThere`), the photo
marks and counts (`BackupStatus`), "already on this phone" (`LocalMatch` by the row's object), the copies on this phone of a photo. No index
entry is written for it (the bucket's list names the first copy only, so the library shows that copy's name, folder and dates). **A file whose
own object the check found lost is uploaded under its own id** even when another object holds its bytes, which puts the loss right. **An
object this run started to write is never taken on the list's word**: the list was read before the run, and a file written over in place keeps
its id, so its object may now hold other bytes than the list says (a twin of the old bytes was recorded as held by it, for good, until this
was fixed after the second review); only this run's own uploads, by the hash of what they sent, answer for it.

**A moved file** (another folder, the same bytes) has a new key and so a new id: it is skipped as a duplicate of its old object, nothing is
uploaded, and its new row names that object. The old row stays in the ledger (only Free up space forgets rows), which misleads no reader: the
plan, the marks and the copies on this phone go by the files the library has. The bucket's entry keeps the old folder, so the cloud library shows
the file there and **a restore puts it back in its old folder**. A move into a blurred folder leaves that entry unblurred (on main the old entry
stays unblurred too, beside a new blurred one).

**Two identical files in one run.** The first to be hashed claims the hash and is uploaded. A second one, hashed while the first is in flight,
**gives its slot back** and waits on the run's thread, so twins never hold the slots; when the first ends, whatever became of it, its waiters
go back into the plan in their place and are asked again (their hash is kept: no second read). If it was uploaded they find it: this run's
uploads are looked up by **the SHA-256 of the bytes that were sent** (taken by the commit, never the hash read before), so a file edited between
its hash and its upload never vouches for a twin. If it failed, the next one claims the hash and goes itself.

**When the object goes.** A duplicate row counts as backed up only while its object does: the check of section 5 that finds an object missing
or the wrong length marks it lost, and every row that names it (the file's own and every duplicate's) is queued again by the next run's plan
(`isThere` refuses a row whose object is lost). A queued duplicate does not take the lost object again: it finds another whole copy, or is
uploaded under its own id. The photo marks show such files as not backed up as soon as the check has run.

**Free up space.** It deletes only for a drive: for a bucket it refuses (`FreeUpRefusal.CLOUD_DESTINATION`) before it reads a ledger row, and it
reads only rows of a drive (`saf:`). So **no file is ever deleted on the strength of a duplicate row**, and a test fails if a bucket is ever
let through. A cloud Free up space, if one is built, must verify each row's object (a `HEAD` of the exact length) whatever made the row; that is
the owner's decision.

**The words.** The closing words gain one sentence: "1 file was already in the cloud and was skipped (3.0 KB)." or "N files were already in
the bucket and were skipped (X GB).", after the rest (a clean ending whose words would otherwise say nothing says "Backed up" with it). The
count and the bytes are kept with the ending (`BackupOutcome`: `dups`, `dupBytes`; an ending from before reads 0), so the card says it after a
restart. A duplicate counts as a file done in the progress, and not as one still to do. The worker's log line adds the count, never a name.

**Privacy.** Nothing new is sent and nothing new is stored in the bucket or on the phone: the list is the one the library already reads, and a
`HEAD` asks the user's own bucket. When the run has no listing, that `HEAD` of the matched object, with nothing uploaded after it, lets the
provider tell that a new file of this phone is a copy of that object (PRIVACY.md says so).

**What the JVM tests check** (`DuplicatesTest`, the real engine, target, client and library index against the signature-checking fake bucket, at
three uploads unless said; `LibraryContentsTest`, `ContentIdsTest`, `DuplicateOnThisPhoneTest`; one test each in `BackupStatusTest`,
`FreeUpRulesTest`, `CloudSessionWiringTest`, `CloudTextTest`, `CloudConfigTest`, `BackupOutcomeTest`, and the words in `BackupMessagesTest`):

- a duplicate across runs: no object, no thumbnail, one `HEAD` of the object it names, one read for its hash, no index entry, the words, and a
  next run that reads nothing; a new phone with the same files uploads none, and one listing answers for all of them (no `HEAD`);
- three identical files at three uploads: the first one's `PUT` is held until another file is in, which only happens if the two that wait gave
  their slots back; one object and one thumbnail for the three; a twin whose first copy fails is uploaded itself;
- an object the weekly check finds lost: its duplicate is queued again, read again for its hash and uploaded under its own id; still queued
  in a later run that has no listing, with no `HEAD` of the lost object; one written over in place before the loss is not taken for a copy of
  its old bytes that another phone keeps; a file whose own object is lost is uploaded under its own id though another copy is there;
- a missing or cut object found by its `HEAD` at the match: the file is uploaded;
- a file touched after the plan was made; a file written over while it is hashed (in place with the same size and time, and a minute newer), while it waits for its twin (in place,
  and bigger and newer), between its hash and its upload (the uploading twin, in place: its twin is uploaded under its own id), after a failed
  upload, and after it was recorded as a duplicate: never taken for the old bytes, hashed again;
- a key another file takes over (the same folder, name, size and time, after the first file's upload failed and another phone stored its
  bytes): the new file is read for itself;
- without Photo locations: two copies on the phone make one object holding the blanked copy, a third is skipped the next run, and an original
  stored by a phone with the permission is not matched; the switch's line with and without the permission, word for word;
- a lost ledger: read and hashed again, the same duplicates found, no new object and no new `PUT`;
- a Stop while a file is hashed: one open, one close, one read of 1 MiB, nothing recorded, nothing sent;
- a list that cannot be read now (offline, and a new segment that fails), with an older list saved: every file uploaded as before, none
  hashed;
- an entry without a hash never matches; the switch off reads no list and hashes nothing; a file whose size and time the library cannot say
  is uploaded as before; the switch's line with and without the permission;
- the library's map equals what `CloudIndex` reads (replaced segments, rebuilt entries, a later hash, older copies), a second read fetches
  only new segments, and each read closes its session;
- two rows naming one object both become "not backed up" when it is lost; a duplicate on a restored phone is "already on this phone" from the
  ledger alone; Free up space refuses a bucket.

**Mutations.** Each made once on a copy and put back. First build: eighteen; fifteen were caught at once and three (a lost row believed and a
lost object taken, in the runs after the check, and a saved list used when the new one cannot be read) once their tests were added. After the
review, eighteen on the build as it is: no generation compare after the read, no size and time compare after it, a hash of this run trusted
without its generation, a twin's waiters recorded as its duplicates once it is copied (the review's F2), no Photo locations line, no lost-own-id
check, no lost-object check, no "whole" check, no `HEAD` without a listing, no Stop in the hash loop, no claim, waiters never put back, no in-run
map, a duplicate row naming its own id, a lost row believed, the switch ignored, a list not read now used, Free up space letting a bucket
through. All eighteen are caught; the size and time compare only once the test of a file touched after the plan was added. Two more stand for
what was removed or never built: a hash kept across runs and trusted on size and time (the first build's rule), run against each of the four
tests of a file read again (after a loss, after a failed upload and a rewrite, a key another file takes over, the weekly loss), fails each one
alone; and this run's uploads looked up by the hash asked about rather than the one sent (the review's other F2 refactor) fails the test of the
uploading twin written over. After the second review, on the merged build, twenty-eight runs in one sweep, all caught: the twenty above (the cross-run
cache once against each of its four tests) and five for guards that had no test before: an id this run writes taken on the list's word (the reviewer's probe, kept as a test), a listing's length
taken as presence, a failed `HEAD` of the holder taken as a match, the Vault hold ignored during a hash, and this run's map filled before the
commit's length check. The guard that puts a waiter back when its twin ended first is still not mutated (no test can set the order). Checks that could
never change an outcome were removed: the hasher's originals check and the engine's (the same bytes are hashed either way now), a lost object
among this run's uploads (whole by their commit's `HEAD`), and a plan check before the read (the one after it decides).

**The cloud suite with the switch on.** `CloudRig.target` reads the list by default, as a phone does, so every cloud test runs with "Skip files
already backed up" on at three uploads: 938 tests (`backup.cloud` and `ui.cloudlib`), all green; when it was first turned on, the only
failures were counts. Four count
the run's own requests and keep the switch off, each with a comment: the phone-clock test (the list's session has a first request of its own,
corrected the same way), the weekly-check test (one more `ListObjectsV2` of `x/`), the repository test (the list's session reads `repo.json`
and `k` once more) and the consent-withdrawn test (the list's session asks the rig's consent, not the test's). So a run with the switch on costs,
besides the list's new segments, one `repo.json`, one `k` and one listing of `x/` more than before.

**Left as they are (review, low priority).** A new file is read twice even when no entry of its size exists (hashing only a file whose exact
size is in the map, or that two pending files share, would save that read). A twin whose look comes just before the first one's commit fills
this run's map, and claims after the first one let go, uploads a second copy (no loss). A waiter left when the run's loop ends would end the run
as Complete; it cannot happen today. The list is decrypted and parsed twice (once to merge, once for the map), without the run's Stop, and stays
referenced by the target for the run. One object backs many files: a delete in the provider's console takes away every file recorded as held by
it, on every phone, until its weekly check (DEDUP.md section 4). A duplicate row is not checked against its object's content again: if the
first phone writes that object again with other bytes, another phone's row still names it (DEDUP.md section 4, for the owner). The run keeps the
hash of every file it read, though only a file that waits for its twin needs it (about 17 MB at 100,000 files). The guard that puts a waiter back
when its twin ended first has no test: the order of the two endings cannot be set from a test without a hook into the run's thread.

**What was not seen.** No phone, no emulator, no real bucket: the switch row and its second line were not seen on a screen, and no run against
real files was made. The ledger is as on main (schema 2), so no upgrade is needed. The tests prove the generation rule with a fake that moves
the generation at every write; that MediaStore's `GENERATION_MODIFIED` moves when a file is written over in place keeping its size and time is a
device check (write such a file, read the column before and after). A write MediaStore has not seen yet when the hash is checked is the same
window main has, which uploads then and records the same size and time.
**No saving is claimed**: how many of the owner's files match (DEDUP.md section 7), how long hashing takes on a phone and how long a new phone's
first read of a big list takes are known only after a real run.

### 13.15 The log file, and what a backup run writes to it

A night-long backup of 76 GB wrapped logcat, a restart empties it, and nobody could read it without wireless adb. Every line the app logs now also
goes to a file on the phone, and a backup run says why it started, how fast it went and why it stopped.

**What was built**

- **`log/LogFileWriter`** (pure Java, no Android) and **`log/LogFile`** (its wiring). `Log.v/d/i/w/e` also append one line,
  `MM-dd HH:mm:ss.SSS L/Tag(pid): message`, the same text logcat gets (`v` and `d` only in a debuggable build; a throwable as `Log.describe` in a
  release build, as a one-line trace in a debuggable one). **A release build never writes an error's message; a debug build can** (owner decision
  29 Dec: the build on the S24 is a release build, and PRIVACY.md and the app's own words say which is which). The messages of the app itself carry
  counts, ids (the opaque numbers of the phone's own photo list) and reasons, never file or place names; every description of the log says so. Only `Log` may append (`LogHygieneTest`). The cloud code logs through
  `CoreLog`, which the app gives as `log/AppLog` (each line handed to `Log` as it is); a class made without one writes nothing, so `LogHygieneTest`
  checks that the app and the debug harnesses give `AppLog` to every one they make, and scans its `log.d/i/w` calls with the rest. Two files, `gallery-log-0.txt` (current) and
  `gallery-log-1.txt`, of 1 MiB at most: when the next line would pass the limit the current file becomes the previous one and the old previous one
  goes, so the last 1 to 2 MiB are kept, oldest first in `-1` then `-0`. A line is cut at 4,000 characters and a message's line breaks become ` | `.
- **Where:** `getExternalFilesDir("logs")` (`/sdcard/Android/data/<package>/files/logs`, so `adb pull` works with no permission, and a computer reads it
  over USB), else `files/logs`. Android's backup rules already exclude both; uninstalling or Clear storage removes them. `OwnFiles` now refuses the
  app's own folder on shared storage for the open-with screen like its private ones.
- **Never hurts the app.** One daemon thread of its own, at the lowest priority, behind an `ArrayBlockingQueue` of 4,096 lines that is only ever
  `offer`ed to: when it is full the line is dropped and counted, and `N lines dropped` is written once the queue has drained. `append` never
  blocks, throws or touches the disk (the folder is made on the writer thread; it is a lock on the queue, held for nanoseconds, so "never blocks" means never
  waits for the disk or for room). A failure on the writer thread (no folder, a disk that is full, a rename that fails, any `Throwable` such as an out of
  memory error while a line is made) turns the file off for the rest of the process and tells logcat once, and releases every caller that was waiting.
  Flushed every 2 s of writing or quiet, when an activity is paused, and, with a wait of at most 0.5 s in all (one deadline for room in the queue and
  the answer; skipped on the writer's own thread), when an uncaught exception is about to end the process (`CrashHook` writes the line, flushes, and
  always calls the handler that was there before). With nothing waiting to be flushed the thread sleeps until the next line, with no timer. A command
  whose caller gave up waiting is skipped, not run later. A file or folder removed from outside (`adb shell rm` after a pull) is made again at the next
  flush or roll, and a file that a killed process left without its last line break gets one before the next line.
- **The switch and two buttons** (Settings > Privacy > Log file, **Advanced**, so the Simple count of 27 is unchanged; they are found by search in
  either mode): `keepLogFile` (on by default; an `AppSettings` field, saved in the settings file, read by the writer thread at the first line and
  followed from `MainActivity` by a `SideEffect`, a volatile write) and Share log and Clear log. Off writes nothing more, makes no folder (Clear and Share
  make none either; Android itself makes the empty `Android/data/<package>/files` when the app asks for it) and deletes nothing. **Share log** copies the
  two files (oldest first) to `cache/share/log-<time>/gallery-log.txt`, the one folder the file provider already exposes (no change to
  `file_paths.xml`), and opens the system share sheet; the next share removes copies over a day old, and the Vault's clean-up (by photo id) leaves
  the folder alone. **Clear log** deletes both files in both places the log may be (`Android/data/.../files/logs` and `files/logs`; the lines queued
  before it are written first and go with them) and every `cache/share/log-*` copy. Nothing removes a copy when the share sheet closes (the app that
  was given it may read it later), so a copy stays until Clear log or until the next share made a day or more after it. Privacy > On this phone only
  has a Log file row with its size.
- **The lines of a backup run** (`BackupRunLog`, `BackupWhy`, all counts, ids, seconds and words; tag `PhotoBackup`, and `S3Client` for the two `exec:` lines):

  | Line | When |
  |---|---|
  | `run: start files=1204 mb=76543 uploads=3 network=wifi charging=yes auto=no` | the plan is made (`network` is wifi, mobile or none) |
  | `heartbeat: done=120/1204 mb=4120/76543 avg=11.8MB/s inflight=3 small=95 big=22` | at most once a minute while it goes, also while every upload stalls (`avg` is that minute's speed) |
  | `file: id=5821 size=big mb=412 seconds=61 outcome=copied` | a file that is big (32 MiB or more), took 30 s or more, or did not copy (`failed`, `too_big`, `stopped`, `error`). Only a bucket run writes these: a drive run copies one file at a time and is covered by its heartbeat |
  | `pause: why=battery detail=not_charging` | the pacer ends the run at a file boundary; `why` is `battery`, `heat`, `memory`, `stop` or `vault_hold`; a stop WorkManager asked for says the word its reason maps to and the reason itself, as the closing line will: `why=time_limit systemStop=timeout` when Android ended a slice of plain work (about ten minutes), `why=time_limit systemStop=foreground_timeout` when the day's six hours in the foreground are used up (Android 15 and newer, docs/BACKUP_UNATTENDED.md) |
  | `pause: why=memory detail=low_memory availMb=900 thresholdMb=500 lineMb=1000 swapUsedPct=93.0 systemLow=no trimLevel=0` | the same, for memory, with the numbers of the last reading (`MemoryPolicy.describe`; swap to a tenth of a percent, rounded up, so anything over 90 reads as over 90) and the last trim level Android sent (a pause can come from a trim alone) |
  | `uploads: limit=1 of 3 availMb=1482 thresholdMb=390 lineMb=780 swapUsedPct=94.2 systemLow=no trimLevel=0` | the uploads at once the phone allows changed (`limit=3 of 3` when it is back), with the memory numbers of the last reading (`memory=unreadable` instead when the last read failed, here and in a pause line); a line a minute at most, and the last state is still said, at the run's end too (`BackupRunLog.uploadsLimit`, `closing`) |
  | `deferred: nothing was started, why=heat detail=thermal` | the budget defers the run before it reads anything (`BackupPass.deferred`; Free up space asks it too, and writes the line under its own tag `FreeUpCheck`) |
  | `exec: PUT will be tried again, status=503, retry 2 of 5, waiting 2 s` | a request is asked again; a dropped connection says `error=Unreachable cause=SocketTimeoutException` instead of the status (the first word is a fixed one, not a class name: a release build renames the app's classes) |
  | `exec: PUT failed for good, status=403, tries=1` | a request gives up |
  | `doWork: ended Stopped, copied 10, ..., remaining 13, why=battery, elapsed=7980s mb=76000 avg=9.5MB/s` | the closing line: the old counts, then `why` (`none` when complete, else `battery`, `heat`, `memory`, `stop`, `vault_hold`, `network_lost` or `other`, with `systemStop=timeout` and so on when WorkManager stopped it) and the whole run's time, bytes and speed |

  **A line for every file is not written.** Tens of thousands of photos would wrap the log's 2 MB in a night and push out the start and the pauses;
  the heartbeat counts the small fast ones (`small=`, `big=`) and a file gets its own line only when it is big, slow or not copied.
  Never a name, a path, a key, the bucket, the host or the text of an answer or an exception.

**Not built.** Pushing the log to the owner's Mac over the local network: it would be a new `net/` destination with its own consent (and a listener
on the Mac), so it is a decision for the owner, not part of this.

**What the JVM tests check.** `LogFileWriterTest` (15: the line format, a runaway message, rolling at the limit with both files and the order of
their lines, the drop counter with a stalled writer and an `append` that does not wait, an unwritable folder and no folder at all turning the file
off once, a notice that throws, the switch off writing and removing nothing, 8 threads of 1,000 lines with none torn and each thread's in order,
Clear, export order and an export that cannot be written, stop, a flush on the writer's own thread), `LogTest` (12: the same text as logcat, `v`/`d`
only when debuggable, a throwable as class and place in release and the trace in one line in debug, the crash hook's order and a hook whose log
fails), `LogHygieneTest` (8: only `Log` appends, and the cloud-secret scan now reads `BackupRunLog`, `BackupWhy`, `BackupPass` and the retries of
`S3Client`), `LogFileSettingTest` (5), `LogShareTest` (4), `BackupWhyTest` (5), `BackupRunLogTest` (9: the heartbeat's minute and its speed, which
files get a line, the pause lines, the closing numbers, only words and numbers), `BackupNotesTest` (10: the engine's plan, a drive's heartbeat and
pauses, every file end of a bucket run with its seconds, a heartbeat while uploads stall, the worker's wiring), two in `S3ClientTest` (retries
logged by status or class and never the key, the bucket or the address), one each in `MemoryPolicyTest`, `PrivacyReportTest` and `OwnFilesTest`.
Mutation-checked: 8 mutants of the writer (no rolling, a roll that drops the file, drops not counted, a blocking append, no drop line, the switch
ignored, a failure that does not turn it off, Clear leaving the previous file) and 8 of the lines (a heartbeat on every call, a line for every
file, memory numbers for every pause, no heartbeat in the poll loop, a failed file not noted, no retry line, no pause note on a drive, the message of
a throwable in release); all killed.

**Not seen.** No emulator or phone was used: the row and its two buttons on the Privacy page, the share sheet with the log, `adb pull` of the real
folder, and a night's run are untested by sight; nothing about how long a real 76 GB run writes is measured.

### 13.16 The browser reader core

A second reader of this format, in the browser (`web/viewer/`, plain ES modules, no dependency, no build step; its README has the module map).
It is the core only: the recovery code, `repo.json` and `k`, the listing and merge of `x/`, thumbnails and ranged reads of originals, Signature V4
over WebCrypto. It reads and never writes, and keeps every secret in memory only (WebCrypto keys that cannot be read back; the raw bytes are
zeroed once imported). Its pages, share mode and service worker come later (`sealed-bucket/spec/WEB_SHARING.md`).

- **It reads exactly what the phone reads.** The rules of sections 1 to 5 are ported from `CloudFormat`, `CloudEntry`, `StrictJson`, `CloudRepo`,
  `CloudCode`, `IndexMerge` and `LibraryIndex`: the headers a kind may have (the chunk size from the kind, never the object), canonical lengths,
  the counter and last flag of every chunk, the metadata block's zero padding, strict UTF-8 and strict JSON (a key twice, nesting past 16, a
  whole number kept apart from `3.0`), types never coerced, the merge by id and the rows of one file with its older copies, the counts, the
  listing caps (10,000 segments, 1,000 a page, 20,000 objects, a token given before or over 1 KiB), and a ranged read that must be a `206` with
  exactly the `Content-Range` of section 12. A segment whose body is not its listed size is unreadable, as a saved copy is on the phone.
- **Known answers come from the app's own code.** `WebFixturesTest` seals a small repository with a fixed key, code and salts (an original of
  three chunks, its thumbnail, two segments with damaged, newer and rebuilt lines, a gap) into `sealed-bucket/vectors/repo`, with the merged rows and
  range hashes the Kotlin code reads back, and fails when the committed files differ from what the code makes now; the node tests decrypt them.
  An in-process bucket checks the Signature V4 of every request on its own.
- **Where a browser differs.** A reader in a page cannot read a response's `Date` (it is not a header CORS exposes by default), so it does not
  correct a skewed clock; it tries each request once; and `fetch` strips tabs around header values, so a `Content-Range` with a tab at an end
  is accepted there though section 12 refuses it. `-0` reads as 0, as Android's parser reads it (the JVM's reads a fraction): section 5 does
  not say which.

### 13.17 New items on mobile data

**"Back up new items on mobile data"**: a second switch under "Back up automatically while charging on Wi-Fi", **off by default**, also for
every bucket set up before it existed (`CloudConfig.mobileData`, read as off when the saved file has no such key). It turns on only through
its own question ("Use mobile data for new items?", buttons "Allow mobile data" and "Not now"); that answer is the permission, and the
moment it was given is kept (`mobileConsentAtMs`). Turning it off asks nothing, takes its work away and stops a mobile run that is going.
A new destination (Change) starts with it off again; the limit that was chosen is kept. With the automatic backup off the row is shown as
not available and says why. No Android permission was added, and nothing tells 4G from 5G: the phone only says whether the network is
metered, validated and roaming.

- **Which items.** Only photos and videos the library got at or after that moment: MediaStore's date added (`MediaItem.addedSec`), compared
  by the second (`MobileData.isNew`). The library as it was never goes over mobile data, and an item with no date added does not either.
  A fresh date added alone is not enough: the item's own date (the date taken a camera wrote, else the file's last change) must also lie
  no more than a day before that moment (`MobileData.countsFromSec`, `madeSec`). A copy of an old photo and a media list that Android
  rebuilt both date an old file as added today, and such a file waits for Wi-Fi; so does an item with no date of its own. A photo taken
  now has both dates now and waits for nothing.
- **How much.** A limit a day, 100 MB, 300 MB (the default) or 1 GB, counted over what a mobile run sent while the phone was not on Wi-Fi
  (`MobileMeter`, from the run's own progress; written at most once a second or a megabyte; what a second try of a file sends again is
  counted too). The count is kept in `backup-watch.json` with the local calendar day it belongs to, and the largest day seen wins: a
  restart keeps it and a clock set back gives nothing back (`MobileData.spent`, `add`). A day more than one day ahead of the clock (it
  was set far forward and back) is brought back to today by the next look, with its bytes: still nothing is given back, and the next day
  starts at nothing instead of the count holding until the calendar gets there (`MobileData.settled`).
- **A file that cannot finish.** A file that Android's time limit cut in a mobile slice in the background, after four minutes in flight,
  is left to Wi-Fi for a week, and a mobile slice that copied nothing and counted no cut holds the next mobile run for six hours
  (`MobileCuts`; `mobileCutDay` and `mobileNoProgressAt` in `backup-watch.json`). Neither touches the Wi-Fi backup's own large-file
  memory or its hold. The page's count of new items does not leave these files out.
- **Beside the Wi-Fi backup.** A Wi-Fi run or a press that finds the mobile run going is run again by WorkManager under its own unchanged
  constraints (`RunGuard.behindMobile`), and a mobile run that leaves queues the Wi-Fi backup's look, which waits for the charger and an
  unmetered network as always. The mobile switch cancels under a gate of its own, so turning it off never refuses a Wi-Fi run's retry.
- **Whole files only.** Before a mobile run starts, the new items that fit what is left of the day are chosen, smallest first
  (`MobileData.take`). A file that does not fit waits whole, for Wi-Fi or the next day; nothing is cut mid file because of the limit, and a
  run with nothing that fits does not start.
- **On which link.** A metered, validated network that is not roaming, with Data Saver not keeping the app off it
  (`MobileData.linkNo`; the reads are `DeviceConditions.roaming` and `dataSaverBlocks`, in the one file that reads the network). No charger
  is needed; a low battery and battery saver still hold it. Data Saver is only read and said on the page, never worked around.
- **What is sent.** The same encrypted objects to the same bucket through the same engine, target and ledger as every run: a mobile run
  only narrows the list of files it is given. Its log lines hold counts and one-word reasons.

**Not counted against the limit:** what a run adds besides the files themselves (thumbnails, the index, metadata), a file the bucket
turned out to hold already (nothing is sent for it: the progress says its bytes apart, `BackupProgress.bytesSkipped`, and the meter leaves
them out, 13.19), and "Back up selected" on mobile data, which asks with its own size each time. A file with no camera date whose copy also has a new last change (a screenshot copied today) cannot be told from a new
one and reads as new; the limit a day bounds what that can cost.

The work and its rules are in docs/BACKUP_UNATTENDED.md section 13.

### 13.18 The Backup page: one state, labelled groups, one sheet

A change of layout and words only: no rule of the backup, its work, the limit a day or a permission changed, and nothing stored changed.

**The top card** says one state in one sentence, with a line under it and at most one main button (`ui/backup/BackupTop.kt`, `BackupTopTest`).
The destination's name is not on the card: it is the title of its own row.

| State | Sentence | Line under it | Button |
|---|---|---|---|
| Nothing chosen | Choose where backups go | A drive, a folder, or cloud storage of your own. A backup never deletes anything from this phone. | Choose a folder or drive, Back up to the cloud |
| Running | Backing up 12 of 214 (Getting ready before the count) | 40.0 MB of 1.2 GB, then a pause line when the phone holds it back | Stop (tonal) |
| Waiting | the queued line: Waiting for Wi-Fi and the charger, Could not reach the cloud. Trying again in about N minutes., Starting again in about N minutes. | | Stop; Try now as the main one while a retry waits |
| The key is gone | The key is missing on this phone | Set up this cloud again to go on backing up. | Set up again |
| Not allowed | Backup is off | Nothing is sent or read until you turn it on. | Turn on (opens the same question as the switch) |
| Drive cannot be written | Cannot write to this drive any more | Choose the drive again to go on backing up. | Choose it again |
| Drive not plugged in | Drive not connected | N items to back up. Plug it in to back up. | none |
| Still counting | Checking what is backed up | a moving bar | none |
| Vault not finished | Finish adding to the Vault first | Nothing is copied until then. | none |
| Files wait | N items to back up | Last backup, then what starts the next one | Back up now (main) |
| Nothing left | Everything is backed up | the same two lines | Back up now (tonal) |

Work that goes or waits wins over every other state, so its Stop stays in reach.

**The count never goes back.** A long backup runs in turns and each turn counts only what is left. The card adds up the turns it has
seen (`RunProgress`) and never shows a smaller count or a shorter bar than it showed; the bar is hidden for work that only waits and has
counted nothing. Display only: the run's own counters and the notification are as before.

**Groups**, in this order: When it runs (the automatic switch and Only while charging; for a drive its one switch), Mobile data (the switch
and the limit a day), Folders (Folders to back up, the folder layout for a drive, the Photo locations notice), Your cloud (its name, Cloud
library, Saved copies, Share links, Connect to this cloud, Show the recovery code) or Your drive, More (Skip files already backed up, Free
up space, Drives and folders, How backup works). Stop using is alone at the foot in the error colour, and its question confirms in the
error colour. "Keep backups going" is shown only while something is in the way.

**Rows say one line; the sheet says all of it.** The switch rows carry a short line (`CloudText.autoLine`, `chargingLine`,
`MobileText.rowLine`, `CloudText.FORGET_LINE`). "How backup works" opens a sheet with the whole sentences that were on the rows and in the
footnote, unchanged: when the automatic backup starts and what makes it wait, the charger rule, what mobile data is used for, a Samsung
phone's own steps, what Stop using forgets, and what leaves this phone. A row says "Wi-Fi"; the sheet keeps "an unmetered network
(usually Wi-Fi)", which is the rule.

The notification "Backup paused" that stayed while a later run copied files (stability review, area B, finding 2) is taken down by the
worker at the run's first sent bytes (`BackupAlerts.pauseEndedBy`, docs/BACKUP_UNATTENDED.md section 4). The notification channel is
still named "Back up photos".

### 13.19 Robustness: the restore's step log, a part that stands still, skipped files and the limit a day

**A restore no longer writes its whole queue at every step.** Before, each step of each item (the hidden row, each synced count, the publish,
the ledger row) wrote the whole list again: about 2.3 MB a save for 15,000 items, 139 GB over the restore in the test that counts it. Now
`RestoreQueueFile.save` adds **one synced line** to `no_backup/cloud-restore.json.log` when the save changes one item of a going queue
(`RestoreQueueLog`): the same test writes 27 MB in all (six whole saves and 60,000 lines).

- **The queue is the file plus the lines of its own generation.** A going queue's file names a random generation (`gen`) and is version 2;
  the log's first line names the log's version and that generation, and each line after it a step: its number (1, 2, 3, in order), the item's
  place and the item as it is now. Ids, a hidden row's address and byte counts only, as in the file.
- **Folded back into the file** (one whole save, a new generation, the log removed after the rename) on any save that is not one item's step
  (Stop, Continue, Try again, a pause, the run's end, an orphan row), on the first save of each queue object (so of each run: a run never
  adds a line after what an earlier process left) and once the log is as large as the file (64 KiB for a small queue).
- **A kill at any point reads back as the queue before that save or after it.** A last line with no line end did not happen, and neither did a last line that has its
  end and does not parse (a sector torn at power loss): the queue is the one before that save. A log of another
  generation is one the file already holds (a kill between the rename and the removal) and is not read. A step is saved before the step after
  it begins, as before.
- **Never a guess.** A log of this generation that is not exactly this queue's steps (a newer log version, a name this build does not know, a
  line before the last that does not parse, a number out of turn, another item or size at that place, a row that is not MediaStore's) makes the whole queue
  unreadable: `load` answers null, nothing runs, Stop changes nothing, as for a queue file that is not whole.
- **Older and newer builds.** A file of the build before (version 1, no generation) is read as it is, and a log beside it is not its own. A
  queue that is not going is written as version 1 again, with no log. A going queue is version 2 so that an older build reads it as no queue
  rather than as the file without its steps.
- **A save that fails** (a full phone) may leave its line whole or cut: the engine does nothing more in that run, as after a kill at that
  save, and the next save is whole.
- Clear and Stop using remove the file, then the log (`RestoreQueueFile.delete`); the rows named only in the log are deleted with the rest
  (`uris` reads both). The Privacy page counts the log with the queue and says it.

Tests: `RestoreQueueLogTest` (the bytes for 15,000 items, a kill before, half way through and after each save around every fold, each kind
of log that is not this queue's, the older file, the fold on Stop from the keyless view), `RestoreEngineTest` (a kill at every step of a
run, the saves now lines), `RepositoryForgetTest` (rows named only in the log).

**A request body that stops going out ends that request, and only that one.** A socket write has no timeout: with the network up and the
path to the bucket dead mid-part, an upload stood in the write until TCP gave up, the run could not leave (Stop is looked at between slices
of the body, not inside a write) and a new start found a run going. `JdkTransport.send` now writes a body through a watched stream, in
pieces of 16 KiB: when the piece in hand has not returned for 60 s (`WRITE_STALL_MS`), one shared watcher thread closes **that connection**.
The write fails, the request is a connection that broke (`NetError.Unreachable`), and the client asks again as for any dropped request (or
ends, when the run was told to stop meanwhile). Nothing else changes: `cancelAll` (which a restore's Stop and Back on the setup page use)
would have refused every later request of the transport, and the run's last write of the index goes through the same one. A slow
connection that keeps moving is never cut, however long the part takes (16 KiB in 60 s is the floor).

Tests: `JdkTransportTest` (a server that reads nothing: the request ends at the stall time and the same transport sends the next body
whole; a server that reads slowly: never cut), `ParallelUploadsTest.aPartThatStopsGoingOutIsCutAndSentAgainAndTheRunEndsWithItsIndexWritten`
(the real engine: the part is sent again, the run ends complete, the index names every file). Not proved here: the same on a phone's own
network stack with a real dead path (the code relies on `HttpURLConnection.disconnect()` from another thread ending a blocked write, as
`cancelAll` already does for a restore).

**A file the bucket already holds no longer counts against the limit a day.** The run's progress adds a skipped file's size to `bytesDone`
(the bar moves as for a copied one), and the mobile meter counted every rise of it, so a phone full of files the bucket held used up the
day's limit while sending nothing. `BackupProgress` now also says `bytesSkipped` (the part of `bytesDone` that was not sent; 0 by default,
so nothing else that makes or reads a progress changes), and `MobileMeter.seen(progress)` counts `bytesDone - bytesSkipped`. The bar, the
notification and the log line are as they were. Kotlin only: the Swift and JS packages have no run progress. Tests: `DuplicatesTest` (the
engine's own progress in a run of twins and in a run that sends nothing), `MobileDataTest`, `MobileWiringTest`.

## 14. Delete from cloud: what is built, and the order of the rest

"Delete from cloud" (tracker 1646) is built to `sealed-bucket/spec/CLOUD_DELETE.md` (format 2, the owner's decisions D1 to D13), not as
an erase of objects on a version 1 bucket. An erase without a tombstone cannot be made consistent: index lines are never removed, so every
other reader (a second phone, the iPhone app, the web viewer, this phone after a reinstall) keeps showing the item, offers a restore of a
file that is gone, counts the object as lost at its weekly check and uploads the file again when it still has it. The tombstone and the
raised marker are what close that, so the screens come last and the readers first (the spec's release order, section 14).

What the design is, in the words of the task:

- **Entry and selection.** Cloud library, selection mode, "Delete from cloud". One sheet for cloud-only items and for items also on the
  phone; "From the cloud only" keeps the phone's copies and says so. Never offered as one tap after "Select all".
- **Confirm.** Count and size, what is kept for 30 days and what cannot be got back after it; the red button. The deliberate second step
  (the typed count) is asked where the spec puts it: "Erase now", when any chosen item has no copy on this phone (D6).
- **The journal and the order.** The request is a sealed row in `cloud-removals.json` before anything is sent (`QUEUED`), then the marker
  is raised and read back, then the tombstone segment is uploaded (`MARKED`), then the ledger, the caches and the restore queue are
  settled, then the row goes. Each step is safe to repeat; a row records the tombstone it writes before it writes it.
- **Objects are erased later, never in the tap.** The purge names only `o/<id>` and `t/<id>` of ids that have been due for a whole day in
  a fresh, whole index with no damage, under a marker that has said 2 for a day, and only when no version of the object is as late as the
  tombstone's segment. Any doubt keeps the object.
- **An item still on the phone** moves to the ledger's `removed` table and is never uploaded again by any phone (the `Removed` answer);
  its info sheet says so and offers "Back up again". An edited or moved file is a new item.
- **Shared objects.** Chunks are never shared between objects. A duplicate file is only a ledger row that names another file's object:
  deleting the item deletes that copy for every file recorded as held by it, and the sheet says how many.
- **Never beside a backup or a restore** (`BackupRunning.global`), and never for another destination or key (the queue is stamped).

**Built first (branch `feat/delete-from-backup`): the Kotlin reading half.** Nothing in this half writes a tombstone, raises a marker or erases an
object. A bucket whose marker says `gcb` 2 is read and backed up to; one that says 3 or more is refused as before.

- The Rust core's format 2 readers cross to Kotlin (`parse_segment2`, `read_marker`, `repair_version`; `RustReaders`).
- `IndexView` (the package's `backup/cloud`): live and deleted ids, held or due at a clock, damage and newer lines counted, what a purge
  may name. `Lines2VectorsTest` runs every case of `lines.json`, `merge.json` and `markers.json` through it.
- Every Kotlin read of the index leaves out an id a later tombstone decides (a tie goes to the entry, a damaged tombstone deletes
  nothing, a tombstone in a replaced segment is not read). The backup's weekly check (`CloudIndex.read`, `reconcile`) does not count its
  missing object as lost and never rebuilds an entry from an object still there. The cloud library's merge (`IndexMerge`) makes it no
  row, no older copy and no holder, so the grid, the viewer, restore's entry lookups and "Skip files already backed up" cannot name it,
  and the look at the objects does not show it again from its own record. Tests: `DeletedIdsTest`, `IndexMergeTest`.
- Format 2 counts a `v` 2 line with no kind as damage (version 1 skipped it): `vectors/repo/expected.json` keeps version 1's count and
  the reader is held to `vectors/lines2/repo-format2.json`.
- **A run reads the list before it sends a file** (`KeyedTarget.deletions`, `BackupEngine.settleDeletions`), through the library's saved
  list when there is one and whole from the bucket when not, on any network the run itself may use. A list that cannot be fetched ends the
  run (nothing is sent on a guess); a damaged segment does not. A run with nothing to send reads nothing. Before each index segment is
  uploaded the new segments are looked at again, and a waiting entry of an id deleted meanwhile is dropped (`flushLive`); the ledger's row
  of that file is a removed row by the end of the same run (`KeyedTarget.deletedMeanwhile`). A look that fails part way marks no segment
  as looked at.
- **The library's saved list answers only when it is whole** (`LibraryIndex.readWhole`: the listing read to its end, every segment opened).
  A listing that was cut, or a segment a full phone could not keep, sends the run to the bucket's own whole read (`CloudIndex.read`); it
  is never a reason to call a deleted file live.
- **Mobile data.** The bytes the run fetched to read the list are told to the host once (`BackupControl.listRead`) and the mobile run's
  meter counts them against the day's limit like the bytes it sends (`MobileMeter.read`). They are counted after the read, so the read
  itself is not refused for the limit: a run whose files were chosen to fit the day can pass the limit by the size of the list, and what is left of the day is less for every
  later run.
- **The ledger's `removed` table (schema 4).** A copied row whose place was deleted moves there in one transaction; a file about to be sent
  whose own object is deleted gets a row there in place of an upload; the planner asks it first, so such a file is neither sent nor
  "missing" (`BackupPlan.removed`, counted in `BackupResult.removed`, in no text yet). Every count of what waits in the app (the automatic
  looks, the stale notice, the Back up page, the mobile run, a selection) is made through `LedgerFacts`, which reads the three kinds of row
  together; a selection says "It was deleted from the cloud." for such an item. A row marked `again` lets exactly that file through,
  and a new copy clears it (`Removals.backUpAgain` sets it; the button is a screen). A removed row whose place is live again by a later
  entry (put back on another device) is a copied row again. The migration only adds a table: an older build that opens a version 4 file
  leaves the table unused and reads a removed file as not backed up, so it frees nothing of it (`LedgerSqlTest`).
- **Restore** ends an item whose id was deleted with `RestoreWhy.DELETED_FROM_BACKUP` ("N were deleted from the cloud"), only when the list
  was read whole; nothing is fetched for it.
- **Saved thumbnails and copies** of a deleted id go from this phone at a read of the list once its purge time has come, and stay while it
  is held.
- **Free up space** reads tombstones (`CopyCheck`): a tombstone no longer pauses the check, a photo whose copy was deleted has no copy to
  vouch for it and stays on the phone, and a deletion written since the check keeps that photo and no other. Damage and lines of a later
  format pause it as before.
- **The marker** (`CloudFormat.MARKER_MAX`, `CloudRepo.isNewer`, `Repo.isFor`, `CloudRepo.repairVersion`): 1 and 2 are accepted by a run,
  setup, the reader and Free up space's check; a good marker is never written; a missing or damaged one is repaired only after the index was
  read in the same run, to 2 when its own text said 2 or the index holds a line of format 2 or later, as the run's first write, and only
  when `repo.json` still reads as it did before the index was read (a marker another device wrote meanwhile is left). New
  repositories are made with 1. Tests: `MarkerFormat2Test`.

**Built next: the writer half and the purge (package only, no screen, not reachable from the app).** The order below is the order of the
code; every name is in `sealed-bucket/kotlin/core`, `backup/cloud`.

- **The bucket clock** (`BucketClock`, fed by `S3Client` from the `Date` of every answer, counted on with `Host.elapsedMs`, which the app
  gives as `SystemClock.elapsedRealtime`). Every `at`, `pa` and `r` is written by it; the purge goes by the earlier of it and the phone's.
  With no `Date` nothing that needs a time is written or erased (`RemovalEnd.WAITING_FOR_TIME`); a backup of files with no tombstone goes on.
- **The rules** (`RemovalRules`, `Purge.run`) are pure functions held to `vectors/lines2/writes.json`, `putback.json` and `purge.json`.
- **The request** (`Removals.request(ids, mode, seen)`, modes `Delete(7|30|90, or 0)`, `EraseNow`, `PutBack`): a sealed row in
  `cloud-removals-<place>.json`, stamped for this key and place, durable before it returns. It reaches no bucket. Erase now and a put back
  are taken only with the winning tombstone the user saw, and do nothing when another tombstone has won since. **A request that names an
  id an earlier request still waits for is refused whole** (`Asked.Refused(null, alreadyAsked)`): two requests for one id in one run would be
  judged against the same reading of the list and the second lost with the wrong words. `cancel(rowId)` takes out what no run has started on.
- **The queue is its file** (`RemovalQueue`): a screen and a worker hold two writers over it, so nothing of it is kept in memory between
  calls and every change is one step under a lock of the file (read, changed, put back whole). A run works on a copy and changes an id only
  by naming it: `claim` records the tombstone it is about to write (or that a put back has begun) **only while the id is still queued**, so
  an Undo that came first is never applied and one that came after takes nothing out and returns 0. A request made during a run is kept for
  the next. A row number is never given twice, also after the file was cleared. `request` and `cancel` are safe beside a run.
- **One pair of files for each place** (the queue, and the records below as `cloud-removed-<place>.json`; `<place>` is 16 hex characters
  of the SHA-256 of the target id): what waits for one place is never written over while another is in use. `Repository.forgetLocal`
  takes the pair of the place being forgotten (every place's when no destination is set), so the same place set up again with the same
  key finds no old request.
- **The run** (`Removals.run`), in this order, each step decided again from a list read fresh, so a kill anywhere is repaired by the next
  run: (1) `BackupRunning.tryEnter`, else `BUSY` with no request made; (2) `repo.json` and the key object: a newer format or another
  backup's key ends it with nothing written; (3) the whole index from the bucket (a list that cannot be fetched writes nothing; damage does
  not stop a tombstone, it stops the purge); (4) the marker: raised to 2 with `r` only when `repo.json` still reads as it did before the
  list was read, then read back, and no tombstone is written unless the read-back is an accepted 2 of this code
  (`WAITING_FOR_MARKER`); (5) per id, the row records the tombstone it writes (`queue.claim`) before the tombstone goes into the sealed
  index journal (`CloudIndex.bury`), then one segment is stored at once (`flushRemoval`); (6) the list is read again, **always when this run stored a line, whether or not it goes on to the purge** (a host's run mostly does not:
  `run(purge = false)`), and the ledger is
  settled by what it says (`markRemoved`, `unremove`), then the row goes; (7) the purge. At step 1, with every other writer shut out, the
  writer reads its journal, state and records again (`reopen`): a writer kept across a backup never saves what it read before over what
  the backup saved since.
- **A backup never stores a tombstone**: `CloudIndex.flush` stores entries only, and a tombstone a killed removal left in the journal
  waits for the writer's next run, which raises the marker first.
- **A put back** looks at both objects first (`HEAD`), copies a hidden original back from its newest version, writes the thumbnail again
  (an empty one when it is gone) and only then an entry later than the tombstone. A gone original writes nothing. The run after looks
  once more and hides the item again (due at once) when its original is gone. **A "not found" is believed only when a listing of the name
  does not show the object either**: one wrong `404` would otherwise hide an item for good or empty its thumbnail. The put back is put on
  record before its entry is stored, so a kill right after the segment still leaves the second look to the next run.
- **When a put back may begin.** Held, or due for less than a day **less one hour** (`RemovalRules.PUT_BACK_MARGIN_MS`): any device's
  purge may start when that day ends, and a thumbnail landing between that purge's last look and its erase of the original would not
  save it. Later than that it is "could no longer be put back" (`tooLate`), unless this phone's purge kept the id, **or the put back was
  asked for in time and has waited in the queue since** (`RemovalItem.holds`, decided at the request by the clock a screen goes by): such a
  request holds the id on this phone until it is written or cancelled. This phone's purge skips every id with a put back in the queue;
  a held one is written however late it reaches the cloud when its two objects are still there, and "erased before they could be put
  back" when another device got there first. `Removals.pendingPutBacks()` names the ids that wait.
- **An item still on the phone** is a row of the ledger's `removed` table and no phone uploads it again. `Removals.backUpAgain(key)` marks
  the row; the next run sends a new copy: thumbnail, original, and an entry later than the tombstone by the bucket clock, stored at once.
- **The purge** (`Purge.run` over `BucketPurge`, the one caller of `S3Client.erase`, which can name only `o/<64 hex>` and `t/<64 hex>`):
  only ids due for a whole day, in a whole index with no damage and no newer line, under a marker whose `r` is a day old, whose every data
  version was written before the tombstone's segment (whole seconds). Per id: the thumbnail is listed again, its versions erased, listed
  once more (a new version keeps the original), then the original. Three kinds of bucket: versions kept (`ListObjectVersions`, each
  version erased by id), not kept, and not implemented (erase by name). The version id `null` (S3 and MinIO, for what was written
  while no versions were kept) is sent as it is, so a bucket whose versioning was turned on later is erased and not only hidden. A key that may not erase a version hides the name, the result
  says so and never "erased", and the key is remembered so the next run does not try again. `S3Client.delete(name)` no longer exists.
- **Records** (`cloud-removed-<place>.json`, plain, stamped): ids kept, ids gone, the key that cannot erase, put backs to look at again. Nothing in
  it can cause an erase.
- **A backup run raises a good `gcb` 1 marker** when the list holds a line of format 2 or this phone saw 2 before (saved in
  `cloud-state.json`, never lowered), after the list was read and only while the marker still reads the same.

**Held by tests.** `Lines2VectorsTest` (40 writes, 15 put back checks, 36 purges, three of them a key that cannot erase), `BucketVersionsTest` (clock, versions in three modes,
the erase's name guard, copy inside the bucket only), `RemovalsTest` (order of writes, every refusal above, a kill at every request of a
delete, a put back and a purge followed by a run that must end the same, the purge in three modes and on a bucket that began to keep
versions later, an Undo and a request from a second writer in the middle of a run, a writer kept across a backup, a wrong `404`, the last
hour, a put back that waited), `RepositoryRemovalsTest` and `RepositoryForgetTest` (a pair of files for each place), `MarkerFormat2Test`,
`OneWriterOfDeletionsTest` (only the purge erases, only `Removals` buries, flushes a removal, copies back or runs the purge; only
`Repository.removals` makes it; the only `DELETE` requests to a bucket are the erase and the end of an unfinished upload) and the app's
`NoDeleteFromCloudYetTest` (no shipped source or build file of the app names the writer or opts in to the package's own API).

**Reachable from the app through two files and no other** (branch `feat/delete-from-cloud-ui`). `Repository.removals` stays
`@SealedBucketInternal`; the app opts in only in `backup/cloud/removal/PhoneCloudDeletes.kt` (saves a request a confirm sheet handed it) and
`backup/cloud/removal/CloudDeleteWorker.kt` (runs the writer as work). `DeleteFromCloudEntryPointsTest` replaces `NoDeleteFromCloudYetTest`: no
other shipped source or build file names the writer, a request is made only by the first file, a run only by the second, the entry point is made
only for the Cloud library's visit, and both red buttons are off until the count is typed (the exceptions are one item at a time: the viewer's Delete and Erase now of a single item, below).

**The screens (the app's `ui/cloudlib`, words in `DeleteText`).**

- **Delete from cloud**: the Cloud library's selection bar. The bin is off, with the reason in its label, until the list of this visit is
  complete and fresh (`CloudLibraryPage.deleteOff`: a `Ready` list checked against the cloud now, its files compared to the end with none left
  out; a saved list that could not be checked and a list read in part keep Select and Restore and never the bin) and the phone was looked at.
  The confirm sheet says how many and how much, that they leave the library on every device, which copies on this phone stay, the 30 days in
  "Deleted from cloud", what is permanent after them, and in red: how many are not on this phone, a large part of the backup, the first delete in
  this cloud. The red button works only once the count is typed (`CloudDeleteRules.mayConfirm`; asked for every delete and erase of more than one item
  and for the bulk Delete of one; the viewer's Delete and Erase now of a single item are Confirm or Cancel). The tap saves the request on this phone and asks for the worker; nothing is sent from the tap.
- **Delete in the viewer** (the library's viewer, not the one Photos opens): a toolbar action for the item on screen, off exactly when the bin is
  (`CloudLibraryPage.binOn`) or the list does not name the item. The same sheet and the same request, as Confirm or Cancel with no typed number
  (owner, 1-02); the item is kept from the tap. After Confirm the viewer drops that page and shows the next one, else the one before, else closes.
- **Preview strip in the viewer** ("Preview strip", Settings > Viewer): the Photos viewer's strip over the same pages, thumbnails only and never
  over mobile data (`CloudStrip.kt`). A private item is blurred in it even after its page was shown; a lost one is a plain square.
- **The card** in the Cloud library: what waits and for what (Wi-Fi, a backup or restore going, the cloud's time, its confirmation, a refusal),
  with Cancel while no run has started on it; then what the last run did, from `RemovalRun`'s counts ("Deleted 12 items from the cloud. They stay
  held for 30 days or more. After that 340 MB is freed in your cloud."). "Erased" is said only of what the purge says is gone, never with a key that cannot erase.
  What waits is said as what was asked ("A request to delete or erase 12 items is saved on this phone. It is sent when ..."): a delete and an
  Erase now wait in one count, and an item asked to be erased now is deleted already. **Only what no run has started on is said to be saved
  here and still to be sent**: an item a run has taken (its line recorded or stored, `DeletesState.begunDeletes`) may be deleted on every
  device already, for instance after a run that stored the list and then lost the cloud, and is said so ("A request to delete or erase 1 item
  was started and may be applied in your cloud already. It is finished when ...").
- **No promise the key cannot keep, and no day.** The sheet and the card read the remembered "this key can only hide" (`CloudDeleteFacts.cannotErase`,
  the notes' own fact, read only): with it the sheet says the items stay hidden and still stored and that no space is freed, and the card says
  the same of what a run deleted. Without it the words say "after 30 days or more" (an item is erased a day or more after its hold ends, by a run
  on Wi-Fi). In the list, "Being erased" is said only while nothing known stops a run from erasing; otherwise "Hidden, waiting" with the reason
  (`DeleteText.notErasing`: the key cannot erase, part of the list cannot be read, the cloud refused the last run). Known gap: "part of the list
  cannot be read" is known only from the last run's result while its card has not been dismissed; the notes do not keep it.
- **The first delete** warns that older versions of the app and other apps that use the cloud cannot open the backup until they are updated,
  and that an update may not be out yet (no released iPhone or viewer build reads format 2).

  with Cancel while a delete or an erase waits that no run has started on (`CloudDeleteGate.state`: an item a run has taken is not counted).
  **Cancel takes back deletes and erases only, never a put back** (`DeleteRequests.cancel`): a put back asked for in time and then dropped
  could not be asked for again in the last hour, and its item would be erased when its hold ends. With both waiting the card says so
  ("Cancel takes back the delete only. A put back is not cancelled."); a put back alone has no Cancel. A Cancel that comes after a run took
  the items says "It already started, so it cannot be taken back. You can put it back after." (nothing is promised of an erase), never
  "try again"; "Could not cancel now ... Try again in a moment." is said only when the saved requests could not be opened. Then what the last run did, from `RemovalRun`'s counts ("Deleted 12 items from the cloud. They stay
  held for 30 days, then 340 MB is freed in your cloud."). "Erased" is said only of what the purge says is gone, never with a key that cannot erase.
- **Deleted from cloud** (the library's menu, and Show on the card): a grid (`DeletedScreen`) of the lines of the list read whole in this visit
  (`LibraryVisit.deleted`), in the library's place. A tile is the item's thumbnail through the library's loader, never an original, with its days
  left. Long press or Select, Select all, then Put back or Erase now over the selection, each taking only the items it can act on; a tap shows one
  larger with the same actions and Back up again. "Erase all" is Select all then Erase now. The erase confirm shows thumbnails and says how many,
  that it is permanent and how many have no copy here; one item is Confirm or Cancel, more are typed (owner, 1-02: this replaces D6's typed count
  for a single item with no phone copy). A put back and an erase hand back exactly the line that was shown (`seenOf`).
- **What a tile may draw.** The cloud's list keeps no name, date or private flag of a deleted item. This phone notes the date and the flag when it
  deletes (`DeleteNotes`). An item noted as private, or not noted (deleted on another device or before this), is blurred, and its larger view
  asks the Vault's lock first. Names are not shown. A mark of the folder (a digest, not its
  name) is noted for an item that was not private, so a folder marked private later blurs it. "Show all" asks the Vault's lock once and shows every
  tile sharp until the app leaves the screen, keeping no sharp private picture in memory. A note goes once its item was put back, or erased with no
  file on this phone.
- **Buttons and the confirm.** In both viewers no button acts while the preview strip shows another picture than the page (`PageActions`). A
  one-tap Confirm is on only once its sheet stands still (`sheetSettled`), and the viewer's shows the item's thumbnail.
  Any answer of the writer but "queued" is said as "could not be done now",
  **but for one**: a request refused because some of its items already wait for an earlier request says how many ("3 of these already wait for
  an earlier request. Nothing was changed."), on the confirm sheet too, and never "try again" (a second try is refused the same way). A tap
  in the list is saved in one piece and one at a time (`OneAsk`): a double tap asks once, and a closed sheet does not cut a save from its answer.
- **The delete sheet cannot be left between the tap and its answer**: while the request is being saved Back, a swipe and Cancel wait, and
  the save and its answer are one piece a closed sheet does not cut (`askedInOnePiece`), so no request is saved with nobody told.
- **Stop using and a new destination** cancel the work, wait for a run that is inside (30 s) and keep everything that opens the saved
  requests out until the destination's files are gone (`CloudDeleteScheduler.stopAndHold`, `DeleteRunGate`): a run in flight would go on
  writing to the old cloud and make its journal, state and records again. A run that did not stop forgets nothing; the
  backup and a restore were stopped before that was known, so the words say what was stopped and what is kept, never "nothing was changed"
  ("A delete from your cloud is still being applied and did not stop. The backup and any restore were stopped. This cloud is still set up,
  and its key and your saved requests are kept. Try again in a moment.").
- **The worker** (`CloudDeleteWorker`, unique work `cloud-delete`): asked for after a request, after a cloud backup run or a restore ended and at app start;
  constraints an unmetered network and a battery that is not low, linear back-off, at most 5 tries. It checks the network again itself, stops
  between items when it is gone, and looks for items to erase only in a cloud this phone saw hold deletes and at most once a day. It never asks
  the mobile backup's consent or limit anything.
- **Settled on this phone** (`DeleteSettled`): `deleted(ids)` ends the restore queue's items of those ids that are not on the phone yet as
  `DELETED_FROM_BACKUP` (`RestoreJob.endDeleted`; a published file stays), `gone(ids)` drops their saved thumbnail and copy
  (`Repository.forgetGone`). What a run's purge said (gone, kept, a key that cannot erase) and the sizes of what this phone deleted are kept in the
  app's own `cloud-delete-notes.json`, stamped, cleared with the destination; nothing in it can cause a delete.
- **Elsewhere**: the library says "N deletions in the list could not be read" (`LibraryHealth.damagedDeletes`); a backup's end says the files it
  left out as deleted, with a message that is shown anyway; the consent sheet and the privacy pages say the app erases only when asked.
- **The Backup page** never says "Everything is backed up" while files are left out as deleted (`BackupOverview.removed`, from the plan's own
  count): "Everything else is backed up" with "N files were deleted from your cloud and are left out." (`BackupTop.removed`), also beside a count
  of files that wait.
- **Free up space and a delete that waits.** A delete saved on this phone has not reached the cloud: its list still calls the item live, and
  the copy is erased later. Free up space therefore asks this phone before it vouches for any copy (`BucketCopies.leaving`: every id of a waiting
  delete or erase, through the package's read-only `Repository.waiting`, and every copy the ledger's `removed` table holds). Such a copy is "not
  backed up" in the offer and the counts, at the check, in the Quick check, at the last look before the move (asked again at every look, so a
  Quick-checked record does not outlive a delete saved since) and at the look after it (a photo already in Trash is filed as copy gone, so Put
  them back takes it). With the saved requests unreadable nothing is vouched for. Nothing is written: `Repository.waiting` opens the sealed queue
  of this key and place, reads it and wipes its keys; it opens no door.
- **Stop using this cloud** drops the requests that were not sent (`forgetLocal`) and ends every later erase in that cloud (the worker skips with
  no cloud set up), so items deleted and not erased yet stay stored, unless another device that uses the same cloud erases them. Its confirm
  says so when a request waits or a deleted item may not be erased yet (`CloudDeleteFacts.left`, `StopLeavesText`), and the privacy pages say
  the same: keep using the cloud until the items are erased, or remove what is left with the provider's own tools. **A request a run has
  started on is never called "not sent" or "dropped"** (`Repository.Waiting.begun`: its line is recorded or stored, or its put back was begun):
  the confirm says it "was started and may be applied in your cloud already. Stopping does not take it back." What cannot be read, whatever
  was thrown, is said as not known (`CloudDeleteFacts.readOrNull`); the confirm's button never waits for the reading.

**Not built in the screens round.** The phone gallery's tick box "Also delete from the cloud" (D3), "From the cloud and this phone", the viewer's
menu entry, the choice of 7 or 90 days, the warning and tick box for items in share links (D10; the sheet's details say links work until the items
are erased), "N other files share this copy", the row on the Trash screen and the count in the menu, thumbnails in the list, a cancel of a waiting
put back, the words for requests that wait when a destination is changed or forgotten, and the check of one real Backblaze cloud by hand
(`tools/b2-check`). The app's tests run the real writer against the fake cloud through its two entry points (`CloudDeleteEndToEndTest`:
the first delete with no look for items to erase, an undo before the run, a put back, a Cancel after a run started, Stop using during a run).

**What the engine fixes ask of the screens (the engine's own list, kept as it was written; the items above say which are built).**

- The screens of the spec's section 13.1 with "cloud" in place of "bucket": the sheets, "Deleted from cloud", the cards, the typed count
  for Erase now (D6), the closing words from `RemovalRun`'s counts, "Back up again" in the info sheet.
- Call `request` from the sheets (passing the tombstone shown for Erase now and a put back), and run `Removals.run` from a worker: after a
  backup run and at app start, on an unmetered network, never from the tap. Take the names it uses out of `NoDeleteFromCloudYetTest`.
- **Undo:** `cancel(rowId)` returns how many ids it took out. Fewer than the row had (0 while or after a run took them) means the rest
  were applied or are being applied: for those the Undo is a put back (of a delete) or a new delete (of a put back), never a second cancel.
- **`Asked.Refused` with `alreadyAsked` not empty:** say that those items still wait for an earlier request, and offer its cancel.
- **A queued put back is "waiting to be put back", not back** (`pendingPutBacks()`): until a run has written it any other device may
  still erase the item when its time comes. Offer its cancel; after a run read `tooLate` and `erasedBefore` for the words.
- **Before a destination is changed or forgotten**, look at `pending()`: `forgetLocal` drops the requests that wait for that place, a put
  back included, and the words must say so.
- **The iPhone and every Android build without the reading half refuse the cloud once a marker says 2.** Must ship before the first
  raise: the Swift package already reads format 2 when asked (`CloudRepo.isNewer(_:than:)` and `isFor(_:upTo:)` with
  `CloudFormat.markerMax`, `MarkerTwoTests`), but the iPhone app still calls both with the version 1 default
  (`ios/App/Sources/Models/SetupFlow.swift`, in `look` and `beforeRun`) and writes its marker as `repoJson(code)`, a 1. Raising the
  default alone would let `beforeRun` write a 1 over a 2 it does not call its own: the app must pass `markerMax` at those calls, write its
  marker through `Marker.toWrite` (never lower), and its `SetupFlowTests` and `BackupServiceTests` change with it.
- Give `RemovalSettled`: `deleted(ids)` to end waiting restore rows and `gone(ids)` to drop saved thumbnails and copies at once. Both are
  conveniences today: restore ends such an item itself and the library's read sweeps the caches.
- Show a damaged tombstone in the health line and `BackupResult.removed` in the run's words.
- Check one real Backblaze bucket by hand (`tools/b2-check`): the shape of its version listing, a key without `deleteFiles`, the copy back.

**Limits, said plainly.**

- A put back and a purge of the same id on two devices at the same moment: a thumbnail the put back writes after the purge's last
  listing of `t/` and before its erase of `o/` (two or three requests) does not save the original, **on a bucket with versions too**; in
  one that keeps none the gap is wider, from the look before the thumbnail's erase by name, which takes the new thumbnail with it. The
  put back's own second look then hides the item again and says so ("erased before they could be put back"). The last hour of the
  purge's day is closed to new put backs for this reason; a put back that waited in the queue past that day and is written late (above)
  still runs this risk against another device's purge, which is why the screens show it as waiting until a run has written it.
- A queue file of this place that does not open (another key at the same place, or a damaged file) holds no request and is replaced by
  the next one; nothing is logged.
- The lock of the queue file is one process's: two processes of the app over one queue are not guarded.
- A key allowed to delete objects but not versions, on a bucket that lists the version `null`: the first purge says "cannot erase" though
  its hide by name did erase; the next purge finds nothing left and records the ids as gone.
- The records are in `cloud-removed.json`, not in `cloud-state.json` as the spec's section 6 words it.
- A put back's entry is not journalled: a kill before its segment is stored leaves the request queued, and the next run writes it again.
- The restore queue is not edited by a removal (the port above is for that).
- Real providers' answers (version listings, a refused version erase, `CopyObject` of a version, `Date` forms) are seen only on the fake.
