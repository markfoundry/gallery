# Putting the Rust engine into the app (W0 plan)

The Rust engine (`rust/engine`, docs/RUST_CORE.md) runs setup, backup, the library, restore and sharing over host ports. This page
is how it replaces the Kotlin engine behind the package's facade, in stages, from the code as it is on `feat/rust-wire` (main
9ba97219 plus `feat/rust-e1`). Anything not checked in code or measured says UNVERIFIED.

**Since 1 Jan (`feat/rust-engine`, main cd8c54c4 merged with `feat/rust-wire`):** the package lives in `sealed-bucket/`. Read the paths
below as: `rust/` = `sealed-bucket/rust/`, `cloudcore` = `sealed-bucket/kotlin/core`, `cloudcore-jdk` = `sealed-bucket/kotlin/transport-jdk`,
`cloudcore-rust` = `sealed-bucket/kotlin/rust-bridge`, `docs/PACKAGE_API.md` = `sealed-bucket/PACKAGE_API.md`, and the package's Kotlin
namespace is `com.markfoundry.sealedbucket`. Sections 1 to 10 are as written on 30 Dec against 9ba97219. **Section 11 lists what main
gained since and blocks every wiring stage until it is mirrored.**

Owner's rules this plan keeps: Rust is the long-term home of the cloud core; each stage ships on for everyone (no flag, no switch);
**backup, restore and the restore queue card switch together** (RUST_CORE.md section 11, shipping rule); format v1 stays frozen and
byte compatible; Google Drive comes later as a Rust door in the same package.

## 1. Where W0 leaves it

- `feat/rust-wire` = main + `feat/rust-e1` (the engine, `gcb-ffi`'s `engine_ports`, the five streams, reviews A and B). The
  bindings are regenerated: `gcb_ffi.kt` has the 18 port traits, `Cancel`, `RunGuard` and `run_idle` (16,298 lines, was 3,950). No port method is named `open`
  (`TransportsPort.openTransport`, `ShareDoorsPort.openDoor`, `SecretWrapPort.unseal`): UniFFI 0.33's Swift header quotes that
  keyword inside a C struct and the iPhone bindings did not compile (`rust/checks/toolchain.sh` failed on the plain merge).
- **At W0 (4a739c6d) nothing could call the engine.** No exported function or constructor took a port: the ffi crate exported the
  port traits and records, but not the facade (`Repository`, `BucketSetup`, `LibraryVisit`, `RestoreJob`, `ShareLinks`), and
  nothing returned a `RunGuard`. Zero Kotlin sources used any of the 136 new generated names.
- W1 (009805ac..) on the same branch (section 6): the first part of the facade is exported (`EngineRepository`, whose constructor
  takes the ports, and its `try_enter_run` method), the Kotlin ports exist, and a JVM test drives the engine through the real
  library against `FakeS3Server`. **No production path calls it**: at 451c5669 nothing in `app/src/main`, `cloudcore/src/main`
  (outside `backup/cloud/engine/`) or `cloudcore-jdk/src/main` names `EngineHost`, `EngineRepository` or an adapter.
- `cloudcore-rust/build.gradle.kts` now lists `rust/engine` as an input of the library (before, an engine change left the
  library stale under fresh bindings; `RustNativeBuildTest` guards it).

## 2. The ports and who implements them

All ports are synchronous, `Send + Sync`, owned values in and out (RUST_CORE.md section 3). The mirror trait is `XPort` in
`com.markfoundry.sealedbucket.ffi`. "Adapter" = a small Kotlin class in the package that turns today's Kotlin interface into the
port, so the app's own classes do not change.

| Port (ffi) | Engine use | Kotlin today | W-stage, what to write |
|---|---|---|---|
| `TransportPort`, `TransportsPort` | every bucket and share request (already signed by the engine's gateway) | `JdkTransport` (`cloudcore-jdk`, a `BucketTransport`) | W1: adapter over `JdkTransport` only. NOT over `BucketGateway`: the engine's `bucket::gateway` signs and applies `BucketPolicy` itself. Must honour `max_body` (read at most n body bytes, never fail on length), follow no 3xx, map `RequestStopped` to `NetworkError.Stopped`, 4 KiB error body. One transport per `openTransport()`. |
| `ConsentPort` | before every request, and when a run, session or list is made | `BucketConsent` lambda in `CloudSession.repository` | W1: adapter |
| `ClockPort` | `now_ms`, back-off waits | `System.currentTimeMillis`, `Thread.sleep` | W1: new `SystemClock`. `sleep_ms` must poll `cancel.isCancelled()` (about every 50 ms): `Cancel` has no waiter across the boundary |
| `RngPort` | every key, salt, code and upload order | `SecureRandom` | **Not on the device path** (after the review): `EngineRepository` draws keys, codes and the upload order from the system in Rust (`OsRng`, getrandom), so no key byte is made in a Kotlin array. The trait and its callback table are still exported and registered at load, unused (they can go with the size work) |
| `LogPort` | ids, counts, kinds only | `CoreLog` (`AppLog` in the app) | W1: adapter |
| `StorePort` (two: keep and cache) | secrets, journal, state, saved list, restore queue, share files; thumbnails, originals, saved copies | `Host.keep`, `Host.cache` (`java.io.File`) + `RepoFiles` names | W1: `FolderStore(dir)`: `replace` atomic and durable (temp, fsync, rename), `append` for the journal, `list(prefix)` with size and time, `locate` = canonical absolute path (the restore queue's lock is keyed on it) |
| `SecretWrapPort` | the secrets file, the share site | `SecretWrap` (`KeystoreDeviceKey` in the app) | W1: adapter; `GeneralSecurityException` = a typed `HostException` |
| `PlacesPort` | the destination, read at each call | `() -> Destination?` (`CloudStores.config`) | W1: adapter |
| `LinkSourcePort` | the network now | `() -> Link` (`DeviceLink.now`) | W1: adapter |
| `LedgerPort` | records, skips, last run, the run's finish (as bytes) | `BackupLedger` (`SqliteBackupLedger`) | W1: adapter; the finish crosses as the bytes of Kotlin's `BackupOutcome.encode`, decoded with `BackupOutcome.decode` |
| `SourceReaderPort` | a file by range, its stat | `SourceReader` (`MediaStoreReader`, stream based) | W4: adapter that keeps one open stream per source and position (the engine reads forward); a backward read reopens. Up to 4 sources at once |
| `ThumbnailMakerPort` | one JPEG per file | `ThumbnailMaker` (`AndroidThumbnails`) | W4: adapter |
| `BackupControlPort`, `RunNotesPort` | the worker's stop, hold, pacer, progress; the run's log notes (`file_ended` by media id) | `BackupControl`, `BackupRunNotes` (`BackupRunLog.notes`) | W4: adapters |
| `PrivateFolderPort` | the library's blur, asked per row | `LibraryHost.privateFolder` | W2: adapter |
| `PhoneSidePort` | the phone's library, hashes, the restore's pending file (flattened to `open_pending`, `read_at`, `write_at`, `cut`, `sync`, `close_pending`) | `PhoneSide` + `PendingFile` (`AndroidRestorePhone`) | W2 (read half) and W3 (writing half): adapter that keeps the open `PendingFile` per address |
| `ShareDoorsPort` | the share service's socket, one per operation | `ShareDoors` (`ShareStores.doors`: `SharePolicy` + `ShareGateway` + `JdkTransport`) | W2: returns a raw `TransportPort`; the engine's `share::gateway` adds consent, the claim and the policy |
| `Door`, `BucketDoors`, `ShareDoor` | (engine side) | `BucketGateway`, `ShareGateway` | not implemented by a host |

## 3. Threads and re-entrancy (RUST_CORE.md section 5, and the ffi port rules)

- Every facade call blocks. Call it from `Dispatchers.IO` or a worker thread, never the main thread. A coroutine's cancellation
  calls the call's `Cancel.cancel()` (`invokeOnCancellation`). Interrupting the thread does nothing to Rust itself; a back-off wait
  in the host's clock on that thread then ends as a stop, and so does every later wait while the thread keeps its flag.
- Port methods are called on the engine's threads: the run's thread, up to 4 upload workers (`thread::scope`), a visit's index
  thread, the caller's thread for a restore. Every Kotlin port must be thread safe. JNA attaches each Rust thread to the JVM on its
  first callback. On ART (emulator, R8 build, 30 Dec) a `cannotStart`, which makes three callbacks (the destination, the secrets
  read, the unseal) and opens the secrets, takes 100 to 400 us: under 130 us a callback, crypto included.
- A port method never calls back into the facade (no `Repository`, visit or job call from inside a callback).
- A port method without a `Result` must never throw. They are: `TransportPort.cancelAll`, `TransportsPort.openTransport`,
  `ShareDoorsPort.openDoor`, `PlacesPort.destination`, `ConsentPort.allows`, `ClockPort.nowMs`/`sleepMs`, `LogPort.d/i/w`,
  `StorePort.freeBytes`/`locate`, `SourceReaderPort.stat`, `ThumbnailMakerPort.thumbnail`, every `LedgerPort` method but `record`, `markRemoved`, `recordRemoved` and `unremove`,
  every `PhoneSidePort` method, `LinkSourcePort.link`, every `BackupControlPort` and `RunNotesPort` method, and
  `PrivateFolderPort.isPrivate`. A throw there becomes UniFFI's `InternalException` for the whole facade call (the library is built
  with `panic = "unwind"`), and **its message is the throw's whole `stackTraceToString()`**: the generated callback code
  (`uniffiTraitInterfaceCall`) sends it across as the panic's text, which Rust's default panic hook also writes to stderr. So each adapter either
  answers its safe value (consent `false`, no destination, `OFFLINE`, a lost log line, `0` free bytes, no path, a ledger with room,
  a dropped ledger write) or throws `PortFailed`: a fixed text, no stack, no cause (`PortGuard.kt`). The run's own ports, written
  by the app, go through `EngineHost.reader/thumbnails/control/notes`, which guard each such method the same way. `PhoneSidePort`,
  `PrivateFolderPort` and `ShareDoorsPort` have no Kotlin adapter yet (no exported call takes them): theirs must use `guarded` too.
  `EngineRoundtripTest` checks it through the real library: a ledger read and a file `stat` that throw with a path and a key in
  their text end `backUp` with an `InternalException` whose message has neither, nor the exception's class.
- One exception, on purpose: the ledger's reads (`records`, `skipped`, `removed`, `lastRun`, `lastFinish`) fail rather than read empty, so
  the call ends instead of reading an empty ledger (with duplicates not skipped, that would upload everything again). It relies on
  the unwind path: on the host library, a ledger read that throws ends `backUp` with `InternalException`, the run flag is free after
  it and the next run goes (`EngineRoundtripTest`). A panic while a `Mutex` is held poisons it (the run flag, the queue-lock map),
  and whether the engine recovers from that is UNVERIFIED for a held lock; the Android `.so` is covered by the emulator check
  (section 7). The better fix is a `Result` on those reads in `ports.rs`.
- Declared errors cross typed (`HostException.Full/Gone/Failed/NoLocationAccess`, `NetworkException.*`). Any other throw in a
  `Result` method becomes `Failed` or `Unreachable` and its text is dropped (the `From<UnexpectedUniFFICallbackError>` impls ignore
  it); the transport turns a body too large to hold into `BadAnswer`, never a retried `Unreachable`. The typed errors carry no key,
  name or path; the adapters' `Failed` texts are fixed or a class's simple name.
- `Cancel` is an engine object the host keeps and presses from any thread; it ends the doors it watches at once.

## 4. The facade swap: same Kotlin classes, Rust bodies

`Repository`, `BucketSetup`, `LibraryVisit`, `RestoreJob`, `ShareLinks` and the `CloudLibraryApi.kt` interfaces stay the public
Kotlin API (docs/PACKAGE_API.md). Their bodies delegate to the exported Rust objects through `:cloudcore-rust` (taken with
`implementation`, so the generated classes never reach a host). The app's own classes (`SqliteBackupLedger`, `MediaStoreReader`,
`AndroidThumbnails`, `AndroidRestorePhone`, `KeystoreDeviceKey`) keep implementing the Kotlin interfaces; the adapters of section 2
live in the package.

Where "unchanged" cannot fully hold (each is an owner question, section 10):

| Kotlin API | Rust engine | Proposed |
|---|---|---|
| `Host.doors: BucketDoors` gives a signing Kotlin door | needs raw `Transports` (it signs itself) | add `Host.transports: () -> BucketTransport` (additive, default null); `CloudSession` passes `{ JdkTransport() }`; `doors` stays for the Kotlin path until it goes |
| `Repository.backupTarget()` returns a `KeyedTarget` the app's `BackupEngine` drives file by file | `back_up` runs the whole run (uploads, journal, finish) | add `Repository.backUp(parts, options, control, sources, ledger, reader): BackupResult?` (null: a run is going); `BackupWorker`'s cloud branch calls it. `backupTarget` and `BackupEngine` stay for the drive path and the oracle |
| `BackupParts.isPrivate: (BackupSource) -> Boolean` | `private_folders: Vec<String>` | an ffi change: a per-file port like `PrivateFolderPort`, which keeps `BackupParts` as it is (only this branch is additive), or the app passes the list, which changes `BackupParts` (a list in place of the per-file rule, and a mark made during a run counts from the next one) |
| `LibraryHost.savedCap: () -> Long` read at every write; `phone: () -> PhoneSide` lazy; `uriOf` | `saved_cap: u64` fixed per session; `phone` given at once; the phone's address through `SessionPhone::uri_of` | lazy `PhoneSidePort` wrapper (no change); `savedCap` read once per session is **a change of meaning**, not of shape: today a new cap applies at the next write, then from the next session (an ffi change to a read per write keeps today's meaning); how Rust gets `uriOf` is UNVERIFIED |
| `ShareDoors` gives a Kotlin `ShareDoor` | `ShareDoorsPort.openDoor(host)` gives a raw transport | same as `doors`: a transport-giving variant |
| `RestoreQueue.state: StateFlow` | `RestoreJob` state read from a `Mutex` | Kotlin polls or the ffi adds a listener port (W3) |
| `BucketSetup(Host(..., consent))`, the form's consent (`CloudSession.setup(context, consent)`) | the engine's setup asked the repository's `Host.consent` | **Decided and done (W1):** the setup's consent is its own argument, `EngineHost.setup(repository, consent)` (ffi `EngineRepository.setup(consent)`). Its doors and every request ask only that consent, never the saved `config().consents`, so a setup reaches no host the user has not typed in the form, even one consented before (`EngineRoundtripTest`) |

