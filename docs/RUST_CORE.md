# The cloud core in Rust

**Paths since 1 Jan:** the package moved to `sealed-bucket/` (`rust/` = `sealed-bucket/rust/`, `cloudcore*` = `sealed-bucket/kotlin/*`,
namespace `com.markfoundry.sealedbucket`). This page is as written against main 9ba97219; what the Kotlin engine gained since, and the
engine here does not have yet, is docs/RUST_WIRING.md section 11. Since R31 the Kotlin files of the map below are the tests' oracle, in the
package's test fixtures, and no release holds them (docs/RUST_WIRING.md section 4).

The Kotlin cloud core (`cloudcore`, 85 files, 14,115 lines, plus the JDK door `cloudcore-jdk`, 529 lines) ported to Rust, so the
Android app (through UniFFI bindings loaded with JNA), iOS and the web reader share one engine. This page is the map the five
port streams work from: which Kotlin file goes where, the ports the host implements, the threading model, the public facade and
who owns which file.

## 1. Crates

| Crate | What | Depends on |
|---|---|---|
| `gcb-core` (`rust/core`) | The format layer, sans-io: containers, keys, index lines, shares, SigV4, codes, hashes, strict JSON and base64. Unchanged by this work. | RustCrypto |
| `gcb-engine` (`rust/engine`) | The engine: setup, backup, library, restore and share over host ports. std only, no async runtime, no network or file crate (`check-no-net.sh` covers it). | `gcb-core`, `zeroize`, `aes-gcm` (Kotlin `Gcm`: the journal's records and the share list, as S3 announced 02:38; already in Cargo.lock) |
| `ffi` (`rust/ffi`) | The UniFFI layer: mirrors each engine port as a `with_foreign` trait and each facade as an exported object, adapting 1:1. Stays thin. | `gcb-core`, later `gcb-engine` |
| `host`, `wasm`, `bindgen` | As before (interop binary, web reader, UniFFI generator). | `gcb-core` |

Engine dependency note (S3): `gcb-engine` also takes `aes-gcm` (workspace version, already in the lock through `gcb-core`) for the phone-only journal records, which are Kotlin `Gcm` (`nonce || ciphertext || tag`) and not a container `gcb-core` exports.

Test speed note (S3): `[profile.dev.package."*"] opt-level = 3` in `rust/Cargo.toml` builds the dependencies (AES-GCM, SHA-2) optimised in dev and test builds only; a 20 MiB multipart test took 19 s in debug.

Why a second crate: `gcb-core` stays the small, audited format layer the wasm reader ships, with no threads and no ports; the
engine has threads, state and ports. The engine's test fixtures live in `gcb-engine` behind the `testkit` feature (the crate's own
dev-dependency turns it on, as `gcb-core` does with `fixed-salt`), so unit tests and integration tests see one copy of `Door`.

## 2. Module map

Kotlin paths are under `cloudcore/src/main/kotlin/com/markfoundry/gallery/` unless marked `jdk:`. Rust paths are under
`rust/engine/src/`. "In gcb-core" says what the format layer already covers, so the stream ports only the rest.

### S1, the bucket client (first: every other stream's tests need its happy path)

| Kotlin | Lines | Rust | In gcb-core |
|---|---:|---|---|
| backup/cloud/S3Client.kt | 534 | `bucket/client.rs`, `bucket/listing.rs` | |
| backup/cloud/CloudFailures.kt | 102 | `error.rs` (enums, done), `bucket/errors.rs` | |
| backup/cloud/ThrottleGate.kt | 21 | `bucket/retry.rs` | |
| net/BucketDoor.kt, BucketTransport.kt, HttpTransport.kt, NetError.kt | 166 | `ports.rs` (done) | |
| net/BucketEndpoint.kt | 61 | `destination.rs` | |
| net/SigV4.kt | 158 | `bucket/gateway.rs` uses it | `sigv4` (all of it) |
| jdk: net/BucketGateway.kt, BucketPolicy.kt | 135 | `bucket/gateway.rs` | |
| jdk: net/JdkTransport.kt, TestOnlyNetworkHook.kt | 220 | not ported: the host's `Transport` | |
| backup/cloud/CloudFormat.kt (repo.json, k checks) | 522 | `bucket/repo_check.rs` | `format`, `keys`, `container` (most of it) |
| backup/cloud/StrictJson.kt, Utf8.kt | 191 | | `json` |
| backup/ContentHasher.kt | 72 | | `hash` |
| (fixture) jdk testFixtures FakeS3Server.kt | 561 | `testkit/mem_bucket.rs` (done) | |
| backup/cloud/SealedBucketInternal.kt | 10 | not ported: the opt-in marker becomes `pub(crate)` | |

Port order: `destination.rs`, `bucket/errors.rs`, `bucket/listing.rs`, `bucket/retry.rs`, `bucket/client.rs` (get, put, head,
list, delete first, commit; then multipart), `bucket/gateway.rs`, `bucket/repo_check.rs`, then the fixture switches of section 8.

### S2, setup and keys, the device caches, the facade

| Kotlin | Lines | Rust | In gcb-core |
|---|---:|---|---|
| backup/cloud/BucketSetup.kt | 167 | `setup/bucket_setup.rs` | |
| backup/cloud/CloudSetup.kt | 158 | `setup/cloud_setup.rs` | `container::seal_key_object` |
| backup/cloud/CloudSecrets.kt, SecretWrap.kt | 106 | `setup/secrets.rs`, `ports.rs` (done) | |
| backup/cloud/CloudCode.kt, CloudCrypto.kt, vault/RecoveryCode.kt | 307 | `setup/code.rs` | `code`, `keys` |
| backup/cloud/CloudEntry.kt, Fingerprint.kt | 358 | `entry.rs` | `index::parse_line` |
| backup/cloud/Repository.kt, Host.kt, RepoFiles.kt, LibraryHost.kt | 439 | `repository.rs`, `library/visit.rs` (`LibraryHost`) | |
| backup/cloud/LibraryCaches.kt, library/CachePolicy.kt, ChunkCache.kt, SealedStore.kt | 881 | `setup/caches.rs` | `container` |
| backup/cloud/CoreLog.kt | 22 | `ports.rs` (done) | |

Port order: `entry.rs` codec (S3 and S4 wait on it), `setup/code.rs`, `setup/secrets.rs`, `setup/cloud_setup.rs`,
`setup/bucket_setup.rs`, `repository.rs` (destination, cannot_start, stamp, reader), `setup/caches.rs`.

As landed (feat/rust-s2):

- Entry lines, `repo.json` and the secrets plaintext are written as Android's org.json is taken to spell them (the iPhone port's
  `JsonWriter` rule): keys in the order put, no spaces, `/` as `\/`, the short escapes, `\u00xx` (lower-case hex) for other
  control characters and for U+2028/U+2029. That rule is not confirmed against a phone's bytes; readers take either spelling.
  `repo.json` matches the Kotlin-written `vectors/repo` byte for byte.
- `CloudEntry` carries `width`/`height` as `i32` (Kotlin `Int`) and `rebuilt`; `entry::merge` leaves rebuilt entries out unless
  every entry of an id is rebuilt.