`EngineWiringGuardTest` (app) pins the wiring: only its reviewed files name `EngineHost`, `EngineRepository` or `EngineSetup` (none
yet), each `EngineHost.repository` is built over `{ JdkTransport() }` and over a `Host(...)` whose consent is
`BucketConsent { host, bucket -> config().consents(host, bucket) }`. W2 adds `CloudStores.kt` to its list.

## 5. The run flag and the restore queue lock

Both live only in Rust once the engine runs (`restore::engine::process_running()`, and one lock per queue file keyed on
`Store::locate`). Kotlin has its own (`BackupRunning.global`, `RestoreQueueFile`'s per-path lock). The bridge, all in W3+W4:

- `BackupRunning.global` becomes a thin Kotlin face over the Rust flag: `tryEnter()` = ffi `EngineRepository.try_enter_run()` (a method,
  W1) keeping the `RunGuard` in a field, `exit()` = `leave()`, `awaitIdle(ms)` = `run_idle(ms)`. Its callers (`BackupWorker`,
  `AlbumHub`'s move, `FreeUp.backupRunning`, the Kotlin `RestoreJob` until W3) then share one flag with the engine. Free up
  space's own jobs keep their `FreeUpRunning`. Tests that pass their own `BackupRunning()` stay Kotlin-only.
- `BackupWorker.doWork` takes `tryEnter()` before it chooses drive or cloud. Under Rust that is a silent no-op backup (a held guard
  makes `back_up` answer `None`). The worker must choose first: cloud calls `backUp` with no guard, drive takes `tryEnter()`.
- The queue file: after W3 every reader and writer of `cloud-restore.json` is the Rust job (`PhoneRestoreQueue`, `RestoreWorker`,
  `CloudStores.forgetNow`/`forgetLocal`, `clearNow`). A source guard (like `NetworkOnlyInNetTest`) pins that no app main file
  names `RestoreQueueFile` or the Kotlin `RestoreJob`.
- W2's visit writes `cloud-library/` (segments, `list.json`, `stamp`) in Kotlin's names and bytes while a Kotlin restore (until W3)
  reads the same folder through `SegmentCache`. Rust writes through `Store::replace`, whole and atomic by the port's contract (so W1's
  `FolderStore` must rename); Kotlin's `SegmentCache` write is UNVERIFIED. With both atomic the last writer wins with a whole file. W2 ships alone only if a test runs a Kotlin restore read during a Rust visit write; else W2
  ships with W3+W4.

## 6. Order of work

| Stage | What | Ships | Hours (agent, estimate) |
|---|---|---|---|
| W0 | merge, bindings, build inputs, this page, gates | nothing changes | done |
| W1 | (a) ffi: export `Repository` (`new` over a host record of ports, `cannot_start`, `stamp`, `destination`, `setup` and the `BucketSetup` steps, `back_up`), `try_enter_run`; (b) Kotlin ports of section 2 marked W1, each with a unit test and one planted bug; (c) a JVM test through the real JNA library: Rust sets up and backs up to `FakeS3Server`, and today's Kotlin package lists and restores what Rust wrote (the "Kotlin read of a Rust-written bucket" RUST_CORE.md lists as untested). **Done 30 Dec:** (a) `EngineRepository` (`cannot_start`, `stamp`, `setup`, `back_up`, `try_enter_run`), `EngineSetup`, `EngineSetupAttempt` (`probe`, `new_keys`, `create`, `keep`, `cancel`), `EngineSetupKeys`; (b) every port marked W1 in section 2 (`backup/cloud/engine/`), 11 planted bugs caught; (c) `EngineRoundtripTest` (Kotlin reads the marker, key object, stamp and index entry, the JCA reader the original; the Kotlin `Repository` opens the keys file Rust kept, with the same stamp; the engine hands the transport only the header names the Kotlin gateway hands `JdkTransport` today, so none is one the JDK drops; 9 planted bugs caught). **Then, after the review of 4abcd8b0 (30 Dec):** every bucket call capped; randomness drawn in Rust (no `RngPort` on the device path); no throw's text crosses (`PortFailed`); an interrupt is a stop; stale store temp files cleared; the setup's consent its own argument and the wiring pinned (`EngineWiringGuardTest`); the setup's existing-backup steps (`open` with the typed code, `write_marker`, `held_before`); Kotlin's restore of a Rust-written run (its list read, the bytes on the phone); the engine over the app's real `JdkTransport` with every signature checked; first use and callback cost on ART, debug and R8 builds (section 7); the size ideas measured (section 9). Kotlin's library list (a `LibraryIndex` visit) names the Rust-written file with its folder, type, size and hash. **Left for W2:** the library visit on Rust (its list, thumbnails and originals) | nothing | 12 to 16 (builder time spent: W0 about 45 min, W1's first part about 35 min, the review batch about 1 h 45 min (18:25 to 20:10, emulator and full gates included); about 3 h in all. The estimates were made before and assume emulator gates and review: likely high for builder time) |
| W2 | ffi: `LibraryVisit` (state, packed rows, details, thumbnails, photo, video as a `ChunkSource`, share `make`), `reader`, saved copies; `ShareLinks`. Kotlin: `LibraryVisit`, `ShareLinks` bodies on Rust; `PrivateFolderPort`, `ShareDoorsPort`, read half of `PhoneSidePort` | alone, after the section 5 shared-folder test | 10 to 14 |
| W3 | ffi: `RestoreJob` (open, begin_in, run, continue_now, queue operations, state), `forget_local`. Kotlin: `RestoreJob` body, `PhoneRestoreQueue`, `RestoreWorker`; writing half of `PhoneSidePort` | **not alone** | 10 to 14 |
| W4 | Kotlin: `Repository.backUp`, `BackupWorker` cloud branch, `BackupRunning.global` on the Rust flag, `SourceReaderPort`, `ThumbnailMakerPort`, control and notes | **with W3, one release** | 12 to 16 |
| W3+W4 gates | full suite, emulator harness on the Android `.so`, owner's real-bucket pass, rollback APK | | 4 to 6 |

About 50 to 65 agent-hours after W0. W1 can start at once; W2 and W3 can be built in parallel after W1(a); W4 after W1.

## 7. The Kotlin tests against the Rust engine

About 22,000 lines of Kotlin tests sit in `cloudcore` (8,683) and `cloudcore-jdk` (13,522), plus `testFixtures` (1,226:
`FakeS3Server`, `CloudRig`). Three groups (by inspection of what each class constructs; UNVERIFIED per test):

1. **Facade tests run on Rust unchanged** once the facade delegates: `RepositoryTest`, `RepositoryLibraryTest`,
   `RepositoryReaderTest`, `RepositoryForgetTest`, `RepositoryStampTest`, `BucketSetupTest`, `CloudSetupTest`, `LibraryVisitTest`,
   `RestoreJobRunTest`, `RestoreThenBackupTest`, `ShareLinksTest`, and the `CloudRig` + `FakeS3Server` runs in
   `BucketBackupEngineTest`, `ParallelUploadsTest`, `DuplicatesTest`, `CloudResilienceTest`. During W1 to W4 they run on both
   engines (one base class with `engine = KOTLIN | RUST`), so a difference is a red test on one side. `CloudRig` gets transports to
   `FakeS3Server`: the engine refuses `http`, IP hosts and ports, so the test transport sends the engine's `https://<test name>/...`
   request as plain HTTP/1.1 to `127.0.0.1:<port>` with the signed name as `Host` (a raw socket: `HttpURLConnection` refuses to
   set `Host`). `EngineRoundtripTest`'s `Loopback` does this; every request passes the server's SigV4 and skew checks.
2. **Internal-class tests stay on Kotlin** (`S3ClientTest`, `KeyedUploadsTest`, `BackupEngineTest`, `IndexMergeTest`,
   `SegmentCacheTest`, `LibraryIndexTest`, `CloudChunksTest`, `ThumbStoreTest`, `CloudOriginalsTest`, `RestoreEngineTest`,
   `RestoreQueueTest`, `ShareCreatorTest`, ...): they test the Kotlin code, which becomes the oracle; their Rust twins are in
   `rust/engine/tests` (RUST_CORE.md section 7). They move with that code to `:cloudcore-oracle` at sign-off (D10).
3. **Known differences** (RUST_CORE.md, "Differences from Kotlin that remain" and the "Not ported" lists): each facade test that
   meets one gets a written reason, never a silent change.

The app's suite (about 5,700 tests, 17 files with `FakeS3Server` or `CloudSession`) runs as it is; the process's one run flag is per
JVM and each module's test classes run one at a time (no `maxParallelForks` in the build). Gates per stage: `cargo test --workspace`,
`rust/check-no-net.sh`, `rust/checks/bindings.sh`, `rust/checks/toolchain.sh` (Swift and Kotlin drivers, iOS, wasm), the four Kotlin suites with counts not below the baseline,
`tools/vectors/check.sh`, `tools/split/final-audit.sh`, `tools/play/verify-release.sh`.

**Emulator** (arm64 AVD `stax_test`, `tmp/emu-lock.sh`): the Mac never runs the Android `.so`. Per stage: the debug harness
activities (`CloudIntegHarnessActivity`, `CloudLibraryHarnessActivity`, `RestoreHarnessActivity`) on a fake bucket through the
Rust path; first-use time on ART; one throwing callback ends its call with an error and no crash.