- `entry::repo` is Kotlin's `CloudRepo`: `unwrap_master` opens a key of zeros, as Kotlin does; callers ask `usable`.
- Format 2, read side (RUST_WIRING.md section 11, rows 1 and 2): a marker is ours at `gcb` 1 or 2 and refused above 2
  (`gcb_core::repo::is_newer`, `MARKER_MAX`). A repair (`write_marker` in the setup and in a run) reads the index first and
  writes `repo::repair_version(marker, raises, saved)`, never lower than the bucket or this device said; `CloudState` keeps
  the highest version seen as `format`. A repaired 2 has no raise time `r` yet (the bucket's own clock is not ported).
- Setup follows Kotlin's steps: `probe`, `new_keys`, `create(keys, live)`, `open(&CloudCode)`, `write_marker`, `held_before`, `keep`.
- `Repository::ready() -> Result<Ready { to, saved, stamp }, CloudWhy>` is the head of every keyed call (why_not, load, stamp).
  `reader(link, cancel)` opens the session's first door at once; the caller's `cancel` ends every call of the session but holds
  each door weakly, and does not close the reader (`close()` does; Kotlin closes with the scope's `Job`).
- `forget_local` empties the restore queue through S5's `restore::job::forget_queue` before the library caches go.
- `BackupParts` carries the worker's `Control` and `RunNotes` for S3's `back_up`.

Not ported (S2):

- `SealedStore`'s per-object reads, writes and leases (and `SealedStoreTest`, `SavedCopiesTest`): `Store` has no write at an offset.
  `LibraryCaches` counts, sweeps and clears the saved copies from the index and the files there (S4, review B).
- `RepositoryLibraryTest`, and `RepositoryTest`'s run cases (S3's `back_up`).
- `vault/RecoveryCode.kt` (Vault only); `CloudCrypto`'s GCM (S3, S5) and HKDF (inside `gcb_core`).
- A Kotlin read of a Rust-written bucket: needs gradle.

### S3, the backup engine

| Kotlin | Lines | Rust |
|---|---:|---|
| backup/BackupEngine.kt, BackupRunning.kt, BackupRunNotes.kt, PauseKind.kt, DrivePresence.kt | 689 | `backup/engine.rs` (a bucket), `backup/drive.rs`, `presence.rs` (a folder or drive, R31) |
| backup/BackupOutcome.kt | 162 | `backup/endings.rs` |
| backup/BackupTarget.kt (BackupTarget, KeyedTarget, SourceReader, BackupLedger) | 252 | `ports.rs` (done), `backup/target.rs` |
| backup/KeyedUploads.kt | 328 | `backup/keyed_uploads.rs` |
| backup/UploadSlots.kt | 76 | `backup/slots.rs` |
| backup/cloud/BucketBackupTarget.kt | 677 | `backup/target.rs` |
| backup/cloud/CloudIndex.kt | 263 | `backup/journal.rs` |
| backup/cloud/CloudState.kt | 219 | `backup/state.rs` |
| backup/cloud/ContentIds.kt, ContentSource.kt | 87 | `backup/content_ids.rs` |
| domain/BackupPlan.kt, BackupLayout.kt | 215 | `backup/plan.rs`, `ports.rs` (records done) |

Port order: `plan.rs`, `slots.rs`, `state.rs`, `journal.rs`, `content_ids.rs`, `keyed_uploads.rs`, `target.rs`, `endings.rs`,
`engine.rs` (with `open_target` and `back_up`, which `Repository` delegates to).

As landed (feat/rust-s3):

- `UploadSlots` is pure, as Kotlin's (the run's own thread drives it); `DEFAULT_UPLOADS` is 3 as in Kotlin (this file said 4).
- The uploads run on `std::thread::scope` workers; the run's thread alone writes the ledger and counts. Every worker is joined,
  so a panic of one (a bug) is passed on as itself once every upload has ended and the halt is lifted.
- One `S3Client` per target, halted and lifted with S1's re-usable `halt(on)`, as Kotlin (not a client per purpose).
- `CloudState`, the finish (`endings::encode`) and the journal's records are Kotlin's bytes; Kotlin-written files read back and
  rewrite byte for byte. The journal's AES-GCM is the `aes-gcm` crate (the engine's one added dependency).
- `open_target` reads `Repository::ready`, opens one client with `MAX_TRIES`, and with `skip_duplicates` S4's `LibraryContents`
  over `Repository::reader`. `private_folders` match the relative path exactly, as Kotlin's `isMarked`. `back_up` is the
  worker's whole run over a bucket: the finish is written for every ending, a run that cannot start included, and a run
  stopped while it ended without the bucket is not counted as one more that could not reach it.
- An abort of a stale upload refused for the key, the clock or a bucket a 404 names lets the id go, as Kotlin's raw-status
  `refused`; the client classifies first, so these three reasons are read as a 4xx. A full bucket there still ends the run,
  as does a 4xx endpoint code (Kotlin lets the id go for both): exact parity needs S1 to carry the status with the class.
- Interop with `vectors/repo`: a Rust run finds Kotlin's video there and its twin by Kotlin's hash, reads Kotlin's segments
  to the entries Kotlin's merge gives and numbers its own segment after Kotlin's last; for that video it writes Kotlin's id,
  object and thumbnail lengths, a metadata block of the same entry and the same index line. The vector's block is JVM
  org.json text (other key order, `/` unescaped), so blocks are compared as entries, not bytes. `GCB_S3_DUMP=<dir>` dumps the
  Rust-written bucket of that test for a Kotlin read.

- Stage 1 port shapes (docs/RUST_WIRING.md section 11, rows 7, 8, 14, 15; 1 Jan): the ledger row of an own upload keeps the
  SHA-256 of what was sealed and the bucket's tag (`target::StoredCopy`, `KeyedTarget::stored_as`; kept only when the HEAD's
  `ETag` is the MD5 form of the sealed bytes, single or in parts); `ports::BackupRemoved` and the `Ledger`'s `removed`,
  `mark_removed`, `record_removed`, `unremove` (no defaults, as Kotlin); `plan::plan(..., removed)`, `plan::LedgerFacts`,
  `BackupResult::removed` (never in the saved finish, as Kotlin's codec); `Progress::bytes_skipped`; the host's upload controls
  (`Control::uploads_allowed`, `urgent_pause`, `big_uploads_allowed`, `list_read`, `RunNotes::uploads_limit`,
  `UploadSlots::take_within`). `MemBucket` gained `Quirks::multipart_etags_of_parts` (Kotlin `FakeS3Server.multipartEtagsOfParts`)
  and answers a read with the tag its writes answer.
- Format 2, read side (rows 3 and the read half of 5): `journal::read_index` reads every segment through `index_view`
  (Kotlin `IndexView`): an id a tombstone decides is in `IndexRead::deleted`, not in `entries`. The weekly check never adopts
  the object of a deleted id and never counts it lost. Before the first upload a run asks `KeyedTarget::deletions` and leaves
  out every file whose own object was deleted; a list that cannot be fetched ends the run.
- Format 2, the run (RUST_WIRING.md section 11 rows 4, 5, 6): the journal holds entries and tombstones
  (`journal::tombstone_of_line`, `graves`, `reopen`); a backup's `flush` stores entries only and every rewrite keeps the
  tombstones; a journal that cannot be read fails every question and is never an empty one. Before the first upload
  `BackupEngine::settle_deletions` sets the ledger beside the list (`mark_removed` for every row that names a deleted place,
  `unremove` for an item put back, `record_removed` for a file with no row, `back_up_again` for a row marked so), tells the
  host the bytes read (`Control::list_read`) and plans again. Before each segment a run stores, `CloudIndex::flush_live`
  reads the segments listed since and drops the entries of ids deleted meanwhile; the ledger is told after `finish_run`
  (`KeyedTarget::deleted_meanwhile`). A good marker of 1 over a line of format 2 is raised once a run
  (`BucketBackupTarget::raise_over_lines`). The entry of a copy sent again ("Back up again", or an id with a tombstone) is
  dated later than the tombstone by the bucket's own clock, gets a thumbnail (an empty one when the file gives none) and is
  stored at once; with no time from the bucket it is not written. `KeyedTarget::listed` is Kotlin's. Not ported: the removal writer (`bury`,
  `flushRemoval`), the purge, and the read of the deletions through the library's saved list (the index is read whole).

Not ported (S3):

- (The drive half is ported since R31: `backup/drive.rs`, `layout.rs`, `presence.rs` over `ports::DriveTarget`, used from Kotlin
  through `DriveBackup`, as the app's worker runs it. The cases of
  `BackupEngineTest`, `DrivePresenceTest` and `SafBackupTargetTest` run on both engines, and `DriveParityTest` runs random
  libraries, drives and troubles through both. Different on purpose: folder years and months are always in Latin digits; half a
  surrogate pair in a name becomes `_`; a skipped file's row that a full phone refuses is dropped, and a phone's file whose read
  breaks with a runtime error half way is one failed file (both as for a bucket); a stop during a comparison opens one file less; a photo whose
  name ends in `.photos-part` is copied with `_photos-part` there (Kotlin's next run removes such a copy as a partial file); a
  file is "already there" only when the phone's bytes are also as many as the library said.)
- Kotlin tests that need what MemBucket or the Rust client does not have: a TLS certificate-dates failure, per-thread throttle
  sleeps, a request cut on its way out at the door, `startFile` twice in a row with its one-second wait, the location-blanking
  reader cases of `DuplicatesTest`, a fault thrown by the run's own report, a thread that cannot be made, and the released
  target's key wipe (Rust drops `Zeroizing` keys with the target).
- Consent withdrawn with three uploads in flight: Kotlin counts at the door that nothing is let through after it; MemBucket
  cannot tell a request let through just before from one after, so the test allows the uploads in flight one request each.
- A Kotlin read of a Rust-written bucket: needs gradle.

### S4, the library reader

| Kotlin | Lines | Rust |
|---|---:|---|
| library/CloudReader.kt | 259 | `library/reader.rs` |
| library/LibraryIndex.kt | 462 | `library/index.rs` |
| library/IndexMerge.kt | 341 | `library/merge.rs` |
| library/SegmentCache.kt | 262 | `library/segments.rs` |
| library/CloudChunks.kt | 261 | `library/chunks.rs` |
| library/ThumbStore.kt | 258 | `library/thumbs.rs` |
| library/CloudOriginals.kt | 405 | `library/originals.rs` |
| library/CloudLibraryApi.kt, LibraryContents.kt, PackedRows.kt, LibraryRestoreList.kt | 764 | `library/rows.rs` (the restore half of CloudLibraryApi to S5) |
| library/LibraryVisit.kt | 546 | `library/visit.rs` |
| library/CopyCheck.kt | 628 | `library/copy_check.rs` (stage 3; engine only, not yet in the ffi: RUST_WIRING.md section 11 row 18) |

Port order: `segments.rs`, `index.rs`, `merge.rs`, `rows.rs`, `thumbs.rs`, `chunks.rs`, `originals.rs`, `reader.rs`, `visit.rs`.

As landed (feat/rust-s4):

- `library::chunks::ChunkError` is a flat enum (`Damaged`, `Missing`, `NoRoom { need_bytes }`, `Offline`, `NeedsMetered`,
  `Unreachable`, `BadAnswers`, `Refused(CloudWhy)`, `Closed`); `error.rs` is unchanged. A 416 from S1's client is `Damaged`, as
  in Kotlin.
- Every bucket read goes through `library::reader::ObjectReads` (`list_page`, `get_limited`, `get_ranged`: Kotlin's
  `BucketReads`), implemented by S1's `S3Client`. `MakeReads` makes a client on a door of its own for each part that needs one (a
  video, a thumbnail strip), cancelled with that client's `Cancel`.
- `CloudReader::new(ReaderParts { make, master, code, stamp, target_id, link, lost_ids, log })`, built by S2's
  `Repository::reader`. `check()` reads `repo.json` (4,096 bytes at most; a marker above format 2 is `NewerFormat`), then `k`;
  a missing `k` is `Ok { key_object_missing: true }`. The code is wiped once the answer is final, and `close()` never waits for a
  key in use.
- `LibraryIndex::visit(allow_metered, progress, partial) -> Visit` keeps Kotlin's listing guards (1,000 a page, 10,000 segments,
  20,000 listed, 1,000 pages, a 1,024-byte token, a token seen before ends the listing), 4 fetch lanes, and up to 64 MB of
  segments in memory when the phone is too full to keep them.
- `LibraryRows` is packed (Kotlin `PackedRows`): columns behind one `Arc` and a flags column, read by row number (`id(i)`,
  `size_bytes(i)`, `is_video(i)`, `on_phone(i)`) and `index_of(id) -> i64` (-1 when absent). It holds no `Vec<LibraryRow>`.
- The saved list keeps Kotlin's names and bytes under `Host.keep`: `cloud-library/x/<name>`, `cloud-library/list.json` (Android's
  field order), and `cloud-library/stamp`. A phone that updates keeps its saved list.