`EngineHarnessActivity` (debug, `adb shell am start -n com.markfoundry.gallery/.EngineHarnessActivity`, tag `EngineHarness`) runs
`HarnessKit.engineProbes` over `EngineHarnessKit` (cloudcore test fixtures; the same probes run on the host library in `EngineHarnessKitTest`): in a fresh process
the library's first use (load, the 116 checksums, the 18 callback tables, all registered at load), a setup and a backup of one file
to a bucket in memory through the package's real ports and guards, the callback cost, and a ledger read that throws with a path in
its text. **Done 30 Dec on `stax_test`** (Android 15, API 35, arm64 image), twice: the debug build, and the same build through R8 with the
release rules and `isDebuggable = false` (a local change to the build file, not committed; dex 10.7 MB as the release's). Both:
setup `New`/`Done`, backup `Complete` with 1 copied and 5 objects (22 requests), the throw ends `backUp` with `InternalException`
whose message has neither the path nor the class, the run flag is free and the next run copies its file (the Android `.so` built
with `panic = "unwind"` unwinds through JNA). No `UnsatisfiedLinkError`, `NoClassDefFoundError`, `NoSuchMethodError` or
registration error in logcat. First use: R8 build 11.8 to 31.5 ms over 8 fresh processes (in the last 4, `/proc/self/maps` showed
the library not mapped before the call, so nothing on the app's start loads it first), debuggable build 137 to 412 ms; the first
after an install is the slowest. Not measured on ART: main's first use, for a before and after; the cost added to today's path is
at most that whole first use, about 30 ms on the R8 build.

**Real bucket** (owner only, after W3+W4, plan 4.4): a new folder first, read back by an independent reader (`tools/recovery`,
`tools/b2-check`); then the real library: restore an old photo, back up new ones, restore one, share one. Free up space only after.

## 8. Rollback

- Android refuses a lower versionCode, and an uninstall loses the keys and the ledger. The rollback APK is the previous release's
  code built with a versionCode above the Rust build's (`appVersionCode` in `gradle.properties`), made with each Rust release.
- That APK only helps if the Kotlin code reads what Rust wrote: the bucket (format v1, vectors), and the keep folder (journal,
  `CloudState`, `cloud-restore.json`, the share list, the saved list). RUST_CORE.md says the Kotlin read of Rust-written files is
  not tested and Android's JSON spelling is unconfirmed against a phone. **Gate before W3+W4 ship:** a JVM test where Kotlin opens
  a keep folder and a bucket Rust wrote (W1 does the bucket half).
- In the tree: revert the stage's merge. The Kotlin engine stays in the tree (oracle) until the owner retires it.

## 9. Size and first use (measured 30 Dec, release profile, opt-level 3, panic unwind, LTO, stripped)

| | main 9ba97219 | W0: engine linked, unreachable | delta | W1: the facade of section 6 exported |
|---|---|---|---|---|
| `libgcb_ffi.so`, arm64-v8a (the only shipped ABI) | 643,704 | 944,672 | +300,968 (+47 %) | 1,608,744 (+965,040 over main) |
| `libgcb_ffi.dylib`, macOS arm64 (tests only) | 629,888 | 872,288 | +242,400 | 1,553,536 |
| exported symbols (dylib) | 198 | 529 | +331 | 588 |
| `gcb_ffi.kt` lines / UniFFI checksums checked at load | 3,950 / 42 | 16,298 / 116 | | 18,134; 18,410 with the review fixes (131 checksums in the `.so`) |
| first use on the Mac JVM (`uniffiEnsureInitialized`, median of 6 warm runs) | 334 ms | 366 ms | +32 ms | 379 ms (main 320 ms the same hour: +59 ms) |
| release APK (debug key; `tools/play/verify-release.sh`) | 40,103,474 | 40,726,066 | +622,592 | 41,430,578 (+1,327,104 over main) |
| `classes.dex` (R8 keeps `ffi.**` whole) | 10,145,768 | 10,470,456 | +324,688 | 10,505,856 |

At 828dc07d (W1 with the review fixes and the setup's existing-backup steps; `verify-release.sh`): `libgcb_ffi.so` 1,621,528
(+977,824 over main), release APK 41,446,962 (+1,343,488), `classes.dex` 10,514,152, aab 28 MB, arm64 download 19 MB.

The growth is UniFFI's scaffolding for 18 foreign traits and their records plus the engine code those reach; most of the engine is
not reachable yet. **The W0 numbers are lower bounds**: LTO drops the engine code nothing reaches. The W1 column has the engine
reachable through the first part of the facade: the library is 2.5 times main's, and W2 to W4 add the rest of the facade. The cost
lands on today's path too: stage 1a's first format call loads this library and checks every UniFFI checksum. First use on ART
(emulator, R8 build): 11.8 to 31.5 ms in all (section 7), so at most that much is added to today's path; main's on ART was not measured. Load stays lazy: at the first `Repository` use off the main thread, never at app start.

**The review's three size ideas, measured 30 Dec** (arm64 `.so`, shipped profile, each built from a copy of `rust/` in its own
target folder; not decided, nothing of it is in the branch):

| Variant | `libgcb_ffi.so` | vs W1 | exports | checksums |
|---|---|---|---|---|
| W1 as it is (with the review fixes) | 1,609,960 | | 588 | 131 |
| (1) callback interfaces for the 17 ports never handed from Rust to Kotlin (all but `TransportPort`, which `openTransport` and `openDoor` return): `uniffi::export(callback_interface)`, `Box<dyn ...>`; the 69 `*port_*` method exports (81,540 bytes of their own) and their scaffolding go | 1,466,720 | -143,240 | 487 | 131 |
| (2) `[profile.release.package.gcb-engine] opt-level = "s"` (under fat LTO; the same set through the environment does nothing) | 1,599,192 | -10,768 | 588 | 131 |
| (2) the same at `"z"` | 1,545,840 | -64,120 | 588 | 131 |
| (1) + (2) at `"z"` | 1,402,616 | -207,344 | 487 | 131 |
| everything at `"z"` (for scale: the crypto too, against D3's speed table) | 1,465,328 | -144,632 | 588 | 131 |
| (3) a feature off, or the first of two libraries: the format layer alone | 643,832 | main's path as main (643,704) | 198 | 42 |
| (3) the second library: the engine, its ports and the facade with its own copy of `gcb-core`, std and UniFFI | 1,467,552 | the two together 2,111,384 (+501,424) | 445 | 89 |

(1) built at the first try (the Rust side only: its bindings were not generated and no Kotlin was compiled against them) and should
change no Kotlin implementer, as a callback interface is a Kotlin interface too; it changes e1's
`engine_ports.rs`, its tests (`Box` for `Arc`) and the bindings, and closes the door to a Rust-implemented port handed to Kotlin
(nothing does that). (2) costs the engine's own code some speed (its crypto is in `gcb-core` and RustCrypto, which stay at 3), not
measured. (3) is the only one that keeps today's format path at main's size and checksums; a feature alone breaks it, since the
bindings' load checks every checksum against the library (a format-only `.so` under bindings with the engine fails at load: read
from the generated loader, not run), so it needs a second bindings file either way. The speed of (2) and the first use of (1) and (3) on ART are UNVERIFIED.

**Proposal, not decided:** while no production path calls the engine, main need not carry it. (a) Keep `feat/rust-wire` off main
until the first stage that ships (W2) (simplest); (b) a Cargo feature `engine` on `gcb-ffi` (optional `gcb-engine`, `engine_ports` behind it) with
the shipped `.so` and its bindings built without it and a second bindings file for the tests; costs a second bindings check and a
flag in `build-libs.sh`; (c) accept it now: about +1 MB of library at W1, plus the dex.

## 10. Open questions for the owner

1. The four API additions of section 4 (`Host.transports`, `Repository.backUp`, the backup's private-folder rule, the transport
   form of `ShareDoors`) and `savedCap`: accept, or ask for ffi changes that keep the Kotlin API. Of these, only the private-folder
   rule's port branch is additive; "the app passes the list" changes `BackupParts`, and `savedCap` read once per session changes
   what a new cap means (from the next session, not the next write).
2. Size: option (a), (b) or (c) of section 9, and any of the three measured ideas (callback interfaces -143 KB, the engine at
   `opt-level = "z"` -64 KB, a second library for the engine: today's path at main's size, +501 KB in all).
3. W2 alone, or with W3+W4 (section 5).
4. The Kotlin engine after sign-off: into `:cloudcore-oracle`, or deleted (D10).
5. UniFFI's licence: the regenerated `gcb_ffi.kt` is still unmodified UniFFI 0.33.0 output, and the shipped tree adds no crate but
   our `gcb-engine` (`uniffi` and `uniffi_core` 0.33.0 as before, already in `NOTICE` with `licenses/MPL-2.0-UniFFI.txt`). What
   grows is the template-made code in the shipped dex: 18,410 lines of it, kept whole by `-keep ffi.**` (it was 3,950). Whether
   MPL-2.0 section 3.2 (the Source Code Form made available) reaches this generated file, and whether `NOTICE`'s link to the
   uniffi-rs templates meets it while the app's repository is private, is UNVERIFIED and part of the owner's call on the MPL text.
6. The ledger's reads: a `Result` in the engine's `Ledger` port (section 3), or keep the throw (now a fixed-text `PortFailed`).
7. Who owns `engine_ports.rs` from now on: `feat/rust-e1` or this branch (it carries the `open` renames and the review fixes).
8. The setup's consent (decided here, section 4: the form's, its own argument): confirm.
9. `EngineHarnessActivity` and `EngineHarnessKit` (debug only): keep them for the W2 to W4 emulator gates, or drop them at sign-off.

## 11. Kotlin changes since 9ba97219 that the Rust engine must mirror before any wiring

**SAFETY: a format 2 cloud must never be read or written by an engine that does not know format 2.** Deleted items would reappear
in the library and a restore, or be uploaded again. Main's Kotlin engine writes format 2 since R29 (a bucket that holds a deletion
says `gcb` 2 and its index has `del` lines). At main (25a36044) the Rust engine reads and writes format 1 only. On the stage
branches it knows format 2 as far as the Status column says, and no further: it reads a format 2 bucket (rows 1 to 3, with an
engine test over `vectors/lines2`) and a backup run settles its ledger against the deletions and stores no entry of a deleted id
(rows 4 to 6). It writes no tombstone, erases nothing and has no purge (rows 9 and 10). **Every wiring stage (W2, W3, W4) is
blocked until rows 1 to 8 are mirrored and merged, open items included (each row's Status names its own).** W1's JVM tests may go
on: they use `FakeS3Server` and buckets the engine made itself.

Built from `git log 9ba97219..main` over the package's Kotlin, `app/src/main`, `docs` and `sealed-bucket/spec` (449 commits), reading
the diffs of the package's main code. Streams are RUST_CORE.md's S1 to S5; "ffi" is `engine_ports.rs`, the bindings and the Kotlin
adapters of section 2. "Checked" = the Kotlin side was read in code on 1 Jan at cd8c54c4; UNVERIFIED = taken from a commit subject
or a doc and not read. A row is mirrored only where its Status says so, and only on the branch it names until that branch is
merged: at main no row is. Hours are agent estimates, tests and one planted bug each included.

| # | Delta | Kotlin files | What the Rust engine must do | Stream | Test or vector to add | Status | Hours |
|---|---|---|---|---|---|---|---|
| 1 | Marker accepted at 1 or 2 (`CloudFormat.MARKER_MAX = 2`, `Marker.accepted`, `isNewer` above 2) | `CloudFormat.kt`, `CloudEntry.kt` (`CloudRepo`), `CloudSetup.kt`, `BucketSetup.kt` | open, probe and setup read the marker with `gcb_core::repo::read_marker`; 2 is ours, above 2 is refused and never written over | S2 | `vectors/lines2/markers.json`, `repo-format2.json` in an engine test | Mirrored 1 Jan (`feat/rust-st1-read`). `entry::repo::{is_newer, marker_version}` are `gcb_core::repo`'s; `Repo::accepted`, `is_for` at 1 or 2; the library reader's own copy of the parser is gone (`marker_is_newer` calls the core). Tests: `st1_lines2.rs` (26 marker cases, also through `entry::repo` and the library reader), `st1_format2.rs` (a 2 is ours to probe, open, create, `write_marker`, a run and a visit; a 3 is refused by all and not written over). Planted: `accepted` at 1 only, caught by 4 tests; the library reader refusing a 2, caught by 3 | 2 to 3 (took about 3) |
| 2 | A repair never lowers the marker (`repairVersion(marker, raises, saved)`, `repoJson(code, version, raisedMs)` with `r`) and the device keeps the highest version it saw (`CloudState.format`, `sawFormat`, `reopen`) | `CloudEntry.kt`, `CloudState.kt` | use `gcb_core::repo::repair_version`; the state file gains `format` in Kotlin's spelling (a rollback build reads it); `reopen` for a holder that outlives other work | S2 | `markers.json`; Kotlin reads a Rust-written state and the reverse | Mirrored 1 Jan, but for the raise time. `repo::repair_version(marker, raises, saved)` over `gcb_core::repo::repair_version`, `repo_json_of(code, version, r)`; the run (`verify_once`) and the setup (`write_marker`) read the index first, look at the marker again and leave one that changed; `CloudState` has `format` in Kotlin's place in the file, `saw_format`, `reopen`. Tests: 7 repairs of `markers.json` through the engine, `st1_format2.rs` (run and setup repairs, a list that cannot be read writes nothing), `state.rs` (the file with `format` read and written back byte for byte). Planted: the run forgetting the saved format, the setup writing 1, the state going down: each caught. **Not done:** a repaired 2 is written without `r` (Kotlin writes `s3.clock.nowMs()`, and no `r` only when the bucket gave no time). **Port ask (row 11):** the bucket's own clock in `bucket::client` (the `Date` of the latest answer plus an elapsed clock from `ClockPort`); then pass it to `repo_json_of` in `target.rs` `write_marker` and `cloud_setup.rs` `put_marker`. The marker changing during the index read has no test (MemBucket cannot change an object inside a request). Kotlin reading a Rust-written state file is not run here (needs gradle) | 3 to 4 (took about 4) |
| 3 | The format 2 view of the index: `del` lines, `Tombstone`, `Deleted`, the winning line per id, late lines (`IndexView`); an id deleted is no row, copy or holder | `IndexView.kt`, `CloudIndex.kt`, `IndexMerge.kt`, `library/LibraryIndex.kt`, `library/PackedRows.kt` | the writer's index and the library's reader both go through one view over `parse_segment2`; a deleted id is hidden everywhere | S3, S4 | `vectors/lines2/lines.json`, `merge.json` (this is the vector test the SAFETY line asks for) | Mirrored 1 Jan (read side). `index_view.rs` is `IndexView`, `IdView`, `Deleted`, `Segment2` over `parse_segment2`; `journal::read_index` (the writer's `CloudIndex.read`) gives `entries` of live ids only plus `deleted`, `newer`, `damaged_tombstones`, `raises_marker`, `bytes`; `library::merge` (`IndexMerge`) folds with `parse_segment2`, finds the winning tombstone against G and folds again without the deleted ids (`Built.deleted`, `IndexStats.newer/damaged_tombstones`, `LibraryHealth.damaged_deletes`, `LibraryIndex::deleted`); the weekly check names deleted ids (never adopted, never lost). Per-line rules now Checked against `IndexView.kt`, `IndexMerge.kt`, `CloudIndex.read` and the vectors. Also the read half of row 5: `KeyedTarget::deletions` and, at this stage, the engine leaving out of the run a file whose own id is deleted (a list that cannot be fetched ends the run). That alone did not keep every deleted file from being sent again: a file recorded as held by a deleted object was sent under its own id once the weekly check found that object gone, a deletion made while the run went on was not seen before the run stored its segment, and the ledger was not settled. Row 5 closes the three. Tests: `st1_lines2.rs` (81 lines, 50 merges through the view and through the library merge, `repo-format2.json` through the writer's index: 4 bad lines; `writes`, `putback`, `purge` are only loaded, their rules are rows 9 and 10), `st1_format2.rs`. Planted: a tie to the tombstone, the library keeping deleted rows, the check adopting a deleted object, the run not leaving the file out: each caught. Not done: `IndexMerge`'s same-bytes rule for copies and `extra`/`UNLISTED` (row 19), the saved thumbnails and copies of a due id (row 13) | 8 to 10 (took about 6) |
| 4 | Tombstones wait in the sealed journal and only the removal's own flush stores them; a journal that could not be read is never taken for empty, and counts as loaded only once read to its end | `CloudIndex.kt`, `BucketBackupTarget.kt` (530ef81c, 1275bf86, ed326a2a) | same journal rules in `backup` (the journal file is read by a rollback build too) | S3 | twins of the Kotlin journal tests; `vectors/lines2/writes.json` | **Mirrored 1 Jan** (`feat/rust-st2-run`), the run's half; Kotlin read in code (`CloudIndex.kt` `load`, `recordAt`, `rewrite`, `flush`, `reopen`, `drop`, `newTombstones`). `journal.rs`: a record is an entry or a tombstone (`tombstone_of_line` is `Tombstone.fromJson`, through `parse_segment2`), `graves()`, `reopen()`; a backup's `flush` stores entries only and every rewrite (a flush, a drop) keeps the tombstones, in Kotlin's order (entries, then tombstones); a journal the store cannot read fails every question (`pending_count`, `add`, `flush`, `seed`, `drop_ids`, `graves`, `listed`) and is loaded only once read to its end. Tests in `tests/st2_run.rs`: a tombstone put into the journal as Kotlin's `bury` seals it survives a run, a drop and a flush and is in no segment (twin of `RemovalsTest.aBackupNeverStoresATombstoneThatWaitsInTheJournal`), the unread journal (twins of `CloudIndexTest` and `BucketListedTest`), one whole `del` line only. Planted: a rewrite without the tombstones, an unread journal taken for empty: each caught. **Not done, on purpose:** `bury` and `flushRemoval` (the removal writer's, row 9: this engine still writes no tombstone), so `writes.json`'s rules are not run here | 5 to 7 (took about 2) |
| 5 | A run reads what was deleted before it sends a file, and settles the ledger: `KeyedTarget.deletions(asked)`, `Deletions`, `backUpAgain`, `deletedMeanwhile`, `listed`; a list that cannot be fetched ends the run with nothing uploaded (`TargetUnavailable`) | `BackupTarget.kt`, `BackupEngine.kt` (`settleDeletions`), `BucketBackupTarget.kt` | `back_up` does the same before the first upload and after `finish_run`; "Back up again" sends a new copy with an entry later than the deletion | S3 | twin of the Kotlin `settleDeletions` cases; `writes.json` | **Mirrored 1 Jan** (`feat/rust-st2-run`). `engine.rs` `settle_deletions` (Kotlin's three steps: a copied row whose place is deleted moves with every row that names that place, `mark_removed`; a removed row whose item is live again with a later entry comes back, `unremove`; a file about to be sent whose own id is deleted gets a removed row, `record_removed`; a row marked `again` goes to `back_up_again`), the records read and the plan made again after it, `Control::list_read` called with the bytes fetched, `deleted_meanwhile` written to the ledger after `finish_run`. `target.rs`: `flush_live` (Kotlin `flushLive`, one step under the journal's lock: the segments listed since the run's read are looked at before each segment it stores, entries of ids deleted meanwhile are dropped), `seen_segments`, `deleted_meanwhile`, `back_up_again`, `entry_time`, the thumbnail of a copy sent again, `listed()`. `KeyedTarget::deletions` has no default any more. The entry of a copy sent again is dated by the bucket's own clock (`bucket::clock`, merged from `feat/rust-st2-clock` at 599b4d69), later than its tombstone; with no time from the bucket it is not written and the file fails. In `tests/st2_run.rs`: ten twins of `DeletedIdsTest`'s run cases, `BucketListedTest`'s three and a refused bucket, the run's half of `RemovalsTest.backUpAgainSendsANewCopyLaterThanTheTombstoneAtOnce` (the removed row marked by hand: the call that marks it is row 9) and the no-time case. Planted, each caught: the rows of a deleted place not moved, a flush without the look (both tests), the late deletions not written to the ledger, a put back taken at a tie, a look that marks what it read before it failed, `list_read` not told, a file with no row not kept as removed, `listed` true over a journal that waits, a copy sent again dated by the phone, found already there, without its thumbnail, not flushed at once, the target not told of it, and a default answer for `deletions`. **Not done:** the list is always read whole from the bucket (Kotlin reads it through the library's saved list when there is one, `ContentSource.deleted`: fewer bytes, the same answer), so `DeletedIdsTest`'s two saved-list cases have no twin; the weekly check's `unnamed == 0` rule for `damaged` and `unlistedAt` (row 19). **Port ask:** the host asks `listed()` after a run (`BackupWorker.kt:454`); the ffi facade exports no such call yet (W4, with `back_up`) | 6 to 8 (took about 4) |
| 6 | Delete from cloud format 2, the marker raised to 2 with a read-back: a run raises a good 1 over a deletion (`raiseOverLines`), the raise time `r` by the bucket's clock | `BucketBackupTarget.kt` (b461fca8) | the same raise and read-back in the run; never lower | S3 | `markers.json`; a fake bucket that loses the raise | **Mirrored 1 Jan** (`feat/rust-st2-run`), rules read in `BucketBackupTarget.kt` (`goodMarker`, `raiseOverLines`, `writeMarker`). `target.rs`: the marker a run read is kept while it is a good 1; after each read of the list in the run (the weekly check, the read for the deletions) it is raised to 2 when the list holds a line of format 2 or this device saw 2 before, only while the marker still reads the same, with the repair's read-back; a raise that cannot be made is logged and the run goes on; tried once a run. Tests in `tests/st2_run.rs`: twins of `MarkerFormat2Test`'s two cases, the read for the deletions alone, the device that saw 2, a bucket that loses the raise, a marker another device wrote meanwhile. The raise carries `r` by the bucket's own clock (C's `put` of the time, merged at 599b4d69; tested here with a phone three days off). Planted: no raise, a raise over a marker that changed, a raise without its time: each caught | 3 to 4 (took about 1) |
| 7 | Quick check ledger fields, ledger schema 3: `BackupRecord.sha256` and `copyTag`, `StoredCopy`, `KeyedTarget.storedAs`; the app adds the columns with `LedgerSql.addUploadColumns` | `domain/BackupPlan.kt`, `BackupTarget.kt`, `BackupEngine.kt`; app `SqliteBackupLedger.kt` (`SCHEMA = 4`, `oldVersion < 3`), `LedgerSql.kt` | `ports.rs` `BackupRecord` has five fields today: add the two optional ones (engine, ffi record, `LedgerPortOf`); hash the plain bytes from the stream that is sealed; keep the bucket's `ETag` as given, and only when it is the MD5 form of the sealed bytes | S3, ffi | an engine test that the row of an own upload has both and a found or duplicate file has neither; `LedgerPortOfTest` | **Mirrored 1 Jan** (`feat/rust-st1-shapes`): `BackupRecord.sha256`/`copy_tag` in `ports.rs`, the ffi record and `LedgerPortOf`; `StoredCopy`, `KeyedTarget::stored_as`, the tag compared as Kotlin's (one write: the MD5; parts: the MD5 of the parts' MD5s and their count). Twins of Kotlin's six cases in `tests/st1_shapes.rs`, the row through the real library in `EngineRoundtripTest`; 2 planted bugs caught | 4 to 5 (spent with rows 8, 14, 15: about 30 min builder time, gates apart) |
| 8 | Ledger schema 4: the `removed` table, `BackupRemoved`, `BackupLedger.removed/markRemoved/recordRemoved/unremove` (no defaults on purpose), `LedgerFacts`, `BackupPlanner.plan(..., removed)`, `BackupPlan.removed`, `BackupResult.removed` | `BackupTarget.kt`, `domain/BackupPlan.kt`, `BackupEngine.kt`; app `SqliteBackupLedger.kt` | `Ledger` port and `LedgerPort` gain the four calls (the read fails rather than reads empty, section 3); the planner leaves a removed file out and counts it; the result carries the count. `BackupOutcome.kt` names no `removed` today: how the finish's bytes carry it is UNVERIFIED | S3, ffi | planner twin; `LedgerPortOfTest`; a throwing `removed` read ends the run | **Mirrored 1 Jan** (`feat/rust-st1-shapes`): `BackupRemoved`, the four `Ledger` calls (the three writes with a typed error, the read fails as `records` does), `plan(..., removed)`, `BackupPlan.removed`, `LedgerFacts`, `BackupResult.removed`; ffi and `LedgerPortOf` the same. Read in Kotlin: `BackupFinishCodec` names no `removed`, so the finish's bytes do not carry it and the engine's do not either (tested). The ledger's settling against the bucket's list (`settleDeletions`, `deletedMeanwhile`) is row 5, not here. 2 planted bugs caught | 5 to 6 (see row 7) |
| 9 | Delete from cloud, the writer: `Repository.removals()` (behind `SealedBucketInternal`), `Removals` (request, cancel, put back; hold of 7, 30 or 90 days, or 0 for erase within a day), `RemovalFiles` (one queue and one set of records per place, every change one locked step), `RemovalRules` (`DAY_MS`, put back margin 1 h), `Repository.waiting()` with `Waiting.leaving/comingBack/begun`, `forgetGone`, Stop using drops the place's queue | `Removals.kt`, `RemovalFiles.kt`, `RemovalRules.kt`, `Repository.kt`, `RepoFiles.kt` | a new part of the engine (none in RUST_CORE.md): the one writer of deletions, its queue and records in Kotlin's names and bytes, the read-only `waiting` | new (S3 owner), ffi | `vectors/lines2/writes.json`, `putback.json`; Kotlin reads a Rust-written queue and the reverse | Checked (classes, hold values, `Waiting`); the 30 day default and the held list are app side, UNVERIFIED | 16 to 22 |
| 10 | The purge: `Purge`, `PurgeBucket`, `BucketPurge`, `ObjectVersion` (the only code that takes anything out of a bucket; versions of a name, the version id "null" kept as listed) | `Purge.kt`, `S3Client.kt` (`versions`, `erase`) | the same one eraser, held to the vector; a source scan that nothing else erases | new (S3 owner), S1 | `vectors/lines2/purge.json` | Checked (classes); rules UNVERIFIED | 8 to 10 |
| 11 | Bucket client: the bucket's own clock (`BucketClock`, `Host.elapsedMs` that counts in sleep), `ListObjectVersions`, the one erase, a copy back, `RangedAnswer.etag`, a listing page that says more and gives no token is unfinished, `u/` read in pages | `S3Client.kt`, `Host.kt`, `CloudFormat.kt` | `bucket::client` gains the calls; `ClockPort` gains an elapsed clock (ffi) | S1, ffi | s1 twins on `MemBucket` (versions, erase, the unfinished page) | **Mirrored 1 Jan** (`feat/rust-st2-clock`), all of it read in `S3Client.kt`, `Host.kt`, `BucketGateway.kt` and `Purge.kt` (`name`, `isId`, `ObjectVersion`). Port: `ports::Clock::elapsed_ms` and the ffi `ClockPort.elapsedMs` (monotonic, counts in sleep, must never throw: section 3's list gains it; `SystemClock(host.elapsedMs)` answers it, guarded); `ManualClock` moves both clocks when time passes and the wall clock alone when set; a file's seconds (`keyed_uploads`) and the age of a session's look (`SessionPhone`) are read from it. `bucket::clock::BucketClock` (`saw`, `now_ms() -> Option`), one per client (`S3Client::bucket_clock`), told the `Date` of every answer, an error's too; `http_date` is Kotlin's `httpDate` (three forms, nothing else; it replaced the RFC 1123 reader for an error's `Date` as Kotlin did). Row 2's open item is closed: a 2 written by a run's repair (`target.rs write_marker`) or a setup (`cloud_setup.rs put_marker`) carries `r` from the bucket clock, none when the bucket gave no time, never the phone's. Client twins: `Listed.modified_ms`, `S3Head.storage_class/archive/modified_ms/standard()`, `RangedAnswer.etag`, `ListPage.unfinished` (`list` still ends at a page with no token, as Kotlin `listAll` does: shared, not fixed on one side), `S3Client::delete` is gone as in Kotlin; `bucket/erase.rs`: `versions` (`None` when not implemented, a listing cut short or without end is `BadAnswer`), `erase(kind, id, version)` (the name made from a kind and an id only, `false` on 403, a 404 done), `copy_back`; the gateway lets `x-amz-copy-source` through only from this very bucket (`copies_inside`). Guard: `tests/st2_one_eraser.rs` reads the engine's and the ffi's sources: only a future `purge` or `removals` module may name the three calls, no run, restore, library, setup, share or ffi file can, and the bucket's only DELETE requests are the erase and an upload's abort. Tests: `st2_clock.rs`, `st2_marker.rs`, `st2_bucket.rs` (twins of `BucketVersionsTest` and the unfinished page), unit tests in `clock.rs`, `listing.rs`, `erase.rs`, `gateway.rs`, `HostPortsTest`; `MemBucket` keeps version ids and times, lists versions, erases one, copies one back. 16 planted bugs caught. **Not done:** `u/` read in pages (`UserDataSeal`, row 20); the purge and the writer that call these (rows 9, 10); `MAX_VERSION_PAGES` has no test (100,000 pages); a `HEAD` without `Content-Length` is still `BadAnswer` here and -1 in Kotlin (older than this row) | 8 to 10 (took about 5) |
| 11a | Follow-up to row 11 after its review (stage 2C, branch `fix/rust-iso-ms-guard`) | `S3Client.kt` (`instantMs`, `abort`), `OneWriterOfDeletionsTest.kt` | nothing new: fixes of row 11 | S1 | in `listing.rs`, `st2_bucket.rs`, `st2_one_eraser.rs` | **Done 1 Jan.** 4c321102: a listing's time is read and refused as Kotlin's `Instant.parse` does (a day the month does not have is not read, so such a version is taken as written now and kept; `24:00:00`, `23:59:60`, signed years, Kotlin's `trim`; an upload's start with no trim; an offset stays refused, and a time past 64 bits of ms is not read where Kotlin throws). ee699a99: no abort is sent without an upload id (Kotlin `S3Client.abort` sends an empty one as given: open on the Kotlin side); `MAX_VERSION_PAGES` has its test. e0fa120e: the guard reads strings (a `/*` in one hid what followed), catches the calls by name and by path, allows exact files only (none until rows 9 and 10 name one each), and lists every file that names the delete method. 7 planted bugs caught | 2 |
| 12 | Restore queue: one synced line a step in `cloud-restore.json.log` instead of the whole list (`RestoreQueueLog`, file version `STEPPED = 2`, generation bound, folded on any other change and at `MIN_LOG` 64 KiB); 15,000 items write 27 MB instead of 139 GB (269e8041) | `restore/RestoreQueue.kt`, `restore/RestoreQueueLog.kt` | the Rust queue reads and writes the file and its log byte for byte (section 8's rollback reads them); a torn last line did not happen; `StorePort.append` is there already | S5 | Kotlin reads a Rust-written queue and log and the reverse; the torn line | Mirrored 1 Jan (`feat/rust-st2-restore`). `restore/queue_log.rs` is `RestoreQueueLog` (`line`, `replay`, `new_generation`); `RestoreQueueFile` keeps what it saved last and adds one line a step once it has the host's `Rng` (`stepping(rng)`, which the job gives it; `new` alone saves whole, version 1), folds the log at `MIN_LOG` or the file's size, on any other change and on each object's first save; a going queue's file is version 2 with `gen`; `delete` takes the log and a Kotlin `.tmp` with it. Kotlin knows its files by their length and time; `Store` has no stat, so before a step the file's generation (its first 32 bytes) and the log's last byte are read back. Lines are read by the strict `gcb_core::json`, as the file is: what only org.json's lenient reader takes is no JSON here. Tests: `tests/st2_restore_queue.rs` (twins of Kotlin's ten cases: 15,000 items write 30.7 MB against 141.6 GB, a kill at every save in three ways; four cases of this engine's own), `vectors/restore-queue` both ways (`rust/` is this engine's bytes, compared byte for byte and read by Kotlin's new `RestoreQueueFixturesTest`; `kotlin/` is made by that test and read here, then gone on from), and the engine's own restore tests now run with steps (a kill inside a step's line too). Planted: 9, each caught. **Port ask:** `Store::stat(name)` (size and modified time), to compare as Kotlin does and to spare two small reads a step. Not done: the queue that `ffi/tests/engine_ports.rs` builds takes no steps (`new` alone; it needs `.stepping(rng)`, and that file is the port owner's) | 6 to 8 (took about 3) |
| 13 | Restore and saved copies of a deleted item: `RestoreWhy.DELETED_FROM_BACKUP`, `RestoreQueue.endDeleted`, `RestoreJob.endDeleted`, `RestoreList.deleted`, `Repository.forgetGone` | `restore/RestoreQueue.kt`, `RestoreJob.kt`, `RestoreEngine.kt`, `library/CloudLibraryApi.kt`, `Repository.kt` | the same end and the same enum value across the ffi | S5, S4 | twins of the Kotlin cases | Mirrored 1 Jan (`feat/rust-st2-restore`), but for the ffi's enum. `restore::queue::RestoreWhy` has Kotlin's four values (`DELETED_FROM_BACKUP` in the file); `RestoreQueueFile::end_deleted`, `RestoreJob::end_deleted`, `RestoreList::deleted` (false by default, as Kotlin's) and `LibraryRestoreList::deleted` (only of a list read whole), asked by the engine only after the list did not name the id; `Repository::forget_gone` over `LibraryCaches::forget_ids` (the thumbnail, the saved copy and its index line; no `cap`, which in Kotlin only makes the store); and row 3's open item: at each read of the list the visit drops the saved thumbnail and copy of an id whose purge time has come (`ThumbSource::forget`, `OriginalOpener::forget`), a held one keeps them. Tests: twins of Kotlin's five cases (`st2_restore_queue.rs`, `s5_restore_job.rs` over a bucket with a tombstone, `s5_restore_engine.rs`, `s2_caches.rs`, `s4_visit.rs`) and a part-written item, the keyless job call, `forget_gone`, `ThumbStore::forget_id`. Planted: 5, each caught. **Port ask (one word and one bindings regeneration):** `engine_ports.rs` mirrors `gcb_engine::error::RestoreWhy { Damaged, Missing, NotWritten }` with a match that must name every value, so the fourth could not go into `error::RestoreWhy` from here. Until it does the engine's enum is `restore::queue::RestoreWhy` and `error::RestoreWhy` is only what the ffi mirrors. To close: put `DeletedFromBackup` into `error::RestoreWhy` and the mirror, make the queue's a re-export of it, regenerate the bindings, and word it in the Kotlin adapter of `RestoreState.failed` (W3) | 3 to 4 (took about 2) |
| 14 | `BackupProgress.bytesSkipped` (bytes of files the bucket already held) | `BackupEngine.kt` | the progress record and `BackupControlPort` carry it (the app's mobile limit subtracts it) | S3, ffi | progress twin | **Mirrored 1 Jan** (`feat/rust-st1-shapes`): `Progress.bytes_skipped` and the ffi `BackupProgress`; twin in `tests/st1_shapes.rs`, `PortGuardTest`; 1 planted bug caught | 1 (see row 7) |
| 15 | The host's upload controls: `BackupControl.uploadsAllowed`, `urgentPause`, `bigUploadsAllowed`, `listRead`; `UploadSlots.take(limit, bigLimit)` (big files alone under one); notes `uploadsLimit`, `paused`; `PauseKind` | `BackupEngine.kt`, `KeyedUploads.kt`, `UploadSlots.kt`, `BackupRunNotes.kt` | the same lanes and the "limit rises only after a file end that said go on" rule; four more port methods | S3, ffi | `UploadSlots` and `KeyedUploads` twins | **Mirrored 1 Jan** (`feat/rust-st1-shapes`): `Control::uploads_allowed`, `urgent_pause`, `big_uploads_allowed`, `list_read`, `RunNotes::uploads_limit`, `UploadSlots::take_within(limit, big_limit)`, the approved limit and the urgent pause in `keyed_uploads`; the four port methods and the note in the ffi, guarded in `PortGuard.kt`. Twins of Kotlin's 4 slot cases and 12 upload cases (`slots.rs`, `tests/s3_keyed.rs`); 3 planted bugs caught. `list_read` is carried and not yet called: its caller is row 5's read of the list | 5 to 7 (see row 7) |
| 16 | A file whose open throws what a media provider throws is one failed file (`SourceOpens`) | `SourceOpens.kt` | host side: the `SourceReaderPort` adapter (W4) maps those throws to a typed failure, and the engine counts one failed file | ffi (W4) | adapter test with each exception | Checked | 1 |
| 17 | Upload stall timeout, 60 s, in `JdkTransport.send` (`WRITE_STALL_MS`, `Watched`, `WatchedStream`): that one request ends as `Unreachable` | `transport-jdk` `JdkTransport.kt` | nothing in Rust: the transport stays Kotlin under `TransportPortOf`. The engine must retry `Unreachable` for a part as Kotlin does | W1 (adapter) | `TransportPortOfTest`: a stalled body reaches the engine as `Unreachable` | Checked (Kotlin); the engine's retry UNVERIFIED | 1 |
| 18 | Free up space's read-only check of a copy: `CopyCheck` (read-back, the ETag compare, the strict look, spot parts), `Repository.checkReader` | `library/CopyCheck.kt` (628 lines), `Repository.kt`, `spec/LIBRARY_CHECK.md` | port it, or keep it Kotlin over the Kotlin reader until W2 decides (it must read tombstones either way) | S4 | twins of `CopyCheckTest` | **Mirrored 1 Jan** (`feat/rust-st3-copycheck`), engine side; Kotlin read in code (`CopyCheck.kt` whole, `Repository.checkReader`, `CloudChunks.ask/check`, `BucketReads`' classified errors, `S3Client.head/getRanged`). `library/copy_check.rs` is `CopyCheck` (`of`, `refusal_of`, `open`, `probe`, `verify`, `look`, `look_after`, `tag_of`, `read_back_of`), `BucketCopy`, `BucketLook`, `CopyReadBack`, `ReadBackSeen`, `ReadPart`, `CopyCheckWhy`, `CopyCheckStats`; `Repository::check_reader` is the session. It reads a format 2 list (a tombstone later than every entry of an id: no entry, so no copy; a tie goes to the entry) and accepts a marker of 1 or 2. Read-only by type: it reaches the bucket through `ObjectReads` alone, which gained `head` (a `HEAD`, as Kotlin's `BucketReads.head`); `tests/st2_one_eraser.rs` is green with no new allow-list entry, and `st3_copy_check.rs` scans the source for every bucket call (five, all reads). Tests: `tests/st3_copy_check.rs`, the 60 cases of `CopyCheckTest` under the same names and 5 of the engine's own (a 404 that names the bucket is not "missing", a path that is no object path, the caller's scope ending, the counts and the log, the source scan). 41 planted bugs, 39 caught; the two that live change no answer (a closed check that skips its own first look is refused by the gate all the same; entries kept for paths not wanted are never asked for, it costs memory only). Where Rust words it otherwise, same answers: `Open` is a `Result`; a `HEAD` with no length is an error of the client, not a length of -1 (both "not checked"); a session that ends with the caller's scope fails its requests as stopped and is not marked closed (every answer is still "not checked"). Not here: the canary and the drop to a full read-back are the app's (`freeup/FreeUpChecker.kt`), not the package's, and stay above the facade. **Port ask (ffi, W2):** export `CopyCheck` and its records through `engine_ports.rs` and the bindings (a `stop` callback for `verify`; `look` and `look_after` take two maps), and a Kotlin `CopyCheck` of the same surface over it; no `ports.rs` change is needed (the `HEAD` goes through the `Door`) | 10 to 14 (spent about 3) |
| 19 | Library integrity: what the bucket holds is always in the list, a lost part is told by the files, only `NoSuchKey` is an object that went, a look that lost a part is never complete; `CloudState.lossChanges` | `library/LibraryIndex.kt`, `LibraryContents.kt`, `SegmentCache.kt`, `LibraryVisit.kt`, `CloudState.kt`, docs/LIBRARY_INTEGRITY.md | the same rules in `library` | S4 | twins of the Kotlin tests | UNVERIFIED (commit subjects; `lossChanges` checked) | 8 to 12 |
| 20 | User data: kind 6 and `u/` (`KIND_USER_DATA`, `UserDataSeal`, `UserDataLook`); no format 1 or 2 reader lists or opens one | `CloudFormat.kt`, `userdata/UserDataSeal.kt`, docs/USER_DATA_SYNC.md | the engine must pass over `u/` and know kind 6's size class; the sync itself only if the owner wants it in Rust | S1, S4 | `vectors/userdata` | Checked (constant, classes) | 3 to 5 |
| 21 | Duplicates: a file is not skipped against an entry made again from a block (`readBackHolders` off); a try that is thrown away leaves no upload record | `BucketBackupTarget.kt` (233081ad, 87ad472e) | same in `backup` | S3 | twins | **Mirrored** (checked 1 Jan on `feat/rust-st2-run`; both commits read). The Rust target never had the read-back: `holder_of` looks only at entries that carry a hash, which is Kotlin with `readBackHolders` off (twin `s3_dups.rs` `an_entry_without_a_hash_never_matches`). A try that is thrown away leaves no upload record: `Upload::discard` and `commit` as 87ad472e (twin in `st1_shapes.rs`, builder A). Planted here: a discard that keeps the record, caught. Not ported: the read-back itself (`readBack`, `unhashed`, off in Kotlin) | 3 to 4 (took under 1) |
| 22 | Mobile data cap and `MobileCuts` (day's limit, default 300 MB, a file cut in a mobile slice is left to Wi-Fi) | app: `MobileData.kt`, `MobileCuts.kt`, `CloudMobile.kt`, `BackupWorker.kt` | nothing of its own: it stays in the app and needs rows 8, 14 and 15 (`LedgerFacts`, `bytesSkipped`, `listRead`) from the engine | W4 | the app's own tests on the Rust path | Checked (files); "nothing more" UNVERIFIED | 0 |
| 23 | Worker start through `ForegroundStart` | app: `BackupWorker.kt`, `RestoreWorker.kt`, `perf/ForegroundStart.kt` | nothing: W3 and W4 keep the call before the engine call | W3, W4 | none | Checked | 0 |
| 24 | 16 MP decode cap (`ViewerMath.MAX_PIXELS = 16_000_000`) | app: `ui/viewer/ViewerMath.kt` | nothing: the app decodes what the engine hands it | none | none | Constant checked; that the cloud viewer uses it UNVERIFIED | 0 |
| 25 | `TempSweep` (working files a day old go at start; prefixes `edit-save-`, `copy-`, `location-`, `date-write-`) | app: `actions/TempSweep.kt`, `GalleryApp.kt` | nothing: `FolderStore` clears its own `.store-temp`; no engine file may take one of those prefixes | none | none | Checked | 0 |

Not a delta of behaviour but of place, done in this merge: the package moved to `sealed-bucket/` and to `com.markfoundry.sealedbucket`;
the engine crate, the ffi files, the adapters (`backup/cloud/engine/`) and their tests moved with it.

### Order of the stages (each row's Status says what is mirrored, and on which branch)

1. **Port shapes first, one bindings change** (rows 7, 8, 14, 15, 11's clock; the ffi halves): 8 to 10 h. Every later step builds on them.
2. **Read safety** (rows 1, 2, 3 and the `vectors/lines2` engine test): 13 to 17 h. After this what only reads (open, probe, setup's look, the library, a restore's list) is safe on a format 2 bucket. A backup run is not: it writes (objects, segments, the marker), and until step 3 it could send a deleted file again.
3. **The run** (rows 4, 5, 6, 21): 17 to 23 h. After this a Rust backup cannot bring a deleted file back.
4. **Bucket client** (row 11): 8 to 10 h, can run beside 2.
5. **Restore** (rows 12, 13): 9 to 12 h, can run beside 3.
6. **Library** (rows 19, 20, then 18): 21 to 31 h.
7. **The delete writer and the purge** (rows 9, 10): 24 to 32 h. Last: it is the only part that erases, and the Kotlin one can stay the writer while Rust only reads (then W4 must keep `Repository.removals()` on Kotlin, an owner question).
8. Adapters and the small rows (16, 17): 2 h.

About 100 to 135 agent-hours before W2, on top of section 6's 50 to 65 for the wiring itself. Steps 2 with 4, and 3 with 5, are independent
pairs for two builders. W1's remaining facade work (section 6) can go on beside step 1, since it changes the same `engine_ports.rs`:
one owner for that file.