- `LibraryVisit::with_parts(parts, clock, log)` takes the `LibraryParts` trait (Kotlin's internal `libraryParts`), so its tests
  run over fakes. `LibraryVisit::new(repo, host)` builds the package's parts over `Repository`, `ThumbStore` and `CloudOriginals`.
- Test reads: `testkit::s4::mem_reads` is S1's client on a MemBucket door with `TRIES` (2) tries. A fault meant to fail one read
  is injected `TRIES` times.

After the area B review (L1 to L12, feat/rust-s4):

- `LibraryHost.private_folder: Marks` is Kotlin's `privateFolder`, asked at each look. A folder marked private after its backup
  is blurred at the next draw. `Marks::None` counts only the backup's own `p` flag.
- Phone marks: the package's parts keep one S5 `SessionPhone` per session. The marks use `LocalMatch::is_here_cheaply`, Info uses
  `LocalMatch::place(entry, true)`, and the phone's own copy of a tile or an original uses `SessionPhone::uri_of`.
  `LibraryRows::marks_known()` is Kotlin's `MarksPending` signal. It is false while the look is out, and false when the phone
  could not be asked.
- Video: `LibraryVisit::video(id, allow_metered) -> Arc<LibraryVideo>` is Kotlin's `LazyVideo`, a `ChunkSource` under its own
  `cloudvid://` address.
  - Its session is had at the player's first read.
  - A session that closed under it is replaced at the next read.
  - `OriginalOpener::video` gives the session's video.
- Cancel:
  - `thumbnail_until(id, allow, &Cancel)`: a tile that scrolled away while it waited for a lane asks for nothing.
  - `photo_until(id, allow, &Cancel, progress)`: a dismissed photo asks for no further window.
  - `thumbnail` and `photo` are the same calls with no cancel.
- A big photo's file is named by `ChunkCache::new_folder` (so the start sweep leaves it), and is handed out only when its length
  is the photo's.
- A panic in a phone look (a host callback) still answers the visit's waiters: the session goes on and the marks are not known.
- A new read or Clear stops the read in flight at its next look (`LibraryIndex::stop_read`), and a session opens outside the
  state lock, so `state()` never waits.
- A visit lists the saved segments once. The saved copies count only what their index names with its data and map, and orphan
  files go.

- Format 2: `merge::build` parses with `parse_segment2` and leaves out every id a tombstone decides (no row, no older copy,
  no holder in `contents()`); `Built::deleted` and `LibraryIndex::deleted()` name them with the winning tombstone, and
  `LibraryHealth::damaged_deletes` counts the deletions that could not be read.

Not ported (S4):

- Reads through S2's `SealedStore`: saved copies, kept heads, `headAgain` and `HeadMayBeOld`, and the leases of objects open
  in the same process.
- `ThumbStore` keeps a thumbnail after one listing of its name (`Store` has no stat). Each write costs one listing.
- Interrupting the player's thread: Rust threads cannot be interrupted, so the host closes the handle instead.
- The 4 GiB synthetic-object tests: no out-of-order chunk sealer is in the test crate. Two swapped chunks and the window
  arithmetic past 2^32 stand in.
- The MemBucket quirks `listEmptyForever` and `onRequest`: the tests that used them use an injected 404 or an `ObjectReads`
  wrapper instead.
- The share half of `LibraryVisit` is S5's (`make`, through `share::session`).

### S5, restore and share

| Kotlin | Lines | Rust |
|---|---:|---|
| restore/RestoreEngine.kt, RestoreFacts.kt | 616 | `restore/engine.rs` |
| restore/RestoreJob.kt, RestoreList.kt | 213 | `restore/job.rs` |
| restore/RestoreQueue.kt (+ the queue part of CloudLibraryApi) | 287 | `restore/queue.rs`, `error.rs` (enums done) |
| restore/LocalMatch.kt, library/PhoneCopies.kt | 486 | `restore/local_match.rs` |
| restore/PhoneSide.kt | 142 | `ports.rs` (done) |
| backup/cloud/ShareLinks.kt | 114 | `share/links.rs` |
| share/ShareCreator.kt, ShareSeal.kt, ShareHeaders.kt, ShareExpiry.kt, ShareId.kt, ShareLink.kt, ShareText.kt, ShareTier.kt, ShareManifest.kt | 843 | `share/creator.rs` (`gcb_core::share` holds the link, manifest and seal) |
| share/ShareList.kt, ShareRecord.kt | 233 | `share/list.rs` |
| share/ServiceRegistrar.kt, ShareRegistrar.kt, ShareSite.kt, net/ShareDoor.kt, ShareAddress.kt | 380 | `share/registrar.rs`, `ports.rs` (`ShareDoor` done) |
| jdk: net/ShareGateway.kt, SharePolicy.kt | 174 | `share/registrar.rs` (consent and policy half); the socket is the host's |

Port order: `restore/queue.rs`, `restore/local_match.rs`, `restore/engine.rs`, `restore/job.rs`, then `share/list.rs`,
`share/creator.rs`, `share/registrar.rs`, `share/links.rs`.

As landed (feat/rust-s5):

- Restore engine and its adapters:
  - `RestoreEngine` takes S5's own traits (`BucketReader`, `RestoreList`, `LedgerSide`, `Running`), so it is tested over plain
    fakes.
  - `restore/bucket.rs` adapts S4's reader: `ChunkBucket` (over `chunks::head` and `chunks::window`), `RestoreList` for
    `LibraryRestoreList`, and `session_of`.
  - `RestoreJob::open` and `run` open their own session through `Repository::reader`.
- The queue file:
  - `cloud-restore.json` is written as Android's org.json writes it (`share/org_json.rs`: insertion order, `/` as `\/`, no
    U+2028/U+2029 escape) and is read in any key order.
  - One lock per file (`Store::locate`) is shared by every queue object.
  - A save that changes one item of a going queue is one line in `cloud-restore.json.log` (`restore/queue_log.rs`, Kotlin
    `RestoreQueueLog`; the file is then version 2 and names its generation). A queue object takes steps only when it was given
    the host's `Rng` (`RestoreQueueFile::stepping`; the job gives it): without one every save is whole, in version 1.
  - Kotlin knows its files are as it left them by their length and time. The `Store` port has neither, so before a step the
    file's first 32 bytes (its generation) and the log's last byte are read back instead.
  - `error::RestoreWhy` has Kotlin's four values in its order (`DeletedFromBackup` the third) and the ffi mirrors all four;
    `restore::queue::RestoreWhy` is a re-export of it (RUST_WIRING.md section 11, row 13).
- The backup flag:
  - `restore::engine::process_running()` is S3's `BackupRunning`, one per process.
  - A backup run must enter it for its length.
  - In the tests a kill is a caught panic, and the engine leaves the flag on drop.
- Differences from Kotlin:
  - A ledger write error other than `Full` ends the run as `PausedSystem`; Kotlin threw.
  - `RestoreJob::check` takes plain bools.
- Share:
  - The creator reads through `share::creator::ShareBucket`.
  - `ShareDoors::open(host)` gives the host's `Transport`, and `share::gateway::ShareGateway` adds the consent, the claim and
    the policy.
  - The owner token is named "claim" everywhere.

- Link making end to end:
  - `share::session` holds `ShareTools::of(repo, reader)` (Kotlin `Repository.reader`'s share half, built from `ready()` and
    `client()`) and `SessionShareBucket`, the creator's bucket over a session.
  - A run's header reads go through a client of their own (`CloudReader::new_reads`), whose `Cancel` the run's is chained
    to (`Cancel::chain`).
  - `LibraryVisit::make` (a minimal hook in S4's file: `LibraryParts::make` with a default) delegates to
    `share::session::make`, which lists the made link.
- Port contracts (05:10, review B R5/R6, ports.rs): `PhoneSide::delete` removes only a hidden row of this app and refuses a
  shown one, which stays (Android does; Clear passes restored files' addresses); `Store::replace` is whole, atomic and durable
  once it answers; `Store::delete` of a missing name is fine. `tests/s5_contracts.rs` holds the fakes to them.
- `Header`'s `Debug` (05:25, review B S7, ports.rs) prints the name and the value's length, never the value.
- Review B, fixed (05:30): share calls carry `share::gateway::USER_AGENT` (S1); a list that cannot be sealed is not written
  (`ListError::NotSealed`, S5) and a kept folder that cannot be read is an error, never an empty list written over (S6); the
  list's and site's JSON copies are wiped and sized once (`org_json::Wiped`, `Obj::with_capacity`, S7); a link's reads client
  and manifest writer let their doors go once it is made (S2); a queue the kept folder cannot read pauses the run, a save asks
  only whether the file is there, Forget always deletes (R7); a read back past what was asked is cut to it and `ChunkBucket`
  keeps only the head of the file in hand (R8); the resume room check and Kotlin's two missing engine cases are tested (R3, R4).
- Review B, as left:
  - S3: after one lane fails, the creator's `thread::scope` waits for the other lanes' reads in flight (up to the tries and
    the transport's timeout) where Kotlin cancels them at once. Latency only; nothing is written.
  - S4 (Kotlin has it too): `ShareList`'s lock is per instance and `links.rs`/`session.rs` build one per call, so a `make`
    beside a `remove` or `mark_cancelled` can lose one change (a lost tier 2 link is then ended only by Cancel all). The fix
    is a per-file lock through `Store::locate`, as the restore queue has.
  - S7: not reached are the manifest's base64 key strings (`gcb_core::share`, core), the copies `gcb_core::json` makes while
    it parses, and the plaintext `SecretWrap::seal` takes by value (the host's copy), as Kotlin's `String`s are not.
  - R8: `ChunkBucket::id_of` answers `""` after a close where Kotlin throws; no file matches it and the run ends as the stop.
- Owner decisions (04:00): the PhoneSide changes, `PausedSystem` for a ledger write error and the plain bools of
  `RestoreJob::check` are accepted. `share/org_json.rs` keeps Android's behaviour: U+2028 and U+2029 are written as they are,
  not escaped (S2's entry writer escapes them; every reader takes either spelling).

Not ported (S5):

- `LibraryRestoreListTest`: S4's list.
- The ledger-read failure cases of `PhoneCopiesTest`: `Ledger::records` cannot fail.
- The gateway's 30 s deadline and the JDK socket tests: the socket is the host's.
- Open across streams:
  - The library's "already on this phone" marks are wired (review B L5/R2): S4's `RepoParts` keeps one
    `restore::local_match::SessionPhone` per session (Kotlin `LibraryCaches.Parts.match`), so `RestoreFacts::chosen` reads a
    real `rows.on_phone` (`tests/s5_restore_job.rs`, the sheet's "already here"; an id the rows do not hold falls back to
    the details with `on_phone` false, as Kotlin's `PhoneRestoreQueue` does). S4 keeps `SessionPhone::new`,
    `ChunkBucket::new`/`id_of`, `LocalMatch::is_here_cheaply`/`place` and `SessionPhone::uri_of` as they are.
  - Done at integration (section 11): `Repository::back_up` enters `restore::engine::process_running()`; the repro of
    `tests/s5_restore_backup.rs` was the fixture (two `Rig`s draw the same `SeqRng` bytes) and runs, un-ignored.

## 3. Ports (`ports.rs`)

Every port is a trait that is object safe, `Send + Sync`, synchronous, without generics or lifetimes in its methods, takes owned
values (strings, records, `Vec<u8>`) and returns flat error enums with data. That is the shape UniFFI's foreign-implementable
traits need: the `ffi` crate declares a mirror trait per port with `#[uniffi::export(with_foreign)]` and an adapter
`impl gcb_engine::ports::X for Foreign(Arc<dyn XPort>)`, field for field. The engine itself does not depend on UniFFI.

| Port | Kotlin | Methods (all sync callbacks into the host) |
|---|---|---|
| `Places` | `Repository(host, destination: () -> Destination?)` | `destination()`, read each time. |
| `ShareDoors` | ShareDoors | `open(host) -> Option<Transport>`: the host's socket to the share service, one per operation (S5, 03:15: the engine's `ShareGateway` adds the consent, the four owner calls and the claim header, as `Door` does over `Transport`). |
| `Door` | BucketDoor | `host`, `bucket`, `send(Call) -> Result<Response, NetError>`, `now_ms`, `adjust_clock`, `cancel`. Implemented by the engine's `bucket::gateway::Gateway` (shipped) and `testkit::MemDoor` (tests); a host never implements it. |
| `Transport` | BucketTransport, JdkTransport | `send(HttpRequest)`, `cancel_all`. The only port that opens a socket: on Android the app's `net/` code. |
| `Transports` | (CloudStores: a `JdkTransport` per gateway) | `open() -> Transport`, one per door, so `GatewayDoors` gives each client a transport of its own and a door's cancel ends only its calls (S1 added). |
| `Consent` | BucketConsent | `allows(host, bucket)`, asked before every call. |
| `ShareDoor` | ShareDoor | `host`, `send(method, path, body)`, `cancel`. Implemented by the engine's `share::gateway::ShareGateway` (shipped) and fakes; a host never implements it. |
| `Clock` | (System.currentTimeMillis, Thread.sleep) | `now_ms`, `sleep_ms(ms, Arc<Cancel>)`. Waiting is a port so a back-off costs a test nothing. |
| `Rng` | SecureRandom | `bytes(len) -> Vec<u8>`. The engine's only source of randomness; tests use `SeqRng`. |
| `Log` | CoreLog | `d`, `i`, `w` with a tag and a message: ids, counts and kinds, never a key, a path or a name. |
| `Store` | `Host.keep`, `Host.cache` + RepoFiles | `read`, `read_range`, `replace` (atomic), `append` (the journal, the restore queue's log; durable once it answers, as `replace` is), `delete`, `list(prefix) -> [name, size, modified]`, `touch`, `free_bytes`, `locate`. Two instances: keep and cache. |
| `SecretWrap` | SecretWrap | `seal(plain, ad)`, `open(sealed, ad)`. |
| `SourceReader` | SourceReader | `read(source, offset, len)`, `stat(source)`. By range: a stream cannot cross UniFFI. |
| `ThumbnailMaker` | ThumbnailMaker | `thumbnail(source) -> Option<jpeg>`. |
| `Ledger` | BackupLedger | the Kotlin methods one for one; a run's finish is passed as bytes the engine encodes. |
| `PhoneSide` | restore/PhoneSide + PendingFile | the Kotlin methods, with the pending file flattened to `write_at(uri, offset, bytes)`. |
| `LinkSource` | `() -> Link` | `link()`. |

Rules for the request body: a `Call` carries its body whole (`Option<Vec<u8>>`) so a retry sends it again; a part is a few MiB at
most and `UploadSlots` budgets the memory. A 3xx is `Err(NetError::HttpStatus)` (a door never follows one), any other status is
an `Ok(Response)` with `body` only for a 2xx and at most 4 KiB of `error_body` otherwise. `NetError::Stopped` (Kotlin
`RequestStopped`) is never retryable and never counted against the bucket.

**Cancellation across the boundary.** A `cancel::Cancel` is an engine object (an `Arc` with an atomic flag and the doors it
watches). Every facade call that runs long takes one or owns one (`SetupAttempt::cancel`, `LibraryVisit::cancel`,
`RestoreJob::cancel`, `Repository::back_up(.., cancel)`); the ffi crate exports `Cancel` as an object, so the host keeps it and
calls `cancel()` from any thread (the Stop button, Back, the system's time limit). `Cancel::cancel` cancels every door it watches,
which ends a call in flight (`Gateway` calls `Transport::cancel_all`). Host callbacks that wait (`Clock::sleep_ms`) get the
`Cancel` back so they return early. No host callback is ever asked to cancel the engine. `Cancel::chain(other)` (S5, 04:05)
cancels another `Cancel` with this one, so a run's stop also ends a client that has a `Cancel` of its own (`CloudReader::new_reads`).

`HttpRequest::max_body` and `Call::max_body` (S2, review A P2-3, 05:10): a ranged or capped GET tells the host to read at most one
byte past what it takes; the `Transport` stops reading there, and the gateway refuses a longer body (`NetError::BadAnswer`).

## 4. Errors (`error.rs`, shared, owned by the skeleton)

`CloudWhy` (13 variants, Kotlin `CloudWhy`), `CloudError` (what a bucket call ends in: `Unavailable(CloudWhy)`, `Transient`,
`Missing`, `BadAnswer`, `Stopped`, `Format(gcb_core::Error)`), `BackupEnd` (with `Cloud(CloudWhy)` and `Refused { needed, free }`),
`OpenWhy`, `RestoreWhy`, `RestoreRefusal`, `RestoreStatus`, `RestoreNetwork`, plus `ports::NetError` and `ports::PortError`.
A stream that needs another variant adds it in its own commit with a line here. S3 added `BackupEnd::NoLibraryAccess` (Kotlin has it; a saved ending of it must read back). Stage 3 added `RestoreWhy::DeletedFromBackup` (Kotlin `DELETED_FROM_BACKUP`, in Kotlin's place) and, in `backup::target`, `Fail::Ledger`: a ledger write refused for another reason than room, which is no ending of a run (Kotlin lets the ledger's throw leave `run`): the run puts its target down and fails with a typed error of a fixed word (`PortError::Failed("the ledger refused a write")`, since 2 Jan; it was a panic), and only `PortError::Full` is `PhoneFull`.

- S1 added `CloudError::Refused { status, code }` (a 4xx or 501 that ends neither the run nor the page: `refused()`, the 416 of
  a ranged read, `NoSuchUpload`) and `CloudError::TooLarge` (an answer past the call's limit, Kotlin code `TooLarge`).
  `bucket::errors::is_transient` is Kotlin `CloudErrors.isTransient`; `BadAnswer(bucket::errors::CHECKSUM_MISMATCH)` is a write
  whose ETag never matched.

- S5: `RestoreStatus` has all eleven Kotlin values (the queue file names them); `PortError::NoLocationAccess` (Kotlin
  `NoLocationAccess`, from `PhoneSide::hash`); `PhoneRow` gains `generation`, `taken_ms`, `video`, `untyped` (no `uri`, as
  Kotlin); `BackupSource` gains `media_id` and `untyped`; `PhoneSide` reads return `Result`, `hash` returns a `Fingerprint`, and
  the pending file is `open_pending`, `pending_length`, `cut`, `read_at`, `write_at`, `sync`, `close_pending` (a resume cuts to
  what was synced and hashes the kept part again from the phone). The writing half has default bodies.

## 5. Threading model

No async runtime. Kotlin coroutines and executors map to std threads:

- **Backup uploads** (BucketBackupTarget's parallel uploads, `BackupOptions.uploads`, default 3, at most 4): `BackupEngine::run`
  opens a `std::thread::scope`, starts that many workers over the shared `&BucketBackupTarget`, and feeds them files through one
  channel. `UploadSlots` (a plain struct the run's thread owns, as Kotlin's) keeps the memory budget; `ThrottleGate` (an atomic
  deadline) holds every worker after a 429 or 503. The scope ends only when every worker has, so no thread outlives a run.
- **A stop** is the run's `Cancel`: workers check it between files and parts, the door it watches ends the call in flight, the
  `Clock` wait returns early. The run ends `BackupEnd::Stopped` and leaves the journal and state consistent.
- **A library visit** reads the index on one `std::thread::spawn` thread the visit owns (Kotlin's `CoroutineScope` + `Job`);
  `LibraryVisit::state` is read from a `Mutex`. `close` cancels it; a reader is closed with its `Cancel`.
- **A restore** runs on the caller's thread (the host's worker calls `RestoreJob::run`), one item at a time as in Kotlin.
- Every shared object is `Send + Sync`; interior state is behind `Mutex` or atomics, never `RefCell`.

## 6. The public facade (mirrors docs/PACKAGE_API.md of the Kotlin package)

All plain objects handed out as `Arc`, `Send + Sync`, with interior mutability, so the ffi crate exports them unchanged:

- `repository::Repository::new(Arc<Host>, Arc<dyn Places>)`: `destination`, `cannot_start`, `stamp`, `setup`, `backup_target`,
  `back_up`, `reader`, `library`, `restore`, `links(ShareDoors)`, `saved_copies`, `sweep_saved`, `sweep_open`,
  `clear_saved_copies`, `forget_keys`, `forget_local(PhoneSide)` (checked against the `Repository` rows of PACKAGE_API.md;
  Kotlin's `libraryParts` and `whyNot` are internal here). `BucketDoors` is engine side, as it returns a `Door`:
  `GatewayDoors` ships, `testkit::MemDoors` tests; a host never implements it.
- `repository::Host`: `keep`, `cache`, `wrap`, `doors` (`BucketDoors`), `consent`, `clock`, `rng`, `log`. `BackupOptions`,
  `BackupParts`.
- `destination::Destination` (with `target_id`) and the typed-input checks (`endpoint_host`, `bucket_name`, `folder_prefix`,
  `region`).
- `setup::bucket_setup::{BucketSetup, SetupAttempt, SetupKeys, Held, Opened}` with Kotlin's steps (S2): `attempt(to, access) -> Option`,
  `probe -> cloud_setup::Probe`, `new_keys`, `create(keys, live)`, `open(&CloudCode)` (the host parses the typed code first with
  `setup::code::CloudCode::parse`, so a Vault code is told apart), `write_marker(keys, live)`, `held_before(keys)`, `keep(keys)`. The
  skeleton's `look`/`make`/`save` are gone: `make` would have written before the code was confirmed (CLOUD_BACKUP.md section 6).
- `library::visit::{LibraryVisit, LibraryHost}`, `library::rows::{LibraryState, LibraryRows, LibraryRow, PhonePlace,
  LibraryHealth}`, `ThumbResult`, `OpenResult`, `ChunkSource`.
- `restore::job::{RestoreJob, RestoreState, RestoreRun}`.
- `share::links::ShareLinks`, `share::creator::ShareCreated`, `share::list::ShareRecord`.

## 7. The five streams

Exact ownership: a stream edits only its own files, tests included: its fakes in `testkit/sN.rs` (S1 owns the rest of
`testkit/`), its helpers in `tests/common/sN.rs`, its integration tests as `tests/sN_*.rs`. Shared files (`lib.rs`, `Cargo.toml`, `ports.rs`, `error.rs`, `cancel.rs`,
`md5.rs`) change only with a one-line note in this page and in its own commit. `rust/core/src/index.rs` is also being changed by
the delete feature (version 2 index lines, branch `feat/delete-rust`): S2 and S4 call its functions and never edit them.

| Stream | Owns | Kotlin lines | Rust estimate (code + tests) | Starts |
|---|---|---:|---:|---|
| S1 bucket client | `bucket/*`, `destination.rs`, `testkit/*` | ~1,250 to port (of ~2,700; the rest is in gcb-core) | 1,400 + 900 | at once; land get, put, head, list, delete first and commit |
| S2 setup and keys | `setup/*`, `entry.rs`, `repository.rs` (its backup methods delegate to `backup::engine::{open_target, back_up}`, S3's) | ~2,200 | 1,800 + 1,000 | at once on `MemBucket`; S3Client calls once S1's first commit lands |
| S3 backup engine | `backup/*` | ~2,970 | 2,500 + 1,500 | entry codec (S2) and S1's client |
| S4 library reader | `library/*` | ~3,560 | 2,800 + 1,500 | S1's client, S2's entry codec |
| S5 restore and share | `restore/*`, `share/*` | ~3,450 | 2,700 + 1,500 | S1's client, S4's `CloudReader` (stub it with `MemBucket` objects until then) |

Critical path: S1's happy path (the `S3Client` signatures are frozen in the skeleton), then S2's `CloudEntry` codec. Until they
land, S3, S4 and S5 write their tests against `MemBucket` filled with objects sealed by `gcb_core` directly.

**Test strategy, per stream.**

- **S1:** every Kotlin S3Client, CloudErrors and BucketGateway test ported against `MemBucket` (faults, quirks, continuation,
  ranges, skew and `adjust_clock`, consent, cancel). The gateway gets a fake `Transport` that verifies SigV4 independently the way
  FakeS3Server does (its own canonical request, the real body hash), plus the SigV4 known answers in `vectors/sigv4`.
  Mutation: the retry count, the 206 range check, the error map's 403 split.
- **S2:** setup end to end on `MemBucket` (empty folder, a backup with the right and the wrong code, `Held`, a newer `repo.json`,
  a too-large `k`), `CloudSecrets` with a fake `SecretWrap` that can lose its key, the entry codec against the repository
  vectors (`vectors/repo`) and a Kotlin round trip through `tests/common/bucket_dir.rs`. Mutation: the wrong-code branch, the
  stamp input.
- **S3:** the Kotlin BackupEngine and BucketBackupTarget tests on `MemBucket` + `MemStore` + `ManualClock` + a fake `Ledger` and
  `SourceReader` (CloudRig's role): parallel uploads (`MemBucket::most_at_once`), stop mid part, crash and resume from the journal,
  dedup, the ETag quirks (`wrong_etags`, `flips_bit`, `stores_wrong`, `UnverifiableEtag`). Mutation: the slot budget, the journal
  flush.
- **S4:** index read and merge against buckets the Kotlin tests wrote (loaded with `bucket_dir::load`), segment cache reuse
  (request counts), ranges for chunks, thumbnails and originals with damaged and missing objects. Mutation: the merge's newest
  wins rule, the cache key.
- **S5:** restore over a fake `PhoneSide` (room, publish, a row gone mid write), queue resume after a restart, share manifests
  against the share vectors (`vectors/share`), the registrar over a fake `ShareDoor`. Mutation: the free
  room check, the expiry.

Interop: `MemBucket::load` and `dump` (and `tests/common/bucket_dir.rs` for a directory) exchange whole buckets with the Kotlin
tests, so a backup written by one is read by the other in both directions.

## 8. Shared fixtures (`testkit`, done)

- `MemBucket` and `MemDoor`: the in-memory S3 described in `testkit/mem_bucket.rs` (put, get with `Range` and the 206,
  `Content-Range` and 416 rules, head, ListObjectsV2 with an opaque continuation in ascending UTF-8 byte order, delete by name, an
  optional versioned mode, multipart with the 5 MB and two-part rules and ETag checks, `x-amz-meta-*`, `Fault::{Status, Drop,
  Slow}` injection with a matcher, request counting and `most_at_once`, a consent switch, clock skew with `max_skew_ms`, one cancel
  per door). It checks the body against `payload_sha256` but not signatures (that is the gateway's own test).
- More quirks of FakeS3Server already in: `range_shift`, `content_range_total_shift`, `random_etags`, `encryption_headers` (a
  non-MD5 ETag), `wrong_etags`, `flips_bit`, `stores_wrong`, `ignores_range`, `list_page_size`, `list_goes_round`, `refuses_key`,
  `no_bucket`, `max_skew_ms`, `list_empty_forever`, `list_token_padding`, `listed_sizes` and `content_range_totals` (per key,
  a total no `u64` holds included), `list_parts_from_start`, and `MemBucket::on_request` (a hook in the middle of a call, run
  with no lock held). `flips_bit` flips another bit on each write and ListParts names the ETag of what is held, as FakeS3Server
  does; a 2xx fault carries its text as the body (a 200 with an `<Error>` in it). Other streams ask S1 rather than edit `testkit/`.
- `SignedBucket`: a `Transport` in front of a `MemBucket` that checks SigV4 on its own (its own HMAC and canonical request, from
  the raw path and query as sent) and presigned GETs with their expiry on `presign_clock_ms`, as FakeS3Server does; the
  gateway's tests and any test that wants signed or presigned calls use it (`wire` holds what it received).
- `MemStore`, `ManualClock`, `SeqRng`, `VecLog`, `Allow`.
- `Rig` (CloudRig and CoreKit): `Rig::new(&bucket)` wires a `Host` of `MemStore`s, `MemWrap` (binds its data, can lose its key),
  `MemDoors` (one door per client, can refuse), `Allow`, `ManualClock`, `SeqRng` and `VecLog`, and a `Spot` (`Places`) pointed at
  the bucket; every fake stays reachable from the rig.
- In unit tests inside `src`, use `crate::testkit`, never `gcb_engine::testkit`: the self dev-dependency gives the unit-test
  build a second copy of the crate, whose `Door` is another type. Integration tests (`engine/tests`) use `gcb_engine::testkit`.
- `tests/common/bucket_dir.rs`: a bucket to and from a directory (files are allowed in tests, never in `engine/src`). A key that is
  both an object and a folder of others cannot be written as files and is refused.

## 9. What is not ported 1:1, and why

- **Coroutines, `CoroutineScope`, `Job`, executors:** std threads (`thread::scope` for uploads, one owned thread for a visit) and
  `Cancel`. UniFFI has no async callbacks into Kotlin that a sync engine needs; blocking calls on the host's worker threads are
  what the Kotlin core does already.
- **`InputStream`, `OutputStream`, `BucketBody.writeTo`, `PendingFile`:** bytes by range (`SourceReader::read`, `Store::read_range`,
  `PhoneSide::write_at`) and whole bodies in a `Call`: streams cannot cross UniFFI, and ranges let the host keep its own file
  handles.
- **`java.io.File` (`Host.keep`, `Host.cache`, `OpenResult.InCache.file`):** the `Store` port; a cached file a player must open
  by path is named, and the host resolves it with `Store::locate`.
- **org.json and `StrictJson`:** `gcb_core::json` (strict, already ported); the state, queue and share list files are written with
  it, byte compatible with what Kotlin writes so a phone that updates keeps its files.
- **Android types (Keystore, MediaStore, `ConnectivityManager`, `Uri`):** behind `SecretWrap`, `PhoneSide`, `LinkSource` and plain
  `String` addresses.
- **`MessageDigest.getInstance("MD5")`:** `md5.rs` (RFC 1321, only to compare ETags), as no MD5 crate matches the workspace's
  digest versions offline.
- **Exceptions:** `Result` with the flat enums of section 4; nothing panics on a bucket's or a file's bytes.
- **`kotlin.random` upload order and `System.currentTimeMillis`:** the `Rng` and `Clock` ports. Engine code draws every key, salt,
  code and order from `Rng` and every time from `Clock`, never `gcb_core::random` or the system clock, so a test with `SeqRng`
  and `ManualClock` is deterministic. `gcb_core`'s sealers draw their own salts (feature `os-random`; `fixed-salt` is for its
  known answers only), so a test checks a sealed object by opening it, never by its bytes.
- **`S3Client`'s three small departures (S1):** a retry line names what broke as `error=Unreachable` without Kotlin's
  `cause=<class>` (a `NetError` carries no cause); `bucket::errors::is_transient` is false for a write whose ETag never matched
  (`BadAnswer(CHECKSUM_MISMATCH)`; Kotlin's `isTransient` says true, but that error never counts toward `failedInARow`, so the
  breaker acts the same); a HEAD answered without `Content-Length` is `BadAnswer` (Kotlin's `S3Head.length` is -1, which no
  length check matches).

## 10. Known rough edges for the streams

- `library::chunks::ChunkError` is a flat enum (S4, section 2), ready for UniFFI.
- `Cancel` keeps the doors it watches until it is cancelled or dropped. S4 kept strong doors: each client of a library session
  has a `Cancel` of its own, and the session lets go of a cancelled one at its next `new_reads`. The caller's `Cancel` that
  `Repository::reader` takes watches each door through a weak handle (S2), so a client let go of frees its door.
- The UniFFI fit of the ports is checked by inspection, not yet compiled through `uniffi` (the ffi step).

## 11. As integrated (feat/rust-s2)

`feat/rust-s2` merges every stream: S1 (bucket client), S2 (setup, keys, entry codec, caches, facade), S3 (backup), S4
(library reader), S5 (restore, share). The merges took every stream's files as they were. As integrator S2 also edited two
test files of other streams: `tests/s3_repository.rs` and `tests/s5_restore_backup.rs` run one test at a time (they share
the run flag below), and the repro of `tests/s5_restore_backup.rs` gives each phone its own random draws and is no longer
ignored.

What the facade gives a host, all over `Repository::new(Arc<Host>, Arc<dyn Places>)`:

- Setup: `setup()` (`BucketSetup`: `attempt`, `probe`, `new_keys`, `create`, `open`, `write_marker`, `held_before`, `keep`).
- State: `destination`, `cannot_start`, `stamp`, `ready`, `secrets`, `forget_keys`, `forget_local(PhoneSide)`.
- Backup: `back_up(BackupParts, BackupOptions, Cancel) -> Option<BackupResult>` (the worker's one call; `None`: a run is going,
  nothing was done or saved) and `backup_target`. `BackupParts` carries the worker's `Control` and `RunNotes` (S3 traits in
  `backup/engine.rs`, not `ports.rs`); `RunNotes::file_ended` names a file by its media id.
- Library: `library(LibraryHost)` (`LibraryVisit`: the list, details, thumbnails, originals, and share links through `make`),
  `reader(link, cancel)`, `saved_copies`, `sweep_saved`, `sweep_open`, `clear_saved_copies`.
- Restore: `restore(LibraryHost)` (`RestoreJob`: `open`, `begin_in`, `run`, `continue_now`, the queue operations).
- Share list and service: `links(ShareDoors)` (`ShareLinks`).
- One run at a time: `back_up`, `RestoreJob::run` and the host's own runs take the process's one flag
  (`restore::engine::process_running()`, Kotlin `BackupRunning.global`). A backup that finds a run going sends nothing, writes
  no ending and answers `None` (Kotlin's worker returns with no outcome); a restore that finds one pauses as `PausedBackup`.
  The host's own runs take it with `Repository::try_enter_run() -> Option<Arc<RunGuard>>` and leave with `RunGuard::leave()`
  (once: a second leave, or the drop after it, lets nothing go; a panic leaves it too). Where Kotlin's `BackupWorker.doWork`
  calls `tryEnter` before choosing drive or cloud, the port splits: the cloud path calls `back_up` with no guard (it takes the
  flag itself: a held guard makes every `back_up` answer `None`, a backup that silently never runs); only a Kotlin drive run
  and an album's move take `try_enter_run`, and call `leave()` in a `finally` (a Kotlin handle's drop runs only at GC). Free up
  space and the worker's stop ask `Repository::run_idle(timeout_ms)`. An engine run never enters Kotlin's flag, so nothing in
  the app may ask Kotlin's flag alone. Tests that back up through `Repository` run one at a time in their file.

**SHIPPING RULE (review B R1): backup, restore and the restore queue card switch to Rust together, behind one flag.** The run
flag (`process_running()`) and the queue file's lock (`Store::locate`, restore/queue.rs) live only inside the Rust engine;
Kotlin has its own (`BackupRunning.global`, RestoreQueue's per-path lock). With one side on Rust and the other on Kotlin, a
Kotlin backup and a Rust restore run at once, and the card's Kotlin actions interleave with the engine's saves of
`cloud-restore.json`. Never ship a build where one of the three is on Rust and another on Kotlin (or bridge both flags first).

`tests/integration_roundtrip.rs` drives the whole path through the facade: setup with new keys over an empty folder, a backup
of a three-chunk file and a small one, the visit's list, a restore of the big one onto a new phone (byte for byte) and a
share link of the small one; then the bucket Kotlin wrote (`vectors/repo`) joined with its code, listed in Kotlin's order,
added to by a Rust backup, listed again, and both a Kotlin-sealed and a Rust-sealed original restored. A third test runs a
restore from inside a backup and a backup from inside a restore, a fourth the host's own run against both, a fifth the run
notes' media ids. Seam mutations caught: the journal's segment write skipped
(S3), a segment dropped from the index listing (S4), the stamp taken of the bucket in place of the target id (S2), the entry
line's version (S2 codec against S4's reader), and `back_up` without the run flag.

Not ported, across the engine:

- `SealedStore`'s per-object reads and writes (S2) and what reads through it (S4): saved copies, kept heads, `headAgain`,
  `HeadMayBeOld`. `Store` has no write at an offset.
- Interrupting the player's thread (the host closes the handle).
- `vault/RecoveryCode.kt` (Vault only); `jdk/JdkTransport.kt` (the host's `Transport`).
- A Kotlin read of a Rust-written bucket: needs gradle; only Rust reading Kotlin's buckets is tested here.

Differences from Kotlin that remain:

- JSON is written as AOSP's `JSONStringer` is taken to spell it (`/` as `\/`, U+2028/U+2029 and control characters as
  lower-case `\u00xx`); unconfirmed against a phone. S2's entry codec escapes U+2028/U+2029 and S5's `share::org_json` does
  not: one of them changes once a phone's bytes are seen. Readers take either.
- A Vault code pasted with a `\r` is `VaultCode` in Rust and `BadChecksum` in Kotlin (`RecoveryCode.normalize` keeps `\r`).
- `Repository::reader`'s caller `Cancel` ends every call of the session but does not close it or wipe its key (Kotlin closes
  with the scope's `Job`): the host calls `close()`, as `LibraryVisit` does.
- A body the engine wants a part of is capped by the request (`HttpRequest::max_body`, one byte past what it takes): the
  host's `Transport` reads at most that many body bytes, answers `Ok` with them and never fails on length. Kotlin closed the
  stream itself.
- S1's three client departures (section 9) and S3's MemBucket limits (S3's list above).

### Review A (05:00): what was fixed, what is left

Fixed on `feat/rust-s2` with a test that fails without the fix (mutation-checked):

- P2-1: `back_up` answers `None` when a run is going, never the Vault's `Held` (which the app shows as an unfinished import
  and its auto rule retries).
- P2-2: `try_enter_run` / `RunGuard` give the host's own runs the engine's one flag (above); a panicking run leaves it.
- P2-3: `max_body` on every ranged and capped GET (section 3); the gateway refuses a longer body, so a server that ignores
  `Range` costs the host at most one byte past the range, not a whole video (`tests/integration_bodies.rs`).
- P3-5: `file_ended` gets the media id. P3-7: `S3Client::list` refuses a token it gave before and stops at 10,000 pages
  (`BadAnswer`; without the guard the test never ends). P3-8: a saved key of another length loads as none. P3-9: an
  attempt's own stop is the last thing asked before a write (a stop during the page's check writes nothing).

Fixed without a test of its own (not observable from a test, or no fault fixture):

- P3-4: a multipart upload id is kept before the state write. P3-7: `list_uploads` has the same guard as `list`. P3-8: the key
  object is compared in constant time; `CloudSecrets::save` wipes its copies of the code and key and hands the plaintext
  over without another copy. P3-9: `keep` checks and copies the keys under one lock.
- Doc: section 5's upload default (3) and `UploadSlots`.

Left, with the reason:

- P3-1 (part buffers about twice the budget): the part path's buffer handling is S3's and needs a measured fix (a fixed buffer
  sent by reference and no clone per try); the 13.11 test counts nominal sizes, so it needs an allocation count first.
- P3-2 (a discarded upload not aborted after the user's Stop): the urgent abort needs a client whose door the run's `Cancel`
  does not watch; a design change in `backup/target.rs` and `Repository::client`, for S3.
- P3-3 (a halt does not cut a part in flight): `Call` carries a whole body; slices need a streamed body across `Transport`.
- P3-6 (panics): see below.
- P3-8, the rest: `load`'s parsed `Value` tree and `CloudCode::text`'s `String` are not wiped (`gcb_core::json` and the
  host's text); stack copies of `code.secret()`.
- P3-10: S4 made `LibraryCaches` count a saved copy only with its data and map files, and remove files no index line names
  (as Kotlin's `SealedStore.load`); the per-object store itself is not ported (above). P3-11 (U+2028): an owner decision.

Panics in the shipped library. `rust/Cargo.toml`'s release profile is `panic = "abort"` (wasm, iOS, the host binary,
`checks/toolchain.sh`). The Android library is built by `rust/build-libs.sh` (R1, `feat/rust-ffi`, `split/rust-wire`), which sets
`CARGO_PROFILE_RELEASE_PANIC=unwind` for both of its libraries; E1's `gcb-ffi` (`feat/rust-e1`) depends on `gcb-engine`, so the
engine is linked into `libgcb_ffi.so` with unwinding. There, a panic in an exported call is caught by UniFFI and reaches Kotlin
as its internal exception; a foreign callback that throws on a port method with no `Result` makes UniFFI's adapter panic,
which unwinds through the engine (its `EndGuard`, `Inside` and `RunGuard` drops run) to that same catch. A panic on a thread
the engine spawned ends that thread only (`thread::scope` hands it to the run's thread; a visit's thread is joined and its
end ignored). Not yet: no test drives a throwing callback through the shipped library (R1's notes: the path is not
exercised), and an iOS or wasm build aborts. Needed: a host test in E1's harness that a throwing `ThumbnailMaker`, `Ledger`,
`Clock`, `Log` or `Consent` call ends the call with an error, and the iOS build given the same unwind setting.
